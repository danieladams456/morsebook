package com.github.danieladams456.morsebook.catalog

import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class GutenbergTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun searchCombinesTermsAcrossAuthorAndTitle() {
        val file = temp.newFile()
        GZIPOutputStream(file.outputStream()).bufferedWriter().use {
            it.write("1\tAmélie at Sea\tMarin, Alex\tOcean\n2\tSea Tales\tJones\t\n")
        }
        val catalog = ContentSearch.open(file)
        assertEquals(listOf(1), catalog.search("  MAR  amelie ").map { it.number })
        assertEquals(2, catalog.search("sea").size)
        assertEquals(1, catalog.search("sea", 1).size)
        assertEquals(emptyList(), catalog.search("sea missing"))
        assertEquals(emptyList(), catalog.search(" "))
    }

    @Test fun normalizesBodyAndSkipsRepeatedContents() {
        val raw = """
            Header
            *** START OF THE PROJECT GUTENBERG EBOOK TEST ***
            Chapter I
            Chapter II

            Chapter I

            “Amélie’s first line is long enough to reach the margin of this edition
            before it wraps.”

            A second paragraph.

            Chapter II

            Last words.
            *** END OF THE PROJECT GUTENBERG EBOOK TEST ***
            License
        """.trimIndent().replace("\n", "\r\n")
        val chapters = GutenbergBookNormalizer().normalize(raw, "Test")
        assertEquals(listOf("Chapter I", "Chapter II"), chapters.map { it.title })
        assertEquals("\"Amelie's first line is long enough to reach the margin of this edition before it wraps.\"\n\nA second paragraph.", chapters.first().text)
        assertEquals("Last words.", chapters.last().text)
    }

    @Test fun unheadedTextKeepsVerseAndRejectsAnEmptyBody() {
        val normalizer = GutenbergBookNormalizer()
        assertEquals(listOf(NormalizedChapter("Verse", "One line\nAnother line")),
            normalizer.normalize("One line\nAnother line", "Verse"))
        assertEquals(emptyList(), normalizer.normalize("  ---  ", "Empty"))
    }
}
