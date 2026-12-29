package io.github.soramaru.gitdock.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.soramaru.gitdock.domain.*

@Composable
private fun RichText(spans: List<MarkdownInline>, style: TextStyle = MaterialTheme.typography.bodyMedium) {
    val colors = MaterialTheme.colorScheme
    val annotated = remember(spans, colors) {
        buildAnnotatedString {
            spans.forEach { part ->
                val attributes = SpanStyle(
                    fontWeight = if (MarkdownStyle.BOLD in part.styles) FontWeight.Bold else null,
                    fontStyle = if (MarkdownStyle.ITALIC in part.styles) FontStyle.Italic else null,
                    textDecoration = if (MarkdownStyle.STRIKE in part.styles) TextDecoration.LineThrough else null,
                )
                val start = length
                append(part.text)
                addStyle(attributes, start, length)
                if (MarkdownStyle.CODE in part.styles) addStyle(SpanStyle(fontFamily = FontFamily.Monospace,
                    background = colors.surfaceContainerHighest, color = colors.onSurface), start, length)
                part.url?.let { target ->
                    val links = TextLinkStyles(style = SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline))
                    addLink(LinkAnnotation.Url(target, links), start, length)
                }
            }
        }
    }
    Text(annotated, style = style)
}

@Composable
fun MarkdownContent(markdown: String) {
    val content = remember(markdown) { MarkdownParser.parse(markdown) }
    val typography = MaterialTheme.typography
    SelectionContainer {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for ((block, spans) in content) when (block) {
                is MarkdownBlock.Heading -> RichText(spans, when (block.level) {
                    1 -> typography.headlineSmall
                    2 -> typography.titleLarge
                    3 -> typography.titleMedium
                    else -> typography.titleSmall
                })
                is MarkdownBlock.Paragraph -> RichText(spans)
                is MarkdownBlock.Item -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (block.checked == null) Text(block.marker, color = MaterialTheme.colorScheme.primary)
                    else Checkbox(block.checked, null, Modifier.size(20.dp))
                    RichText(spans)
                }
                is MarkdownBlock.Quote -> Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Box(Modifier.fillMaxWidth().padding(14.dp)) { RichText(spans) }
                }
                is MarkdownBlock.Code -> Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        if (block.language.isNotBlank()) Hint(block.language)
                        Text(block.text, Modifier.horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace,
                            softWrap = false, style = typography.bodySmall)
                    }
                }
                MarkdownBlock.Rule -> HorizontalDivider()
            }
        }
    }
}
