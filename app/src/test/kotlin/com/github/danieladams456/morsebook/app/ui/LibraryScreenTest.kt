package com.github.danieladams456.morsebook.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.github.danieladams456.morsebook.app.LIBRARY_BOOK_COMPLETED_PREFIX
import com.github.danieladams456.morsebook.app.LIBRARY_BOOK_PROGRESS_BAR_PREFIX
import com.github.danieladams456.morsebook.app.LIBRARY_EMPTY_CTA_TEST_TAG
import com.github.danieladams456.morsebook.app.LIBRARY_EMPTY_STATE_TEST_TAG
import com.github.danieladams456.morsebook.app.LIBRARY_PENDING_ROW_PREFIX
import com.github.danieladams456.morsebook.app.LIBRARY_UNAVAILABLE_ROW_PREFIX
import com.github.danieladams456.morsebook.app.LibraryScreen
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.Chapter
import com.github.danieladams456.morsebook.app.data.compareLibraryTitles
import com.github.danieladams456.morsebook.app.data.titleSortKey
import com.github.danieladams456.morsebook.app.orderedLibraryEntries
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.HistoryStatus
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
class LibraryScreenTest {
    @get:Rule val ui = createComposeRule()

    private fun book(
        id: String,
        title: String,
        authors: List<String> = listOf("Author"),
        chapters: List<Pair<String, Int>> = listOf("01" to 1000, "02" to 1000),
    ): Book = Book(
        Metadata.newBuilder()
            .setId(id)
            .setTitle(title)
            .addAllAuthors(authors)
            .addAllChapters(chapters.map { (chId, len) -> Chapter(chId, "Chapter $chId", len) })
            .build(),
    )

    @Test fun titleSortKeyAndComparatorIgnoreEnglishArticlesFoldAccentsAndBreakTiesDeterministically() {
        assertEquals("call of the wild", titleSortKey("The Call of the Wild"))
        assertEquals("tale of two cities", titleSortKey("A Tale of Two Cities"))
        assertEquals("occurrence at owl creek", titleSortKey("An Occurrence at Owl Creek"))
        assertEquals("emile", titleSortKey("Émile"))
        assertEquals("a la recherche", titleSortKey("À la recherche"))
        assertEquals("the", titleSortKey("The"))
        assertEquals("great gatsby", titleSortKey("“The Great Gatsby”"))
        assertEquals("call” of the wild", titleSortKey("The “Call” of the Wild"))
        assertTrue(titleSortKey("The “Call” of the Wild") < titleSortKey("Zebra"))

        val books = listOf(
            book("b", "The Zebra"),
            book("a2", "A Tale"),
            book("a1", "A Tale"),
            book("c", "Émile"),
            book("d", "An Apple"),
            book("e", "Beta"),
        )
        val sorted = books.sortedWith(Book.LibraryTitleComparator)
        assertEquals(
            listOf("d", "e", "c", "a1", "a2", "b"),
            sorted.map { it.id },
        )
        assertTrue(compareLibraryTitles("A Tale", "a1", "A Tale", "a2") < 0)
    }

