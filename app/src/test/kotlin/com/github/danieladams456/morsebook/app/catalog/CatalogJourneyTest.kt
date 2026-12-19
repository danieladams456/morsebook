package com.github.danieladams456.morsebook.app.catalog

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.danieladams456.morsebook.app.LibraryBrowser
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.io.IOException
import java.util.zip.GZIPOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatalogJourneyTest {
    @get:Rule val ui = createComposeRule()
    @get:Rule val temp = TemporaryFolder()

    @Test fun packagedIndexFindsTheBundledEditionAcrossAuthorAndTitle() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val matches = app.gutenberg.search("london wild call")
        val book = matches.single { it.number == 215 }
        kotlin.test.assertTrue(app.library.books.value.any { it.id == book.libraryId() })
    }

    @Test fun searchInspectRetryAddAndOpenChapter() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).bufferedWriter().use {
            it.write("11\tAlice in Wonderland\tLewis Carroll\tFantasy\n")
        }
        var attempts = 0
        val browser = CatalogBrowserModel(app.library, ContentSearch.open(index)) {
            if (++attempts == 1) throw IOException("Offline")
            "Chapter I\n\nDown the rabbit hole."
        }
        ui.setContent { MaterialTheme { LibraryBrowser(app.library.books.collectAsState().value, app.playback, catalogBrowser = browser, deleteBook = app.playback::deleteBook) } }
        fun waitFor(text: String) = ui.waitUntil(10000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        waitFor("Library")
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText("Search by title or author").performTextInput("carroll alice")
        waitFor("Alice in Wonderland")
        ui.onNodeWithText("Alice in Wonderland").performClick()
        ui.onNodeWithText("Fantasy").assertExists()
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Couldn’t add this edition. Check your connection and try again.")
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Chapter I")
        ui.onNodeWithText("Chapter I").performClick()
        waitFor("Down the rabbit hole.")
        ui.onNodeWithText("Play").assertExists()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Delete book").performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Chapter I").assertExists()
        ui.onNodeWithText("Delete book").performClick()
        ui.onNodeWithText("Delete").performClick()
        waitFor("Library")
        ui.onNodeWithText("Alice in Wonderland").assertDoesNotExist()
        kotlin.test.assertNull(app.playback.state.value.selected)
    }
}
