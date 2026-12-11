package app.omniagent.core.agent

import app.omniagent.core.json.Jx
import app.omniagent.core.json.asBool
import app.omniagent.core.json.asDouble
import app.omniagent.core.json.asInt
import app.omniagent.core.json.asObject
import app.omniagent.core.json.asString
import app.omniagent.core.provider.ToolSpec
import app.omniagent.core.workspace.FileChange
import app.omniagent.core.workspace.Workspace
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The three permission categories from the spec. */
enum class ToolRisk(val label: String) {
    READ("Read-only"),
    WORKSPACE_WRITE("Changes your project"),
    EXTERNAL("External or consequential"),
}

enum class ToolPolicy { ASK, ALLOW, DENY }

data class ToolMeta(
    val spec: ToolSpec,
    val title: String,
    val risk: ToolRisk,
    /** "workspace", "planning", "web", "github", "mcp:<server id>"... */
    val group: String,
    /** Connector that must be connected for the tool to exist ("github", "web", "mcp:<id>"). */
    val requiredConnector: String? = null,
    val defaultPolicy: ToolPolicy = when (risk) {
        ToolRisk.READ -> ToolPolicy.ALLOW
        ToolRisk.WORKSPACE_WRITE -> ToolPolicy.ALLOW
        ToolRisk.EXTERNAL -> ToolPolicy.ASK
    },
    /** Built-in external tools can never be set to "always allow": they need approval every time. */
    val canAutoApprove: Boolean = risk != ToolRisk.EXTERNAL,
    /** Output comes from outside the app (web, repo, MCP server) and is wrapped as untrusted data. */
    val untrustedOutput: Boolean = false,
    val destructive: Boolean = false,
    val defaultEnabled: Boolean = true,
) {
    val name: String get() = spec.name
}

data class ToolResult(
    val content: String,
    val isError: Boolean = false,
    /** Content that came from outside (web page, repository...). The engine wraps it and taints the task. */
    val untrusted: Boolean = false,
    val changes: List<FileChange> = emptyList(),
    /** Project paths worth surfacing as artifacts (e.g. index.html). */
    val artifactPaths: List<String> = emptyList(),
) {
    companion object {
        fun ok(text: String, changes: List<FileChange> = emptyList(), untrusted: Boolean = false, artifacts: List<String> = emptyList()) =
            ToolResult(text, false, untrusted, changes, artifacts)

        fun error(text: String) = ToolResult(text, true)
    }
}

enum class PlanStatus { PENDING, IN_PROGRESS, DONE, FAILED }
data class PlanStep(val title: String, val status: PlanStatus)

class PlanState {
    @Volatile var version: Int = 0
        private set
    @Volatile var steps: List<PlanStep> = emptyList()
        private set

    fun update(newSteps: List<PlanStep>) { steps = newSteps; version++ }
}

class ToolContext(
    val taskId: String,
    val projectId: String?,
    val workspace: Workspace?,
    val plan: PlanState = PlanState(),
    /** Terminal/log sink. Callers must pass already-redacted text. */
    val log: (String) -> Unit = {},
    /** True when the project holds imported content (ZIP, GitHub): file reads are then treated as untrusted data. */
    val untrustedProjectContent: Boolean = false,
) {
    fun requireWorkspace(): Workspace = workspace ?: throw ToolInputException("This tool needs a project. Open or create a project first.")
}

/** Thrown by tools for problems the model can fix; the message goes back to the model verbatim. */
class ToolInputException(message: String) : Exception(message)

interface Tool {
    val meta: ToolMeta
    suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult

    /** One-line description of what this call will do, shown in approval prompts. */
    fun describe(args: JsonObject): String = meta.title
}

class ToolRegistry(tools: List<Tool> = emptyList()) {
    private val map = LinkedHashMap<String, Tool>()

    init { tools.forEach { register(it) } }

    fun register(tool: Tool) {
        require(NAME.matches(tool.meta.name)) { "Invalid tool name '${tool.meta.name}'" }
        map[tool.meta.name] = tool
    }

    fun unregisterGroup(group: String) { map.values.removeAll { it.meta.group == group } }
    fun get(name: String): Tool? = map[name]
    fun all(): List<Tool> = map.values.toList()

