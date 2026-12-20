package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.GutenbergBookNormalizer
import com.github.danieladams456.morsebook.catalog.NormalizedChapter
import com.github.danieladams456.morsebook.catalog.validateIdentity
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import morsebook.v1.Book as Metadata
import morsebook.v1.Chapter

private val chapterIdPattern = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

private fun readBook(folder: File, expectedId: String): Book {
    val metadata = folder.resolve("book.pb").inputStream().use { Metadata.parseFrom(it) }
    metadata.validateIdentity()
    require(metadata.id == expectedId && metadata.chaptersCount > 0)
    val ids = mutableSetOf<String>()
    for (chapter in metadata.chaptersList) {
        require(chapterIdPattern.matches(chapter.id) && ids.add(chapter.id))
        require(chapter.title.isNotBlank() && chapter.textLengthUtf16 > 0)
        require(folder.resolve("${chapter.id}.txt").isFile)
    }
    return Book(metadata)
}

internal enum class CoverFormat(val filename: String) { JPEG("cover.jpg"), PNG("cover.png") }
internal class Cover(val format: CoverFormat, val bytes: ByteArray)

internal class LocalLibrary(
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
        val installed = checkNotNull(directory.listFiles()).filter { it.resolve("book.pb").isFile }
            .sortedBy { it.name }.map { readBook(it, it.name) }
        localBooks = MutableStateFlow(installed)
    }

    val books = localBooks.asStateFlow()

    fun loadChapterText(bookId: String, chapterId: String): String {
        require(books.value.any { it.id == bookId && it.chapters.any { chapter -> chapter.id == chapterId } })
        return directory.resolve("$bookId/$chapterId.txt").readText()
    }

    fun add(entry: CatalogBook, cover: Cover? = null, download: (Int) -> String): Book {
        val id = entry.id
        synchronized(this) {
            installedOrCheckPending(id)?.let { return it }
            retryCleanup(id)
        }
        val number = requireNotNull(entry.number) { "No Gutenberg download for $id" }
        val chapters = GutenbergBookNormalizer().normalize(download(number), entry.title)
        require(chapters.isNotEmpty()) { "This edition has no playable text." }
        return synchronized(this) {
            installedOrCheckPending(id)?.let { return it }
            val book = install(entry.metadata, chapters, cover)
            localBooks.value = books.value + book
            book
        }
    }

    private fun installedOrCheckPending(id: String): Book? {
        check(!pendingDeletes.resolve(id).exists()) { "Deletion is still pending for $id" }
        return books.value.firstOrNull { it.id == id }
    }

    private fun install(entry: Metadata, chapters: List<NormalizedChapter>, cover: Cover?): Book {
        check(staging.mkdir())
        try {
            val metadata = entry.toBuilder().clearChapters()
            chapters.forEachIndexed { index, chapter ->
                val id = (index + 1).toString()
                staging.resolve("$id.txt").writeText(chapter.text)
                metadata.addChapters(Chapter.newBuilder().setId(id).setTitle(chapter.title)
                    .setTextLengthUtf16(chapter.text.length))
            }
            if (cover != null) {
                require(cover.bytes.isNotEmpty())
                staging.resolve(cover.format.filename).writeBytes(cover.bytes)
            }
            staging.resolve("book.pb").outputStream().use { metadata.build().writeTo(it) }
            val book = readBook(staging, entry.id)
            Files.move(staging.toPath(), directory.resolve(entry.id).toPath(), StandardCopyOption.ATOMIC_MOVE)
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
