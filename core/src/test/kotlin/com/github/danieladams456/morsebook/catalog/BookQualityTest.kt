package com.github.danieladams456.morsebook.catalog

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import morsebook.v1.Book
import morsebook.v1.CatalogEntry
import morsebook.v1.Source
import morsebook.v1.SourceType

class BookQualityTest {
    @Test fun missingScoreRanksAtZeroEvenWithLegacyCoverMetadata() {
        fun book(number: Int) = Book.newBuilder().setId("pg-$number").setTitle("Book $number")
            .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG)
                .setExternalId(number.toString()))
        val legacy = book(1).setQuality(Book.Quality.KNOWN_COVER).build()
        val low = book(2).setQualityScore(1).build()
        val high = book(3).setQualityScore(85).build()
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { output ->
            for (edition in listOf(legacy, low, high)) {
                CatalogEntry.newBuilder().addEditions(edition).build().writeDelimitedTo(output)
            }
        }
        val results = ContentSearch.open(bytes.toByteArray().inputStream()).search("book")
        assertEquals(listOf(85, 1, 0), results.map { it.metadata.qualityScore })
    }
}
