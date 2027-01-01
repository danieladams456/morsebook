package com.github.danieladams456.morsebook.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.danieladams456.morsebook.app.catalog.BookImporter
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowserModel
import com.github.danieladams456.morsebook.app.catalog.catalogBook
import com.github.danieladams456.morsebook.app.catalog.fixtureImporter
import com.github.danieladams456.morsebook.app.catalog.standardEntry
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.Chapter
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.ChapterPassage
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import com.github.danieladams456.morsebook.app.playback.WordRange
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.app.ui.isPostInstallBookTransition
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import morsebook.v1.CatalogEntry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScreenTransitionsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    @Test fun postInstallTransitionDetectionMatchesCatalogToBookOnly() {
        assertTrue(isPostInstallBookTransition("catalog", "book:pg-11"))
        assertTrue(isPostInstallBookTransition("repair:pg-11", "book:pg-11"))
        assertFalse(isPostInstallBookTransition("library", "book:pg-11"))
        assertFalse(isPostInstallBookTransition("book:pg-11", "library"))
        assertFalse(isPostInstallBookTransition("book:pg-11", "now_playing:pg-11:01:Hierarchical"))
        assertFalse(isPostInstallBookTransition("catalog", "library"))
        assertFalse(isPostInstallBookTransition(null, "book:pg-11"))
    }

    @Test
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun miniPlayerRemainsStationaryAcrossBrowseScreensAndAnimatesSmoothlyAroundNowPlaying() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val index = temp.newFile().also { file ->
            GZIPOutputStream(file.outputStream()).use { out ->
                CatalogEntry.newBuilder().addAllEditions(entry.editions).build().writeDelimitedTo(out)
            }
        }
        val book = Book("a", "Installed Book", listOf(Chapter("1", "Chapter One", 100)))
        val ch1 = ChapterKey("a", "1")
        val state = MutableStateFlow(PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 30)))
        val controls = fakeControls(state)

        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    books = listOf(book),
                    playback = controls,
                    catalogFactory = {
                        CatalogBrowserModel(
                            app.coordinator,
                            { ContentSearch.open(index.inputStream()) },
                            BookImporter { error("Unexpected download") },
                        )
                    },
                )
            }
        }

        // Cold start opened Now Playing -> Back to Book -> Back to Library
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Library").assertIsDisplayed()

        // Measure Mini Player bounds across all 4 browse screens: must stay stationary
        val boundsOnLibrary = ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).fetchSemanticsNode().boundsInRoot

        ui.onNodeWithTag("book-row-a").performClick()
        ui.onNodeWithTag(BOOK_SCREEN_TEST_TAG).assertIsDisplayed()
        val boundsOnBook = ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).fetchSemanticsNode().boundsInRoot
        assertBoundsClose(boundsOnLibrary, boundsOnBook)

        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithTag(FIND_BOOKS_SCREEN_TEST_TAG).assertIsDisplayed()
        val boundsOnFindBooks = ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).fetchSemanticsNode().boundsInRoot
        assertBoundsClose(boundsOnLibrary, boundsOnFindBooks)

        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("alice")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()
        val boundsOnBookDetails = ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).fetchSemanticsNode().boundsInRoot
        assertBoundsClose(boundsOnLibrary, boundsOnBookDetails)

        // Expand Now Playing from Mini Player with manual clock:
        // - Mid-exit (~60ms): Mini Player is smoothly exiting rather than abruptly cut on frame 0,
        //   and tapping it mid-exit must not push a duplicate Now Playing route.
        // - After settling: Mini Player is cleanly unmounted so TalkBack/touch cannot leak through.
        ui.mainClock.autoAdvance = false
        ui.onNodeWithTag(MINI_PLAYER_BODY_TEST_TAG).performClick()
        ui.mainClock.advanceTimeBy(60L)
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertExists()
        ui.onNodeWithTag(MINI_PLAYER_BODY_TEST_TAG).performClick()

        ui.mainClock.advanceTimeBy(300L)
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertDoesNotExist()

        // Collapse Now Playing with manual clock:
        // - Mid-exit (~80ms): Mini Player is ALREADY smoothly gliding/fading back in (no post-exit pop-in).
        // - After settling: Now Playing is gone and Mini Player sits back at the exact same bounds.
        ui.mainClock.autoAdvance = false
        ui.onNodeWithContentDescription("Collapse Now Playing").performClick()
        ui.mainClock.advanceTimeBy(80L)
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertExists()

        ui.mainClock.advanceTimeBy(300L)
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()
        assertBoundsClose(boundsOnLibrary, ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).fetchSemanticsNode().boundsInRoot)
    }

    @Test
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun fullRoundTripsPreserveScrollPositionsAcrossLibraryBookAndCatalog() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val index = temp.newFile().also { file ->
            GZIPOutputStream(file.outputStream()).use { out ->
                for (n in 1..30) {
                    val bookEntry = catalogBook(n, "Adventure Book %02d".format(n), "Author $n", "")
                    CatalogEntry.newBuilder().addAllEditions(bookEntry.editions).build().writeDelimitedTo(out)
                }
            }
        }
        val books = (1..25).map { b ->
            Book(
                "b$b",
                "Book Volume %02d".format(b),
                (1..25).map { c -> Chapter("c$c", "Chapter %02d".format(c), 120) },
            )
        }
        val state = MutableStateFlow(PlaybackState())
        val controls = fakeControls(state)

        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    books = books,
                    playback = controls,
                    catalogFactory = {
                        CatalogBrowserModel(
                            app.coordinator,
                            { ContentSearch.open(index.inputStream()) },
                            BookImporter { error("Unexpected download") },
                        )
                    },
                )
            }
        }

        // 1. Scroll Library, push Book, scroll Book, push Now Playing, pop twice -> scroll preserved at both levels
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(15)
        ui.onNodeWithTag("book-row-b18").assertIsDisplayed().performClick()
        ui.onNodeWithTag(BOOK_SCREEN_TEST_TAG).assertIsDisplayed()

        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(15)
        ui.onNodeWithTag("chapter-row-c16").assertIsDisplayed().performClick()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()

        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithTag(BOOK_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag("chapter-row-c16").assertIsDisplayed()

        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Library").assertIsDisplayed()
        ui.onNodeWithTag("book-row-b18").assertIsDisplayed()

        // 2. Push Find Books, search & scroll, push Book Details, pop -> Find Books query & scroll preserved
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("Adventure")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Adventure Book 01").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(15)
        ui.onNodeWithText("Adventure Book 18").assertIsDisplayed().performClick()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()

        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithTag(FIND_BOOKS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Adventure Book 18").assertIsDisplayed()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun interruptedTransitionsAndRapidBackLeaveNoOverlappingChromeArtifacts() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val index = temp.newFile().also { file ->
            GZIPOutputStream(file.outputStream()).use { out ->
                CatalogEntry.newBuilder().addAllEditions(entry.editions).build().writeDelimitedTo(out)
            }
        }
        val book = Book("a", "Book Alpha", listOf(Chapter("1", "Chapter One", 100)))
        val ch1 = ChapterKey("a", "1")
        val state = MutableStateFlow(PlaybackState(lastPlayed = ch1))
        val controls = fakeControls(state)

        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    books = listOf(book),
                    playback = controls,
                    catalogFactory = {
                        CatalogBrowserModel(
                            app.coordinator,
                            { ContentSearch.open(index.inputStream()) },
                            BookImporter { error("Unexpected download") },
                        )
                    },
                )
            }
        }

        // Start on Library
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Library").assertIsDisplayed()

        // 1. Interrupt Library -> Book mid-transition via system Back -> settles cleanly on Library
        ui.mainClock.autoAdvance = false
        ui.onNodeWithTag("book-row-a").performClick()
        ui.mainClock.advanceTimeBy(80L)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithText("Library").assertIsDisplayed()
        ui.onNodeWithTag(BOOK_SCREEN_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()

        // 2. Interrupt Book -> Now Playing (Hierarchical) mid-transition via system Back -> settles cleanly on Book
        ui.onNodeWithTag("book-row-a").performClick()
        ui.onNodeWithTag(BOOK_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.mainClock.autoAdvance = false
        ui.onNodeWithTag("chapter-row-1").performClick()
        ui.mainClock.advanceTimeBy(80L)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithTag(BOOK_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()

        // 3. Interrupt Find Books -> Book Details mid-transition via system Back -> settles cleanly on Find Books
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("alice")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty() }
        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("Alice").performClick()
        ui.mainClock.advanceTimeBy(80L)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithTag(FIND_BOOKS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertDoesNotExist()

        // 4. Rapid double-tap Back on Book Details does not double-pop Find Books out to Library
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.mainClock.autoAdvance = false
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithTag(FIND_BOOKS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertDoesNotExist()
    }

    @Test fun postInstallRewriteTransitionsCleanlyFromBookDetailsToInstalledBook() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val index = temp.newFile().also { file ->
            GZIPOutputStream(file.outputStream()).use { out ->
                CatalogEntry.newBuilder().addAllEditions(entry.editions).build().writeDelimitedTo(out)
            }
        }
        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    books = app.library.books.collectAsStateWithLifecycle().value,
                    playback = app.playback,
                    catalogFactory = {
                        CatalogBrowserModel(
                            app.coordinator,
                            { ContentSearch.open(index.inputStream()) },
                            fixtureImporter(),
                        )
                    },
                )
            }
        }

        ui.waitUntil(10_000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("alice")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()

        ui.onNodeWithText("Add to Library").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Two").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag(BOOK_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertDoesNotExist()

        // Single Back goes directly to Library (catalog route was cleanly replaced)
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Library").assertIsDisplayed()
        ui.onNodeWithTag(BOOK_SCREEN_TEST_TAG).assertDoesNotExist()
        assertEquals(entry.id, app.library.books.value.single().id)
    }

    @Test
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun miniPlayerAnimatesOutAndUnmountsCleanlyWhenLastPlayedIsCleared() {
        val book = Book("a", "Installed Book", listOf(Chapter("1", "Chapter One", 100)))
        val ch1 = ChapterKey("a", "1")
        val state = MutableStateFlow(PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 30)))
        val controls = fakeControls(state)

        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(books = listOf(book), playback = controls)
            }
        }

        // Pop cold-start Now Playing -> Book -> Library
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()

        // Clearing lastPlayed (e.g. Reset progress / delete) smoothly animates Mini Player out and unmounts it
        ui.mainClock.autoAdvance = false
        state.value = PlaybackState(lastPlayed = null)
        ui.mainClock.advanceTimeBy(60L)
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertExists()

        ui.mainClock.advanceTimeBy(250L)
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertDoesNotExist()

        // Re-setting and clearing while hidden behind Now Playing also leaves Mini Player cleanly unmounted on Back
        state.value = PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 30))
        ui.waitForIdle()
        ui.onNodeWithTag(MINI_PLAYER_BODY_TEST_TAG).performClick()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        state.value = PlaybackState(lastPlayed = null)
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Collapse Now Playing").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("Library").assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertDoesNotExist()
    }

    private fun assertBoundsClose(
        expected: androidx.compose.ui.geometry.Rect,
        actual: androidx.compose.ui.geometry.Rect,
    ) {
        assertTrue(
            abs(expected.left - actual.left) <= 1f &&
                abs(expected.top - actual.top) <= 1f &&
                abs(expected.right - actual.right) <= 1f &&
                abs(expected.bottom - actual.bottom) <= 1f,
            "Expected stationary Mini Player bounds $expected, got $actual",
        )
    }

    private fun fakeControls(state: MutableStateFlow<PlaybackState>) = object : PlaybackControls {
        override val state = state
        override suspend fun preview(chapter: ChapterKey, offset: Int) =
            ChapterPassage(chapter, "Line 100", WordRange(0, 4))
        override fun requestPlay(chapter: ChapterKey) = Unit
        override fun pause() = Unit
        override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
        override fun seekBy(chapter: ChapterKey, offset: Duration) = Unit
        override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
        override fun setTextMode(mode: PlaybackTextMode) = Unit
        override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
    }
}
