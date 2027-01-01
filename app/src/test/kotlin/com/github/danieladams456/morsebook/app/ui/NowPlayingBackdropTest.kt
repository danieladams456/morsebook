package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.core.graphics.ColorUtils
import com.github.danieladams456.morsebook.app.NOW_PLAYING_COVER_TEST_TAG
import com.github.danieladams456.morsebook.app.NOW_PLAYING_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.NowPlayingScreen
import com.github.danieladams456.morsebook.app.PLAYBACK_STARTING_RING_TEST_TAG
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.ChapterPassage
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import com.github.danieladams456.morsebook.app.playback.WordRange
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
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
class NowPlayingBackdropTest {
    @get:Rule val ui = createComposeRule()

    private fun solidBitmap(color: Int, w: Int = 120, h: Int = 180): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun sampleBook(id: String, title: String, author: String, chapterTitle: String, text: String): Book =
        Book(
            Metadata.newBuilder()
                .setId(id)
                .setTitle(title)
                .addAuthors(author)
                .addChapters(Chapter.newBuilder().setId("01").setTitle(chapterTitle).setTextLengthUtf16(text.length))
                .build(),
        )

    private fun noopControls(state: PlaybackState) = object : PlaybackControls {
        override val state = MutableStateFlow(state)
        override suspend fun preview(chapter: ChapterKey, offset: Int) =
            ChapterPassage(chapter, "Preview prose line.", WordRange(0, 7))
        override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
        override fun requestPlay(chapter: ChapterKey) = Unit
        override fun pause() = Unit
        override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
        override fun seekBy(chapter: ChapterKey, offset: Duration) = Unit
        override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
        override fun setTextMode(mode: PlaybackTextMode) = Unit
    }

