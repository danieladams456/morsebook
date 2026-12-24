package com.github.danieladams456.morsebook.catalog

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertFailsWith
import morsebook.v1.Book
import morsebook.v1.CatalogEntry
import morsebook.v1.Source
import morsebook.v1.SourceType

class CatalogAuditTest {
    private fun pg(n: Int) = Book.newBuilder().setId("pg-$n").setTitle("Book")
        .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG)
            .setExternalId(n.toString())).build()

    private fun frame(vararg editions: Book) = ByteArrayOutputStream().also {
        CatalogEntry.newBuilder().addAllEditions(editions.toList()).build().writeDelimitedTo(it)
    }.toByteArray()

    private fun gzip(bytes: ByteArray) = ByteArrayOutputStream().also { output ->
        GZIPOutputStream(output).use { it.write(bytes) }
    }.toByteArray()

    private fun read(bytes: ByteArray) = ContentSearch.open(bytes.inputStream(), CatalogAudit()::inspect)

    @Test fun rejectsTruncationEvenAtAValidMessageBoundaryAndChecksGzipTrailer() {
        val record = frame(pg(1))
        assertFailsWith<IOException> { read(gzip(record).dropLast(1).toByteArray()) }
        assertFailsWith<IOException> { read(gzip(record).apply { this[lastIndex] = 1 }) }
        assertFailsWith<IOException> { read(gzip(record.apply { this[0]++ })) }
    }

    @Test fun acceptsNonIncreasingScoresIncludingTiesAndRejectsAnIncrease() {
        fun inspect(vararg scores: Int) {
            val editions = scores.mapIndexed { i, score -> pg(i + 1).toBuilder().setQuality(score).build() }
            read(gzip(frame(*editions.toTypedArray())))
        }
        inspect(90, 70, 70)
        inspect(50, 50, 50)
        assertFailsWith<IllegalArgumentException> { inspect(90, 50, 70) }
    }

    @Test fun rejectsAnIncreaseBetweenDisplayedBooks() {
        val high = frame(pg(2).toBuilder().setQuality(10).build())
        val low = frame(pg(1))
        read(gzip(high + low))
        assertFailsWith<IllegalArgumentException> { read(gzip(low + high)) }
    }

    @Test fun rejectsInstalledFieldsEvenOnAnAlternateEdition() {
        val alternate = pg(2).toBuilder()
        for (book in listOf(alternate.setRevision("").build(),
                alternate.clearRevision().addChapters(morsebook.v1.Chapter.getDefaultInstance()).build())) {
            assertFailsWith<IllegalArgumentException> { read(gzip(frame(pg(1), book))) }
        }
    }

    @Test fun rejectsEmptyDroppedDuplicateAndInvalidEditions() {
        val one = pg(1)
        for (bytes in listOf(frame(), frame(one.toBuilder().clearSource().build()),
                frame(one) + frame(one), frame(one.toBuilder().setId("pg-2").build()))) {
            assertFailsWith<IllegalArgumentException> { read(gzip(bytes)) }
        }
    }
}
