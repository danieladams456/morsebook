package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.BundledCatalog
import com.github.danieladams456.morsebook.app.data.Chapter
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.GutenbergBookNormalizer
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

internal fun CatalogBook.libraryId() = when (number) {
    215 -> "the-call-of-the-wild"
    1300 -> "riders-of-the-purple-sage"
    else -> "pg-$number"
}

internal class LocalLibrary(
    bundled: BundledCatalog,
    private val directory: File,
    private val removeFiles: (File) -> Boolean = File::deleteRecursively
) {
    private val staging = directory.resolve("pending")
    private val pendingDeletes = directory.resolve(".deleting")
    private val trash = directory.resolve(".trash")
    private val localBooks: MutableStateFlow<List<Book>>

    init {
        check(directory.isDirectory || directory.mkdirs())
        // Only published directories contain installed books. Interrupted writes can be discarded.
        check(staging.deleteRecursively())
        check(pendingDeletes.isDirectory || pendingDeletes.mkdir())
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

    fun add(entry: CatalogBook, download: (Int) -> String): Book {
        val id = entry.libraryId()
        synchronized(this) {
            installedOrCheckPending(id)?.let { return it }
            retryCleanup(id)
        }
        val chapters = GutenbergBookNormalizer().normalize(download(entry.number), entry.title)
        require(chapters.isNotEmpty()) { "This edition has no playable text." }
        return synchronized(this) {
            installedOrCheckPending(id)?.let { return it }
            val book = install(id) {
                Book(id, entry.title, chapters.mapIndexed { index, chapter ->
                    val chapterId = (index + 1).toString()
                    resolve("$chapterId.txt").writeText(chapter.text)
                    Chapter(chapterId, chapter.title, chapter.text.length)
                })
            }
            localBooks.value = books.value + book
            book
        }
    }

    private fun installedOrCheckPending(id: String): Book? {
        check(!pendingDeletes.resolve(id).exists()) { "Deletion is still pending for $id" }
        return books.value.firstOrNull { it.id == id }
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
        val removed = pendingDeletes.resolve(id)
        val source = directory.resolve(id).toPath()
        Files.move(source, removed.toPath(), StandardCopyOption.ATOMIC_MOVE)
        try {
            clearHistory()
        } catch (failure: Exception) {
            try {
                Files.move(removed.toPath(), source, StandardCopyOption.ATOMIC_MOVE)
            } catch (rollback: IOException) {
                failure.addSuppressed(rollback)
                localBooks.value = books.value.filterNot { it.id == id }
            }
            throw failure
        }
        localBooks.value = books.value.filterNot { it.id == id }
        discard(removed)
    }

    // Once history is cleared, leftover files must never trigger another history
    // deletion for a newly installed copy. A unique name also permits repeated deletes.
    private fun discard(removed: File) {
        if (removeFiles(removed)) return
        // If the rename also fails, leave the edition quarantined for startup recovery.
        Files.move(removed.toPath(), trash.resolve("${removed.name}.${UUID.randomUUID()}").toPath(),
            StandardCopyOption.ATOMIC_MOVE)
    }

    private fun retryCleanup(id: String? = null) {
        trash.listFiles()?.filter { id == null || it.name.startsWith("$id.") }?.forEach { removeFiles(it) }
    }

    @Synchronized
    fun finishPendingDeletes(clearHistory: (String) -> Unit) {
        retryCleanup()
        var failure: Exception? = null
        for (removed in checkNotNull(pendingDeletes.listFiles())) {
            try {
                clearHistory(removed.name)
                discard(removed)
            } catch (error: Exception) {
                if (failure == null) failure = error else failure.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }
}
