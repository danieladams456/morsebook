package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.BundledCatalog
import com.github.danieladams456.morsebook.app.data.Chapter
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.GutenbergBookNormalizer
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

internal fun CatalogBook.libraryId() = when (number) {
    215 -> "the-call-of-the-wild"
    1300 -> "riders-of-the-purple-sage"
    else -> "pg-$number"
}

internal class LocalLibrary(bundled: BundledCatalog, private val directory: File) {
    private val staging = directory.resolve("pending")
    private val trash = directory.resolve(".deleting")
    private val localBooks: MutableStateFlow<List<Book>>

    init {
        check(directory.isDirectory || directory.mkdirs())
        // Only published directories contain installed books. Interrupted writes can be discarded.
        check(staging.deleteRecursively())
        check(trash.isDirectory || trash.mkdir())
        val seeded = directory.resolve(".initialized")
        if (!seeded.exists()) {
            for (book in bundled.loadBooks()) {
                if (!directory.resolve(book.id).exists()) install(book.id) {
                    for (chapter in book.chapters) {
                        resolve("${chapter.id}.txt").writeText(bundled.loadChapterText(book.id, chapter.id))
                    }
                    book
                }
            }
            check(seeded.createNewFile())
        }
        val installed = checkNotNull(directory.listFiles()).filter { it.resolve("book.json").isFile }
            .sortedBy { it.name }.map { Json.decodeFromString<Book>(it.resolve("book.json").readText()) }
        localBooks = MutableStateFlow(installed)
    }

    val books = localBooks.asStateFlow()

    fun loadChapterText(bookId: String, chapterId: String): String {
        require(books.value.any { it.id == bookId && it.chapters.any { chapter -> chapter.id == chapterId } })
        return directory.resolve("$bookId/$chapterId.txt").readText()
    }

    @Synchronized
    fun add(entry: CatalogBook, download: (Int) -> String): Book {
        val id = entry.libraryId()
        books.value.firstOrNull { it.id == id }?.let { return it }
        check(!trash.resolve(id).exists()) { "Deletion is still pending for $id" }
        val chapters = GutenbergBookNormalizer().normalize(download(entry.number), entry.title)
        require(chapters.isNotEmpty()) { "This edition has no playable text." }
        val book = install(id) {
            Book(id, entry.title, chapters.mapIndexed { index, chapter ->
                val chapterId = (index + 1).toString()
                resolve("$chapterId.txt").writeText(chapter.text)
                Chapter(chapterId, chapter.title, chapter.text.length)
            })
        }
        localBooks.value = books.value + book
        return book
    }

    private fun install(id: String, writeChapters: File.() -> Book): Book {
        check(staging.mkdir())
        try {
            val book = staging.writeChapters()
            staging.resolve("book.json").writeText(Json.encodeToString(book))
            Files.move(staging.toPath(), directory.resolve(id).toPath(), StandardCopyOption.ATOMIC_MOVE)
            return book
        } finally {
            staging.deleteRecursively()
        }
    }

    @Synchronized
    fun delete(id: String, clearHistory: () -> Unit) {
        if (books.value.none { it.id == id }) return
        val removed = trash.resolve(id)
        val source = directory.resolve(id).toPath()
        Files.move(source, removed.toPath(), StandardCopyOption.ATOMIC_MOVE)
        try {
            clearHistory()
        } catch (failure: Exception) {
            Files.move(removed.toPath(), source, StandardCopyOption.ATOMIC_MOVE)
            throw failure
        }
        localBooks.value = books.value.filterNot { it.id == id }
        removed.deleteRecursively()
    }

    /** Finish a deletion interrupted between retiring the book directory and clearing Room. */
    @Synchronized
    fun finishPendingDeletes(clearHistory: (String) -> Unit) {
        for (removed in checkNotNull(trash.listFiles())) {
            clearHistory(removed.name)
            check(removed.deleteRecursively())
        }
    }
}
