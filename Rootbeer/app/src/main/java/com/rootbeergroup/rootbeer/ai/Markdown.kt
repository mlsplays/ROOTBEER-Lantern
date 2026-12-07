package com.rootbeergroup.rootbeer.ai

sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Code(val language: String, val code: String) : MdBlock
    data class Bullets(val items: List<String>) : MdBlock
    data class Quote(val text: String) : MdBlock
}

/**
 * A deliberately small Markdown reader for assistant output: headings, fenced
 * code, bullet lists, quotes and paragraphs.  It never drops text it does not
 * understand; unknown syntax stays inside a paragraph.
 */
object Markdown {

    fun parse(text: String): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
        val paragraph = StringBuilder()
        val bullets = mutableListOf<String>()
        val quote = StringBuilder()
        var code: StringBuilder? = null
        var codeLanguage = ""

        fun flushParagraph() {
            if (paragraph.isNotBlank()) {
                blocks.add(MdBlock.Paragraph(paragraph.toString().trim()))
                paragraph.clear()
            }
        }

        fun flushBullets() {
            if (bullets.isNotEmpty()) {
                blocks.add(MdBlock.Bullets(bullets.toList()))
                bullets.clear()
            }
        }

        fun flushQuote() {
            if (quote.isNotBlank()) {
                blocks.add(MdBlock.Quote(quote.toString().trim()))
                quote.clear()
            }
        }

        fun flushText() {
            flushParagraph()
            flushBullets()
            flushQuote()
        }

        text.replace("\r\n", "\n").split('\n').forEach { rawLine ->
            val open = code
            if (open != null) {
                if (rawLine.trimStart().startsWith("```")) {
                    blocks.add(MdBlock.Code(codeLanguage, open.toString().trimEnd()))
                    code = null
                    codeLanguage = ""
                } else {
                    open.appendLine(rawLine)
                }
                return@forEach
            }
            val line = rawLine.trimEnd()
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("```") -> {
                    flushText()
                    code = StringBuilder()
                    codeLanguage = trimmed.removePrefix("```").trim()
                }
                trimmed.isEmpty() -> flushText()
                trimmed.startsWith("#") -> {
                    flushText()
                    val level = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 6)
                    blocks.add(
                        MdBlock.Heading(level, trimmed.drop(level).trim())
                    )
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") ||
                    trimmed.startsWith("• ") -> {
                    flushParagraph()
                    flushQuote()
                    bullets.add(trimmed.drop(2).trim())
                }
                trimmed.matches(Regex("""^\d+\.\s+.*""")) -> {
                    flushParagraph()
                    flushQuote()
                    bullets.add(trimmed.substringAfter('.').trim())
                }
                trimmed.startsWith(">") -> {
                    flushParagraph()
                    flushBullets()
                    if (quote.isNotEmpty()) quote.append(' ')
                    quote.append(trimmed.removePrefix(">").trim())
                }
                else -> {
                    flushBullets()
                    flushQuote()
                    if (paragraph.isNotEmpty()) paragraph.append(' ')
                    paragraph.append(trimmed)
                }
            }
        }
        code?.let { blocks.add(MdBlock.Code(codeLanguage, it.toString().trimEnd())) }
        flushText()
        return blocks
    }
}
