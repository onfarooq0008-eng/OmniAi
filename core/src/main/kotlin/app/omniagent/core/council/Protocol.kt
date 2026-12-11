package app.omniagent.core.council

import app.omniagent.core.json.Jx
import app.omniagent.core.json.asArray
import app.omniagent.core.json.asBool
import app.omniagent.core.json.asDouble
import app.omniagent.core.json.asInt
import app.omniagent.core.json.asObject
import app.omniagent.core.json.asString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class FileOp(val op: String, val path: String, val content: String? = null, val baseVersion: Int? = null, val query: String? = null, val versionA: Int? = null, val versionB: Int? = null)

data class Delegation(val to: String, val task: String)

/** What a model answered, after validation. Nothing here is executed; the orchestrator decides what happens. */
data class Reply(
    val type: MessageType?,
    val content: String,
    val replyTo: List<String>,
    val search: List<String>,
    val files: List<FileOp>,
    val delegations: List<Delegation>,
    val vote: Vote?,
    val position: String?,
    val openIssues: List<String>,
    val proposedActions: List<String>,
    val structured: Boolean,
    val problems: List<String> = emptyList(),
)

data class Synthesis(
    val agreedSolution: String,
    val decisions: List<String>,
    val alternatives: List<String>,
    val remainingDisagreements: List<String>,
    val risks: List<String>,
    val plan: List<String>,
    val proposedActions: List<String>,
    val structured: Boolean,
)

object ReplyParser {
    /** Finds the JSON object in a model answer: plain, fenced in ``` or surrounded by prose. */
    fun extractObject(raw: String): JsonObject? {
        val t = raw.trim()
        Jx.parseObject(t)?.let { return it }
        val fence = Regex("```(?:json)?\\s*([\\s\\S]*?)```").findAll(t).map { it.groupValues[1].trim() }
        for (f in fence) Jx.parseObject(f)?.let { return it }
        var start = t.indexOf('{')
        while (start >= 0) {
            val end = t.lastIndexOf('}')
            if (end <= start) break
            Jx.parseObject(t.substring(start, end + 1))?.let { return it }
            start = t.indexOf('{', start + 1)
        }
        return null
    }

    private val FILE_ALIASES = mapOf(
        "read" to "read", "read_project_file" to "read", "create" to "create", "create_project_file" to "create",
        "update" to "update", "update_project_file" to "update", "write" to "update", "delete" to "delete", "delete_project_file" to "delete",
        "list" to "list", "list_project_files" to "list", "mkdir" to "mkdir", "create_project_folder" to "mkdir",
        "search" to "search", "search_project_files" to "search", "compare" to "compare", "compare_file_versions" to "compare",
        "summary" to "summary", "generate_project_summary" to "summary",
    )
    const val MAX_FILE_OPS = 12
    const val MAX_SEARCHES = 3

    private fun strings(e: JsonElement?): List<String> = when (e) {
        is JsonArray -> e.mapNotNull { it.asString?.trim()?.takeIf(String::isNotEmpty) ?: (it.asObject?.let { o -> o["text"].asString ?: o["issue"].asString }) }
        is JsonPrimitive -> e.asString?.trim()?.takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList()
        else -> emptyList()
    }

    private fun parseVote(e: JsonElement?): Vote? {
        val o = e.asObject ?: return null
        val choice = (o["choice"].asString ?: o["proposal"].asString)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val conf = o["confidence"].asDouble?.takeIf { it in 0.0..1.0 }
        val blocking = o["blocking_concern"].asBool ?: o["blocking"].asBool ?: false
        return Vote(choice, conf, o["reason"].asString.orEmpty().take(2000), blocking, (o["blocking_reason"].asString ?: o["concern"].asString)?.take(1000))
    }

    fun parse(raw: String, defaultType: MessageType?): Reply {
        val obj = extractObject(raw)
        if (obj == null || (obj["content"] == null && obj["files"] == null && obj["search"] == null && obj["delegations"] == null && obj["vote"] == null)) {
            return Reply(defaultType, raw.trim(), emptyList(), emptyList(), emptyList(), emptyList(), null, null, emptyList(), emptyList(), false,
                listOf("The model did not answer in the required JSON format; its text is shown as written and no actions were taken from it."))
        }
        val problems = ArrayList<String>()
        val typeRaw = obj["type"].asString
        val type = MessageType.fromWire(typeRaw)
        if (typeRaw != null && type == null) problems.add("Unknown message type '${typeRaw.take(40)}' ignored.")
        val files = ArrayList<FileOp>()
        for (el in obj["files"].asArray.orEmpty()) {
            val f = el.asObject ?: continue
            val op = FILE_ALIASES[(f["op"].asString ?: "").trim().lowercase()]
            if (op == null) { problems.add("Unknown file operation '${(f["op"].asString ?: "").take(40)}' ignored."); continue }
            val path = (f["path"].asString ?: "").trim()
            val needsPath = op !in setOf("list", "summary", "search")
            if (needsPath && path.isEmpty()) { problems.add("File operation $op without a path ignored."); continue }
            files.add(FileOp(op, path, f["content"].asString, f["base_version"].asInt, f["query"].asString, f["version_a"].asInt, f["version_b"].asInt))
        }
        if (files.size > MAX_FILE_OPS) problems.add("Only the first $MAX_FILE_OPS file operations are used (${files.size} requested).")
        val dels = obj["delegations"].asArray.orEmpty().mapNotNull {
            val d = it.asObject ?: return@mapNotNull null
            val to = d["to"].asString?.trim().orEmpty(); val task = d["task"].asString?.trim().orEmpty()
            if (to.isEmpty() || task.isEmpty()) null else Delegation(to, task)
        }
        val searches = strings(obj["search"]).map { it.take(200) }
        if (searches.size > MAX_SEARCHES) problems.add("Only the first $MAX_SEARCHES search requests are used.")
        val pos = obj["position"].asString?.trim()?.lowercase()?.replace(' ', '_')?.takeIf { it in setOf("accept", "accept_with_concerns", "reject") }
        return Reply(
            type, (obj["content"].asString ?: "").trim(), strings(obj["reply_to"]).take(10), searches.take(MAX_SEARCHES), files.take(MAX_FILE_OPS), dels.take(12),
            parseVote(obj["vote"]), pos, strings(obj["open_issues"]).take(10), strings(obj["proposed_actions"]).take(10), true, problems,
        )
    }

    fun parseSynthesis(raw: String): Synthesis {
        val o = extractObject(raw)
        if (o == null || o["agreed_solution"] == null) return Synthesis(raw.trim(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), false)
        return Synthesis(
            o["agreed_solution"].asString.orEmpty().trim(), strings(o["decisions"]), strings(o["alternatives"]), strings(o["remaining_disagreements"]),
            strings(o["risks"]), strings(o["implementation_plan"]), strings(o["proposed_actions"]), true,
        )
    }
}