    @Test fun backdropGradientMaintainsWcagContrastAcrossAllStopsAndFadesToCanvas() {
        val seeds = listOf(
            Color.White,
            Color.Black,
            Color(0xFFFFFF00),
            Color(0xFF00FFFF),
            Color(0xFFC62828),
            Color(0xFF1565C0),
            Color(0xFF2E7D32),
            Color(0xFFDDA85B),
        )
        val textTokens = listOf(
            MorsebookPalette.OnSurface,
            MorsebookPalette.OnSurfaceVariant,
            MorsebookPalette.MutedText,
            MorsebookPalette.Error,
        )
        for (seed in seeds) {
            val tint = calibrateCoverTint(seed)
            val stops = coverBackdropGradientStops(tint)
            assertEquals(0f, stops.first().first)
            assertEquals(tint, stops.first().second)
            assertEquals(1f, stops.last().first)
            assertEquals(MorsebookPalette.Canvas, stops.last().second)

            for (i in 0 until stops.lastIndex) {
                val (_, c0) = stops[i]
                val (_, c1) = stops[i + 1]
                for (step in 0..4) {
                    val bg = lerp(c0, c1, step / 4f)
                    for (fg in textTokens) {
                        val contrast = ColorUtils.calculateContrast(fg.toArgb(), bg.toArgb())
                        assertTrue(contrast >= 4.5, "Contrast dropped to $contrast on bg=$bg for seed=$seed")
                    }
                }
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h800dp-xxhdpi")
    fun backdropSmoothlyCrossfadesTintAcrossBookChanges() {
        val blueBook = sampleBook("blue", "The Great Gatsby", "F. Scott Fitzgerald", "Chapter III", "Prose")
        val warmBook = sampleBook("warm", "Riders of the Purple Sage", "Zane Grey", "Chapter I", "Prose")
        val blueArt = solidBitmap(AndroidColor.rgb(24, 96, 180))
        val warmArt = solidBitmap(AndroidColor.rgb(176, 32, 40))

        var currentBook by mutableStateOf(blueBook)
        var currentBitmap by mutableStateOf<Bitmap?>(blueArt)

        ui.setContent {
            MorsebookTheme {
                CompositionLocalProvider(LocalCoverTintDispatcher provides Dispatchers.Unconfined) {
                    val tint = rememberCoverTint(currentBook.metadata, currentBitmap)
                    CoverBackdrop(tint = tint, modifier = Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }

        ui.waitForIdle()
        val bluePixels = ui.onNodeWithTag(COVER_BACKDROP_TEST_TAG).captureToImage().toPixelMap()
        val topBlue = bluePixels[bluePixels.width / 2, 16]
        val bottomCanvas = bluePixels[bluePixels.width / 2, bluePixels.height - 16]
        assertTrue(topBlue.blue > topBlue.red, "Expected cool blue wash at top, got $topBlue")
        assertEquals(MorsebookPalette.Canvas, bottomCanvas)

        // Switch books with manual clock to verify smooth intermediate crossfade rather than an instant snap
        ui.mainClock.autoAdvance = false
        Snapshot.withMutableSnapshot {
            currentBook = warmBook
            currentBitmap = warmArt
        }
        // Frame 1: LaunchedEffect updates tint; Frame 2: animateColorAsState dispatches target;
        // Frame 3: animation captures its start timestamp.
        repeat(3) { ui.mainClock.advanceTimeByFrame() }

        ui.mainClock.advanceTimeBy(COVER_BACKDROP_CROSSFADE_MS / 2L)
        val midTop = ui.onNodeWithTag(COVER_BACKDROP_TEST_TAG).captureToImage().toPixelMap().let { it[it.width / 2, 16] }

        ui.mainClock.advanceTimeBy(COVER_BACKDROP_CROSSFADE_MS.toLong() + 100L)
        val finalTop = ui.onNodeWithTag(COVER_BACKDROP_TEST_TAG).captureToImage().toPixelMap().let { it[it.width / 2, 16] }

        assertTrue(finalTop.red > finalTop.blue, "Expected warm wash after crossfade, got $finalTop")
        // Mid-crossfade must sit strictly between the initial cool tint and final warm tint
        assertTrue(midTop.red > topBlue.red && midTop.red < finalTop.red, "Expected mid red between $topBlue and $finalTop, got $midTop")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun layoutPlacesCompactCoverAboveOpenProseAndShowsStartingRingAndCoverScaleSpring() {
        val text = (1..40).joinToString("\n") { "Line $it. There was music from my neighbor's house." }
        val book = sampleBook("gatsby", "The Great Gatsby", "F. Scott Fitzgerald", "Chapter III", text)
        val key = ChapterKey(book.id, "01")
        val brightCover = solidBitmap(AndroidColor.rgb(220, 40, 40), 120, 180)
        var phase by mutableStateOf(Phase.Paused)

        ui.setContent {
            MorsebookTheme {
                val state = PlaybackState(
                    activeChapter = if (phase != Phase.Paused) key else null,
                    lastPlayed = key,
                    phase = phase,
                    passage = ChapterPassage(key, text, WordRange(0, 4)),
                )
                NowPlayingScreen(
                    book = book,
                    chapter = book.chapters.first(),
                    playbackState = state,
                    playback = noopControls(state),
                    anchor = null,
                    onBack = {},
                    coverBitmapOverride = brightCover,
                )
            }
        }

        val screen = ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG)
        screen.assertIsDisplayed()
        assertEquals("Now Playing", screen.fetchSemanticsNode().config[SemanticsProperties.PaneTitle])
        ui.onNodeWithText("Now Playing").assertDoesNotExist()
        ui.onNodeWithContentDescription("Back").assertIsDisplayed()
        ui.onNodeWithText("The Great Gatsby").assertIsDisplayed()
        ui.onNodeWithText("Chapter III").assertIsDisplayed()
        ui.onNodeWithText("F. Scott Fitzgerald").assertIsDisplayed()

        // Compact 2:3 cover (48x72dp) sits strictly above the open reading passage (no cover behind prose)
        val coverNode = ui.onNodeWithTag(NOW_PLAYING_COVER_TEST_TAG)
        coverNode.assertWidthIsEqualTo(CoverArtSize.Compact.width).assertHeightIsEqualTo(CoverArtSize.Compact.height)
        val coverBounds = coverNode.fetchSemanticsNode().boundsInRoot
        val passageBounds = ui.onNodeWithTag("chapter-passage").fetchSemanticsNode().boundsInRoot
        assertTrue(passageBounds.top >= coverBounds.bottom, "Passage ($passageBounds) must sit below cover ($coverBounds)")

        fun brightCoverPixelWidth(): Int {
            val map = ui.onNodeWithTag(NOW_PLAYING_COVER_TEST_TAG).captureToImage().toPixelMap()
            val midY = map.height / 2
            return (0 until map.width).count { x -> map[x, midY].red > 0.6f }
        }

        // Phase.Paused: Play button, no loading ring, paused 0.94x cover scale
        ui.onNodeWithContentDescription("Play").assertIsDisplayed()
        ui.onNodeWithTag(PLAYBACK_STARTING_RING_TEST_TAG).assertDoesNotExist()
        val pausedRedPixels = brightCoverPixelWidth()

        // Phase.Starting: Pause button, subtle circular loading ring visible, cover stays at paused scale
        phase = Phase.Starting
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Pause").assertIsDisplayed()
        ui.onNodeWithTag(PLAYBACK_STARTING_RING_TEST_TAG).assertIsDisplayed()
        val startingRedPixels = brightCoverPixelWidth()
        assertEquals(pausedRedPixels, startingRedPixels)

        // Phase.Playing: Pause button, loading ring gone, cover springs up to 1.0x scale
        phase = Phase.Playing
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Pause").assertIsDisplayed()
        ui.onNodeWithTag(PLAYBACK_STARTING_RING_TEST_TAG).assertDoesNotExist()
        val playingRedPixels = brightCoverPixelWidth()
        assertTrue(
            playingRedPixels > pausedRedPixels,
            "Expected cover to scale up on Playing (paused=$pausedRedPixels, playing=$playingRedPixels)",
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun coverlessBookUsesFallbackTintProviderInBackdrop() {
        val text = "The quick brown fox jumps over the lazy dog."
        val book = sampleBook("pg-no-cover", "The Federalist Papers", "Alexander Hamilton", "No. 1", text)
        val key = ChapterKey(book.id, "01")
        val customSeedTint = calibrateCoverTint(Color(0xFF1B5E20))

        ui.setContent {
            MorsebookTheme {
                CompositionLocalProvider(LocalCoverFallbackTint provides { customSeedTint }) {
                    val state = PlaybackState(
                        lastPlayed = key,
                        phase = Phase.Paused,
                        passage = ChapterPassage(key, text, WordRange(0, 3)),
                    )
                    NowPlayingScreen(
                        book = book,
                        chapter = book.chapters.first(),
                        playbackState = state,
                        playback = noopControls(state),
                        anchor = null,
                        onBack = {},
                        coverBitmapOverride = null,
                    )
                }
            }
        }

        ui.onNodeWithTag(COVER_FALLBACK_TEST_TAG, useUnmergedTree = true).assertIsDisplayed()
        val pixels = ui.onNodeWithTag(COVER_BACKDROP_TEST_TAG).captureToImage().toPixelMap()
        val topPixel = pixels[pixels.width / 2, 16]
        assertTrue(topPixel.green > topPixel.red, "Expected green-leaning fallback wash at top, got $topPixel")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun rememberCoverTintExtractsSynchronouslyInInspectionModeForPreviews() {
        val book = sampleBook("call", "The Call of the Wild", "Jack London", "Chapter I", "Prose")
        val warmArt = solidBitmap(AndroidColor.rgb(122, 74, 42))
        val coolArt = solidBitmap(AndroidColor.rgb(20, 74, 118))
        var warmTint = Color.Unspecified
        var coolTint = Color.Unspecified
        var fallbackTint = Color.Unspecified

        ui.setContent {
            MorsebookTheme(reducedMotion = true) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    warmTint = rememberCoverTint(book.metadata, warmArt)
                    coolTint = rememberCoverTint(book.metadata, coolArt)
                    fallbackTint = rememberCoverTint(book.metadata, null)
                }
            }
        }
        ui.waitForIdle()

        assertTrue(warmTint.red > warmTint.blue, "Expected warm cover tint in inspection mode, got $warmTint")
        assertTrue(coolTint.blue > coolTint.red, "Expected cool cover tint in inspection mode, got $coolTint")
        assertTrue(warmTint != fallbackTint, "Expected warm cover tint to differ from procedural fallback")
        assertTrue(coolTint != fallbackTint, "Expected cool cover tint to differ from procedural fallback")
    }
}
