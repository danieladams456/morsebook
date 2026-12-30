package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.catalog.GutenbergBookNormalizer
import com.github.danieladams456.morsebook.catalog.NormalizedChapter
import com.github.danieladams456.morsebook.catalog.gutenbergNumber
import morsebook.v1.Book
import morsebook.v1.SourceType
import okhttp3.OkHttpClient

internal class ConversionFailure(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

internal data class ImportedBook(val chapters: List<NormalizedChapter>, val revision: String? = null) {
    init { if (chapters.isEmpty()) throw ConversionFailure("This edition has no playable text.") }
}

internal fun interface BookImporter {
    suspend fun importBook(book: Book): ImportedBook
}

internal class GutenbergImporter(private val download: suspend (Int) -> String) : BookImporter {
    override suspend fun importBook(book: Book): ImportedBook {
        val number = requireNotNull(book.gutenbergNumber()) { "No Gutenberg download for ${book.id}" }
        return ImportedBook(GutenbergBookNormalizer().normalize(download(number), book.title))
    }
}

internal class ProviderImporter(
    private val gutenberg: BookImporter = BookImporter { error("No Gutenberg importer configured") },
    private val standard: BookImporter = BookImporter { error("No Standard Ebooks importer configured") },
) : BookImporter {
    constructor(client: OkHttpClient) : this(
        gutenberg = GutenbergImporter(GutenbergDownloads(client)::download),
        standard = StandardEbooksImporter(client),
    )

    override suspend fun importBook(book: Book) = when (book.source.type) {
        SourceType.PROJECT_GUTENBERG -> gutenberg.importBook(book)
        SourceType.STANDARD_EBOOKS -> standard.importBook(book)
        else -> throw IllegalArgumentException("Unsupported source for ${book.id}")
    }
}
