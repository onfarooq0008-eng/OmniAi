package app.omniagent.core.provider

import app.omniagent.core.http.HttpRequest
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.http.SseReader
import app.omniagent.core.http.readLimited
import app.omniagent.core.http.readTextCapped
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asArray
import app.omniagent.core.json.asBool
import app.omniagent.core.json.asDouble
import app.omniagent.core.json.asInt
import app.omniagent.core.json.asObject
import app.omniagent.core.json.asString
import app.omniagent.core.json.getArray
import app.omniagent.core.json.getDouble
import app.omniagent.core.json.getInt
import app.omniagent.core.json.getObject
import app.omniagent.core.json.getPath
import app.omniagent.core.json.getString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * OpenAI "chat completions" wire format. Used for OpenAI, OpenRouter, NVIDIA NIM, Groq, Mistral, DeepSeek, xAI,
 * Together, vLLM/Ollama gateways and any custom endpoint that speaks it.
 */
class OpenAiCompatAdapter : ProviderAdapter {
    override val protocol: String = Protocols.OPENAI

    override suspend fun listModels(cfg: ProviderConfig, http: HttpTransport): List<ModelInfo> = retrying {
        val req = HttpRequest.get(cfg.endpoint(cfg.modelsPath ?: "/models"), cfg.requestHeaders() + ("Accept" to "application/json"), 30_000)
        val resp = try { http.execute(req) } catch (e: CancellationException) { throw e } catch (e: Exception) { throw ErrorMapper.fromThrowable(e) }
        if (!resp.ok) throw ErrorMapper.fromHttp(resp.status, resp.text(), resp.headers)
        parseModels(resp.json())
    }

    fun parseModels(json: JsonElement?): List<ModelInfo> {
        val items = (json as? JsonObject)?.getArray("data") ?: (json as? JsonObject)?.getArray("models") ?: (json as? JsonArray)
            ?: throw ProviderException(ErrorKind.INVALID_RESPONSE, "Model list had an unexpected shape")
        return items.mapNotNull { el ->
            val o = el.asObject ?: return@mapNotNull null
            val id = o.getString("id") ?: o.getString("name") ?: return@mapNotNull null
            val ctx = listOf("context_length", "context_window", "max_model_len", "max_context_length", "max_input_tokens")
                .firstNotNullOfOrNull { o.getInt(it) } ?: o.getObject("top_provider")?.getInt("context_length")
            val params = o.getArray("supported_parameters")?.mapNotNull { it.asString }
            val inputs = o.getObject("architecture")?.getArray("input_modalities")?.mapNotNull { it.asString }
            val caps = o.getObject("capabilities")
            val tools = when {
                params != null -> Tri.of("tools" in params)
                caps?.get("function_calling") != null -> Tri.of(caps["function_calling"].asBool)
                else -> Tri.UNKNOWN
            }
            val vision = when {
                inputs != null -> Tri.of("image" in inputs)
                caps?.get("vision") != null -> Tri.of(caps["vision"].asBool)
                else -> Tri.UNKNOWN
            }
            val pricing = o.getObject("pricing")
            fun perMTok(key: String): Double? = pricing?.get(key).let { it.asString?.toDoubleOrNull() ?: it.asDouble }?.let { it * 1_000_000 }
            ModelInfo(
                id = id,
                displayName = o.getString("name")?.takeIf { it.isNotBlank() } ?: id,
                description = o.getString("description")?.takeIf { it.isNotBlank() },
                contextWindow = ctx,
                maxOutputTokens = o.getObject("top_provider")?.getInt("max_completion_tokens"),
                tools = tools,
                vision = vision,
                streaming = Tri.UNKNOWN,
                isChat = looksLikeChatModel(id),
                promptPricePerMTok = perMTok("prompt"),
                completionPricePerMTok = perMTok("completion"),
                ownedBy = o.getString("owned_by"),
            )
        }.distinctBy { it.id }.sortedBy { it.id.lowercase() }
    }

    // ---- request building -------------------------------------------------------------------------------

    fun messageJson(m: ChatMessage): JsonObject = when (m.role) {
        Role.SYSTEM -> Jx.obj("role" to "system", "content" to m.text)
        Role.USER -> {
            if (m.images.isEmpty() && m.documents.isEmpty()) Jx.obj("role" to "user", "content" to m.text)
            else {
                val parts = ArrayList<JsonElement>()
                if (m.text.isNotEmpty()) parts.add(Jx.obj("type" to "text", "text" to m.text))
                for (i in m.images) parts.add(Jx.obj("type" to "image_url", "image_url" to Jx.obj("url" to "data:${i.mimeType};base64,${i.base64}")))
                for (d in m.documents) parts.add(Jx.obj("type" to "file", "file" to Jx.obj("filename" to d.name, "file_data" to "data:${d.mimeType};base64,${d.base64}")))
                Jx.obj("role" to "user", "content" to JsonArray(parts))
            }
        }
        Role.ASSISTANT -> {
            val calls = m.toolCalls.map {
                Jx.obj("id" to it.id, "type" to "function", "function" to Jx.obj("name" to it.name, "arguments" to it.arguments.toString()))
            }
            if (calls.isEmpty()) Jx.obj("role" to "assistant", "content" to m.text)
            else Jx.obj("role" to "assistant", "content" to m.text, "tool_calls" to JsonArray(calls))
        }
        Role.TOOL -> Jx.obj("role" to "tool", "tool_call_id" to (m.toolCallId ?: ""), "content" to m.text)
    }

