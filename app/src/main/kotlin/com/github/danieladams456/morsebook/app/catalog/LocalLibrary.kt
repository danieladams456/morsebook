package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.catalog.CatalogEdition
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

private fun readMetadata(folder: File): Metadata =
    folder.resolve("book.pb").inputStream().use { Metadata.parseFrom(it) }

private fun validateBook(folder: File, expectedId: String, metadata: Metadata): Book {
    metadata.validateIdentity()
    require(metadata.id == expectedId && metadata.chaptersCount > 0)
    val ids = mutableSetOf<String>()
    for (chapter in metadata.chaptersList) {
        require(chapterIdPattern.matches(chapter.id) && ids.add(chapter.id))
        require(chapter.title.isNotBlank() && chapter.textLengthUtf16 > 0)
        require(folder.resolve("${chapter.id}.txt").run { isFile && length() > 0 })
    }
    return Book(metadata)
}

internal enum class CoverFormat(val filename: String) { JPEG("cover.jpg"), PNG("cover.png") }
internal class Cover(val format: CoverFormat, val bytes: ByteArray)

internal class ResetRequired(val entry: CatalogEdition, val replacement: ImportedBook) : Exception()
internal class RepairPending(val book: Book, cause: Exception) : IllegalStateException(cause)
internal class DeletionPending(val entry: CatalogEdition) : IllegalStateException()

// Prepare history against staged text, then publish it only after the final rename.
internal typealias PrepareRepair = (Book, (String) -> String) -> () -> Unit

