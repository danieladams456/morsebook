package com.github.danieladams456.morsebook.catalog

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import morsebook.v1.Book
import morsebook.v1.CatalogEntry
import morsebook.v1.Source
import morsebook.v1.SourceType

class BibliographicFormatTest {
    @Test fun formatsAuthorListsForFullAndCompactDisplay() {
        assertEquals("", formatAuthors(emptyList()))
        assertEquals("", formatAuthors(listOf("", "   ")))
        assertEquals("Jane Austen", formatAuthors(listOf("  Jane Austen  ", "")))
        assertEquals("Jacob Grimm & Wilhelm Grimm",
            formatAuthors(listOf("Jacob Grimm", "Wilhelm Grimm")))
        assertEquals("Alexander Hamilton, John Jay & James Madison",
            formatAuthors(listOf("Alexander Hamilton", "John Jay", "James Madison")))
        assertEquals("Alexander Hamilton, John Jay & 1 other",
            formatAuthorsCompact(listOf("Alexander Hamilton", "John Jay", "James Madison")))
        assertEquals("A, B & 2 others",
            formatAuthorsCompact(listOf("A", "B", "C", "D")))
        assertEquals("A & 1 other", formatAuthors(listOf("A", "B"), maxDisplayed = 1))
        assertFailsWith<IllegalArgumentException> { formatAuthors(listOf("A"), maxDisplayed = 0) }
    }

    @Test fun searchIndexesSubtitleTermsAlongsideTitleAndAuthors() {
        val moby = Book.newBuilder()
            .setId("pg-15")
            .setTitle("Moby-Dick")
            .setSubtitle("Or, The Whale")
            .addAuthors("Herman Melville")
            .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG).setExternalId("15"))
            .build()
        val ivanhoe = Book.newBuilder()
            .setId("pg-82")
            .setTitle("Ivanhoe")
            .setSubtitle("A Romance")
            .addAuthors("Walter Scott")
            .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG).setExternalId("82"))
            .build()
        val bytes = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { gz ->
                CatalogEntry.newBuilder().addEditions(moby).build().writeDelimitedTo(gz)
                CatalogEntry.newBuilder().addEditions(ivanhoe).build().writeDelimitedTo(gz)
            }
        }.toByteArray()

        val search = ContentSearch.open(bytes.inputStream())
        val hit = search.search("melville whale").single()
        assertEquals("Moby-Dick", hit.title)
        assertEquals("Or, The Whale", hit.subtitle)
        assertEquals("Herman Melville", hit.authors)
        assertEquals("Herman Melville", hit.compactAuthors)
        // Full-title queries containing the original ':' or ';' delimiters still match.
        assertEquals(listOf("pg-15"), search.search("Moby-Dick; or, The Whale").map { it.id })
        assertEquals(listOf("pg-82"), search.search("Ivanhoe: A Romance").map { it.id })
        assertEquals(emptyList(), search.search(" : ; "))
    }
}
