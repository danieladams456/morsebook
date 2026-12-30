package com.github.danieladams456.morsebook.catalog

import java.io.File
import java.security.MessageDigest
import morsebook.v1.Book

internal class CatalogAudit {
    private val ids = mutableSetOf<String>()
    private var entries = 0
    private var lastDisplayedQuality = Int.MAX_VALUE
    private var gutenberg = 0
    private var standard = 0

    fun inspect(editions: List<Book>) {
        entries++
        val first = editions.first()
        require(first.quality <= lastDisplayedQuality) { "Results out of order at ${first.id}" }
        lastDisplayedQuality = first.quality
        var previousScore = Int.MAX_VALUE
        for (book in editions) {
            val score = book.quality
            require(score <= previousScore) { "Quality increased from $previousScore to $score at ${book.id}" }
            previousScore = score
            require(ids.add(book.id)) { "Duplicate edition ${book.id}" }
            val number = book.gutenbergNumber()
            if (number != null) {
                require(book.id == "pg-$number" && book.source.externalId == number.toString())
                gutenberg++
            } else {
                val slug = requireNotNull(book.standardEbooksSlug()) { "Unsupported edition ${book.id}" }
                val url = requireNotNull(book.standardEbooksUrl())
                val hash = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
                require(book.id == "se-" + hash.toHexString(0, 16)) { "Invalid identity for $slug" }
                standard++
            }
        }
    }

    fun verify(expected: List<Int>) {
        val actual = listOf(entries, ids.size, gutenberg, standard)
        check(gutenberg > 0 && standard > 0 && actual == expected) { "Expected $expected, read $actual" }
    }
}

fun main(args: Array<String>) {
    val audit = CatalogAudit()
    val catalog = ContentSearch.open(File(args.first()).inputStream(), audit::inspect)
    audit.verify(args.drop(1).map(String::toInt))
    checkEditorialExamples(catalog)
}

private fun checkEditorialExamples(catalog: ContentSearch) {

    fun work(query: String, slug: String?, vararg numbers: Int): CatalogBook {
        val group = catalog.search(query, Int.MAX_VALUE).singleOrNull { result ->
            (slug == null || result.editions.any { it.standardEbooksSlug() == slug }) &&
                numbers.all { id -> result.editions.any { it.gutenbergNumber() == id } }
        }
        checkNotNull(group) { "Missing or ambiguous group for $query" }
        if (slug != null) {
            val edition = group.editions.single { it.standardEbooksSlug() == slug }
            check(catalog.edition(edition.id)?.metadata == edition)
        }
        return group
    }

    val wild = work("london wild call", "jack-london/the-call-of-the-wild", 215)
    work("carroll wonderland", "lewis-carroll/alices-adventures-in-wonderland/john-tenniel", 11, 19033)
    work("hugo miserables", "victor-hugo/les-miserables/isabel-f-hapgood", 135)
    work("bronte eyre", "charlotte-bronte/jane-eyre")
    work("PREJUDICE AUSTEN", "jane-austen/pride-and-prejudice", 1342, 42671)
    val dracula = work("stoker dracula", "bram-stoker/dracula", 45839, 345)
    work("melville whale", null, 2701, 2489, 15)
    check(catalog.edition("pg-2489")?.number == 2489)
    work("shelley frankenstein", "mary-shelley/frankenstein")

    // Provider-specific acceptance cases for #61, independent of general grouping.
    check(wild.metadata.standardEbooksSlug() != null)
    check(dracula.metadata.standardEbooksSlug() != null)
    val numbers = dracula.editions.mapNotNull { it.gutenbergNumber() }
    check(numbers.indexOf(45839) < numbers.indexOf(345))
}
