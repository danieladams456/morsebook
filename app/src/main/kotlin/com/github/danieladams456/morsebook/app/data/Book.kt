package com.github.danieladams456.morsebook.app.data

import com.github.danieladams456.morsebook.catalog.formatAuthors
import com.github.danieladams456.morsebook.catalog.formatAuthorsCompact
import java.io.File
import java.text.Normalizer
import java.util.Locale
import morsebook.v1.Book as Metadata

private val LEADING_ENGLISH_ARTICLE = Regex("^(?:the|an|a)[\\s\\u00A0]+", RegexOption.IGNORE_CASE)
private val WHITESPACE_RUN = Regex("[\\s\\u00A0]+")

private fun foldAccentAndCase(text: String): String {
    val decomposed = Normalizer.normalize(text, Normalizer.Form.NFKD)
    val builder = StringBuilder(decomposed.length)
    for (ch in decomposed) {
        if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) {
            builder.append(ch)
        }
    }
    return WHITESPACE_RUN.replace(builder.toString().trim().lowercase(Locale.ROOT), " ")
}

/**
 * Produces a deterministic alphabetical sort key for a Library title:
 * ignores a leading English article (`The`, `A`, `An` followed by whitespace) when followed by
 * additional text, applies NFKD accent folding and root-locale case folding, and falls back to
 * the folded full title if stripping leaves nothing.
 */
internal fun titleSortKey(title: String): String {
    val trimmed = title.trim()
    if (trimmed.isEmpty()) return ""
    val strippedPunctuation = trimmed
        .dropWhile { !it.isLetterOrDigit() }
        .dropLastWhile { !it.isLetterOrDigit() }
        .ifEmpty { trimmed }
    val withoutArticle = LEADING_ENGLISH_ARTICLE.replaceFirst(strippedPunctuation, "")
        .dropWhile { !it.isLetterOrDigit() }
        .trim()
    val candidate = if (withoutArticle.isNotEmpty()) withoutArticle else strippedPunctuation
    return foldAccentAndCase(candidate).ifEmpty { foldAccentAndCase(trimmed) }
}

/**
 * Compares two Library entries (installed, unavailable, or pending deletion) alphabetically by
 * [titleSortKey], breaking ties deterministically on raw title and then book ID.
 */
internal fun compareLibraryTitles(
    titleA: String,
    idA: String,
    titleB: String,
    idB: String,
): Int {
    val byKey = titleSortKey(titleA).compareTo(titleSortKey(titleB))
    if (byKey != 0) return byKey
    val byRawTitle = titleA.compareTo(titleB)
    if (byRawTitle != 0) return byRawTitle
    return idA.compareTo(idB)
}

data class Book(
    val metadata: Metadata,
    val coverFile: File? = null,
    val coverUnavailable: Boolean = false,
) {
    val id get() = metadata.id
    val title get() = metadata.title
    val subtitle get() = metadata.subtitle
    val authors get() = formatAuthors(metadata.authorsList)
    val compactAuthors get() = formatAuthorsCompact(metadata.authorsList)
    val chapters get() = metadata.chaptersList

    companion object {
        /** Alphabetical Library title comparator (ignoring leading `The`/`A`/`An`, NFKD & case-folded). */
        val LibraryTitleComparator: Comparator<Book> = Comparator { a, b ->
            compareLibraryTitles(a.title, a.id, b.title, b.id)
        }
    }
}
