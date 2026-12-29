package com.github.danieladams456.morsebook.app.data

import com.github.danieladams456.morsebook.catalog.formatAuthors
import com.github.danieladams456.morsebook.catalog.formatAuthorsCompact
import java.io.File
import morsebook.v1.Book as Metadata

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
}
