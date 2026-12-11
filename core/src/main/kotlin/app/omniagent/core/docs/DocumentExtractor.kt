package app.omniagent.core.docs

import app.omniagent.core.highlight.Highlighter
import app.omniagent.core.json.Jx
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import java.util.zip.ZipInputStream

enum class DocKind { TEXT, CODE, CSV, JSON, DOCX, PDF, IMAGE, UNSUPPORTED }

data class ExtractedDoc(
    val name: String,
    val kind: DocKind,
    val text: String,
    /** Honest notes shown to the user and the model: truncation, extraction quality, unsupported content. */
    val notices: List<String>,
    val totalChars: Int,
    val truncated: Boolean,
)

object DocumentExtractor {
    const val MAX_FILE_BYTES = 20L * 1024 * 1024
    const val DEFAULT_MAX_CHARS = 60_000
    private const val MAX_ZIP_ENTRY = 20 * 1024 * 1024

    fun kindOf(name: String): DocKind = when (name.substringAfterLast('.', "").lowercase()) {
        "txt", "log", "text", "rtf" -> DocKind.TEXT
        "md", "markdown" -> DocKind.TEXT
        "csv", "tsv" -> DocKind.CSV
        "json", "jsonl" -> DocKind.JSON
        "docx" -> DocKind.DOCX
        "pdf" -> DocKind.PDF
        "png", "jpg", "jpeg", "webp", "gif" -> DocKind.IMAGE
        else -> if (Highlighter.languageFor(name) != null || name.substringAfterLast('.', "").lowercase() in setOf("gradle", "kts", "toml", "ini", "cfg", "env", "sql", "properties", "xml", "html", "css")) DocKind.CODE else DocKind.UNSUPPORTED
    }

    /** [pdfBytes] with a natively-capable provider should be sent as a document block instead (see ProviderConfig.nativeDocuments). */
    fun extract(name: String, bytes: ByteArray, maxChars: Int = DEFAULT_MAX_CHARS): ExtractedDoc {
        val notices = ArrayList<String>()
        if (bytes.size > MAX_FILE_BYTES) return ExtractedDoc(name, kindOf(name), "", listOf("File is larger than ${MAX_FILE_BYTES / (1024 * 1024)} MB and was not read."), 0, false)
        val kind = kindOf(name)
        val raw: String = when (kind) {
            DocKind.TEXT, DocKind.CODE -> decodeText(bytes, notices)
            DocKind.CSV -> decodeText(bytes, notices)
            DocKind.JSON -> decodeText(bytes, notices).let { t -> if (name.endsWith(".jsonl", true)) t else Jx.parseOrNull(t)?.let { Jx.pretty(it) } ?: t.also { notices.add("The file is not valid JSON; showing it as plain text.") } }
            DocKind.DOCX -> docx(bytes, notices)
            DocKind.PDF -> pdf(bytes, notices)
            DocKind.IMAGE -> return ExtractedDoc(name, kind, "", listOf("Images are sent as image attachments, not as text."), 0, false)
            DocKind.UNSUPPORTED -> {
                if (looksBinary(bytes)) return ExtractedDoc(name, kind, "", listOf("'$name' is a binary format that cannot be read as text."), 0, false)
                notices.add("Unknown file type; read as plain text."); decodeText(bytes, notices)
            }
        }
        val truncated = raw.length > maxChars
        if (truncated) notices.add("Truncated: only the first $maxChars of ${raw.length} characters are included.")
        return ExtractedDoc(name, kind, raw.take(maxChars), notices, raw.length, truncated)
    }

    fun looksBinary(b: ByteArray): Boolean { val n = minOf(b.size, 4096); var bad = 0; for (i in 0 until n) { val x = b[i].toInt() and 0xff; if (x == 0 || (x < 9) || (x in 14..31)) bad++ }; return n > 0 && bad * 100 / n > 5 }

