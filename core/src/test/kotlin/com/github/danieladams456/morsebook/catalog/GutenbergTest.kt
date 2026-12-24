package com.github.danieladams456.morsebook.catalog

import java.util.zip.GZIPOutputStream
import morsebook.v1.Book
import morsebook.v1.CatalogEntry
import morsebook.v1.Source
import morsebook.v1.SourceType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class GutenbergTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun searchPreservesFileOrderBeforeApplyingTheLimit() {
        val file = temp.newFile()
        fun pg(id: Int, title: String) = Book.newBuilder().setTitle(title).setId("pg-$id")
            .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG)
                .setExternalId(id.toString())).addAuthors("Marín").build()
        val preferred = Book.newBuilder().setTitle("Sea Voyage").setId("se-a")
            .setSource(Source.newBuilder().setType(SourceType.STANDARD_EBOOKS)
                .setExternalId("https://standardebooks.org/ebooks/author/voyage"))
            .addAuthors("Marín").setQuality(75).build()
        GZIPOutputStream(file.outputStream()).use { output ->
            fun group(vararg editions: Book) = CatalogEntry.newBuilder()
                .addAllEditions(editions.toList()).build().writeDelimitedTo(output)
            for (id in 110 downTo 10) group(pg(id, "Sea"))
            group(pg(2, "Sea Waves"), preferred.toBuilder().setId("se-b").addAuthors("Hidden").build())
            group(preferred, pg(1, "Old Name"))
        }
        val catalog = ContentSearch.open(file.inputStream())
        for (query in listOf("marin", "sea")) {
            val result = catalog.search(query)
            assertEquals(100, result.size)
            assertEquals(listOf("pg-110", "pg-109", "pg-108"), result.take(3).map { it.id })
            assertEquals("se-a", catalog.search(query, 200).last().id)
        }
        for (query in listOf("old", "hidden", "old voyage", "waves hidden")) {
            assertEquals(emptyList(), catalog.search(query), query)
        }
        assertEquals("Old Name", catalog.edition("pg-1")?.title)
    }


    @Test fun searchCombinesTermsAcrossAuthorAndTitle() {
        val file = temp.newFile()
        GZIPOutputStream(file.outputStream()).use { output ->
            fun record(number: Int, title: String, author: String) {
                val book = Book.newBuilder().setId("pg-$number").setTitle(title).addAuthors(author)
                    .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG)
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

    @Test fun searchIndexesOnlyTheFirstSupportedEditionAndKeepsDownloadAlternatives() {
        val file = temp.newFile()
        val preferred = Book.newBuilder().setId("se-a").setTitle("Waves").addAuthors("Alex")
            .setSource(Source.newBuilder().setType(SourceType.STANDARD_EBOOKS))
            .build()
        fun pg(id: Int) = Book.newBuilder().setId("pg-$id").setTitle("Waves")
            .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG)
                .setExternalId(id.toString())).build()
        val editions = listOf(preferred, pg(9), pg(2))
        GZIPOutputStream(file.outputStream()).use { output ->
            CatalogEntry.newBuilder().addEditions(preferred.toBuilder().setId("se-only"))
                .build().writeDelimitedTo(output)
            CatalogEntry.newBuilder().addAllEditions(editions).build().writeDelimitedTo(output)
        }
        val catalog = ContentSearch.open(file.inputStream())
        assertEquals(emptyList(), catalog.search("alex waves"))
        val result = catalog.search("waves", 1).single()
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

    @Test fun htmlPreamblesCannotHideAFakeGutenbergEnvelope() {
        val normalizer = GutenbergBookNormalizer()
        val preambles = listOf(
            " \t\r\n",
            "<!-- first -->\n<!-- second\ncomment -->\n",
            "<?xml version=\"1.0\"?>\n",
            "\uFEFF  <!-- first -->\n<?xml version=\"1.0\"?>\n<!-- second\ncomment -->\n"
        )
        for (preamble in preambles) {
            val text = preamble + "<HTML><body>\n*** START OF THE PROJECT GUTENBERG EBOOK Guide ***\n" +
                "Unavailable\n*** END OF THE PROJECT GUTENBERG EBOOK Guide ***\n</body></HTML>"
            assertFalse(normalizer.hasEnvelope(text), preamble)
            assertEquals(emptyList(), normalizer.normalize(text, "Guide"), preamble)
        }
    }

    @Test fun literalHtmlTagsInAnEnvelopedBookRemainReadable() {
        val normalizer = GutenbergBookNormalizer()
        val body = "The <html> tag contains <head> and <body>."
        val text = "*** START OF THE PROJECT GUTENBERG EBOOK Guide ***\n$body\n" +
            "*** END OF THE PROJECT GUTENBERG EBOOK Guide ***"
        assertTrue(normalizer.hasEnvelope(text))
        assertEquals(body, normalizer.normalize(text, "Guide").single().text)
        assertEquals(body, normalizer.normalize(body, "Guide").single().text)
    }

    @Test fun envelopeAndBodyRecognizeTheSameIndentedCrLfMarkersAfterBom() {
        val normalizer = GutenbergBookNormalizer()
        val text = "\uFEFF  *** START OF THE PROJECT GUTENBERG EBOOK Verse ***\r\n" +
            "One line\r\n\t*** END OF THE PROJECT GUTENBERG EBOOK Verse ***\r\nFooter"
        assertTrue(normalizer.hasEnvelope(text))
        assertEquals("One line", normalizer.normalize(text, "Verse").single().text)
        assertFalse(normalizer.hasEnvelope("<HTML><body>$text</body></HTML>"))
    }

    @Test fun unheadedTextKeepsVerseAndRejectsAnEmptyBody() {
        val normalizer = GutenbergBookNormalizer()
        assertEquals(listOf(NormalizedChapter("Verse", "One line\nAnother line")),
            normalizer.normalize("One line\nAnother line", "Verse"))
        assertEquals(emptyList(), normalizer.normalize("  ---  ", "Empty"))
    }
}
