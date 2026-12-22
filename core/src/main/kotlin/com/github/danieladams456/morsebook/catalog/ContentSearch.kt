package com.github.danieladams456.morsebook.catalog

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

private val standardUrl = Regex("https://standardebooks[.]org/ebooks/[a-z0-9_-]+(?:/[a-z0-9_-]+)+")

fun Book.standardEbooksUrl() = source.externalId.takeIf {
    source.type == SourceType.STANDARD_EBOOKS && standardUrl.matches(it)
}

data class CatalogBook(val metadata: Book, val editions: List<Book> = listOf(metadata)) {
    init { metadata.validateIdentity() }

    val id get() = metadata.id
    val title get() = metadata.title
    val authors get() = metadata.authorsList.joinToString("; ")
    val subjects get() = metadata.subjectsList.joinToString("; ")
    val number = metadata.gutenbergNumber()
}

interface ContentSearch {
    fun search(query: String, limit: Int = 100): List<CatalogBook>

    companion object {
        fun open(input: InputStream): ContentSearch = input.use { CatalogSearch(it) }
    }
}

private val marks = Regex("\\p{M}+")
private fun fold(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD)
    .replace(marks, "").lowercase(Locale.ROOT)

private class CatalogSearch(input: InputStream) : ContentSearch {
    private data class Entry(val book: CatalogBook, val terms: String)

    private val entries = GZIPInputStream(input.buffered()).buffered().use { stream ->
        generateSequence { CatalogEntry.parseDelimitedFrom(stream) }.mapNotNull { record ->
            val editions = record.editionsList
            require(editions.isNotEmpty()) { "Empty catalog entry" }
            editions.forEach { it.validateIdentity() }
            val selected = editions.firstOrNull { it.gutenbergNumber() != null || it.standardEbooksUrl() != null } ?: return@mapNotNull null
            val terms = editions.joinToString(" ") { "${it.title} ${it.authorsList.joinToString(" ")}" }
            Entry(CatalogBook(selected, editions), fold(terms))
        }.toList()
    }

    override fun search(query: String, limit: Int): List<CatalogBook> {
        if (query.isBlank()) return emptyList()
        val terms = fold(query.trim()).split(Regex("\\s+"))
        return entries.asSequence().filter { entry -> terms.all { it in entry.terms } }
            .take(limit).map { it.book }.toList()
    }
}
