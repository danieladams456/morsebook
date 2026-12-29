package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.app.data.Book
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import morsebook.v1.Book as Metadata

internal class CoverManager(
    private val cache: CoverCache,
    private val coordinator: () -> LibraryCoordinator,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    constructor(
        cache: CoverCache,
        coordinator: LibraryCoordinator,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(cache, { coordinator }, scope)

    fun resolveCoverFile(book: Metadata, installed: Book? = null): File? {
        installed?.coverFile?.takeIf { it.isFile && it.length() > 0L }?.let { return it }
        return coverUrlFor(book)?.let(cache::peek)
    }

    suspend fun fetchPreview(book: Metadata): File? {
        val installed = coordinator().books.value.firstOrNull { it.id == book.id }
        val existingCover = installed?.coverFile
        if (existingCover != null && withContext(Dispatchers.IO) { existingCover.isFile && existingCover.length() > 0L }) {
            return existingCover
        }
        if (installed?.coverUnavailable == true) return null
        val url = coverUrlFor(book) ?: return null
        return when (val result = cache.get(url)) {
            is CoverCacheResult.Ready -> result.file
            CoverCacheResult.Unavailable, CoverCacheResult.Failed, CoverCacheResult.Disabled -> null
        }
    }

    suspend fun ensureInstalledCover(book: Book): File? {
        val library = coordinator()
        val current = library.books.value.firstOrNull { it.id == book.id } ?: book
        val existingCover = current.coverFile
        if (existingCover != null && withContext(Dispatchers.IO) { existingCover.isFile && existingCover.length() > 0L }) {
            return existingCover
        }
        if (current.coverUnavailable) return null
        val url = coverUrlFor(current.metadata) ?: return null
        return when (val result = cache.get(url)) {
            is CoverCacheResult.Ready -> {
                val latest = library.books.value.firstOrNull { it.id == current.id }
                val latestCover = latest?.coverFile
                if (latestCover != null && withContext(Dispatchers.IO) { latestCover.isFile && latestCover.length() > 0L }) {
                    return latestCover
                }
                if (library.saveCover(current.id, result.file)) {
                    library.books.value.firstOrNull { it.id == current.id }?.coverFile ?: result.file
                } else {
                    null
                }
            }
            CoverCacheResult.Unavailable -> {
                library.markCoverUnavailable(current.id)
                null
            }
            CoverCacheResult.Failed, CoverCacheResult.Disabled -> null
        }
    }

    // Started UNDISPATCHED so an in-flight Book Details preview gains a second waiter before
    // CatalogBrowser leaves composition and cancels its preview LaunchedEffect.
    fun promoteInstalledCover(bookId: String): Job? {
        val book = coordinator().books.value.firstOrNull { it.id == bookId } ?: return null
        if (book.coverFile != null || book.coverUnavailable) return null
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            ensureInstalledCover(book)
        }
    }
}
