package app.omniagent.core.highlight

enum class TokenKind { PLAIN, KEYWORD, STRING, COMMENT, NUMBER, TYPE, ANNOTATION, TAG, ATTRIBUTE, PUNCT }

data class Token(val start: Int, val end: Int, val kind: TokenKind)

/** Lightweight lexer-based highlighter. Never throws, runs in O(n) and tolerates half-typed code. */
object Highlighter {
    private class Lang(
        val keywords: Set<String>, val lineComments: List<String> = listOf("//"), val block: Pair<String, String>? = "/*" to "*/",
        val quotes: String = "\"'", val tripleQuotes: Boolean = false, val annotations: Boolean = false, val backtickStrings: Boolean = false,
    )

    private fun kw(s: String) = s.split(' ', '\n').filter { it.isNotBlank() }.toSet()

    private val c = kw("if else for while do switch case break continue return goto typedef struct union enum static const void int char long short float double unsigned signed sizeof extern volatile inline")
    private val kotlin = kw("package import class interface object fun val var if else when for while do return break continue in is as try catch finally throw null true false this super override open abstract sealed data enum annotation companion private public protected internal suspend inline reified lateinit by init constructor typealias where out vararg operator infix tailrec const crossinline noinline")
    private val java = kw("package import class interface enum extends implements new if else for while do switch case default return break continue try catch finally throw throws null true false this super public private protected static final abstract synchronized volatile transient void int long double float boolean char byte short instanceof var record sealed permits")
    private val js = kw("const let var function return if else for while do switch case default break continue new delete typeof instanceof in of class extends super this import export from as async await yield try catch finally throw null undefined true false void static get set interface type enum implements public private protected readonly namespace declare abstract")
    private val py = kw("def class return if elif else for while in not and or is None True False import from as try except finally raise with lambda pass break continue yield global nonlocal assert del async await self")
    private val sh = kw("if then else elif fi for while do done case esac in function return exit export local echo cd set unset source")
    private val sql = kw("select from where insert into values update set delete create table alter drop index join left right inner outer on group by order having limit offset and or not null as distinct union all primary key foreign references default unique SELECT FROM WHERE INSERT INTO VALUES UPDATE SET DELETE CREATE TABLE ALTER DROP INDEX JOIN LEFT RIGHT INNER OUTER ON GROUP BY ORDER HAVING LIMIT OFFSET AND OR NOT NULL AS DISTINCT UNION ALL PRIMARY KEY FOREIGN REFERENCES DEFAULT UNIQUE")
    private val css = kw("important inherit initial unset none auto")
    private val yaml = kw("true false null yes no on off")
    private val json = kw("true false null")
    private val rust = kw("fn let mut const static struct enum impl trait pub use mod crate self super match if else for while loop return break continue as in ref move async await dyn where type unsafe true false")
    private val go = kw("package import func var const type struct interface map chan go defer return if else for range switch case default break continue select nil true false")

    private val langs: Map<String, Lang> = mapOf(
        "kotlin" to Lang(kotlin, annotations = true, tripleQuotes = true), "java" to Lang(java, annotations = true),
        "javascript" to Lang(js, backtickStrings = true), "typescript" to Lang(js, backtickStrings = true),
        "c" to Lang(c), "cpp" to Lang(c + kw("class namespace template typename new delete public private protected virtual override bool true false nullptr using auto")),
        "python" to Lang(py, lineComments = listOf("#"), block = null, tripleQuotes = true, annotations = true),
        "shell" to Lang(sh, lineComments = listOf("#"), block = null), "sql" to Lang(sql, lineComments = listOf("--"), block = "/*" to "*/", quotes = "'\""),
        "css" to Lang(css, lineComments = emptyList()), "yaml" to Lang(yaml, lineComments = listOf("#"), block = null),
        "json" to Lang(json, lineComments = emptyList(), block = null, quotes = "\""),
        "rust" to Lang(rust), "go" to Lang(go, backtickStrings = true), "gradle" to Lang(kotlin + kw("plugins dependencies android repositories apply implementation"), annotations = false, tripleQuotes = true),
    )

    private val aliases = mapOf(
        "kt" to "kotlin", "kts" to "gradle", "gradle" to "gradle", "js" to "javascript", "jsx" to "javascript", "mjs" to "javascript", "ts" to "typescript", "tsx" to "typescript",
        "py" to "python", "sh" to "shell", "bash" to "shell", "zsh" to "shell", "yml" to "yaml", "h" to "c", "hpp" to "cpp", "cc" to "cpp", "cxx" to "cpp", "rs" to "rust",
        "htm" to "html", "svg" to "xml", "xml" to "xml", "html" to "html", "md" to "markdown", "markdown" to "markdown", "scss" to "css", "properties" to "yaml", "toml" to "yaml",
    )

    /** Resolves a fence language or file name/extension to a supported language id, or null. */
    fun languageFor(nameOrExt: String?): String? {
        if (nameOrExt.isNullOrBlank()) return null
        val ext = nameOrExt.substringAfterLast('.').lowercase().trim()
        if (nameOrExt.endsWith("build.gradle.kts") || nameOrExt.endsWith("settings.gradle.kts")) return "gradle"
        val id = aliases[ext] ?: ext
        return if (id in langs || id in setOf("html", "xml", "markdown")) id else null
    }

    fun tokenize(language: String?, text: String): List<Token> {
        val id = languageFor(language) ?: return emptyList()
        return try {
            when (id) { "html", "xml" -> markup(text); "markdown" -> markdown(text); else -> lex(langs.getValue(id), text, id) }
        } catch (_: Exception) { emptyList() }
    }

