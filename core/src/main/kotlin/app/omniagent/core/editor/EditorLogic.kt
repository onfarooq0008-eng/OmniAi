package app.omniagent.core.editor

data class EditorSnapshot(val text: String, val cursor: Int)

/** Undo/redo with coalescing of fast consecutive typing into one step. */
class EditHistory(initial: EditorSnapshot, private val limit: Int = 300, private val coalesceMs: Long = 800) {
    private val undoStack = ArrayDeque<EditorSnapshot>()
    private val redoStack = ArrayDeque<EditorSnapshot>()
    private var current = initial
    private var lastAt = 0L
    private var lastWasTyping = false

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    /** Record a new state. [typing] edits closer together than the coalescing window share one undo step. */
    fun record(next: EditorSnapshot, nowMs: Long, typing: Boolean = true) {
        if (next.text == current.text) { current = next; return }
        val merge = typing && lastWasTyping && nowMs - lastAt < coalesceMs && undoStack.isNotEmpty()
        if (!merge) { undoStack.addLast(current); if (undoStack.size > limit) undoStack.removeFirst() }
        redoStack.clear()
        current = next; lastAt = nowMs; lastWasTyping = typing
    }

    fun undo(): EditorSnapshot? {
        val prev = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(current); current = prev; lastWasTyping = false
        return prev
    }

    fun redo(): EditorSnapshot? {
        val next = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(current); current = next; lastWasTyping = false
        return next
    }
}

object FindEngine {
    fun findAll(text: String, query: String, caseSensitive: Boolean = false, regex: Boolean = false, wholeWord: Boolean = false, max: Int = 5000): List<IntRange> {
        if (query.isEmpty()) return emptyList()
        val re = try { toRegex(query, caseSensitive, regex, wholeWord) } catch (_: Exception) { return emptyList() }
        val out = ArrayList<IntRange>()
        for (m in re.findAll(text)) { if (m.value.isEmpty()) continue; out.add(m.range); if (out.size >= max) break }
        return out
    }

    fun isValidRegex(query: String): Boolean = try { Regex(query); true } catch (_: Exception) { false }

    private fun toRegex(q: String, cs: Boolean, regex: Boolean, ww: Boolean): Regex {
        var p = if (regex) q else Regex.escape(q)
        if (ww) p = "\\b(?:$p)\\b"
        return if (cs) Regex(p) else Regex(p, RegexOption.IGNORE_CASE)
    }

    /** Replaces every match; returns the new text and the number of replacements. In regex mode $1 style groups work. */
    fun replaceAll(text: String, query: String, replacement: String, caseSensitive: Boolean = false, regex: Boolean = false, wholeWord: Boolean = false): Pair<String, Int> {
        val ranges = findAll(text, query, caseSensitive, regex, wholeWord)
        if (ranges.isEmpty()) return text to 0
        val re = toRegex(query, caseSensitive, regex, wholeWord)
        val out = StringBuilder(); var last = 0; var n = 0
        for (m in re.findAll(text)) {
            if (m.value.isEmpty()) continue
            out.append(text, last, m.range.first)
            out.append(if (regex) m.value.replace(re, replacement) else replacement)
            last = m.range.last + 1; n++
        }
        out.append(text, last, text.length)
        return out.toString() to n
    }

    fun replaceRange(text: String, range: IntRange, replacement: String): String = text.substring(0, range.first) + replacement + text.substring(range.last + 1)

    fun lineOf(text: String, offset: Int): Int { var l = 1; for (i in 0 until offset.coerceIn(0, text.length)) if (text[i] == '\n') l++; return l }
}

object EditorOps {
    const val INDENT = "    "

    /** Text to insert when Enter is pressed at [cursor]: keeps indentation, adds a level after an opening bracket/colon. */
    fun newline(text: String, cursor: Int, language: String? = null): Pair<String, Int> {
        val c = cursor.coerceIn(0, text.length)
        val lineStart = text.lastIndexOf('\n', c - 1) + 1
        val before = text.substring(lineStart, c)
        val indent = before.takeWhile { it == ' ' || it == '\t' }
        val trimmed = before.trimEnd()
        val opens = trimmed.endsWith("{") || trimmed.endsWith("(") || trimmed.endsWith("[") || (language == "python" && trimmed.endsWith(":"))
        val next = text.getOrNull(c)
        val closes = opens && next != null && (next == '}' || next == ')' || next == ']')
        val inner = if (opens) indent + INDENT else indent
        val ins = if (closes) "\n$inner\n$indent" else "\n$inner"
        val newCursor = c + 1 + inner.length
        return text.substring(0, c) + ins + text.substring(c) to newCursor
    }

    private fun lineBounds(text: String, selStart: Int, selEnd: Int): IntRange {
        val a = text.lastIndexOf('\n', (selStart.coerceIn(0, text.length)) - 1) + 1
        val endRef = if (selEnd > selStart && text.getOrNull(selEnd - 1) == '\n') selEnd - 1 else selEnd
        val b = text.indexOf('\n', endRef.coerceIn(0, text.length)).let { if (it < 0) text.length else it }
        return a until b.coerceAtLeast(a)
    }

    fun toggleLineComment(text: String, selStart: Int, selEnd: Int, prefix: String): String {
        val r = lineBounds(text, selStart, selEnd)
        val block = text.substring(r.first, r.last + 1)
        val lines = block.split('\n')
        val allCommented = lines.filter { it.isNotBlank() }.all { it.trimStart().startsWith(prefix) }
        val out = lines.joinToString("\n") { l ->
            if (l.isBlank()) l
            else if (allCommented) { val i = l.indexOf(prefix); l.removeRange(i, i + prefix.length + if (l.getOrNull(i + prefix.length) == ' ') 1 else 0) }
            else { val ind = l.takeWhile { it == ' ' || it == '\t' }; ind + prefix + " " + l.substring(ind.length) }
        }
        return text.substring(0, r.first) + out + text.substring(r.last + 1)
    }

    fun indentLines(text: String, selStart: Int, selEnd: Int, outdent: Boolean): String {
        val r = lineBounds(text, selStart, selEnd)
        val out = text.substring(r.first, r.last + 1).split('\n').joinToString("\n") { l ->
            if (outdent) when { l.startsWith(INDENT) -> l.removePrefix(INDENT); l.startsWith("\t") -> l.removePrefix("\t"); else -> l.trimStart(' ').let { t -> if (l.length - t.length in 1..3) t else l } }
            else if (l.isBlank()) l else INDENT + l
        }
        return text.substring(0, r.first) + out + text.substring(r.last + 1)
    }

    fun commentPrefix(language: String?): String? = when (language) {
        "kotlin", "java", "javascript", "typescript", "c", "cpp", "rust", "go", "gradle", "css" -> "//"
        "python", "shell", "yaml" -> "#"
        "sql" -> "--"
        else -> null
    }
}
