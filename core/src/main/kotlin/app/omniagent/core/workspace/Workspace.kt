package app.omniagent.core.workspace

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class WorkspaceException(message: String) : Exception(message)

enum class ChangeSource { USER, AGENT, IMPORT, RESTORE, TEMPLATE }

enum class ChangeKind { CREATED, MODIFIED, DELETED, MOVED, COPIED }

data class FileChange(
    val path: String,
    val kind: ChangeKind,
    val addedLines: Int = 0,
    val removedLines: Int = 0,
    val fromPath: String? = null,
)

/** Receives every text change so the app can keep file version history (see Room FileVersionEntity). */
interface VersionSink {
    fun onTextChanged(path: String, oldContent: String?, newContent: String, source: ChangeSource)
    fun onDeleted(path: String, oldContent: String?, source: ChangeSource) {}
    fun onMoved(from: String, to: String) {}
}

data class WorkspaceLimits(
    val maxTextBytes: Long = 5L * 1024 * 1024,
    val maxBinaryBytes: Long = 25L * 1024 * 1024,
    val maxWorkspaceBytes: Long = 300L * 1024 * 1024,
    val maxFiles: Int = 10_000,
    val maxReadChars: Int = 200_000,
    val maxListEntries: Int = 5_000,
    val maxZipEntries: Int = 10_000,
)

data class FileEntry(val path: String, val name: String, val isDirectory: Boolean, val sizeBytes: Long, val modifiedAt: Long)

data class TextRead(
    val path: String,
    val content: String,
    val truncated: Boolean,
    val totalBytes: Long,
    val totalLines: Int,
    val startLine: Int,
    val endLine: Int,
    val isBinary: Boolean,
)

data class SearchHit(val path: String, val line: Int, val text: String)

data class ImportResult(val filesWritten: Int, val bytesWritten: Long, val skipped: List<String>, val strippedRoot: String?)

/**
 * A project's private file tree. Every operation validates paths (no "..", no escaping through symlinks) and
 * enforces size limits. Nothing in here ever executes a file.
 */
