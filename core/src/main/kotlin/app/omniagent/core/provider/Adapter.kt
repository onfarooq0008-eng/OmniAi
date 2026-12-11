package app.omniagent.core.provider

import app.omniagent.core.http.HttpRequest
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.json.Jx
import app.omniagent.core.json.getObject
import app.omniagent.core.json.getString
import app.omniagent.core.json.getDouble
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * One wire protocol. Providers (NVIDIA NIM, OpenRouter, OpenAI, Groq...) are configurations of an adapter, so a
 * provider can be replaced without rebuilding the app. New protocols: implement this and call
 * [ProviderRegistry.register].
 */
interface ProviderAdapter {
    val protocol: String

    suspend fun listModels(cfg: ProviderConfig, http: HttpTransport): List<ModelInfo>

    /** Streams when the server streams; transparently handles servers that answer with one JSON body. */
    fun stream(cfg: ProviderConfig, req: ChatRequest, http: HttpTransport): Flow<StreamEvent>

    suspend fun testConnection(cfg: ProviderConfig, model: String?, http: HttpTransport): ConnectionTestResult =
        runConnectionTest(this, cfg, model, http)
}

class ProviderRegistry(adapters: List<ProviderAdapter> = listOf(OpenAiCompatAdapter(), AnthropicAdapter(), GeminiAdapter())) {
    private val map = LinkedHashMap<String, ProviderAdapter>()

    init { adapters.forEach { register(it) } }

    fun register(adapter: ProviderAdapter) { map[adapter.protocol] = adapter }

    fun adapter(protocol: String): ProviderAdapter = map[protocol]
        ?: throw ProviderException(ErrorKind.BAD_REQUEST, "Unknown protocol '$protocol'. Registered: ${map.keys.joinToString()}")

    fun protocols(): List<String> = map.keys.toList()
}

/** Retries retryable failures that happen before the first event was emitted. Never replays partial output. */
fun streamWithRetry(
    maxRetries: Int = 2,
    baseDelayMs: Long = 1_000,
    onRetry: suspend (error: ProviderException, attempt: Int, waitMs: Long) -> Unit = { _, _, _ -> },
    source: () -> Flow<StreamEvent>,
): Flow<StreamEvent> = flow {
    var attempt = 0
    while (true) {
        var emitted = false
        try {
            source().collect { emitted = true; emit(it) }
            return@flow
        } catch (e: ProviderException) {
            if (emitted || !e.kind.retryable || attempt >= maxRetries) throw e
            val wait = (e.retryAfterMs ?: (baseDelayMs shl attempt)).coerceIn(0, 30_000)
            attempt++
            onRetry(e, attempt, wait)
            delay(wait)
        }
    }
}

internal suspend fun <T> retrying(maxRetries: Int = 2, baseDelayMs: Long = 800, block: suspend () -> T): T {
    var attempt = 0
    while (true) {
        try {
            return block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderException) {
            if (!e.kind.retryable || attempt >= maxRetries) throw e
            val wait = (e.retryAfterMs ?: (baseDelayMs shl attempt)).coerceIn(0, 20_000)
            attempt++
            delay(wait)
        }
    }
}

internal fun deepMerge(base: JsonObject, over: JsonObject?): JsonObject {
    if (over == null) return base
    val out = LinkedHashMap<String, JsonElement>(base)
    for ((k, v) in over) {
        val cur = out[k]
        out[k] = if (cur is JsonObject && v is JsonObject) deepMerge(cur, v) else v
    }
    return JsonObject(out)
}

private val NON_CHAT_ID = Regex("(?i)(embed|rerank|moderation|whisper|(^|[-/_])tts([-/_]|$)|dall-e|transcribe|text-to-speech|speech-to-text|image-gen)")
internal fun looksLikeChatModel(id: String): Boolean = !NON_CHAT_ID.containsMatchIn(id)

