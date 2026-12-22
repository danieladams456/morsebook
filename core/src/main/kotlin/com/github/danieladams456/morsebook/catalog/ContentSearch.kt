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
    fun edition(id: String): CatalogBook? = null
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
    return plain.lowercase(Locale.ROOT)
}

private class CatalogSearch(input: InputStream, inspect: (List<Book>) -> Unit) : ContentSearch {
    private data class Entry(val book: CatalogBook, val terms: String)
    private data class Ranked(val entry: Entry, val title: String)

    private val entries = GZIPInputStream(input.buffered()).buffered().use { stream ->
        val frames = CodedInputStream.newInstance(stream)
        generateSequence {
            // Require the entire declared frame, even if a shorter prefix is valid protobuf.
            if (frames.isAtEnd) null else CatalogEntry.parseFrom(frames.readByteArray())
        }.mapNotNull { record ->
            val editions = record.editionsList
            require(editions.isNotEmpty()) { "Empty catalog entry" }
            editions.forEach { it.validateIdentity() }
            inspect(editions)
            val selected = editions.firstOrNull {
                it.gutenbergNumber() != null || it.standardEbooksUrl() != null
            } ?: return@mapNotNull null
            val terms = editions.joinToString(" ") { "${it.title} ${it.authorsList.joinToString(" ")}" }
            Ranked(Entry(CatalogBook(selected, editions), fold(terms)), fold(selected.title))
        }.sortedWith(
            // Matching is binary, so every query shares this order before truncation.
            compareByDescending<Ranked> { it.entry.book.metadata.qualityScore.toUInt() }
                .thenBy { it.title }.thenBy { it.entry.book.id }
        ).map { it.entry }.toList()
    }

    override fun edition(id: String): CatalogBook? = entries.asSequence()
        .flatMap { it.book.editions.asSequence() }
        .firstOrNull { it.id == id && (it.gutenbergNumber() != null || it.standardEbooksUrl() != null) }
        ?.let { CatalogBook(it) }

    override fun search(query: String, limit: Int): List<CatalogBook> {
        if (query.isBlank()) return emptyList()
        val terms = fold(query.trim()).split(Regex("\\s+"))
        return entries.asSequence().filter { entry -> terms.all { it in entry.terms } }
            .take(limit).map { it.book }.toList()
    }
}