    private fun decodeText(b: ByteArray, notices: MutableList<String>): String {
        if (looksBinary(b)) { notices.add("The file looks binary; extracted text may be garbled."); }
        val s = if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) String(b, 2, b.size - 2, Charsets.UTF_16LE)
        else if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) String(b, 2, b.size - 2, Charsets.UTF_16BE)
        else String(b, Charsets.UTF_8).removePrefix("﻿")
        return s
    }

    /** Splits text into chunks of about [size] characters on line boundaries (for long documents sent in parts). */
    fun chunk(text: String, size: Int = 12_000): List<String> {
        if (text.length <= size) return listOf(text)
        val out = ArrayList<String>(); val cur = StringBuilder()
        for (line in text.split('\n')) {
            if (cur.length + line.length + 1 > size && cur.isNotEmpty()) { out.add(cur.toString()); cur.clear() }
            var l = line
            while (l.length > size) { out.add(l.take(size)); l = l.drop(size) }
            cur.append(l).append('\n')
        }
        if (cur.isNotEmpty()) out.add(cur.toString().trimEnd('\n'))
        return out
    }

    // ---- DOCX ----------------------------------------------------------------------------------------------

    private fun docx(bytes: ByteArray, notices: MutableList<String>): String {
        var xml: String? = null
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.name == "word/document.xml") {
                        val out = ByteArrayOutputStream(); val buf = ByteArray(16384); var total = 0
                        while (true) { val n = z.read(buf); if (n < 0) break; total += n; if (total > MAX_ZIP_ENTRY) { notices.add("The document is very large; reading stopped early."); break }; out.write(buf, 0, n) }
                        xml = out.toString("UTF-8"); break
                    }
                }
            }
        } catch (e: Exception) { notices.add("Could not open the DOCX file (${e.javaClass.simpleName})."); return "" }
        val doc = xml ?: run { notices.add("This does not look like a DOCX file (no word/document.xml)."); return "" }
        notices.add("DOCX text was extracted; images, charts and complex layout are not included.")
        var s = doc.replace(Regex("<w:tab\\s*/>"), "\t").replace(Regex("<w:br\\s*/>"), "\n").replace(Regex("</w:p>"), "\n").replace(Regex("</w:tc>"), "\t")
        s = Regex("<w:t(?:\\s[^>]*)?>([^<]*)</w:t>|(\n+)|(\t)").replace(s) { m -> m.groupValues[1].ifEmpty { m.groupValues[2].ifEmpty { m.groupValues[3] } } }
        s = Regex("<[^>]+>").replace(s, "")
        return app.omniagent.core.web.HtmlText.decodeEntities(s).replace(Regex("\n{3,}"), "\n\n").trim()
    }

    // ---- PDF (best effort) ---------------------------------------------------------------------------------

    /**
     * Minimal PDF text extraction: inflates content streams and reads Tj/TJ strings. It handles simple text PDFs only;
     * scanned pages, custom font encodings and complex layouts produce little or garbled text, and the user is told so.
     */
    private fun pdf(bytes: ByteArray, notices: MutableList<String>): String {
        notices.add("PDF text was extracted with a basic reader: layout, tables and scanned pages are not supported. Use a provider with native PDF support for better results.")
        val raw = String(bytes, Charsets.ISO_8859_1)
        val out = StringBuilder()
        var pos = 0
        var streams = 0
        while (true) {
            val s = raw.indexOf("stream", pos); if (s < 0) break
            var start = s + 6
            if (raw.startsWith("\r\n", start)) start += 2 else if (raw.startsWith("\n", start)) start += 1
            val e = raw.indexOf("endstream", start); if (e < 0) break
            val dictStart = raw.lastIndexOf("obj", s).let { if (it < 0) 0 else it }
            val dict = raw.substring(dictStart, s)
            pos = e + 9
            if (dict.contains("/Image") || dict.contains("/XRef") || dict.contains("/FontFile")) continue
            val data = bytes.copyOfRange(start, e)
            val content = if (dict.contains("FlateDecode")) inflate(data) ?: continue else data
            val text = textOps(String(content, Charsets.ISO_8859_1))
            if (text.isNotBlank()) { out.append(text).append("\n\n"); streams++ }
            if (out.length > 2_000_000) break
        }
        if (out.isBlank()) notices.add("No readable text was found. The PDF may be scanned images or use an unsupported encoding.")
        return out.toString().trim()
    }

    private fun inflate(d: ByteArray): ByteArray? = try {
        val inf = Inflater(); inf.setInput(d)
        val out = ByteArrayOutputStream(); val buf = ByteArray(16384)
        while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; out.write(buf, 0, n); if (out.size() > 30_000_000) break }
        inf.end(); out.toByteArray()
    } catch (_: Exception) { null }

    private fun textOps(c: String): String {
        val out = StringBuilder()
        val re = Regex("\\((?:\\\\.|[^\\\\()])*\\)\\s*Tj|\\[(?:\\((?:\\\\.|[^\\\\()])*\\)|[^\\]()]*)*]\\s*TJ|T\\*|ET|\\bTd\\b|\\bTD\\b|'|\"")
        for (m in re.findAll(c)) {
            val t = m.value
            when {
                t.endsWith("Tj") -> out.append(unescape(t.substringBeforeLast(')').removePrefix("(")))
                t.endsWith("TJ") -> Regex("\\(((?:\\\\.|[^\\\\()])*)\\)").findAll(t).forEach { out.append(unescape(it.groupValues[1])) }
                else -> if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
            }
        }
        return out.toString().lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n")
    }

    private fun unescape(s: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                val n = s[i + 1]
                when {
                    n == 'n' -> { sb.append('\n'); i += 2 }; n == 'r' -> { i += 2 }; n == 't' -> { sb.append('\t'); i += 2 }
                    n in '0'..'7' -> { var j = i + 1; var v = 0; while (j < s.length && j < i + 4 && s[j] in '0'..'7') { v = v * 8 + (s[j] - '0'); j++ }; if (v in 32..255) sb.append(v.toChar()); i = j }
                    else -> { sb.append(n); i += 2 }
                }
            } else { if (ch.code >= 32 || ch == '\n') sb.append(ch); i++ }
        }
        return sb.toString()
    }
}
