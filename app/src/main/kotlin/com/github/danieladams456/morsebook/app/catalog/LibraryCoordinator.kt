package com.github.danieladams456.morsebook.app.catalog

import android.util.Log
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.CatalogEdition
import com.github.danieladams456.morsebook.catalog.CatalogSelection
import com.github.danieladams456.morsebook.catalog.isSupportedEdition
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class PendingCleanup(cause: Exception) : Exception(cause)

internal interface LibraryPlayback {
    suspend fun reserve(id: String)
    suspend fun release(id: String, removed: Boolean)
}

/** Shared by the application for one recovery attempt and its successful lifetime. Only the two short playback acknowledgements run on the audio worker. */
internal class LibraryCoordinator(
    open: () -> LocalLibrary,
    private val clearHistory: (String) -> Unit,
    private val playback: LibraryPlayback?,
    private val prepareRepair: PrepareRepair?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    restore: suspend (LocalLibrary) -> Unit
) {
    constructor(
        library: LocalLibrary,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this({ library }, { error("History unavailable") }, null, null, ioDispatcher, {})

    private val library by lazy(open)
    val books get() = library.books
    val unavailableTitles get() = library.unavailableTitles
    val pendingDeletionTitles get() = library.pendingDeletionTitles
    private val mutations = Mutex()

    val ready = CoroutineScope(ioDispatcher).async {
        val installed = library
        try {
            installed.finishPendingDeletes(clearHistory)
        } catch (failure: Exception) {
            Log.w("LibraryCoordinator", "Couldn’t finish pending book deletion", failure)
        }
        restore(installed)
    }

    private suspend fun <T> mutate(id: String, deleting: Boolean = false, operation: () -> T): T {
        ready.await()
        return mutations.withLock {
            // Cancellation can abandon a download, but cannot strand a reservation or a rename.
            withContext(ioDispatcher + NonCancellable) {
                // An open or a concurrent install that won the race is a read-only operation.
                if (!deleting && books.value.any { it.id == id }) return@withContext operation()
                try {
                    playback?.reserve(id)
                    operation()
                } finally {
                    playback?.release(id, deleting && !library.contains(id))
                }
            }
        }
    }

    private suspend fun <T> mutateCover(operation: () -> T): T {
        ready.await()
        return mutations.withLock {
            withContext(ioDispatcher + NonCancellable) {
                operation()
            }
        }
    }

    suspend fun saveCover(bookId: String, source: File): Boolean = mutateCover {
        library.saveCover(bookId, source)
    }

    suspend fun markCoverUnavailable(bookId: String): Boolean = mutateCover {
        library.markCoverUnavailable(bookId)
    }

    suspend fun deleteBook(id: String) = mutate(id, deleting = true) {
        try {
            library.delete(id) { clearHistory(id) }
        } catch (failure: Exception) {
            if (library.contains(id)) throw failure
            throw PendingCleanup(failure)
        }
    }

    suspend fun confirmReset(request: ResetRequired): CatalogEdition {
        mutate(request.entry.id) {
            library.commit(request.entry, request.replacement, repairing = true, resetApproved = true, prepareRepair = prepareRepair)
        }
        return request.entry
    }

    suspend fun openOrAdd(selection: CatalogSelection, importer: BookImporter): CatalogEdition =
        when (selection) {
            is CatalogBook -> addFirstAvailable(selection, importer)
            is CatalogEdition -> repair(selection, importer)
        }

    suspend fun repair(entry: CatalogEdition, importer: BookImporter): CatalogEdition =
        acquire(sequenceOf(entry), importer)

    suspend fun addFirstAvailable(entry: CatalogBook, importer: BookImporter): CatalogEdition {
        ready.await()
        if (entry.id in unavailableTitles.value) return repair(entry.preferred, importer)
        return acquire(entry.editions.asSequence().filter { it.isSupportedEdition() }.map(::CatalogEdition), importer)
    }

    private suspend fun acquire(editions: Sequence<CatalogEdition>, importer: BookImporter): CatalogEdition =
        withContext(ioDispatcher) {
            val candidates = editions.iterator()
            while (candidates.hasNext()) {
                currentCoroutineContext().ensureActive()
                val entry = candidates.next()
                val repairing = mutate(entry.id) { library.prepare(entry, prepareRepair) } ?: return@withContext entry
                // Never interpret local I/O, cancellation or a programming error as provider failure.
                val imported = try {
                    importer.importBook(entry.metadata)
                } catch (failure: IOException) {
                    if (!candidates.hasNext()) throw failure
                    continue
                } catch (failure: ConversionFailure) {
                    if (!candidates.hasNext()) throw failure
                    continue
                }
                currentCoroutineContext().ensureActive()
                mutate(entry.id) { library.commit(entry, imported, repairing, prepareRepair = prepareRepair) }
                return@withContext entry
            }
            error("No supported edition")
        }
}
