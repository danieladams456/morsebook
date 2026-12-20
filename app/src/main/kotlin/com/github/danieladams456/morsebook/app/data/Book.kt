package com.github.danieladams456.morsebook.app.data

import morsebook.v1.Book as Metadata

data class Book(val metadata: Metadata) {
    val id get() = metadata.id
    val title get() = metadata.title
    val chapters get() = metadata.chaptersList
}