internal suspend fun runConnectionTest(adapter: ProviderAdapter, cfg: ProviderConfig, model: String?, http: HttpTransport): ConnectionTestResult {
    val steps = ArrayList<TestStep>()
    val started = System.currentTimeMillis()
    var authVerified = false
    var modelsFound: Int? = null

    fun fail(e: ProviderException): ConnectionTestResult {
        steps.add(TestStep("Result", false, e.userMessage))
        return ConnectionTestResult(false, authVerified, modelsFound, steps, e, System.currentTimeMillis() - started)
    }

    if (cfg.baseUrl.isBlank()) return fail(ProviderException(ErrorKind.BAD_REQUEST, "Base URL is empty"))
    if (!cfg.baseUrl.startsWith("https://") && !cfg.baseUrl.startsWith("http://")) {
        return fail(ProviderException(ErrorKind.BAD_REQUEST, "Base URL must start with https:// or http://"))
    }

    // 1. Dedicated key check (OpenRouter /key): the model list is public there, so it proves nothing.
    if (cfg.keyCheckPath != null) {
        try {
            val resp = http.execute(HttpRequest.get(cfg.endpoint(cfg.keyCheckPath), cfg.requestHeaders() + ("Accept" to "application/json"), 30_000))
            if (resp.ok) {
                authVerified = true
                val data = resp.json()?.let { (it as? JsonObject)?.getObject("data") }
                val remaining = data?.getDouble("limit_remaining")
                steps.add(TestStep("API key", true, "Key accepted" + (remaining?.let { " (credit limit remaining: $it)" } ?: "")))
            } else return fail(ErrorMapper.fromHttp(resp.status, resp.text(), resp.headers))
        } catch (e: CancellationException) { throw e } catch (e: Exception) { return fail(ErrorMapper.fromThrowable(e)) }
    }

    // 2. Model listing.
    try {
        val models = adapter.listModels(cfg, http)
        modelsFound = models.size
        if (cfg.modelListNeedsAuth || cfg.protocol != Protocols.OPENAI) authVerified = authVerified || cfg.modelListNeedsAuth
        steps.add(TestStep("Model list", true, "${models.size} models returned"))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val pe = ErrorMapper.fromThrowable(e)
        if (pe.kind == ErrorKind.INVALID_API_KEY || pe.kind == ErrorKind.NETWORK_UNAVAILABLE || pe.kind == ErrorKind.TIMEOUT) return fail(pe)
        steps.add(TestStep("Model list", false, "Not available (${pe.userMessage}). This is fine for some providers."))
    }

    // 3. A real, tiny chat request is the only proof for providers whose model list is public.
    if (model.isNullOrBlank()) {
        val ok = modelsFound != null
        if (!ok) return fail(ProviderException(ErrorKind.BAD_REQUEST, "The provider has no model list. Enter a model id and test again."))
        steps.add(TestStep("Chat request", false, "Skipped: no model selected"))
        return ConnectionTestResult(true, authVerified, modelsFound, steps, null, System.currentTimeMillis() - started)
    }
    try {
        var gotAnything = false
        var text = ""
        val req = ChatRequest(
            model = model,
            messages = listOf(ChatMessage.user("Reply with the single word: OK")),
            maxTokens = 32,
            stream = true,
            timeoutMs = 45_000,
        )
        adapter.stream(cfg, req, http).collect { ev ->
            gotAnything = true
            if (ev is StreamEvent.TextDelta) text += ev.text
        }
        if (!gotAnything) return fail(ProviderException(ErrorKind.INVALID_RESPONSE, "The provider answered without any content"))
        authVerified = true
        steps.add(TestStep("Chat request", true, if (text.isBlank()) "Accepted (the model produced no visible text)" else "Model replied: " + text.trim().take(60)))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return fail(ErrorMapper.fromThrowable(e))
    }
    return ConnectionTestResult(true, authVerified, modelsFound, steps, null, System.currentTimeMillis() - started)
}

/** Shared helpers for JSON message building. */
internal fun jsonArrayOf(items: List<JsonElement>) = JsonArray(items)

internal fun JsonObject.str(key: String): String? = getString(key)
internal fun parseToolArguments(raw: String?): Pair<JsonObject, String?> {
    if (raw.isNullOrBlank()) return JsonObject(emptyMap()) to null
    val el = Jx.parseOrNull(raw)
    return when (el) {
        is JsonObject -> el to null
        null -> JsonObject(emptyMap()) to "Arguments were not valid JSON"
        else -> JsonObject(emptyMap()) to "Arguments must be a JSON object"
    }
}
