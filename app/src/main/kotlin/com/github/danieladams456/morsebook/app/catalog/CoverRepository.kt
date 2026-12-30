package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.catalog.gutenbergNumber
import com.github.danieladams456.morsebook.catalog.standardEbooksSlug
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import morsebook.v1.Book as Metadata

private const val STANDARD_EBOOKS_REPO_MAX_LENGTH = 100

internal fun coverUrlFor(book: Metadata): String? {
    book.standardEbooksSlug()?.let { slug ->
        val repo = slug.replace('/', '_').take(STANDARD_EBOOKS_REPO_MAX_LENGTH)
        return "https://raw.githubusercontent.com/standardebooks/$repo/master/images/cover.jpg"
    }
    book.gutenbergNumber()?.let { number ->
        return "https://www.gutenberg.org/cache/epub/$number/images/cover.jpg"
    }
    return null
}

internal class CoverRepository(
    private val loader: CoverLoader,
    private val coordinator: () -> LibraryCoordinator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
) {
    constructor(
        loader: CoverLoader,
        coordinator: LibraryCoordinator,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
    ) : this(loader, { coordinator }, ioDispatcher, scope)

    fun resolveCoverFile(book: Metadata, installed: Book? = null): File? {
        installed?.coverFile?.takeIf { it.isFile && it.length() > 0L }?.let { return it }
        return coverUrlFor(book)?.let(loader::peek)
    }

    suspend fun fetchPreview(book: Metadata): File? {
        val installed = coordinator().books.value.firstOrNull { it.id == book.id }
        val existingCover = installed?.coverFile
        if (existingCover != null && withContext(ioDispatcher) { existingCover.isFile && existingCover.length() > 0L }) {
            return existingCover
        }
        if (installed?.coverUnavailable == true) return null
        val url = coverUrlFor(book) ?: return null
        return when (val result = loader.load(url)) {
            is CoverLoadResult.Ready -> result.file
            CoverLoadResult.Unavailable, CoverLoadResult.Failed, CoverLoadResult.Disabled -> null
        }
    }

    suspend fun ensureInstalledCover(book: Book): File? {
        val library = coordinator()
        val current = library.books.value.firstOrNull { it.id == book.id } ?: book
        val existingCover = current.coverFile
        if (existingCover != null && withContext(ioDispatcher) { existingCover.isFile && existingCover.length() > 0L }) {
            return existingCover
        }
        if (current.coverUnavailable) return null
        val url = coverUrlFor(current.metadata) ?: return null
        return when (val result = loader.load(url)) {
            is CoverLoadResult.Ready -> {
                val latest = library.books.value.firstOrNull { it.id == current.id }
                val latestCover = latest?.coverFile
                if (latestCover != null && withContext(ioDispatcher) { latestCover.isFile && latestCover.length() > 0L }) {
                    return latestCover
                }
                if (library.saveCover(current.id, result.file)) {
                    library.books.value.firstOrNull { it.id == current.id }?.coverFile ?: result.file
                } else {
                    null
                }
            }
            CoverLoadResult.Unavailable -> {
                library.markCoverUnavailable(current.id)
                null
            }
            CoverLoadResult.Failed, CoverLoadResult.Disabled -> null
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
