package app.omniagent.core.markdown

sealed class Inline {
    data class Text(val text: String) : Inline()
    data class Bold(val children: List<Inline>) : Inline()
    data class Italic(val children: List<Inline>) : Inline()
    data class Strike(val children: List<Inline>) : Inline()
    data class Code(val text: String) : Inline()
    data class Link(val label: List<Inline>, val url: String) : Inline()
}

sealed class Block {
    data class Heading(val level: Int, val content: List<Inline>) : Block()
    data class Paragraph(val content: List<Inline>) : Block()
    /** [closed] is false while a streamed fence has not been terminated yet. */
    data class Code(val language: String?, val text: String, val closed: Boolean) : Block()
    data class ListItem(val indent: Int, val ordered: Boolean, val number: Int, val content: List<Inline>, val checked: Boolean? = null)
    data class ListBlock(val items: List<ListItem>) : Block()
    data class Quote(val content: List<Inline>) : Block()
    data class Table(val header: List<List<Inline>>, val rows: List<List<List<Inline>>>) : Block()
    object Rule : Block()
}

/** Small, tolerant Markdown parser (CommonMark subset used by chat answers). Safe on half-streamed text. */
object Markdown {
    private val fence = Regex("^\\s{0,3}(`{3,}|~{3,})\\s*([A-Za-z0-9_+#.-]*)[^`]*$")
    private val heading = Regex("^\\s{0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val bullet = Regex("^(\\s*)([-*+])\\s+(.*)$")
    private val ordered = Regex("^(\\s*)(\\d{1,9})[.)]\\s+(.*)$")
    private val rule = Regex("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$")
    private val tableSep = Regex("^\\s*\\|?\\s*:?-{1,}:?\\s*(\\|\\s*:?-{1,}:?\\s*)*\\|?\\s*$")

    fun parse(src: String): List<Block> {
        val lines = src.replace("\r\n", "\n").split('\n')
        val out = ArrayList<Block>()
        var i = 0
        val para = ArrayList<String>()
        fun flush() { if (para.isNotEmpty()) { out.add(Block.Paragraph(inline(para.joinToString("\n")))); para.clear() } }
        while (i < lines.size) {
            val line = lines[i]
            val f = fence.matchEntire(line)
            if (f != null) {
                flush()
                val marker = f.groupValues[1]
                val body = ArrayList<String>()
                var closed = false
                i++
                while (i < lines.size) {
                    val l = lines[i]
                    if (l.trim().startsWith(marker) && l.trim().all { it == marker[0] }) { closed = true; i++; break }
                    body.add(l); i++
                }
                out.add(Block.Code(f.groupValues[2].ifBlank { null }, body.joinToString("\n"), closed))
                continue
            }
            if (line.isBlank()) { flush(); i++; continue }
            val h = heading.matchEntire(line)
            if (h != null) { flush(); out.add(Block.Heading(h.groupValues[1].length, inline(h.groupValues[2]))); i++; continue }
            if (rule.matches(line)) { flush(); out.add(Block.Rule); i++; continue }
            if (line.contains('|') && i + 1 < lines.size && tableSep.matches(lines[i + 1]) && lines[i + 1].contains('-')) {
                flush()
                val header = cells(line).map { inline(it) }
                i += 2
                val rows = ArrayList<List<List<Inline>>>()
                while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) { rows.add(cells(lines[i]).map { inline(it) }); i++ }
                out.add(Block.Table(header, rows)); continue
            }
            if (line.trimStart().startsWith(">")) {
                flush()
                val q = ArrayList<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) { q.add(lines[i].trimStart().removePrefix(">").removePrefix(" ")); i++ }
                out.add(Block.Quote(inline(q.joinToString("\n")))); continue
            }
            if (bullet.matches(line) || ordered.matches(line)) {
                flush()
                val items = ArrayList<Block.ListItem>()
                while (i < lines.size) {
                    val b = bullet.matchEntire(lines[i]); val o = if (b == null) ordered.matchEntire(lines[i]) else null
                    if (b == null && o == null) break
                    val m = b ?: o!!
                    var text = m.groupValues[3]
                    var checked: Boolean? = null
                    Regex("^\\[([ xX])]\\s+(.*)$").matchEntire(text)?.let { checked = it.groupValues[1] != " "; text = it.groupValues[2] }
                    items.add(Block.ListItem(m.groupValues[1].length / 2, o != null, o?.groupValues?.get(2)?.toIntOrNull() ?: 0, inline(text), checked))
                    i++
                }
                out.add(Block.ListBlock(items)); continue
            }
            para.add(line); i++
        }
        flush()
        return out
    }

    private fun cells(line: String): List<String> = line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    fun inline(s: String): List<Inline> {
        val out = ArrayList<Inline>()
        val buf = StringBuilder()
        fun flush() { if (buf.isNotEmpty()) { out.add(Inline.Text(buf.toString())); buf.clear() } }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length && s[i + 1] in "\\`*_{}[]()#+-.!|~>" -> { buf.append(s[i + 1]); i += 2 }
                c == '`' -> {
                    val n = s.indexOf('`', i + 1)
                    if (n > i) { flush(); out.add(Inline.Code(s.substring(i + 1, n))); i = n + 1 } else { buf.append(c); i++ }
                }
                (c == '*' || c == '_') && s.startsWith("$c$c", i) -> {
                    val n = s.indexOf("$c$c", i + 2)
                    if (n > i + 2 && !s[i + 2].isWhitespace()) { flush(); out.add(Inline.Bold(inline(s.substring(i + 2, n)))); i = n + 2 } else { buf.append(c); i++ }
                }
                c == '*' || (c == '_' && (i == 0 || !s[i - 1].isLetterOrDigit())) -> {
                    val n = s.indexOf(c, i + 1)
                    if (n > i + 1 && !s[i + 1].isWhitespace() && (c == '*' || n + 1 >= s.length || !s[n + 1].isLetterOrDigit())) { flush(); out.add(Inline.Italic(inline(s.substring(i + 1, n)))); i = n + 1 } else { buf.append(c); i++ }
                }
                c == '~' && s.startsWith("~~", i) -> {
                    val n = s.indexOf("~~", i + 2)
                    if (n > i + 2) { flush(); out.add(Inline.Strike(inline(s.substring(i + 2, n)))); i = n + 2 } else { buf.append(c); i++ }
                }
                c == '[' -> {
                    val close = s.indexOf(']', i + 1)
                    if (close > i && s.startsWith("](", close)) {
                        val end = s.indexOf(')', close + 2)
                        if (end > close) { flush(); out.add(Inline.Link(inline(s.substring(i + 1, close)), s.substring(close + 2, end).trim())); i = end + 1; continue }
                    }
                    buf.append(c); i++
                }
                else -> { buf.append(c); i++ }
            }
        }
        flush()
        return out
    }

    /** Only http/https/mailto links are ever opened from rendered model output. */
    fun isSafeUrl(url: String): Boolean = url.trim().lowercase().let { it.startsWith("https://") || it.startsWith("http://") || it.startsWith("mailto:") }

    fun plainText(inlines: List<Inline>): String = inlines.joinToString("") {
        when (it) {
            is Inline.Text -> it.text; is Inline.Code -> it.text; is Inline.Bold -> plainText(it.children); is Inline.Italic -> plainText(it.children)
            is Inline.Strike -> plainText(it.children); is Inline.Link -> plainText(it.label)
        }
    }
}
