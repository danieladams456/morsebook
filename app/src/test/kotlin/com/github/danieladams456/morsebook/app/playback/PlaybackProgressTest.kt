package com.github.danieladams456.morsebook.app.playback

import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.Chapter
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackProgressTest {
    private val book = Book(
        id = "b1",
        title = "Sample Book",
        chapters = listOf(
            Chapter("01", "Ch 1", 1000),
            Chapter("02", "Ch 2", 3000),
            Chapter("03", "Ch 3", 6000),
        ),
    )
    private val ch1 = ChapterKey("b1", "01")
    private val ch2 = ChapterKey("b1", "02")
    private val ch3 = ChapterKey("b1", "03")

    @Test fun chapterProgressUsesReadBookmarkAudibleAndCapsUnfinishedAt99() {
        // Unread chapter = 0%
        val unread = PlaybackState(lastPlayed = ch1)
        assertEquals(0f, unread.chapterProgressFraction(ch1, 1000))
        assertEquals(0, unread.chapterProgressPercent(ch1, 1000))

        // Rounding to nearest integer (41.6% -> 42%, 41.4% -> 41%)
        val partial = PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 416))
        assertEquals(42, partial.chapterProgressPercent(ch1, 1000))
        assertEquals(41, PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 414)).chapterProgressPercent(ch1, 1000))

        // Active playing chapter uses live audibleWord ahead of stale bookmark
        val playing = PlaybackState(
            activeChapter = ch1,
            lastPlayed = ch1,
            phase = Phase.Playing,
            bookmarks = mapOf(ch1 to 100),
            passage = ChapterPassage(ch1, "x".repeat(1000), WordRange(625, 630)),
        )
        assertEquals(0.625f, playing.chapterProgressFraction(ch1, 1000))
        assertEquals(63, playing.chapterProgressPercent(ch1, 1000))

        // Active playing chapter ignores a passage belonging to a different chapter
        val mismatchedPassage = playing.copy(
            passage = ChapterPassage(ch2, "x".repeat(1000), WordRange(900, 905)),
        )
        assertEquals(10, mismatchedPassage.chapterProgressPercent(ch1, 1000))

        // Starting phase keeps saved bookmark (does not jump before audio begins)
        val starting = playing.copy(phase = Phase.Starting)
        assertEquals(10, starting.chapterProgressPercent(ch1, 1000))

        // Near-end unfinished chapter (99.6%) MUST cap at 99% until marked read
        val almostDone = PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 996))
        assertEquals(99, almostDone.chapterProgressPercent(ch1, 1000))
        val atEndUnmarked = PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 1000))
        assertEquals(99, atEndUnmarked.chapterProgressPercent(ch1, 1000))

        // Out-of-bounds offset clamps safely to 99% (never > 100%)
        val overLength = PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 5000))
        assertEquals(1f, overLength.chapterProgressFraction(ch1, 1000))
        assertEquals(99, overLength.chapterProgressPercent(ch1, 1000))

        // Read chapter = 100%
        val read = PlaybackState(lastPlayed = ch1, readChapters = setOf(ch1))
        assertEquals(1f, read.chapterProgressFraction(ch1, 1000))
        assertEquals(100, read.chapterProgressPercent(ch1, 1000))

        // Zero-length chapter stays safe
        assertEquals(0f, unread.chapterProgressFraction(ch1, 0))
        assertEquals(0, unread.chapterProgressPercent(ch1, 0))
        assertEquals(100, read.chapterProgressPercent(ch1, 0))
    }

    @Test fun bookProgressIsCharacterWeightedAndCapsUnfinishedAt99() {
        // Total = 10,000 chars: ch1=1000 (10%), ch2=3000 (30%), ch3=6000 (60%)
        assertEquals(0, PlaybackState().bookProgressPercent(book))

        // ch1 read (1000) + ch2 partial at 1700 = 2700 / 10000 = 27%
        val mixed = PlaybackState(
            lastPlayed = ch2,
            readChapters = setOf(ch1),
            bookmarks = mapOf(ch2 to 1700),
        )
        assertEquals(0.27f, mixed.bookProgressFraction(book))
        assertEquals(27, mixed.bookProgressPercent(book))

        // Live audibleWord on active playing chapter updates full-book progress in real time
        val livePlaying = mixed.copy(
            activeChapter = ch2,
            phase = Phase.Playing,
            passage = ChapterPassage(ch2, "x".repeat(3000), WordRange(2500, 2505)),
        )
        // (1000 + 2500) / 10000 = 35%
        assertEquals(35, livePlaying.bookProgressPercent(book))

        // 99.7% of characters read/partial, but ch3 is still unmarked -> capped at 99%
        val nearlyComplete = PlaybackState(
            lastPlayed = ch3,
            readChapters = setOf(ch1, ch2),
            bookmarks = mapOf(ch3 to 5970),
        )
        assertEquals(99, nearlyComplete.bookProgressPercent(book))

        // Even if ch3 bookmark equals length, unmarked book stays capped at 99%
        val unmarkedFull = nearlyComplete.copy(bookmarks = mapOf(ch3 to 6000))
        assertEquals(99, unmarkedFull.bookProgressPercent(book))

        // All chapters read -> 100%
        val complete = PlaybackState(readChapters = setOf(ch1, ch2, ch3))
        assertEquals(1f, complete.bookProgressFraction(book))
        assertEquals(100, complete.bookProgressPercent(book))

        // Empty book -> 0% (never vacuously 100%)
        val emptyBook = Book("empty", "Empty", emptyList())
        assertEquals(0f, complete.bookProgressFraction(emptyBook))
        assertEquals(0, complete.bookProgressPercent(emptyBook))
    }
}