internal class LocalLibrary(
    private val directory: File,
    private val repairHistory: (Book, Boolean, (String) -> String) -> Unit = { _, _, _ -> error("History unavailable") },
    private val removeFiles: (File) -> Boolean = File::deleteRecursively
) {
    private val repairs = directory.resolve(".repairs")
    private val staging = directory.resolve("pending")
    private val pendingDeletes = directory.resolve(".deleting")
    private val trash = directory.resolve(".trash")
    private val localBooks: MutableStateFlow<List<Book>>

    private val unavailable = MutableStateFlow<Map<String, String>>(emptyMap())
    val unavailableTitles = unavailable.asStateFlow()

    private val pending = MutableStateFlow<Map<String, String>>(emptyMap())
    val pendingDeletionTitles = pending.asStateFlow()

    init {
        check(directory.isDirectory || directory.mkdirs())
        // Only published directories contain installed books. Interrupted writes can be discarded.
        check(staging.deleteRecursively())
        check(pendingDeletes.isDirectory || pendingDeletes.mkdir())
        check(trash.isDirectory || trash.mkdir())
        pending.value = checkNotNull(pendingDeletes.listFiles()).associate { folder ->
            val title = try {
                readMetadata(folder).takeIf { it.id == folder.name && it.title.isNotBlank() }?.title
            } catch (_: IOException) {
                null
            }
            folder.name to (title ?: folder.name)
        }
        check(repairs.isDirectory || repairs.mkdir())
        // Only confirmed, validated replacements enter this directory. History
        // changes are idempotent until the final rename makes the book playable.
        val failed = mutableMapOf<String, String>()
        for (folder in checkNotNull(repairs.listFiles())) {
            try {
                val book = validateBook(folder, folder.name, readMetadata(folder))
                finishRepair(folder, book)
            } catch (_: Exception) {
                failed[folder.name] = folder.name
            }
        }
        val installed = mutableListOf<Book>()
        for (folder in checkNotNull(directory.listFiles()).sortedBy { it.name }) {
            if (!folder.isDirectory || folder == staging || folder == pendingDeletes ||
                folder == trash || folder == repairs || folder.name in failed) continue
            // Only the directory name identifies the copy we can safely remove.
            val id = folder.name
            var title = id
            try {
                val metadata = readMetadata(folder)
                if (metadata.id == id && metadata.title.isNotBlank()) title = metadata.title
                installed += validateBook(folder, id, metadata)
            } catch (_: IOException) {
                failed[id] = title
            } catch (_: IllegalArgumentException) {
                failed[id] = title
            }
        }
        unavailable.value = failed
        localBooks = MutableStateFlow(installed)
    }

    val books = localBooks.asStateFlow()

    fun loadChapterText(bookId: String, chapterId: String): String {
        require(books.value.any { it.id == bookId && it.chapters.any { chapter -> chapter.id == chapterId } })
        return directory.resolve("$bookId/$chapterId.txt").readText()
    }

    // null means that an installed copy (possibly a recovered repair) is ready.
    fun prepare(entry: CatalogEdition, prepareRepair: PrepareRepair? = null): Boolean? {
        if (installedOrCheckPending(entry, prepareRepair) != null) return null
        retryCleanup(entry.id)
        return entry.id in unavailable.value
    }

    fun commit(entry: CatalogEdition, imported: ImportedBook, repairing: Boolean,
               resetApproved: Boolean = false, cover: Cover? = null, prepareRepair: PrepareRepair? = null): Book {
        installedOrCheckPending(entry, prepareRepair)?.let { return it }
        check(repairing == (entry.id in unavailable.value)) { "Installation changed during download" }
        val ids = if (repairing && !resetApproved) compatibleIds(entry.id, imported.chapters) else null
        if (repairing && !resetApproved && ids == null) throw ResetRequired(entry, imported)
        val metadata = entry.metadata.toBuilder().clearRevision().apply {
            imported.revision?.takeIf { it.isNotBlank() }?.let { setRevision(it) }
        }.build()
        return publish(install(metadata, imported.chapters, cover, repairing, ids, prepareRepair), repairing)
    }

    private fun publish(book: Book, repaired: Boolean): Book {
        localBooks.value = books.value + book
        if (repaired) unavailable.value = unavailable.value - book.id
        return book
    }

    private fun installedOrCheckPending(entry: CatalogEdition, prepareRepair: PrepareRepair?): Book? {
        if (pendingDeletes.resolve(entry.id).exists()) throw DeletionPending(entry)
        books.value.firstOrNull { it.id == entry.id }?.let { return it }
        val replacement = repairs.resolve(entry.id)
        if (!replacement.exists()) return null
        val book = validateBook(replacement, entry.id, readMetadata(replacement))
        finishRepair(replacement, book, prepareRepair)
        return publish(book, repaired = true)
    }

    private fun compatibleIds(id: String, chapters: List<NormalizedChapter>): List<String>? {
        val old = try { readMetadata(directory.resolve(id)) } catch (_: IOException) { return null }
        if (old.id != id || old.chaptersList.map { it.title } != chapters.map { it.title }) return null
        val ids = old.chaptersList.map { it.id }
        return ids.takeIf { it.all(chapterIdPattern::matches) && it.distinct().size == it.size }
    }

    private fun finishRepair(folder: File, book: Book, prepareRepair: PrepareRepair? = null) {
        val publishHistory = try {
            val target = directory.resolve(book.id)
            fun stagedText(chapter: String) = folder.resolve("$chapter.txt").readText()
            val replacing = target.exists()
            val reset = folder.resolve(".reset").exists()
            // Older builds could move the old directory after only clamping bookmarks.
            // Word alignment is safe to repeat, but a completed reset must stay committed.
            if (replacing || !reset) {
                repairHistory(book, reset, ::stagedText)
            }
            val publish = prepareRepair?.invoke(book, ::stagedText)
            if (replacing) {
                Files.move(target.toPath(), trash.resolve("${book.id}.${UUID.randomUUID()}").toPath(),
                    StandardCopyOption.ATOMIC_MOVE)
            }
            Files.deleteIfExists(folder.resolve(".reset").toPath())
            Files.move(folder.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            publish
        } catch (failure: Exception) {
            throw RepairPending(book, failure)
        }
        publishHistory?.invoke()
    }

    private fun install(entry: Metadata, chapters: List<NormalizedChapter>, cover: Cover?,
                        repairing: Boolean, ids: List<String>?, prepareRepair: PrepareRepair?): Book {
        check(staging.mkdir())
        try {
            val metadata = entry.toBuilder().clearChapters()
            chapters.forEachIndexed { index, chapter ->
                val id = ids?.get(index) ?: (index + 1).toString()
                staging.resolve("$id.txt").writeText(chapter.text)
                metadata.addChapters(Chapter.newBuilder().setId(id).setTitle(chapter.title)
                    .setTextLengthUtf16(chapter.text.length))
            }
            if (cover != null) {
                require(cover.bytes.isNotEmpty())
                staging.resolve(cover.format.filename).writeBytes(cover.bytes)
            }
            staging.resolve("book.pb").outputStream().use { metadata.build().writeTo(it) }
            val book = validateBook(staging, entry.id, readMetadata(staging))
            if (repairing) {
                if (ids == null) check(staging.resolve(".reset").createNewFile())
                val replacement = repairs.resolve(entry.id)
                Files.move(staging.toPath(), replacement.toPath(), StandardCopyOption.ATOMIC_MOVE)
                finishRepair(replacement, book, prepareRepair)
            } else {
                Files.move(staging.toPath(), directory.resolve(entry.id).toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            return book
        } finally {
            staging.deleteRecursively()
        }
    }

    fun contains(id: String) = id in unavailable.value || books.value.any { it.id == id }

    private fun forget(id: String) {
        localBooks.value = books.value.filterNot { it.id == id }
        unavailable.value = unavailable.value - id
    }

    fun delete(id: String, clearHistory: () -> Unit) {
        val title = unavailable.value[id] ?: books.value.firstOrNull { it.id == id }?.title ?: return
        val removed = pendingDeletes.resolve(id)
        // Removal supersedes a stalled repair. Leave no replacement that
        // could reinstall the deleted edition on the next startup.
        val target = directory.resolve(id)
        val replacement = repairs.resolve(id)
        if (target.exists() && replacement.exists()) discard(replacement)
        val source = (if (target.exists()) target else replacement).toPath()
        Files.move(source, removed.toPath(), StandardCopyOption.ATOMIC_MOVE)
        try {
            clearHistory()
        } catch (failure: Exception) {
            try {
                Files.move(removed.toPath(), source, StandardCopyOption.ATOMIC_MOVE)
            } catch (rollback: IOException) {
                failure.addSuppressed(rollback)
                pending.value = pending.value + (id to title)
                forget(id)
            }
            throw failure
        }
        try {
            discard(removed)
        } catch (failure: Exception) {
            pending.value = pending.value + (id to title)
            throw failure
        } finally {
            forget(id)
        }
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

    fun finishPendingDeletes(clearHistory: (String) -> Unit) {
        retryCleanup()
        var failure: Exception? = null
        for (removed in checkNotNull(pendingDeletes.listFiles())) {
            try {
                clearHistory(removed.name)
                discard(removed)
                pending.value = pending.value - removed.name
            } catch (error: Exception) {
                if (failure == null) failure = error else failure.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }
}
