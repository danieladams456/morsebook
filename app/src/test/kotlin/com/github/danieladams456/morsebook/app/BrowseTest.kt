package com.github.danieladams456.morsebook.app

import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.app.playback.PlaybackService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApplication::class)
class BrowseTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    class BlockedLibraryApplication : MorseApplication() {
        val stopped = CountDownLatch(1)

        override fun createCoverFetcher() = null

        override fun onCreate() {
            super.onCreate()
            filesDir.resolve("books").writeText("blocks the library directory")
            playback.start(playback.nextRequest(), null, PlaybackService()) { stopped.countDown() }
        }
    }

    @Config(application = BlockedLibraryApplication::class)
    @Test fun serviceFirstFailureShowsRetryAndReopensLibraryInPlace() {
        val app = ui.activity.application as BlockedLibraryApplication
        assertTrue(app.stopped.await(5, TimeUnit.SECONDS))
        ui.waitUntil(10000) { ui.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Couldn’t open your library.").assertIsDisplayed()
        ui.onNodeWithText("Your library is empty", substring = true).assertDoesNotExist()
        val root = app.filesDir.resolve("books")
        assertTrue(root.delete())
        java.io.File("src/fixtures/assets/books").copyRecursively(root)
        ui.onNodeWithText("Retry").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Retry").assertDoesNotExist()
        ui.onNodeWithText("The Call of the Wild").performClick()
        ui.onNodeWithText("Chapter I. Into the Primitive").assertIsDisplayed()
    }

    class DamagedLibraryApplication : TestApplication() {
        override fun onCreate() {
            super.onCreate()
            check(filesDir.resolve("books/pg-215/01.txt").delete())
        }
    }

    @Config(application = DamagedLibraryApplication::class)
    @Test fun unavailableBookOnlyPromptsOnTapAndCanBeRemoved() {
        val folder = ui.activity.filesDir.resolve("books/pg-215")
        val title = "The Call of the Wild"
        ui.waitUntil(10000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Unable to load").assertIsDisplayed()
        ui.onNodeWithText("Remove book").assertDoesNotExist()
        ui.onNodeWithText(title).performClick()
        ui.onNodeWithText("Unable to load $title").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        assertTrue(folder.isDirectory)
        ui.onNodeWithText(title).performClick()
        ui.onNodeWithText("Remove book").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty() }
        assertFalse(folder.exists())
        ui.onNodeWithText("Riders of the Purple Sage").performClick()
        ui.onNodeWithText("Chapter I. Lassiter").assertIsDisplayed()
    }

    @Config(application = DamagedLibraryApplication::class)
    @Test fun pendingGutenbergDeletionDoesNotBlockTheStandardEdition() {
        val library = (ui.activity.application as MorseApplication).library
        val folder = ui.activity.filesDir.resolve("books/pg-215")
        ui.waitUntil(10000) { ui.onAllNodesWithText("Unable to load").fetchSemanticsNodes().isNotEmpty() }
        assertFailsWith<IllegalStateException> {
            library.delete("pg-215") {
                folder.writeText("blocks rollback")
                error("Room")
            }
        }
        val message = "Deletion pending. Will retry at startup."
        ui.onNodeWithText(message).assertIsDisplayed()
        ui.onNodeWithText("The Call of the Wild").assertHasNoClickAction()
        ui.onNodeWithText("Unable to load").assertDoesNotExist()
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("london wild call")
        val title = "The Call of the Wild"
        ui.waitUntil(10000) { ui.onAllNodesWithText(title, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(title, ignoreCase = true).performClick()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Standard Ebooks").assertDoesNotExist()
        ui.onNodeWithText(message).assertDoesNotExist()
        ui.onNodeWithText("Add to Library").performScrollTo().assertIsDisplayed()
    }

    @Test fun browseEveryChapterAndReturnThroughBookAndLibrary() {
        val books = (ui.activity.application as MorseApplication).library.books.value
        ui.waitUntil(10000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        for (book in books) {
            ui.onNodeWithText("Library").assertIsDisplayed()
            ui.onNodeWithText(book.title).performClick()
            for (chapter in book.chapters) {
                ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(chapter.title))
                ui.onNodeWithText(chapter.title).assertIsDisplayed()
            }
            val last = book.chapters.last()
            ui.onNodeWithText(last.title).performClick()
            ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
            ui.onNodeWithText(last.title).assertIsDisplayed()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText(book.title).assertIsDisplayed()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        }
        ui.onNodeWithText("Library").assertIsDisplayed()
    }
}
