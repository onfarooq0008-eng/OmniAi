package app.omniagent.core.council

import app.omniagent.core.security.Redactor
import app.omniagent.core.security.Untrusted
import app.omniagent.core.workspace.Workspace
import app.omniagent.core.workspace.WorkspaceException

data class ContextFile(val path: String, val version: Int, val text: String, val note: String?)

/**
 * Chooses which project files a participant sees. Not everything goes to everyone: user-picked files, files the
 * council already touched, and files matching the task's keywords, within a character budget. Files that look like
 * they hold credentials are never sent.
 */
object ContextSelector {
    private val SENSITIVE_PATH = Regex("(^|/)(\\.env(\\..*)?|local\\.properties|keystore\\.properties|id_rsa.*|.*\\.(jks|keystore|p12|pem|key|pfx)|secrets?\\..*)$", RegexOption.IGNORE_CASE)
    private val STOP = setOf("the", "and", "for", "with", "that", "this", "from", "into", "your", "have", "will", "make", "create", "build", "app", "application", "using", "please", "need", "want", "should", "would", "could", "about")

    fun isSensitivePath(path: String) = SENSITIVE_PATH.containsMatchIn(path)

    fun select(ws: Workspace?, files: CouncilFiles, task: String, explicit: List<String>, budgetChars: Int, perFileChars: Int = 6_000, maxFiles: Int = 12): List<ContextFile> {
        if (ws == null || budgetChars <= 0) return emptyList()
        val ordered = LinkedHashSet<String>()
        for (p in explicit) runCatching { ordered.add(ws.normalize(p)) }
        ordered.addAll(files.touchedPaths())
        val keywords = task.lowercase().split(Regex("[^a-z0-9_]+")).filter { it.length >= 4 && it !in STOP }.distinct().take(5)
        for (k in keywords) {
            if (ordered.size >= maxFiles * 2) break
            runCatching { ws.search(k, maxResults = 8) }.getOrNull()?.forEach { ordered.add(it.path) }
            runCatching { ws.findFiles(k, 5) }.getOrNull()?.filter { !it.isDirectory }?.forEach { ordered.add(it.path) }
        }
        val out = ArrayList<ContextFile>()
        var used = 0
        for (path in ordered) {
            if (out.size >= maxFiles || used >= budgetChars) break
            if (!ws.exists(path) || ws.isDirectory(path)) continue
            if (isSensitivePath(path)) { out.add(ContextFile(path, files.versionOf(path), "", "withheld: file name suggests credentials")); continue }
            val r = try { ws.readText(path, maxChars = minOf(perFileChars, budgetChars - used)) } catch (_: WorkspaceException) { continue }
            if (r.isBinary) continue
            if (Redactor.containsSecret(r.content)) { out.add(ContextFile(path, files.versionOf(path), "", "withheld: content looks like it contains a credential")); continue }
            used += r.content.length
            out.add(ContextFile(path, files.versionOf(path), r.content, if (r.truncated) "truncated: showing the first ${r.content.length} of ${r.totalBytes} bytes" else null))
        }
        return out
    }

    fun render(files: List<ContextFile>): String = files.joinToString("\n\n") { f ->
        val head = "FILE ${f.path} @v${f.version}" + (f.note?.let { " [$it]" } ?: "")
        if (f.text.isEmpty()) head else head + "\n" + Untrusted.wrap("project file ${f.path}", f.text)
    }
}
