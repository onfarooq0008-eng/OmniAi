package app.omniagent.core

import app.omniagent.core.http.HttpRequest
import app.omniagent.core.http.HttpResponse
import app.omniagent.core.http.HttpStream
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.http.NetworkException
import app.omniagent.core.http.RedirectFollowingTransport
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.http.HttpClient
import java.net.http.HttpResponse.BodyHandlers
import java.util.concurrent.CopyOnWriteArrayList
import java.time.Duration

/** java.net.http based transport for tests (the app uses OkHttp). Never follows redirects itself. */
class JdkTransport : HttpTransport {
    private val client: HttpClient = HttpClient.newBuilder().proxy(ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER).build()

    private fun build(r: HttpRequest): java.net.http.HttpRequest {
        val b = java.net.http.HttpRequest.newBuilder(java.net.URI.create(r.url)).timeout(Duration.ofMillis(r.timeoutMs))
        for ((k, v) in r.headers) if (!k.equals("content-length", true) && !k.equals("host", true)) b.header(k, v)
        val body = if (r.body != null) java.net.http.HttpRequest.BodyPublishers.ofByteArray(r.body) else java.net.http.HttpRequest.BodyPublishers.noBody()
        b.method(r.method, body)
        return b.build()
    }

    private fun headers(m: Map<String, List<String>>) = m.entries.associate { it.key.lowercase() to it.value.joinToString(",") }

    override suspend fun execute(request: HttpRequest): HttpResponse = withContext(Dispatchers.IO) {
        try {
            val resp = client.send(build(request), BodyHandlers.ofByteArray())
            HttpResponse(resp.statusCode(), headers(resp.headers().map()), resp.body())
        } catch (e: java.io.IOException) { throw NetworkException(e.message ?: "io", e is java.net.http.HttpTimeoutException, e) }
    }

    override suspend fun <T> open(request: HttpRequest, block: suspend (HttpStream) -> T): T = withContext(Dispatchers.IO) {
        val resp = try { client.send(build(request), BodyHandlers.ofInputStream()) }
        catch (e: java.io.IOException) { throw NetworkException(e.message ?: "io", e is java.net.http.HttpTimeoutException, e) }
        resp.body().use { body ->
            block(object : HttpStream {
                override val status = resp.statusCode()
                override val headers = headers(resp.headers().map())
                override val body: InputStream = body
            })
        }
    }
}

fun testTransport(): HttpTransport = RedirectFollowingTransport(JdkTransport())

class Recorded(val method: String, val path: String, val headers: Map<String, String>, val body: String)
class Reply(val status: Int = 200, val body: String = "", val contentType: String = "application/json", val headers: Map<String, String> = emptyMap())

class MockServer : AutoCloseable {
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val requests = CopyOnWriteArrayList<Recorded>()
    private val routes = LinkedHashMap<String, (Recorded) -> Reply>()

    init {
        server.createContext("/") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val hdrs = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(",") }
            val rec = Recorded(ex.requestMethod, ex.requestURI.toString(), hdrs, body)
            requests.add(rec)
            val key = routes.keys.firstOrNull { it.startsWith(ex.requestMethod + " ") && rec.path.substringBefore('?') == it.substringAfter(' ') }
            val reply = key?.let { routes[it]!!(rec) } ?: Reply(404, "{\"error\":\"no route\"}")
            val bytes = reply.body.toByteArray()
            ex.responseHeaders.add("Content-Type", reply.contentType)
            reply.headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
            ex.sendResponseHeaders(reply.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) } else ex.close()
        }
        server.start()
    }

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"
    fun route(method: String, path: String, handler: (Recorded) -> Reply) { routes["$method $path"] = handler }
    fun route(method: String, path: String, reply: Reply) = route(method, path) { reply }
    override fun close() = server.stop(0)
}

fun sse(vararg data: String, event: String? = null) = data.joinToString("") { (if (event != null) "event: $event\n" else "") + "data: $it\n\n" }
