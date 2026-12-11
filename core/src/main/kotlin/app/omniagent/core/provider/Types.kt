package app.omniagent.core.provider

import kotlinx.serialization.json.JsonObject

/** Three-valued capability. Never guessed: UNKNOWN unless provider metadata (or the API itself) says otherwise. */
enum class Tri {
    YES, NO, UNKNOWN;

    companion object {
        fun of(value: Boolean?): Tri = when (value) { true -> YES; false -> NO; null -> UNKNOWN }
    }
}

/** Protocol ids understood by the built-in adapters. Custom protocols register their own id in [ProviderRegistry]. */
object Protocols {
    const val OPENAI = "openai"
    const val ANTHROPIC = "anthropic"
    const val GEMINI = "gemini"

    fun label(protocol: String): String = when (protocol) {
        OPENAI -> "OpenAI-compatible (chat completions)"
        ANTHROPIC -> "Anthropic Messages"
        GEMINI -> "Google Gemini (generateContent)"
        else -> protocol
    }
}

const val ANTHROPIC_VERSION = "2023-06-01"

/**
 * Everything needed to talk to one provider. [apiKey] exists in memory only while a request is built;
 * persistent storage is the app's encrypted credential store. [toString] never prints the key.
 */
data class ProviderConfig(
    val id: String,
    val name: String,
    val protocol: String,
    val baseUrl: String,
    val apiKey: String,
    /** Header carrying the credential, e.g. "Authorization", "x-api-key", "x-goog-api-key". */
    val authHeader: String = "Authorization",
    /** Prefix placed before the key ("Bearer"); blank sends the raw key. */
    val authScheme: String = "Bearer",
    val extraHeaders: Map<String, String> = emptyMap(),
    /** Deep-merged into every chat request body ("request body configuration" for custom providers). */
    val extraBody: JsonObject? = null,
    val chatPath: String? = null,
    val modelsPath: String? = null,
    /** "max_tokens" for most servers, "max_completion_tokens" for api.openai.com. */
    val maxTokensParam: String = "max_tokens",
    /** Ask for token usage in streams (stream_options.include_usage). Only for servers known to accept it. */
    val streamUsage: Boolean = false,
    /** GET path that fails without a valid key (e.g. OpenRouter "/key"); used by Test Connection. */
    val keyCheckPath: String? = null,
    /** True when GET /models itself requires a valid key (so a successful listing proves the key works). */
    val modelListNeedsAuth: Boolean = false,
    /** True when PDF files may be attached natively (Anthropic, Gemini, OpenAI); otherwise text is extracted locally. */
    val nativeDocuments: Boolean = false,
    /** Optional example model id shown as a text-field hint. Never used as a live model list. */
    val modelHint: String? = null,
) {
    fun requestHeaders(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (apiKey.isNotBlank()) {
            val name = authHeader.ifBlank { "Authorization" }
            out[name] = if (authScheme.isBlank()) apiKey else "$authScheme $apiKey"
        }
        if (protocol == Protocols.ANTHROPIC) out["anthropic-version"] = ANTHROPIC_VERSION
        for ((k, v) in extraHeaders) {
            out.keys.firstOrNull { it.equals(k, ignoreCase = true) }?.let { out.remove(it) }
            out[k] = v
        }
        return out
    }

    fun endpoint(path: String): String = baseUrl.trimEnd('/') + "/" + path.trimStart('/')

    override fun toString(): String = "ProviderConfig(id=$id, name=$name, protocol=$protocol, baseUrl=$baseUrl, apiKey=<redacted>)"
}

enum class Role { SYSTEM, USER, ASSISTANT, TOOL }

class ImagePart(val mimeType: String, val base64: String) {
    override fun toString() = "ImagePart($mimeType, ${base64.length} chars)"
}

class DocumentPart(val mimeType: String, val base64: String, val name: String) {
    override fun toString() = "DocumentPart($name, $mimeType, ${base64.length} chars)"
}

/**
 * A model-requested tool call. [argumentsError] is set when the model produced arguments that are not a JSON
 * object; the agent engine reports that back to the model instead of executing anything.
 * [extra] holds opaque provider replay data (e.g. Gemini thoughtSignature) that must be echoed back verbatim.
 */
