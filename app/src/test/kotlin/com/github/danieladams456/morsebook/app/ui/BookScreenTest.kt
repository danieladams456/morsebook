package com.github.danieladams456.morsebook.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import com.github.danieladams456.morsebook.app.BOOK_COMPACT_HERO_COVER_SIZE
import com.github.danieladams456.morsebook.app.BOOK_HERO_ACTION_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_HERO_COVER_SIZE
import com.github.danieladams456.morsebook.app.BOOK_HERO_COVER_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_OVERFLOW_BUTTON_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_STICKY_TITLE_TEST_TAG
import com.github.danieladams456.morsebook.app.BookHeroAction
import com.github.danieladams456.morsebook.app.BookScreen
import com.github.danieladams456.morsebook.app.bookHasProgressOrLastPlayed
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.Chapter
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.resolveBookHeroAction
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import morsebook.v1.Book as Metadata
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BookScreenTest {
    @get:Rule val ui = createComposeRule()

    private fun sampleBook(
        id: String = "pg-1300",
        title: String = "Riders of the Purple Sage",
        subtitle: String = "A Romance of the Utah Border",
        authors: List<String> = listOf("Zane Grey"),
        chapters: List<Pair<String, Int>> = listOf("01" to 1000, "02" to 1000, "03" to 1000),
    ): Book = Book(
        Metadata.newBuilder()
            .setId(id)
            .setTitle(title)
            .setSubtitle(subtitle)
            .addAllAuthors(authors)
            .addAllChapters(chapters.map { (chId, len) -> Chapter(chId, "Chapter $chId", len) })
            .build(),
    )

    @Test fun resolveBookHeroActionCoversAllFourContextualStates() {
        val book = sampleBook()
        val ch1 = ChapterKey(book.id, "01")
        val ch2 = ChapterKey(book.id, "02")
        val ch3 = ChapterKey(book.id, "03")
        val other = ChapterKey("other", "01")

        // Unread book -> Start listening at Chapter 1.
        assertEquals(BookHeroAction.StartListening(ch1), resolveBookHeroAction(book, PlaybackState()))
        assertFalse(bookHasProgressOrLastPlayed(book, PlaybackState()))

        // Actively playing or starting in this book -> Now Playing for active chapter.
        assertEquals(
            BookHeroAction.NowPlaying(ch2),
            resolveBookHeroAction(book, PlaybackState(activeChapter = ch2, lastPlayed = ch2, phase = Phase.Playing)),
        )
        assertEquals(
            BookHeroAction.NowPlaying(ch2),
            resolveBookHeroAction(book, PlaybackState(activeChapter = ch2, phase = Phase.Starting)),
        )
        // Playing a different book does not hijack this book's hero action.
        assertEquals(
            BookHeroAction.StartListening(ch1),
            resolveBookHeroAction(book, PlaybackState(activeChapter = other, lastPlayed = other, phase = Phase.Playing)),
        )

        // In-progress book with unfinished lastPlayed -> Continue targets lastPlayed.
        assertEquals(
            BookHeroAction.Continue(ch2),
            resolveBookHeroAction(book, PlaybackState(lastPlayed = ch2, bookmarks = mapOf(ch2 to 400), readChapters = setOf(ch1))),
        )
        // lastPlayed is read -> Continue targets first partial, else first unfinished chapter.
        assertEquals(
            BookHeroAction.Continue(ch3),
            resolveBookHeroAction(book, PlaybackState(lastPlayed = ch2, readChapters = setOf(ch1, ch2))),
        )
        // lastPlayed in another book, ch1 unread, ch2 bookmarked -> Continue resumes partial ch2.
        assertEquals(
            BookHeroAction.Continue(ch2),
            resolveBookHeroAction(book, PlaybackState(lastPlayed = other, bookmarks = mapOf(ch2 to 200))),
        )
        // lastPlayed in another book, ch1 read, ch2/ch3 unread -> Continue targets ch2.
        assertEquals(
            BookHeroAction.Continue(ch2),
            resolveBookHeroAction(book, PlaybackState(lastPlayed = other, readChapters = setOf(ch1))),
        )

        // 100% read -> Reset progress (even when lastPlayed is in this book).
        assertEquals(
            BookHeroAction.ResetProgress,
            resolveBookHeroAction(book, PlaybackState(lastPlayed = ch3, readChapters = setOf(ch1, ch2, ch3))),
        )
        assertTrue(bookHasProgressOrLastPlayed(book, PlaybackState(lastPlayed = ch1)))
        assertNull(resolveBookHeroAction(sampleBook(chapters = emptyList()), PlaybackState()))
    }

    @Test
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun portraitHeroUsesFull136By204CoverAndFadesStickyTitleInWhenScrolledPast() {
        val chapters = (1..20).map { "%02d".format(it) to 1000 }
        val book = sampleBook(chapters = chapters)
        val listState = LazyListState()

        ui.setContent {
            MorsebookTheme {
                BookScreen(
                    book = book,
                    playbackState = PlaybackState(),
                    onBack = {},
                    onOpenChapter = {},
                    onHeroNowPlaying = {},
                    onHeroPlay = {},
                    onSetChapterRead = { _, _ -> },
                    onResetProgress = {},
                    onDeleteBook = {},
                    listState = listState,
                )
            }
        }

        assertEquals(0, listState.firstVisibleItemIndex)
        ui.onNodeWithTag(BOOK_HERO_COVER_TEST_TAG)
            .assertIsDisplayed()
            .assertWidthIsEqualTo(BOOK_HERO_COVER_SIZE.width)
            .assertHeightIsEqualTo(BOOK_HERO_COVER_SIZE.height)
        ui.onNodeWithText("Riders of the Purple Sage").assertIsDisplayed()
        ui.onNodeWithText("A Romance of the Utah Border").assertIsDisplayed()
        ui.onNodeWithText("Zane Grey").assertIsDisplayed()
        ui.onNodeWithText("20 chapters").assertIsDisplayed()
        ui.onNodeWithTag(BOOK_STICKY_TITLE_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithTag("chapter-row-01").assertIsDisplayed()

        ui.runOnIdle { listState.requestScrollToItem(10) }
        ui.waitForIdle()
        ui.onNodeWithTag(BOOK_STICKY_TITLE_TEST_TAG).assertIsDisplayed()
    }

    @Test fun heroHeaderStartsAtTopAndFadesStickyTitleInWhenScrolledPast() {
        val chapters = (1..20).map { "%02d".format(it) to 1000 }
        val book = sampleBook(chapters = chapters)
        val listState = LazyListState()

        ui.setContent {
            MorsebookTheme {
                BookScreen(
                    book = book,
                    playbackState = PlaybackState(),
                    onBack = {},
                    onOpenChapter = {},
                    onHeroNowPlaying = {},
                    onHeroPlay = {},
                    onSetChapterRead = { _, _ -> },
                    onResetProgress = {},
                    onDeleteBook = {},
                    listState = listState,
                )
            }
        }

        assertEquals(0, listState.firstVisibleItemIndex)
        ui.onNodeWithTag(BOOK_HERO_COVER_TEST_TAG)
            .assertIsDisplayed()
            .assertWidthIsEqualTo(BOOK_COMPACT_HERO_COVER_SIZE.width)
            .assertHeightIsEqualTo(BOOK_COMPACT_HERO_COVER_SIZE.height)
        ui.onNodeWithText("Riders of the Purple Sage").assertIsDisplayed()
        ui.onNodeWithText("A Romance of the Utah Border").assertIsDisplayed()
        ui.onNodeWithText("Zane Grey").assertIsDisplayed()
        ui.onNodeWithText("20 chapters").assertIsDisplayed()
        ui.onNodeWithTag(BOOK_STICKY_TITLE_TEST_TAG).assertDoesNotExist()

        ui.onNodeWithTag("chapter-row-01").assertIsDisplayed()
        ui.onNode(hasText("Chapter 01")).assertIsDisplayed()
        // Scroll well past the hero so the sticky title fades into the pinned top bar.
        ui.runOnIdle { listState.requestScrollToItem(10) }
        ui.waitForIdle()
        ui.onNodeWithTag(BOOK_STICKY_TITLE_TEST_TAG).assertIsDisplayed()
    }

    @Test fun twoAxisChapterStylingAndLongPressToggleWorkIndependently() {
        val book = sampleBook(
            chapters = listOf("01" to 1000, "02" to 10_000, "03" to 1000, "04" to 1000),
        )
        val ch1 = ChapterKey(book.id, "01")
        val ch2 = ChapterKey(book.id, "02")
        val ch3 = ChapterKey(book.id, "03")
        val ch4 = ChapterKey(book.id, "04")
        val opened = mutableListOf<ChapterKey>()
        val toggled = mutableListOf<Pair<ChapterKey, Boolean>>()

        // ch1 is Read + NOT lastPlayed; ch2 is Partial (tiny 0.001 progress); ch3 is Read + lastPlayed; ch4 is Unread.
        var state by mutableStateOf(
            PlaybackState(
                lastPlayed = ch3,
                readChapters = setOf(ch1, ch3),
                bookmarks = mapOf(ch2 to 10),
            ),
        )

        ui.setContent {
            MorsebookTheme {
                BookScreen(
                    book = book,
                    playbackState = state,
                    onBack = {},
                    onOpenChapter = { opened += it },
                    onHeroNowPlaying = {},
                    onHeroPlay = {},
                    onSetChapterRead = { key, read -> toggled += key to read },
                    onResetProgress = {},
                )
            }
        }

        // Read non-lastPlayed row shows Read checkmark and no Last played or Partially read indicator.
        ui.onNodeWithTag("chapter-row-01")
            .assert(hasAnyDescendant(hasContentDescription("Read")))
            .assert(!hasAnyDescendant(hasContentDescription("Last played")))
            .assert(!hasAnyDescendant(hasContentDescription("Partially read")))

        // Partial row keeps exact uninflated ProgressBarRangeInfo (0.001f) while rendering bar with Partially read label.
        ui.onNodeWithTag("chapter-row-02")
            .assert(hasAnyDescendant(hasContentDescription("Partially read")))
            .assert(hasAnyDescendant(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.001f, 0f..1f))))
            .assert(!hasAnyDescendant(hasContentDescription("Read")))

        // Read + lastPlayed row shows BOTH Read checkmark and Last played icon, and NO progress bar.
        ui.onNodeWithTag("chapter-row-03")
            .assert(hasAnyDescendant(hasContentDescription("Read")))
            .assert(hasAnyDescendant(hasContentDescription("Last played")))
            .assert(!hasAnyDescendant(hasContentDescription("Partially read")))

        // Unread row shows neither indicator.
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Chapter 04"))
        ui.onNodeWithTag("chapter-row-04")
            .assert(!hasAnyDescendant(hasContentDescription("Read")))
            .assert(!hasAnyDescendant(hasContentDescription("Last played")))
            .assert(!hasAnyDescendant(hasContentDescription("Partially read")))

        // Tapping a chapter opens it; long-pressing toggles read status without opening Now Playing.
        ui.onNodeWithTag("chapter-row-04").performClick()
        assertEquals(listOf(ch4), opened)

        // Unread chapter long-press offers Mark as read only (no Reset progress).
        ui.onNodeWithText("Chapter 04").performTouchInput { longClick() }
        ui.onNodeWithText("Reset progress").assertDoesNotExist()
        ui.onNodeWithText("Mark as read").performClick()
        assertEquals(listOf(ch4 to true), toggled)
        assertEquals(listOf(ch4), opened)

        // Partial chapter long-press offers both Mark as read and Reset progress.
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Chapter 02"))
        ui.onNodeWithText("Chapter 02").performTouchInput { longClick() }
        ui.onNodeWithText("Mark as read").assertIsDisplayed()
        ui.onNodeWithText("Reset progress").assertIsDisplayed().performClick()
        assertEquals(listOf(ch4 to true, ch2 to false), toggled)

        // Read chapter long-press offers Mark as unread only (no Reset progress).
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Chapter 01"))
        ui.onNodeWithText("Chapter 01").performTouchInput { longClick() }
        ui.onNodeWithText("Reset progress").assertDoesNotExist()
        ui.onNodeWithText("Mark as unread").performClick()
        assertEquals(listOf(ch4 to true, ch2 to false, ch1 to false), toggled)
    }

    @Test fun heroActionsAndOverflowMenuHandleResetProgressAndDeleteConfirmations() {
        val book = sampleBook()
        val ch1 = ChapterKey(book.id, "01")
        val ch2 = ChapterKey(book.id, "02")
        val ch3 = ChapterKey(book.id, "03")
        val heroPlayed = mutableListOf<ChapterKey>()
        val heroNowPlaying = mutableListOf<ChapterKey>()
        var resets = 0
        val deleted = mutableListOf<String>()
        var state by mutableStateOf(PlaybackState())

        ui.setContent {
            MorsebookTheme {
                BookScreen(
                    book = book,
                    playbackState = state,
                    onBack = {},
                    onOpenChapter = {},
                    onHeroNowPlaying = { heroNowPlaying += it },
                    onHeroPlay = { heroPlayed += it },
                    onSetChapterRead = { _, _ -> },
                    onResetProgress = { resets++ },
                    onDeleteBook = { deleted += it },
                )
            }
        }

        // Unread: Start listening fires onHeroPlay(ch1); overflow has Delete book only (no Reset progress).
        ui.onNodeWithTag(BOOK_HERO_ACTION_TEST_TAG).assert(hasAnyDescendant(hasText("Start listening")) or hasText("Start listening"))
        ui.onNodeWithText("Start listening").performClick()
        assertEquals(listOf(ch1), heroPlayed)

        ui.onNodeWithTag(BOOK_OVERFLOW_BUTTON_TEST_TAG).performClick()
        ui.onNodeWithText("Reset progress").assertDoesNotExist()
        ui.onNodeWithText("Delete book").assertIsDisplayed().performClick()
        ui.onNodeWithText("Delete ${book.title}?").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        assertTrue(deleted.isEmpty())

        // In-progress: Continue targets unfinished ch2; overflow exposes Reset progress with confirmation.
        ui.runOnIdle {
            state = PlaybackState(lastPlayed = ch2, bookmarks = mapOf(ch2 to 300), readChapters = setOf(ch1))
        }
        ui.waitForIdle()
        ui.onNodeWithText("Continue").performClick()
        assertEquals(listOf(ch1, ch2), heroPlayed)

        ui.onNodeWithTag(BOOK_OVERFLOW_BUTTON_TEST_TAG).performClick()
        ui.onNodeWithText("Reset progress").performClick()
        ui.onNodeWithText("Reset reading progress?").assertIsDisplayed()
        ui.onNodeWithText("Reset").performClick()
        assertEquals(1, resets)

        // Active playback in this book: Now Playing routes via onHeroNowPlaying without restarting.
        ui.runOnIdle {
            state = PlaybackState(activeChapter = ch2, lastPlayed = ch2, phase = Phase.Playing)
        }
        ui.waitForIdle()
        ui.onNodeWithText("Now Playing").performClick()
        assertEquals(listOf(ch2), heroNowPlaying)
        assertEquals(listOf(ch1, ch2), heroPlayed)

        // Completed book: hero action becomes Reset progress behind confirmation dialog.
        ui.runOnIdle {
            state = PlaybackState(readChapters = setOf(ch1, ch2, ch3))
        }
        ui.waitForIdle()
        ui.onNodeWithText("All 3 chapters read").assertIsDisplayed()
        ui.onNodeWithText("Reset progress").performClick()
        ui.onNodeWithText("Reset reading progress?").assertIsDisplayed()
        ui.onNodeWithText("Reset").performClick()
        assertEquals(2, resets)

        // Confirming Delete book invokes onDeleteBook(book.id).
        ui.onNodeWithTag(BOOK_OVERFLOW_BUTTON_TEST_TAG).performClick()
        ui.onNodeWithText("Delete book").performClick()
        ui.onNodeWithText("Delete").performClick()
        assertEquals(listOf(book.id), deleted)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun heroCtaUsesUnifiedGoldPillForPlaybackOutlinedPillForResetAndStaticHeroEqualizer() {
        val book = sampleBook()
        val ch1 = ChapterKey(book.id, "01")
        val ch2 = ChapterKey(book.id, "02")
        val ch3 = ChapterKey(book.id, "03")
        var state by mutableStateOf(PlaybackState())

        ui.setContent {
            MorsebookTheme {
                BookScreen(
                    book = book,
                    playbackState = state,
                    onBack = {},
                    onOpenChapter = {},
                    onHeroNowPlaying = {},
                    onHeroPlay = {},
                    onSetChapterRead = { _, _ -> },
                    onResetProgress = {},
                    onDeleteBook = {},
                )
            }
        }

        fun hasGoldFill(): Boolean {
            val map = ui.onNodeWithTag(BOOK_HERO_ACTION_TEST_TAG).captureToImage().toPixelMap()
            val edgePixel = map[map.width / 8, map.height / 2]
            return edgePixel.red > 0.7f && edgePixel.green > 0.55f && edgePixel.red > edgePixel.blue + 0.35f
        }

        // Start listening -> unified gold pill
        ui.onNodeWithTag(BOOK_HERO_ACTION_TEST_TAG)
            .assertWidthIsAtLeast(MORSEBOOK_PILL_MIN_WIDTH)
            .assertHeightIsAtLeast(MORSEBOOK_PILL_MIN_HEIGHT)
        assertTrue(hasGoldFill(), "Expected gold pill fill for Start listening")

        // Now Playing -> unified gold pill, static hero icon while chapter row equalizer animates.
        // Disable autoAdvance before entering Playing so Compose's test InfiniteAnimationPolicy
        // allows rememberInfiniteTransition to run under manual test-clock control.
        ui.mainClock.autoAdvance = false
        Snapshot.withMutableSnapshot {
            state = PlaybackState(activeChapter = ch2, lastPlayed = ch2, phase = Phase.Playing)
        }
        repeat(2) { ui.mainClock.advanceTimeByFrame() }
        ui.onNodeWithTag(BOOK_HERO_ACTION_TEST_TAG)
            .assertWidthIsAtLeast(MORSEBOOK_PILL_MIN_WIDTH)
            .assertHeightIsAtLeast(MORSEBOOK_PILL_MIN_HEIGHT)
        assertTrue(hasGoldFill(), "Expected gold pill fill for Now Playing")

        val rowEq = ui.onNodeWithContentDescription("Last played", useUnmergedTree = true)
        val rowT0 = rowEq.captureToImage().asAndroidBitmap()
        val heroT0 = ui.onNodeWithTag(BOOK_HERO_ACTION_TEST_TAG).captureToImage().asAndroidBitmap()
        ui.mainClock.advanceTimeBy(460L)
        val rowT1 = rowEq.captureToImage().asAndroidBitmap()
        val heroT1 = ui.onNodeWithTag(BOOK_HERO_ACTION_TEST_TAG).captureToImage().asAndroidBitmap()
        assertFalse(rowT0.sameAs(rowT1), "Expected active chapter row equalizer to animate while playing")
        assertTrue(heroT0.sameAs(heroT1), "Expected Book Now Playing hero button icon to remain static")
        ui.mainClock.autoAdvance = true

        // Completed book -> Reset progress keeps unified pill geometry without primary gold fill
        ui.runOnIdle { state = PlaybackState(readChapters = setOf(ch1, ch2, ch3)) }
        ui.waitForIdle()
        ui.onNodeWithTag(BOOK_HERO_ACTION_TEST_TAG)
            .assertWidthIsAtLeast(MORSEBOOK_PILL_MIN_WIDTH)
            .assertHeightIsAtLeast(MORSEBOOK_PILL_MIN_HEIGHT)
        assertFalse(hasGoldFill(), "Expected Reset progress to use subtle outlined pill rather than gold fill")
    }
}
