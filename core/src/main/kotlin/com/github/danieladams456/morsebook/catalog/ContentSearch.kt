package com.github.danieladams456.morsebook.catalog

import com.google.protobuf.CodedInputStream
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import java.util.zip.GZIPInputStream
import morsebook.v1.Book
import morsebook.v1.CatalogEntry
import morsebook.v1.SourceType

private val safeId = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

fun Book.validateIdentity() {
    require(safeId.matches(id) && id != "pending" && title.isNotBlank()) { "Invalid book identity: $id" }
}

fun Book.gutenbergNumber() = source.takeIf { it.type == SourceType.PROJECT_GUTENBERG }
    ?.externalId?.toIntOrNull()?.takeIf { it > 0 }

private const val STANDARD_EBOOKS_BASE_URL = "https://standardebooks.org/ebooks/"
private const val STANDARD_EBOOKS_REPO_MAX_LENGTH = 100
private val standardSlug = Regex("[a-z0-9_-]+(?:/[a-z0-9_-]+)+")

fun Book.standardEbooksSlug(): String? = source.takeIf { it.type == SourceType.STANDARD_EBOOKS }
    ?.externalId?.takeIf(standardSlug::matches)

fun Book.standardEbooksUrl(): String? = standardEbooksSlug()?.let { "$STANDARD_EBOOKS_BASE_URL$it" }

fun Book.standardEbooksRepository(): String? = standardEbooksSlug()
    ?.replace('/', '_')
    ?.take(STANDARD_EBOOKS_REPO_MAX_LENGTH)

fun Book.isSupportedEdition() = gutenbergNumber() != null || standardEbooksSlug() != null

sealed interface CatalogSelection {
    val metadata: Book
    val id get() = metadata.id
    val title get() = metadata.title
    val subtitle get() = metadata.subtitle
    val authors get() = formatAuthors(metadata.authorsList)
    val compactAuthors get() = formatAuthorsCompact(metadata.authorsList)
    val subjects get() = metadata.subjectsList.joinToString("; ")
    val number get() = metadata.gutenbergNumber()
}

data class CatalogEdition(override val metadata: Book) : CatalogSelection {
    init { metadata.validateIdentity() }
}

/** A search hit retains provider order. Only an exact edition can be installed or repaired. */
data class CatalogBook(override val metadata: Book, val editions: List<Book> = listOf(metadata)) : CatalogSelection {
    val preferred = CatalogEdition(metadata)
}

interface ContentSearch {
    fun edition(id: String): CatalogEdition? = null
    fun search(query: String, limit: Int = 100): List<CatalogBook>

    companion object {
        fun open(input: InputStream): ContentSearch = open(input) {}

        internal fun open(input: InputStream, inspect: (List<Book>) -> Unit): ContentSearch =
            input.use { CatalogSearch(it, inspect) }
    }
}

private val marks = Regex("\\p{M}+")
private fun fold(text: String): String {
    val plain = if (text.all { it.code < 128 }) text
        else Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "")
    val lower = plain.lowercase(Locale.ROOT)
    return if (':' in lower || ';' in lower) lower.replace(':', ' ').replace(';', ' ') else lower
}

private class CatalogSearch(input: InputStream, inspect: (List<Book>) -> Unit) : ContentSearch {
    private data class Entry(val book: CatalogBook, val terms: String)

    private val entries = GZIPInputStream(input.buffered()).buffered().use { stream ->
        val frames = CodedInputStream.newInstance(stream)
        generateSequence {
            // Require the entire declared frame, even if a shorter prefix is valid protobuf.
            if (frames.isAtEnd) null else CatalogEntry.parseFrom(frames.readByteArray())
        }.mapNotNull { record ->
            val editions = record.editionsList
            require(editions.isNotEmpty()) { "Empty catalog entry" }
            editions.forEach {
                it.validateIdentity()
                require(it.chaptersCount == 0 && !it.hasRevision()) { "Installed content in catalog: ${it.id}" }
            }
            inspect(editions)
            val selected = editions.firstOrNull { it.isSupportedEdition() } ?: return@mapNotNull null
            val terms = buildString {
                append(selected.title)
                if (selected.subtitle.isNotBlank()) {
                    append(' ')
                    append(selected.subtitle)
                }
                for (author in selected.authorsList) {
                    append(' ')
                    append(author)
                }
            }
            Entry(CatalogBook(selected, editions), fold(terms))
        }.toList()
    }

    override fun edition(id: String): CatalogEdition? = entries.asSequence()
        .flatMap { it.book.editions.asSequence() }
        .firstOrNull { it.id == id && it.isSupportedEdition() }
        ?.let { CatalogEdition(it) }

    override fun search(query: String, limit: Int): List<CatalogBook> {
        val folded = fold(query).trim()
        if (folded.isEmpty()) return emptyList()
        val terms = folded.split(Regex("\\s+"))
        return entries.asSequence().filter { entry -> terms.all { it in entry.terms } }
            .take(limit).map { it.book }.toList()
    }
}
