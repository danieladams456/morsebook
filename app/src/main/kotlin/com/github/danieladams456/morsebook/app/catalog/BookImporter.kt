package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.GutenbergBookNormalizer
import com.github.danieladams456.morsebook.catalog.NormalizedChapter
import com.github.danieladams456.morsebook.catalog.gutenbergNumber
import com.github.danieladams456.morsebook.catalog.isSupportedEdition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import morsebook.v1.Book
import morsebook.v1.SourceType

internal data class ImportedBook(val chapters: List<NormalizedChapter>, val revision: String? = null) {
    init { require(chapters.isNotEmpty()) { "This edition has no playable text." } }
}

internal fun interface BookImporter {
    fun importBook(book: Book): ImportedBook
}

internal class GutenbergImporter(private val download: (Int) -> String) : BookImporter {
    override fun importBook(book: Book): ImportedBook {
        val number = requireNotNull(book.gutenbergNumber()) { "No Gutenberg download for ${book.id}" }
        return ImportedBook(GutenbergBookNormalizer().normalize(download(number), book.title))
    }
}

internal class ProviderImporter(
    private val gutenberg: BookImporter = GutenbergImporter(GutenbergDownloads::download),
    private val standard: BookImporter = StandardEbooksImporter()
) : BookImporter {
    override fun importBook(book: Book) = when (book.source.type) {
        SourceType.PROJECT_GUTENBERG -> gutenberg.importBook(book)
        SourceType.STANDARD_EBOOKS -> standard.importBook(book)
        else -> throw IllegalArgumentException("Unsupported source for ${book.id}")
    }
}

// Only provider failures permit trying another edition. Local storage, deletion and
// repair errors from LocalLibrary.add must reach the caller unchanged.
private class ImportFailure(cause: Exception) : Exception(cause)

internal suspend fun LocalLibrary.addFirstAvailable(entry: CatalogBook, importer: BookImporter): CatalogBook {
    val download = BookImporter { book ->
        try {
            importer.importBook(book)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ImportFailure(e)
        }
    }
    val candidates = entry.editions.asSequence().filter { it.isSupportedEdition() }.iterator()
    while (candidates.hasNext()) {
        currentCoroutineContext().ensureActive()
        val candidate = CatalogBook(candidates.next())
        try {
            add(candidate, importer = download)
            return candidate
        } catch (e: ImportFailure) {
            if (!candidates.hasNext()) throw e
        }
    }
    error("No supported edition for ${entry.id}")
}
