package io.github.soramaru.gitdock.domain

import java.net.URI

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class Item(val marker: String, val text: String, val checked: Boolean? = null) : MarkdownBlock
    data class Code(val language: String, val text: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class Image(val alt: String, val url: String) : MarkdownBlock
    data class Table(val header: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data object Rule : MarkdownBlock
}

enum class MarkdownStyle { BOLD, ITALIC, STRIKE, CODE }
data class MarkdownInline(
    val text: String, val styles: Set<MarkdownStyle> = emptySet(), val url: String? = null, val imageUrl: String? = null,
)

data class ParsedMarkdownBlock(val block: MarkdownBlock, val spans: List<MarkdownInline>)

object MarkdownParser {
    fun parse(markdown: String, repoKey: String? = null): List<ParsedMarkdownBlock> = blocks(markdown).map { block ->
        val spans = when (block) {
            is MarkdownBlock.Heading -> this.inline(block.text, repoKey)
            is MarkdownBlock.Paragraph -> this.inline(block.text, repoKey)
            is MarkdownBlock.Item -> this.inline(block.text, repoKey)
            is MarkdownBlock.Quote -> this.inline(block.text, repoKey)
            is MarkdownBlock.Code, is MarkdownBlock.Table, is MarkdownBlock.Image, MarkdownBlock.Rule -> emptyList()
        }
        ParsedMarkdownBlock(block, spans)
    }

    private val heading = Regex("^\\s{0,3}(#{1,4})\\s+(.+?)\\s*#*\\s*$")
    private val fence = Regex("^ {0,3}([`]{3,}|~{3,})\\s*([^ ]*)\\s*$")
    private val list = Regex("^\\s*([-+*]|[0-9]+[.)])\\s+(.+)$")
    private val task = Regex("^\\[([xX ])]\\s+(.*)$")
    private val rule = Regex("^ {0,3}(?:(?:- *){3,}|(?:\\* *){3,}|(?:_ *){3,})$")
    private val link = Regex("^(!?)\\[([^]\\n]*)]\\(([^\\s)]+(?:\\([^\\s()]*\\)[^\\s)]*)*)(?: +\"[^\"]*\")?\\)")
    private val autolink = Regex("^<(https?://[^ <>]+)>", RegexOption.IGNORE_CASE)
    private val bareLink = Regex("^https?://[^\\s<>]+", RegexOption.IGNORE_CASE)
    private val markers = listOf("***", "___", "**", "__", "~~", "*", "_")
    private val divider = Regex(":?-{3,}:?")
    private val cellBoundary = Regex("""(?<!\\)\|""")
    private val issue = Regex("""(?<![\p{L}\p{N}_/#])#([0-9]+)(?![\p{L}\p{N}_])""")

    private fun cells(line: String) = line.trim().removePrefix("|").removeSuffix("|")
        .split(cellBoundary).map { it.trim().replace("\\|", "|") }

    fun blocks(markdown: String): List<MarkdownBlock> = buildList {
        val lines = markdown.lines()
        val paragraph = mutableListOf<String>()
        fun flush() {
            if (paragraph.isNotEmpty()) add(MarkdownBlock.Paragraph(paragraph.joinToString("\n")))
            paragraph.clear()
        }
        var index = 0
        while (index < lines.size) {
            val line = lines[index++]
            val opening = fence.matchEntire(line)
            val title = heading.matchEntire(line)
            val item = list.matchEntire(line)
            val image = if (line.trimStart().startsWith("![")) link.matchEntire(line.trim()) else null
            val separator = lines.getOrNull(index)?.takeIf { '|' in line && '|' in it && '-' in it }
                ?.let(::cells)?.takeIf { parts -> parts.size <= 64 && parts.all { divider.matches(it) } }
            when {
                line.isBlank() -> flush()
                opening != null -> {
                    flush()
                    val marker = opening.groupValues[1]
                    val body = mutableListOf<String>()
                    while (index < lines.size) {
                        val next = lines[index++]
                        val closing = next.trim()
                        if (closing.length >= marker.length && closing.all { it == marker.first() }) break
                        body += next
                    }
                    add(MarkdownBlock.Code(opening.groupValues[2], body.joinToString("\n")))
                }
                image != null && safeUrl(image.groupValues[3]) -> {
                    flush()
                    add(MarkdownBlock.Image(image.groupValues[2], image.groupValues[3]))
                }
                separator != null && cells(line).size == separator.size -> {
                    flush()
                    index++
                    val rows = mutableListOf<List<String>>()
                    while (index < lines.size && '|' in lines[index]) {
                        rows += cells(lines[index++]).take(separator.size)
                    }
                    add(MarkdownBlock.Table(cells(line), rows))
                }
                title != null -> {
                    flush()
                    add(MarkdownBlock.Heading(title.groupValues[1].length, title.groupValues[2]))
                }
                rule.matches(line) -> { flush(); add(MarkdownBlock.Rule) }
                line.trimStart().startsWith('>') -> {
                    flush()
                    val quote = mutableListOf(line.trimStart().removePrefix(">").removePrefix(" "))
                    while (index < lines.size && lines[index].trimStart().startsWith('>')) {
                        quote += lines[index++].trimStart().removePrefix(">").removePrefix(" ")
                    }
                    add(MarkdownBlock.Quote(quote.joinToString("\n")))
                }
                item != null -> {
                    flush()
                    val marker = item.groupValues[1].let { if (it.length == 1) "•" else it }
                    val label = item.groupValues[2]
                    val box = task.matchEntire(label)
                    add(MarkdownBlock.Item(marker, box?.groupValues?.get(2) ?: label,
                        box?.groupValues?.get(1)?.equals("x", ignoreCase = true)))
                }
                else -> paragraph += line.trim()
            }
        }
        flush()
    }

    fun inline(text: String, repoKey: String? = null): List<MarkdownInline> = buildList {
        val base = repoKey?.let { GitHubUrlParser.parse(it)?.url }
        split(text, emptySet(), null, 0, base)
    }

    private fun MutableList<MarkdownInline>.split(
        text: String, styles: Set<MarkdownStyle>, url: String?, depth: Int, base: String?,
    ) {
        if (depth > 8) { add(MarkdownInline(text, styles, url)); return }
        var index = 0
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) add(MarkdownInline(plain.toString(), styles, url))
            plain.clear()
        }
        while (index < text.length) {
            val char = text[index]
            if (char == '\\' && index + 1 < text.length && text[index + 1] in "\\`*_[\u005d()~!>#") {
                plain.append(text[index + 1]); index += 2; continue
            }
            if (char == '`') {
                val size = text.substring(index).takeWhile { it == '`' }.length
                val marker = "`".repeat(size)
                val end = text.indexOf(marker, index + size)
                if (end >= index + size) {
                    flush()
                    add(MarkdownInline(text.substring(index + size, end), styles + MarkdownStyle.CODE, url))
                    index = end + size
                    continue
                }
            }
            if (char == '#' && url == null && base != null) {
                val reference = issue.matchAt(text, index)
                if (reference != null) {
                    flush()
                    add(MarkdownInline(reference.value, styles, "$base/issues/${reference.groupValues[1]}"))
                    index += reference.value.length
                    continue
                }
            }
            if (url == null && (char == '[' || char == '!' || char == '<' || char == 'h' || char == 'H')) {
                val tail = text.substring(index)
                val named = if (char == '[' || char == '!') link.find(tail) else null
                val auto = if (char == '<') autolink.find(tail) else null
                val bare = if (char == 'h' || char == 'H') bareLink.find(tail)?.value?.trimEnd('.', ',', ';', '!', '?', ')', ']') else null
                val target = named?.groupValues?.get(3) ?: auto?.groupValues?.get(1) ?: bare
                if (target != null && safeUrl(target)) {
                    flush()
                    val label = named?.groupValues?.get(2)?.ifBlank { target } ?: target
                    when {
                        named == null -> add(MarkdownInline(label, styles, target))
                        named.groupValues[1] == "!" -> add(MarkdownInline(named.groupValues[2], styles, imageUrl = target))
                        else -> split(label, styles, target, depth + 1, null)
                    }
                    index += named?.value?.length ?: auto?.value?.length ?: target.length
                    continue
                }
                if (named != null) {
                    plain.append(named.value)
                    index += named.value.length
                    continue
                }
            }
            val marker = if (char in "*_~") markers.firstOrNull { text.startsWith(it, index) } else null
            val end = if (marker != null) closingMarker(text, marker, index + marker.length) else -1
            if (marker != null && end > index + marker.length && !text[index + marker.length].isWhitespace() && !text[end - 1].isWhitespace()) {
                flush()
                val extra = when (marker) {
                    "***", "___" -> setOf(MarkdownStyle.BOLD, MarkdownStyle.ITALIC)
                    "**", "__" -> setOf(MarkdownStyle.BOLD)
                    "~~" -> setOf(MarkdownStyle.STRIKE)
                    else -> setOf(MarkdownStyle.ITALIC)
                }
                split(text.substring(index + marker.length, end), styles + extra, url, depth + 1, base)
                index = end + marker.length
            } else {
                plain.append(char)
                index++
            }
        }
        flush()
    }

    private fun closingMarker(text: String, marker: String, start: Int): Int {
        var candidate = text.indexOf(marker, start)
        while (candidate >= 0) {
            val end = candidate + marker.length
            val escaped = text.substring(0, candidate).takeLastWhile { it == '\\' }.length % 2 != 0
            if (!escaped && (marker.length > 1 || text.getOrNull(candidate - 1) != marker.first() && text.getOrNull(end) != marker.first())) return candidate
            candidate = text.indexOf(marker, end)
        }
        return -1
    }

    private fun safeUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.host != null && uri.userInfo == null && (uri.scheme.equals("https", true) || uri.scheme.equals("http", true))
    }.getOrDefault(false)
}
