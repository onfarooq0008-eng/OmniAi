package app.omniagent.core.provider

import app.omniagent.core.http.NetworkException
import app.omniagent.core.json.getString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import app.omniagent.core.json.Jx
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

/** Error taxonomy from the spec (invalid key, credits, rate limit, network, model, tools, stream, timeout, response...). */
enum class ErrorKind(val title: String, val advice: String, val retryable: Boolean) {
    INVALID_API_KEY("Invalid API key", "Open Providers, edit this provider and re-enter the key. Make sure it belongs to this provider.", false),
    INSUFFICIENT_CREDITS("Insufficient credits or quota", "Add credits or check your plan and billing with the provider, then retry.", false),
    RATE_LIMITED("Rate limit reached", "Wait a moment and retry, or choose another model or provider.", true),
    NETWORK_UNAVAILABLE("Network unavailable", "Check your internet connection (and the base URL), then retry.", true),
    TIMEOUT("The model timed out", "Retry, or choose a faster model.", true),
    MODEL_NOT_FOUND("Model not available", "Pick another model. This one may not exist for your account or provider.", false),
    TOOLS_UNSUPPORTED("Tool calling not supported by this model", "The app can switch to structured-JSON tool mode, or you can choose a model that supports tools.", false),
    CONTEXT_TOO_LONG("Conversation too long for this model", "Start a new conversation, shorten attachments, or choose a model with a larger context window.", false),
    STREAM_INTERRUPTED("The response stream was interrupted", "Retry the message. Any text received so far is kept.", true),
    INVALID_RESPONSE("The provider returned an unexpected response", "Retry. If it keeps happening check that the protocol and base URL match the provider.", false),
    BAD_REQUEST("The provider rejected the request", "Check the model id, custom request body and headers.", false),
    SERVER_ERROR("The provider had a server error", "Retry in a moment.", true),
    CONTENT_BLOCKED("The provider blocked this request", "Rephrase the request or try another model.", false),
    UNKNOWN("Unexpected error", "Retry. If it persists, check the provider settings.", false),
}

class ProviderException(
    val kind: ErrorKind,
    val detail: String = "",
    val httpStatus: Int? = null,
    val retryAfterMs: Long? = null,
    cause: Throwable? = null,
) : Exception(if (detail.isBlank()) kind.title else "${kind.title}: $detail", cause) {
    val userMessage: String get() = (if (detail.isBlank()) kind.title else "${kind.title}. $detail").trim()
    val advice: String get() = kind.advice
}

object ErrorMapper {
    fun extractMessage(body: String): String {
        val json = Jx.parseOrNull(body)
        if (json is JsonObject) {
            val err = json["error"]
            val fromError = when (err) {
                is JsonObject -> err.getString("message") ?: err.getString("status")
                is JsonPrimitive -> err.content
                else -> null
            }
            val msg = fromError ?: json.getString("message") ?: json["detail"]?.let { d ->
                when (d) { is JsonPrimitive -> d.content; is JsonArray -> d.toString(); else -> null }
            } ?: json.getString("title")
            if (!msg.isNullOrBlank()) return msg.trim()
        }
        return body.trim().take(300)
    }

    fun fromHttp(status: Int, body: String, headers: Map<String, String> = emptyMap()): ProviderException {
        val msg = extractMessage(body).take(500)
        val lower = (msg + " " + body.take(1500)).lowercase()
        val retryAfter = headers["retry-after"]?.trim()?.toDoubleOrNull()?.let { (it * 1000).toLong() }
        val kind = when {
            status == 401 -> ErrorKind.INVALID_API_KEY
            status == 402 -> ErrorKind.INSUFFICIENT_CREDITS
            status == 403 -> if (mentionsBilling(lower)) ErrorKind.INSUFFICIENT_CREDITS else ErrorKind.INVALID_API_KEY
            status == 404 -> ErrorKind.MODEL_NOT_FOUND
            status == 408 || status == 504 -> ErrorKind.TIMEOUT
            status == 413 -> ErrorKind.CONTEXT_TOO_LONG
            status == 429 -> if (mentionsBilling(lower) || "insufficient_quota" in lower) ErrorKind.INSUFFICIENT_CREDITS else ErrorKind.RATE_LIMITED
            status in 500..599 -> ErrorKind.SERVER_ERROR
            status == 400 || status == 422 || status == 409 -> classifyBadRequest(lower)
            else -> ErrorKind.UNKNOWN
        }
        return ProviderException(kind, msg, status, retryAfter)
    }

