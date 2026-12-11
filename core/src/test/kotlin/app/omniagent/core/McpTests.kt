package app.omniagent.core

import app.omniagent.core.agent.ToolContext
import app.omniagent.core.json.Jx
import app.omniagent.core.json.getObject
import app.omniagent.core.mcp.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class McpTest {
    @Test fun modernProtocolHeadersMetaAndParamMirroring() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/mcp") { r ->
                if (r.body.contains("tools/list")) Reply(200, """{"jsonrpc":"2.0","id":1,"result":{"tools":[
                  {"name":"get_weather","description":"d","inputSchema":{"type":"object","properties":{"region":{"type":"string","x-mcp-header":"Region"}}}},
                  {"name":"bad","inputSchema":{"type":"object","properties":{"a":{"type":"object","x-mcp-header":"A"}}}}]}}""")
                else Reply(200, sse("""{"jsonrpc":"2.0","id":2,"result":{"content":[{"type":"text","text":"sunny"},{"type":"image","data":"x"}]}}"""), "text/event-stream")
            }
            val c = McpClient(testTransport(), s.baseUrl + "/mcp", { mapOf("Authorization" to "Bearer t") })
            val tools = c.listTools()
            assertEquals(listOf("get_weather"), tools.map { it.name })
            val r = c.callTool(tools[0], Jx.obj("region" to "Zürich"))
            assertTrue(r.text.startsWith("sunny")); assertTrue(r.text.contains("image content omitted")); assertFalse(r.isError)
            assertEquals(McpClient.Mode.MODERN, c.mode)
            val call = s.requests[1]
            assertEquals("2026-07-28", call.headers["mcp-protocol-version"]); assertEquals("tools/call", call.headers["mcp-method"])
            assertEquals("get_weather", call.headers["mcp-name"]); assertEquals("Bearer t", call.headers["authorization"])
            assertTrue(call.headers["mcp-param-region"]!!.startsWith("=?base64?"))
            assertTrue(call.body.contains("io.modelcontextprotocol/clientInfo"))
        }
    }

    @Test fun fallsBackToLegacySessionProtocol() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/mcp") { r ->
                when {
                    r.headers["mcp-method"] != null -> Reply(400, """{"error":"unsupported"}""")
                    r.body.contains("\"initialize\"") -> Reply(200, """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","serverInfo":{"name":"old","version":"1"}}}""", headers = mapOf("Mcp-Session-Id" to "S1"))
                    r.body.contains("notifications/initialized") -> Reply(202, "")
                    else -> { assertEquals("S1", r.headers["mcp-session-id"]); Reply(200, """{"jsonrpc":"2.0","id":3,"result":{"tools":[{"name":"t","inputSchema":{"type":"object"}}]}}""") }
                }
            }
            val c = McpClient(testTransport(), s.baseUrl + "/mcp")
            assertEquals(1, c.listTools().size)
            assertEquals(McpClient.Mode.LEGACY, c.mode)
        }
    }

    @Test fun authAndErrorsAreReported() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/mcp", Reply(401, "")) 
            val e = runCatching { McpClient(testTransport(), s.baseUrl + "/mcp").listTools() }.exceptionOrNull()
            assertTrue(e is McpException && e.message!!.contains("authentication"))
        }
        assertEquals("=?base64?", McpClient.encodeHeaderValue(" x").take(9))
        assertEquals("abc", McpClient.encodeHeaderValue("abc"))
        assertNull(McpClient.headerAnnotations(Jx.obj("properties" to Jx.obj("a" to Jx.obj("type" to "string", "x-mcp-header" to "bad name")))))
    }

    @Test fun toolWrapperIsDisabledExternalAndUntrusted() = runBlocking {
        val t = McpTool(McpClient(testTransport(), "http://x"), "srv1", "Srv", McpToolDef("do it!", "desc", Jx.obj("type" to "object")))
        assertTrue(t.meta.name.matches(Regex("^[A-Za-z0-9_]{1,64}$")))
        assertFalse(t.meta.defaultEnabled); assertTrue(t.meta.untrustedOutput)
    }
}
