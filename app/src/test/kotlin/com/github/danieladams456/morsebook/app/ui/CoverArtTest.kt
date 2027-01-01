package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.github.danieladams456.morsebook.app.data.Book
import com.google.protobuf.ByteString
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import morsebook.v1.Book as Metadata
import morsebook.v1.CoverArt
import morsebook.v1.Source
import morsebook.v1.SourceType
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoverArtTest {
    @get:Rule val ui = createComposeRule()
    @get:Rule val temp = TemporaryFolder()

    private fun solid(w: Int, h: Int, color: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun png(w: Int, h: Int, color: Int): ByteArray = solid(w, h, color).let { bmp ->
        try { ByteArrayOutputStream().also { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray() } finally { bmp.recycle() }
    }

    private fun meta(id: String, type: SourceType, ext: String, thumb: ByteArray? = null): Metadata =
        Metadata.newBuilder().setId(id).setTitle(id)
            .setSource(Source.newBuilder().setType(type).setExternalId(ext))
            .apply { if (thumb != null) setCoverArt(CoverArt.newBuilder().setThumbnailWebp(ByteString.copyFrom(thumb))) }
            .build()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w360dp-h640dp-hdpi")
    fun enforces2To3AspectRatioAcrossPresetsAndCustomWidthUnderPortraitLargeFontScale() {
        val bmp = solid(160, 240, AndroidColor.rgb(36, 74, 112))
        val book = meta("se-1", SourceType.STANDARD_EBOOKS, "a/b")
        val sizes = listOf("mini" to CoverArtSize.Mini, "thumb" to CoverArtSize.Thumbnail, "compact" to CoverArtSize.Compact, "hero" to CoverArtSize.Hero, "custom" to CoverArtSize(100.dp))

        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(1.5f)) {
                MorsebookTheme {
                    Box {
                        sizes.forEach { (name, s) ->
                            BookCoverArt(book, bmp, Modifier.testTag("real-$name"), s)
                            BookCoverArt(book, null, Modifier.testTag("fallback-$name"), s)
                        }
                    }
                }
            }
        }
        sizes.forEach { (name, s) ->
            assertEquals(s.width * 1.5f, s.height)
            ui.onNodeWithTag("real-$name").assertWidthIsEqualTo(s.width).assertHeightIsEqualTo(s.height)
            ui.onNodeWithTag("fallback-$name").assertWidthIsEqualTo(s.width).assertHeightIsEqualTo(s.height)
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w400dp-h860dp-xxhdpi")
    fun bothProvidersRenderCleanFullBleedWith1PxEdgeHighlight() {
        val teal = AndroidColor.rgb(48, 96, 128)
        val nearBlack = AndroidColor.rgb(10, 13, 18)
        val tealBmp = solid(320, 480, teal)
        val darkBmp = solid(320, 480, nearBlack)
        val se = meta("se-1", SourceType.STANDARD_EBOOKS, "a/b")
        val pg = meta("pg-1", SourceType.PROJECT_GUTENBERG, "1342")

        ui.setContent {
            MorsebookTheme {
                Column(Modifier.background(MorsebookPalette.Canvas).padding(16.dp), Arrangement.spacedBy(16.dp)) {
                    BookCoverArt(se, tealBmp, Modifier.testTag("se"), CoverArtSize.Hero)
                    BookCoverArt(pg, tealBmp, Modifier.testTag("pg"), CoverArtSize.Hero)
                    BookCoverArt(se, darkBmp, Modifier.testTag("dark"), CoverArtSize.Hero)
                }
            }
        }

        assertEquals(0, ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), true).fetchSemanticsNodes().size)
        for (tag in listOf("se", "pg")) {
            val px = ui.onNodeWithTag(tag).captureToImage().toPixelMap()
            val center = px[px.width / 2, px.height / 2]
            assertColorClose(Color(teal), center, "$tag center")
            assertColorClose(center, px[6, px.height / 2], "$tag no left sheen")
            assertColorClose(center, px[px.width / 2, px.height - 16], "$tag no bottom scrim")
        }

        val dark = ui.onNodeWithTag("dark").captureToImage().toPixelMap()
        val interior = dark[dark.width / 2, dark.height / 2]
        assertColorClose(Color(nearBlack), interior, "dark center")
        listOf(dark[dark.width / 2, 0], dark[dark.width / 2, dark.height - 1], dark[0, dark.height / 2], dark[dark.width - 1, dark.height / 2])
            .forEach { edge -> assertTrue(edge.luminance() > interior.luminance(), "1px highlight must brighten dark edge") }
        assertColorClose(interior, dark[2, dark.height / 2], "highlight must stay 1px thin")
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w400dp-h800dp-xxhdpi")
    fun cacheFastPathAvoidsBlankFlashAndUpgradesToFullRes() {
        val scheduler = TestCoroutineScheduler()
        val cache = CoverBitmapCache(ioDispatcher = StandardTestDispatcher(scheduler))
        val thumb = ByteString.copyFrom(png(48, 72, AndroidColor.rgb(30, 80, 180)))
        val full = temp.newFile("cover.img").apply { writeBytes(png(300, 450, AndroidColor.rgb(180, 40, 40))) }
        val book = Book(meta("pg-11", SourceType.PROJECT_GUTENBERG, "11", thumb.toByteArray()), coverFile = full)
        cache.put(CoverBitmapKey(CoverSourceKey.BytesSource(thumb), 96, 144), solid(48, 72, AndroidColor.rgb(30, 80, 180)))

        ui.setContent {
            MorsebookTheme {
                CompositionLocalProvider(LocalCoverBitmaps provides cache) {
                    BookCoverArt(book = book, size = CoverArtSize.Hero, modifier = Modifier.testTag("hero"))
                }
            }
        }
        ui.onNodeWithTag(COVER_THUMBNAIL_TEST_TAG, true).assertIsDisplayed()
        ui.onNodeWithTag(COVER_FALLBACK_TEST_TAG, true).assertDoesNotExist()
        val initial = ui.onNodeWithTag("hero").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2] }
        assertTrue(initial.blue > initial.red)

        scheduler.advanceUntilIdle()
        ui.waitForIdle()
        val upgraded = ui.onNodeWithTag("hero").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2] }
        assertTrue(upgraded.red > upgraded.blue)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w400dp-h800dp-xxhdpi")
    fun corruptCoverFallsThroughToLayer1OffMainThread() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val offMain = AtomicBoolean()
            val cache = CoverBitmapCache(ioDispatcher = executor.asCoroutineDispatcher())
            val corrupt = temp.newFile("bad.img").apply { writeText("broken") }
            val layer1 = temp.newFile("l1.png").apply { writeBytes(png(120, 180, AndroidColor.rgb(30, 160, 70))) }
            val book = Book(meta("pg-42", SourceType.PROJECT_GUTENBERG, "42", png(48, 72, AndroidColor.rgb(30, 70, 200))), coverFile = corrupt)
            val resolver = CoverFileResolver { _, inst -> offMain.set(Looper.myLooper() != Looper.getMainLooper()); if (inst == null) layer1 else null }

            ui.setContent {
                MorsebookTheme {
                    CompositionLocalProvider(LocalCoverBitmaps provides cache, LocalCoverFileResolver provides resolver) {
                        BookCoverArt(book = book, size = CoverArtSize.Thumbnail, modifier = Modifier.testTag("slot"))
                    }
                }
            }
            ui.waitUntil(5_000) { ui.onAllNodesWithTag(COVER_THUMBNAIL_TEST_TAG, true).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(offMain.get())
            val center = ui.onNodeWithTag("slot").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2] }
            assertTrue(center.green > center.red && center.green > center.blue)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun statelessNullNeverDecodesHoistedDecodesOnceAndFallbackHookWorks() {
        val scheduler = TestCoroutineScheduler()
        val decodes = AtomicInteger()
        val resolverCalls = AtomicInteger()
        val cache = CoverBitmapCache(ioDispatcher = StandardTestDispatcher(scheduler), decodeFile = { f, w, h -> decodes.incrementAndGet(); decodeCoverFile(f, w, h) })
        val file = temp.newFile("ok.png").apply { writeBytes(png(300, 450, AndroidColor.rgb(180, 50, 40))) }
        val book = Book(meta("pg-78", SourceType.PROJECT_GUTENBERG, "78"), coverFile = file)
        val missing = meta("pg-99", SourceType.PROJECT_GUTENBERG, "2701")
        val localCaptured = AtomicReference<Pair<Metadata, CoverArtSize>?>()
        val hoistedRef = AtomicReference<Bitmap?>()

        ui.setContent {
            MorsebookTheme {
                CompositionLocalProvider(
                    LocalCoverBitmaps provides cache,
                    LocalCoverFileResolver provides CoverFileResolver { _, _ -> resolverCalls.incrementAndGet(); file },
                    LocalCoverFallback provides { b, s, m -> localCaptured.set(b to s); Box(m.testTag("local-fb")) },
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BookCoverArt(book.metadata, bitmap = null, size = CoverArtSize.Thumbnail, fallback = { _, _, m -> Box(m.testTag("param-fb")) })
                        val hoisted = rememberCoverArtBitmap(book.metadata, book.coverFile, book, CoverArtSize.Hero)
                        hoistedRef.set(hoisted)
                        BookCoverArt(book.metadata, bitmap = hoisted, size = CoverArtSize.Hero)
                        BookCoverArt(missing, bitmap = null, size = CoverArtSize.Compact)
                    }
                }
            }
        }
        scheduler.advanceUntilIdle()
        ui.waitForIdle()
        ui.onNodeWithTag("param-fb", true).assertIsDisplayed().assertWidthIsEqualTo(32.dp).assertHeightIsEqualTo(48.dp)
        ui.onNodeWithTag("local-fb", true).assertIsDisplayed().assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(72.dp)
        ui.onNodeWithTag(COVER_THUMBNAIL_TEST_TAG, true).assertIsDisplayed()
        assertEquals(Bitmap.Config.ARGB_8888, assertNotNull(hoistedRef.get()).config)
        assertEquals(1, decodes.get())
        assertEquals(0, resolverCalls.get())
        assertEquals(missing to CoverArtSize.Compact, localCaptured.get())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w400dp-h800dp-xxhdpi")
    fun crossfadeUpgradeBlendsThumbAndFallbackToFullResAndSnapsWhenDisabledOrReducedMotion() {
        val blue = AndroidColor.rgb(20, 60, 200)
        val red = AndroidColor.rgb(220, 30, 30)
        val green = AndroidColor.rgb(20, 180, 60)
        val blueBmp = solid(80, 120, blue)
        val redBmp = solid(300, 450, red)
        val greenBmp = solid(300, 450, green)
        val book = meta("se-fade", SourceType.STANDARD_EBOOKS, "a/b")

        var bmp by mutableStateOf<Bitmap?>(blueBmp)
        var crossfade by mutableStateOf(true)
        var reduced by mutableStateOf(false)

        ui.setContent {
            MorsebookTheme(reducedMotion = reduced) {
                BookCoverArt(
                    book = book,
                    bitmap = bmp,
                    size = CoverArtSize.Hero,
                    crossfadeUpgrade = crossfade,
                    modifier = Modifier.testTag("cover-fade"),
                )
            }
        }

        fun centerColor(): Color = ui.onNodeWithTag("cover-fade").captureToImage().toPixelMap()
            .let { it[it.width / 2, it.height / 2] }

        // Initial cached bitmap renders immediately at full alpha (pure blue, no fade-in).
        assertColorClose(Color(blue), centerColor(), "initial blue cover")

        // Upgrade blue thumbnail -> red full-res blends smoothly mid-transition and settles to pure red.
        ui.mainClock.autoAdvance = false
        Snapshot.withMutableSnapshot { bmp = redBmp }
        ui.mainClock.advanceTimeBy(COVER_ART_UPGRADE_CROSSFADE_MS / 2L)
        val mid = centerColor()
        assertTrue(mid.red > 0.25f && mid.blue > 0.15f, "Expected blended mid-crossfade color, got $mid")
        ui.onNodeWithTag(COVER_THUMBNAIL_TEST_TAG, true).assertIsDisplayed()

        ui.mainClock.advanceTimeBy(COVER_ART_UPGRADE_CROSSFADE_MS.toLong())
        assertColorClose(Color(red), centerColor(), "settled red cover")

        // Upgrade from procedural fallback (null) -> green full-res also crossfades and unmounts fallback after settling.
        ui.mainClock.autoAdvance = true
        ui.runOnIdle { bmp = null }
        ui.waitForIdle()
        ui.onNodeWithTag(COVER_FALLBACK_TEST_TAG, true).assertIsDisplayed()

        ui.mainClock.autoAdvance = false
        Snapshot.withMutableSnapshot { bmp = greenBmp }
        ui.mainClock.advanceTimeBy(COVER_ART_UPGRADE_CROSSFADE_MS / 2L)
        val midFromFallback = centerColor()
        assertTrue(midFromFallback.green > 0.15f && midFromFallback.green < Color(green).green - 0.05f, "Expected mid-fade from fallback, got $midFromFallback")
        ui.mainClock.advanceTimeBy(COVER_ART_UPGRADE_CROSSFADE_MS.toLong())
        assertColorClose(Color(green), centerColor(), "settled green cover")
        ui.onNodeWithTag(COVER_FALLBACK_TEST_TAG, true).assertDoesNotExist()

        // Under reduced motion, upgrade snaps immediately without blending.
        ui.mainClock.autoAdvance = true
        ui.runOnIdle { reduced = true }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        Snapshot.withMutableSnapshot { bmp = redBmp }
        repeat(2) { ui.mainClock.advanceTimeByFrame() }
        assertColorClose(Color(red), centerColor(), "reduced-motion instant snap")

        // With crossfadeUpgrade = false (list thumbnails), upgrade snaps immediately even under normal motion.
        ui.mainClock.autoAdvance = true
        ui.runOnIdle {
            reduced = false
            crossfade = false
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        Snapshot.withMutableSnapshot { bmp = blueBmp }
        repeat(2) { ui.mainClock.advanceTimeByFrame() }
        assertColorClose(Color(blue), centerColor(), "non-crossfade instant snap")
        ui.mainClock.autoAdvance = true
    }

    private fun assertColorClose(expected: Color, actual: Color, msg: String) {
        val diff = maxOf(abs(expected.red - actual.red), abs(expected.green - actual.green), abs(expected.blue - actual.blue))
        assertTrue(diff < 0.03f, "$msg (expected=$expected, actual=$actual)")
    }
}
