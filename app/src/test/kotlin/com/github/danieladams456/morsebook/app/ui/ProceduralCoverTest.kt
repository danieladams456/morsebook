package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import com.github.danieladams456.morsebook.app.NowPlayingScreen
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.ChapterPassage
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import com.github.danieladams456.morsebook.app.playback.WordRange
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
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
class ProceduralCoverTest {
    @get:Rule val ui = createComposeRule()

    private fun meta(id: String, title: String): Metadata =
        Metadata.newBuilder().setId(id).setTitle(title).build()

    @Test fun monogramStripsLeadingArticlesAndHandlesPunctuationAccentsDigitsAndFallbacks() {
        val expected = listOf(
            "The Federalist Papers" to ('F' to "..-."),
            "The\u00A0Odyssey" to ('O' to "---"),
            "The Call of the Wild" to ('C' to "-.-."),
            "the odyssey" to ('O' to "---"),
            "A Tale of Two Cities" to ('T' to "-"),
            "a room with a view" to ('R' to ".-."),
            "An Inquiry into the Nature of Wealth" to ('I' to ".."),
            "AN ALMANAC" to ('A' to ".-"),
            "“The Great Gatsby”" to ('G' to "--."),
            "'A Study in Scarlet'" to ('S' to "..."),
            "(An Ideal Husband)" to ('I' to ".."),
            "The — Secret Garden" to ('S' to "..."),
            // Do NOT strip prefixes that are part of a word
            "There and Back Again" to ('T' to "-"),
            "Theatre" to ('T' to "-"),
            "Antigone" to ('A' to ".-"),
            "Alice's Adventures in Wonderland" to ('A' to ".-"),
            // Standalone articles keep their own initial when nothing playable follows
            "The" to ('T' to "-"),
            "A" to ('A' to ".-"),
            "An" to ('A' to ".-"),
            "The ???" to ('T' to "-"),
            // Accents, French À, ligatures, digits
            "Émile" to ('E' to "."),
            "Übermensch" to ('U' to "..-"),
            "À la recherche du temps perdu" to ('A' to ".-"),
            "Æsop's Fables" to ('A' to ".-"),
            "Œdipus Rex" to ('O' to "---"),
            "Ðorđe's Journey" to ('D' to "-.."),
            "1984" to ('1' to ".----"),
            "20,000 Leagues Under the Sea" to ('2' to "..---"),
            "The 39 Steps" to ('3' to "...--"),
            "007" to ('0' to "-----"),
        )
        for ((title, pair) in expected) {
            val spec = proceduralCoverSpec("id-$title", title)
            assertEquals(pair.first, spec.initial, "Initial mismatch for '$title'")
            assertEquals(pair.second, spec.morsePattern, "Morse mismatch for '$title'")
        }

        // Non-Latin / punctuation-only / blank titles fall back cleanly without misleading English letters
        for (title in listOf("", "   ", "???", "😀✨", "日本語")) {
            val spec = proceduralCoverSpec("fallback-$title", title)
            assertNull(spec.initial, "Expected null initial for '$title'")
            assertTrue(spec.morsePattern.all { it == '.' || it == '-' } && spec.morsePattern.isNotEmpty())
        }
    }

