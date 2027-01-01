package com.github.danieladams456.morsebook.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.danieladams456.morsebook.app.catalog.BookImporter
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowserModel
import com.github.danieladams456.morsebook.app.catalog.fixtureImporter
import com.github.danieladams456.morsebook.app.catalog.standardEntry
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.Chapter
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.ChapterPassage
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import com.github.danieladams456.morsebook.app.playback.ScopedStartupError
import com.github.danieladams456.morsebook.app.playback.StartupError
import com.github.danieladams456.morsebook.app.playback.WordRange
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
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
            Route.NowPlaying("book:1", "ch:2", NowPlayingPresentation.Hierarchical, followActive = false),
            Route.NowPlaying("book:1", "ch:2", NowPlayingPresentation.Expanded, followActive = true),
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
        assertEquals(listOf(Route.Library), assertNotNull(saver.restore(listOf("library", "now_playing", "only-book"))).toList())
        assertEquals(listOf(Route.Library), assertNotNull(saver.restore(listOf("library", "now_playing", "b", "1", "BadMode", "true"))).toList())
        assertEquals(listOf(Route.Library), assertNotNull(saver.restore(listOf("library", "now_playing", "b", "1", "Expanded", "maybe"))).toList())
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
            listOf(
                Route.Library,
                Route.Book("pg-11"),
                Route.NowPlaying("pg-11", "1", NowPlayingPresentation.Hierarchical, followActive = true),
            ),
            assertNotNull(
                saver.restore(
                    listOf(
                        "library", "book", "pg-11",
                        "now_playing", "pg-11", "1", "Hierarchical", "true",
                        "now_playing", "pg-11", "1", "Hierarchical", "false",
                        "book", "pg-11",
                    ),
                ),
            ).toList(),
        )
    }

    @Test fun initialBackStackReflectsLastPlayedBookAndChapterAvailability() {
        val book = Book("a", "Book", listOf(Chapter("1", "One", 10), Chapter("2", "Two", 10)))
        assertEquals(listOf(Route.Library), initialBackStack(listOf(book), null).toList())
        assertEquals(listOf(Route.Library), initialBackStack(listOf(book), ChapterKey("missing", "1")).toList())
        assertEquals(listOf(Route.Library), initialBackStack(listOf(book), ChapterKey("a", "removed")).toList())
        assertEquals(
            listOf(
                Route.Library,
                Route.Book("a"),
                Route.NowPlaying("a", "2", NowPlayingPresentation.Hierarchical, followActive = true),
            ),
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
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("alice")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()

        // System Back on Book Details returns to Find Books without clearing CatalogBrowserModel
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithTag(FIND_BOOKS_SCREEN_TEST_TAG).assertIsDisplayed()
        assertEquals(0, cleared.get())

        // Reopen Book Details and start Add to Library; system Back must be blocked while adding
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithText("Add to Library").performClick()
        ui.waitUntil(10_000) { importStarted.isCompleted }
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()
        assertEquals(0, cleared.get())

        // Release import failure -> system Back pops Book Details -> Find Books -> Library & clears ViewModel
        releaseImport.complete(Unit)
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("Couldn’t add this edition. Check your connection and try again.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithTag(FIND_BOOKS_SCREEN_TEST_TAG).assertIsDisplayed()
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
            PlaybackState(lastPlayed = chapter, passage = ChapterPassage(chapter, source, WordRange(0, 4))),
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
        ui.onNodeWithTag("chapter-row-1").assertIsDisplayed().performClick()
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
            PlaybackState(lastPlayed = first, passage = ChapterPassage(first, source1, WordRange(0, 3))),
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
        state.value = PlaybackState(
            activeChapter = second,
            lastPlayed = second,
            phase = Phase.Playing,
            passage = ChapterPassage(second, source2, WordRange(0, 3)),
        )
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
        assertEquals(null, state.value.lastPlayed)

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

    @Test fun miniPlayerAppearsAcrossBrowseScreensExpandsWithChevronAndPreservesCatalogState() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val index = temp.newFile().also { file ->
            GZIPOutputStream(file.outputStream()).use { out ->
                CatalogEntry.newBuilder().addAllEditions(entry.editions).build().writeDelimitedTo(out)
            }
        }
        val book = Book("a", "Installed Book", listOf(Chapter("1", "Chapter One", 100)))
        val ch1 = ChapterKey("a", "1")
        val state = MutableStateFlow(PlaybackState())
        val commands = mutableListOf<String>()
        val controls = fakeControls(state, onCommand = { commands += it })
        val cleared = AtomicInteger()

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
                        ).apply { addCloseable { cleared.incrementAndGet() } }
                    },
                )
            }
        }

        // Hidden when lastPlayed is null
        ui.onNodeWithText("Library").assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertDoesNotExist()

        // Appears on Library when lastPlayed resolves to installed chapter; no CW settings button
        state.value = PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 40))
        ui.waitForIdle()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_PROGRESS_TEST_TAG).assert(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.4f, 0f..1f)))
        ui.onNodeWithContentDescription("Playback settings").assertDoesNotExist()

        // Back 15s and Play/Pause target lastPlayed
        ui.onNodeWithTag(MINI_PLAYER_BACK_15_TEST_TAG).performClick()
        ui.onNodeWithTag(MINI_PLAYER_PLAY_PAUSE_TEST_TAG).performClick()
        assertEquals(listOf("seekBy 1 -15s", "play 1"), commands)
        state.value = state.value.copy(activeChapter = ch1, phase = Phase.Playing)
        ui.waitForIdle()
        ui.onNodeWithTag(MINI_PLAYER_PLAY_PAUSE_TEST_TAG).performClick()
        assertEquals("pause", commands.last())
        state.value = state.value.copy(activeChapter = null, phase = Phase.Paused)
        ui.waitForIdle()

        // Visible on Book screen
        ui.onNodeWithTag("book-row-a").performClick()
        ui.onNodeWithTag("chapter-row-1").assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").performClick()

        // Visible on Find Books & Book Details; tapping expands Now Playing with chevron and preserves Catalog state
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("alice")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty() }

        // Expand from Find Books -> Now Playing hides Mini Player and shows chevron (not Back arrow)
        ui.onNodeWithTag(MINI_PLAYER_BODY_TEST_TAG).performClick()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithContentDescription("Collapse Now Playing").assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").assertDoesNotExist()
        assertEquals(0, cleared.get())

        // Collapsing via chevron returns to Find Books with query & results intact
        ui.onNodeWithContentDescription("Collapse Now Playing").performClick()
        ui.onNodeWithTag(FIND_BOOKS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Alice").assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()

        // Open Book Details, expand from Mini Player, collapse via system Back -> Book Details intact
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_BODY_TEST_TAG).performClick()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithContentDescription("Collapse Now Playing").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()
        assertEquals(0, cleared.get())
    }

    @Test fun peekingAnotherChapterPausesLeavesLastPlayedUntouchedAndFollowActivePromotesOnPlay() {
        val ch1 = ChapterKey("a", "1")
        val ch2 = ChapterKey("a", "2")
        val ch3 = ChapterKey("a", "3")
        val book = Book(
            "a",
            "Book",
            listOf(Chapter("1", "One", 50), Chapter("2", "Two", 50), Chapter("3", "Three", 50)),
        )
        val commands = mutableListOf<String>()
        val state = MutableStateFlow(
            PlaybackState(
                activeChapter = ch1,
                lastPlayed = ch1,
                phase = Phase.Playing,
                passage = ChapterPassage(ch1, "Chapter one text", WordRange(0, 7)),
            ),
        )
        val controls = fakeControls(state, onCommand = { commands += it })
        val scenario = ui.activityRule.scenario
        fun render() {
            scenario.onActivity { activity ->
                activity.setContent { MorsebookTheme { LibraryBrowser(listOf(book), controls) } }
            }
            ui.waitForIdle()
        }
        render()

        // Cold start opened ch1 -> Back to Book while ch1 keeps playing
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithTag("chapter-row-2").performClick()
        // Peeking ch2 paused ch1 without changing lastPlayed
        assertEquals(listOf("pause"), commands)
        assertEquals(ch1, state.value.lastPlayed)
        state.value = state.value.copy(activeChapter = null, phase = Phase.Paused)
        ui.waitForIdle()
        ui.onNodeWithText("Two").assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").assertIsDisplayed()

        // Background change to lastPlayed does NOT hijack a same-book peek (followActive = false)
        state.value = state.value.copy(lastPlayed = ch3)
        ui.waitForIdle()
        ui.onNodeWithText("Two").assertIsDisplayed()

        // Failed Play on peeked ch2 shows inline error on ch2 only and does NOT leak onto Mini Player
        // or onto Now Playing when reopening lastPlayed ch1 (followActive = true)
        state.value = state.value.copy(
            lastPlayed = ch1,
            startupError = ScopedStartupError(ch2, StartupError.FocusDenied, id = 1),
        )
        ui.waitForIdle()
        ui.onNodeWithText("Audio focus unavailable. Please try again.").assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Audio focus unavailable. Please try again.").assertDoesNotExist()
        ui.onNodeWithTag(MINI_PLAYER_BODY_TEST_TAG).performClick()
        ui.onNodeWithText("One").assertIsDisplayed()
        ui.onNodeWithText("Audio focus unavailable. Please try again.").assertDoesNotExist()
        // Auto-continuation failure from ch1 -> ch2 DOES surface on followActive Now Playing
        state.value = state.value.copy(
            startupError = ScopedStartupError(ch2, StartupError.FocusDenied, id = 2, fromAutoContinue = true),
        )
        ui.waitForIdle()
        ui.onNodeWithText("Audio focus unavailable. Please try again.").assertIsDisplayed()
        ui.onNodeWithContentDescription("Collapse Now Playing").performClick()
        state.value = state.value.copy(startupError = null)
        ui.waitForIdle()

        // Re-peek ch2, press Play -> commits lastPlayed = ch2 -> promotes followActive = true across recreation
        ui.onNodeWithTag("chapter-row-2").performClick()
        ui.onNodeWithContentDescription("Play").performClick()
        state.value = state.value.copy(
            activeChapter = ch2,
            lastPlayed = ch2,
            phase = Phase.Playing,
            startupError = null,
            passage = ChapterPassage(ch2, "Chapter two text", WordRange(0, 7)),
        )
        ui.waitForIdle()

        // Recreate Activity and advance playback in background to ch3 -> Now Playing tracks ch3!
        scenario.recreate()
        state.value = state.value.copy(
            activeChapter = ch3,
            lastPlayed = ch3,
            phase = Phase.Playing,
            passage = ChapterPassage(ch3, "Chapter three text", WordRange(0, 7)),
        )
        render()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Three").assertIsDisplayed()
    }

    @Test fun miniPlayerStartupErrorShowsSnackbarOnlyForNewLastPlayedErrorOnBrowseScreen() {
        val ch1 = ChapterKey("a", "1")
        val ch2 = ChapterKey("a", "2")
        val book = Book("a", "Book", listOf(Chapter("1", "One", 20), Chapter("2", "Two", 20)))
        val state = MutableStateFlow(PlaybackState(lastPlayed = ch1))
        val controls = fakeControls(state)
        ui.setContent { MorsebookTheme { LibraryBrowser(listOf(book), controls) } }

        // Back out to Library (starts on Now Playing -> Back -> Book -> Back -> Library)
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()

        // Non-lastPlayed error must not show Snackbar on browse screen
        state.value = state.value.copy(startupError = ScopedStartupError(ch2, StartupError.FocusDenied, id = 1))
        ui.waitForIdle()
        ui.onNodeWithText("Audio focus unavailable. Please try again.").assertDoesNotExist()

        // New error scoped to lastPlayed DOES show Snackbar above Mini Player
        state.value = state.value.copy(startupError = ScopedStartupError(ch1, StartupError.FocusDenied, id = 2))
        ui.waitForIdle()
        ui.onNodeWithText("Audio focus unavailable. Please try again.").assertIsDisplayed()
    }

    @Test fun expandingMiniPlayerDuringActiveDownloadWaitsForCollapseBeforeRedirectingToBook() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val index = temp.newFile().also { file ->
            GZIPOutputStream(file.outputStream()).use { out ->
                CatalogEntry.newBuilder().addAllEditions(entry.editions).build().writeDelimitedTo(out)
            }
        }
        val existing = Book("existing", "Existing Book", listOf(Chapter("1", "First Chapter", 20)))
        val booksFlow = MutableStateFlow(listOf(existing))
        val state = MutableStateFlow(PlaybackState(lastPlayed = ChapterKey("existing", "1")))
        val importStarted = CompletableDeferred<Unit>()
        val releaseImport = CompletableDeferred<Unit>()

        ui.setContent {
            MorsebookTheme {
                val installed by app.library.books.collectAsStateWithLifecycle()
                val combined = booksFlow.collectAsStateWithLifecycle().value + installed
                LibraryBrowser(
                    books = combined,
                    playback = fakeControls(state),
                    catalogFactory = {
                        CatalogBrowserModel(
                            app.coordinator,
                            { ContentSearch.open(index.inputStream()) },
                            BookImporter { book ->
                                importStarted.complete(Unit)
                                releaseImport.await()
                                fixtureImporter().importBook(book)
                            },
                        )
                    },
                )
            }
        }

        // Start on cold-start NowPlaying -> Back -> Book -> Back -> Library -> Find Books -> Book Details
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("alice")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()

        // Start Add to Library and expand Now Playing from Mini Player while model.adding == true
        ui.onNodeWithText("Add to Library").performClick()
        ui.waitUntil(10_000) { importStarted.isCompleted }
        ui.onNodeWithTag(MINI_PLAYER_BODY_TEST_TAG).performClick()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()

        // Finish download while still in Expanded Now Playing: must NOT yank user out of Now Playing
        releaseImport.complete(Unit)
        ui.waitUntil(10_000) { app.library.books.value.any { it.id == entry.id } }
        ui.waitForIdle()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()

        // Pop Expanded Now Playing with manual clock: wait until slide-down completes before redirecting to Book
        ui.mainClock.autoAdvance = false
        ui.onNodeWithContentDescription("Collapse Now Playing").performClick()
        ui.mainClock.advanceTimeBy(100L)
        // Mid-transition: Now Playing is still sliding out, not redirected to installed Book's chapters yet
        assertTrue(ui.onAllNodesWithText("Two").fetchSemanticsNodes().isEmpty())

        ui.mainClock.autoAdvance = true
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Two").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Two").assertIsDisplayed()
        // Back from newly added Book goes directly to Library (stack was rewritten to [Library, Book(id)])
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Library").assertIsDisplayed()
    }

    @Test fun deletingActiveBookHidesMiniPlayerAndPrunesRoutesToLibrary() {
        val ch1 = ChapterKey("a", "1")
        val bookA = Book("a", "Book A", listOf(Chapter("1", "One", 20)))
        val bookB = Book("b", "Book B", listOf(Chapter("1", "Alpha", 20)))
        val booksState = mutableStateOf(listOf(bookA, bookB))
        val playbackState = MutableStateFlow(PlaybackState(lastPlayed = ch1))
        val controls = fakeControls(playbackState)

        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(books = booksState.value, playback = controls)
            }
        }
        // Cold start starts on NowPlaying(a, 1) with [Library, Book(a), NowPlaying(a, 1)]
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()

        // Simulate active book deletion clearing lastPlayed and removing bookA
        ui.runOnIdle {
            playbackState.value = playbackState.value.copy(lastPlayed = null, activeChapter = null)
            booksState.value = listOf(bookB)
        }
        ui.onNodeWithText("Library").assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithText("Book B").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    fun libraryAndBookScrollLastItemCleanlyAboveMiniPlayer() {
        val books = (1..20).map { i ->
            Book(
                "b$i",
                "Book Number %02d".format(i),
                (1..20).map { c -> Chapter("c$c", "Chapter $c", 100) },
            )
        }
        val lastPlayed = ChapterKey("b1", "c1")
        val state = MutableStateFlow(PlaybackState(lastPlayed = lastPlayed, bookmarks = mapOf(lastPlayed to 25)))
        val controls = fakeControls(state)
        ui.setContent { MorsebookTheme { LibraryBrowser(books, controls) } }

        // Cold start opens Now Playing -> pop to Book(b1), then Library
        ui.onNodeWithContentDescription("Back").performClick()
        // Scroll Book(b1) all the way to the bottom and verify final chapter clears Mini Player
        val bookList = ui.onNode(androidx.compose.ui.test.hasScrollToIndexAction())
        bookList.performScrollToIndex(20)
        repeat(3) { bookList.performTouchInput { swipeUp() } }
        ui.waitForIdle()
        val lastChapterBounds = ui.onNodeWithTag("chapter-row-c20").fetchSemanticsNode().boundsInRoot
        val miniPlayerOnBook = ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(
            lastChapterBounds.bottom <= miniPlayerOnBook.top + 1f,
            "Last chapter ($lastChapterBounds) overlapped Mini Player ($miniPlayerOnBook)",
        )

        // Back to Library, scroll all the way to the bottom, verify final book clears Mini Player
        ui.onNodeWithContentDescription("Back").performClick()
        val libraryList = ui.onNode(androidx.compose.ui.test.hasScrollToIndexAction())
        libraryList.performScrollToIndex(19)
        repeat(3) { libraryList.performTouchInput { swipeUp() } }
        ui.waitForIdle()
        val lastBookBounds = ui.onNodeWithTag("book-row-b20").fetchSemanticsNode().boundsInRoot
        val miniPlayerOnLibrary = ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(
            lastBookBounds.bottom <= miniPlayerOnLibrary.top + 1f,
            "Last book ($lastBookBounds) overlapped Mini Player ($miniPlayerOnLibrary)",
        )
    }

    private fun fakeControls(
        state: MutableStateFlow<PlaybackState>,
        onCommand: (String) -> Unit = {},
    ) = object : PlaybackControls {
        override val state = state
        override suspend fun preview(chapter: ChapterKey, offset: Int) =
            ChapterPassage(chapter, "Line 100", WordRange(0, 4))
        override fun requestPlay(chapter: ChapterKey) { onCommand("play ${chapter.chapter}") }
        override fun pause() { onCommand("pause") }
        override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
        override fun seekBy(chapter: ChapterKey, offset: Duration) { onCommand("seekBy ${chapter.chapter} $offset") }
        override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
        override fun setTextMode(mode: PlaybackTextMode) = Unit
        override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
    }
}
