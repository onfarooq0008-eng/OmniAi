package app.omniagent.ai.data.net

import app.omniagent.core.http.HttpRequest
import app.omniagent.core.http.HttpResponse
import app.omniagent.core.http.HttpStream
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.http.NetworkException
import app.omniagent.core.http.UrlGuard
import app.omniagent.core.http.readLimited
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * OkHttp implementation of the core transport. Redirects are NOT followed here (the core wraps this in
 * RedirectFollowingTransport so credentials can be dropped across hosts). Cancelling the calling coroutine cancels the
 * network call. Bodies, headers and URLs with secrets are never logged: there is no logging interceptor.
 */
class OkHttpTransport : HttpTransport {
    private val base: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(true)
        .build()

    /** Variant for model-chosen URLs: rejects hosts that resolve to private, loopback or link-local addresses (DNS rebinding safe). */
    private val publicOnly: OkHttpClient = base.newBuilder().dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = Dns.SYSTEM.lookup(hostname)
            if (all.any { UrlGuard.isPrivateAddress(it) }) throw UnknownHostException("Blocked: $hostname resolves to a private or reserved address")
            return all
        }
    }).build()

    private fun clientFor(req: HttpRequest): OkHttpClient {
        val c = if (req.blockPrivateNetworks) publicOnly else base
        return c.newBuilder()
            .connectTimeout(minOf(req.timeoutMs, 30_000L), TimeUnit.MILLISECONDS)
            .readTimeout(req.timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(60_000L, TimeUnit.MILLISECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun build(req: HttpRequest, streaming: Boolean): Request {
        val b = Request.Builder().url(req.url)
        var contentType: String? = null
        for ((k, v) in req.headers) {
            if (k.equals("content-type", true)) { contentType = v; continue }
            b.header(k, v)
        }
        if (streaming && req.headers.keys.none { it.equals("accept-encoding", true) }) b.header("Accept-Encoding", "identity")
        val needsBody = req.method.uppercase() in setOf("POST", "PUT", "PATCH")
        val body = when {
            req.body != null -> req.body!!.toRequestBody(contentType?.toMediaTypeOrNull())
            needsBody -> ByteArray(0).toRequestBody(contentType?.toMediaTypeOrNull())
            else -> null
        }
        return b.method(req.method.uppercase(), body).build()
    }

    private fun toNetwork(e: IOException): NetworkException = when (e) {
        is NetworkException -> e
        is SocketTimeoutException -> NetworkException("The connection timed out", true, e)
        is UnknownHostException -> NetworkException(e.message?.takeIf { it.startsWith("Blocked") } ?: "Could not find the server (check the address and your internet connection)", false, e)
        else -> NetworkException(e.message ?: e.javaClass.simpleName, e.message?.contains("timeout", true) == true, e)
    }

    private fun headersOf(r: Response): Map<String, String> =
        r.headers.toMultimap().entries.associate { (k, v) -> k.lowercase() to v.joinToString(",") }

    override suspend fun execute(request: HttpRequest): HttpResponse {
        val call = clientFor(request).newCall(build(request, streaming = false))
        val response: Response = suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(toNetwork(e)) }
                override fun onResponse(call: Call, response: Response) { cont.resume(response) }
            })
        }
        return withContext(Dispatchers.IO) {
            response.use { r ->
                val bytes = try {
                    r.body?.byteStream()?.readLimited(request.maxResponseBytes) ?: ByteArray(0)
                } catch (e: IOException) { throw toNetwork(e) }
                HttpResponse(r.code, headersOf(r), bytes)
            }
        }
    }

    override suspend fun <T> open(request: HttpRequest, block: suspend (HttpStream) -> T): T {
        val call = clientFor(request).newCall(build(request, streaming = true))
        return coroutineScope {
            // Cancelling the calling coroutine cancels the network call (public API only).
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                val response: Response = withContext(Dispatchers.IO) { try { call.execute() } catch (e: IOException) { throw toNetwork(e) } }
                response.use { r ->
                    val stream = object : HttpStream {
                        override val status: Int = r.code
                        override val headers: Map<String, String> = headersOf(r)
                        override val body: InputStream = r.body?.byteStream() ?: ByteArray(0).inputStream()
                    }
                    block(stream)
                }
            } catch (e: IOException) {
                throw if (e is NetworkException) e else toNetwork(e)
            } finally {
                watcher.cancel()
            }
        }
    }
}