data class ToolCall(
    val id: String,
    val name: String,
    val arguments: kotlinx.serialization.json.JsonObject,
    val argumentsError: String? = null,
    val extra: kotlinx.serialization.json.JsonObject? = null,
)

data class ChatMessage(
    val role: Role,
    val text: String = "",
    val images: List<ImagePart> = emptyList(),
    val documents: List<DocumentPart> = emptyList(),
    val toolCalls: List<ToolCall> = emptyList(),
    /** For Role.TOOL: id of the call this answers. */
    val toolCallId: String? = null,
    /** For Role.TOOL: name of the tool (Gemini needs it). */
    val toolName: String? = null,
    val isError: Boolean = false,
) {
    companion object {
        fun system(text: String) = ChatMessage(Role.SYSTEM, text)
        fun user(text: String) = ChatMessage(Role.USER, text)
        fun assistant(text: String) = ChatMessage(Role.ASSISTANT, text)
    }
}

/** JSON-Schema description of a tool. [parameters] must be an object schema. */
data class ToolSpec(val name: String, val description: String, val parameters: JsonObject)

data class ChatRequest(
    val model: String,
    /** Includes the system message(s) as Role.SYSTEM at the start. */
    val messages: List<ChatMessage>,
    val tools: List<ToolSpec> = emptyList(),
    val temperature: Double? = null,
    val maxTokens: Int? = null,
    val stream: Boolean = true,
    val timeoutMs: Long = 120_000,
)

/** Token numbers exactly as the provider reported them; null means "not reported". Cost is never invented. */
data class TokenUsage(
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val totalTokens: Int? = null,
    /** Provider-reported cost in USD (OpenRouter only). */
    val costUsd: Double? = null,
) {
    val isEmpty: Boolean get() = promptTokens == null && completionTokens == null && totalTokens == null && costUsd == null

    fun plus(o: TokenUsage): TokenUsage = TokenUsage(
        sum(promptTokens, o.promptTokens), sum(completionTokens, o.completionTokens), sum(totalTokens, o.totalTokens),
        if (costUsd == null && o.costUsd == null) null else (costUsd ?: 0.0) + (o.costUsd ?: 0.0),
    )

    private fun sum(a: Int?, b: Int?): Int? = if (a == null && b == null) null else (a ?: 0) + (b ?: 0)
}

enum class FinishReason { STOP, LENGTH, TOOL_CALLS, CONTENT_FILTER, ERROR, UNKNOWN }

sealed class StreamEvent {
    data class TextDelta(val text: String) : StreamEvent()
    data class ReasoningDelta(val text: String) : StreamEvent()
    /** Emitted once per fully assembled tool call, just before [Finished]. */
    data class ToolCallReady(val call: ToolCall) : StreamEvent()
    data class Usage(val usage: TokenUsage) : StreamEvent()
    data class Finished(val reason: FinishReason, val rawReason: String? = null) : StreamEvent()
}

data class ModelInfo(
    val id: String,
    val displayName: String,
    val description: String? = null,
    val contextWindow: Int? = null,
    val maxOutputTokens: Int? = null,
    val tools: Tri = Tri.UNKNOWN,
    val vision: Tri = Tri.UNKNOWN,
    val streaming: Tri = Tri.UNKNOWN,
    /** False for ids that are obviously not chat models (embeddings, speech...). Heuristic; the UI can show all. */
    val isChat: Boolean = true,
    val promptPricePerMTok: Double? = null,
    val completionPricePerMTok: Double? = null,
    val ownedBy: String? = null,
)

data class TestStep(val label: String, val ok: Boolean, val detail: String)

data class ConnectionTestResult(
    val ok: Boolean,
    /** True only when a request that needs a valid key succeeded. */
    val authVerified: Boolean,
    val modelsFound: Int?,
    val steps: List<TestStep>,
    val error: ProviderException?,
    val latencyMs: Long?,
) {
    fun summary(): String = when {
        !ok -> error?.userMessage ?: "Connection test failed."
        authVerified -> "Connected. The provider accepted a real request."
        else -> "The server is reachable, but your key was not verified. Choose a model and test again."
    }
}
