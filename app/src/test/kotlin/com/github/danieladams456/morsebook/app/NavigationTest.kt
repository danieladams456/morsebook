package com.github.danieladams456.morsebook.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.danieladams456.morsebook.app.catalog.BookImporter
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowserModel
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
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import morsebook.v1.CatalogEntry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NavigationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    @Test fun routeBackStackSaverRoundTripsAllRoutesAndHandlesCorruptState() {
        val saver = routeBackStackSaver()
        val scope = SaverScope { true }
        val routes = mutableStateListOf<Route>(
            Route.Library,
            Route.Book("id:with:colons/and spaces"),
            Route.NowPlaying("book:1", "ch:2"),
            Route.Catalog(),
            Route.Catalog(repairId = "pg-11"),
        )
        val saved = assertNotNull(with(saver) { scope.save(routes) })
        val restored = assertNotNull(saver.restore(saved))
        assertEquals(routes.toList(), restored.toList())

        // Corrupt / empty / truncated / non-Library-rooted saved lists safely fall back to Library
        assertEquals(listOf(Route.Library), assertNotNull(saver.restore(emptyList<String>())).toList())
        assertEquals(listOf(Route.Library), assertNotNull(saver.restore(listOf("unknown"))).toList())
        assertEquals(listOf(Route.Library), assertNotNull(saver.restore(listOf("book"))).toList())
        assertEquals(listOf(Route.Library), assertNotNull(saver.restore(listOf("book", "pg-11"))).toList())
        assertEquals(listOf(Route.Library), assertNotNull(saver.restore(listOf("now_playing", "only-book"))).toList())
        assertEquals(listOf(Route.Library), assertNotNull(saver.restore(listOf("repair"))).toList())
        assertEquals(
            listOf(Route.Library),
            assertNotNull(saver.restore(listOf("library", "book", "pg-11", "corrupt"))).toList(),
        )
        assertEquals(
            listOf(Route.Library, Route.Book("pg-11")),
            assertNotNull(saver.restore(listOf("library", "book", "pg-11", "book", "pg-11"))).toList(),
        )
        assertEquals(
            listOf(Route.Library, Route.Book("pg-11")),
            assertNotNull(saver.restore(listOf("library", "book", "pg-11", "library"))).toList(),
        )
        assertEquals(
            listOf(Route.Library, Route.Book("pg-11"), Route.NowPlaying("pg-11", "1")),
            assertNotNull(
                saver.restore(listOf("library", "book", "pg-11", "now_playing", "pg-11", "1", "book", "pg-11")),
            ).toList(),
        )
    }

    @Test fun initialBackStackReflectsSelectedBookAndChapterAvailability() {
        val book = Book("a", "Book", listOf(Chapter("1", "One", 10), Chapter("2", "Two", 10)))
        assertEquals(listOf(Route.Library), initialBackStack(listOf(book), null).toList())
        assertEquals(listOf(Route.Library), initialBackStack(listOf(book), ChapterKey("missing", "1")).toList())
        assertEquals(
            listOf(Route.Library, Route.Book("a")),
            initialBackStack(listOf(book), ChapterKey("a", "removed")).toList(),
        )
        assertEquals(
            listOf(Route.Library, Route.Book("a"), Route.NowPlaying("a", "2")),
            initialBackStack(listOf(book), ChapterKey("a", "2")).toList(),
        )
    }

    @Test fun systemBackNavigatesCatalogDetailsToFindBooksToLibraryAndBlocksWhileAdding() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val index = temp.newFile().also { file ->
            GZIPOutputStream(file.outputStream()).use { out ->
                CatalogEntry.newBuilder().addAllEditions(entry.editions).build().writeDelimitedTo(out)
            }
        }
        val cleared = AtomicInteger()
        val importStarted = CompletableDeferred<Unit>()
        val releaseImport = CompletableDeferred<Unit>()
        val factory = {
            CatalogBrowserModel(
                app.coordinator,
                { ContentSearch.open(index.inputStream()) },
                BookImporter {
                    importStarted.complete(Unit)
                    releaseImport.await()
                    throw IOException("Offline")
                },
            ).apply { addCloseable { cleared.incrementAndGet() } }
        }
        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    books = app.library.books.collectAsStateWithLifecycle().value,
                    playback = app.playback,
                    catalogFactory = factory,
                )
            }
        }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText("Search by title or author").performTextInput("alice")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithText("Book Details").assertIsDisplayed()

        // System Back on Book Details returns to Find Books without clearing CatalogBrowserModel
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Find Books").assertIsDisplayed()
        assertEquals(0, cleared.get())

        // Reopen Book Details and start Add to Library; system Back must be blocked while adding
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithText("Add to Library").performClick()
        ui.waitUntil(10_000) { importStarted.isCompleted }
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Book Details").assertIsDisplayed()
        assertEquals(0, cleared.get())

        // Release import failure -> system Back pops Book Details -> Find Books -> Library & clears ViewModel
        releaseImport.complete(Unit)
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("Couldn’t add this edition. Check your connection and try again.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Find Books").assertIsDisplayed()
        assertEquals(0, cleared.get())

        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(10_000) { cleared.get() == 1 }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun chapterViewportSurvivesRecreationAndClearsWhenPoppingNowPlaying() {
        val chapter = ChapterKey("a", "1")
        val source = (100..160).joinToString("\n") { "Line $it" }
        val book = Book("a", "Book", listOf(Chapter("1", "One", source.length)))
        val state = MutableStateFlow(
            PlaybackState(selected = chapter, passage = ChapterPassage(chapter, source, WordRange(0, 4))),
        )
        val controls = fakeControls(state)
        val scenario = ui.activityRule.scenario
        fun render() {
            scenario.onActivity { activity ->
                activity.setContent {
                    MorsebookTheme { LibraryBrowser(listOf(book), controls) }
                }
            }
            ui.waitForIdle()
        }
        render()

        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        val pane = ui.onNodeWithText("Line ", substring = true)
        pane.performTouchInput { swipeUp() }
        val scrolledLine = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
            .lineSequence().first()
        assertNotEquals("Line 100", scrolledLine)
        ui.onNodeWithText("sync to audio").assertExists()

        // Activity recreation preserves the scoped ChapterViewport anchor
        scenario.recreate()
        render()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("sync to audio").assertExists()
        assertEquals(
            scrolledLine,
            ui.onNodeWithText("Line ", substring = true).fetchSemanticsNode()
                .config[SemanticsProperties.Text].single().text.lineSequence().first(),
        )

        // Popping Now Playing clears the entry-scoped ChapterViewport; reopening starts following audio
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Book").assertIsDisplayed()
        ui.onNodeWithText("One").performClick()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("sync to audio").assertDoesNotExist()
        assertEquals(
            "Line 100",
            ui.onNodeWithText("Line ", substring = true).fetchSemanticsNode()
                .config[SemanticsProperties.Text].single().text.lineSequence().first(),
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun recreationDoesNotLeakManualAnchorWhenBackgroundPlaybackAdvancesChapter() {
        val first = ChapterKey("a", "1")
        val second = ChapterKey("a", "2")
        val source1 = (100..160).joinToString("\n") { "Ch1 Line $it" }
        val source2 = (200..260).joinToString("\n") { "Ch2 Line $it" }
        val book = Book("a", "Book", listOf(Chapter("1", "One", source1.length), Chapter("2", "Two", source2.length)))
        val state = MutableStateFlow(
            PlaybackState(selected = first, passage = ChapterPassage(first, source1, WordRange(0, 3))),
        )
        val controls = fakeControls(state)
        val scenario = ui.activityRule.scenario
        fun render() {
            scenario.onActivity { activity ->
                activity.setContent {
                    MorsebookTheme { LibraryBrowser(listOf(book), controls) }
                }
            }
            ui.waitForIdle()
        }
        render()

        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        val pane = ui.onNodeWithText("Ch1 Line ", substring = true)
        pane.performTouchInput { swipeUp() }
        ui.onNodeWithText("sync to audio").assertExists()

        // Background playback advances to chapter 2 while the activity is being recreated
        scenario.recreate()
        state.value = PlaybackState(selected = second, passage = ChapterPassage(second, source2, WordRange(0, 3)))
        render()

        ui.onNodeWithText("Two").assertIsDisplayed()
        ui.onNodeWithText("sync to audio").assertDoesNotExist()
        assertEquals(
            "Ch2 Line 200",
            ui.onNodeWithText("Ch2 Line ", substring = true).fetchSemanticsNode()
                .config[SemanticsProperties.Text].single().text.lineSequence().first(),
        )
    }

    @Test fun collectAsStateWithLifecycleStopsCollectingWhenActivityStops() {
        val book = Book("a", "Book", listOf(Chapter("1", "One", 10)))
        val state = MutableStateFlow(PlaybackState())
        val controls = fakeControls(state)
        ui.setContent {
            MorsebookTheme { LibraryBrowser(listOf(book), controls) }
        }
        ui.onNodeWithText("Library").assertIsDisplayed()
        assertEquals(1, state.subscriptionCount.value)

        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.waitForIdle()
        assertEquals(0, state.subscriptionCount.value)

        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.waitForIdle()
        assertEquals(1, state.subscriptionCount.value)
    }

    @Test fun rapidDoubleClickDoesNotPushDuplicateRoutesOrDoublePop() {
        val book = Book("a", "Book", listOf(Chapter("1", "One", 10)))
        val state = MutableStateFlow(PlaybackState())
        val controls = fakeControls(state)
        ui.setContent {
            MorsebookTheme { LibraryBrowser(listOf(book), controls) }
        }
        ui.onNodeWithText("Library").assertIsDisplayed()

        // Double-click book before frame advances: must push Route.Book once so one Back returns to Library
        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("Book").performClick()
        ui.onNodeWithText("Book").performClick()
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithText("One").assertIsDisplayed()

        // Double-click chapter before frame advances: must push Route.NowPlaying once
        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("One").performClick()
        ui.onNodeWithText("One").performClick()
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()

        // Double-click Back on Now Playing before frame advances: must pop only Now Playing (stay on Book)
        ui.mainClock.autoAdvance = false
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithText("One").assertIsDisplayed()

        // Single Back from Book returns to Library
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Library").assertIsDisplayed()
    }

    @Test fun rapidMultiTapOnDifferentRowsPushesOnlyFirstTarget() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val emptyIndex = temp.newFile().also { file -> GZIPOutputStream(file.outputStream()).use {} }
        val bookA = Book("a", "Book A", listOf(Chapter("1", "One", 10), Chapter("2", "Two", 10)))
        val bookB = Book("b", "Book B", listOf(Chapter("3", "Three", 10)))
        val state = MutableStateFlow(PlaybackState())
        val controls = fakeControls(state)
        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    listOf(bookA, bookB),
                    controls,
                    catalogFactory = {
                        CatalogBrowserModel(
                            app.coordinator,
                            { ContentSearch.open(emptyIndex.inputStream()) },
                            BookImporter { error("Unexpected download") },
                        )
                    },
                )
            }
        }
        ui.onNodeWithText("Library").assertIsDisplayed()

        // Tapping a book and Find Books in the same frame opens only the book; one Back returns to Library
        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("Book A").performClick()
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithText("Book A").assertIsDisplayed()
        ui.onNodeWithText("One").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Library").assertIsDisplayed()

        // Tapping two different books in the same frame opens only the first; one Back returns to Library
        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("Book A").performClick()
        ui.onNodeWithText("Book B").performClick()
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithText("Book A").assertIsDisplayed()
        ui.onNodeWithText("One").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Library").assertIsDisplayed()

        // Tapping two different chapters in the same frame selects & opens only the first
        ui.onNodeWithText("Book A").performClick()
        ui.onNodeWithText("One").assertIsDisplayed()
        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("One").performClick()
        ui.onNodeWithText("Two").performClick()
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("One").assertIsDisplayed()
        assertEquals(ChapterKey("a", "1"), state.value.selected)

        // Single Back returns directly to Book A, and next Back returns to Library
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Two").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Library").assertIsDisplayed()
    }

    @Test fun systemBackLeavesMissingRepairEditionAndClearsCatalogModel() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val emptyIndex = temp.newFile().also { file ->
            GZIPOutputStream(file.outputStream()).use { /* empty catalog */ }
        }
        val cleared = AtomicInteger()
        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    books = emptyList(),
                    playback = fakeControls(MutableStateFlow(PlaybackState())),
                    catalogFactory = {
                        CatalogBrowserModel(
                            app.coordinator,
                            { ContentSearch.open(emptyIndex.inputStream()) },
                            BookImporter { error("Unexpected download") },
                        ).apply { addCloseable { cleared.incrementAndGet() } }
                    },
                    deleteBook = {},
                    unavailable = mapOf("pg-missing" to "Missing Book"),
                )
            }
        }
        ui.onNodeWithText("Missing Book").performClick()
        ui.onNodeWithText("Repair book").performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("This edition is no longer in the catalog.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(10_000) { cleared.get() == 1 }
    }

    private fun fakeControls(state: MutableStateFlow<PlaybackState>) = object : PlaybackControls {
        override val state = state
        override suspend fun preview(chapter: ChapterKey, offset: Int) =
            ChapterPassage(chapter, "Line 100", WordRange(0, 4))
        override fun select(chapter: ChapterKey) {
            state.value = state.value.copy(selected = chapter)
        }
        override fun requestPlay(chapter: ChapterKey) = Unit
        override fun pause() = Unit
        override fun next(source: ChapterKey) = Unit
        override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
        override fun seekBy(offset: Duration) = Unit
        override fun restart() = Unit
        override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
        override fun setTextMode(mode: PlaybackTextMode) = Unit
        override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
    }
}
