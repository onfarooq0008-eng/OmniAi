package app.omniagent.core

import app.omniagent.core.agent.*
import app.omniagent.core.provider.*
import app.omniagent.core.tools.WorkspaceTools
import app.omniagent.core.workspace.Workspace
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

/** Whole stack over real HTTP: provider adapter + SSE parser + engine + permission gate + workspace tool. */
class EndToEndTest {
    @Test fun streamedToolCallWritesFileThenAnswers() = runBlocking {
        MockServer().use { s ->
            var n = 0
            s.route("POST", "/v1/chat/completions") { r ->
                n++
                if (n == 1) Reply(200, sse(
                    """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"write_file","arguments":"{\"path\":\"index.html\","}}]}}]}""",
                    """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"content\":\"<h1>Hi</h1>\"}"}}]}}]}""",
                    """{"choices":[{"delta":{},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}""", "[DONE]"), "text/event-stream")
                else {
                    assertTrue("tool result must be sent back", r.body.contains("\"role\":\"tool\"") && r.body.contains("index.html"))
                    Reply(200, sse("""{"choices":[{"delta":{"content":"Created index.html"}}]}""", """{"choices":[{"delta":{},"finish_reason":"stop"}]}""", "[DONE]"), "text/event-stream")
                }
            }
            val ws = Workspace(Files.createTempDirectory("e2e").toFile())
            val cfg = ProviderConfig("p", "Mock", Protocols.OPENAI, s.baseUrl + "/v1", "sk-test-key-123456")
            val engine = AgentEngine(ProviderRegistry(), testTransport(), MapPermissionStore(), null, retryBaseDelayMs = 1)
            val ev = engine.run(AgentRequest("t", cfg, "m", listOf(ChatMessage.user("make a page")), "SYS", WorkspaceTools.all(), ToolContext("t", "p", ws))).toList()
            assertEquals("<h1>Hi</h1>", ws.readText("index.html").content.trim())
            assertTrue(ev.last() is AgentEvent.Finished)
            assertEquals(EndReason.COMPLETED, (ev.last() as AgentEvent.Finished).reason)
            assertTrue(ev.any { it is AgentEvent.UsageReported })
            assertTrue(s.requests.all { it.headers["authorization"] == "Bearer sk-test-key-123456" })
        }
    }
}
