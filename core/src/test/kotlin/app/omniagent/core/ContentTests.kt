package app.omniagent.core

import app.omniagent.core.docs.*
import app.omniagent.core.editor.*
import app.omniagent.core.highlight.*
import app.omniagent.core.markdown.*
import app.omniagent.core.provider.TokenUsage
import app.omniagent.core.usage.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MarkdownTest {
    @Test fun blocks() {
        val b = Markdown.parse("# Title\n\nHello **bold** and `code` [x](https://a.b)\n\n- one\n- [x] two\n\n```kotlin\nval a = 1\n```\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n> quote\n\n---")
        assertTrue(b[0] is Block.Heading)
        val p = b[1] as Block.Paragraph
        assertTrue(p.content.any { it is Inline.Bold }); assertTrue(p.content.any { it is Inline.Code }); assertTrue(p.content.any { it is Inline.Link })
        assertEquals(true, (b[2] as Block.ListBlock).items[1].checked)
        val code = b[3] as Block.Code
        assertEquals("kotlin", code.language); assertTrue(code.closed)
        assertEquals(1, (b[4] as Block.Table).rows.size)
        assertTrue(b[5] is Block.Quote); assertTrue(b[6] is Block.Rule)
    }

    @Test fun streamingUnclosedFenceAndSafeUrls() {
        val c = Markdown.parse("text\n```python\nprint(1)").last() as Block.Code
        assertFalse(c.closed); assertEquals("print(1)", c.text)
        assertFalse(Markdown.isSafeUrl("javascript:alert(1)")); assertTrue(Markdown.isSafeUrl("https://x.y"))
        assertEquals("a*b", Markdown.plainText(Markdown.inline("a\\*b")))
    }
}

class HighlighterTest {
    private fun kinds(lang: String, s: String) = Highlighter.tokenize(lang, s).map { s.substring(it.start, it.end) to it.kind }

    @Test fun kotlinTokens() {
        val k = kinds("kt", "fun main() { val s = \"hi\" // c\n  @Test x = 42 }")
        assertTrue(k.contains("fun" to TokenKind.KEYWORD)); assertTrue(k.contains("\"hi\"" to TokenKind.STRING)); assertTrue(k.contains("// c" to TokenKind.COMMENT))
        assertTrue(k.contains("42" to TokenKind.NUMBER)); assertTrue(k.contains("@Test" to TokenKind.ANNOTATION))
    }

    @Test fun jsonXmlAndUnknown() {
        assertTrue(kinds("json", "{\"a\": 1}").contains("\"a\"" to TokenKind.ATTRIBUTE))
        val x = kinds("xml", "<a b=\"c\">t</a>")
        assertTrue(x.contains("<a" to TokenKind.TAG)); assertTrue(x.contains("b" to TokenKind.ATTRIBUTE)); assertTrue(x.contains("\"c\"" to TokenKind.STRING))
        assertTrue(Highlighter.tokenize("nonsense", "x").isEmpty())
        assertEquals("gradle", Highlighter.languageFor("app/build.gradle.kts"))
        Highlighter.tokenize("kotlin", "val s = \"unterminated\n/* open") // must not throw
    }
}

class EditorTest {
    @Test fun undoRedoCoalesces() {
        val h = EditHistory(EditorSnapshot("", 0))
        h.record(EditorSnapshot("a", 1), 0); h.record(EditorSnapshot("ab", 2), 100); h.record(EditorSnapshot("abc", 3), 5000)
        assertEquals("ab", h.undo()!!.text); assertEquals("", h.undo()!!.text); assertNull(h.undo())
        assertEquals("ab", h.redo()!!.text)
        h.record(EditorSnapshot("zz", 2), 9000); assertFalse(h.canRedo)
    }

    @Test fun findReplace() {
        assertEquals(2, FindEngine.findAll("Foo foo", "foo").size); assertEquals(1, FindEngine.findAll("Foo foo", "foo", caseSensitive = true).size)
        assertEquals("X-X", FindEngine.replaceAll("a-a", "a", "X").first)
        assertEquals("b1", FindEngine.replaceAll("a1", "(a)(\\d)", "b$2", regex = true).first)
        assertTrue(FindEngine.findAll("x", "(", regex = true).isEmpty()); assertFalse(FindEngine.isValidRegex("("))
        assertEquals(0, FindEngine.findAll("xx", "", regex = true).size)
    }

