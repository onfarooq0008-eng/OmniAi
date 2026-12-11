package app.omniagent.core

import app.omniagent.core.json.Jx
import app.omniagent.core.json.getArray
import app.omniagent.core.json.getObject
import app.omniagent.core.json.getString
import app.omniagent.core.provider.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class OpenAiCompatTest {
    private val adapter = OpenAiCompatAdapter()
    private fun cfg(s: MockServer, key: String = "sk-test-secret-key-123456") = ProviderConfig("p", "Test", Protocols.OPENAI, s.baseUrl + "/v1", key, streamUsage = true)
    private fun req(tools: List<ToolSpec> = emptyList()) = ChatRequest("m1", listOf(ChatMessage.system("sys"), ChatMessage.user("hi")), tools)

    @Test fun streamsTextReasoningAndUsage() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/v1/chat/completions", Reply(200, ": keep-alive\n\n" + sse(
                """{"choices":[{"delta":{"reasoning_content":"think"}}]}""",
                """{"choices":[{"delta":{"content":"Hel"}}]}""",
                """{"choices":[{"delta":{"content":"lo"},"finish_reason":"stop"}]}""",
                """{"choices":[],"usage":{"prompt_tokens":5,"completion_tokens":2,"total_tokens":7,"cost":0.001}}""",
                "[DONE]"), "text/event-stream"))
            val ev = adapter.stream(cfg(s), req(), testTransport()).toList()
            assertEquals("Hello", ev.filterIsInstance<StreamEvent.TextDelta>().joinToString("") { it.text })
            assertEquals("think", ev.filterIsInstance<StreamEvent.ReasoningDelta>().single().text)
            val u = ev.filterIsInstance<StreamEvent.Usage>().single().usage
            assertEquals(7, u.totalTokens); assertEquals(0.001, u.costUsd!!, 1e-9)
            assertEquals(FinishReason.STOP, ev.filterIsInstance<StreamEvent.Finished>().single().reason)
            val sent = Jx.parseObject(s.requests.single().body)!!
            assertEquals(true, (sent["stream"] as kotlinx.serialization.json.JsonPrimitive).content.toBoolean())
            assertEquals("Bearer sk-test-secret-key-123456", s.requests.single().headers["authorization"])
        }
    }

    @Test fun assemblesToolCallsFromFragments() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/v1/chat/completions", Reply(200, sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"write_file","arguments":"{\"path\":\"a."}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"txt\"}"}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":1,"id":"c2","function":{"name":"bad","arguments":"{oops"}}]},"finish_reason":"tool_calls"}]}""",
                "[DONE]"), "text/event-stream"))
            val ev = adapter.stream(cfg(s), req(), testTransport()).toList()
            val calls = ev.filterIsInstance<StreamEvent.ToolCallReady>().map { it.call }
            assertEquals(2, calls.size)
            assertEquals("a.txt", calls[0].arguments.getString("path")); assertNull(calls[0].argumentsError)
            assertNotNull(calls[1].argumentsError)
            assertEquals(FinishReason.TOOL_CALLS, ev.filterIsInstance<StreamEvent.Finished>().single().reason)
        }
    }

    @Test fun handlesNonStreamingServer() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/v1/chat/completions", Reply(200, """{"choices":[{"message":{"content":"plain"},"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":1}}"""))
            val ev = adapter.stream(cfg(s), req(), testTransport()).toList()
            assertEquals("plain", ev.filterIsInstance<StreamEvent.TextDelta>().single().text)
        }
    }

    @Test fun mapsHttpErrors() = runBlocking {
        val cases = mapOf(401 to ErrorKind.INVALID_API_KEY, 402 to ErrorKind.INSUFFICIENT_CREDITS, 404 to ErrorKind.MODEL_NOT_FOUND, 429 to ErrorKind.RATE_LIMITED)
        for ((status, kind) in cases) MockServer().use { s ->
            s.route("POST", "/v1/chat/completions", Reply(status, """{"error":{"message":"nope"}}"""))
            val e = try { adapter.stream(cfg(s), req(), testTransport()).toList(); null } catch (e: ProviderException) { e }
            assertEquals("status $status", kind, e!!.kind)
        }
        assertEquals(ErrorKind.INSUFFICIENT_CREDITS, ErrorMapper.fromHttp(429, """{"error":{"code":"insufficient_quota","message":"You exceeded your current quota"}}""").kind)
        assertEquals(ErrorKind.TOOLS_UNSUPPORTED, ErrorMapper.fromHttp(400, """{"error":{"message":"This model does not support tools"}}""").kind)
        assertEquals(ErrorKind.CONTEXT_TOO_LONG, ErrorMapper.fromHttp(400, """{"error":{"message":"maximum context length is 8192 tokens"}}""").kind)
    }

    @Test fun truncatedStreamIsInterrupted() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/v1/chat/completions", Reply(200, sse("""{"choices":[{"delta":{"content":"par"}}]}"""), "text/event-stream"))
            val e = try { adapter.stream(cfg(s), req(), testTransport()).toList(); null } catch (e: ProviderException) { e }
            assertEquals(ErrorKind.STREAM_INTERRUPTED, e!!.kind)
        }
    }

    @Test fun inStreamErrorIsMapped() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/v1/chat/completions", Reply(200, sse("""{"error":{"message":"Provider returned error","code":502}}"""), "text/event-stream"))
            val e = try { adapter.stream(cfg(s), req(), testTransport()).toList(); null } catch (e: ProviderException) { e }
            assertEquals(ErrorKind.SERVER_ERROR, e!!.kind)
        }
    }

    @Test fun parsesOpenRouterModelsAndNeverInventsCapabilities() = runBlocking {
        MockServer().use { s ->
            s.route("GET", "/v1/models", Reply(200, """{"data":[
              {"id":"a/b","name":"B","context_length":32000,"supported_parameters":["tools","temperature"],"architecture":{"input_modalities":["text","image"]},"pricing":{"prompt":"0.000001","completion":"0.000002"}},
              {"id":"nvidia/plain","owned_by":"nvidia"},
              {"id":"x/text-embedding-3","name":"E"}]}"""))
            val m = adapter.listModels(cfg(s), testTransport()).associateBy { it.id }
            assertEquals(Tri.YES, m["a/b"]!!.tools); assertEquals(Tri.YES, m["a/b"]!!.vision); assertEquals(32000, m["a/b"]!!.contextWindow)
            assertEquals(1.0, m["a/b"]!!.promptPricePerMTok!!, 1e-9)
            assertEquals(Tri.UNKNOWN, m["nvidia/plain"]!!.tools); assertEquals(Tri.UNKNOWN, m["nvidia/plain"]!!.vision); assertNull(m["nvidia/plain"]!!.contextWindow)
            assertFalse(m["x/text-embedding-3"]!!.isChat)
        }
    }

    @Test fun connectionTestRequiresRealChatWhenListIsPublic() = runBlocking {
        MockServer().use { s ->
            s.route("GET", "/v1/models", Reply(200, """{"data":[{"id":"m1"}]}"""))
            s.route("POST", "/v1/chat/completions", Reply(401, """{"detail":"Authentication failed"}"""))
            val r = adapter.testConnection(cfg(s), "m1", testTransport())
            assertFalse(r.ok); assertEquals(ErrorKind.INVALID_API_KEY, r.error!!.kind)
            val noModel = adapter.testConnection(cfg(s), null, testTransport())
            assertTrue(noModel.ok); assertFalse("list alone must not claim the key was verified", noModel.authVerified)
        }
        MockServer().use { s ->
            s.route("GET", "/v1/models", Reply(200, """{"data":[{"id":"m1"}]}"""))
            s.route("POST", "/v1/chat/completions", Reply(200, sse("""{"choices":[{"delta":{"content":"OK"},"finish_reason":"stop"}]}""", "[DONE]"), "text/event-stream"))
            val r = adapter.testConnection(cfg(s), "m1", testTransport())
            assertTrue(r.ok); assertTrue(r.authVerified)
        }
    }

    @Test fun openRouterKeyCheckUsesKeyEndpoint() = runBlocking {
        MockServer().use { s ->
            s.route("GET", "/v1/key", Reply(401, """{"error":{"message":"No auth credentials found","code":401}}"""))
            s.route("GET", "/v1/models", Reply(200, """{"data":[{"id":"m1"}]}"""))
            val r = adapter.testConnection(cfg(s).copy(keyCheckPath = "/key"), null, testTransport())
            assertFalse(r.ok); assertEquals(ErrorKind.INVALID_API_KEY, r.error!!.kind)
        }
    }

    @Test fun configNeverPrintsKey() {
        val c = ProviderConfig("p", "n", Protocols.OPENAI, "https://x", "sk-supersecret-value-000000")
        assertFalse(c.toString().contains("supersecret"))
    }

    @Test fun retriesRetryableErrorsBeforeOutput() = runBlocking {
        MockServer().use { s ->
            var n = 0
            s.route("POST", "/v1/chat/completions") { n++; if (n < 3) Reply(503, """{"error":{"message":"busy"}}""", headers = mapOf("Retry-After" to "0")) else Reply(200, sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}""", "[DONE]"), "text/event-stream") }
            val ev = streamWithRetry(2, 1) { adapter.stream(cfg(s), req(), testTransport()) }.toList()
            assertEquals(3, n); assertEquals("ok", ev.filterIsInstance<StreamEvent.TextDelta>().single().text)
        }
    }
}

