package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.github.danieladams456.morsebook.app.CHAPTER_PASSAGE_TEST_TAG
import com.github.danieladams456.morsebook.app.COMPLETED_EMPTY_CARET_TEST_TAG
import com.github.danieladams456.morsebook.app.COMPLETED_EMPTY_PROMPT_TEST_TAG
import com.github.danieladams456.morsebook.app.COMPLETED_EMPTY_PROMPT_TEXT
import com.github.danieladams456.morsebook.app.ChapterTextPane
import com.github.danieladams456.morsebook.app.NOW_PLAYING_COVER_TEST_TAG
import com.github.danieladams456.morsebook.app.NowPlayingHiddenCoverFocus
import com.github.danieladams456.morsebook.app.NowPlayingScreen
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.PlaybackPreferences
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.ChapterPassage
import com.github.danieladams456.morsebook.app.playback.DEFAULT_TEXT_MODE
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import com.github.danieladams456.morsebook.app.playback.WordRange
import com.github.danieladams456.morsebook.app.revealedTextEnd
import java.io.File
import java.io.FileOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import morsebook.v1.Book as Metadata
import morsebook.v1.Chapter
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadingModesTest {
    @get:Rule val ui = createComposeRule()

    private fun sampleBook(text: String): Book = Book(
        Metadata.newBuilder()
            .setId("riders")
            .setTitle("Riders of the Purple Sage")
            .addAuthors("Zane Grey")
            .addChapters(Chapter.newBuilder().setId("03").setTitle("Chapter III. Amber Spring").setTextLengthUtf16(text.length))
            .build(),
    )

    private fun fakeControls(
        stateFlow: MutableStateFlow<PlaybackState>,
        onSeek: (ChapterKey, Int) -> Unit = { _, _ -> },
        onPreview: () -> Unit = {},
    ) = object : PlaybackControls {
        override val state = stateFlow
        private var seekId = 0L
        override suspend fun preview(chapter: ChapterKey, offset: Int): ChapterPassage {
            onPreview()
            return stateFlow.value.passage ?: ChapterPassage(chapter, "Alpha Beta", WordRange(0, 5), null)
        }
        override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
        override fun requestPlay(chapter: ChapterKey) = Unit
        override fun pause() = Unit
        override fun seek(chapter: ChapterKey, sourceOffset: Int): Long {
            onSeek(chapter, sourceOffset)
            return ++seekId
        }
        override fun seekBy(chapter: ChapterKey, offset: Duration) = Unit
        override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
        override fun setTextMode(mode: PlaybackTextMode) {
            stateFlow.value = stateFlow.value.copy(textMode = mode)
        }
    }

    @Test fun defaultReadingTextModeIsFullText() {
        assertEquals(PlaybackTextMode.FullText, DEFAULT_TEXT_MODE)
        assertEquals(PlaybackTextMode.FullText, PlaybackState().textMode)
        assertEquals(PlaybackTextMode.FullText, PlaybackPreferences().textMode)
    }

    @Test fun revealedTextEndAttachesImmediateTrailingPunctuationWithoutLeakingUpcomingText() {
        assertEquals(0, revealedTextEnd("Hello, world!", null))
        assertEquals(0, revealedTextEnd("", WordRange(0, 1)))

        val quoted = "“Stop!” she cried, softly... Wait—next (secret) end."
        fun revealed(word: String): String {
            val start = quoted.indexOf(word)
            val end = revealedTextEnd(quoted, WordRange(start, start + word.length))
            return quoted.substring(0, end)
        }
        assertEquals("“Stop!”", revealed("Stop"))
        assertEquals("“Stop!” she cried,", revealed("cried"))
        assertEquals("“Stop!” she cried, softly...", revealed("softly"))
        // Em-dash is not attached before concealed word "next"
        assertEquals("“Stop!” she cried, softly... Wait", revealed("Wait"))
        // Space before opening parenthesis stops immediately
        assertEquals("“Stop!” she cried, softly... Wait—next", revealed("next"))
        assertEquals("“Stop!” she cried, softly... Wait—next (secret)", revealed("secret"))
        assertEquals(quoted, revealed("end"))

        // Emoji after word is not treated as trailing punctuation
        val emoji = "Alpha😀 Beta"
        assertEquals("Alpha", emoji.substring(0, revealedTextEnd(emoji, WordRange(0, 5))))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun completedModeHandlesEmptyPromptCaretRevealMidWordPauseCompletionAndTapBounds() {
        val text = "Alpha, Beta! Gamma."
        val alpha = WordRange(0, 5)
        val beta = WordRange(7, 11)
        val gamma = WordRange(13, 18)
        val ch = ChapterKey("riders", "03")
        val sought = mutableListOf<Int>()
        val stateFlow = MutableStateFlow(
            PlaybackState(
                lastPlayed = ch,
                phase = Phase.Paused,
                textMode = PlaybackTextMode.CompletedWords,
                passage = ChapterPassage(ch, text, word = alpha, completedWord = null),
            ),
        )
        val controls = fakeControls(stateFlow, onSeek = { _, offset -> sought += offset })

        ui.setContent {
            MorsebookTheme {
                val state by stateFlow.collectAsState()
                Box(Modifier.width(360.dp).height(300.dp)) {
                    ChapterTextPane(ch, state, controls, fillAvailableHeight = true)
                }
            }
        }

        // 1. Paused before first word completes: shows quiet prompt, conceals all words
        ui.onNodeWithTag(COMPLETED_EMPTY_PROMPT_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText(COMPLETED_EMPTY_PROMPT_TEXT).assertIsDisplayed()
        ui.onNodeWithTag(COMPLETED_EMPTY_CARET_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG).assertDoesNotExist()
        assertTrue(sought.isEmpty())

        // 2. Playing before first word finishes: hides prompt, shows gilt listening caret, still conceals Alpha
        stateFlow.value = stateFlow.value.copy(activeChapter = ch, phase = Phase.Playing)
        ui.waitForIdle()
        ui.onNodeWithTag(COMPLETED_EMPTY_PROMPT_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithTag(COMPLETED_EMPTY_CARET_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG).assertDoesNotExist()

        // 3. Alpha finishes & Beta begins transmitting -> reveals "Alpha," and conceals Beta & Gamma
        stateFlow.value = stateFlow.value.copy(
            passage = ChapterPassage(ch, text, word = beta, completedWord = alpha),
        )
        ui.waitForIdle()
        val pane = ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG)
        pane.assertIsDisplayed()
        fun visibleText() = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        assertEquals("Alpha,", visibleText())
        assertFalse("Beta" in visibleText())
        assertFalse("Gamma" in visibleText())

        // Tapping empty concealed area to the right of "Alpha," on the same line MUST NOT seek
        pane.performTouchInput { click(Offset(width * 0.90f, height * 0.50f)) }
        assertTrue(sought.isEmpty(), "Tapping concealed space must not seek, got $sought")

        // Tapping directly on revealed "Alpha" DOES seek
        pane.performTouchInput { click(Offset(12f, height * 0.50f)) }
        assertEquals(1, sought.size)
        assertTrue(sought.single() in 0..alpha.endExclusive)

        // 4. Mid-word pause during Beta: Beta stays concealed ("Alpha," remains revealed)
        stateFlow.value = stateFlow.value.copy(activeChapter = null, phase = Phase.Paused)
        ui.waitForIdle()
        assertEquals("Alpha,", visibleText())

        // 5. Chapter completion: final word Gamma + period revealed cleanly
        stateFlow.value = stateFlow.value.copy(
            activeChapter = null,
            phase = Phase.Paused,
            readChapters = setOf(ch),
            passage = ChapterPassage(ch, text, word = gamma, completedWord = gamma),
        )
        ui.waitForIdle()
        assertEquals("Alpha, Beta! Gamma.", visibleText())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun completedModeManualScrollPreservesPositionWhileNewWordsCompleteAndSyncReturns() {
        val lines = (1..40).map { "Line $it completed." }
        val text = lines.joinToString("\n")
        val ch = ChapterKey("riders", "03")
        fun wordOnLine(index: Int): WordRange {
            val start = text.indexOf(lines[index])
            return WordRange(start, start + lines[index].length - 1) // exclude trailing '.'
        }
        val stateFlow = MutableStateFlow(
            PlaybackState(
                activeChapter = ch,
                lastPlayed = ch,
                phase = Phase.Playing,
                textMode = PlaybackTextMode.CompletedWords,
                passage = ChapterPassage(ch, text, word = wordOnLine(30), completedWord = wordOnLine(29)),
            ),
        )
        val controls = fakeControls(stateFlow)

        ui.setContent {
            MorsebookTheme {
                val state by stateFlow.collectAsState()
                Box(Modifier.width(360.dp).height(220.dp)) {
                    ChapterTextPane(ch, state, controls, fillAvailableHeight = true)
                }
            }
        }

        val pane = ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG)
        fun visibleText() = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        assertTrue("Line 30 completed." in visibleText())
        assertFalse("Line 31" in visibleText())

        // Scroll up into earlier completed lines
        repeat(4) { pane.performTouchInput { swipeDown() } }
        val scrolled = visibleText()
        assertFalse("Line 30 completed." in scrolled)
        val syncNode = ui.onNodeWithText("sync to audio").assertIsDisplayed()
        val paneBounds = pane.fetchSemanticsNode().boundsInRoot
        val syncBounds = syncNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            syncBounds.top >= paneBounds.bottom,
            "sync to audio pill ($syncBounds) must not overlap chapter-passage ($paneBounds)",
        )

        // New word completes while user is manually reading earlier lines -> viewport stays put
        stateFlow.value = stateFlow.value.copy(
            passage = ChapterPassage(ch, text, word = wordOnLine(32), completedWord = wordOnLine(31)),
        )
        ui.waitForIdle()
        assertEquals(scrolled, visibleText())
        ui.onNodeWithText("sync to audio").assertIsDisplayed()

        // Tapping "sync to audio" jumps back to latest completed line (Line 32)
        ui.onNodeWithText("sync to audio").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("sync to audio").assertDoesNotExist()
        assertTrue("Line 32 completed." in visibleText())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun hiddenModeShowsCenteredHeroCoverWithoutReadingSurfaceOrStatusPill() {
        val text = "There was music from my neighbor's house."
        val book = sampleBook(text)
        val ch = ChapterKey(book.id, "03")
        var previewCalls = 0
        val stateFlow = MutableStateFlow(
            PlaybackState(
                lastPlayed = ch,
                phase = Phase.Paused,
                textMode = PlaybackTextMode.Hidden,
            ),
        )
        val controls = fakeControls(stateFlow, onPreview = { previewCalls++ })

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

        // Hidden mode: no reading surface, no "Reading text hidden" pill, no unnecessary preview disk read
        ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithText("Reading text hidden", substring = true, ignoreCase = true).assertDoesNotExist()
        assertEquals(0, previewCalls)

        // Centered Hero cover (160x240) + book/chapter/author
        ui.onNodeWithTag(NOW_PLAYING_COVER_TEST_TAG)
            .assertIsDisplayed()
            .assertWidthIsEqualTo(CoverArtSize.Hero.width)
            .assertHeightIsEqualTo(CoverArtSize.Hero.height)
        ui.onNodeWithText("Riders of the Purple Sage").assertIsDisplayed()
        ui.onNodeWithText("Chapter III. Amber Spring").assertIsDisplayed()
        ui.onNodeWithText("Zane Grey").assertIsDisplayed()

        // Switching to FullText immediately shows compact cover and loads reading prose
        stateFlow.value = stateFlow.value.copy(
            textMode = PlaybackTextMode.FullText,
            passage = ChapterPassage(ch, text, WordRange(0, 5), null),
        )
        ui.waitForIdle()
        ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(NOW_PLAYING_COVER_TEST_TAG)
            .assertWidthIsEqualTo(CoverArtSize.Compact.width)
            .assertHeightIsEqualTo(CoverArtSize.Compact.height)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun fullModeDrawsGiltActiveWordHighlightAndScalesVisibleLinesWithViewportHeight() {
        val text = (1..50).joinToString("\n") { "Line $it of synchronized literary prose." }
        val ch = ChapterKey("riders", "03")
        val state = PlaybackState(
            activeChapter = ch,
            lastPlayed = ch,
            phase = Phase.Playing,
            textMode = PlaybackTextMode.FullText,
            passage = ChapterPassage(ch, text, WordRange(0, 4)),
        )
        val controls = fakeControls(MutableStateFlow(state))
        var paneHeight by mutableStateOf(180.dp)

        ui.setContent {
            MorsebookTheme {
                Box(Modifier.width(360.dp).height(paneHeight)) {
                    ChapterTextPane(ch, state, controls, fillAvailableHeight = true)
                }
            }
        }

        val pane = ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG)
        val shortLines = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text.trimEnd().lines().size

        // Verify gilt highlight (#3D2D16 warm fill + #DDA85B bottom accent) is rendered on line 0
        val pixels = pane.captureToImage().toPixelMap()
        var foundGiltAccent = false
        for (y in 0 until minOf(pixels.height, 96)) {
            for (x in 0 until minOf(pixels.width, 180)) {
                val c = pixels[x, y]
                if (c.red > 0.65f && c.green > 0.45f && c.red > c.blue + 0.25f) {
                    foundGiltAccent = true
                    break
                }
            }
            if (foundGiltAccent) break
        }
        assertTrue(foundGiltAccent, "Expected #DDA85B gilt bottom accent / #F9DFA8 text on active word")

        // Growing viewport height increases visible line count dynamically
        paneHeight = 460.dp
        ui.waitForIdle()
        val tallLines = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text.trimEnd().lines().size
        assertTrue(tallLines > shortLines + 5, "Expected viewport scaling (short=$shortLines, tall=$tallLines)")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun multiLineWrappedWordHighlightRendersAcrossBothLines() {
        val longWord = "pneumonoultramicroscopicsilicovolcanoconiosis"
        val ch = ChapterKey("riders", "03")
        val state = PlaybackState(
            activeChapter = ch,
            lastPlayed = ch,
            phase = Phase.Playing,
            textMode = PlaybackTextMode.FullText,
            passage = ChapterPassage(ch, "$longWord followed by prose.", WordRange(0, longWord.length)),
        )
        val controls = fakeControls(MutableStateFlow(state))
        ui.setContent {
            MorsebookTheme {
                Box(Modifier.width(160.dp).height(160.dp)) {
                    ChapterTextPane(ch, state, controls, fillAvailableHeight = true)
                }
            }
        }
        val pane = ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG)
        val pixels = pane.captureToImage().toPixelMap()
        // At xxhdpi (3px/dp), bodyLarge 24sp lineHeight is ~72px; wrapped long word must span >= 2 lines
        assertTrue(pixels.height >= 140, "Expected long word to wrap across >= 2 lines, height=${pixels.height}px")
        val lineHeightPx = 72
        fun rowHasGilt(yRange: IntRange): Boolean = yRange.any { y ->
            (0 until pixels.width).any { x ->
                val c = pixels[x, y]
                c.red > 0.65f && c.green > 0.45f && c.red > c.blue + 0.25f
            }
        }
        assertTrue(rowHasGilt(0 until lineHeightPx), "Expected gilt highlight on first wrapped line")
        assertTrue(rowHasGilt(lineHeightPx until minOf(pixels.height, lineHeightPx * 2)), "Expected gilt highlight on second wrapped line")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun completedModeResumesAutoScrollAfterManualScrollAndBackSeekShrinksRevealedText() {
        val lines = (1..35).map { "Line $it completed." }
        val text = lines.joinToString("\n")
        val ch = ChapterKey("riders", "03")
        fun wordOnLine(index: Int): WordRange {
            val start = text.indexOf(lines[index])
            return WordRange(start, start + lines[index].length - 1)
        }
        val stateFlow = MutableStateFlow(
            PlaybackState(
                activeChapter = ch,
                lastPlayed = ch,
                phase = Phase.Playing,
                textMode = PlaybackTextMode.CompletedWords,
                passage = ChapterPassage(ch, text, word = wordOnLine(30), completedWord = wordOnLine(29)),
            ),
        )
        val controls = fakeControls(stateFlow)
        val anchor = mutableStateOf<Int?>(null)

        ui.setContent {
            MorsebookTheme {
                val state by stateFlow.collectAsState()
                Box(Modifier.width(360.dp).height(220.dp)) {
                    ChapterTextPane(ch, state, controls, retainedAnchor = anchor, fillAvailableHeight = true)
                }
            }
        }

        val pane = ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG)
        fun visibleText() = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text

        // Scroll up manually in Completed mode
        repeat(4) { pane.performTouchInput { swipeDown() } }
        ui.onNodeWithText("sync to audio").assertIsDisplayed()

        // Simulate Back 15s shrinking revealed text below viewport height (maxOffset == 0)
        stateFlow.value = stateFlow.value.copy(
            passage = ChapterPassage(ch, text, word = wordOnLine(2), completedWord = wordOnLine(1)),
        )
        ui.waitForIdle()
        ui.onNodeWithText("sync to audio").assertDoesNotExist()
        assertEquals(null, anchor.value)

        // Playback continues and completes through line 30 again -> must auto-follow to Line 30
        stateFlow.value = stateFlow.value.copy(
            passage = ChapterPassage(ch, text, word = wordOnLine(30), completedWord = wordOnLine(29)),
        )
        ui.waitForIdle()
        assertTrue(
            "Line 30 completed." in visibleText(),
            "Expected auto-scroll to resume after text shrank below viewport, visible=${visibleText()}",
        )
        ui.onNodeWithText("sync to audio").assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun fullModeManualScrollAnchorDoesNotResurrectInCompletedModeAfterRecreation() {
        val lines = (1..35).map { "Line $it prose." }
        val text = lines.joinToString("\n")
        val ch = ChapterKey("riders", "03")
        fun wordOnLine(index: Int): WordRange {
            val start = text.indexOf(lines[index])
            return WordRange(start, start + lines[index].length - 1)
        }
        val anchor = mutableStateOf<Int?>(text.indexOf("Line 20 prose."))
        val stateFlow = MutableStateFlow(
            PlaybackState(
                activeChapter = ch,
                lastPlayed = ch,
                phase = Phase.Playing,
                textMode = PlaybackTextMode.CompletedWords,
                passage = ChapterPassage(ch, text, word = wordOnLine(2), completedWord = wordOnLine(1)),
            ),
        )
        val controls = fakeControls(stateFlow)

        ui.setContent {
            MorsebookTheme {
                val state by stateFlow.collectAsState()
                Box(Modifier.width(360.dp).height(220.dp)) {
                    ChapterTextPane(ch, state, controls, retainedAnchor = anchor, fillAvailableHeight = true)
                }
            }
        }
        ui.waitForIdle()
        assertEquals(null, anchor.value, "Out-of-range anchor from Full mode should be cleared in Completed mode")

        // Also cleared when Completed mode starts empty (before first word finishes)
        anchor.value = text.indexOf("Line 20 prose.")
        stateFlow.value = stateFlow.value.copy(
            passage = ChapterPassage(ch, text, word = wordOnLine(0), completedWord = null),
        )
        ui.waitForIdle()
        assertEquals(null, anchor.value, "Stale anchor should be cleared on empty Completed state")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun activeWordHighlightPreservesRoundedTopLeftCornerAtLineStart() {
        val text = "Alpha beta gamma delta."
        val ch = ChapterKey("riders", "03")
        val state = PlaybackState(
            activeChapter = ch,
            lastPlayed = ch,
            phase = Phase.Playing,
            textMode = PlaybackTextMode.FullText,
            passage = ChapterPassage(ch, text, WordRange(0, 5)),
        )
        val controls = fakeControls(MutableStateFlow(state))
        ui.setContent {
            MorsebookTheme {
                Box(Modifier.background(MorsebookPalette.Canvas).width(360.dp).height(120.dp)) {
                    ChapterTextPane(ch, state, controls, fillAvailableHeight = true)
                }
            }
        }
        val pixels = ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG).captureToImage().toPixelMap()
        // At xxhdpi (3px/dp): vInset = 1dp = 3px, cornerPx = 4dp = 12px.
        // Pixel (0, 3) sits outside the 4dp rounded top-left corner arc and must show Canvas, not #3D2D16.
        assertEquals(MorsebookPalette.Canvas, pixels[0, 3])
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun switchingFullToHiddenWithRealCoverDoesNotFlashProceduralFallback() {
        val text = "There was music from my neighbor's house."
        val tmpDir = createTempDirectory("cover-switch").toFile()
        val coverFile = File(tmpDir, "cover.img")
        val art = Bitmap.createBitmap(160, 240, Bitmap.Config.ARGB_8888)
        art.eraseColor(AndroidColor.rgb(20, 90, 180))
        FileOutputStream(coverFile).use { art.compress(Bitmap.CompressFormat.PNG, 100, it) }
        art.recycle()

        val book = Book(
            Metadata.newBuilder()
                .setId("gatsby")
                .setTitle("The Great Gatsby")
                .addAuthors("F. Scott Fitzgerald")
                .addChapters(Chapter.newBuilder().setId("03").setTitle("Chapter III").setTextLengthUtf16(text.length))
                .build(),
            coverFile = coverFile,
        )
        val ch = ChapterKey(book.id, "03")
        val stateFlow = MutableStateFlow(
            PlaybackState(
                lastPlayed = ch,
                phase = Phase.Paused,
                textMode = PlaybackTextMode.FullText,
                passage = ChapterPassage(ch, text, WordRange(0, 5), null),
            ),
        )
        val controls = fakeControls(stateFlow)
        val scheduler = TestCoroutineScheduler()
        val cache = CoverBitmapCache(ioDispatcher = StandardTestDispatcher(scheduler))

        try {
            ui.setContent {
                MorsebookTheme {
                    CompositionLocalProvider(LocalCoverBitmaps provides cache) {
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
            // Complete ONLY the Compact cover decode (48x72dp at xxhdpi = 144x216px)
            scheduler.advanceUntilIdle()
            ui.waitForIdle()
            assertNotNull(cache.peekFile(coverFile, 144, 216), "Compact bitmap should be cached")
            assertNull(cache.peekFile(coverFile, 480, 720), "Hero bitmap must not be cached before Hidden mode")
            ui.onNodeWithTag(COVER_THUMBNAIL_TEST_TAG, useUnmergedTree = true).assertIsDisplayed()

            // Switch to Hidden while keeping Hero decode deterministically queued on StandardTestDispatcher
            stateFlow.value = stateFlow.value.copy(textMode = PlaybackTextMode.Hidden)
            ui.waitForIdle()
            assertNull(cache.peekFile(coverFile, 480, 720), "Hero decode must still be pending during intermediate check")
            ui.onNodeWithTag(COVER_FALLBACK_TEST_TAG, useUnmergedTree = true).assertDoesNotExist()
            ui.onNodeWithTag(COVER_THUMBNAIL_TEST_TAG, useUnmergedTree = true).assertIsDisplayed()

            // Release Hero decode and verify final cover stays displayed without fallback
            scheduler.advanceUntilIdle()
            ui.waitForIdle()
            assertNotNull(cache.peekFile(coverFile, 480, 720), "Hero bitmap should finish decoding once released")
            ui.onNodeWithTag(COVER_FALLBACK_TEST_TAG, useUnmergedTree = true).assertDoesNotExist()
            ui.onNodeWithTag(COVER_THUMBNAIL_TEST_TAG, useUnmergedTree = true).assertIsDisplayed()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    fun hiddenModeSizesCoverFromMeasuredTextHeightAndFallsBackToScrollWhenCramped() {
        val longBook = Book(
            Metadata.newBuilder()
                .setId("long-title")
                .setTitle("The Life and Strange Surprizing Adventures of Robinson Crusoe")
                .addAuthors("Daniel Defoe")
                .addChapters(
                    Chapter.newBuilder()
                        .setId("01")
                        .setTitle("Chapter I. Start in Life and My First Unfortunate Voyage to Sea")
                        .setTextLengthUtf16(500),
                )
                .build(),
        )
        var viewportHeight by mutableStateOf(220.dp)

        ui.setContent {
            MorsebookTheme {
                Box(Modifier.width(360.dp).height(viewportHeight).testTag("hidden-focus-box")) {
                    NowPlayingHiddenCoverFocus(
                        book = longBook,
                        chapter = longBook.chapters.first(),
                        coverBitmap = null,
                        coverScale = 1f,
                        modifier = Modifier.width(360.dp).height(viewportHeight),
                    )
                }
            }
        }

        // At 220dp with two-line book + chapter titles and author, cover shrinks to exact remaining height without clipping text
        val boxBounds = ui.onNodeWithTag("hidden-focus-box").fetchSemanticsNode().boundsInRoot
        val coverBounds = ui.onNodeWithTag(NOW_PLAYING_COVER_TEST_TAG).fetchSemanticsNode().boundsInRoot
        val authorBounds = ui.onNodeWithText("Daniel Defoe").fetchSemanticsNode().boundsInRoot
        ui.onNodeWithText(longBook.title).assertIsDisplayed()
        ui.onNodeWithText(longBook.chapters.first().title).assertIsDisplayed()
        ui.onNodeWithText("Daniel Defoe").assertIsDisplayed()
        assertTrue(
            authorBounds.bottom <= boxBounds.bottom + 1f,
            "Author text clipped below 220dp focus viewport: author=$authorBounds vs box=$boxBounds",
        )
        assertTrue(
            coverBounds.height >= 63f * ui.density.density,
            "Expected cover height >= 64dp when space permits, got ${coverBounds.height / ui.density.density}dp",
        )

        // When viewport shrinks below text + 64dp cover minimum, scrollable fallback keeps all text reachable
        viewportHeight = 150.dp
        ui.waitForIdle()
        ui.onNodeWithText("Daniel Defoe").performScrollTo().assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun completedModeMidLineWordCompletionDoesNotRestartSyncAnimation() {
        val lines = (1..25).map { "Line $it alpha beta gamma." }
        val text = lines.joinToString("\n")
        val ch = ChapterKey("riders", "03")
        fun wordRange(lineIndex: Int, word: String): WordRange {
            val lineStart = text.indexOf(lines[lineIndex])
            val start = text.indexOf(word, lineStart)
            return WordRange(start, start + word.length)
        }
        val stateFlow = MutableStateFlow(
            PlaybackState(
                activeChapter = ch,
                lastPlayed = ch,
                phase = Phase.Playing,
                textMode = PlaybackTextMode.CompletedWords,
                passage = ChapterPassage(ch, text, word = wordRange(24, "beta"), completedWord = wordRange(24, "alpha")),
            ),
        )
        val controls = fakeControls(stateFlow)
        ui.setContent {
            MorsebookTheme {
                val state by stateFlow.collectAsState()
                Box(Modifier.width(360.dp).height(220.dp)) {
                    ChapterTextPane(ch, state, controls, fillAvailableHeight = true)
                }
            }
        }
        val pane = ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG)
        repeat(4) { pane.performTouchInput { swipeDown() } }
        ui.onNodeWithText("sync to audio").assertIsDisplayed()

        // Tap sync to audio, then complete two more words on the same last line during the 240ms animation.
        // Without the fix, each layout change cancelled and restarted the 240ms Syncing animation.
        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("sync to audio").performClick()
        ui.mainClock.advanceTimeBy(100L)
        stateFlow.value = stateFlow.value.copy(
            passage = ChapterPassage(ch, text, word = wordRange(24, "gamma"), completedWord = wordRange(24, "beta")),
        )
        ui.mainClock.advanceTimeBy(100L)
        stateFlow.value = stateFlow.value.copy(
            passage = ChapterPassage(ch, text, word = wordRange(24, "gamma"), completedWord = wordRange(24, "gamma")),
        )
        // Only 100ms remaining past the original 240ms duration (total 300ms): must already be settled at Line 25
        ui.mainClock.advanceTimeBy(100L)
        val visible = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        assertTrue(
            "Line 25 alpha beta gamma." in visible,
            "Sync animation should have finished within ~240ms despite mid-line word completions, visible=$visible",
        )
    }
}
