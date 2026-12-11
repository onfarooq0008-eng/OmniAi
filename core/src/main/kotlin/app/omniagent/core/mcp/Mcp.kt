package app.omniagent.core.mcp

import app.omniagent.core.agent.*
import app.omniagent.core.http.HttpRequest
import app.omniagent.core.http.HttpResponse
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.http.NetworkException
import app.omniagent.core.http.SseReader
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asObject
import app.omniagent.core.json.asString
import app.omniagent.core.json.getArray
import app.omniagent.core.json.getInt
import app.omniagent.core.json.getObject
import app.omniagent.core.json.getString
import app.omniagent.core.provider.ToolSpec
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream
import java.util.Base64

class McpException(message: String, val status: Int? = null) : Exception(message)

data class McpToolDef(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    /** argument name -> HTTP header suffix, from `x-mcp-header` annotations (spec 2026-07-28). */
    val headerParams: Map<String, String> = emptyMap(),
)

data class McpCallResult(val text: String, val isError: Boolean)

/**
 * Remote MCP client over Streamable HTTP. Speaks the stateless 2026-07-28 protocol first and falls back to the
 * legacy session-based protocol (initialize + Mcp-Session-Id) when the server does not understand it.
 * Not supported (reported as errors, never faked): server-initiated requests, sampling, elicitation, multi-round-trip input.
 */