    companion object {
        val NAME = Regex("^[A-Za-z_][A-Za-z0-9_]{0,63}$")
    }
}

// ---- schema DSL & argument access -------------------------------------------------------------------------

class SchemaBuilder {
    private val props = LinkedHashMap<String, JsonElement>()
    private val required = ArrayList<String>()

    private fun add(name: String, type: String, desc: String, req: Boolean, extra: Map<String, Any?> = emptyMap()) {
        val m = LinkedHashMap<String, Any?>()
        m["type"] = type
        m["description"] = desc
        m.putAll(extra)
        props[name] = Jx.from(m)
        if (req) required.add(name)
    }

    fun string(name: String, desc: String, required: Boolean = false, enum: List<String>? = null) =
        add(name, "string", desc, required, if (enum != null) mapOf("enum" to enum) else emptyMap())

    fun integer(name: String, desc: String, required: Boolean = false) = add(name, "integer", desc, required)
    fun number(name: String, desc: String, required: Boolean = false) = add(name, "number", desc, required)
    fun boolean(name: String, desc: String, required: Boolean = false) = add(name, "boolean", desc, required)

    fun array(name: String, desc: String, items: JsonObject, required: Boolean = false) =
        add(name, "array", desc, required, mapOf("items" to items))

    fun objectArg(name: String, desc: String, required: Boolean = false) = add(name, "object", desc, required)

    fun build(): JsonObject = Jx.obj(
        "type" to "object",
        "properties" to JsonObject(props),
        "required" to if (required.isEmpty()) null else JsonArray(required.map { JsonPrimitive(it) }),
    )
}

fun objectSchema(block: SchemaBuilder.() -> Unit): JsonObject = SchemaBuilder().apply(block).build()

fun toolSpec(name: String, description: String, block: SchemaBuilder.() -> Unit = {}) = ToolSpec(name, description, objectSchema(block))

object ArgValidator {
    /** Returns human-readable problems; empty when the arguments satisfy the schema (lenient about "5" vs 5). */
    fun validate(schema: JsonObject, args: JsonObject): List<String> {
        val problems = ArrayList<String>()
        val props = schema["properties"].asObject
        val required = (schema["required"] as? JsonArray)?.mapNotNull { it.asString } ?: emptyList()
        for (r in required) {
            val v = args[r]
            if (v == null || v is JsonNull) problems.add("missing required argument '$r'")
        }
        if (props != null) {
            for ((name, value) in args) {
                val def = props[name].asObject ?: continue
                if (value is JsonNull) continue
                checkType(name, def, value, problems)
            }
        }
        return problems
    }

    private fun checkType(name: String, def: JsonObject, value: JsonElement, out: MutableList<String>) {
        val type = def["type"].asString
        val ok = when (type) {
            "string" -> value is JsonPrimitive
            "integer" -> value is JsonPrimitive && (value.asInt != null || value.asString?.trim()?.toIntOrNull() != null)
            "number" -> value is JsonPrimitive && (value.asDouble != null || value.asString?.trim()?.toDoubleOrNull() != null)
            "boolean" -> value is JsonPrimitive && (value.asBool != null)
            "array" -> value is JsonArray
            "object" -> value is JsonObject
            else -> true
        }
        if (!ok) { out.add("argument '$name' must be of type $type"); return }
        val enum = (def["enum"] as? JsonArray)?.mapNotNull { it.asString }
        if (enum != null && value is JsonPrimitive && value.asString !in enum) out.add("argument '$name' must be one of ${enum.joinToString()}")
    }
}

fun JsonObject.reqString(name: String): String {
    val v = this[name]
    if (v == null || v is JsonNull) throw ToolInputException("Missing required argument '$name'")
    return (v as? JsonPrimitive)?.content ?: throw ToolInputException("Argument '$name' must be a string")
}

fun JsonObject.optString(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
fun JsonObject.optInt(name: String): Int? = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.asInt ?: it.content.trim().toIntOrNull() }
fun JsonObject.optBool(name: String): Boolean? = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.asBool
fun JsonObject.optArray(name: String): JsonArray? = this[name] as? JsonArray
fun JsonObject.optObject(name: String): JsonObject? = this[name] as? JsonObject