class AnthropicTest {
    private val adapter = AnthropicAdapter()
    @Test fun streamsTextToolUseAndUsage() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/v1/messages", Reply(200,
                sse("""{"type":"message_start","message":{"usage":{"input_tokens":10,"output_tokens":1}}}""", event = "message_start") +
                sse("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""") +
                sse("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hi"}}""") +
                sse("""{"type":"content_block_stop","index":0}""") +
                sse("""{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"tu1","name":"read_file","input":{}}}""") +
                sse("""{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"path\":"}}""") +
                sse("""{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"\"a.txt\"}"}}""") +
                sse("""{"type":"content_block_stop","index":1}""") +
                sse("""{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":20}}""") +
                sse("""{"type":"message_stop"}"""), "text/event-stream"))
            val cfg = ProviderConfig("a", "A", Protocols.ANTHROPIC, s.baseUrl + "/v1", "k-secret-123456", "x-api-key", "")
            val req = ChatRequest("claude-x", listOf(ChatMessage.system("S"), ChatMessage.user("q"),
                ChatMessage(Role.ASSISTANT, "", toolCalls = listOf(ToolCall("t0", "read_file", Jx.obj("path" to "z")))),
                ChatMessage(Role.TOOL, "content", toolCallId = "t0", toolName = "read_file")), listOf(ToolSpec("read_file", "d", Jx.obj("type" to "object"))))
            val ev = adapter.stream(cfg, req, testTransport()).toList()
            assertEquals("Hi", ev.filterIsInstance<StreamEvent.TextDelta>().single().text)
            val call = ev.filterIsInstance<StreamEvent.ToolCallReady>().single().call
            assertEquals("a.txt", call.arguments.getString("path")); assertEquals("tu1", call.id)
            assertEquals(30, ev.filterIsInstance<StreamEvent.Usage>().single().usage.totalTokens)
            assertEquals(FinishReason.TOOL_CALLS, ev.filterIsInstance<StreamEvent.Finished>().single().reason)
            val r = s.requests.single()
            assertEquals("k-secret-123456", r.headers["x-api-key"]); assertEquals("2023-06-01", r.headers["anthropic-version"])
            val body = Jx.parseObject(r.body)!!
            assertEquals("S", body.getString("system")); assertNotNull(body["max_tokens"])
            val msgs = body.getArray("messages")!!
            val last = (msgs.last() as JsonObject)
            assertEquals("user", last.getString("role"))
            assertEquals("tool_result", (last.getArray("content")!![0] as JsonObject).getString("type"))
        }
    }

    @Test fun errorEventAndHttpErrors() = runBlocking {
        assertEquals(ErrorKind.INSUFFICIENT_CREDITS, ErrorMapper.fromHttp(400, """{"type":"error","error":{"type":"invalid_request_error","message":"Your credit balance is too low to access the Anthropic API."}}""").kind)
        assertEquals(ErrorKind.SERVER_ERROR, ErrorMapper.fromStreamError("overloaded_error", "Overloaded").kind)
    }
}

