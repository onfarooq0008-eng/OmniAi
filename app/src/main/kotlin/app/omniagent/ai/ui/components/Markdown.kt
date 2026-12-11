package app.omniagent.ai.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.luminance
import app.omniagent.ai.ui.theme.CodeFont
import app.omniagent.ai.ui.theme.syntaxColors
import app.omniagent.core.highlight.Highlighter
import app.omniagent.core.highlight.TokenKind
import app.omniagent.core.markdown.Block
import app.omniagent.core.markdown.Inline
import app.omniagent.core.markdown.Markdown

/** Highlighted text for the editor and code blocks. Unknown languages come back as plain text. */
fun highlightCode(text: String, language: String?, dark: Boolean, plain: Color): AnnotatedString {
    val c = syntaxColors(dark)
    return buildAnnotatedString {
        append(text)
        addStyle(SpanStyle(color = plain), 0, text.length)
        for (t in Highlighter.tokenize(language, text)) {
            if (t.start < 0 || t.end > text.length || t.start >= t.end) continue
            val color = when (t.kind) {
                TokenKind.KEYWORD -> c.keyword; TokenKind.STRING -> c.string; TokenKind.COMMENT -> c.comment; TokenKind.NUMBER -> c.number
                TokenKind.TYPE -> c.type; TokenKind.ANNOTATION -> c.annotation; TokenKind.TAG -> c.tag; TokenKind.ATTRIBUTE -> c.attribute
                else -> null
            } ?: continue
            addStyle(SpanStyle(color = color), t.start, t.end)
        }
    }
}

@Composable
fun CodeBlock(code: String, language: String?, modifier: Modifier = Modifier) {
    val clipboard = LocalClipboardManager.current
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val plain = MaterialTheme.colorScheme.onSurface
    val annotated = remember(code, language, dark) { highlightCode(code, language, dark, plain) }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(language ?: "code", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Icon(Icons.Filled.ContentCopy, contentDescription = "Copy code", modifier = Modifier.width(18.dp)) }
        }
        SelectionContainer {
            Text(annotated, fontFamily = CodeFont, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 12.dp), softWrap = false)
        }
    }
}

private fun inlineToAnnotated(inlines: List<Inline>, linkColor: Color, codeBg: Color): AnnotatedString {
    fun AnnotatedString.Builder.render(list: List<Inline>) {
        for (i in list) when (i) {
            is Inline.Text -> append(i.text)
            is Inline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { render(i.children) }
            is Inline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { render(i.children) }
            is Inline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { render(i.children) }
            is Inline.Code -> withStyle(SpanStyle(fontFamily = CodeFont, background = codeBg, fontSize = 13.sp)) { append(" ${i.text} ") }
            is Inline.Link -> if (Markdown.isSafeUrl(i.url)) {
                withLink(LinkAnnotation.Url(i.url, TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)))) { render(i.label) }
            } else render(i.label)
        }
    }
    return buildAnnotatedString { render(inlines) }
}

/** Renders model output. Links open only for http, https and mailto; HTML in the text is shown as text, never executed. */
@Composable
fun MarkdownView(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { Markdown.parse(text) }
    val link = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (b in blocks) when (b) {
            is Block.Heading -> Text(inlineToAnnotated(b.content, link, codeBg), style = when (b.level) { 1 -> MaterialTheme.typography.titleLarge; 2 -> MaterialTheme.typography.titleMedium; else -> MaterialTheme.typography.labelLarge }, modifier = Modifier.padding(top = 4.dp))
            is Block.Paragraph -> Text(inlineToAnnotated(b.content, link, codeBg), style = MaterialTheme.typography.bodyLarge)
            is Block.Code -> CodeBlock(b.text, b.language)
            is Block.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (it in b.items) Row(Modifier.padding(start = (it.indent * 14).dp)) {
                    val marker = when { it.checked == true -> "☑ "; it.checked == false -> "☐ "; it.ordered -> "${it.number}. "; else -> "• " }
                    Text(marker, style = MaterialTheme.typography.bodyLarge)
                    Text(inlineToAnnotated(it.content, link, codeBg), style = MaterialTheme.typography.bodyLarge)
                }
            }
            is Block.Quote -> Row(Modifier.fillMaxWidth()) {
                Box(Modifier.width(3.dp).background(MaterialTheme.colorScheme.outline))
                Text(inlineToAnnotated(b.content, link, codeBg), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp))
            }
            is Block.Table -> Column(Modifier.horizontalScroll(rememberScrollState()).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainer)) {
                Row { b.header.forEach { c -> Text(inlineToAnnotated(c, link, codeBg), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(140.dp).padding(8.dp)) } }
                HorizontalDivider()
                b.rows.forEach { r -> Row { r.forEach { c -> Text(inlineToAnnotated(c, link, codeBg), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(140.dp).padding(8.dp)) } } }
            }
            Block.Rule -> HorizontalDivider()
        }
    }
}
