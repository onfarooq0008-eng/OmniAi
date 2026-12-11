package app.omniagent.core.council

import app.omniagent.core.workspace.ChangeSource
import app.omniagent.core.workspace.LineDiff
import app.omniagent.core.workspace.Workspace
import app.omniagent.core.workspace.WorkspaceException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ReviewState { PENDING, APPROVED, REJECTED }

data class FileVersionRec(val version: Int, val by: String?, val round: Int, val content: String?, val at: Long)

class FileRecord(
    val path: String,
    val taskId: String,
    var createdBy: String?,
    var lastModifiedBy: String?,
    var version: Int,
    var state: ReviewState = ReviewState.PENDING,
    val history: MutableList<FileVersionRec> = ArrayList(),
)

/**
 * The only way council members touch the project. Every operation is validated (path-safe workspace, role permission,
 * size limits), serialised, attributed to a model and versioned. A model can never overwrite what another model changed
 * since it last looked: it gets a conflict instead, and its proposal is kept for the lead and the user.
 * Deleting needs the user's approval. Nothing here executes a file.
 */
class CouncilFiles(
    private val ws: Workspace?,
    private val taskId: String,
    private val approver: (suspend (PendingApproval) -> Boolean)?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private val records: MutableMap<String, FileRecord> = java.util.Collections.synchronizedMap(LinkedHashMap())
    private val conflicts = ArrayList<FileConflict>()
    private val maxHistory = 12

    fun records(): List<FileRecord> = synchronized(records) { records.values.toList() }
    fun conflicts(): List<FileConflict> = synchronized(conflicts) { conflicts.filter { !it.resolved } }
    fun touchedPaths(): List<String> = records().map { it.path }

    fun versionOf(path: String): Int = records[path]?.version ?: 0

    /** Compact table shown to models so they know current versions and owners. */
    fun index(maxEntries: Int = 60): String {
        val rs = records()
        if (rs.isEmpty()) return "(no files changed by the council yet; project files have version 0)"
        return rs.take(maxEntries).joinToString("\n") { "${it.path} @v${it.version} (created by ${it.createdBy ?: "?"}, last changed by ${it.lastModifiedBy ?: "?"}, ${it.state.name.lowercase()})" } +
            if (rs.size > maxEntries) "\n... and ${rs.size - maxEntries} more" else ""
    }

    suspend fun apply(p: Participant, round: Int, op: FileOp, mayWrite: Boolean): FileOpResult = lock.withLock {
        val w = ws ?: return@withLock FileOpResult(p.id, op.op, op.path, false, "This council has no project workspace attached.")
        fun fail(msg: String, conflict: Boolean = false) = FileOpResult(p.id, op.op, op.path, false, msg, conflict = conflict)
        try {
            when (op.op) {
                "list" -> {
                    val entries = w.list(op.path.trim().trim('/'), recursive = true).take(200)
                    FileOpResult(p.id, "list", op.path, true, entries.joinToString("\n") { (if (it.isDirectory) "[dir] " else "") + it.path + (if (!it.isDirectory) " @v${versionOf(it.path)}" else "") }.ifBlank { "(empty)" })
                }
                "summary" -> FileOpResult(p.id, "summary", "", true, "Project tree:\n" + w.tree(120) + "\n\nChanged by the council:\n" + index())
                "search" -> {
                    val q = (op.query ?: op.path).trim()
                    if (q.isEmpty()) return@withLock fail("Empty search query.")
                    val hits = w.search(q, maxResults = 30)
                    FileOpResult(p.id, "search", q, true, if (hits.isEmpty()) "No matches." else hits.joinToString("\n") { "${it.path}:${it.line}: ${it.text.trim().take(160)}" })
                }
                "read" -> {
                    val r = w.readText(op.path, maxChars = 12_000)
                    if (r.isBinary) return@withLock fail("${op.path} is a binary file.")
                    FileOpResult(p.id, "read", r.path, true, "@v${versionOf(r.path)}" + (if (r.truncated) " (truncated)" else "") + "\n" + r.content, versionOf(r.path))
                }
                "compare" -> {
                    val path = w.normalize(op.path)
                    val rec = records[path] ?: return@withLock fail("No council changes recorded for $path.")
                    val a = op.versionA ?: (rec.version - 1).coerceAtLeast(0)
                    val b = op.versionB ?: rec.version
                    val ca = contentAt(rec, a, w, path) ?: return@withLock fail("Version $a of $path is not available.")
                    val cb = contentAt(rec, b, w, path) ?: return@withLock fail("Version $b of $path is not available.")
                    FileOpResult(p.id, "compare", path, true, LineDiff.unified(LineDiff.diff(ca, cb)).ifBlank { "(identical)" }.take(12_000))
                }
                "mkdir" -> {
                    if (!mayWrite) return@withLock fail("Your role may not change files.")
                    w.createFolder(op.path)
                    FileOpResult(p.id, "mkdir", w.normalize(op.path), true, "Folder created.")
                }
                "create" -> {
                    if (!mayWrite) return@withLock fail("Your role may not change files.")
                    val path = w.normalize(op.path)
                    val content = op.content ?: return@withLock fail("create needs \"content\".")
                    if (w.exists(path)) {
                        val rec = records[path]
                        return@withLock if (rec != null) conflict(p, round, path, null, rec, content)
                        else fail("$path already exists in the project. Use update with base_version 0 to change it.")
                    }
                    w.writeText(path, content, ChangeSource.AGENT)
                    val rec = FileRecord(path, taskId, p.label, p.label, 1)
                    rec.history.add(FileVersionRec(0, null, round, null, now()))
                    rec.history.add(FileVersionRec(1, p.label, round, content, now()))
                    records[path] = rec
                    FileOpResult(p.id, "create", path, true, "Created $path @v1.", 1)
                }
                "update" -> {
                    if (!mayWrite) return@withLock fail("Your role may not change files.")
                    val path = w.normalize(op.path)
                    val content = op.content ?: return@withLock fail("update needs \"content\".")
                    if (!w.exists(path)) return@withLock fail("$path does not exist. Use create.")
                    val rec = records[path]
                    val current = rec?.version ?: 0
                    val base = op.baseVersion ?: return@withLock fail("update needs \"base_version\" (current is @v$current).")
                    if (base != current) return@withLock conflict(p, round, path, base, rec, content, current)
                    val before = w.readTextOrNull(path)
                    w.writeText(path, content, ChangeSource.AGENT)
                    val r = rec ?: FileRecord(path, taskId, null, p.label, 0).also {
                        it.history.add(FileVersionRec(0, null, round, before, now())); records[path] = it
                    }
                    r.version = current + 1; r.lastModifiedBy = p.label; r.state = ReviewState.PENDING
                    r.history.add(FileVersionRec(r.version, p.label, round, content, now()))
                    while (r.history.size > maxHistory) r.history.removeAt(1.coerceAtMost(r.history.size - 1))
                    FileOpResult(p.id, "update", path, true, "Updated $path @v${r.version}.", r.version)
                }
                "delete" -> {
                    if (!mayWrite) return@withLock fail("Your role may not change files.")
                    val path = w.normalize(op.path)
                    if (!w.exists(path)) return@withLock fail("$path does not exist.")
                    val ok = approver?.invoke(PendingApproval(p.label, "Delete $path")) ?: false
                    if (!ok) return@withLock fail("Deleting $path needs the user's approval and was not approved, so nothing was deleted.")
                    val before = w.readTextOrNull(path)
                    w.delete(path, ChangeSource.AGENT)
                    val rec = records[path] ?: FileRecord(path, taskId, null, p.label, 0).also { it.history.add(FileVersionRec(0, null, round, before, now())); records[path] = it }
                    rec.version += 1; rec.lastModifiedBy = p.label; rec.state = ReviewState.PENDING
                    rec.history.add(FileVersionRec(rec.version, p.label, round, null, now()))
                    FileOpResult(p.id, "delete", path, true, "Deleted $path (approved by the user).", rec.version)
                }
                else -> fail("Unsupported operation ${op.op}.")
            }
        } catch (e: WorkspaceException) {
            fail(e.message ?: "Rejected by the workspace.")
        }
    }

    private fun conflict(p: Participant, round: Int, path: String, base: Int?, rec: FileRecord?, proposed: String, current: Int = rec?.version ?: 0): FileOpResult {
        val c = FileConflict(path, base, current, rec?.lastModifiedBy, p.label, proposed.take(60_000), round)
        synchronized(conflicts) { conflicts.add(c) }
        return FileOpResult(p.id, "update", path, false,
            "CONFLICT: $path is now @v$current (last changed by ${rec?.lastModifiedBy ?: "someone else"}) but your change was based on ${base?.let { "@v$it" } ?: "a new file"}. Nothing was overwritten; your proposal was kept. Read the file again and resubmit with base_version $current.", current, conflict = true)
    }

    fun lastConflict(path: String): FileConflict? = synchronized(conflicts) { conflicts.lastOrNull { it.path == path } }

    /** Marks conflicts on [path] resolved once someone successfully wrote it afterwards. */
    fun markResolved(path: String) = synchronized(conflicts) {
        for (i in conflicts.indices) if (conflicts[i].path == path && !conflicts[i].resolved) conflicts[i] = conflicts[i].copy(resolved = true)
    }

    private fun contentAt(rec: FileRecord, v: Int, w: Workspace, path: String): String? =
        rec.history.firstOrNull { it.version == v }?.content ?: if (v == rec.version) w.readTextOrNull(path) else null

    fun approve(path: String): Boolean = records[path]?.let { it.state = ReviewState.APPROVED; true } ?: false

    /** Restores the previous version of a file changed by the council (or removes a file the council created). */
    fun reject(path: String): String {
        val w = ws ?: return "No workspace."
        val rec = records[path] ?: return "No council change recorded for $path."
        val prev = rec.history.getOrNull(rec.history.size - 2) ?: return "No earlier version is available."
        return try {
            if (prev.content == null) { if (w.exists(path)) w.delete(path, ChangeSource.RESTORE) } else w.writeText(path, prev.content, ChangeSource.RESTORE)
            rec.state = ReviewState.REJECTED
            "Restored $path to the version before the council changed it."
        } catch (e: WorkspaceException) { e.message ?: "Could not restore." }
    }
}
