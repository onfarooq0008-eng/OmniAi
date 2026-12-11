package app.omniagent.core.web

/** Small dependency-free HTML to readable-text converter for fetched pages. Not a full browser: scripts and styles are dropped. */
object HtmlText {
    data class Page(val title: String?, val text: String)

    private val entities = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "mdash" to "—", "ndash" to "–", "hellip" to "…", "copy" to "©", "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“")

    fun decodeEntities(s: String): String = Regex("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);").replace(s) { m ->
        val g = m.groupValues[1]
        when {
            g.startsWith("#x") || g.startsWith("#X") -> g.substring(2).toIntOrNull(16)?.let { cp(it) } ?: m.value
            g.startsWith("#") -> g.substring(1).toIntOrNull()?.let { cp(it) } ?: m.value
            else -> entities[g.lowercase()] ?: m.value
        }
    }

    private fun cp(c: Int) = if (c in 1..0x10FFFF) String(Character.toChars(c)) else ""

    private val block = Regex("</?(p|div|br|li|ul|ol|h[1-6]|tr|table|section|article|header|footer|nav|pre|blockquote|hr|form)\\b[^>]*>", RegexOption.IGNORE_CASE)

    fun extract(html: String): Page {
        var s = html
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(s)?.groupValues?.get(1)?.let { decodeEntities(it).trim().replace(Regex("\\s+"), " ") }?.ifBlank { null }
        s = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL).replace(s, " ")
        for (tag in listOf("script", "style", "noscript", "svg", "template", "head"))
            s = Regex("<$tag\\b[^>]*>.*?</$tag\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).replace(s, " ")
        s = Regex("<h([1-6])[^>]*>", RegexOption.IGNORE_CASE).replace(s) { "\n\n" + "#".repeat(it.groupValues[1].toInt()) + " " }
        s = Regex("<li[^>]*>", RegexOption.IGNORE_CASE).replace(s, "\n- ")
        s = block.replace(s, "\n")
        s = Regex("<[^>]+>").replace(s, "")
        s = decodeEntities(s)
        s = s.lines().joinToString("\n") { it.replace(Regex("[ \\t\\u00a0]+"), " ").trim() }
        s = Regex("\n{3,}").replace(s, "\n\n").trim()
        return Page(title, s)
    }
}
