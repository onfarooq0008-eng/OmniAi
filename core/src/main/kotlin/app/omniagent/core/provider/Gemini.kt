package app.omniagent.core.provider

import app.omniagent.core.http.HttpRequest
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.http.SseReader
import app.omniagent.core.http.readLimited
import app.omniagent.core.http.readTextCapped
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asObject
import app.omniagent.core.json.asString
import app.omniagent.core.json.getArray
import app.omniagent.core.json.getInt
import app.omniagent.core.json.getObject
import app.omniagent.core.json.getString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Google Gemini API (generateContent / streamGenerateContent). Function-call parts keep their `thoughtSignature`
 * (and `id` when present) in [ToolCall.extra] and replay it verbatim, as Gemini 3 models require.
 */
class GeminiAdapter : ProviderAdapter {
    override val protocol: String = Protocols.GEMINI

    private fun modelPath(model: String) = "models/" + model.removePrefix("models/")

    override suspend fun listModels(cfg: ProviderConfig, http: HttpTransport): List<ModelInfo> = retrying {
        val out = ArrayList<ModelInfo>()
        var token: String? = null
        for (page in 0 until 6) {
            val q = "?pageSize=1000" + (token?.let { "&pageToken=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
            val resp = try {
                http.execute(HttpRequest.get(cfg.endpoint(cfg.modelsPath ?: "/models") + q, cfg.requestHeaders() + ("Accept" to "application/json"), 30_000))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { throw ErrorMapper.fromThrowable(e) }
            if (!resp.ok) throw ErrorMapper.fromHttp(resp.status, resp.text(), resp.headers)
            val json = resp.json().asObject ?: throw ProviderException(ErrorKind.INVALID_RESPONSE, "Model list was not a JSON object")
            for (el in json.getArray("models") ?: JsonArray(emptyList())) {
                val o = el.asObject ?: continue
                val name = o.getString("name") ?: continue
                val methods = o.getArray("supportedGenerationMethods")?.mapNotNull { it.asString }
                val chat = methods == null || "generateContent" in methods
                out.add(
                    ModelInfo(
                        id = name.removePrefix("models/"),
                        displayName = o.getString("displayName") ?: name.removePrefix("models/"),
                        description = o.getString("description")?.takeIf { it.isNotBlank() },
                        contextWindow = o.getInt("inputTokenLimit"),
                        maxOutputTokens = o.getInt("outputTokenLimit"),
                        tools = Tri.UNKNOWN,
                        vision = Tri.UNKNOWN,
                        streaming = Tri.YES,
                        isChat = chat && looksLikeChatModel(name),
                    ),
                )
            }
            token = json.getString("nextPageToken")?.takeIf { it.isNotEmpty() } ?: break
        }
        out.distinctBy { it.id }.sortedBy { it.id }
    }

    // ---- request building -------------------------------------------------------------------------------

    /** Gemini accepts an OpenAPI subset: drop keywords it rejects. */
    fun sanitizeSchema(el: JsonElement): JsonElement = when (el) {
        is JsonObject -> JsonObject(
            el.filterKeys { it !in setOf("additionalProperties", "\$schema", "\$id", "\$ref", "\$defs", "definitions", "default", "examples", "title") }
                .mapValues { (k, v) -> if (k == "properties" && v is JsonObject) JsonObject(v.mapValues { sanitizeSchema(it.value) }) else sanitizeSchema(v) },
        )
        is JsonArray -> JsonArray(el.map { sanitizeSchema(it) })
        else -> el
    }

    fun buildBody(cfg: ProviderConfig, req: ChatRequest): JsonObject {
        val system = req.messages.filter { it.role == Role.SYSTEM }.joinToString("\n\n") { it.text }
        val contents = ArrayList<JsonElement>()
        val pending = ArrayList<JsonElement>()
        fun flush() {
            if (pending.isNotEmpty()) { contents.add(Jx.obj("role" to "user", "parts" to JsonArray(ArrayList(pending)))); pending.clear() }
        }
        for (m in req.messages) {
            when (m.role) {
                Role.SYSTEM -> Unit
                Role.TOOL -> {
                    val response = if (m.isError) Jx.obj("error" to m.text) else Jx.obj("result" to m.text)
                    pending.add(Jx.obj("functionResponse" to Jx.obj("name" to (m.toolName ?: "tool"), "response" to response)))
                }
                Role.USER -> {
                    flush()
                    val parts = ArrayList<JsonElement>()
                    for (d in m.documents) parts.add(Jx.obj("inlineData" to Jx.obj("mimeType" to d.mimeType, "data" to d.base64)))
                    for (i in m.images) parts.add(Jx.obj("inlineData" to Jx.obj("mimeType" to i.mimeType, "data" to i.base64)))
                    if (m.text.isNotEmpty() || parts.isEmpty()) parts.add(Jx.obj("text" to m.text.ifEmpty { " " }))
                    contents.add(Jx.obj("role" to "user", "parts" to JsonArray(parts)))
                }
                Role.ASSISTANT -> {
                    flush()
                    val parts = ArrayList<JsonElement>()
                    if (m.text.isNotEmpty()) parts.add(Jx.obj("text" to m.text))
                    for (c in m.toolCalls) {
                        val fc = LinkedHashMap<String, JsonElement>()
                        fc["name"] = JsonPrimitive(c.name)
                        fc["args"] = c.arguments
                        c.extra?.getString("id")?.let { fc["id"] = JsonPrimitive(it) }
                        val part = LinkedHashMap<String, JsonElement>()
                        part["functionCall"] = JsonObject(fc)
                        c.extra?.getString("thoughtSignature")?.let { part["thoughtSignature"] = JsonPrimitive(it) }
                        parts.add(JsonObject(part))
                    }
                    if (parts.isEmpty()) parts.add(Jx.obj("text" to "(no content)"))
                    contents.add(Jx.obj("role" to "model", "parts" to JsonArray(parts)))
                }
            }
        }
        flush()
        val m = LinkedHashMap<String, JsonElement>()
        m["contents"] = JsonArray(contents)
        if (system.isNotBlank()) m["systemInstruction"] = Jx.obj("parts" to Jx.arr(Jx.obj("text" to system)))
        if (req.tools.isNotEmpty()) {
            m["tools"] = Jx.arr(Jx.obj("functionDeclarations" to JsonArray(req.tools.map {
                Jx.obj("name" to it.name, "description" to it.description, "parameters" to sanitizeSchema(it.parameters))
            })))
        }
        val gen = LinkedHashMap<String, JsonElement>()
        req.temperature?.let { gen["temperature"] = JsonPrimitive(it) }
        req.maxTokens?.let { gen["maxOutputTokens"] = JsonPrimitive(it) }
        if (gen.isNotEmpty()) m["generationConfig"] = JsonObject(gen)
        return deepMerge(JsonObject(m), cfg.extraBody)
    }

    // ---- streaming --------------------------------------------------------------------------------------

    override fun stream(cfg: ProviderConfig, req: ChatRequest, http: HttpTransport): Flow<StreamEvent> = channelFlow {
        val body = buildBody(cfg, req)
        val path = cfg.chatPath ?: ("/" + modelPath(req.model) + (if (req.stream) ":streamGenerateContent?alt=sse" else ":generateContent"))
        val headers = cfg.requestHeaders() + ("Accept" to if (req.stream) "text/event-stream" else "application/json")
        val httpReq = HttpRequest.postJson(cfg.endpoint(path), body, headers, req.timeoutMs)
        var sawOutput = false
        try {
            http.open(httpReq) { s ->
                if (s.status !in 200..299) throw ErrorMapper.fromHttp(s.status, s.body.readTextCapped(), s.headers)
                val ct = s.headers["content-type"].orEmpty()
                if (!req.stream || !ct.contains("text/event-stream", ignoreCase = true)) {
                    val text = String(s.body.readLimited(25L * 1024 * 1024), Charsets.UTF_8)
                    val json = Jx.parseOrNull(text)
                    // streamGenerateContent without alt=sse returns a JSON array of chunks
                    val chunks = when (json) { is JsonArray -> json.mapNotNull { it.asObject }; is JsonObject -> listOf(json); else -> throw ProviderException(ErrorKind.INVALID_RESPONSE, "Response was not JSON") }
                    val state = State()
                    for (c in chunks) handleChunk(c, state, this@channelFlow) { sawOutput = true }
                    finish(state, this@channelFlow)
                } else {
                    val reader = SseReader(s.body)
                    val state = State()
                    while (true) {
                        val ev = reader.next() ?: break
                        val json = Jx.parseOrNull(ev.data.trim()) as? JsonObject ?: continue
                        handleChunk(json, state, this@channelFlow) { sawOutput = true }
                    }
                    if (!state.sawChunk) throw ProviderException(ErrorKind.INVALID_RESPONSE, "The stream contained no data")
                    if (state.finishReason == null && state.calls.isEmpty()) throw ProviderException(ErrorKind.STREAM_INTERRUPTED, "The connection closed before the response finished")
                    finish(state, this@channelFlow)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderException) {
            throw e
        } catch (e: Exception) {
            throw ErrorMapper.fromThrowable(e, duringStream = sawOutput)
        }
    }.flowOn(Dispatchers.IO)

    private class State {
        var sawChunk = false
        var finishReason: String? = null
        var usage: TokenUsage? = null
        val calls = ArrayList<ToolCall>()
    }

    private suspend fun handleChunk(json: JsonObject, st: State, out: ProducerScope<StreamEvent>, onOutput: () -> Unit) {
        st.sawChunk = true
        json["error"]?.asObject?.let { e ->
            throw ErrorMapper.fromHttp(e.getInt("code") ?: 400, e.toString())
        }
        json.getObject("promptFeedback")?.getString("blockReason")?.let {
            throw ProviderException(ErrorKind.CONTENT_BLOCKED, "Blocked by the provider ($it)")
        }
        json.getObject("usageMetadata")?.let { u ->
            val p = u.getInt("promptTokenCount")
            val c = u.getInt("candidatesTokenCount")
            val t = u.getInt("totalTokenCount")
            if (p != null || c != null || t != null) st.usage = TokenUsage(p, c, t)
        }
        val cand = json.getArray("candidates")?.firstOrNull()?.asObject ?: return
        cand.getObject("content")?.getArray("parts")?.forEach { pEl ->
            val p = pEl.asObject ?: return@forEach
            val isThought = (p["thought"] as? JsonPrimitive)?.content == "true"
            p.getString("text")?.takeIf { it.isNotEmpty() }?.let {
                onOutput()
                out.send(if (isThought) StreamEvent.ReasoningDelta(it) else StreamEvent.TextDelta(it))
            }
            p.getObject("functionCall")?.let { fc ->
                val name = fc.getString("name") ?: return@let
                val args = fc["args"].asObject ?: JsonObject(emptyMap())
                val extra = LinkedHashMap<String, JsonElement>()
                p.getString("thoughtSignature")?.let { extra["thoughtSignature"] = JsonPrimitive(it) }
                fc.getString("id")?.let { extra["id"] = JsonPrimitive(it) }
                st.calls.add(ToolCall(fc.getString("id") ?: "call_${st.calls.size + 1}", name, args, null, if (extra.isEmpty()) null else JsonObject(extra)))
                onOutput()
            }
        }
        cand.getString("finishReason")?.let { st.finishReason = it }
    }

    private suspend fun finish(st: State, out: ProducerScope<StreamEvent>) {
        for (c in st.calls) out.send(StreamEvent.ToolCallReady(c))
        st.usage?.let { out.send(StreamEvent.Usage(it)) }
        val raw = st.finishReason
        val reason = when {
            st.calls.isNotEmpty() -> FinishReason.TOOL_CALLS
            raw == "STOP" || raw == null -> FinishReason.STOP
            raw == "MAX_TOKENS" -> FinishReason.LENGTH
            raw == "SAFETY" || raw == "RECITATION" || raw == "BLOCKLIST" || raw == "PROHIBITED_CONTENT" -> FinishReason.CONTENT_FILTER
            raw == "MALFORMED_FUNCTION_CALL" -> FinishReason.ERROR
            else -> FinishReason.UNKNOWN
        }
        out.send(StreamEvent.Finished(reason, raw))
    }
}
