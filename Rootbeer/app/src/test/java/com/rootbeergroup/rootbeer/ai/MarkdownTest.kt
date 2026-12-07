package com.rootbeergroup.rootbeer.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {

    @Test
    fun `parses headings and paragraphs`() {
        val blocks = Markdown.parse("# Title\n\nFirst line\nsecond line\n\n## Detail")
        assertEquals(3, blocks.size)
        assertEquals(MdBlock.Heading(1, "Title"), blocks[0])
        assertEquals(MdBlock.Paragraph("First line second line"), blocks[1])
        assertEquals(MdBlock.Heading(2, "Detail"), blocks[2])
    }

    @Test
    fun `keeps fenced code verbatim`() {
        val text = "Run this:\n```sh\nadb shell id\n  indented\n```\ndone"
        val blocks = Markdown.parse(text)
        assertTrue(blocks.contains(MdBlock.Code("sh", "adb shell id\n  indented")))
        assertEquals(MdBlock.Paragraph("Run this:"), blocks.first())
        assertEquals(MdBlock.Paragraph("done"), blocks.last())
    }

    @Test
    fun `an unclosed fence still yields the code`() {
        val blocks = Markdown.parse("```\nunterminated")
        assertTrue(blocks.any { it is MdBlock.Code && it.code == "unterminated" })
    }

    @Test
    fun `groups bullets and numbered items`() {
        val blocks = Markdown.parse("- one\n- two\n1. three")
        assertEquals(1, blocks.size)
        assertEquals(listOf("one", "two", "three"), (blocks[0] as MdBlock.Bullets).items)
    }

    @Test
    fun `parses quotes`() {
        val blocks = Markdown.parse("> first\n> second")
        assertEquals(MdBlock.Quote("first second"), blocks.single())
    }

    @Test
    fun `unknown syntax is kept as text`() {
        val blocks = Markdown.parse("| a | b |\n|---|---|")
        assertTrue(blocks.single() is MdBlock.Paragraph)
        assertTrue((blocks.single() as MdBlock.Paragraph).text.contains("| a | b |"))
    }

    @Test
    fun `empty input produces no blocks`() {
        assertTrue(Markdown.parse("").isEmpty())
        assertTrue(Markdown.parse("\n\n").isEmpty())
    }
}
