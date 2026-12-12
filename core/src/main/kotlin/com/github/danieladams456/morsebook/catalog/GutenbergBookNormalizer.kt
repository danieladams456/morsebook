package com.github.danieladams456.morsebook.catalog

import java.text.Normalizer

data class NormalizedChapter(val title: String, val text: String)

class GutenbergBookNormalizer {
    private val start = Regex("""(?im)^\s*\*{3}\s*START OF (?:THE|THIS) PROJECT GUTENBERG[^\n]*""")
    private val end = Regex("""(?im)^\s*\*{3}\s*END OF (?:THE|THIS) PROJECT GUTENBERG[^\n]*""")
    private val heading = Regex("""(?i)^(chapter|letter)\s+(\d+|[ivxlcdm]+|one|two|three|four|five|six|seven|eight|nine|ten|the last)\b(?:[.\]:\- ].*)?$""")
    private val roman = Regex("""^([IVXLCDM]+)(?:\.\s+(.+))?$""")
    private val playable = Regex("[A-Za-z0-9]")

    fun normalize(raw: String, bookTitle: String): List<NormalizedChapter> {
        val source = raw.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')
        val from = start.find(source)?.range?.last?.plus(1) ?: 0
        val body = source.substring(from, end.find(source, from)?.range?.first ?: source.length)
        val lines = Normalizer.normalize(body, Normalizer.Form.NFKD)
            .replace(Regex("\\p{M}+"), "").replace('‘', '\'').replace('’', '\'')
            .replace('“', '"').replace('”', '"').replace('—', '-').replace('–', '-')
            .lines().map { it.trimEnd() }
        data class Heading(val line: Int, val key: String)
        fun candidates(pattern: Regex) = lines.mapIndexedNotNull { index, line ->
            val label = line.trim()
            if (label.length > 120) return@mapIndexedNotNull null
            val match = pattern.matchEntire(label) ?: return@mapIndexedNotNull null
            val key = if (pattern == heading) match.groupValues.drop(1).joinToString(" ").lowercase()
                else match.groupValues[1]
            Heading(index, key)
        }
        val headings = candidates(heading).ifEmpty { candidates(roman) }
        // Contents can restart numbering for each volume. The narrative begins
        // at the repeated first heading followed by prose instead of more listings.
        var first = 0
        var openingStart = 0
        for (index in 1 until headings.size) {
            val previous = headings[index - 1]
            val current = headings[index]
            if (current.key == headings.first().key) {
                val next = headings.getOrNull(index + 1)
                if (next == null || next.line - current.line > 25 ||
                    lines.subList(current.line + 1, next.line).any { it.length > 55 }) {
                    first = current.line
                    // Keep substantial introductory material between the index and chapter one.
                    val afterListing = (previous.line + 1 until first).firstOrNull { lines[it].isBlank() }
                    openingStart = afterListing?.takeIf { first - it > 25 } ?: first
                    break
                }
            }
            if (current.line - previous.line > 25) break
        }
        val sections = headings.filter { it.line >= first &&
            (it.line == 0 || lines[it.line - 1].isBlank()) }
        fun section(title: String, range: List<String>): NormalizedChapter? {
            val paragraphs = range.joinToString("\n").trim().split(Regex("""\n\s*\n"""))
            val text = paragraphs.joinToString("\n\n") { paragraph ->
                val rows = paragraph.lines()
                if (rows.dropLast(1).any { it.length >= 55 }) rows.joinToString(" ") { it.trim() }
                else paragraph
            }.trim()
            return if (playable.containsMatchIn(text)) NormalizedChapter(title, text) else null
        }
        if (sections.isEmpty()) return listOfNotNull(section(bookTitle, lines))
        return buildList {
            section("Opening pages", lines.subList(openingStart, sections.first().line))?.let(::add)
            sections.forEachIndexed { index, item ->
                val next = sections.getOrNull(index + 1)?.line ?: lines.size
                section(lines[item.line].trim().trimEnd(']'), lines.subList(item.line + 1, next))?.let(::add)
            }
        }
    }
}
