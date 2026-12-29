package com.github.danieladams456.morsebook.catalog

const val COMPACT_MAX_AUTHORS = 2

/**
 * Formats an already-normalized list of author display names for UI presentation.
 *
 * Returns an empty string when no non-blank author names are present so callers can
 * choose whether to omit the field or substitute a placeholder such as "Unknown author".
 */
fun formatAuthors(authors: List<String>, maxDisplayed: Int = Int.MAX_VALUE): String {
    require(maxDisplayed >= 1) { "maxDisplayed must be positive: $maxDisplayed" }
    val cleaned = authors.map(String::trim).filter(String::isNotEmpty)
    if (cleaned.isEmpty()) return ""
    if (cleaned.size == 1) return cleaned.first()
    if (cleaned.size <= maxDisplayed) {
        return cleaned.dropLast(1).joinToString(", ") + " & " + cleaned.last()
    }
    val visible = cleaned.take(maxDisplayed)
    val remaining = cleaned.size - visible.size
    val suffix = if (remaining == 1) "1 other" else "$remaining others"
    return "${visible.joinToString(", ")} & $suffix"
}

/** Condenses long author lists for compact rows, covers, and lock-screen labels. */
fun formatAuthorsCompact(authors: List<String>): String = formatAuthors(authors, COMPACT_MAX_AUTHORS)
