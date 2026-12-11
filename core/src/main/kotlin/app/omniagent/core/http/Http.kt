package app.omniagent.core.http

import app.omniagent.core.json.Jx
import kotlinx.serialization.json.JsonElement
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI

/** Network failure (DNS, connection, timeout, TLS...). Mapped to provider errors by callers. */
class NetworkException(message: String, val isTimeout: Boolean = false, cause: Throwable? = null) : IOException(message, cause)

class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    /** Connect timeout and maximum silence between received bytes. */
    val timeoutMs: Long = 60_000,
    val maxResponseBytes: Long = 25L * 1024 * 1024,
    val followRedirects: Boolean = true,
    /** SSRF guard: refuse loopback, private, link-local and metadata addresses (checked per redirect hop and, in the app transport, after DNS). */
    val blockPrivateNetworks: Boolean = false,
) {
    fun copy(
        url: String = this.url,
        method: String = this.method,
        headers: Map<String, String> = this.headers,
        body: ByteArray? = this.body,
        followRedirects: Boolean = this.followRedirects,
    ) = HttpRequest(method, url, headers, body, timeoutMs, maxResponseBytes, followRedirects, blockPrivateNetworks)

    /** Never prints headers: they usually carry credentials. */
    override fun toString() = "HttpRequest($method $url)"

    companion object {
        fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Long = 30_000, followRedirects: Boolean = true) =
            HttpRequest("GET", url, headers, null, timeoutMs, followRedirects = followRedirects)

        fun postJson(url: String, body: JsonElement, headers: Map<String, String> = emptyMap(), timeoutMs: Long = 120_000, method: String = "POST") =
            HttpRequest(method, url, headers + ("Content-Type" to "application/json"), body.toString().toByteArray(Charsets.UTF_8), timeoutMs)

        fun postForm(url: String, fields: Map<String, String>, headers: Map<String, String> = emptyMap(), timeoutMs: Long = 30_000): HttpRequest {
            val enc = fields.entries.joinToString("&") { java.net.URLEncoder.encode(it.key, "UTF-8") + "=" + java.net.URLEncoder.encode(it.value, "UTF-8") }
            return HttpRequest("POST", url, headers + ("Content-Type" to "application/x-www-form-urlencoded"), enc.toByteArray(), timeoutMs)
        }
    }
}

/** Header names are lower-cased. */
class HttpResponse(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
    val ok: Boolean get() = status in 200..299
    fun header(name: String): String? = headers[name.lowercase()]
    fun text(): String = String(body, Charsets.UTF_8)
    fun json(): JsonElement? = Jx.parseOrNull(text())
}

/** An open response whose body can be read incrementally. Closed by the transport when the block ends. */
interface HttpStream {
    val status: Int
    val headers: Map<String, String>
    val body: InputStream
}

/**
 * Transport abstraction. Implementations MUST NOT follow redirects themselves (wrap them in
 * [RedirectFollowingTransport]), MUST abort the call when the calling coroutine is cancelled and MUST
 * never log headers or bodies. The Android app implements this with OkHttp; tests use java.net.http.
 */
interface HttpTransport {
    suspend fun execute(request: HttpRequest): HttpResponse
    suspend fun <T> open(request: HttpRequest, block: suspend (HttpStream) -> T): T
}

object Redirects {
    const val MAX_HOPS = 5
    private val SENSITIVE = setOf(
        "authorization", "x-api-key", "x-goog-api-key", "cookie", "proxy-authorization", "x-subscription-token",
    )

    private fun origin(url: String): String? = try {
        val u = URI(url)
        "${u.scheme?.lowercase()}://${u.host?.lowercase()}:${if (u.port == -1) (if (u.scheme == "https") 443 else 80) else u.port}"
    } catch (_: Exception) { null }

    /** The request to send for a redirect response, or null when [status] is not a followable redirect. */
    fun next(req: HttpRequest, status: Int, location: String?): HttpRequest? {
        if (location.isNullOrBlank() || status !in setOf(301, 302, 303, 307, 308)) return null
        val target = try { URI(req.url).resolve(location).toString() } catch (_: Exception) { return null }
        if (!target.startsWith("https://") && !target.startsWith("http://")) return null
        val downgrade = req.url.startsWith("https://") && target.startsWith("http://")
        val keepCredentials = origin(req.url) == origin(target) && !downgrade
        var headers = if (keepCredentials) req.headers else req.headers.filterKeys { it.lowercase() !in SENSITIVE }
        val becomesGet = (status == 301 || status == 302 || status == 303) && req.method != "GET" && req.method != "HEAD"
        if (becomesGet) headers = headers.filterKeys { it.lowercase() != "content-type" }
        return if (becomesGet) req.copy(url = target, method = "GET", headers = headers, body = null)
        else req.copy(url = target, headers = headers)
    }
}

/** Follows redirects safely: credentials are dropped when the host changes or the scheme is downgraded. */
class RedirectFollowingTransport(private val inner: HttpTransport) : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResponse {
        var req = request
        repeat(Redirects.MAX_HOPS + 1) {
            if (req.blockPrivateNetworks) UrlGuard.requirePublic(req.url)
            val resp = inner.execute(req)
            val next = if (req.followRedirects) Redirects.next(req, resp.status, resp.header("location")) else null
            if (next == null) return resp
            req = next
        }
        throw NetworkException("Too many redirects")
    }

    override suspend fun <T> open(request: HttpRequest, block: suspend (HttpStream) -> T): T {
        var req = request
        repeat(Redirects.MAX_HOPS + 1) {
            if (req.blockPrivateNetworks) UrlGuard.requirePublic(req.url)
            var redirect: HttpRequest? = null
            var result: Any? = null
            var done = false
            inner.open(req) { s ->
                val next = if (req.followRedirects) Redirects.next(req, s.status, s.headers["location"]) else null
                if (next != null) redirect = next else { result = block(s); done = true }
            }
            if (done) {
                @Suppress("UNCHECKED_CAST")
                return result as T
            }
            req = redirect ?: throw NetworkException("Redirect without target")
        }
        throw NetworkException("Too many redirects")
    }
}

/** Reads at most [limit] bytes; throws if the stream is larger. */
fun InputStream.readLimited(limit: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val n = read(buf)
        if (n < 0) break
        total += n
        if (total > limit) throw IOException("Response larger than $limit bytes")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** Reads up to [limit] bytes as text and silently stops there (used for error bodies). */
fun InputStream.readTextCapped(limit: Int = 64 * 1024): String {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8 * 1024)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toString(Charsets.UTF_8.name())
}
