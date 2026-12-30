package io.github.soramaru.gitdock.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import coil.compose.AsyncImage
import io.github.soramaru.gitdock.domain.*

@Composable
private fun RichText(spans: List<MarkdownInline>, style: TextStyle = MaterialTheme.typography.bodyMedium) {
    val colors = MaterialTheme.colorScheme
    val images = remember(spans) {
        buildMap<String, InlineTextContent> {
            spans.forEachIndexed { index, part ->
                part.imageUrl?.let { url ->
                    put(index.toString(), InlineTextContent(Placeholder(6.em, 3.em, PlaceholderVerticalAlign.TextCenter)) {
                        MarkdownImage(url, part.text, Modifier.fillMaxSize())
                    })
                }
            }
        }
    }
    val annotated = remember(spans, colors) {
        buildAnnotatedString {
            spans.forEachIndexed { index, part ->
                if (part.imageUrl != null) {
                    appendInlineContent(index.toString(), part.text.ifBlank { "图片" })
                    return@forEachIndexed
                }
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
    Text(annotated, style = style, inlineContent = images)
}

@Composable
private fun MarkdownImage(url: String, alt: String, modifier: Modifier = Modifier) {
    var failed by remember(url) { mutableStateOf(false) }
    if (failed) Hint(alt.ifBlank { "图片加载失败" })
    else AsyncImage(model = url, contentDescription = alt, onError = { failed = true },
        modifier = modifier.heightIn(max = 320.dp).clip(RoundedCornerShape(12.dp)))
}

@Composable
private fun MarkdownTable(table: MarkdownBlock.Table, repoKey: String?) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(14.dp), color = colors.surfaceContainerHigh) {
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            for (index in -1 until table.rows.size) {
                val header = index < 0
                val row = if (header) table.header else table.rows[index]
                Surface(color = if (header) colors.secondaryContainer else colors.surfaceContainerHigh) {
                    Row {
                        for (column in table.header.indices) {
                            val text = row.getOrNull(column).orEmpty()
                            val spans = remember(text, repoKey) { MarkdownParser.inline(text, repoKey) }
                            Box(Modifier.width(144.dp).padding(12.dp)) {
                                RichText(spans, if (header) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                if (index < table.rows.lastIndex) HorizontalDivider(Modifier.width(144.dp * table.header.size))
            }
        }
    }
}

@Composable
fun MarkdownContent(markdown: String, repoKey: String? = null) {
    val content = remember(markdown, repoKey) { MarkdownParser.parse(markdown, repoKey) }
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
                is MarkdownBlock.Image -> MarkdownImage(block.url, block.alt, Modifier.fillMaxWidth())
                is MarkdownBlock.Table -> MarkdownTable(block, repoKey)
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
