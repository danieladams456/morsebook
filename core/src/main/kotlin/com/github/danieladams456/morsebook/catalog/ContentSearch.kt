package com.github.danieladams456.morsebook.catalog

import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.zip.GZIPInputStream

data class CatalogBook(val number: Int, val title: String, val authors: String, val subjects: String)

interface ContentSearch {
    fun search(query: String, limit: Int = 100): List<CatalogBook>

    companion object {
        fun open(file: File): ContentSearch = GutenbergSearch(file)
    }
}

private val marks = Regex("\\p{M}+")
private fun fold(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD)
    .replace(marks, "").lowercase(Locale.ROOT)

private class GutenbergSearch(file: File) : ContentSearch {
    private data class Entry(val book: CatalogBook, val terms: String)

    private val entries = GZIPInputStream(file.inputStream().buffered()).bufferedReader().useLines { lines ->
        lines.map { line ->
            val (id, title, authors, subjects) = line.split('\t', limit = 4)
            Entry(CatalogBook(id.toInt(), title, authors, subjects), fold("$title $authors"))
        }.toList()
    }

    override fun search(query: String, limit: Int): List<CatalogBook> {
        if (query.isBlank()) return emptyList()
        val terms = fold(query.trim()).split(Regex("\\s+"))
        return entries.asSequence().filter { entry -> terms.all { it in entry.terms } }
            .take(limit).map { it.book }.toList()
    }
}