    @Test fun orderedLibraryEntriesPinsLastPlayedFirstAndInterleavesUnavailableAndPendingAlphabetically() {
        val books = listOf(
            book("pg-215", "The Call of the Wild"),
            book("pg-1300", "Riders of the Purple Sage"),
            book("se-alice", "Alice’s Adventures in Wonderland"),
        )
        val unavailable = mapOf("pg-84" to "Frankenstein")
        val pending = mapOf("pg-1404" to "The Federalist Papers")

        val ordered = orderedLibraryEntries(
            books = books,
            unavailable = unavailable,
            pending = pending,
            lastPlayedBookId = "pg-1300",
        )
        // Riders pinned first; remaining interleaved: Alice, Call, Federalist, Frankenstein
        assertEquals(
            listOf("pg-1300", "se-alice", "pg-215", "pg-1404", "pg-84"),
            ordered.map { it.id },
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun libraryRendersUnreadStartedWithVisualFloorCompletedLastPlayedUnavailableAndPending() {
        val unread = book("unread", "The Odyssey", listOf("Homer"))
        val earlyStarted = book("early", "Moby-Dick", listOf("Herman Melville"), listOf("01" to 10_000))
        val activeStarted = book("active", "Riders of the Purple Sage", listOf("Zane Grey"), listOf("01" to 1000, "02" to 1000))
        val completed = book("done", "Alice in Wonderland", listOf("Lewis Carroll"), listOf("01" to 500, "02" to 500))

        val earlyKey = ChapterKey("early", "01")
        val activeKey = ChapterKey("active", "01")
        val state = PlaybackState(
            lastPlayed = activeKey,
            bookmarks = mapOf(earlyKey to 4, activeKey to 540), // 0.04% -> 0%, 27%
            readChapters = setOf(ChapterKey("done", "01"), ChapterKey("done", "02")),
        )
        val opened = mutableListOf<String>()
        val repaired = mutableListOf<String>()
        val deleted = mutableListOf<String>()

        ui.setContent {
            MorsebookTheme {
                LibraryScreen(
                    books = listOf(unread, earlyStarted, activeStarted, completed),
                    unavailable = mapOf("u1" to "Frankenstein"),
                    pending = mapOf("p1" to "Dracula"),
                    playbackState = state,
                    onOpenBook = { opened += it },
                    onOpenCatalog = {},
                    onRepairBook = { repaired += it },
                    onDeleteBook = { deleted += it },
                )
            }
        }

        // No global playback settings button and no summary banner
        ui.onNodeWithContentDescription("Playback settings").assertDoesNotExist()
        ui.onNodeWithContentDescription("Find Books").assertIsDisplayed()

        // Order: active pinned first -> Alice (completed) -> Dracula (pending) -> Frankenstein (unavailable) -> Moby-Dick (early) -> Odyssey (unread)
        val activeBounds = ui.onNodeWithTag("book-row-active").fetchSemanticsNode().boundsInRoot
        val doneBounds = ui.onNodeWithTag("book-row-done").fetchSemanticsNode().boundsInRoot
        val pendingBounds = ui.onNodeWithTag("${LIBRARY_PENDING_ROW_PREFIX}p1").fetchSemanticsNode().boundsInRoot
        val unavailableBounds = ui.onNodeWithTag("${LIBRARY_UNAVAILABLE_ROW_PREFIX}u1").fetchSemanticsNode().boundsInRoot
        val earlyBounds = ui.onNodeWithTag("book-row-early").fetchSemanticsNode().boundsInRoot
        assertTrue(activeBounds.bottom < doneBounds.top)
        assertTrue(doneBounds.bottom < pendingBounds.top)
        assertTrue(pendingBounds.bottom < unavailableBounds.top)
        assertTrue(unavailableBounds.bottom < earlyBounds.top)
        // Equal vertical gap between pinned book and alphabetical items (no extra gap)
        val gapPinned = doneBounds.top - activeBounds.bottom
        val gapNext = pendingBounds.top - doneBounds.bottom
        assertTrue(kotlin.math.abs(gapPinned - gapNext) <= 2f, "Expected no extra gap after pinned book ($gapPinned vs $gapNext)")

        // Last played indicator on active book title row, progress bar extends to right edge (same right edge as early book's bar)
        ui.onNodeWithTag("book-row-active").assert(hasAnyDescendant(hasContentDescription("Last played")))
        ui.onNodeWithText("27%").assertIsDisplayed()
        val activeBarBounds = ui.onNodeWithTag("${LIBRARY_BOOK_PROGRESS_BAR_PREFIX}active").fetchSemanticsNode().boundsInRoot
        val earlyBarBounds = ui.onNodeWithTag("${LIBRARY_BOOK_PROGRESS_BAR_PREFIX}early").fetchSemanticsNode().boundsInRoot
        assertTrue(
            kotlin.math.abs(activeBarBounds.right - earlyBarBounds.right) <= 2f,
            "Active book progress bar ($activeBarBounds) must extend all the way to right edge like non-active ($earlyBarBounds)",
        )

        // Early started book (~0.04%): reports 0% readout and exact 0.0004f semantics, while drawing visible #DDA85B visual floor
        ui.onNodeWithText("0%").assertIsDisplayed()
        val earlyBar = ui.onNodeWithTag("${LIBRARY_BOOK_PROGRESS_BAR_PREFIX}early")
        earlyBar.assert(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.0004f, 0f..1f)))
        val barPixels = earlyBar.captureToImage().toPixelMap()
        val midY = barPixels.height / 2
        val giltPixels = (0 until barPixels.width).count { x ->
            val c = barPixels[x, midY]
            c.red > 0.65f && c.green > 0.45f && c.red > c.blue + 0.25f
        }
        assertTrue(giltPixels > 0, "Expected visible 2% visual-only gilt fill for 0.04% started book")

        // Completed book shows soft-blue Read badge and no progress bar
        ui.onNodeWithTag("${LIBRARY_BOOK_COMPLETED_PREFIX}done").assertIsDisplayed()
        ui.onNodeWithTag("${LIBRARY_BOOK_PROGRESS_BAR_PREFIX}done").assertDoesNotExist()

        // Unread book omits progress bar and percentage
        ui.onNodeWithTag("${LIBRARY_BOOK_PROGRESS_BAR_PREFIX}unread").assertDoesNotExist()
        ui.onNodeWithTag("${LIBRARY_BOOK_COMPLETED_PREFIX}unread").assertDoesNotExist()

        // Pending deletion is dimmed and non-clickable
        ui.onNodeWithTag("${LIBRARY_PENDING_ROW_PREFIX}p1").assertHasNoClickAction()
        ui.onNodeWithText("Deletion pending. Will retry at startup.").assertIsDisplayed()

        // Unavailable book opens confirmation dialog with Repair / Remove / Cancel
        ui.onNodeWithText("Unable to load").assertIsDisplayed()
        ui.onNodeWithTag("${LIBRARY_UNAVAILABLE_ROW_PREFIX}u1").performClick()
        ui.onNodeWithText("Unable to load Frankenstein").assertIsDisplayed()
        ui.onNodeWithText("Repair book").performClick()
        assertEquals(listOf("u1"), repaired)

        ui.onNodeWithTag("${LIBRARY_UNAVAILABLE_ROW_PREFIX}u1").performClick()
        ui.onNodeWithText("Remove book").performClick()
        assertEquals(listOf("u1"), deleted)

        // Clicking an installed book opens it
        ui.onNodeWithTag("book-row-active").performClick()
        assertEquals(listOf("active"), opened)
    }