    fun buildBody(cfg: ProviderConfig, req: ChatRequest, stream: Boolean): JsonObject {
        val m = LinkedHashMap<String, JsonElement>()
        m["model"] = JsonPrimitive(req.model)
        m["messages"] = JsonArray(req.messages.map { messageJson(it) })
        if (stream) {
            m["stream"] = JsonPrimitive(true)
            if (cfg.streamUsage) m["stream_options"] = Jx.obj("include_usage" to true)
        }
        if (req.tools.isNotEmpty()) {
            m["tools"] = JsonArray(req.tools.map {
                Jx.obj("type" to "function", "function" to Jx.obj("name" to it.name, "description" to it.description, "parameters" to it.parameters))
            })
        }
        req.temperature?.let { m["temperature"] = JsonPrimitive(it) }
        req.maxTokens?.let { m[cfg.maxTokensParam] = JsonPrimitive(it) }
        return deepMerge(JsonObject(m), cfg.extraBody)
    }

    // ---- streaming --------------------------------------------------------------------------------------

    override fun stream(cfg: ProviderConfig, req: ChatRequest, http: HttpTransport): Flow<StreamEvent> = channelFlow {
        try {
            run(cfg, req, req.stream, http)
        } catch (e: ProviderException) {
            // Some servers reject stream=true for certain models. Retry once without streaming.
            if (req.stream && e.kind == ErrorKind.BAD_REQUEST && e.detail.contains("stream", ignoreCase = true)) run(cfg, req, false, http) else throw e
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun ProducerScope<StreamEvent>.run(cfg: ProviderConfig, req: ChatRequest, stream: Boolean, http: HttpTransport) {
        val body = buildBody(cfg, req, stream)
        val headers = cfg.requestHeaders() + ("Accept" to if (stream) "text/event-stream" else "application/json")
        val httpReq = HttpRequest.postJson(cfg.endpoint(cfg.chatPath ?: "/chat/completions"), body, headers, req.timeoutMs)
        var sawOutput = false
        try {
            http.open(httpReq) { s ->
                if (s.status !in 200..299) throw ErrorMapper.fromHttp(s.status, s.body.readTextCapped(), s.headers)
                val contentType = s.headers["content-type"].orEmpty()
                if (!stream || !contentType.contains("text/event-stream", ignoreCase = true)) {
                    val text = String(s.body.readLimited(25L * 1024 * 1024), Charsets.UTF_8)
                    if (contentType.contains("text/event-stream", ignoreCase = true) || text.trimStart().startsWith("data:")) {
                        consumeSse(SseReader(text.byteInputStream()), this@run) { sawOutput = true }
                    } else {
                        for (ev in parseCompletion(text)) { sawOutput = true; send(ev) }
                    }
                } else {
                    consumeSse(SseReader(s.body), this@run) { sawOutput = true }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderException) {
            throw e
        } catch (e: Exception) {
            throw ErrorMapper.fromThrowable(e, duringStream = sawOutput)
        }
    }

    private class CallBuilder {
        var id: String = ""
        val name = StringBuilder()
        val args = StringBuilder()
    }

    private suspend fun consumeSse(reader: SseReader, out: ProducerScope<StreamEvent>, onOutput: () -> Unit) {
        val calls = java.util.TreeMap<Int, CallBuilder>()
        var finish: String? = null
        var usage: TokenUsage? = null
        var done = false
        var anyChunk = false
        var autoIndex = 0
        while (true) {
            val ev = reader.next() ?: break
            val data = ev.data.trim()
            if (data.isEmpty()) continue
            if (data == "[DONE]") { done = true; break }
            val json = Jx.parseOrNull(data) as? JsonObject ?: continue
            anyChunk = true
            json["error"]?.let { err ->
                val eo = err.asObject
                throw ErrorMapper.fromStreamError(eo?.getString("type") ?: eo?.getString("code"), eo?.getString("message") ?: err.asString, eo?.getInt("code"))
            }
            parseUsage(json["usage"])?.let { usage = it }
            val choice = json.getArray("choices")?.firstOrNull()?.asObject ?: continue
            val delta = choice.getObject("delta") ?: choice.getObject("message")
            if (delta != null) {
                delta.getString("content")?.takeIf { it.isNotEmpty() }?.let { onOutput(); out.send(StreamEvent.TextDelta(it)) }
                (delta.getString("reasoning_content") ?: delta.getString("reasoning"))?.takeIf { it.isNotEmpty() }
                    ?.let { onOutput(); out.send(StreamEvent.ReasoningDelta(it)) }
                delta.getArray("tool_calls")?.forEach { tcEl ->
                    val tc = tcEl.asObject ?: return@forEach
                    val fn = tc.getObject("function")
                    val explicitIndex = tc.getInt("index")
                    val id = tc.getString("id")?.takeIf { it.isNotEmpty() }
                    val index = explicitIndex ?: if (id != null || calls.isEmpty()) autoIndex++ else calls.lastKey()
                    val b = calls.getOrPut(index) { CallBuilder() }
                    if (id != null && b.id.isEmpty()) b.id = id
                    fn?.getString("name")?.let { b.name.append(it) }
                    fn?.getString("arguments")?.let { b.args.append(it) }
                    onOutput()
                }
            }
            choice.getString("finish_reason")?.let { finish = it }
        }
        if (!done && finish == null && !anyChunk) throw ProviderException(ErrorKind.INVALID_RESPONSE, "The stream contained no data")
        if (!done && finish == null) throw ProviderException(ErrorKind.STREAM_INTERRUPTED, "The connection closed before the response finished")
        emitFinal(out, calls.values.toList(), usage, finish)
    }

    private suspend fun emitFinal(out: ProducerScope<StreamEvent>, builders: List<CallBuilder>, usage: TokenUsage?, finish: String?) {
        var n = 0
        for (b in builders) {
            if (b.name.isEmpty()) continue
            val (args, err) = parseToolArguments(b.args.toString())
            n++
            out.send(StreamEvent.ToolCallReady(ToolCall(b.id.ifEmpty { "call_$n" }, b.name.toString(), args, err)))
        }
        usage?.let { if (!it.isEmpty) out.send(StreamEvent.Usage(it)) }
        out.send(StreamEvent.Finished(mapFinish(finish, n > 0), finish))
    }

    private fun mapFinish(raw: String?, hadTools: Boolean): FinishReason = when (raw) {
        "stop", "end_turn" -> if (hadTools) FinishReason.TOOL_CALLS else FinishReason.STOP
        "length", "max_tokens" -> FinishReason.LENGTH
        "tool_calls", "function_call", "tool_use" -> FinishReason.TOOL_CALLS
        "content_filter" -> FinishReason.CONTENT_FILTER
        "error" -> FinishReason.ERROR
        null -> if (hadTools) FinishReason.TOOL_CALLS else FinishReason.STOP
        else -> if (hadTools) FinishReason.TOOL_CALLS else FinishReason.UNKNOWN
    }

    fun parseUsage(el: JsonElement?): TokenUsage? {
        val o = el.asObject ?: return null
        val u = TokenUsage(
            promptTokens = o.getInt("prompt_tokens") ?: o.getInt("input_tokens"),
            completionTokens = o.getInt("completion_tokens") ?: o.getInt("output_tokens"),
            totalTokens = o.getInt("total_tokens"),
            costUsd = o.getDouble("cost"),
        )
        return if (u.isEmpty) null else u
    }

    /** A complete (non-streaming) chat completion body. */
    fun parseCompletion(text: String): List<StreamEvent> {
        val json = Jx.parseOrNull(text) as? JsonObject ?: throw ProviderException(ErrorKind.INVALID_RESPONSE, "Response was not a JSON object")
        json["error"]?.let { err ->
            val eo = err.asObject
            throw ErrorMapper.fromStreamError(eo?.getString("type"), eo?.getString("message") ?: err.asString, eo?.getInt("code"))
        }
        val choice = json.getArray("choices")?.firstOrNull()?.asObject
            ?: throw ProviderException(ErrorKind.INVALID_RESPONSE, "Response had no choices")
        val msg = choice.getObject("message") ?: throw ProviderException(ErrorKind.INVALID_RESPONSE, "Choice had no message")
        val events = ArrayList<StreamEvent>()
        (msg.getString("reasoning_content") ?: msg.getString("reasoning"))?.takeIf { it.isNotEmpty() }?.let { events.add(StreamEvent.ReasoningDelta(it)) }
        val content = msg["content"]
        val textOut = when (content) {
            is JsonPrimitive -> if (content is JsonNull) null else content.content
            is JsonArray -> content.mapNotNull { it.asObject?.getString("text") }.joinToString("")
            else -> null
        }
        textOut?.takeIf { it.isNotEmpty() }?.let { events.add(StreamEvent.TextDelta(it)) }
        var n = 0
        msg.getArray("tool_calls")?.forEach { tcEl ->
            val tc = tcEl.asObject ?: return@forEach
            val fn = tc.getObject("function") ?: return@forEach
            val name = fn.getString("name") ?: return@forEach
            val argsEl = fn["arguments"]
            val (args, err) = if (argsEl is JsonObject) argsEl to null else parseToolArguments(argsEl.asString)
            n++
            events.add(StreamEvent.ToolCallReady(ToolCall(tc.getString("id")?.takeIf { it.isNotEmpty() } ?: "call_$n", name, args, err)))
        }
        parseUsage(json["usage"])?.let { events.add(StreamEvent.Usage(it)) }
        val raw = choice.getString("finish_reason")
        events.add(StreamEvent.Finished(mapFinish(raw, n > 0), raw))
        return events
    }
}
