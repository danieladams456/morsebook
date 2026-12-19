package com.github.danieladams456.morsebook.app.catalog

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewModelScope
import com.github.danieladams456.morsebook.app.LibraryBrowser
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.job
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
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    @Test fun packagedIndexFindsTheBundledEditionAcrossAuthorAndTitle() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val matches = openGutenbergIndex(app).search("london wild call")
        val book = matches.single { it.number == 215 }
        assertTrue(app.library.books.value.any { it.id == book.libraryId() })
    }

    private fun waitFor(text: String) = ui.waitUntil(10000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitFor(condition: () -> Boolean) = ui.waitUntil(10000) {
        ui.waitForIdle()
        condition()
    }

    @Test fun oneLoadThroughDetailsAndRecreationUntilBackOrOpen() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val file = temp.newFile()
        GZIPOutputStream(file.outputStream()).bufferedWriter().use { writer ->
            for (number in 200..220) writer.write("$number\tTitle $number\tWriter\tSubject\n")
        }
        val loads = AtomicInteger()
        val cleared = AtomicInteger()
        val ready = CountDownLatch(1)
        val factory = {
            CatalogBrowserModel(app.library, {
                check(Looper.myLooper() != Looper.getMainLooper())
                loads.incrementAndGet()
                check(ready.await(15, TimeUnit.SECONDS))
                ContentSearch.open(file)
            }) { error("Already installed") }.apply { addCloseable { cleared.incrementAndGet() } }
        }
        val scenario = ui.activityRule.scenario
        fun render() {
            scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme { LibraryBrowser(app.library.books.collectAsState().value, app.playback, catalogFactory = factory) }
                }
            }
            ui.waitForIdle()
        }
        render()
        waitFor("Library")
        assertEquals(0, loads.get())
        ui.onNodeWithContentDescription("Find Books").performClick()
        waitFor { loads.get() == 1 }
        ui.onNodeWithText("Search by title or author").performTextInput("Writ")
        ui.mainClock.advanceTimeBy(200)
        ui.onNodeWithText("Search by title or author").performTextInput("er")
        ready.countDown()
        waitFor("Title 200")
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(14)
        ui.onNodeWithText("Title 214").performClick()
        ui.onNodeWithText("Book Details").assertExists()
        scenario.recreate()
        render()
        ui.onNodeWithText("Title 214").assertExists()
        ui.onNodeWithText("Back").performClick()
        ui.onNode(hasSetTextAction()).assert(hasText("Writer"))
        ui.onNodeWithText("Title 214").assertIsDisplayed()
        ui.onNodeWithText("Title 215").performScrollTo().performClick()
        ui.onNodeWithText("Open in Library").assertExists()
        ui.onNodeWithText("Back").performClick()
        assertEquals(1, loads.get())
        assertEquals(0, cleared.get())
        ui.onNodeWithText("Back").performClick()
        waitFor("Library")
        waitFor { cleared.get() == 1 }

        ui.onNodeWithContentDescription("Find Books").performClick()
        waitFor { loads.get() == 2 }
        ui.onNodeWithText("Title 214").assertDoesNotExist()
        ui.onNodeWithText("Search by title or author").performTextInput("215")
        waitFor("Title 215")
        ui.onNodeWithText("Title 215").performClick()
        ui.onNodeWithText("Open in Library").performClick()
        waitFor { cleared.get() == 2 }
        assertEquals(2, loads.get())
    }

    @Test fun exitingCancelsSearchEvenWhenTheIndexIsStillReturningResults() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val index = object : ContentSearch {
            override fun search(query: String, limit: Int): List<CatalogBook> {
                started.countDown()
                check(finish.await(15, TimeUnit.SECONDS))
                return listOf(CatalogBook(11, "Late result", "", ""))
            }
        }
        lateinit var browser: CatalogBrowserModel
        ui.setContent {
            LibraryBrowser(app.library.books.collectAsState().value, app.playback, catalogFactory = {
                CatalogBrowserModel(app.library, { index }) { error("Unexpected download") }
                    .also { browser = it }
            })
        }
        waitFor("Library")
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText("Search by title or author").performTextInput("late")
        waitFor { started.count == 0L }
        val previous = browser
        val scope = previous.viewModelScope.coroutineContext.job
        try {
            ui.onNodeWithText("Back").performClick()
            waitFor("Library")
            waitFor { scope.isCancelled }
            ui.onNodeWithContentDescription("Find Books").performClick()
            ui.waitForIdle()
            assertTrue(browser !== previous)
        } finally {
            finish.countDown()
        }
        waitFor { scope.isCompleted }
        assertTrue(previous.results.isEmpty())
        ui.onNodeWithText("Late result").assertDoesNotExist()
    }

    @Test fun searchInspectRetryAddAndOpenChapter() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).bufferedWriter().use {
            it.write("11\tAlice in Wonderland\tLewis Carroll\tFantasy\n")
        }
        var attempts = 0
        val cleared = AtomicInteger()
        val factory = {
            CatalogBrowserModel(app.library, { ContentSearch.open(index) }) {
                if (++attempts == 1) throw IOException("Offline")
                "Chapter I\n\nDown the rabbit hole."
            }.apply { addCloseable { cleared.incrementAndGet() } }
        }
        ui.setContent {
            MaterialTheme {
                LibraryBrowser(app.library.books.collectAsState().value, app.playback,
                    catalogFactory = factory, deleteBook = app.playback::deleteBook)
            }
        }
        waitFor("Library")
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText("Search by title or author").performTextInput("carroll alice")
        waitFor("Alice in Wonderland")
        ui.onNodeWithText("Alice in Wonderland").performClick()
        ui.onNodeWithText("Fantasy").assertExists()
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Couldn’t add this edition. Check your connection and try again.")
        assertEquals(0, cleared.get())
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Chapter I")
        waitFor { cleared.get() == 1 }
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
