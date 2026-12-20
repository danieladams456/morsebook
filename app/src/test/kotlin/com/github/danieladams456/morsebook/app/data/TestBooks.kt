package com.github.danieladams456.morsebook.app.data

import morsebook.v1.Book as Metadata
import morsebook.v1.Chapter as ChapterMetadata

internal fun Book(id: String, title: String, chapters: List<ChapterMetadata>) =
    Book(Metadata.newBuilder().setId(id).setTitle(title).addAllChapters(chapters).build())

internal fun Chapter(id: String, title: String, length: Int): ChapterMetadata =
    ChapterMetadata.newBuilder().setId(id).setTitle(title).setTextLengthUtf16(length).build()
