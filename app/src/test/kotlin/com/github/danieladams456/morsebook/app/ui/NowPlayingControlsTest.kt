package com.github.danieladams456.morsebook.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsPropertiesAndroid
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.github.danieladams456.morsebook.SynthesisOptions
import com.github.danieladams456.morsebook.TONE_HZ_RANGE
import com.github.danieladams456.morsebook.WPM_RANGE
import com.github.danieladams456.morsebook.app.BACK_15_BUTTON_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_PROGRESS_PERCENT_TEST_TAG
import com.github.danieladams456.morsebook.app.CHAPTER_PROGRESS_PERCENT_TEST_TAG
import com.github.danieladams456.morsebook.app.NOW_PLAYING_OVERFLOW_BUTTON_TEST_TAG
import com.github.danieladams456.morsebook.app.NOW_PLAYING_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.NowPlayingScreen
import com.github.danieladams456.morsebook.app.PLAYBACK_SETTINGS_SHEET_TEST_TAG
import com.github.danieladams456.morsebook.app.PlaybackSettingsSheetContent
import com.github.danieladams456.morsebook.app.STEPPER_REPEAT_INITIAL_DELAY_MS
import com.github.danieladams456.morsebook.app.STEPPER_REPEAT_INTERVAL_MS
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.Chapter
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.ChapterPassage
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import com.github.danieladams456.morsebook.app.playback.ScopedStartupError
import com.github.danieladams456.morsebook.app.playback.StartupError
import com.github.danieladams456.morsebook.app.playback.WordRange
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NowPlayingControlsTest {
    @get:Rule val ui = createComposeRule()

    private val book = Book(
        id = "gatsby",
        title = "The Great Gatsby",
        chapters = listOf(
            Chapter("01", "Chapter I", 1000),
            Chapter("02", "Chapter II", 1000),
            Chapter("03", "Chapter III", 2000),
        ),
    )
    private val ch1 = ChapterKey("gatsby", "01")
    private val ch2 = ChapterKey("gatsby", "02")
    private val ch3 = ChapterKey("gatsby", "03")

    private fun testControls(
        stateFlow: MutableStateFlow<PlaybackState>,
        onSeekBy: (Duration) -> Unit = {},
        onSetRead: (ChapterKey, Boolean) -> Unit = { chapter, read ->
            val current = stateFlow.value
            stateFlow.value = current.copy(
                activeChapter = if (current.activeChapter == chapter) null else current.activeChapter,
                phase = if (current.activeChapter == chapter) Phase.Paused else current.phase,
                bookmarks = current.bookmarks - chapter,
                readChapters = if (read) current.readChapters + chapter else current.readChapters - chapter,
                passage = if (current.passage?.chapter == chapter) null else current.passage,
            )
        },
    ) = object : PlaybackControls {
        override val state = stateFlow
        override suspend fun preview(chapter: ChapterKey, offset: Int) =
            ChapterPassage(chapter, "In my younger and more vulnerable years.", WordRange(0, 2))
        override fun setRead(chapter: ChapterKey, read: Boolean) = onSetRead(chapter, read)
        override fun requestPlay(chapter: ChapterKey) {
            stateFlow.value = stateFlow.value.copy(activeChapter = chapter, lastPlayed = chapter, phase = Phase.Playing)
        }
        override fun pause() {
            stateFlow.value = stateFlow.value.copy(activeChapter = null, phase = Phase.Paused)
        }
        override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
        override fun seekBy(chapter: ChapterKey, offset: Duration) = onSeekBy(offset)
        override fun adjustSettings(wpmDelta: Int, toneDelta: Int) {
            val old = stateFlow.value.settings
            stateFlow.value = stateFlow.value.copy(
                settings = SynthesisOptions(
                    wpm = (old.wpm + wpmDelta).coerceIn(WPM_RANGE),
                    toneHz = (old.toneHz + toneDelta).coerceIn(TONE_HZ_RANGE),
                ),
            )
        }
        override fun setTextMode(mode: PlaybackTextMode) {
            stateFlow.value = stateFlow.value.copy(textMode = mode)
        }
    }

    @Test fun transportShowsBack15PlayPauseSettingsProgressMetadataAndRetiresNextAndRestart() {
        val seeks = mutableListOf<Duration>()
        // ch1 read (1000), ch2 unread, ch3 partial at 840/2000 (42%) -> Book = 1840/4000 = 46%
        val stateFlow = MutableStateFlow(
            PlaybackState(
                lastPlayed = ch3,
                phase = Phase.Paused,
                readChapters = setOf(ch1),
                bookmarks = mapOf(ch3 to 840),
                passage = ChapterPassage(ch3, "There was music from my neighbor's house.", WordRange(0, 5)),
                startupError = ScopedStartupError(ch3, StartupError.FocusDenied, id = 1),
                unsavedChapters = setOf(ch3),
            ),
        )
        val controls = testControls(stateFlow, onSeekBy = { seeks += it })

        ui.setContent {
            MorsebookTheme {
                val state by stateFlow.collectAsState()
                NowPlayingScreen(
                    book = book,
                    chapter = book.chapters[2],
                    playbackState = state,
                    playback = controls,
                    anchor = null,
                    onBack = {},
                    coverBitmapOverride = null,
                )
            }
        }

        // Next and Restart retired; no time durations
        ui.onNodeWithText("Next").assertDoesNotExist()
        ui.onNodeWithText("Restart").assertDoesNotExist()

        // Progress metadata: bare chapter % and muted Book %
        ui.onNodeWithTag(CHAPTER_PROGRESS_PERCENT_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("42%").assertIsDisplayed()
        ui.onNodeWithTag(BOOK_PROGRESS_PERCENT_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Book 46%").assertIsDisplayed()

        // Startup errors & unsaved-progress warning remain visible
        ui.onNodeWithText("Audio focus unavailable. Please try again.").assertIsDisplayed()
        ui.onNodeWithText("Some reading progress couldn’t be saved.").assertIsDisplayed()

        // Back 15s invokes seekBy(-15.seconds)
        ui.onNodeWithTag(BACK_15_BUTTON_TEST_TAG).assertIsDisplayed().performClick()
        assertEquals(listOf((-15).seconds), seeks)

        // Play/Pause toggles phase
        ui.onNodeWithContentDescription("Play").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Pause").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Play").assertIsDisplayed()

        // Open Playback settings drawer, adjust WPM, Sidetone, and Reading text mode live
        ui.onNodeWithContentDescription("Playback settings").assertIsDisplayed().performClick()
        ui.onNodeWithTag(PLAYBACK_SETTINGS_SHEET_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Playback settings").assertIsDisplayed()
        ui.onNodeWithText("CW speed").assertIsDisplayed()
        ui.onNodeWithText("Sidetone").assertIsDisplayed()
        ui.onNodeWithText("Reading text").assertIsDisplayed()
        ui.onNodeWithText("Full").assertIsSelected()

        ui.onNodeWithContentDescription("Increase CW speed").performClick()
        ui.onNodeWithContentDescription("Decrease Sidetone").performClick()
        ui.onNodeWithText("Completed").performClick()

        assertEquals(21, stateFlow.value.settings.wpm)
        assertEquals(490, stateFlow.value.settings.toneHz)
        assertEquals(PlaybackTextMode.CompletedWords, stateFlow.value.textMode)
        ui.onNodeWithText("Completed").assertIsSelected()
    }

    @Test fun stepperButtonsAutoRepeatOnPressAndHoldAndRespectBounds() {
        val stateFlow = MutableStateFlow(
            PlaybackState(
                settings = SynthesisOptions(wpm = 20, toneHz = TONE_HZ_RANGE.first),
                textMode = PlaybackTextMode.FullText,
            ),
        )
        val controls = testControls(stateFlow)

        ui.setContent {
            MorsebookTheme {
                val state by stateFlow.collectAsState()
                PlaybackSettingsSheetContent(
                    settings = state.settings,
                    textMode = state.textMode,
                    onAdjustSettings = controls::adjustSettings,
                    onSelectTextMode = controls::setTextMode,
                )
            }
        }

        // At lower bound: Decrease Sidetone is disabled, Increase Sidetone is enabled
        ui.onNodeWithContentDescription("Decrease Sidetone").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Increase Sidetone").assertIsEnabled()

        // Single tap increments WPM by exactly 1
        ui.onNodeWithContentDescription("Increase CW speed").performClick()
        assertEquals(21, stateFlow.value.settings.wpm)

        // Press-and-hold past initial delay auto-repeats multiple steps without double-firing on release
        // (includes Compose's 100 ms TapIndicationDelay inside the scrollable settings column)
        val tapIndicationDelayMs = 100L
        val increaseWpm = ui.onNodeWithContentDescription("Increase CW speed")
        ui.mainClock.autoAdvance = false
        increaseWpm.performTouchInput { down(center) }
        ui.mainClock.advanceTimeBy(tapIndicationDelayMs + STEPPER_REPEAT_INITIAL_DELAY_MS + STEPPER_REPEAT_INTERVAL_MS * 4 + 20L)
        val heldWpm = stateFlow.value.settings.wpm
        assertTrue(heldWpm >= 25, "Expected press-and-hold auto-repeat to advance WPM >= 25, got $heldWpm")
        increaseWpm.performTouchInput { up() }
        ui.mainClock.advanceTimeBy(200L)
        assertEquals(heldWpm, stateFlow.value.settings.wpm, "Release after auto-repeat must not fire an extra step")

        // Press-and-cancel before initial delay triggers zero steps
        val beforeCancel = stateFlow.value.settings.wpm
        increaseWpm.performTouchInput {
            down(center)
            moveBy(Offset(200f, 200f))
            up()
        }
        ui.mainClock.advanceTimeBy(tapIndicationDelayMs + STEPPER_REPEAT_INITIAL_DELAY_MS + 200L)
        assertEquals(beforeCancel, stateFlow.value.settings.wpm)

        // Holding into upper bound stops cleanly at WPM_RANGE.last and disables button
        ui.mainClock.autoAdvance = true
        stateFlow.value = stateFlow.value.copy(settings = SynthesisOptions(WPM_RANGE.last - 2, TONE_HZ_RANGE.last))
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Increase Sidetone").assertIsNotEnabled()
        ui.mainClock.autoAdvance = false
        increaseWpm.performTouchInput { down(center) }
        ui.mainClock.advanceTimeBy(tapIndicationDelayMs + STEPPER_REPEAT_INITIAL_DELAY_MS + STEPPER_REPEAT_INTERVAL_MS * 6)
        assertEquals(WPM_RANGE.last, stateFlow.value.settings.wpm)
        increaseWpm.performTouchInput { up() }
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Increase CW speed").assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    fun settingsSheetRemainsWithinViewportBoundsAtLargeFontScale2x() {
        val stateFlow = MutableStateFlow(
            PlaybackState(
                settings = SynthesisOptions(wpm = 100, toneHz = 1200),
                textMode = PlaybackTextMode.CompletedWords,
            ),
        )
        val controls = testControls(stateFlow)

        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(2.0f)) {
                MorsebookTheme {
                    val state by stateFlow.collectAsState()
                    PlaybackSettingsSheetContent(
                        settings = state.settings,
                        textMode = state.textMode,
                        onAdjustSettings = controls::adjustSettings,
                        onSelectTextMode = controls::setTextMode,
                    )
                }
            }
        }

        val sheetBounds = ui.onNodeWithTag(PLAYBACK_SETTINGS_SHEET_TEST_TAG).fetchSemanticsNode().boundsInRoot
        val decWpmBounds = ui.onNodeWithContentDescription("Decrease CW speed").fetchSemanticsNode().boundsInRoot
        val incWpmBounds = ui.onNodeWithContentDescription("Increase CW speed").fetchSemanticsNode().boundsInRoot
        val incToneBounds = ui.onNodeWithContentDescription("Increase Sidetone").fetchSemanticsNode().boundsInRoot
        val wpmLabelBounds = ui.onNodeWithText("CW speed").fetchSemanticsNode().boundsInRoot
        val hiddenBounds = ui.onNodeWithText("Hidden").fetchSemanticsNode().boundsInRoot
        val minButtonWidthPx = 47f * ui.density.density

        assertTrue(
            decWpmBounds.top >= wpmLabelBounds.bottom - 1f,
            "Expected stacked layout at 2.0x font scale so label doesn't squeeze stepper: label=$wpmLabelBounds dec=$decWpmBounds",
        )
        assertTrue(
            incWpmBounds.width >= minButtonWidthPx && incWpmBounds.right <= sheetBounds.right + 1f,
            "Increase CW speed clipped at 2.0x: $incWpmBounds (minW=$minButtonWidthPx) vs sheet $sheetBounds",
        )
        assertTrue(
            incToneBounds.width >= minButtonWidthPx && incToneBounds.right <= sheetBounds.right + 1f,
            "Increase Sidetone clipped at 2.0x: $incToneBounds (minW=$minButtonWidthPx) vs sheet $sheetBounds",
        )
        assertTrue(
            hiddenBounds.width >= 30f * ui.density.density && hiddenBounds.right <= sheetBounds.right + 1f,
            "Hidden option clipped at 2.0x: $hiddenBounds vs sheet $sheetBounds",
        )
    }

    @Test fun modalBottomSheetExposesTestTagsAsResourceIdsInItsSeparateDialogWindow() {
        val stateFlow = MutableStateFlow(
            PlaybackState(
                lastPlayed = ch1,
                phase = Phase.Paused,
                passage = ChapterPassage(ch1, "Hello world.", WordRange(0, 5)),
            ),
        )
        val controls = testControls(stateFlow)
        ui.setContent {
            MorsebookTheme {
                val state by stateFlow.collectAsState()
                NowPlayingScreen(
                    book = book,
                    chapter = book.chapters.first(),
                    playbackState = state,
                    playback = controls,
                    anchor = null,
                    onBack = {},
                    coverBitmapOverride = null,
                )
            }
        }
        ui.onNodeWithContentDescription("Playback settings").performClick()
        val sheetNode = ui.onNodeWithTag(PLAYBACK_SETTINGS_SHEET_TEST_TAG).fetchSemanticsNode()
        val ancestors = generateSequence(sheetNode) { it.parent }.toList()
        val hasResourceIdFlag = ancestors.any {
            it.config.getOrElse(SemanticsPropertiesAndroid.TestTagsAsResourceId) { false }
        }
        assertTrue(
            hasResourceIdFlag,
            "ModalBottomSheet dialog window must set testTagsAsResourceId=true so Maestro can target id: playback-settings-sheet",
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    fun settingsSheetScrollsToHiddenOptionInShortViewportAt2xFontScale() {
        val stateFlow = MutableStateFlow(
            PlaybackState(
                settings = SynthesisOptions(wpm = 20, toneHz = 500),
                textMode = PlaybackTextMode.FullText,
            ),
        )
        val controls = testControls(stateFlow)

        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(2.0f)) {
                MorsebookTheme {
                    val state by stateFlow.collectAsState()
                    Box(Modifier.width(360.dp).height(260.dp)) {
                        PlaybackSettingsSheetContent(
                            settings = state.settings,
                            textMode = state.textMode,
                            onAdjustSettings = controls::adjustSettings,
                            onSelectTextMode = controls::setTextMode,
                        )
                    }
                }
            }
        }

        ui.onNodeWithText("Hidden").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(PlaybackTextMode.Hidden, stateFlow.value.textMode)
    }

    @Test
    @Config(qualifiers = "w360dp-h400dp-xxhdpi")
    fun transportControlsRemainReachableOnCompactViewportAtLargeFontScale() {
        val seekOffsets = mutableListOf<Duration>()
        val stateFlow = MutableStateFlow(
            PlaybackState(
                lastPlayed = ch1,
                phase = Phase.Paused,
                startupError = ScopedStartupError(ch1, StartupError.PlaybackFailed, id = 1),
                unsavedChapters = setOf(ch1),
                passage = ChapterPassage(ch1, (1..30).joinToString("\n") { "Line $it of prose." }, WordRange(0, 4)),
            ),
        )
        val controls = testControls(stateFlow, onSeekBy = { seekOffsets += it })

        ui.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 400.dp)) then
                    DeviceConfigurationOverride.FontScale(2.0f),
            ) {
                MorsebookTheme {
                    val state by stateFlow.collectAsState()
                    NowPlayingScreen(
                        book = book,
                        chapter = book.chapters.first(),
                        playbackState = state,
                        playback = controls,
                        anchor = null,
                        onBack = {},
                        coverBitmapOverride = null,
                    )
                }
            }
        }

        ui.onNodeWithContentDescription("Back 15 seconds").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf((-15).seconds), seekOffsets)
        ui.onNodeWithContentDescription("Play").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(Phase.Playing, stateFlow.value.phase)
        ui.onNodeWithContentDescription("Playback settings").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithTag(PLAYBACK_SETTINGS_SHEET_TEST_TAG).assertIsDisplayed()
    }

    @Test fun overflowMenuSupportsMarkReadUnreadPartialResetAndStaysOnNowPlaying() {
        val prose = "word ".repeat(120)
        val stateFlow = MutableStateFlow(
            PlaybackState(
                lastPlayed = ch2,
                activeChapter = ch2,
                phase = Phase.Playing,
                bookmarks = mapOf(ch2 to 500),
                passage = ChapterPassage(ch2, prose, WordRange(500, 504)),
            ),
        )
        var backCalls = 0
        val recorded = mutableListOf<Pair<ChapterKey, Boolean>>()
        val controls = testControls(stateFlow) { key, read ->
            recorded += key to read
            val current = stateFlow.value
            stateFlow.value = current.copy(
                activeChapter = if (current.activeChapter == key) null else current.activeChapter,
                phase = if (current.activeChapter == key) Phase.Paused else current.phase,
                bookmarks = current.bookmarks - key,
                readChapters = if (read) current.readChapters + key else current.readChapters - key,
                passage = if (current.passage?.chapter == key) null else current.passage,
            )
        }

        ui.setContent {
            MorsebookTheme {
                val state by stateFlow.collectAsState()
                NowPlayingScreen(
                    book = book,
                    chapter = book.chapters[1],
                    playbackState = state,
                    playback = controls,
                    anchor = null,
                    onBack = { backCalls++ },
                    coverBitmapOverride = null,
                )
            }
        }

        // Partial chapter: overflow exposes both Mark as read and Reset progress.
        ui.onNodeWithText("50%").assertIsDisplayed()
        ui.onNodeWithTag(NOW_PLAYING_OVERFLOW_BUTTON_TEST_TAG).assertIsDisplayed().performClick()
        ui.onNodeWithText("Mark as read").assertIsDisplayed()
        ui.onNodeWithText("Reset progress").assertIsDisplayed().performClick()
        assertEquals(listOf(ch2 to false), recorded)
        assertEquals(0, backCalls)
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("0%").assertIsDisplayed()

        // Unread chapter: overflow exposes Mark as read only; tapping stays on Now Playing at 100%.
        ui.onNodeWithTag(NOW_PLAYING_OVERFLOW_BUTTON_TEST_TAG).performClick()
        ui.onNodeWithText("Reset progress").assertDoesNotExist()
        ui.onNodeWithText("Mark as unread").assertDoesNotExist()
        ui.onNodeWithText("Mark as read").assertIsDisplayed().performClick()
        assertEquals(listOf(ch2 to false, ch2 to true), recorded)
        assertEquals(0, backCalls)
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("100%").assertIsDisplayed()

        // Read chapter: overflow exposes Mark as unread only; tapping reverts cleanly to 0%.
        ui.onNodeWithTag(NOW_PLAYING_OVERFLOW_BUTTON_TEST_TAG).performClick()
        ui.onNodeWithText("Reset progress").assertDoesNotExist()
        ui.onNodeWithText("Mark as read").assertDoesNotExist()
        ui.onNodeWithText("Mark as unread").assertIsDisplayed().performClick()
        assertEquals(listOf(ch2 to false, ch2 to true, ch2 to false), recorded)
        assertEquals(0, backCalls)
        ui.onNodeWithText("0%").assertIsDisplayed()
    }
}