    @Test fun emptyLibraryShowsOnboardingStateWithFindBooksCtaAndHistoryWarning() {
        var catalogOpened = 0
        ui.setContent {
            MorsebookTheme {
                LibraryScreen(
                    books = emptyList(),
                    unavailable = emptyMap(),
                    pending = emptyMap(),
                    playbackState = PlaybackState(historyStatus = HistoryStatus.Unavailable),
                    onOpenBook = {},
                    onOpenCatalog = { catalogOpened++ },
                    onRepairBook = {},
                    onDeleteBook = {},
                )
            }
        }

        ui.onNodeWithText("Reading history unavailable").assertIsDisplayed()
        ui.onNodeWithTag(LIBRARY_EMPTY_STATE_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Your library is empty").assertIsDisplayed()
        ui.onNodeWithTag(LIBRARY_EMPTY_CTA_TEST_TAG)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(MORSEBOOK_PILL_MIN_WIDTH)
            .assertHeightIsAtLeast(MORSEBOOK_PILL_MIN_HEIGHT)
            .performClick()
        ui.onNodeWithContentDescription("Find Books").assertIsDisplayed().performClick()
        assertEquals(2, catalogOpened)
    }

    @Test fun longPressOnInstalledBookMirrorsBookResetProgressAndDeleteConfirmations() {
        val unread = book("unread", "The Odyssey", listOf("Homer"))
        val started = book("started", "Riders of the Purple Sage", listOf("Zane Grey"))
        val startedKey = ChapterKey("started", "01")
        val opened = mutableListOf<String>()
        val resets = mutableListOf<String>()
        val deleted = mutableListOf<String>()

        ui.setContent {
            MorsebookTheme {
                LibraryScreen(
                    books = listOf(unread, started),
                    unavailable = emptyMap(),
                    pending = emptyMap(),
                    playbackState = PlaybackState(
                        lastPlayed = startedKey,
                        bookmarks = mapOf(startedKey to 250),
                    ),
                    onOpenBook = { opened += it },
                    onOpenCatalog = {},
                    onRepairBook = {},
                    onDeleteBook = { deleted += it },
                    onResetProgress = { resets += it },
                )
            }
        }

        // Unread book long-press exposes Delete book only (no Reset progress) and doesn't open the book.
        ui.onNodeWithText("The Odyssey").performTouchInput { longClick() }
        ui.onNodeWithText("Reset progress").assertDoesNotExist()
        ui.onNodeWithText("Delete book").assertIsDisplayed().performClick()
        ui.onNodeWithText("Delete The Odyssey?").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        assertTrue(deleted.isEmpty())
        assertTrue(opened.isEmpty())

        // Started book long-press exposes Reset progress + Delete book with confirmations.
        ui.onNodeWithText("Riders of the Purple Sage").performTouchInput { longClick() }
        ui.onNodeWithText("Reset progress").assertIsDisplayed().performClick()
        ui.onNodeWithText("Reset reading progress?").assertIsDisplayed()
        ui.onNodeWithText("Reset").performClick()
        assertEquals(listOf("started"), resets)

        ui.onNodeWithText("Riders of the Purple Sage").performTouchInput { longClick() }
        ui.onNodeWithText("Delete book").assertIsDisplayed().performClick()
        ui.onNodeWithText("Delete Riders of the Purple Sage?").assertIsDisplayed()
        ui.onNodeWithText("Delete").performClick()
        assertEquals(listOf("started"), deleted)
        assertTrue(opened.isEmpty())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun equalizerAnimatesOnlyWhileActivelyPlayingAndRespectsReducedMotion() {
        val active = book("active", "Riders of the Purple Sage", listOf("Zane Grey"))
        val key = ChapterKey("active", "01")
        var state by mutableStateOf(PlaybackState(activeChapter = key, lastPlayed = key, phase = Phase.Playing))
        var reducedMotion by mutableStateOf(false)

        // Disable autoAdvance before mounting so Compose's test InfiniteAnimationPolicy allows
        // rememberInfiniteTransition to run under manual test-clock control.
        ui.mainClock.autoAdvance = false
        ui.setContent {
            MorsebookTheme(reducedMotion = reducedMotion) {
                LibraryScreen(
                    books = listOf(active),
                    unavailable = emptyMap(),
                    pending = emptyMap(),
                    playbackState = state,
                    onOpenBook = {},
                    onOpenCatalog = {},
                    onRepairBook = {},
                    onDeleteBook = {},
                )
            }
        }
        repeat(2) { ui.mainClock.advanceTimeByFrame() }

        val eq = ui.onNodeWithContentDescription("Last played", useUnmergedTree = true)
        eq.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Playing"))

        // While actively playing under normal motion, equalizer bar heights animate over time.
        val playingT0 = eq.captureToImage().asAndroidBitmap()
        ui.mainClock.advanceTimeBy(460L)
        val playingT1 = eq.captureToImage().asAndroidBitmap()
        assertFalse(playingT0.sameAs(playingT1), "Expected equalizer bars to animate while playing")

        // Under reduced motion, equalizer remains static even while playing.
        Snapshot.withMutableSnapshot { reducedMotion = true }
        repeat(2) { ui.mainClock.advanceTimeByFrame() }
        val reducedT0 = eq.captureToImage().asAndroidBitmap()
        ui.mainClock.advanceTimeBy(460L)
        val reducedT1 = eq.captureToImage().asAndroidBitmap()
        assertTrue(reducedT0.sameAs(reducedT1), "Expected equalizer bars to stay static under reduced motion")

        // When paused (lastPlayed), equalizer stays static even under normal motion.
        Snapshot.withMutableSnapshot {
            reducedMotion = false
            state = PlaybackState(activeChapter = null, lastPlayed = key, phase = Phase.Paused)
        }
        repeat(2) { ui.mainClock.advanceTimeByFrame() }
        eq.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        val pausedT0 = eq.captureToImage().asAndroidBitmap()
        ui.mainClock.advanceTimeBy(460L)
        val pausedT1 = eq.captureToImage().asAndroidBitmap()
        assertTrue(pausedT0.sameAs(pausedT1), "Expected equalizer bars to stay static while paused")
        ui.mainClock.autoAdvance = true
    }

    @Test fun unavailableBookDialogResetsDeleteErrorWhenReopened() {
        var attempts = 0
        ui.setContent {
            MorsebookTheme {
                LibraryScreen(
                    books = emptyList(),
                    unavailable = mapOf("u1" to "Frankenstein"),
                    pending = emptyMap(),
                    playbackState = PlaybackState(),
                    onOpenBook = {},
                    onOpenCatalog = {},
                    onRepairBook = {},
                    onDeleteBook = {
                        attempts++
                        error("Disk busy")
                    },
                )
            }
        }

        val defaultPrompt = "Some book files may be missing or damaged. Removing this book also deletes its reading progress from this device."
        val errorPrompt = "Couldn’t delete this book. Try again."

        ui.onNodeWithTag("${LIBRARY_UNAVAILABLE_ROW_PREFIX}u1").performClick()
        ui.onNodeWithText(defaultPrompt).assertIsDisplayed()
        ui.onNodeWithText("Remove book").performClick()
        ui.waitForIdle()
        assertEquals(1, attempts)
        ui.onNodeWithText(errorPrompt).assertIsDisplayed()

        // Canceling and reopening the dialog must show the default confirmation prompt, not a stale error.
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithTag("${LIBRARY_UNAVAILABLE_ROW_PREFIX}u1").performClick()
        ui.onNodeWithText(defaultPrompt).assertIsDisplayed()
        ui.onNodeWithText(errorPrompt).assertDoesNotExist()
    }
}
