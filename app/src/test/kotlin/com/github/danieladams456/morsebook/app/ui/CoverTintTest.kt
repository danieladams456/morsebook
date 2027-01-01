package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoverTintTest {
    private fun contrastRatio(foreground: Color, background: Color): Double =
        ColorUtils.calculateContrast(foreground.toArgb(), background.toArgb())

    private fun assertReadableContrast(tint: Color, label: String) {
        val textTokens = listOf(
            "onSurface" to MorsebookPalette.OnSurface,
            "onSurfaceVariant" to MorsebookPalette.OnSurfaceVariant,
            "mutedText" to MorsebookPalette.MutedText,
            "error" to MorsebookPalette.Error,
        )
        for ((name, fg) in textTokens) {
            val ratio = contrastRatio(fg, tint)
            assertTrue(
                ratio >= 4.5,
                "Expected $name contrast >= 4.5:1 on $label (${Integer.toHexString(tint.toArgb())}), got $ratio",
            )
        }
    }

    @Test fun calibrateCoverTintEnforcesDarkCalibrationAndContrastAcrossExtremeSeeds() {
        val extremeSeeds = listOf(
            "white" to Color.White,
            "black" to Color.Black,
            "yellow" to Color(0xFFFFFF00),
            "cyan" to Color(0xFF00FFFF),
            "lime" to Color(0xFF00FF00),
            "magenta" to Color(0xFFFF00FF),
            "crimson" to Color(0xFFB71C1C),
            "forest" to Color(0xFF1B5E20),
            "cobalt" to Color(0xFF0D47A1),
            "ochre" to Color(0xFFDDA85B),
            "parchment" to Color(0xFFF5ECD7),
            "translucent" to Color(0x20FFAA00),
        )
        for ((label, seed) in extremeSeeds) {
            val calibrated = calibrateCoverTint(seed)
            assertEquals(1f, calibrated.alpha, "Calibrated tint for $label must be opaque")
            assertReadableContrast(calibrated, label)
            assertTrue(
                calibrated.luminance() <= 0.02f,
                "Expected dark calibrated luminance for $label, got ${calibrated.luminance()}",
            )
        }

        // Unspecified and fully transparent seeds safely fall back to DefaultCoverTint.
        assertEquals(DefaultCoverTint, calibrateCoverTint(Color.Unspecified))
        assertEquals(DefaultCoverTint, calibrateCoverTint(Color.Transparent))
        assertEquals(DefaultCoverTint, calibrateCoverTint(Color(0x00FF0000)))

        // Exhaustive hue-wheel sweep across saturations and lightnesses.
        val hsl = FloatArray(3)
        for (hue in 0 until 360 step 10) {
            for (sat in floatArrayOf(0f, 0.35f, 0.7f, 1f)) {
                for (light in floatArrayOf(0.05f, 0.25f, 0.5f, 0.85f)) {
                    hsl[0] = hue.toFloat()
                    hsl[1] = sat
                    hsl[2] = light
                    val seed = Color(ColorUtils.HSLToColor(hsl))
                    val calibrated = calibrateCoverTint(seed)
                    assertEquals(1f, calibrated.alpha)
                    assertReadableContrast(calibrated, "hsl($hue,$sat,$light)")
                }
            }
        }
    }

    @Test fun calibrateCoverTintPreservesDistinctHueFamilies() {
        val red = calibrateCoverTint(Color(0xFFC62828))
        val green = calibrateCoverTint(Color(0xFF2E7D32))
        val blue = calibrateCoverTint(Color(0xFF1565C0))

        assertNotEquals(red, green)
        assertNotEquals(green, blue)
        assertNotEquals(red, blue)

        assertTrue(red.red > red.green && red.red > red.blue, "Expected red-leaning tint, got $red")
        assertTrue(green.green > green.red, "Expected green-leaning tint, got $green")
        assertTrue(blue.blue > blue.red && blue.blue > blue.green, "Expected blue-leaning tint, got $blue")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun extractCoverTintSamplesDistinctCoverArtworkDeterministicallyOnInjectedDispatcher() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)

        fun coverBitmap(background: Int, accent: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(120, 180, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(background)
            val paint = Paint().apply { color = accent }
            canvas.drawRect(20f, 30f, 100f, 150f, paint)
            return bitmap
        }

        val crimsonCover = coverBitmap(AndroidColor.rgb(245, 240, 225), AndroidColor.rgb(160, 28, 36))
        val forestCover = coverBitmap(AndroidColor.rgb(245, 240, 225), AndroidColor.rgb(24, 110, 56))
        val navyCover = coverBitmap(AndroidColor.rgb(240, 240, 245), AndroidColor.rgb(28, 72, 165))
        try {
            val crimsonTint = extractCoverTint(crimsonCover, dispatcher = dispatcher)
            val forestTint = extractCoverTint(forestCover, dispatcher = dispatcher)
            val navyTint = extractCoverTint(navyCover, dispatcher = dispatcher)

            // Determinism check
            assertEquals(crimsonTint, extractCoverTint(crimsonCover, dispatcher = dispatcher))

            // Distinct hues preserved even on parchment-bordered covers
            assertNotEquals(crimsonTint, forestTint)
            assertNotEquals(forestTint, navyTint)
            assertNotEquals(crimsonTint, navyTint)

            assertReadableContrast(crimsonTint, "crimsonCover")
            assertReadableContrast(forestTint, "forestCover")
            assertReadableContrast(navyTint, "navyCover")
        } finally {
            crimsonCover.recycle()
            forestCover.recycle()
            navyCover.recycle()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun extractCoverTintHandlesFlatWhiteBlackAndBrightYellowBitmapsSafely() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        for ((label, color) in listOf(
            "solidWhite" to AndroidColor.WHITE,
            "solidBlack" to AndroidColor.BLACK,
            "solidYellow" to AndroidColor.YELLOW,
            "solidCyan" to AndroidColor.CYAN,
        )) {
            val bitmap = Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            try {
                val tint = extractCoverTint(bitmap, dispatcher = dispatcher)
                assertEquals(1f, tint.alpha, "$label tint must be opaque")
                assertReadableContrast(tint, label)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun extractCoverTintReturnsDefaultForTransparentOrRecycledBitmaps() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transparent = Bitmap.createBitmap(48, 72, Bitmap.Config.ARGB_8888)
        transparent.eraseColor(AndroidColor.TRANSPARENT)
        try {
            assertEquals(DefaultCoverTint, extractCoverTint(transparent, dispatcher = dispatcher))
        } finally {
            transparent.recycle()
        }

        // Recycled bitmap returns defaultTint safely without throwing
        assertEquals(DefaultCoverTint, extractCoverTint(transparent, dispatcher = dispatcher))
        assertReadableContrast(DefaultCoverTint, "defaultTint")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun extractCoverTintPreservesPastelArtworkHueOverNeutralGrayBackground() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bitmap = Bitmap.createBitmap(120, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // Neutral medium-light gray covers 60% of the canvas (not filtered by Palette.DEFAULT_FILTER).
        canvas.drawColor(AndroidColor.rgb(180, 180, 180))
        // Pastel sky-blue artwork fills the center (classified as lightVibrantSwatch).
        val paint = Paint().apply { color = AndroidColor.rgb(135, 206, 250) }
        canvas.drawRect(24f, 36f, 96f, 144f, paint)
        try {
            val tint = extractCoverTint(bitmap, dispatcher = dispatcher)
            val neutralGrayTint = calibrateCoverTint(Color(AndroidColor.rgb(180, 180, 180)))
            assertNotEquals(neutralGrayTint, tint, "Expected pastel artwork hue instead of neutral gray dominant swatch")
            assertTrue(tint.blue > tint.red && tint.blue > tint.green, "Expected blue-leaning tint, got $tint")
            assertReadableContrast(tint, "pastelSkyBlueCover")
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun extractCoverTintPreservesWarmSepiaAndBrownBookCovers() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bitmap = Bitmap.createBitmap(120, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // Warm brown/sepia tones lie inside Palette.DEFAULT_FILTER's skin-tone I-line (hue 10..37, sat <= 0.82).
        canvas.drawColor(AndroidColor.rgb(122, 74, 42))
        val paint = Paint().apply { color = AndroidColor.rgb(66, 44, 30) }
        canvas.drawRect(0f, 108f, 120f, 180f, paint)
        try {
            val tint = extractCoverTint(bitmap, defaultTint = DefaultCoverTint, dispatcher = dispatcher)
            assertNotEquals(DefaultCoverTint, tint, "Warm sepia book cover must not fall back to DefaultCoverTint")
            assertTrue(tint.red > tint.blue, "Expected warm red-leaning tint, got $tint")
            assertReadableContrast(tint, "warmSepiaCover")
        } finally {
            bitmap.recycle()
        }
    }
}
