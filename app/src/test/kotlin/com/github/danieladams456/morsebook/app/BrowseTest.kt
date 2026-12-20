package com.github.danieladams456.morsebook.app

import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.github.danieladams456.morsebook.app.playback.MorseApplication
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
    @Test fun pendingDeletionDoesNotApplyToAnotherEditionOfTheSameWork() {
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
        ui.onNodeWithText("Search by title or author").performTextInput("london wild call")
        val title = "The Call of the Wild"
        ui.waitUntil(10000) { ui.onAllNodesWithText(title, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(title, ignoreCase = true).performClick()
        ui.onNodeWithText(message).assertDoesNotExist()
        ui.onNodeWithText("Standard Ebooks").assertIsDisplayed()
        ui.onNodeWithText("Download unavailable").performScrollTo().assertIsNotEnabled()
        ui.onNodeWithText("Add to Library").assertDoesNotExist()
    }

    @Test fun browseEveryChapterAndReturnThroughBookAndLibrary() {
        val books = (ui.activity.application as MorseApplication).library.books.value
        ui.waitUntil(10000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        for (book in books) {
            ui.onNodeWithText("Library").assertIsDisplayed()
            ui.onNodeWithText(book.title).performClick()
            for (chapter in book.chapters) {
                ui.onNodeWithText(chapter.title).performScrollTo().assertIsDisplayed()
            }
            val last = book.chapters.last()
            ui.onNodeWithText(last.title).performClick()
            ui.onNodeWithText("Now Playing").assertIsDisplayed()
            ui.onNodeWithText(last.title).assertIsDisplayed()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText(book.title).assertIsDisplayed()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        }
        ui.onNodeWithText("Library").assertIsDisplayed()
    }
}
