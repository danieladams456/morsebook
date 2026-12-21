package com.github.danieladams456.morsebook.catalog

import java.util.zip.GZIPOutputStream
import morsebook.v1.Book
import morsebook.v1.CatalogEntry
import morsebook.v1.Source
import morsebook.v1.SourceType
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class GutenbergTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun searchCombinesTermsAcrossAuthorAndTitle() {
        val file = temp.newFile()
        GZIPOutputStream(file.outputStream()).use { output ->
            fun record(number: Int, title: String, author: String) {
                val book = Book.newBuilder().setId("pg-$number").setTitle(title).addAuthors(author)
                    .setAcquisition(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG)
                        .setExternalId(number.toString())).build()
                CatalogEntry.newBuilder().addEditions(book).build().writeDelimitedTo(output)
            }
            record(1, "Amélie at Sea", "Marin, Alex")
            record(2, "Sea Tales", "Jones")
        }
        val catalog = ContentSearch.open(file.inputStream())
        assertEquals(listOf(1), catalog.search("  MAR  amelie ").map { it.number })
        assertEquals(2, catalog.search("sea").size)
        assertEquals(1, catalog.search("sea", 1).size)
        assertEquals(emptyList(), catalog.search("sea missing"))
        assertEquals(emptyList(), catalog.search(" "))
    }

    @Test fun searchUsesAllCreditsButReturnsOnlyTheFirstSupportedEditionPerEntry() {
        val file = temp.newFile()
        val preferred = Book.newBuilder().setId("se-a").setTitle("Waves").addAuthors("Alex")
            .setAcquisition(Source.newBuilder().setType(SourceType.STANDARD_EBOOKS))
            .addSources(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG).setExternalId("1"))
            .build()
        fun pg(id: Int) = Book.newBuilder().setId("pg-$id").setTitle("Waves")
            .setAcquisition(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG)
                .setExternalId(id.toString())).build()
        val editions = listOf(preferred, pg(9), pg(2))
        GZIPOutputStream(file.outputStream()).use { output ->
            CatalogEntry.newBuilder().addEditions(preferred.toBuilder().setId("se-only"))
                .build().writeDelimitedTo(output)
            CatalogEntry.newBuilder().addAllEditions(editions).build().writeDelimitedTo(output)
        }
        val catalog = ContentSearch.open(file.inputStream())
        val result = catalog.search("alex waves", 1).single()
        assertEquals(9, result.number)
        assertEquals(editions, result.editions)
        assertEquals(listOf(result), catalog.search("waves"))
    }

    @Test fun expandsAeLigaturesInHeadingsAndText() {
        val chapters = GutenbergBookNormalizer().normalize("Chapter I. Æsop\n\nEncyclopædia", "Book")
        assertEquals(listOf(NormalizedChapter("Chapter I. AEsop", "Encyclopaedia")), chapters)
    }

    @Test fun normalizesBodyAndKeepsContents() {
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
        assertEquals(listOf("Opening pages", "Chapter I", "Chapter II"), chapters.map { it.title })
        assertEquals("Chapter I\nChapter II", chapters.first().text)
        assertEquals("\"Amelie's first line is long enough to reach the margin of this edition before it wraps.\"\n\nA second paragraph.", chapters[1].text)
        assertEquals("Last words.", chapters.last().text)
    }

    @Test fun repeatedTitlesKeepEveryStoryAndCountOnlyMatchingTitles() {
        val raw = "BOOK ONE\n\nChapter I\n\nFirst story.\n\nBOOK TWO\n\nChapter I\n\nSecond story." +
            "\n\nChapter I. Another title\n\nThird story.\n\nChapter I\n\nFourth story."
        val chapters = GutenbergBookNormalizer().normalize(raw, "Stories")
        assertEquals(listOf("Opening pages", "Chapter I", "Chapter I (2)", "Chapter I. Another title",
            "Chapter I (3)"), chapters.map { it.title })
        assertEquals(listOf("BOOK ONE", "First story.\n\nBOOK TWO", "Second story.", "Third story.",
            "Fourth story."), chapters.map { it.text })
    }

    @Test fun repeatedLettersAndRomanHeadingsKeepTheirBodies() {
        for (title in listOf("Letter I", "IV")) {
            val chapters = GutenbergBookNormalizer().normalize("$title\n\nFirst.\n\n$title\n\nSecond.", "Book")
            assertEquals(listOf(title, "$title (2)"), chapters.map { it.title })
            assertEquals(listOf("First.", "Second."), chapters.map { it.text })
        }
    }

    @Test fun markerSearchHandlesLongBlankRunsAndMissingEnd() {
        val raw = "\n".repeat(32000) + "  *** START OF THE PROJECT GUTENBERG EBOOK TEST ***\n" +
            "\n".repeat(32000) + "Story."
        assertEquals(listOf(NormalizedChapter("Book", "Story.")), GutenbergBookNormalizer().normalize(raw, "Book"))
    }

    @Test fun unheadedTextKeepsVerseAndRejectsAnEmptyBody() {
        val normalizer = GutenbergBookNormalizer()
        assertEquals(listOf(NormalizedChapter("Verse", "One line\nAnother line")),
            normalizer.normalize("One line\nAnother line", "Verse"))
        assertEquals(emptyList(), normalizer.normalize("  ---  ", "Empty"))
    }
}