class GeminiTest {
    private val adapter = GeminiAdapter()
    @Test fun streamsFunctionCallAndReplaysThoughtSignature() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/v1beta/models/gem-1:streamGenerateContent", Reply(200, sse(
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"Working"}]}}]}""",
                """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"write_file","args":{"path":"a"}},"thoughtSignature":"SIG123"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":4,"candidatesTokenCount":3,"totalTokenCount":7}}"""), "text/event-stream"))
            val cfg = ProviderConfig("g", "G", Protocols.GEMINI, s.baseUrl + "/v1beta", "AIzaSyFAKEKEYFAKEKEYFAKEKEY12345", "x-goog-api-key", "")
            val tool = ToolSpec("write_file", "d", Jx.obj("type" to "object", "additionalProperties" to false, "properties" to Jx.obj("path" to Jx.obj("type" to "string"))))
            val ev = adapter.stream(cfg, ChatRequest("gem-1", listOf(ChatMessage.system("S"), ChatMessage.user("go")), listOf(tool)), testTransport()).toList()
            val call = ev.filterIsInstance<StreamEvent.ToolCallReady>().single().call
            assertEquals("SIG123", call.extra!!.getString("thoughtSignature"))
            assertEquals(FinishReason.TOOL_CALLS, ev.filterIsInstance<StreamEvent.Finished>().single().reason)
            assertEquals("AIzaSyFAKEKEYFAKEKEYFAKEKEY12345", s.requests.single().headers["x-goog-api-key"])
            assertFalse("key must not be in the URL", s.requests.single().path.contains("AIza"))
            assertTrue(s.requests.single().path.contains("alt=sse"))
            assertFalse(s.requests.single().body.contains("additionalProperties"))
            // replay
            val body = adapter.buildBody(cfg, ChatRequest("gem-1", listOf(ChatMessage.user("go"), ChatMessage(Role.ASSISTANT, "", toolCalls = listOf(call)), ChatMessage(Role.TOOL, "done", toolCallId = call.id, toolName = "write_file"))))
            val parts = (body.getArray("contents")!![1] as JsonObject).getArray("parts")!![0] as JsonObject
            assertEquals("SIG123", parts.getString("thoughtSignature"))
            val resp = ((body.getArray("contents")!![2] as JsonObject).getArray("parts")!![0] as JsonObject).getObject("functionResponse")!!
            assertEquals("write_file", resp.getString("name"))
        }
    }

    @Test fun errorMapping() {
        assertEquals(ErrorKind.INVALID_API_KEY, ErrorMapper.fromHttp(400, """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}""").kind)
        assertEquals(ErrorKind.RATE_LIMITED, ErrorMapper.fromHttp(429, """{"error":{"code":429,"message":"Too many requests","status":"RESOURCE_EXHAUSTED"}}""").kind)
    }
}
