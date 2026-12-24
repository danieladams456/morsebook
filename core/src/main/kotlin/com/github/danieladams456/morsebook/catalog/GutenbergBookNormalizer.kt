package com.github.danieladams456.morsebook.catalog

import java.text.Normalizer

data class NormalizedChapter(val title: String, val text: String)

internal fun normalizeMorseText(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKD)
    .replace("æ", "ae").replace("Æ", "AE")
    .replace(Regex("\\p{M}+"), "").replace('‘', '\'').replace('’', '\'')
    .replace('“', '"').replace('”', '"').replace('—', '-').replace('–', '-')

class GutenbergBookNormalizer {
    private val start = Regex("""(?im)^[ \t]*\*{3}[ \t]*START OF (?:THE|THIS) PROJECT GUTENBERG[^\n]*""")
    private val end = Regex("""(?im)^[ \t]*\*{3}[ \t]*END OF (?:THE|THIS) PROJECT GUTENBERG[^\n]*""")
    private val heading = Regex("""(?i)^(chapter|letter)\s+(\d+|[ivxlcdm]+|one|two|three|four|five|six|seven|eight|nine|ten|the last)\b(?:[.\]:\- ].*)?$""")
    private val roman = Regex("""^([IVXLCDM]+)(?:\.\s+(.+))?$""")
    private val playable = Regex("[A-Za-z0-9]")

    private val htmlDocument = Regex("""(?i)^\s*<(?:!doctype\s+html|html|head|body)\b""")
    private fun source(raw: String) = raw.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')

    fun hasEnvelope(raw: String): Boolean {
        val text = source(raw)
        return !htmlDocument.containsMatchIn(text) && start.containsMatchIn(text)
    }

    fun normalize(raw: String, bookTitle: String): List<NormalizedChapter> {
        val source = source(raw)
        if (htmlDocument.containsMatchIn(source)) return emptyList()
        val from = start.find(source)?.range?.last?.plus(1) ?: 0
        val body = source.substring(from, end.find(source, from)?.range?.first ?: source.length)
        val lines = normalizeMorseText(body).lines().map { it.trimEnd() }
        // Keep contents and front matter. A run of consecutive headings is a list,
        // and a heading without a body stays in the surrounding text.
        fun candidates(pattern: Regex) = lines.indices.filter { index ->
            val label = lines[index].trim()
            label.length <= 120 && pattern.matches(label)
        }
        val headings = candidates(heading).ifEmpty { candidates(roman) }
        val sections = headings.filterIndexed { index, line ->
            val next = headings.getOrNull(index + 1) ?: lines.size
            (line == 0 || lines[line - 1].isBlank()) &&
                (line + 1 until next).any { playable.containsMatchIn(lines[it]) }
        }
        val occurrences = mutableMapOf<String, Int>()
        fun section(title: String, range: List<String>): NormalizedChapter? {
            val paragraphs = range.joinToString("\n").trim().split(Regex("""\n\s*\n"""))
            val text = paragraphs.joinToString("\n\n") { paragraph ->
                val rows = paragraph.lines()
                if (rows.dropLast(1).any { it.length >= 55 }) rows.joinToString(" ") { it.trim() }
                else paragraph
            }.trim()
            if (!playable.containsMatchIn(text)) return null
            val count = occurrences.getOrDefault(title, 0) + 1
            occurrences[title] = count
            return NormalizedChapter(if (count == 1) title else "$title ($count)", text)
        }
        if (sections.isEmpty()) return listOfNotNull(section(bookTitle, lines))
        return buildList {
            section("Opening pages", lines.subList(0, sections.first()))?.let(::add)
            sections.forEachIndexed { index, item ->
                val next = sections.getOrNull(index + 1) ?: lines.size
                section(lines[item].trim().trimEnd(']'), lines.subList(item + 1, next))?.let(::add)
            }
        }
    }
}
