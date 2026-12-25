package dev.porthub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** The Markdown that release notes use: headings, lists, paragraphs, code, bold, italic and links. Anything else stays as written. */
internal object Markdown {
    sealed interface Block
    data class Heading(val level: Int, val text: String) : Block
    data class Paragraph(val text: String) : Block
    /** [marker]: "•", or the number of a numbered list. */
    data class Item(val depth: Int, val marker: String, val text: String) : Block
    data class Code(val text: String) : Block
    data object Rule : Block

    data class Span(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false, val url: String? = null)

    private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val HEADING = Regex("^ {0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val RULE = Regex("^ {0,3}(-{3,}|\\*{3,}|_{3,})\\s*$")
    private val ITEM = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$")

    fun blocks(source: String): List<Block> {
        val out = mutableListOf<Block>()
        var open = false // whether the next plain line belongs to the last block
        var code: MutableList<String>? = null
        for (line in source.replace(COMMENT, "").replace("\r\n", "\n").lines()) {
            if (line.trimStart().startsWith("```")) {
                val c = code
                if (c == null) code = mutableListOf() else { out += Code(c.joinToString("\n")); code = null }
                open = false
                continue
            }
            if (code != null) { code.add(line); continue }
            val heading = HEADING.find(line)
            val item = ITEM.find(line)
            when {
                line.isBlank() -> open = false
                heading != null -> { out += Heading(heading.groupValues[1].length, heading.groupValues[2]); open = false }
                RULE.matches(line) -> { out += Rule; open = false }
                item != null -> {
                    val (indent, mark, text) = item.destructured
                    out += Item(minOf(indent.replace("\t", "    ").length / 2, 3), if (mark[0].isDigit()) mark else "•", text.trim())
                    open = true
                }
                open -> when (val last = out.last()) {
                    is Item -> out[out.lastIndex] = last.copy(text = last.text + "\n" + line.trim())
                    is Paragraph -> out[out.lastIndex] = last.copy(text = last.text + "\n" + line.trim())
                    else -> out += Paragraph(line.trim())
                }
                else -> { out += Paragraph(line.trim()); open = true }
            }
        }
        code?.let { out += Code(it.joinToString("\n")) }
        return out
    }

    // In order: a backslash escape, code, a link or image, bold, italic, a bare address.
    private val INLINE = Regex(
        "\\\\([\\\\`*_\\[\\]()#+.!-])" +
            "|`([^`]+)`" +
            "|!?\\[([^\\]]*)\\]\\(([^\\s)]+)[^)]*\\)" +
            "|\\*\\*(.+?)\\*\\*|(?<!\\w)__(.+?)__(?!\\w)" +
            "|\\*(?![\\s*])([^*]+?)(?<!\\s)\\*|(?<!\\w)_(?![\\s_])([^_]+?)(?<!\\s)_(?!\\w)" +
            "|(https?://[^\\s<>()]+)",
    )

    fun spans(text: String, base: Span = Span("")): List<Span> {
        val out = mutableListOf<Span>()
        fun plain(s: String) {
            if (s.isEmpty()) return
            val last = out.lastOrNull()
            if (last != null && last == base.copy(text = last.text)) out[out.lastIndex] = last.copy(text = last.text + s) else out += base.copy(text = s)
        }
        var at = 0
        while (true) {
            val m = INLINE.find(text, at) ?: break
            plain(text.substring(at, m.range.first))
            at = m.range.last + 1
            fun group(i: Int) = m.groups[i]?.value
            val bold = group(5) ?: group(6)
            val italic = group(7) ?: group(8)
            when {
                group(1) != null -> plain(group(1)!!)
                group(2) != null -> out += base.copy(text = group(2)!!, code = true)
                group(4) != null -> out += spans(group(3)!!, base.copy(url = web(group(4)!!) ?: base.url))
                bold != null -> out += spans(bold, base.copy(bold = true))
                italic != null -> out += spans(italic, base.copy(italic = true))
                else -> {
                    val url = group(9)!!.trimEnd('.', ',', ';', ':', '!', '?')
                    at = m.range.first + url.length
                    out += base.copy(text = url, url = base.url ?: url)
                }
            }
        }
        plain(text.substring(at))
        return out
    }

    /** Only web pages open: a note can't start another app through its own kind of address. */
    private fun web(url: String) = url.takeIf { it.startsWith("https://") || it.startsWith("http://") }
}

/** [source] as formatted text. [limit]: only its first blocks. */
@Composable
internal fun MarkdownText(source: String, modifier: Modifier = Modifier, limit: Int = Int.MAX_VALUE, color: Color = PanelColors.subtle) {
    val blocks = remember(source, limit) { Markdown.blocks(source).take(limit) }
    val body = MaterialTheme.typography.bodyMedium
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (b in blocks) when (b) {
            is Markdown.Heading -> Text(
                inline(b.text), Modifier.padding(top = 4.dp), color = Color.White, fontWeight = FontWeight.Bold,
                style = if (b.level <= 2) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
            )
            is Markdown.Paragraph -> Text(inline(b.text), style = body, color = color)
            is Markdown.Item -> Row(Modifier.padding(start = (b.depth * 16).dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(b.marker, style = body, color = color)
                Text(inline(b.text), Modifier.weight(1f), style = body, color = color)
            }
            is Markdown.Code -> Text(
                b.text, Modifier.fillMaxWidth().background(PanelColors.item, Corner).padding(10.dp),
                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = color,
            )
            Markdown.Rule -> HorizontalDivider(color = PanelColors.line)
        }
    }
}

@Composable
private fun inline(text: String): AnnotatedString {
    val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary))
    return remember(text, link) {
        buildAnnotatedString {
            for (s in Markdown.spans(text)) {
                val style = SpanStyle(
                    fontWeight = if (s.bold) FontWeight.Bold else null, color = if (s.bold && s.url == null) Color.White else Color.Unspecified,
                    fontStyle = if (s.italic) FontStyle.Italic else null, fontFamily = if (s.code) FontFamily.Monospace else null,
                    background = if (s.code) PanelColors.item else Color.Unspecified,
                )
                if (s.url == null) withStyle(style) { append(s.text) }
                else withLink(LinkAnnotation.Url(s.url, link)) { withStyle(style) { append(s.text) } }
            }
        }
    }
}
