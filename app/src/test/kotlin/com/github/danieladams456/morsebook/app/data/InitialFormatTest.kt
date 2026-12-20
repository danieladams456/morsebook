package com.github.danieladams456.morsebook.app.data

import com.github.danieladams456.morsebook.DEFAULT_SAMPLE_RATE_HZ
import com.github.danieladams456.morsebook.DEFAULT_TONE_HZ
import com.github.danieladams456.morsebook.DEFAULT_WPM
import com.github.danieladams456.morsebook.MorsePcmStream
import com.github.danieladams456.morsebook.StreamOptions
import com.github.danieladams456.morsebook.SynthesisOptions
import com.github.danieladams456.morsebook.app.catalog.LocalLibrary
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class InitialFormatTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun originalProtobufBooksReopenAndPlay() {
        val directory = temp.newFolder()
        File("src/fixtures/assets/books").copyRecursively(directory)
        val catalog = LocalLibrary(directory)
        val books = catalog.books.value.sortedBy { it.id.substringAfter('-').toInt() }
        assertEquals(listOf("pg-215", "pg-1300"), books.map { it.id })
        assertEquals(listOf(7, 23), books.map { it.chapters.size })
        assertEquals("Chapter I. Into the Primitive", books.first().chapters.first().title)
        assertEquals("Chapter I. Lassiter", books.last().chapters.first().title)

        val options = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ)
        for (book in books) {
            assertEquals((1..book.chapters.size).map { it.toString().padStart(2, '0') }, book.chapters.map { it.id })
            for (chapter in book.chapters) {
                val asset = "${book.id}/${chapter.id}.txt"
                val text = catalog.loadChapterText(book.id, chapter.id)
                assertEquals(chapter.textLengthUtf16, text.length, asset)
                assertFalse(text.startsWith('\uFEFF') || '\r' in text, asset)
                val stream = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
                assertEquals(1, stream.read(options, ShortArray(1)).framesWritten, asset)
            }
        }
    }
}
