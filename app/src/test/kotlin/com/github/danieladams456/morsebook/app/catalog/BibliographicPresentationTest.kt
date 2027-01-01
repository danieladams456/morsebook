package com.github.danieladams456.morsebook.app.catalog

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SEARCH_PLACEHOLDER
import com.github.danieladams456.morsebook.app.LibraryBrowser
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.app.playback.formatMediaArtist
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNull
import morsebook.v1.Book as Metadata
import morsebook.v1.CatalogEntry
import morsebook.v1.Chapter
import morsebook.v1.Source
import morsebook.v1.SourceType
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BibliographicPresentationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    @Test fun findBooksDetailsLibraryAndBookScreensShowSubtitlesAndFormattedAuthors() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val federalist = Metadata.newBuilder()
            .setId("pg-1404")
            .setTitle("The Federalist Papers")
            .setSubtitle("A Collection of Essays")
            .addAuthors("Alexander Hamilton")
            .addAuthors("John Jay")
            .addAuthors("James Madison")
            .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG).setExternalId("1404"))
            .build()
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).use { output ->
            CatalogEntry.newBuilder().addEditions(federalist).build().writeDelimitedTo(output)
        }
        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(app.library.books.collectAsState().value, app.playback, catalogFactory = {
                    CatalogBrowserModel(app.coordinator, { ContentSearch.open(index.inputStream()) },
                        GutenbergImporter { "Chapter I\n\nPublius speaks." })
                })
            }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("essays madison")
        ui.waitUntil(10000) { ui.onAllNodesWithText("The Federalist Papers").fetchSemanticsNodes().isNotEmpty() }
        // Find Books condenses 3+ authors.
        ui.onNodeWithText("Alexander Hamilton, John Jay & 1 other").assertIsDisplayed()
        ui.onNodeWithText("The Federalist Papers").performClick()
        // Book Details shows subtitle and full author list.
        ui.onNodeWithText("A Collection of Essays").assertIsDisplayed()
        ui.onNodeWithText("Alexander Hamilton, John Jay & James Madison").assertIsDisplayed()
        ui.onNodeWithText("Add to Library").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Chapter I").fetchSemanticsNodes().isNotEmpty() }
        // Book screen header shows subtitle and full authors.
        ui.onNodeWithText("A Collection of Essays").assertIsDisplayed()
        ui.onNodeWithText("Alexander Hamilton, John Jay & James Madison").assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        // Library row shows condensed authors.
        ui.onNodeWithText("Alexander Hamilton, John Jay & 1 other").assertIsDisplayed()
    }

    @Test fun formatMediaArtistIncludesCompactAuthorsAndHandlesBlankOrColdStart() {
        assertNull(formatMediaArtist(null))
        val untitledAuthor = Book(Metadata.newBuilder().setId("pg-1").setTitle("Anonymous Book")
            .addChapters(Chapter.newBuilder().setId("1").setTitle("Chapter I").setTextLengthUtf16(10)).build())
        assertEquals("Anonymous Book", formatMediaArtist(untitledAuthor))

        val multi = Book(Metadata.newBuilder().setId("pg-1404").setTitle("The Federalist Papers")
            .addAuthors("Alexander Hamilton").addAuthors("John Jay").addAuthors("James Madison").build())
        assertEquals("The Federalist Papers · Alexander Hamilton, John Jay & 1 other", formatMediaArtist(multi))
    }
}
