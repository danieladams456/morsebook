package com.github.danieladams456.morsebook.app.playback

import com.github.danieladams456.morsebook.app.data.Book
import kotlin.math.roundToInt

private fun PlaybackState.activeWordOffset(chapter: ChapterKey): Int {
    val saved = bookmarks[chapter] ?: 0
    val live = if (activeChapter == chapter && phase == Phase.Playing) {
        passage?.takeIf { it.chapter == chapter }?.word?.start
    } else {
        null
    }
    return live ?: saved
}

/**
 * Progress ratio in `0f..1f` for a single chapter's progress bar:
 * read = `1f`, partial/active = audible (when playing) or saved word offset divided by UTF-16 length,
 * unread = `0f`.
 */
internal fun PlaybackState.chapterProgressFraction(chapter: ChapterKey, textLengthUtf16: Int): Float {
    if (chapter in readChapters) return 1f
    if (textLengthUtf16 <= 0) return 0f
    val offset = activeWordOffset(chapter).coerceIn(0, textLengthUtf16)
    return (offset.toFloat() / textLengthUtf16.toFloat()).coerceIn(0f, 1f)
}

/**
 * Nearest-integer percentage for a single chapter, capped at `99%` while unfinished so `100%`
 * only displays once the chapter is marked read.
 */
internal fun PlaybackState.chapterProgressPercent(chapter: ChapterKey, textLengthUtf16: Int): Int {
    if (chapter in readChapters) return 100
    if (textLengthUtf16 <= 0) return 0
    return (chapterProgressFraction(chapter, textLengthUtf16) * 100f).roundToInt().coerceIn(0, 99)
}

private fun PlaybackState.bookProgressRatio(book: Book): Double {
    var totalChars = 0L
    var completedChars = 0L
    for (chapter in book.chapters) {
        val len = chapter.textLengthUtf16.coerceAtLeast(0)
        totalChars += len.toLong()
        val key = ChapterKey(book.id, chapter.id)
        completedChars += when {
            key in readChapters -> len.toLong()
            len == 0 -> 0L
            else -> activeWordOffset(key).coerceIn(0, len).toLong()
        }
    }
    if (totalChars <= 0L) return 0.0
    return (completedChars.toDouble() / totalChars.toDouble()).coerceIn(0.0, 1.0)
}

/**
 * Character-weighted full-book progress ratio in `0f..1f` across all chapters by UTF-16 length
 * (read = 100% of chapter length, partial/active = audible or saved word offset, unread = 0).
 */
internal fun PlaybackState.bookProgressFraction(book: Book): Float {
    val chapters = book.chapters
    if (chapters.isEmpty()) return 0f
    if (chapters.all { ChapterKey(book.id, it.id) in readChapters }) return 1f
    return bookProgressRatio(book).toFloat()
}

/**
 * Nearest-integer character-weighted full-book percentage, capped at `99%` while any chapter
 * remains unfinished so `100%` only displays when every chapter in the book is marked read.
 */
internal fun PlaybackState.bookProgressPercent(book: Book): Int {
    val chapters = book.chapters
    if (chapters.isEmpty()) return 0
    if (chapters.all { ChapterKey(book.id, it.id) in readChapters }) return 100
    return (bookProgressRatio(book) * 100.0).roundToInt().coerceIn(0, 99)
}
