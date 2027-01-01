package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.drawable.VectorDrawable
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import morsebook.v1.Book as Metadata
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import com.github.danieladams456.morsebook.app.R

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaArtworkTest {
    private val sampleBook = Metadata.newBuilder()
        .setId("pg-1404")
        .setTitle("The Federalist Papers")
        .addAuthors("Alexander Hamilton")
        .build()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun proceduralMediaArtworkRendersCropSafeSquareWithTintedBackdropFadingToCanvas() {
        val artwork = renderMediaArtworkBitmap(sampleBook, coverBitmap = null)
        assertEquals(MEDIA_ARTWORK_SIZE_PX, artwork.width)
        assertEquals(MEDIA_ARTWORK_SIZE_PX, artwork.height)
        assertEquals(Bitmap.Config.ARGB_8888, artwork.config)

        val expectedTopTint = calibrateCoverTint(proceduralCoverSpec(sampleBook).tone.seedColor).toArgb()
        val expectedBottomCanvas = MorsebookPalette.Canvas.toArgb()

        // Top-left corner lies in the backdrop outside the centered 2:3 cover
        val topCorner = artwork.getPixel(4, 4)
        val bottomCorner = artwork.getPixel(4, MEDIA_ARTWORK_SIZE_PX - 4)
        assertColorNear(expectedTopTint, topCorner, tolerance = 8)
        assertColorNear(expectedBottomCanvas, bottomCorner, tolerance = 8)

        // Centered 2:3 cover occupies the middle region with procedural bookcloth & Antique Gilt pixels
        var giltPixels = 0
        for (y in 80 until MEDIA_ARTWORK_SIZE_PX - 80 step 2) {
            for (x in 110 until MEDIA_ARTWORK_SIZE_PX - 110 step 2) {
                val pixel = artwork.getPixel(x, y)
                if (AndroidColor.red(pixel) > 170 && AndroidColor.green(pixel) > 120 && AndroidColor.blue(pixel) < 120) {
                    giltPixels++
                }
            }
        }
        assertTrue(giltPixels > 25, "Expected Antique Gilt procedural monogram/Morse pixels inside centered cover")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun realCoverMediaArtworkCenters2To3ArtOnDarkCalibratedBackdrop() {
        val realCover = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).also { bmp ->
            val canvas = Canvas(bmp)
            val paint = Paint()
            paint.color = AndroidColor.rgb(210, 64, 48)
            canvas.drawRect(0f, 0f, 200f, 300f, paint)
        }

        val realArtwork = renderMediaArtworkBitmap(sampleBook, coverBitmap = realCover)
        val proceduralArtwork = renderMediaArtworkBitmap(sampleBook, coverBitmap = null)

        assertEquals(MEDIA_ARTWORK_SIZE_PX, realArtwork.width)
        assertEquals(MEDIA_ARTWORK_SIZE_PX, realArtwork.height)

        // Center pixel reflects the real cover color rather than procedural bookcloth
        val centerPixel = realArtwork.getPixel(MEDIA_ARTWORK_SIZE_PX / 2, MEDIA_ARTWORK_SIZE_PX / 2)
        assertTrue(
            AndroidColor.red(centerPixel) > 190 && AndroidColor.green(centerPixel) < 90 && AndroidColor.blue(centerPixel) < 80,
            "Expected red real cover at center, got #${Integer.toHexString(centerPixel)}",
        )
        assertNotEquals(
            proceduralArtwork.getPixel(MEDIA_ARTWORK_SIZE_PX / 2, MEDIA_ARTWORK_SIZE_PX / 2),
            centerPixel,
        )

        // Top backdrop corner is dark-calibrated from the red cover (much darker than bright red)
        val topCorner = realArtwork.getPixel(4, 4)
        assertTrue(AndroidColor.red(topCorner) < 90, "Backdrop must be dark-calibrated, got #${Integer.toHexString(topCorner)}")
        assertTrue(AndroidColor.red(topCorner) > AndroidColor.blue(topCorner), "Expected warm cover-tinted backdrop")
        // Bottom corner fades to #0F131A
        assertColorNear(MorsebookPalette.Canvas.toArgb(), realArtwork.getPixel(4, MEDIA_ARTWORK_SIZE_PX - 4), tolerance = 8)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun notificationStatusBarIconIs24DpMonochromeOpenBookWithTwoDashCutouts() {
        val app = RuntimeEnvironment.getApplication()
        val drawable = app.getDrawable(R.drawable.ic_notification_morsebook)
        assertTrue(drawable is VectorDrawable, "Expected VectorDrawable, got $drawable")

        val rendered = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { bmp ->
            drawable.setBounds(0, 0, 96, 96)
            drawable.draw(Canvas(bmp))
        }

        // Left and right page solids are opaque white; center gutter and two bold dash cutouts are transparent
        val leftPageSolid = rendered.getPixel(26, 28) // viewport (6.5, 7.0)
        val rightPageSolid = rendered.getPixel(70, 28) // viewport (17.5, 7.0)
        val leftDashCutout = rendered.getPixel(27, 44) // viewport (6.75, 11.0)
        val rightDashCutout = rendered.getPixel(69, 44) // viewport (17.25, 11.0)
        val centerGutter = rendered.getPixel(48, 44) // viewport (12.0, 11.0)
        val cradleBar = rendered.getPixel(48, 77) // viewport (12.0, 19.25)

        assertEquals(255, AndroidColor.alpha(leftPageSolid))
        assertEquals(255, AndroidColor.alpha(rightPageSolid))
        assertEquals(255, AndroidColor.alpha(cradleBar))
        assertEquals(0, AndroidColor.alpha(leftDashCutout), "Expected left page dash cutout to be transparent")
        assertEquals(0, AndroidColor.alpha(rightDashCutout), "Expected right page dash cutout to be transparent")
        assertEquals(0, AndroidColor.alpha(centerGutter), "Expected open-book gutter to be transparent")
    }

    private fun assertColorNear(expected: Int, actual: Int, tolerance: Int) {
        assertTrue(
            abs(AndroidColor.red(expected) - AndroidColor.red(actual)) <= tolerance &&
                abs(AndroidColor.green(expected) - AndroidColor.green(actual)) <= tolerance &&
                abs(AndroidColor.blue(expected) - AndroidColor.blue(actual)) <= tolerance,
            "Expected #${Integer.toHexString(expected)} within ±$tolerance of #${Integer.toHexString(actual)}",
        )
    }
}