    private fun lex(l: Lang, s: String, id: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        val n = s.length
        fun add(a: Int, b: Int, k: TokenKind) { if (b > a) out.add(Token(a, b, k)) }
        while (i < n) {
            val ch = s[i]
            val lc = l.lineComments.firstOrNull { s.startsWith(it, i) }
            when {
                lc != null -> { val e = s.indexOf('\n', i).let { if (it < 0) n else it }; add(i, e, TokenKind.COMMENT); i = e }
                l.block != null && s.startsWith(l.block.first, i) -> { val e = s.indexOf(l.block.second, i + l.block.first.length).let { if (it < 0) n else it + l.block.second.length }; add(i, e, TokenKind.COMMENT); i = e }
                l.tripleQuotes && (s.startsWith("\"\"\"", i) || s.startsWith("'''", i)) -> { val q = s.substring(i, i + 3); val e = s.indexOf(q, i + 3).let { if (it < 0) n else it + 3 }; add(i, e, TokenKind.STRING); i = e }
                ch in l.quotes || (l.backtickStrings && ch == '`') -> {
                    var j = i + 1
                    while (j < n && s[j] != ch && (s[j] != '\n' || ch == '`')) { if (s[j] == '\\') j++; j++ }
                    val e = minOf(if (j < n && s[j] == ch) j + 1 else j, n)
                    add(i, e, if (id == "json" && isJsonKey(s, e)) TokenKind.ATTRIBUTE else TokenKind.STRING); i = e
                }
                ch.isDigit() || (ch == '.' && i + 1 < n && s[i + 1].isDigit() && (i == 0 || !s[i - 1].isLetterOrDigit())) -> {
                    var j = i + 1
                    while (j < n && (s[j].isLetterOrDigit() || s[j] == '.' || s[j] == '_')) j++
                    add(i, j, TokenKind.NUMBER); i = j
                }
                ch == '@' && l.annotations -> { var j = i + 1; while (j < n && (s[j].isLetterOrDigit() || s[j] == '_' || s[j] == '.')) j++; add(i, j, TokenKind.ANNOTATION); i = j }
                ch.isLetter() || ch == '_' || ch == '$' -> {
                    var j = i + 1
                    while (j < n && (s[j].isLetterOrDigit() || s[j] == '_' || s[j] == '$' || (id == "css" && s[j] == '-'))) j++
                    val w = s.substring(i, j)
                    when {
                        w in l.keywords -> add(i, j, TokenKind.KEYWORD)
                        id == "yaml" && s.getOrNull(j) == ':' -> add(i, j, TokenKind.ATTRIBUTE)
                        id == "css" && s.getOrNull(j) == ':' -> add(i, j, TokenKind.ATTRIBUTE)
                        w[0].isUpperCase() && id != "shell" && id != "sql" -> add(i, j, TokenKind.TYPE)
                    }
                    i = j
                }
                ch == '#' && id == "css" -> { var j = i + 1; while (j < n && (s[j].isLetterOrDigit())) j++; add(i, j, TokenKind.NUMBER); i = j }
                else -> i++
            }
        }
        return out
    }

    private fun isJsonKey(s: String, after: Int): Boolean { var j = after; while (j < s.length && s[j] == ' ') j++; return j < s.length && s[j] == ':' }

    private fun markup(s: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        val n = s.length
        while (i < n) {
            if (s.startsWith("<!--", i)) { val e = s.indexOf("-->", i + 4).let { if (it < 0) n else it + 3 }; out.add(Token(i, e, TokenKind.COMMENT)); i = e; continue }
            if (s[i] == '<' && i + 1 < n && (s[i + 1].isLetter() || s[i + 1] == '/' || s[i + 1] == '!' || s[i + 1] == '?')) {
                var j = i + 1
                if (s[j] == '/' || s[j] == '!' || s[j] == '?') j++
                val nameStart = j
                while (j < n && (s[j].isLetterOrDigit() || s[j] in ":-_.")) j++
                out.add(Token(i, j, TokenKind.TAG)); if (nameStart == j) { i = j; continue }
                while (j < n && s[j] != '>') {
                    when {
                        s[j] == '"' || s[j] == '\'' -> { val q = s[j]; val e = s.indexOf(q, j + 1).let { if (it < 0) n else it + 1 }; out.add(Token(j, e, TokenKind.STRING)); j = e }
                        s[j].isLetter() -> { val a = j; while (j < n && (s[j].isLetterOrDigit() || s[j] in ":-_.")) j++; out.add(Token(a, j, TokenKind.ATTRIBUTE)) }
                        else -> j++
                    }
                }
                if (j < n) { out.add(Token(j, j + 1, TokenKind.TAG)); j++ }
                i = j; continue
            }
            i++
        }
        return out
    }

    private fun markdown(s: String): List<Token> {
        val out = ArrayList<Token>()
        var pos = 0
        var inFence = false
        for (line in s.split('\n')) {
            val end = pos + line.length
            when {
                line.trimStart().startsWith("```") -> { out.add(Token(pos, end, TokenKind.COMMENT)); inFence = !inFence }
                inFence -> out.add(Token(pos, end, TokenKind.STRING))
                line.startsWith("#") -> out.add(Token(pos, end, TokenKind.KEYWORD))
                line.trimStart().startsWith(">") -> out.add(Token(pos, end, TokenKind.COMMENT))
                else -> Regex("`[^`\n]+`").findAll(line).forEach { out.add(Token(pos + it.range.first, pos + it.range.last + 1, TokenKind.STRING)) }
            }
            pos = end + 1
        }
        return out
    }
}
