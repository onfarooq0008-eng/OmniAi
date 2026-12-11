package app.omniagent.core.provider

import app.omniagent.core.http.HttpRequest
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.http.SseReader
import app.omniagent.core.http.readLimited
import app.omniagent.core.http.readTextCapped
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asBool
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

/** Anthropic Messages API (https://api.anthropic.com/v1/messages). */
class AnthropicAdapter : ProviderAdapter {
    override val protocol: String = Protocols.ANTHROPIC

    override suspend fun listModels(cfg: ProviderConfig, http: HttpTransport): List<ModelInfo> = retrying {
        val out = ArrayList<ModelInfo>()
        var after: String? = null
        for (page in 0 until 5) {
            val q = "?limit=1000" + (after?.let { "&after_id=$it" } ?: "")
            val resp = try {
                http.execute(HttpRequest.get(cfg.endpoint(cfg.modelsPath ?: "/models") + q, cfg.requestHeaders() + ("Accept" to "application/json"), 30_000))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { throw ErrorMapper.fromThrowable(e) }
            if (!resp.ok) throw ErrorMapper.fromHttp(resp.status, resp.text(), resp.headers)
            val json = resp.json().asObject ?: throw ProviderException(ErrorKind.INVALID_RESPONSE, "Model list was not a JSON object")
            val data = json.getArray("data") ?: throw ProviderException(ErrorKind.INVALID_RESPONSE, "Model list had no data array")
            for (el in data) {
                val o = el.asObject ?: continue
                val id = o.getString("id") ?: continue
                val caps = o.getObject("capabilities")
                out.add(
                    ModelInfo(
                        id = id,
                        displayName = o.getString("display_name") ?: id,
                        contextWindow = o.getInt("max_input_tokens"),
                        maxOutputTokens = o.getInt("max_tokens"),
                        tools = Tri.UNKNOWN,
                        vision = caps?.getObject("image_input")?.get("supported")?.asBool?.let { Tri.of(it) } ?: Tri.UNKNOWN,
                        streaming = Tri.YES,
                    ),
                )
            }
            if (json["has_more"].asBool != true) break
            after = json.getString("last_id") ?: break
        }
        out
    }

    // ---- request building -------------------------------------------------------------------------------

    private fun userBlocks(m: ChatMessage): JsonArray {
        val blocks = ArrayList<JsonElement>()
        for (d in m.documents) {
            blocks.add(Jx.obj("type" to "document", "title" to d.name, "source" to Jx.obj("type" to "base64", "media_type" to d.mimeType, "data" to d.base64)))
        }
        for (i in m.images) {
            blocks.add(Jx.obj("type" to "image", "source" to Jx.obj("type" to "base64", "media_type" to i.mimeType, "data" to i.base64)))
        }
        if (m.text.isNotEmpty() || blocks.isEmpty()) blocks.add(Jx.obj("type" to "text", "text" to m.text.ifEmpty { " " }))
        return JsonArray(blocks)
    }

    fun buildBody(cfg: ProviderConfig, req: ChatRequest, stream: Boolean): JsonObject {
        val system = req.messages.filter { it.role == Role.SYSTEM }.joinToString("\n\n") { it.text }
        val messages = ArrayList<JsonElement>()
        val pendingResults = ArrayList<JsonElement>()
        fun flushResults() {
            if (pendingResults.isNotEmpty()) {
                messages.add(Jx.obj("role" to "user", "content" to JsonArray(ArrayList(pendingResults))))
                pendingResults.clear()
            }
        }
        for (m in req.messages) {
            when (m.role) {
                Role.SYSTEM -> Unit
                Role.TOOL -> pendingResults.add(
                    Jx.obj("type" to "tool_result", "tool_use_id" to (m.toolCallId ?: ""), "content" to m.text.ifEmpty { "(empty result)" }, "is_error" to (if (m.isError) true else null)),
                )
                Role.USER -> { flushResults(); messages.add(Jx.obj("role" to "user", "content" to userBlocks(m))) }
                Role.ASSISTANT -> {
                    flushResults()
                    val blocks = ArrayList<JsonElement>()
                    if (m.text.isNotEmpty()) blocks.add(Jx.obj("type" to "text", "text" to m.text))
                    for (c in m.toolCalls) blocks.add(Jx.obj("type" to "tool_use", "id" to c.id, "name" to c.name, "input" to c.arguments))
                    if (blocks.isEmpty()) blocks.add(Jx.obj("type" to "text", "text" to "(no content)"))
                    messages.add(Jx.obj("role" to "assistant", "content" to JsonArray(blocks)))
                }
            }
        }
        flushResults()
        val m = LinkedHashMap<String, JsonElement>()
        m["model"] = JsonPrimitive(req.model)
        m["max_tokens"] = JsonPrimitive(req.maxTokens ?: 8192)
        if (system.isNotBlank()) m["system"] = JsonPrimitive(system)
        m["messages"] = JsonArray(messages)
        if (stream) m["stream"] = JsonPrimitive(true)
        if (req.tools.isNotEmpty()) {
            m["tools"] = JsonArray(req.tools.map { Jx.obj("name" to it.name, "description" to it.description, "input_schema" to it.parameters) })
        }
        req.temperature?.let { m["temperature"] = JsonPrimitive(it) }
        return deepMerge(JsonObject(m), cfg.extraBody)
    }

    // ---- streaming --------------------------------------------------------------------------------------

    override fun stream(cfg: ProviderConfig, req: ChatRequest, http: HttpTransport): Flow<StreamEvent> = channelFlow {
        val body = buildBody(cfg, req, req.stream)
        val headers = cfg.requestHeaders() + ("Accept" to if (req.stream) "text/event-stream" else "application/json")
        val httpReq = HttpRequest.postJson(cfg.endpoint(cfg.chatPath ?: "/messages"), body, headers, req.timeoutMs)
        var sawOutput = false
        try {
            http.open(httpReq) { s ->
                if (s.status !in 200..299) throw ErrorMapper.fromHttp(s.status, s.body.readTextCapped(), s.headers)
                val ct = s.headers["content-type"].orEmpty()
                if (!req.stream || !ct.contains("text/event-stream", ignoreCase = true)) {
                    val text = String(s.body.readLimited(25L * 1024 * 1024), Charsets.UTF_8)
                    for (ev in parseMessage(text)) { sawOutput = true; send(ev) }
                } else {
                    consume(SseReader(s.body), this@channelFlow) { sawOutput = true }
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

    private class Block(val type: String, val id: String?, val name: String?) { val json = StringBuilder() }

    private suspend fun consume(reader: SseReader, out: ProducerScope<StreamEvent>, onOutput: () -> Unit) {
        val blocks = HashMap<Int, Block>()
        var inputTokens: Int? = null
        var outputTokens: Int? = null
        var stop: String? = null
        var finished = false
        var toolCount = 0
        while (true) {
            val ev = reader.next() ?: break
            val data = ev.data.trim()
            if (data.isEmpty()) continue
            val json = Jx.parseOrNull(data) as? JsonObject ?: continue
            when (json.getString("type") ?: ev.event) {
                "message_start" -> {
                    val u = json.getObject("message")?.getObject("usage")
                    inputTokens = listOfNotNull(u?.getInt("input_tokens"), u?.getInt("cache_creation_input_tokens"), u?.getInt("cache_read_input_tokens")).takeIf { it.isNotEmpty() }?.sum()
                    outputTokens = u?.getInt("output_tokens") ?: outputTokens
                }
                "content_block_start" -> {
                    val idx = json.getInt("index") ?: 0
                    val cb = json.getObject("content_block")
                    blocks[idx] = Block(cb?.getString("type") ?: "text", cb?.getString("id"), cb?.getString("name"))
                    cb?.getString("text")?.takeIf { it.isNotEmpty() }?.let { onOutput(); out.send(StreamEvent.TextDelta(it)) }
                }
                "content_block_delta" -> {
                    val idx = json.getInt("index") ?: 0
                    val d = json.getObject("delta") ?: continue
                    when (d.getString("type")) {
                        "text_delta" -> d.getString("text")?.takeIf { it.isNotEmpty() }?.let { onOutput(); out.send(StreamEvent.TextDelta(it)) }
                        "thinking_delta" -> d.getString("thinking")?.takeIf { it.isNotEmpty() }?.let { onOutput(); out.send(StreamEvent.ReasoningDelta(it)) }
                        "input_json_delta" -> { blocks[idx]?.json?.append(d.getString("partial_json") ?: ""); onOutput() }
                        else -> Unit
                    }
                }
                "content_block_stop" -> {
                    val b = blocks.remove(json.getInt("index") ?: 0)
                    if (b != null && b.type == "tool_use" && b.name != null) {
                        val (args, err) = parseToolArguments(b.json.toString())
                        toolCount++
                        out.send(StreamEvent.ToolCallReady(ToolCall(b.id ?: "toolu_$toolCount", b.name, args, err)))
                    }
                }
                "message_delta" -> {
                    stop = json.getObject("delta")?.getString("stop_reason") ?: stop
                    json.getObject("usage")?.getInt("output_tokens")?.let { outputTokens = it }
                    json.getObject("usage")?.getInt("input_tokens")?.let { if (inputTokens == null) inputTokens = it }
                }
                "message_stop" -> { finished = true }
                "error" -> {
                    val e = json.getObject("error")
                    throw ErrorMapper.fromStreamError(e?.getString("type"), e?.getString("message"))
                }
                else -> Unit
            }
            if (finished) break
        }
        if (!finished) throw ProviderException(ErrorKind.STREAM_INTERRUPTED, "The connection closed before the response finished")
        if (inputTokens != null || outputTokens != null) {
            val total = if (inputTokens != null && outputTokens != null) inputTokens!! + outputTokens!! else null
            out.send(StreamEvent.Usage(TokenUsage(inputTokens, outputTokens, total)))
        }
        out.send(StreamEvent.Finished(mapStop(stop, toolCount > 0), stop))
    }

    private fun mapStop(raw: String?, hadTools: Boolean): FinishReason = when (raw) {
        "end_turn", "stop_sequence" -> if (hadTools) FinishReason.TOOL_CALLS else FinishReason.STOP
        "tool_use" -> FinishReason.TOOL_CALLS
        "max_tokens" -> FinishReason.LENGTH
        "refusal" -> FinishReason.CONTENT_FILTER
        null -> if (hadTools) FinishReason.TOOL_CALLS else FinishReason.STOP
        else -> if (hadTools) FinishReason.TOOL_CALLS else FinishReason.UNKNOWN
    }

    /** A complete (non-streaming) message body. */
    fun parseMessage(text: String): List<StreamEvent> {
        val json = Jx.parseOrNull(text) as? JsonObject ?: throw ProviderException(ErrorKind.INVALID_RESPONSE, "Response was not a JSON object")
        if (json.getString("type") == "error") {
            val e = json.getObject("error")
            throw ErrorMapper.fromStreamError(e?.getString("type"), e?.getString("message"))
        }
        val events = ArrayList<StreamEvent>()
        var tools = 0
        for (el in json.getArray("content") ?: throw ProviderException(ErrorKind.INVALID_RESPONSE, "Response had no content")) {
            val b = el.asObject ?: continue
            when (b.getString("type")) {
                "text" -> b.getString("text")?.takeIf { it.isNotEmpty() }?.let { events.add(StreamEvent.TextDelta(it)) }
                "thinking" -> b.getString("thinking")?.takeIf { it.isNotEmpty() }?.let { events.add(StreamEvent.ReasoningDelta(it)) }
                "tool_use" -> {
                    tools++
                    val input = b["input"].asObject ?: JsonObject(emptyMap())
                    events.add(StreamEvent.ToolCallReady(ToolCall(b.getString("id") ?: "toolu_$tools", b.getString("name") ?: continue, input)))
                }
            }
        }
        val u = json.getObject("usage")
        val inT = u?.getInt("input_tokens")
        val outT = u?.getInt("output_tokens")
        if (inT != null || outT != null) events.add(StreamEvent.Usage(TokenUsage(inT, outT, if (inT != null && outT != null) inT + outT else null)))
        val raw = json.getString("stop_reason")
        events.add(StreamEvent.Finished(mapStop(raw, tools > 0), raw))
        return events
    }
}