    @Test fun paletteIsDeterministicCoversDistinctTonesAndMeetsContrastWithGiltAndBackdrop() {
        assertTrue(BookclothPalette.size in 6..8, "Expected 6-8 curated tones, got ${BookclothPalette.size}")

        // Determinism and distribution across sequential book IDs
        val first = proceduralCoverSpec("pg-1404", "The Federalist Papers")
        assertEquals(first, proceduralCoverSpec("pg-1404", "The Federalist Papers"))
        val observedIndices = (1..80).mapTo(mutableSetOf()) { bookclothPaletteIndex("pg-$it") }
        assertEquals(BookclothPalette.size, observedIndices.size, "Expected all bookcloth tones to be reachable")

        // Fallback to title when ID is empty or whitespace-only
        val titleFallbackTone = BookclothPalette[bookclothPaletteIndex("Moby-Dick")]
        assertNotEquals(BookclothPalette[0], titleFallbackTone, "Title fixture should hash away from index 0")
        assertEquals(titleFallbackTone, proceduralCoverSpec("", "Moby-Dick").tone)
        assertEquals(titleFallbackTone, proceduralCoverSpec("   ", "Moby-Dick").tone)

        val giltArgb = MorsebookPalette.Primary.toArgb()
        val textTokens = listOf(
            MorsebookPalette.OnSurface,
            MorsebookPalette.OnSurfaceVariant,
            MorsebookPalette.MutedText,
            MorsebookPalette.Error,
        )
        val calibratedTints = mutableSetOf<Color>()
        for (tone in BookclothPalette) {
            val contrastTop = ColorUtils.calculateContrast(giltArgb, tone.top.toArgb())
            val contrastBottom = ColorUtils.calculateContrast(giltArgb, tone.bottom.toArgb())
            assertTrue(contrastTop >= 4.5, "Gilt contrast on ${tone.name} top was $contrastTop")
            assertTrue(contrastBottom >= 4.5, "Gilt contrast on ${tone.name} bottom was $contrastBottom")

            val backdrop = calibrateCoverTint(tone.seedColor)
            calibratedTints += backdrop
            for (fg in textTokens) {
                val ratio = ColorUtils.calculateContrast(fg.toArgb(), backdrop.toArgb())
                assertTrue(ratio >= 4.5, "Backdrop contrast for ${tone.name} dropped to $ratio")
            }
        }
        assertEquals(BookclothPalette.size, calibratedTints.size, "Every bookcloth tone should yield a distinct backdrop tint")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun proceduralCoversRenderDeterministicallyAtThumbnailAndHeroWithZeroCachePressure() {
        val cache = CoverBitmapCache()
        val fed = meta("pg-1404", "The Federalist Papers")
        val wild = meta("pg-215", "The Call of the Wild")
        val nonLatin = meta("pg-99999", "日本語")

        ui.setContent {
            MorsebookTheme {
                CompositionLocalProvider(LocalCoverBitmaps provides cache) {
                    Column(
                        Modifier.background(MorsebookPalette.Canvas).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            BookCoverArt(fed, bitmap = null, modifier = Modifier.testTag("fed-thumb-1"), size = CoverArtSize.Thumbnail)
                            BookCoverArt(fed, bitmap = null, modifier = Modifier.testTag("fed-thumb-2"), size = CoverArtSize.Thumbnail)
                            BookCoverArt(wild, bitmap = null, modifier = Modifier.testTag("wild-thumb"), size = CoverArtSize.Thumbnail)
                            BookCoverArt(nonLatin, bitmap = null, modifier = Modifier.testTag("nonlatin-thumb"), size = CoverArtSize.Thumbnail)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            BookCoverArt(fed, bitmap = null, modifier = Modifier.testTag("fed-hero"), size = CoverArtSize.Hero)
                            BookCoverArt(wild, bitmap = null, modifier = Modifier.testTag("wild-hero"), size = CoverArtSize.Hero)
                        }
                    }
                }
            }
        }

        // Pure Canvas procedural covers emit zero text semantics (title-less) and zero CoverBitmapCache bytes
        assertEquals(0, ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), true).fetchSemanticsNodes().size)
        assertEquals(0, cache.sizeBytes)

        ui.onNodeWithTag("fed-thumb-1").assertWidthIsEqualTo(32.dp).assertHeightIsEqualTo(48.dp)
        ui.onNodeWithTag("fed-hero").assertWidthIsEqualTo(160.dp).assertHeightIsEqualTo(240.dp)

        // Exact determinism across the interior cover pixels (excluding outer rounded-corner shadow)
        val thumb1 = ui.onNodeWithTag("fed-thumb-1").captureToImage().toPixelMap()
        val thumb2 = ui.onNodeWithTag("fed-thumb-2").captureToImage().toPixelMap()
        assertEquals(thumb1.width, thumb2.width)
        assertEquals(thumb1.height, thumb2.height)
        val cornerMargin = 12
        for (y in cornerMargin until thumb1.height - cornerMargin step 4) {
            for (x in cornerMargin until thumb1.width - cornerMargin step 4) {
                assertEquals(thumb1[x, y], thumb2[x, y], "Pixel mismatch at ($x, $y)")
            }
        }

        // Distinct renders for distinct books & non-uniform gilt detail at both Thumbnail and Hero sizes
        val wildThumb = ui.onNodeWithTag("wild-thumb").captureToImage().toPixelMap()
        var differingPixels = 0
        for (y in cornerMargin until thumb1.height - cornerMargin step 2) {
            for (x in cornerMargin until thumb1.width - cornerMargin step 2) {
                if (thumb1[x, y] != wildThumb[x, y]) differingPixels++
            }
        }
        assertTrue(differingPixels > 0, "Expected distinct rendered pixels for different books")

        fun hasGiltAccentPixelsInBand(tag: String, topFraction: Float, bottomFraction: Float): Boolean {
            val map = ui.onNodeWithTag(tag).captureToImage().toPixelMap()
            val xStart = (map.width * 0.20f).toInt().coerceAtLeast(1)
            val xEnd = (map.width * 0.80f).toInt().coerceAtMost(map.width - 1)
            val yStart = (map.height * topFraction).toInt().coerceAtLeast(1)
            val yEnd = (map.height * bottomFraction).toInt().coerceAtMost(map.height - 1)
            for (y in yStart until yEnd) {
                for (x in xStart until xEnd) {
                    val c = map[x, y]
                    if (c.red > 0.55f && c.green > 0.40f && c.red > c.blue + 0.15f) return true
                }
            }
            return false
        }

        for (tag in listOf("fed-thumb-1", "wild-thumb", "nonlatin-thumb", "fed-hero", "wild-hero")) {
            assertTrue(
                hasGiltAccentPixelsInBand(tag, topFraction = 0.33f, bottomFraction = 0.57f),
                "Expected gilt monogram or fallback emblem in center band for $tag",
            )
            assertTrue(
                hasGiltAccentPixelsInBand(tag, topFraction = 0.68f, bottomFraction = 0.79f),
                "Expected gilt Morse dots/dashes in lower band for $tag",
            )
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun bitmapRendererProducesDeterministicArgb8888CoversForLockScreenUse() {
        val book = meta("pg-1404", "The Federalist Papers")
        val a = renderProceduralCoverBitmap(book, 300, 450, ProceduralCoverTier.Hero)
        val b = renderProceduralCoverBitmap(book, 300, 450, ProceduralCoverTier.Hero)
        try {
            assertEquals(Bitmap.Config.ARGB_8888, a.config)
            assertEquals(300, a.width)
            assertEquals(450, a.height)
            assertTrue(a.sameAs(b), "Expected identical deterministic bitmaps")
        } finally {
            a.recycle()
            b.recycle()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun miniProceduralCoverKeepsFiveDashDigitInsideBorderFrame() {
        val zeroBook = meta("pg-007", "007")
        val bmp = renderProceduralCoverBitmap(zeroBook, 24, 36, ProceduralCoverTier.Compact)
        try {
            // Morse row is centered at y = 0.72 * 36 = 25.92 (rows 24..27).
            // The outer cover edges x=0,1 and x=22,23 are outside the inset=2.4px gilt border
            // and must stay dark bookcloth with zero Morse overflow.
            for (y in 24..27) {
                for (x in listOf(0, 1, 22, 23)) {
                    val pixel = bmp.getPixel(x, y)
                    val r = android.graphics.Color.red(pixel)
                    val g = android.graphics.Color.green(pixel)
                    val b = android.graphics.Color.blue(pixel)
                    assertTrue(
                        r < 120,
                        "Expected bookcloth margin at ($x,$y) on 24x36 '007' cover, got rgb($r,$g,$b)",
                    )
                }
            }
        } finally {
            bmp.recycle()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun coverlessNowPlayingFeedsBookclothSeedDirectlyIntoAtmosphericBackdrop() {
        // Pick an ID that hashes to Oxblood (red-leaning) so we can verify its backdrop hue directly
        val oxbloodId = (1..200).map { "pg-$it" }.first {
            BookclothPalette[bookclothPaletteIndex(it)].name == "Oxblood"
        }
        val text = "When in the Course of human events."
        val book = Book(
            Metadata.newBuilder()
                .setId(oxbloodId)
                .setTitle("The Federalist Papers")
                .addAuthors("Alexander Hamilton")
                .addChapters(Chapter.newBuilder().setId("01").setTitle("No. 1").setTextLengthUtf16(text.length))
                .build(),
        )
        val key = ChapterKey(book.id, "01")
        val state = PlaybackState(
            selected = key,
            phase = Phase.Paused,
            passage = ChapterPassage(key, text, WordRange(0, 4)),
        )
        val noop = object : PlaybackControls {
            override val state = MutableStateFlow(state)
            override suspend fun preview(chapter: ChapterKey, offset: Int) = state.passage!!
            override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
            override fun select(chapter: ChapterKey) = Unit
            override fun requestPlay(chapter: ChapterKey) = Unit
            override fun pause() = Unit
            override fun next(source: ChapterKey) = Unit
            override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
            override fun seekBy(offset: Duration) = Unit
            override fun restart() = Unit
            override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
            override fun setTextMode(mode: PlaybackTextMode) = Unit
        }

        ui.setContent {
            MorsebookTheme {
                NowPlayingScreen(
                    book = book,
                    chapter = book.chapters.first(),
                    playbackState = state,
                    playback = noop,
                    anchor = null,
                    onBack = {},
                    coverBitmapOverride = null,
                )
            }
        }
        ui.waitForIdle()
        val backdrop = ui.onNodeWithTag(COVER_BACKDROP_TEST_TAG).captureToImage().toPixelMap()
        val topPixel = backdrop[backdrop.width / 2, 16]
        assertTrue(
            topPixel.red > topPixel.green && topPixel.red > topPixel.blue,
            "Expected Oxblood red-leaning backdrop wash for $oxbloodId, got $topPixel",
        )
    }
}
