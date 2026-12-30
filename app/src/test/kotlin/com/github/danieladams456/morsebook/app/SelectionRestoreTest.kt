package com.github.danieladams456.morsebook.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertiesAndroid
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.github.danieladams456.morsebook.MorsePcmStream
import com.github.danieladams456.morsebook.StreamOptions
import com.github.danieladams456.morsebook.app.data.*
import com.github.danieladams456.morsebook.app.playback.*
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SelectionRestoreTest {
    @get:Rule val ui = createComposeRule()

    private fun restoredControls(
        history: PlaybackState,
        probe: suspend (ChapterKey, Int) -> ChapterPassage = { chapter, _ -> ChapterPassage(chapter, "A", WordRange(0, 1)) },
        onSeek: (ChapterKey, Int) -> Unit = { _, _ -> error("unexpected seek") },
        onRestart: () -> Unit = { error("unexpected restart") },
        onAdjust: (Int, Int) -> Unit = { _, _ -> error("unexpected edit") },
        onTextMode: (PlaybackTextMode) -> Unit = { error("unexpected text mode") },
        onNext: (PlaybackState, ChapterKey) -> PlaybackState = { _, _ -> error("unexpected next") },
        edit: (PlaybackState, ChapterKey, Boolean) -> PlaybackState = { _, _, _ -> error("unexpected reading edit") }
    ) = object : PlaybackControls {
        override suspend fun preview(chapter: ChapterKey, offset: Int) = probe(chapter, offset)
        override val state = MutableStateFlow(history)
        override fun select(chapter: ChapterKey) = error("unexpected selection")
        override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = onAdjust(wpmDelta, toneDelta)
        override fun setTextMode(mode: PlaybackTextMode) = onTextMode(mode)
        override fun pause() = error("unexpected pause")
        override fun next(source: ChapterKey) { state.value = onNext(state.value, source) }
        override fun restart() = onRestart()
        private var seekId = 0L
        override fun seek(chapter: ChapterKey, sourceOffset: Int): Long {
            onSeek(chapter, sourceOffset)
            return ++seekId
        }
        override fun seekBy(offset: Duration) = error("unexpected seekBy")
        override fun requestPlay(chapter: ChapterKey) = error("unexpected play")
        override fun setRead(chapter: ChapterKey, read: Boolean) {
            state.value = edit(state.value, chapter, read)
        }
    }

    @Test fun startupReadsOnceOnSuccessAndRetriesOnlyOnceOnFailure() {
        val book = Book("a", "Book", listOf(Chapter("1", "One", 2)))
        for (failures in 0..2) {
            var attempts = 0
            val dao = object : ReadingDao() {
                override fun chapters(): List<ChapterReading> {
                    attempts++
                    return listOf(ChapterReading("a", "1", 1))
                }
                override fun lastPlayed(): LastPlayed {
                    if (attempts <= failures) error("read failed")
                    return LastPlayed("a", "1")
                }
                override fun save(row: ChapterReading) = error("unexpected write")
                override fun save(row: LastPlayed) = error("unexpected write")
                override fun deleteBookChapters(book: String) = error("unexpected delete")
                override fun deleteLastPlayed(book: String) = error("unexpected delete")
                override fun deleteChapter(book: String, chapter: String) = error("unexpected delete")
            }
            val state = loadReading(listOf(book), dao) { error("unexpected text read") }.playbackState()
            assertEquals(if (failures == 0) 1 else 2, attempts)
            if (failures == 2) {
                assertEquals(HistoryStatus.Unavailable, state.historyStatus)
                ui.setContent { LibraryBrowser(listOf(book), restoredControls(state)) }
                ui.onNodeWithText("Reading history unavailable").assertIsDisplayed()
                ui.onNodeWithText("Book").performClick()
                ui.onNodeWithText("One").assertIsDisplayed()
            } else {
                val key = ChapterKey("a", "1")
                assertEquals(HistoryStatus.Loaded, state.historyStatus)
                assertEquals(key, state.selected)
                assertEquals(1, state.bookmarks[key])
            }
        }
    }

    @Test fun unplayableBookmarkDoesNotHideOtherProgress() {
        val book = Book("a", "Book", listOf(Chapter("1", "One", 2), Chapter("2", "Two", 8)))
        val history = restoreReading(listOf(book),
            listOf(ChapterReading("a", "1", 20), ChapterReading("a", "2", 3)),
            LastPlayed("a", "2")) { "😀" }.playbackState()
        assertEquals(mapOf(ChapterKey("a", "2") to 3), history.bookmarks)
        assertEquals(ChapterKey("a", "2"), history.selected)
    }

    @Test fun freshRouteOpensLastPlayedChapterPausedWithBothIconsAndReadStatuses() {
        val last = ChapterKey("a", "2")
        val read = ChapterKey("a", "1")
        val book = Book("a", "Book", listOf(Chapter("1", "One", 10), Chapter("2", "Two", 10)))
        val history = restoreReading(listOf(book),
            listOf(ChapterReading("a", "1", null), ChapterReading("a", "2", 300)),
            LastPlayed("a", "2")) { "A  😀 E   " }.playbackState()
        assertEquals(last, history.selected)
        assertEquals(6, history.bookmarks[last])
        assertEquals(setOf(read), history.readChapters)
        val controls = restoredControls(history)
        ui.setContent { LibraryBrowser(listOf(book), controls) }
        ui.onNodeWithText("Two").assertIsDisplayed()
        ui.onNodeWithContentDescription("Play").assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNode(hasText("One") and hasContentDescription("Read")).assertExists()
        ui.onNode(hasText("Two") and hasContentDescription("Last played")).assertExists()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNode(hasText("Book") and hasContentDescription("Last played")).assertExists()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun restoredPreviewAndLiveRangesFollowTheWordStartWithinChapterBounds() {
        val chapter = ChapterKey("a", "1")
        val lines = (0..39).map { "Line $it" }
        val source = lines.joinToString("\n")
        val offset = source.indexOf(lines[14]) + 1
        val history = PlaybackState(selected = chapter, bookmarks = mapOf(chapter to offset))
        var probes = 0
        val controls = restoredControls(history, probe = { key, requested ->
            probes++
            assertEquals(chapter, key)
            assertEquals(offset, requested)
            val word = MorsePcmStream.open(StreamOptions(source, 48000)).seekToWord(requested)
            ChapterPassage(key, source, word?.let { WordRange(it.start, it.endExclusive) })
        })
        ui.setContent { ChapterTextPane(chapter, controls.state.collectAsState().value, controls) }
        fun assertWindow(from: Int) {
            val shown = ui.onNodeWithText("Line ", substring = true)
                .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
            assertEquals(lines.subList(from, from + 15), shown.trimEnd().lines())
        }
        assertWindow(7)
        assertEquals(history, controls.state.value)
        for ((line, first) in listOf(0 to 0, 7 to 0, 8 to 1, 39 to 25)) {
            val start = source.indexOf(lines[line])
            ui.runOnIdle {
                controls.state.value = history.copy(phase = Phase.Playing,
                    passage = ChapterPassage(chapter, source, WordRange(start, minOf(start + 10, source.length))))
            }
            assertWindow(first)
        }
        assertEquals(1, probes)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun manualScrollingAndSyncUseTheLiveViewport() {
        val chapter = ChapterKey("a", "1")
        val nextChapter = ChapterKey("a", "2")
        val lines = (10..69).map { "Line $it" }
        val source = lines.joinToString("\n")
        fun passage(line: Int) = ChapterPassage(chapter, source, source.indexOf(lines[line]).let {
            WordRange(it, it + 4)
        })
        val controls = restoredControls(PlaybackState(selected = chapter, phase = Phase.Playing, passage = passage(0)))
        ui.setContent {
            val state = controls.state.collectAsState().value
            ChapterTextPane(checkNotNull(state.selected), state, controls)
        }
        val pane = ui.onNodeWithText("Line ", substring = true)
        val sync = ui.onNodeWithText("sync to audio")
        fun visible() = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        repeat(5) { pane.performTouchInput { swipeUp() } }
        assertEquals(lines.last(), visible().lineSequence().last())
        pane.performTouchInput { swipeDown() }
        val manual = visible()
        assertNotEquals(lines.last(), manual.lineSequence().last())
        sync.assertIsDisplayed()
        ui.runOnIdle { controls.state.value = controls.state.value.copy(passage = passage(12)) }
        assertEquals(manual, visible())
        ui.mainClock.autoAdvance = false
        sync.performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(128)
        sync.assertDoesNotExist()
        assertNotEquals(manual, visible())
        ui.runOnIdle { controls.state.value = controls.state.value.copy(passage = passage(19)) }
        ui.mainClock.advanceTimeBy(176)
        assertEquals(lines[12], visible().lineSequence().first())
        sync.assertDoesNotExist()
        ui.mainClock.autoAdvance = true
        ui.runOnIdle { controls.state.value = controls.state.value.copy(passage = passage(20)) }
        assertEquals(lines[13], visible().lineSequence().first())
        pane.performTouchInput { swipeUp() }
        sync.assertIsDisplayed()
        ui.runOnIdle {
            controls.state.value = PlaybackState(selected = nextChapter,
                passage = ChapterPassage(nextChapter, "A short chapter", WordRange(0, 1)))
        }
        ui.onNodeWithText("A short chapter").assertIsDisplayed()
        sync.assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun flickContinuesAfterReleaseAndSyncStopsIt() {
        val chapter = ChapterKey("a", "1")
        val source = (0..399).joinToString("\n") { "Line $it" }
        val state = PlaybackState(selected = chapter, phase = Phase.Playing,
            passage = ChapterPassage(chapter, source, WordRange(0, 4)))
        val controls = restoredControls(state)
        ui.setContent { ChapterTextPane(chapter, state, controls) }
        val pane = ui.onNodeWithText("Line ", substring = true)
        fun firstLine() = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
            .substringBefore('\n').removePrefix("Line ").toInt()
        ui.mainClock.autoAdvance = false
        pane.performTouchInput { swipeUp(durationMillis = 100) }
        val atRelease = firstLine()
        ui.mainClock.advanceTimeBy(96)
        assertTrue(firstLine() > atRelease)
        val sync = ui.onNodeWithText("sync to audio")
        sync.performSemanticsAction(SemanticsActions.OnClick)
        ui.mainClock.advanceTimeBy(320)
        assertEquals(0, firstLine())
        sync.assertDoesNotExist()
        ui.mainClock.advanceTimeBy(500)
        assertEquals(0, firstLine())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun resizingManuallyScrolledTextKeepsTheFirstVisibleWord() {
        val chapter = ChapterKey("a", "1")
        val source = (100..999).joinToString(" ") { "word$it" }
        val state = PlaybackState(selected = chapter, phase = Phase.Playing,
            passage = ChapterPassage(chapter, source, WordRange(0, 7)))
        val controls = restoredControls(state)
        val width = mutableStateOf(240.dp)
        ui.setContent {
            Box(Modifier.width(width.value)) { ChapterTextPane(chapter, state, controls) }
        }
        val pane = ui.onNodeWithText("word", substring = true)
        fun visible() = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        repeat(3) { pane.performTouchInput { swipeUp() } }
        val before = visible()
        val anchor = before.substringBefore(' ')
        assertNotEquals("word100", anchor)
        ui.runOnIdle { width.value = 100.dp }
        val after = visible()
        assertTrue(after.length < before.length)
        assertTrue(anchor in after)
        ui.onNodeWithText("sync to audio").assertIsDisplayed()
        ui.runOnIdle { width.value = 240.dp }
        assertTrue(visible().startsWith(anchor))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun recreationPreservesTheManuallyScrolledPassageWithoutPlaybackCommands() {
        val chapter = ChapterKey("a", "1")
        val book = Book("a", "Book", listOf(Chapter("1", "One", 400)))
        val source = (100..150).joinToString("\n") { "Line $it" }
        val controls = restoredControls(PlaybackState(selected = chapter,
            passage = ChapterPassage(chapter, source, WordRange(0, 4))))
        val restoration = StateRestorationTester(ui)
        restoration.setContent { LibraryBrowser(listOf(book), controls) }
        val pane = ui.onNodeWithText("Line ", substring = true)
        pane.performTouchInput { swipeUp() }
        val phrase = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
            .lineSequence().first()
        assertNotEquals("Line 100", phrase)
        ui.onNodeWithText("sync to audio").assertExists()

        restoration.emulateSavedInstanceStateRestore()

        ui.onNodeWithText(phrase, substring = true).assertIsDisplayed()
        ui.onNodeWithText("sync to audio").assertExists()
        ui.onNodeWithContentDescription("Play").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun failedPausedSeekRendersWarningAndHighlightsTheTappedLine() {
        val chapter = ChapterKey("a", "1")
        val source = "FIRST\nTARGET"
        val controller = PlaybackController({ source }, object : AudioDevice {
            override fun acquireFocus() = error("seek must stay paused")
            override fun abandonFocus() = Unit
            override fun open(): PcmOutput = error("seek must stay paused")
        }, object : ReadingWriter {
            override fun started(chapter: ChapterKey, offset: Int) = error("unexpected start")
            override fun checkpoint(chapter: ChapterKey, offset: Int) = error("disk full")
            override fun setRead(chapter: ChapterKey, read: Boolean) = error("unexpected reading edit")
        })
        controller.restore(PlaybackState(selected = chapter, passage = ChapterPassage(chapter, source, WordRange(0, 5))))
        val book = Book("a", "Book", listOf(Chapter("1", "One", source.length)))
        val state = MutableStateFlow(controller.state)
        val controls = object : PlaybackControls by restoredControls(controller.state) {
            override val state = state
            override fun seek(chapter: ChapterKey, sourceOffset: Int): Long {
                controller.seek(chapter, sourceOffset, requestId = 1)
                state.value = controller.state
                return 1
            }
        }
        ui.setContent { MorsebookTheme { LibraryBrowser(listOf(book), controls) } }
        val pane = ui.onNodeWithText(source)
        fun linePixels(line: Int) = pane.captureToImage().toPixelMap().let { image ->
            val y = image.height * (line * 2 + 1) / 4
            (0 until image.width).map { x -> image[x, y] }
        }
        val first = linePixels(0)
        val target = linePixels(1)
        pane.performTouchInput { click(Offset(8f, height * 0.75f)) }
        ui.onNodeWithText("Some reading progress couldn’t be saved.").assertIsDisplayed()
        ui.onNodeWithContentDescription("Play").assertIsDisplayed()
        ui.onNodeWithContentDescription("Pause").assertDoesNotExist()
        assertNotEquals(first, linePixels(0))
        assertNotEquals(target, linePixels(1))
        assertEquals(WordRange(6, 12), state.value.passage?.word)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun playbackControlsAreOperableAtLargeFontScale() {
        val chapter = ChapterKey("a", "1")
        val book = Book("a", "Book", listOf(
            Chapter("1", "Chapter I. A long title that wraps", 20),
            Chapter("2", "Chapter II", 20)
        ))
        val commands = mutableListOf<String>()
        val state = MutableStateFlow(PlaybackState(selected = chapter))
        val controls = object : PlaybackControls by restoredControls(state.value,
            onRestart = { commands += "restart" },
            onAdjust = { speed, tone -> commands += "adjust $speed $tone" },
            onNext = { _, source ->
                commands += "next ${source.chapter}"
                state.value
            }) {
            override val state = state
            override fun requestPlay(chapter: ChapterKey) {
                commands += "play ${chapter.chapter}"
                state.value = state.value.copy(phase = Phase.Playing)
            }
            override fun pause() {
                commands += "pause"
                state.value = state.value.copy(phase = Phase.Paused)
            }
        }
        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(400.dp, 500.dp))
                then DeviceConfigurationOverride.FontScale(1.5f)) {
                LibraryBrowser(listOf(book), controls)
            }
        }
        ui.onNodeWithContentDescription("Play").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Pause").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Restart").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Next").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Increase CW speed").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Increase Tone").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf("play 1", "pause", "restart", "next 1", "adjust 1 0", "adjust 0 10"), commands)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tappingManuallyScrolledTextSeeksAndResumesFollowingWhilePausedOrPlaying() {
        val chapter = ChapterKey("a", "1")
        val lines = (10..29).map { "Line $it" }
        val source = lines.joinToString("\n")
        val firstVisible = source.indexOf(lines[5])
        var target: Pair<ChapterKey, Int>? = null
        val opening = ChapterPassage(chapter, source, WordRange(0, 4))
        val controls = restoredControls(PlaybackState(selected = chapter, passage = opening),
            onSeek = { key, offset -> target = key to offset })
        ui.setContent { ChapterTextPane(chapter, controls.state.collectAsState().value, controls) }
        val pane = ui.onNodeWithText("Line ", substring = true)
        val sync = ui.onNodeWithText("sync to audio")
        for (phase in listOf(Phase.Paused, Phase.Playing)) {
            ui.runOnIdle { controls.state.value = controls.state.value.copy(phase = phase, passage = opening) }
            pane.performTouchInput { swipeUp() }
            sync.assertIsDisplayed()
            assertEquals(null, target)
            pane.performTouchInput { swipeRight() }
            assertEquals(null, target)
            sync.assertIsDisplayed()
            pane.performTouchInput { click(Offset(1f, height / 30f)) }
            assertEquals(chapter to firstVisible, target)
            sync.assertDoesNotExist()
            ui.runOnIdle { target = null }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tappingAWordAnimatesToItsLineWhileTheSeekIsPublished() {
        val chapter = ChapterKey("a", "1")
        val lines = (100..179).map { "Line $it" }
        val source = lines.joinToString("\n")
        val opening = ChapterPassage(chapter, source, WordRange(0, 4))
        var sought = -1
        val controls = restoredControls(PlaybackState(selected = chapter, passage = opening),
            onSeek = { _, offset -> sought = offset })
        ui.setContent { ChapterTextPane(chapter, controls.state.collectAsState().value, controls) }
        val pane = ui.onNodeWithText("Line ", substring = true)
        fun firstLine() = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
            .substringBefore('\n').removePrefix("Line ").toInt()
        repeat(8) { pane.performTouchInput { swipeUp() } }
        val before = firstLine()
        assertEquals(165, before)
        ui.mainClock.autoAdvance = false
        pane.performTouchInput { click(Offset(1f, height / 30f)) }
        ui.mainClock.advanceTimeBy(96)
        assertEquals(source.indexOf("Line 165"), sought)
        assertTrue(firstLine() in 159..164)
        ui.mainClock.advanceTimeBy(512)
        assertEquals(158, firstLine())
        ui.runOnIdle { controls.state.value = controls.state.value.copy(
            completedSeekId = 1, passage = ChapterPassage(chapter, source, WordRange(sought, sought + 4))) }
        ui.mainClock.advanceTimeBy(256)
        assertEquals(158, firstLine())
        // A second seek fails without moving the playback word. Resume following that word.
        pane.performTouchInput { click(Offset(1f, height / 30f)) }
        ui.mainClock.advanceTimeBy(512)
        assertEquals(151, firstLine())
        ui.runOnIdle { controls.state.value = controls.state.value.copy(
            completedSeekId = 2, startupError = StartupError.PlaybackFailed) }
        ui.mainClock.advanceTimeBy(512)
        assertEquals(158, firstLine())
        ui.onNodeWithText("sync to audio").assertDoesNotExist()
    }

    @Test fun latePreviewsCannotReplaceANewSelectionOrItsLiveRange() {
        val one = ChapterKey("a", "1")
        val two = ChapterKey("a", "2")
        val book = Book("a", "Book", listOf(Chapter("1", "One", 8), Chapter("2", "Two", 8)))
        val pending = mutableMapOf<ChapterKey, kotlinx.coroutines.CompletableDeferred<ChapterPassage>>()
        val controls = restoredControls(PlaybackState(selected = one), probe = { key, _ ->
            val result = kotlinx.coroutines.CompletableDeferred<ChapterPassage>()
            pending[key] = result
            result.await()
        }, onNext = { state, _ -> state.copy(selected = two) })
        ui.setContent { LibraryBrowser(listOf(book), controls) }
        ui.onNodeWithText("Next").performClick()
        ui.runOnIdle {
            pending.getValue(one).complete(ChapterPassage(one, "Old chapter", WordRange(0, 4)))
            controls.state.value = PlaybackState(selected = two, phase = Phase.Playing,
                passage = ChapterPassage(two, "Live chapter", WordRange(0, 5)))
        }
        ui.runOnIdle {
            pending.getValue(two).complete(ChapterPassage(two, "Late preview", WordRange(0, 5)))
        }
        ui.onNodeWithText("Live chapter").assertIsDisplayed()
        ui.onNodeWithText("Old chapter").assertDoesNotExist()
        ui.onNodeWithText("Late preview").assertDoesNotExist()
    }

    @Test fun removedLastChapterDoesNotRestoreSelectionOrOrphanedIcon() {
        val book = Book("a", "Book", listOf(Chapter("1", "One", 10)))
        val history = restoreReading(listOf(book), emptyList(), LastPlayed("a", "removed")) { error("unexpected read") }.playbackState()
        assertEquals(null, history.lastPlayed)
        assertEquals(null, history.selected)
        ui.setContent { LibraryBrowser(listOf(book), restoredControls(history)) }
        ui.onNodeWithText("Library").assertIsDisplayed()
        ui.onNodeWithContentDescription("Last played").assertDoesNotExist()
    }

    @Test fun selectedChapterRestartSendsRestartWithoutTogglingPlayback() {
        val chapter = ChapterKey("a", "1")
        val book = Book("a", "Book", listOf(Chapter("1", "One", 10)))
        val history = PlaybackState(selected = chapter, lastPlayed = chapter, bookmarks = mapOf(chapter to 5))
        var restarts = 0
        val controls = restoredControls(history, onRestart = { restarts++ })
        ui.setContent { LibraryBrowser(listOf(book), controls) }

        ui.onNodeWithText("Restart").assertIsEnabled().performClick()
        ui.runOnIdle { assertEquals(1, restarts) }
    }

    @Test fun restartClearsTheRetainedManualViewportAndShowsTheFirstWord() {
        val chapter = ChapterKey("a", "1")
        val source = (10..40).joinToString("\n") { "Line $it" }
        val bookmark = source.indexOf("Line 20")
        val history = PlaybackState(selected = chapter, bookmarks = mapOf(chapter to bookmark))
        val state = MutableStateFlow(history)
        val controls = object : PlaybackControls by restoredControls(history, probe = { key, offset ->
            ChapterPassage(key, source, WordRange(offset, offset + 4))
        }) {
            override val state = state
            override fun restart() { state.value = history.copy(bookmarks = emptyMap()) }
        }
        val viewport = ChapterViewport()
        viewport.anchorFor(chapter).value = source.indexOf("Line 25")
        val book = Book("a", "Book", listOf(Chapter("1", "One", source.length)))
        ui.setContent { LibraryBrowser(listOf(book), controls, viewport) }

        ui.onNodeWithText("Line 10", substring = true).assertDoesNotExist()
        ui.onNodeWithText("sync to audio").assertExists()
        ui.onNodeWithText("Restart").performClick()

        ui.onNodeWithText("Line 10", substring = true).assertIsDisplayed()
        ui.onNodeWithText("sync to audio").assertDoesNotExist()
        ui.runOnIdle { assertEquals(null, viewport.anchorFor(chapter).value) }
    }

    @Test fun nowPlayingFollowsSelectionAndDisablesNextAtTheEnd() {
        val first = ChapterKey("a", "1")
        val last = ChapterKey("a", "2")
        val book = Book("a", "Book", listOf(Chapter("1", "One", 10), Chapter("2", "Two", 10)))
        val controls = restoredControls(PlaybackState(selected = first), onNext = { state, source ->
            assertEquals(first, source)
            state.copy(selected = last)
        })
        ui.setContent { LibraryBrowser(listOf(book), controls) }
        ui.onNodeWithText("Next").assertIsEnabled().performClick()
        ui.onNodeWithText("Two").assertIsDisplayed()
        ui.onNodeWithText("Next").assertIsNotEnabled()
    }

    @Test fun longPressEnablesTheReadingEditForTheCurrentIndicator() {
        val partial = ChapterKey("a", "1")
        val unread = ChapterKey("a", "2")
        val book = Book("a", "Book", listOf(Chapter("1", "One", 10), Chapter("2", "Two", 10)))
        val edits = mutableListOf<Pair<ChapterKey, Boolean>>()
        val controls = restoredControls(PlaybackState(lastPlayed = partial, bookmarks = mapOf(partial to 3))) {
                state, chapter, read ->
            edits += chapter to read
            state.copy(bookmarks = state.bookmarks - chapter,
                readChapters = if (read) state.readChapters + chapter else state.readChapters - chapter)
        }
        ui.setContent { LibraryBrowser(listOf(book), controls) }
        ui.onNodeWithText("Book").performClick()
        val one = ui.onNodeWithText("One")
        val two = ui.onNodeWithText("Two")
        val progress = hasAnyDescendant(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        val readIndicator = hasContentDescription("Read")

        one.assert(progress)
        one.performTouchInput { longClick() }
        ui.onNodeWithText("Mark as unread").assertDoesNotExist()
        ui.onNodeWithText("Mark as read").assertIsDisplayed().performClick()
        one.assert(progress.not()).assert(readIndicator).assert(hasContentDescription("Last played"))

        one.performTouchInput { longClick() }
        ui.onNodeWithText("Mark as read").assertDoesNotExist()
        ui.onNodeWithText("Mark as unread").assertIsDisplayed().performClick()
        one.assert(progress.not()).assert(readIndicator.not()).assert(hasContentDescription("Last played"))

        two.assert(progress.not()).assert(readIndicator.not())
        two.performTouchInput { longClick() }
        ui.onNodeWithText("Mark as read").assertIsDisplayed().performClick()
        two.assert(readIndicator)
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertDoesNotExist()
        assertEquals(listOf(partial to true, partial to false, unread to true), edits)
    }

    @Test fun restoringOpenChapterDoesNotSendPlaybackCommands() {
        val last = ChapterKey("a", "2")
        val commands = mutableListOf<String>()
        val controls = object : PlaybackControls {
            override suspend fun preview(chapter: ChapterKey, offset: Int) = error("unexpected preview")
            override val state = MutableStateFlow(PlaybackState(lastPlayed = last,
                bookmarks = mapOf(last to 7)))
            override fun select(chapter: ChapterKey) { commands += "select ${chapter.chapter}" }
            override fun requestPlay(chapter: ChapterKey) { commands += "play" }
            override fun adjustSettings(wpmDelta: Int, toneDelta: Int) { commands += "adjust $wpmDelta $toneDelta" }
            override fun setTextMode(mode: PlaybackTextMode) { commands += "textMode $mode" }
            override fun pause() { commands += "pause" }
            override fun next(source: ChapterKey) { commands += "next" }
            override fun seek(chapter: ChapterKey, sourceOffset: Int) = error("unexpected seek")
            override fun seekBy(offset: Duration) { commands += "seekBy $offset" }
            override fun restart() { commands += "restart" }
            override fun setRead(chapter: ChapterKey, read: Boolean) { commands += "set read ${chapter.chapter} $read" }
        }
        val book = Book("a", "Book", listOf(Chapter("2", "Two", 20), Chapter("5", "Five", 20)))
        val restoration = StateRestorationTester(ui)
        restoration.setContent { LibraryBrowser(listOf(book), controls) }
        ui.onNodeWithText("Book").performClick()
        val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        ui.onNodeWithText("Two").assert(hasAnyDescendant(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.35f, 0f..1f))))
        ui.onNodeWithText("Five").assert(hasAnyDescendant(progress).not())
        ui.onNodeWithText("Five").performClick()
        assertEquals(listOf("select 5"), commands)
        restoration.emulateSavedInstanceStateRestore()
        ui.onNodeWithText("Five").assertIsDisplayed()
        ui.onNodeWithContentDescription("Play").assertIsDisplayed()
        assertEquals(listOf("select 5"), commands)
        ui.onNodeWithText("CW speed 20 WPM").assertIsDisplayed()
        ui.onNodeWithText("Tone 500 Hz").assertIsDisplayed()
        ui.onNodeWithContentDescription("Increase CW speed").performClick()
        ui.onNodeWithContentDescription("Decrease Tone").performClick()
        assertEquals(listOf("select 5", "adjust 1 0", "adjust 0 -10"), commands)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun chapterPassageExposesResourceIdAndRelativeTapsSeekWithinBounds() {
        val chapter = ChapterKey("a", "1")
        val source = (1..120).joinToString("\n") { "Line $it of the chapter passage." } +
            "\n\nFrom the depths there rose a long drawn rumbling roar. The outlet to Deception Pass closed forever.\n\n"
        val stream = MorsePcmStream.open(StreamOptions(source, 48_000))
        val sought = mutableListOf<Int>()
        val initial = PlaybackState(selected = chapter, phase = Phase.Paused, passage = ChapterPassage(chapter, source, WordRange(0, 4)))
        lateinit var stateFlow: MutableStateFlow<PlaybackState>
        val controls = restoredControls(
            initial,
            onSeek = { key, offset ->
                assertEquals(chapter, key)
                sought += offset
                val word = checkNotNull(stream.wordAt(offset))
                val current = stateFlow.value
                stateFlow.value = current.copy(
                    bookmarks = current.bookmarks + (chapter to word.start),
                    passage = ChapterPassage(chapter, source, WordRange(word.start, word.endExclusive)),
                    completedSeekId = current.completedSeekId + 1,
                )
            },
        )
        stateFlow = controls.state
        ui.setContent {
            val state = controls.state.collectAsState().value
            ChapterTextPane(chapter, state, controls)
        }
        val pane = ui.onNodeWithTag("chapter-passage")
        val node = pane.fetchSemanticsNode()
        assertEquals(true, node.config[SemanticsPropertiesAndroid.TestTagsAsResourceId])

        pane.performTouchInput { swipeUp(durationMillis = 450) }
        ui.onNodeWithText("sync to audio").assertIsDisplayed()
        pane.performTouchInput { click(Offset(width * 0.50f, height * 0.55f)) }
        ui.onNodeWithText("sync to audio").assertDoesNotExist()
        val middleWord = checkNotNull(stream.wordAt(sought.last()))
        val middleVisible = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        assertTrue(source.substring(middleWord.start, middleWord.endExclusive) in middleVisible)

        repeat(10) { pane.performTouchInput { swipeUp() } }
        ui.onNodeWithText("sync to audio").assertIsDisplayed()
        pane.performTouchInput { click(Offset(width * 0.90f, height * 0.95f)) }
        ui.onNodeWithText("sync to audio").assertDoesNotExist()
        val tailWord = checkNotNull(stream.wordAt(sought.last()))
        assertEquals("forever", source.substring(tailWord.start, tailWord.endExclusive))
    }
}