    /** Errors delivered inside a 200 stream (OpenRouter, Anthropic "error" events). */
    fun fromStreamError(type: String?, message: String?, code: Int? = null): ProviderException {
        val msg = (message ?: "").take(500)
        val lower = ((type ?: "") + " " + msg).lowercase()
        val kind = when {
            "authentication" in lower || "invalid api key" in lower || "invalid x-api-key" in lower -> ErrorKind.INVALID_API_KEY
            "permission" in lower && code != 429 -> ErrorKind.INVALID_API_KEY
            mentionsBilling(lower) -> ErrorKind.INSUFFICIENT_CREDITS
            "rate" in lower && "limit" in lower || code == 429 -> ErrorKind.RATE_LIMITED
            "overloaded" in lower || "api_error" in lower || "server" in lower || (code != null && code >= 500) -> ErrorKind.SERVER_ERROR
            "timeout" in lower || "timed out" in lower -> ErrorKind.TIMEOUT
            "not_found" in lower || "not found" in lower -> ErrorKind.MODEL_NOT_FOUND
            else -> ErrorKind.STREAM_INTERRUPTED
        }
        return ProviderException(kind, msg, code)
    }

    private fun mentionsBilling(lower: String) =
        "quota" in lower || "credit" in lower || "billing" in lower || "balance" in lower || "payment" in lower

    private fun classifyBadRequest(lower: String): ErrorKind = when {
        "api key not valid" in lower || "invalid api key" in lower || "incorrect api key" in lower ||
            "invalid x-api-key" in lower || "api_key_invalid" in lower -> ErrorKind.INVALID_API_KEY
        "credit balance is too low" in lower || "insufficient_quota" in lower || "insufficient credits" in lower -> ErrorKind.INSUFFICIENT_CREDITS
        "context length" in lower || "context window" in lower || "maximum context" in lower || "too many tokens" in lower ||
            "prompt is too long" in lower || "reduce the length" in lower || "context_length_exceeded" in lower -> ErrorKind.CONTEXT_TOO_LONG
        ("tool" in lower || "function" in lower) &&
            ("not support" in lower || "unsupported" in lower || "not available" in lower || "does not support" in lower ||
                "not enabled" in lower) -> ErrorKind.TOOLS_UNSUPPORTED
        "model" in lower && ("not found" in lower || "does not exist" in lower || "not supported" in lower ||
            "invalid model" in lower || "unknown model" in lower || "no such model" in lower) -> ErrorKind.MODEL_NOT_FOUND
        "safety" in lower || "blocked" in lower || "content policy" in lower || "content_filter" in lower -> ErrorKind.CONTENT_BLOCKED
        else -> ErrorKind.BAD_REQUEST
    }

    fun fromThrowable(t: Throwable, duringStream: Boolean = false): ProviderException = when (t) {
        is ProviderException -> t
        is NetworkException -> ProviderException(if (t.isTimeout) ErrorKind.TIMEOUT else if (duringStream) ErrorKind.STREAM_INTERRUPTED else ErrorKind.NETWORK_UNAVAILABLE, t.message ?: "", cause = t)
        is SocketTimeoutException -> ProviderException(ErrorKind.TIMEOUT, "No data received in time", cause = t)
        is SSLException -> ProviderException(ErrorKind.NETWORK_UNAVAILABLE, "Secure connection failed (${t.javaClass.simpleName})", cause = t)
        is IOException -> ProviderException(if (duringStream) ErrorKind.STREAM_INTERRUPTED else ErrorKind.NETWORK_UNAVAILABLE, (t.message ?: t.javaClass.simpleName).take(200), cause = t)
        else -> ProviderException(ErrorKind.UNKNOWN, (t.message ?: t.javaClass.simpleName).take(200), cause = t)
    }
}
