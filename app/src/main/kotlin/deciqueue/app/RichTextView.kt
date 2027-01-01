package deciqueue.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import deciqueue.v1.RichText

/*
 * Draws what RichText (:v1) reads. Colors come from the theme and sizes follow
 * the text, so both hold in the dark theme and with a large system font.
 */

private fun AnnotatedString.Builder.append(spans: List<RichText.Span>, codeBackground: Color, linkColor: Color, onLink: ((String) -> Unit)?) {
    spans.forEach { s ->
        val style = SpanStyle(
            // Null keeps the weight of the text around it (a title is already bold).
            fontWeight = if (s.bold) FontWeight.Bold else null,
            fontStyle = if (s.italic) FontStyle.Italic else null,
            fontFamily = if (s.code) FontFamily.Monospace else null,
            background = if (s.code) codeBackground else Color.Unspecified,
        )
        val url = s.link
        if (url != null && onLink != null) {
            val look = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
            withLink(LinkAnnotation.Clickable(url, look) { onLink(url) }) { withStyle(style) { append(s.text) } }
        } else withStyle(style) { append(s.text) }
    }
}

@Composable
private fun annotated(spans: List<RichText.Span>, onLink: ((String) -> Unit)? = null): AnnotatedString {
    val code = LocalContentColor.current.copy(alpha = 0.10f)
    val link = MaterialTheme.colorScheme.primary
    return remember(spans, code, link, onLink) { buildAnnotatedString { append(spans, code, link, onLink) } }
}

/** A one-line field (question, option label) with its marks drawn; links are only text. */
@Composable
internal fun inlineText(text: String): AnnotatedString = annotated(remember(text) { RichText.inline(text) })

/** The start of a longer field for the cover: same lines, no links. */
@Composable
internal fun summaryText(text: String): AnnotatedString = annotated(remember(text) { summarySpans(text) })

/** The same, only to be measured: the colors do not matter. */
internal fun summaryString(text: String): AnnotatedString = buildAnnotatedString { append(summarySpans(text), Color.Unspecified, Color.Unspecified, null) }

private fun summarySpans(text: String): List<RichText.Span> =
    RichText.blocks(text).flatMapIndexed { i, b ->
        val before = (if (i > 0) "\n" else "") + if (b is RichText.Item) "    ".repeat(b.depth) + b.marker + " " else ""
        val note = if (b is RichText.Item && b.note.isNotEmpty()) listOf(RichText.Span(" ")) + b.note else emptyList()
        listOf(RichText.Span(before)) + b.spans + note
    }

/**
 * A longer field as paragraphs and lists. A second line of an item lines up
 * under the first, and a note ("→ recommended: Yes") stands on its own line,
 * highlighted: it is what the person looks for.
 * The screen reader takes one block at a time and skips the bullets, but reads
 * the numbers. [onLink] null: links are only text (inside a button).
 */
@Composable
internal fun RichTextView(text: String, tag: String, style: TextStyle = MaterialTheme.typography.bodyMedium, onLink: ((String) -> Unit)? = null) {
    val blocks = remember(text) { RichText.blocks(text) }
    val markerWidth = with(LocalDensity.current) { 14.sp.toDp() }
    Column(Modifier.fillMaxWidth().testTag(tag)) {
        blocks.forEachIndexed { i, block ->
            val before = blocks.getOrNull(i - 1)
            val gap = when {
                before == null -> 0.dp
                // Decisions with their answer below each are apart from one another.
                before is RichText.Item && before.note.isNotEmpty() -> 14.dp
                block is RichText.Item && (before is RichText.Item || (before as RichText.Paragraph).lead) -> 6.dp
                else -> 10.dp
            }
            when (block) {
                is RichText.Paragraph ->
                    if (block.note) Note(block.spans, Modifier.padding(top = gap).testTag("$tag-p$i"), style, onLink)
                    else Text(annotated(block.spans, onLink), Modifier.padding(top = gap).testTag("$tag-p$i"),
                        style = style, fontWeight = if (block.lead) FontWeight.SemiBold else null)
                is RichText.Item -> Row(
                    Modifier.padding(top = gap, start = (markerWidth + 6.dp) * block.depth).semantics(mergeDescendants = true) {}.testTag("$tag-i$i"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(block.marker, Modifier.widthIn(min = markerWidth).then(if (block.marker == "•") Modifier.clearAndSetSemantics {} else Modifier), style = style)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (block.note.isEmpty()) 0.dp else 4.dp)) {
                        Text(annotated(block.spans, onLink), Modifier.testTag("$tag-i$i-text"), style = style)
                        if (block.note.isNotEmpty()) Note(block.note, Modifier.testTag("$tag-i$i-note"), style, onLink)
                    }
                }
            }
        }
    }
}

/** A labelled remark, on a patch of color; inside a button (no links) only heavier, the button has its own color. */
@Composable
private fun Note(spans: List<RichText.Span>, modifier: Modifier, style: TextStyle, onLink: ((String) -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    if (onLink == null) {
        Text(annotated(spans), modifier, style = style, fontWeight = FontWeight.SemiBold)
        return
    }
    Text(annotated(spans, onLink), modifier.background(colors.secondaryContainer, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
        style = style, fontWeight = FontWeight.SemiBold, color = colors.onSecondaryContainer)
}
