package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.domain.*
import org.junit.Assert.*
import org.junit.Test

class MarkdownParserTest {
    @Test fun parsesTablesWithAlignmentAndEscapedPipes() {
        val input = "说明\n| 名称 | 版本 |\n|:---|---:|\n| Git\\|Dock | v2 |\n\n结束"
        val result = MarkdownParser.parse(input)
        assertEquals(3, result.size)
        assertEquals(MarkdownBlock.Table(listOf("名称", "版本"), listOf(listOf("Git|Dock", "v2"))), result[1].block)
        assertTrue(MarkdownParser.blocks("| a | b |\n|---|").single() is MarkdownBlock.Paragraph)
    }

    @Test fun recognizesStandaloneAndInlineImagesButRejectsLocalFiles() {
        val url = "https://example.org/demo.png"
        val blocks = MarkdownParser.parse("![截图]($url)\n说明 ![图标]($url) 后文")
        assertEquals(MarkdownBlock.Image("截图", url), blocks.first().block)
        assertEquals(MarkdownInline("图标", imageUrl = url), blocks.last().spans.single { it.imageUrl != null })
        assertTrue(MarkdownParser.inline("![本机](file:///demo.png)").none { it.imageUrl != null })
    }

    @Test fun linksOnlyStandaloneReferencesInPlainTextWithRepositoryContext() {
        val input = "修复 #123、**#45** `#7` [#8](https://example.org/#9) https://example.org/#10 abc#11 #12abc \\#13\n~~~\n#14\n~~~"
        val blocks = MarkdownParser.parse(input, repoKey = "owner/repo")
        assertEquals(listOf("https://github.com/owner/repo/issues/123", "https://github.com/owner/repo/issues/45",
            "https://example.org/#9", "https://example.org/#10"), blocks.first().spans.mapNotNull { it.url })
        assertNull(blocks.first().spans.single { MarkdownStyle.CODE in it.styles }.url)
        assertTrue(blocks.last().spans.isEmpty())
        assertNull(MarkdownParser.parse("#123").single().spans.single().url)
        assertTrue(MarkdownParser.inline("[see #12](../notes#12)", "owner/repo").none { it.url != null })
    }

    @Test fun parsePreparesInlineSpansWithoutParsingFencedCode() {
        val blocks = MarkdownParser.parse("# **更新**\n\n~~~\n**保留原样**\n~~~")
        assertEquals(listOf(MarkdownInline("更新", setOf(MarkdownStyle.BOLD))), blocks.first().spans)
        assertEquals(MarkdownBlock.Code("", "**保留原样**"), blocks.last().block)
        assertTrue(blocks.last().spans.isEmpty())
    }

    @Test fun separatesHeadingsListsTasksQuotesAndFencedCode() {
        val input = "# 版本 2\n#### 修复\n- 第一项\n1. 有序\n- [x] 已完成\n- [ ] 未完成\n> 提示\n> 第二行\n---\n```kotlin\nval value = 3\n```"
        val blocks = MarkdownParser.blocks(input)
        assertEquals(9, blocks.size)
        assertEquals(MarkdownBlock.Heading(1, "版本 2"), blocks[0])
        assertEquals(MarkdownBlock.Heading(4, "修复"), blocks[1])
        assertEquals(MarkdownBlock.Item("•", "第一项"), blocks[2])
        assertEquals(MarkdownBlock.Item("1.", "有序"), blocks[3])
        assertEquals(true, (blocks[4] as MarkdownBlock.Item).checked)
        assertEquals(false, (blocks[5] as MarkdownBlock.Item).checked)
        assertEquals(MarkdownBlock.Quote("提示\n第二行"), blocks[6])
        assertEquals(MarkdownBlock.Rule, blocks[7])
        assertEquals(MarkdownBlock.Code("kotlin", "val value = 3"), blocks[8])
    }

    @Test fun buildsStyledRunsAndRejectsUnsafeLinks() {
        val parts = MarkdownParser.inline("**粗体** *斜体* ~~移除~~ `**原文**` [仓库](https://github.com/sora-maru/GitDock)")
        assertTrue(parts.any { it.text == "粗体" && MarkdownStyle.BOLD in it.styles })
        assertTrue(parts.any { it.text == "斜体" && MarkdownStyle.ITALIC in it.styles })
        assertTrue(parts.any { it.text == "移除" && MarkdownStyle.STRIKE in it.styles })
        assertTrue(parts.any { it.text == "**原文**" && it.styles == setOf(MarkdownStyle.CODE) })
        assertEquals("https://github.com/sora-maru/GitDock", parts.single { it.text == "仓库" }.url)
        assertTrue(MarkdownParser.inline("[不安全](javascript:alert(1))").none { it.url != null })
        assertEquals(MarkdownBlock.Code("", "保留内容"), MarkdownParser.blocks("~~~\n保留内容").single())
    }
}