class McpClient(
    private val http: HttpTransport,
    private val url: String,
    private val headers: () -> Map<String, String> = { emptyMap() },
    private val clientName: String = "OmniAgent-AI",
    private val clientVersion: String = "1.0",
) {
    enum class Mode { UNKNOWN, MODERN, LEGACY }

    var mode: Mode = Mode.UNKNOWN
        private set
    var serverInfo: String? = null
        private set
    private var nextId = 1
    private var sessionId: String? = null
    private var legacyReady = false
    private var legacyVersion: String = LEGACY_VERSION

    companion object {
        const val MODERN_VERSION = "2026-07-28"
        const val LEGACY_VERSION = "2025-06-18"
        private val TOKEN = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")

        /** Header value encoding: plain ASCII is sent as-is, everything else as =?base64?...?=. */
        fun encodeHeaderValue(v: String): String {
            val plain = v.isNotEmpty() && v.all { it.code in 0x20..0x7e } && v == v.trim() && !v.startsWith("=?base64?")
            return if (plain) v else "=?base64?" + Base64.getEncoder().encodeToString(v.toByteArray(Charsets.UTF_8)) + "?="
        }

        /** Returns the annotated header map, or null if any annotation is invalid (the tool must then be excluded). */
        fun headerAnnotations(schema: JsonObject): Map<String, String>? {
            val props = schema.getObject("properties") ?: return emptyMap()
            val out = LinkedHashMap<String, String>()
            val seen = HashSet<String>()
            for ((arg, def) in props) {
                val d = def.asObject ?: continue
                val h = d["x-mcp-header"] ?: continue
                val name = (h as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                if (!TOKEN.matches(name) || !seen.add(name.lowercase())) return null
                val type = d.getString("type")
                if (type != "string" && type != "number" && type != "integer" && type != "boolean") return null
                out[arg] = name
            }
            return out
        }
    }

    // ---- public API ----------------------------------------------------------------------------------------

    suspend fun listTools(): List<McpToolDef> {
        val out = ArrayList<McpToolDef>()
        var cursor: String? = null
        repeat(20) {
            val res = rpc("tools/list", if (cursor == null) emptyMap() else mapOf("cursor" to cursor), null)
            res.getArray("tools")?.forEach { t ->
                val o = t.asObject ?: return@forEach
                val name = o.getString("name") ?: return@forEach
                val schema = o.getObject("inputSchema") ?: Jx.obj("type" to "object")
                val ann = headerAnnotations(schema) ?: return@forEach
                out.add(McpToolDef(name, o.getString("description") ?: o.getString("title") ?: "", schema, ann))
            }
            cursor = res.getString("nextCursor")
            if (cursor == null) return out
        }
        return out
    }

    suspend fun callTool(tool: McpToolDef, args: JsonObject): McpCallResult {
        val hdr = LinkedHashMap<String, String>()
        for ((arg, h) in tool.headerParams) {
            val v = args[arg]
            if (v == null || v is JsonNull) continue
            val s = (v as? JsonPrimitive)?.content ?: continue
            hdr["Mcp-Param-$h"] = encodeHeaderValue(s)
        }
        val res = rpc("tools/call", mapOf("name" to tool.name, "arguments" to args), tool.name, hdr)
        if (res.containsKey("inputRequests")) return McpCallResult("This tool asked for extra input (sampling or elicitation), which this app does not support.", true)
        val parts = res.getArray("content")?.map { c ->
            val o = c.asObject
            when (o?.getString("type")) {
                "text" -> o.getString("text") ?: ""
                "resource" -> o.getObject("resource")?.getString("text") ?: "[embedded resource: ${o.getObject("resource")?.getString("uri")}]"
                "resource_link" -> "[resource link: ${o.getString("uri")}]"
                else -> "[${o?.getString("type") ?: "unknown"} content omitted: not displayable here]"
            }
        } ?: emptyList()
        var text = parts.joinToString("\n")
        if (text.isBlank()) res["structuredContent"]?.let { text = it.toString() }
        val isError = (res["isError"] as? JsonPrimitive)?.content == "true"
        return McpCallResult(text.ifBlank { "(no content returned)" }, isError)
    }

    // ---- transport -----------------------------------------------------------------------------------------

    private suspend fun rpc(method: String, params: Map<String, Any?>, name: String?, extra: Map<String, String> = emptyMap()): JsonObject {
        if (mode == Mode.UNKNOWN || mode == Mode.MODERN) {
            val r = post(modernBody(method, params), modernHeaders(method, name) + extra)
            if (mode == Mode.MODERN || isModernAnswer(r)) {
                mode = Mode.MODERN
                return result(r)
            }
            mode = Mode.LEGACY
            initLegacy()
        }
        if (!legacyReady) initLegacy()
        return result(post(legacyBody(method, params), legacyHeaders() + extra))
    }

    private fun modernBody(method: String, params: Map<String, Any?>): JsonObject {
        val meta = Jx.obj(
            "io.modelcontextprotocol/protocolVersion" to MODERN_VERSION,
            "io.modelcontextprotocol/clientInfo" to Jx.obj("name" to clientName, "version" to clientVersion),
            "io.modelcontextprotocol/clientCapabilities" to Jx.obj(),
        )
        val p = LinkedHashMap<String, Any?>(params); p["_meta"] = meta
        return Jx.obj("jsonrpc" to "2.0", "id" to nextId++, "method" to method, "params" to Jx.from(p))
    }

    private fun modernHeaders(method: String, name: String?): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        h["MCP-Protocol-Version"] = MODERN_VERSION
        h["Mcp-Method"] = method
        if (name != null && method in setOf("tools/call", "resources/read", "prompts/get")) h["Mcp-Name"] = encodeHeaderValue(name)
        return h
    }

    private fun legacyBody(method: String, params: Map<String, Any?>) =
        Jx.obj("jsonrpc" to "2.0", "id" to nextId++, "method" to method, "params" to Jx.from(params))

    private fun legacyHeaders(): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        h["MCP-Protocol-Version"] = legacyVersion
        sessionId?.let { h["Mcp-Session-Id"] = it }
        return h
    }

    private suspend fun post(body: JsonObject, extra: Map<String, String>): HttpResponse {
        val h = LinkedHashMap<String, String>()
        h["Accept"] = "application/json, text/event-stream"
        h.putAll(headers())
        h.putAll(extra)
        return try { http.execute(HttpRequest.postJson(url, body, h, 60_000)) }
        catch (e: NetworkException) { throw McpException("Could not reach the MCP server: ${e.message}") }
    }

    /** True when the server demonstrably speaks the modern protocol (success, or a recognizable modern JSON-RPC error). */
    private fun isModernAnswer(r: HttpResponse): Boolean {
        if (r.ok) return true
        if (r.status in setOf(401, 403)) return true // auth problems are not protocol problems
        if (r.status !in setOf(400, 404, 405)) return true
        val o = Jx.parseObject(r.text()) ?: return false
        val err = o.getObject("error") ?: return false
        val code = err.getInt("code")
        if (code == -32020) return true
        if (err.getString("message")?.contains("UnsupportedProtocolVersion", true) == true) return false
        return r.status == 404 && code == -32601
    }

    private suspend fun initLegacy() {
        val init = legacyBody("initialize", mapOf("protocolVersion" to LEGACY_VERSION, "capabilities" to Jx.obj(), "clientInfo" to Jx.obj("name" to clientName, "version" to clientVersion)))
        val r = post(init, mapOf("MCP-Protocol-Version" to LEGACY_VERSION))
        val res = result(r)
        legacyVersion = res.getString("protocolVersion") ?: LEGACY_VERSION
        serverInfo = res.getObject("serverInfo")?.let { "${it.getString("name")} ${it.getString("version") ?: ""}".trim() }
        sessionId = r.header("mcp-session-id")
        post(Jx.obj("jsonrpc" to "2.0", "method" to "notifications/initialized"), legacyHeaders())
        legacyReady = true
    }

    private fun result(r: HttpResponse): JsonObject {
        if (r.status == 401) throw McpException("The MCP server requires authentication (HTTP 401). Add a bearer token for this server. OAuth sign-in for MCP is not supported yet.", 401)
        if (r.status == 403) throw McpException("The MCP server refused access (HTTP 403).", 403)
        val type = (r.header("content-type") ?: "").lowercase()
        val msg: JsonObject? = if (type.contains("text/event-stream")) {
            val reader = SseReader(ByteArrayInputStream(r.body))
            var found: JsonObject? = null
            while (true) {
                val ev = reader.next() ?: break
                val o = Jx.parseObject(ev.data) ?: continue
                if (o.containsKey("result") || o.containsKey("error")) found = o
            }
            found
        } else Jx.parseObject(r.text())
        if (msg == null) {
            if (!r.ok) throw McpException("MCP server answered HTTP ${r.status}", r.status)
            throw McpException("The MCP server sent a response that is not JSON-RPC")
        }
        msg.getObject("error")?.let { throw McpException("MCP error ${it.getInt("code") ?: ""}: ${it.getString("message") ?: "unknown"}", r.status) }
        if (!r.ok) throw McpException("MCP server answered HTTP ${r.status}", r.status)
        return msg.getObject("result") ?: throw McpException("MCP response had no result")
    }
}

/** Wraps one MCP server tool as an agent tool. Disabled by default: the user reviews the tool list first. */
class McpTool(
    private val client: McpClient,
    private val serverId: String,
    private val serverName: String,
    private val def: McpToolDef,
) : Tool {
    override val meta = ToolMeta(
        ToolSpec(toolName(serverId, def.name), "[$serverName] ${def.description}".take(1000), def.inputSchema),
        def.name, ToolRisk.EXTERNAL, "mcp:$serverId", requiredConnector = "mcp:$serverId",
        canAutoApprove = true, untrustedOutput = true, defaultEnabled = false,
    )

    override fun describe(args: JsonObject) = "$serverName: ${def.name}(${args.toString().take(120)})"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val r = try { client.callTool(def, args) } catch (e: McpException) { return ToolResult.error(e.message ?: "MCP call failed") }
        return if (r.isError) ToolResult(r.text, true, untrusted = true) else ToolResult.ok(r.text, untrusted = true)
    }

    companion object {
        fun toolName(serverId: String, tool: String): String {
            val s = ("mcp_" + serverId.take(12) + "_" + tool).replace(Regex("[^A-Za-z0-9_]"), "_")
            return s.take(64)
        }
    }
}