class Workspace(
    val root: File,
    private val limits: WorkspaceLimits = WorkspaceLimits(),
    private val versions: VersionSink? = null,
) {
    private val canonicalRoot: String

    init {
        root.mkdirs()
        canonicalRoot = root.canonicalPath
    }

    // ---- paths ------------------------------------------------------------------------------------------

    /** Canonical relative path with '/' separators and no leading slash. "" is the project root. */
    fun normalize(raw: String): String {
        val p = raw.replace('\\', '/').trim()
        if (p.indexOf('\u0000') >= 0) throw WorkspaceException("Invalid path")
        val out = ArrayList<String>()
        for (seg in p.split('/')) {
            when {
                seg.isEmpty() || seg == "." -> Unit
                seg == ".." -> throw WorkspaceException("Path escapes the project: $raw")
                seg.length > 255 -> throw WorkspaceException("Name too long: ${seg.take(40)}...")
                seg.any { it.code < 32 } -> throw WorkspaceException("Name contains control characters")
                else -> out.add(seg)
            }
        }
        val joined = out.joinToString("/")
        if (joined.length > 1024) throw WorkspaceException("Path too long")
        return joined
    }

    fun resolve(path: String): File {
        val rel = normalize(path)
        val f = if (rel.isEmpty()) root else File(root, rel)
        val canon = f.canonicalPath
        if (canon != canonicalRoot && !canon.startsWith(canonicalRoot + File.separator)) throw WorkspaceException("Path escapes the project: $path")
        return f
    }

    fun exists(path: String): Boolean = try { resolve(path).exists() } catch (_: WorkspaceException) { false }
    fun isDirectory(path: String): Boolean = try { resolve(path).isDirectory } catch (_: WorkspaceException) { false }

    private fun relOf(f: File): String = f.canonicalPath.removePrefix(canonicalRoot).trimStart(File.separatorChar).replace(File.separatorChar, '/')

    // ---- listing ----------------------------------------------------------------------------------------

    fun list(path: String = "", recursive: Boolean = false): List<FileEntry> {
        val dir = resolve(path)
        if (!dir.exists()) throw WorkspaceException("Folder not found: $path")
        if (!dir.isDirectory) throw WorkspaceException("$path is a file, not a folder")
        val out = ArrayList<FileEntry>()
        fun visit(d: File) {
            val children = d.listFiles() ?: return
            val sorted = children.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            for (c in sorted) {
                if (out.size >= limits.maxListEntries) return
                out.add(FileEntry(relOf(c), c.name, c.isDirectory, if (c.isDirectory) 0 else c.length(), c.lastModified()))
                if (recursive && c.isDirectory && !Files.isSymbolicLink(c.toPath())) visit(c)
            }
        }
        visit(dir)
        return out
    }

    fun allFiles(): List<FileEntry> = list("", recursive = true).filter { !it.isDirectory }

    fun totalSize(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    fun fileCount(): Int = root.walkTopDown().count { it.isFile }

    /** Compact indented tree for prompts and the terminal view. */
    fun tree(maxEntries: Int = 150): String {
        val entries = list("", recursive = true)
        val sb = StringBuilder()
        var shown = 0
        for (e in entries) {
            if (shown >= maxEntries) { sb.append("... (${entries.size - shown} more entries)\n"); break }
            val depth = e.path.count { it == '/' }
            sb.append("  ".repeat(depth)).append(e.name).append(if (e.isDirectory) "/" else "").append('\n')
            shown++
        }
        return sb.toString().trimEnd()
    }

    // ---- reading ----------------------------------------------------------------------------------------

    private fun looksBinary(head: ByteArray, len: Int): Boolean {
        var i = 0
        val n = minOf(len, head.size)
        while (i < n) {
            val b = head[i].toInt() and 0xFF
            if (b == 0) return true
            when {
                b < 0x80 -> i++
                b in 0xC2..0xDF -> { if (i + 1 >= n) return false; if ((head[i + 1].toInt() and 0xC0) != 0x80) return true; i += 2 }
                b in 0xE0..0xEF -> { if (i + 2 >= n) return false; if ((head[i + 1].toInt() and 0xC0) != 0x80 || (head[i + 2].toInt() and 0xC0) != 0x80) return true; i += 3 }
                b in 0xF0..0xF4 -> { if (i + 3 >= n) return false; if ((head[i + 1].toInt() and 0xC0) != 0x80 || (head[i + 2].toInt() and 0xC0) != 0x80 || (head[i + 3].toInt() and 0xC0) != 0x80) return true; i += 4 }
                else -> return true
            }
        }
        return false
    }

    fun isBinaryFile(f: File): Boolean {
        if (!f.isFile || f.length() == 0L) return false
        val head = ByteArray(minOf(8192L, f.length()).toInt())
        FileInputStream(f).use { val n = it.read(head); return looksBinary(head, if (n < 0) 0 else n) }
    }

    fun readText(path: String, startLine: Int? = null, endLine: Int? = null, maxChars: Int = limits.maxReadChars): TextRead {
        val f = resolve(path)
        val rel = relOf(f)
        if (!f.exists()) throw WorkspaceException("File not found: $path")
        if (f.isDirectory) throw WorkspaceException("$path is a folder; use list_files")
        val total = f.length()
        if (isBinaryFile(f)) return TextRead(rel, "", false, total, 0, 0, 0, true)
        if (total > 50L * 1024 * 1024) throw WorkspaceException("File is too large to read ($total bytes)")
        val s = maxOf(1, startLine ?: 1)
        val e = endLine ?: Int.MAX_VALUE
        val sb = StringBuilder()
        var line = 0
        var truncated = false
        var lastIncluded = s - 1
        f.bufferedReader(Charsets.UTF_8).use { r ->
            while (true) {
                val l = r.readLine() ?: break
                line++
                if (line < s || line > e || truncated) continue
                if (sb.length + l.length + 1 > maxChars) { truncated = true; continue }
                sb.append(l).append('\n')
                lastIncluded = line
            }
        }
        val endsEarly = line > lastIncluded
        return TextRead(rel, sb.toString(), truncated || (endLine == null && endsEarly && lastIncluded < line && truncated), total, line, s, maxOf(lastIncluded, s - 1), false)
    }

    fun readTextOrNull(path: String): String? {
        val f = resolve(path)
        if (!f.isFile || f.length() > limits.maxTextBytes || isBinaryFile(f)) return null
        return String(f.readBytes(), Charsets.UTF_8)
    }

    fun readBytes(path: String, maxBytes: Long = limits.maxBinaryBytes): ByteArray {
        val f = resolve(path)
        if (!f.isFile) throw WorkspaceException("File not found: $path")
        if (f.length() > maxBytes) throw WorkspaceException("File is larger than $maxBytes bytes: $path")
        return f.readBytes()
    }

    // ---- writing ----------------------------------------------------------------------------------------

    private fun ensureCapacity(extraBytes: Long) {
        if (fileCount() >= limits.maxFiles) throw WorkspaceException("Project has too many files (limit ${limits.maxFiles})")
        if (totalSize() + extraBytes > limits.maxWorkspaceBytes) throw WorkspaceException("Project is too large (limit ${limits.maxWorkspaceBytes / (1024 * 1024)} MB)")
    }

    private fun prepareParent(f: File) {
        val parent = f.parentFile ?: return
        if (parent.exists() && !parent.isDirectory) throw WorkspaceException("'${relOf(parent)}' is a file, so it cannot contain other files")
        if (!parent.exists() && !parent.mkdirs()) {
            // A file may block an ancestor.
            var p: File? = parent
            while (p != null && !p.exists()) p = p.parentFile
            if (p != null && p.isFile) throw WorkspaceException("'${relOf(p)}' is a file, so it cannot contain other files")
            throw WorkspaceException("Could not create folder for ${relOf(f)}")
        }
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            tmp.writeBytes(bytes)
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: IOException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    fun writeText(path: String, content: String, source: ChangeSource = ChangeSource.AGENT): FileChange {
        val rel = normalize(path)
        if (rel.isEmpty()) throw WorkspaceException("A file path is required")
        val f = resolve(rel)
        if (f.isDirectory) throw WorkspaceException("$rel is a folder")
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > limits.maxTextBytes) throw WorkspaceException("Content is too large (${bytes.size} bytes, limit ${limits.maxTextBytes}). Split it into several files.")
        val existed = f.exists()
        var old: String? = null
        if (existed) {
            if (isBinaryFile(f)) throw WorkspaceException("$rel is a binary file and will not be overwritten with text")
            old = if (f.length() <= limits.maxTextBytes) String(f.readBytes(), Charsets.UTF_8) else null
        } else {
            ensureCapacity(bytes.size.toLong())
        }
        if (old != null && old == content) return FileChange(rel, ChangeKind.MODIFIED, 0, 0)
        prepareParent(f)
        atomicWrite(f, bytes)
        versions?.onTextChanged(rel, old, content, source)
        return if (old == null) FileChange(rel, if (existed) ChangeKind.MODIFIED else ChangeKind.CREATED, LineDiff.lineCount(content), 0)
        else LineDiff.stats(old, content).let { FileChange(rel, ChangeKind.MODIFIED, it.first, it.second) }
    }

    fun writeBytes(path: String, bytes: ByteArray, source: ChangeSource = ChangeSource.IMPORT): FileChange {
        val rel = normalize(path)
        if (rel.isEmpty()) throw WorkspaceException("A file path is required")
        val f = resolve(rel)
        if (f.isDirectory) throw WorkspaceException("$rel is a folder")
        if (bytes.size > limits.maxBinaryBytes) throw WorkspaceException("File is larger than ${limits.maxBinaryBytes / (1024 * 1024)} MB")
        val existed = f.exists()
        if (!existed) ensureCapacity(bytes.size.toLong())
        prepareParent(f)
        atomicWrite(f, bytes)
        return FileChange(rel, if (existed) ChangeKind.MODIFIED else ChangeKind.CREATED)
    }

    /** Exact-text replacement. Fails (instead of guessing) when the text is missing or ambiguous. */
    fun editText(path: String, oldText: String, newText: String, replaceAll: Boolean = false, source: ChangeSource = ChangeSource.AGENT): FileChange {
        if (oldText.isEmpty()) throw WorkspaceException("old_text must not be empty. Use write_file to create or replace a whole file.")
        val rel = normalize(path)
        val f = resolve(rel)
        if (!f.isFile) throw WorkspaceException("File not found: $path")
        if (isBinaryFile(f)) throw WorkspaceException("$rel is a binary file")
        val original = String(f.readBytes(), Charsets.UTF_8)
        val crlf = original.contains("\r\n")
        val text = if (crlf) original.replace("\r\n", "\n") else original
        val needle = oldText.replace("\r\n", "\n")
        val replacement = newText.replace("\r\n", "\n")
        var count = 0
        var idx = text.indexOf(needle)
        while (idx >= 0) { count++; idx = text.indexOf(needle, idx + needle.length) }
        if (count == 0) {
            val firstLine = needle.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val hint = if (firstLine.isNotEmpty() && text.contains(firstLine)) " The first line of old_text does appear in the file, so check whitespace and the following lines." else ""
            throw WorkspaceException("old_text was not found in $rel. Read the file again and copy the exact text.$hint")
        }
        if (count > 1 && !replaceAll) throw WorkspaceException("old_text appears $count times in $rel. Include more surrounding lines to make it unique, or set replace_all=true.")
        var result = if (replaceAll) text.replace(needle, replacement) else text.replaceFirst(needle, replacement)
        if (crlf) result = result.replace("\n", "\r\n")
        return writeText(rel, result, source)
    }

    fun createFolder(path: String): FileChange {
        val rel = normalize(path)
        if (rel.isEmpty()) throw WorkspaceException("A folder path is required")
        val f = resolve(rel)
        if (f.isFile) throw WorkspaceException("$rel already exists as a file")
        if (f.isDirectory) return FileChange(rel, ChangeKind.MODIFIED)
        prepareParent(File(f, "x"))
        if (!f.isDirectory && !f.mkdirs()) throw WorkspaceException("Could not create folder $rel")
        return FileChange(rel, ChangeKind.CREATED)
    }

    fun delete(path: String, source: ChangeSource = ChangeSource.AGENT): List<FileChange> {
        val rel = normalize(path)
        if (rel.isEmpty()) throw WorkspaceException("Refusing to delete the project root")
        val f = resolve(rel)
        if (!f.exists()) throw WorkspaceException("Not found: $path")
        val changes = ArrayList<FileChange>()
        if (f.isDirectory) {
            var notified = 0
            f.walkTopDown().filter { it.isFile }.forEach { file ->
                val r = relOf(file)
                if (notified < 200 && file.length() <= limits.maxTextBytes && !isBinaryFile(file)) {
                    versions?.onDeleted(r, String(file.readBytes(), Charsets.UTF_8), source); notified++
                }
                changes.add(FileChange(r, ChangeKind.DELETED))
            }
            if (!f.deleteRecursively()) throw WorkspaceException("Could not delete folder $rel completely")
            if (changes.isEmpty()) changes.add(FileChange(rel, ChangeKind.DELETED))
        } else {
            val old = if (f.length() <= limits.maxTextBytes && !isBinaryFile(f)) String(f.readBytes(), Charsets.UTF_8) else null
            if (!f.delete()) throw WorkspaceException("Could not delete $rel")
            versions?.onDeleted(rel, old, source)
            changes.add(FileChange(rel, ChangeKind.DELETED))
        }
        return changes
    }

    fun move(from: String, to: String, overwrite: Boolean = false): FileChange {
        val a = normalize(from)
        val b = normalize(to)
        if (a.isEmpty() || b.isEmpty()) throw WorkspaceException("Source and destination paths are required")
        if (a == b) throw WorkspaceException("Source and destination are the same")
        if (b.startsWith("$a/")) throw WorkspaceException("Cannot move a folder into itself")
        val src = resolve(a)
        val dst = resolve(b)
        if (!src.exists()) throw WorkspaceException("Not found: $from")
        if (dst.exists() && !overwrite) throw WorkspaceException("Destination already exists: $to")
        if (dst.exists() && dst.isDirectory != src.isDirectory) throw WorkspaceException("Cannot replace a ${if (dst.isDirectory) "folder with a file" else "file with a folder"}")
        prepareParent(dst)
        try {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            throw WorkspaceException("Could not move $a to $b: ${e.message}")
        }
        versions?.onMoved(a, b)
        return FileChange(b, ChangeKind.MOVED, fromPath = a)
    }

    fun copy(from: String, to: String, overwrite: Boolean = false): FileChange {
        val a = normalize(from)
        val b = normalize(to)
        if (a.isEmpty() || b.isEmpty()) throw WorkspaceException("Source and destination paths are required")
        if (a == b) throw WorkspaceException("Source and destination are the same")
        if (b.startsWith("$a/")) throw WorkspaceException("Cannot copy a folder into itself")
        val src = resolve(a)
        val dst = resolve(b)
        if (!src.exists()) throw WorkspaceException("Not found: $from")
        if (dst.exists() && !overwrite) throw WorkspaceException("Destination already exists: $to")
        val size = if (src.isDirectory) src.walkTopDown().filter { it.isFile }.sumOf { it.length() } else src.length()
        ensureCapacity(size)
        prepareParent(dst)
        try {
            if (src.isDirectory) src.copyRecursively(dst, overwrite) else Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            throw WorkspaceException("Could not copy $a to $b: ${e.message}")
        }
        return FileChange(b, ChangeKind.COPIED, fromPath = a)
    }

    // ---- search -----------------------------------------------------------------------------------------

    fun search(query: String, regex: Boolean = false, caseSensitive: Boolean = false, pathPrefix: String = "", glob: String? = null, maxResults: Int = 100): List<SearchHit> {
        if (query.isEmpty()) throw WorkspaceException("Search text is empty")
        val pattern: Regex = try {
            if (regex) Regex(query, if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE))
            else Regex(Regex.escape(query), if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE))
        } catch (e: Exception) { throw WorkspaceException("Invalid regular expression: ${e.message}") }
        val globRegex = glob?.takeIf { it.isNotBlank() }?.let { globToRegex(it) }
        val hits = ArrayList<SearchHit>()
        val base = normalize(pathPrefix)
        for (entry in list(base, recursive = true)) {
            if (hits.size >= maxResults) break
            if (entry.isDirectory || entry.sizeBytes > 1_000_000) continue
            if (globRegex != null && !globRegex.matches(entry.name) && !globRegex.matches(entry.path)) continue
            val f = File(root, entry.path)
            if (isBinaryFile(f)) continue
            var n = 0
            f.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    n++
                    if (pattern.containsMatchIn(line)) {
                        hits.add(SearchHit(entry.path, n, line.trim().take(240)))
                        if (hits.size >= maxResults) break
                    }
                }
            }
        }
        return hits
    }

    fun findFiles(nameQuery: String, maxResults: Int = 100): List<FileEntry> {
        val q = nameQuery.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val g = if (q.contains('*') || q.contains('?')) globToRegex(q) else null
        return list("", recursive = true).filter {
            !it.isDirectory && (if (g != null) g.matches(it.name.lowercase()) || g.matches(it.path.lowercase()) else it.path.lowercase().contains(q))
        }.take(maxResults)
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder()
        for (c in glob) when (c) {
            '*' -> sb.append(".*")
            '?' -> sb.append('.')
            else -> sb.append(Regex.escape(c.toString()))
        }
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    // ---- zip --------------------------------------------------------------------------------------------

    /** Writes the whole project as a ZIP into [out] (not closed). */
    fun exportZip(out: OutputStream, rootFolderName: String? = null) {
        val prefix = rootFolderName?.let { it.trim('/') + "/" } ?: ""
        val zos = ZipOutputStream(out)
        val entries = list("", recursive = true)
        for (e in entries) {
            val f = File(root, e.path)
            if (e.isDirectory) {
                zos.putNextEntry(ZipEntry(prefix + e.path + "/").apply { time = f.lastModified() }); zos.closeEntry()
            } else {
                zos.putNextEntry(ZipEntry(prefix + e.path).apply { time = f.lastModified() })
                FileInputStream(f).use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        if (entries.isEmpty() && prefix.isNotEmpty()) { zos.putNextEntry(ZipEntry(prefix)); zos.closeEntry() }
        zos.finish()
        zos.flush()
    }

    /**
     * Extracts a ZIP into the project. Entry names go through [normalize] (zip-slip safe), `.git`, `__MACOSX` and
     * junk files are skipped, and entry count / total size are limited. A single top-level folder is stripped.
     */
    fun importZip(zip: File, targetDir: String = "", stripSingleRoot: Boolean = true, overwrite: Boolean = true, source: ChangeSource = ChangeSource.IMPORT): ImportResult {
        val base = normalize(targetDir)
        val written = ArrayList<File>()
        val skipped = ArrayList<String>()
        var bytes = 0L
        try {
            ZipFile(zip).use { zf ->
                val all = zf.entries().toList()
                if (all.size > limits.maxZipEntries) throw WorkspaceException("The ZIP has ${all.size} entries (limit ${limits.maxZipEntries})")
                fun cleanName(e: ZipEntry): String? {
                    val n = e.name.replace('\\', '/')
                    val segs = n.split('/').filter { it.isNotEmpty() }
                    if (segs.isEmpty()) return null
                    if (segs.any { it == ".git" || it == "__MACOSX" } || segs.last() == ".DS_Store" || segs.last() == "Thumbs.db") return null
                    return n
                }
                val names = all.mapNotNull { e -> cleanName(e)?.let { e to it } }
                val tops = names.map { it.second.trimStart('/').substringBefore('/') }.toSet()
                val hasTopLevelFile = names.any { (e, n) -> !e.isDirectory && !n.trimStart('/').contains('/') }
                val strip = if (stripSingleRoot && tops.size == 1 && !hasTopLevelFile) tops.first() else null
                var used = if (base.isEmpty()) totalSize() else totalSize()
                var count = fileCount()
                for ((entry, rawName) in names) {
                    var name = rawName.trimStart('/')
                    if (strip != null) name = name.removePrefix(strip).trimStart('/')
                    if (name.isEmpty()) continue
                    val rel = try { normalize(if (base.isEmpty()) name else "$base/$name") } catch (e: WorkspaceException) { skipped.add("${entry.name}: ${e.message}"); continue }
                    if (rel.isEmpty()) continue
                    val target = try { resolve(rel) } catch (e: WorkspaceException) { skipped.add("${entry.name}: ${e.message}"); continue }
                    if (entry.isDirectory) {
                        if (target.isFile) { skipped.add("$rel: a file with this name exists"); continue }
                        target.mkdirs(); continue
                    }
                    if (target.isDirectory) { skipped.add("$rel: a folder with this name exists"); continue }
                    if (target.exists() && !overwrite) { skipped.add("$rel: already exists"); continue }
                    if (entry.size > limits.maxBinaryBytes) { skipped.add("$rel: larger than ${limits.maxBinaryBytes / (1024 * 1024)} MB"); continue }
                    if (!target.exists() && count >= limits.maxFiles) throw WorkspaceException("Project would exceed ${limits.maxFiles} files")
                    try { prepareParent(target) } catch (e: WorkspaceException) { skipped.add("$rel: ${e.message}"); continue }
                    val old = if (target.isFile && target.length() <= limits.maxTextBytes && !isBinaryFile(target)) String(target.readBytes(), Charsets.UTF_8) else null
                    val existed = target.exists()
                    val tmp = File(target.parentFile, ".${target.name}.${System.nanoTime()}.tmp")
                    var size = 0L
                    try {
                        zf.getInputStream(entry).use { input -> tmp.outputStream().use { o -> size = copyLimited(input, o, limits.maxBinaryBytes) } }
                        if (used + size > limits.maxWorkspaceBytes) throw WorkspaceException("Project would exceed ${limits.maxWorkspaceBytes / (1024 * 1024)} MB")
                        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    } finally {
                        if (tmp.exists()) tmp.delete()
                    }
                    used += size; bytes += size; if (!existed) count++
                    written.add(target)
                    if (old != null && size <= limits.maxTextBytes) {
                        val now = String(target.readBytes(), Charsets.UTF_8)
                        if (now != old) versions?.onTextChanged(rel, old, now, source)
                    }
                }
                return ImportResult(written.size, bytes, skipped, strip)
            }
        } catch (e: WorkspaceException) {
            written.forEach { it.delete() }
            throw e
        } catch (e: java.util.zip.ZipException) {
            throw WorkspaceException("Not a valid ZIP file: ${e.message}")
        } catch (e: IOException) {
            written.forEach { it.delete() }
            throw WorkspaceException("Could not read the ZIP: ${e.message}")
        }
    }

    private fun copyLimited(input: InputStream, out: OutputStream, limit: Long): Long {
        val buf = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw WorkspaceException("A file inside the ZIP is larger than ${limit / (1024 * 1024)} MB")
            out.write(buf, 0, n)
        }
        return total
    }
}