    @Test fun autoIndentAndComments() {
        val (t, c) = EditorOps.newline("  if (x) {}", 10)
        assertEquals("  if (x) {\n      \n  }", t); assertEquals(10 + 1 + 6, c)
        assertEquals("// a\n\n// b", EditorOps.toggleLineComment("a\n\nb", 0, 4, "//").replace("// a\n\n// b", "// a\n\n// b"))
        assertEquals("a\nb", EditorOps.toggleLineComment("// a\n// b", 0, 8, "//"))
        assertEquals("    a\n    b", EditorOps.indentLines("a\nb", 0, 3, false)); assertEquals("a", EditorOps.indentLines("    a", 0, 0, true))
    }
}

class DocumentTest {
    @Test fun textJsonCsvAndTruncation() {
        val big = "line\n".repeat(100)
        val d = DocumentExtractor.extract("a.txt", big.toByteArray(), 50)
        assertTrue(d.truncated); assertTrue(d.notices.any { it.contains("Truncated") }); assertEquals(500, d.totalChars)
        assertTrue(DocumentExtractor.extract("a.json", "{\"a\":1}".toByteArray()).text.contains("\n"))
        assertEquals(DocKind.CSV, DocumentExtractor.kindOf("x.csv")); assertEquals(DocKind.CODE, DocumentExtractor.kindOf("Main.kt"))
        assertTrue(DocumentExtractor.extract("x.bin", ByteArray(100)).text.isEmpty())
        assertTrue(DocumentExtractor.chunk("ab\n".repeat(100), 50).all { it.length <= 51 })
    }

    @Test fun docx() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("word/document.xml")); z.write("<w:document><w:p><w:r><w:t>Hello &amp; </w:t></w:r><w:r><w:t xml:space=\"preserve\">world</w:t></w:r></w:p><w:p><w:r><w:t>Line2</w:t></w:r></w:p></w:document>".toByteArray()); z.closeEntry() }
        val d = DocumentExtractor.extract("a.docx", out.toByteArray())
        assertEquals("Hello & world\nLine2", d.text); assertTrue(d.notices.isNotEmpty())
        assertTrue(DocumentExtractor.extract("bad.docx", "nope".toByteArray()).text.isEmpty())
    }

    @Test fun pdfBestEffortWithHonestNotice() {
        val content = "BT /F1 12 Tf (Hello PDF) Tj ET BT [(Wor) -20 (ld)] TJ ET".toByteArray(Charsets.ISO_8859_1)
        val def = Deflater(); def.setInput(content); def.finish(); val buf = ByteArray(1000); val n = def.deflate(buf)
        val pdf = "%PDF-1.4\n1 0 obj\n<< /Filter /FlateDecode >>\nstream\n".toByteArray(Charsets.ISO_8859_1) + buf.copyOf(n) + "\nendstream\nendobj\n".toByteArray()
        val d = DocumentExtractor.extract("a.pdf", pdf)
        assertTrue(d.text, d.text.contains("Hello PDF")); assertTrue(d.text.contains("World")); assertTrue(d.notices.any { it.contains("basic reader") })
        assertTrue(DocumentExtractor.extract("scan.pdf", "%PDF-1.4".toByteArray()).notices.any { it.contains("No readable text") })
    }
}

class CostTest {
    @Test fun neverInvents() {
        assertNull(Cost.estimate(TokenUsage(promptTokens = 10, completionTokens = 5), null))
        assertNull(Cost.estimate(null, Pricing(1.0, 2.0)))
        assertEquals(0.5, Cost.estimate(TokenUsage(promptTokens = 1, costUsd = 0.5), null)!!, 1e-9)
        assertEquals(3.0, Cost.estimate(TokenUsage(promptTokens = 1_000_000, completionTokens = 1_000_000), Pricing(1.0, 2.0))!!, 1e-9)
        assertEquals("Unknown", Cost.format(null))
    }
}
