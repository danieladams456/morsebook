package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import kotlin.math.roundToInt
import morsebook.v1.Book as Metadata

internal const val MEDIA_ARTWORK_SIZE_PX = 384
private const val MEDIA_COVER_HEIGHT_FRACTION = 0.78f
private const val MEDIA_COVER_ASPECT_RATIO = 2f / 3f
internal val MEDIA_COVER_TARGET_HEIGHT_PX = (MEDIA_ARTWORK_SIZE_PX * MEDIA_COVER_HEIGHT_FRACTION).roundToInt()
internal val MEDIA_COVER_TARGET_WIDTH_PX = (MEDIA_COVER_TARGET_HEIGHT_PX * MEDIA_COVER_ASPECT_RATIO).roundToInt()

/**
 * Renders a crop-safe square (`1:1`) `ARGB_8888` media artwork bitmap for Android lock-screen
 * controls and playback notifications:
 * - Dark-calibrated cover-tinted vertical gradient backdrop fading smoothly toward `#0F131A`.
 * - Centered `2:3` full-bleed real cover (or deterministic procedural Morse monogram cover) framed
 *   with a soft ambient shadow and 1 px translucent edge highlight so system media crops do not
 *   clip cover titles.
 *
 * Call strictly off the main thread.
 */
internal fun renderMediaArtworkBitmap(
    book: Metadata,
    coverBitmap: Bitmap?,
    sizePx: Int = MEDIA_ARTWORK_SIZE_PX,
): Bitmap {
    require(sizePx > 0) { "Media artwork size must be positive" }
    val validCover = coverBitmap?.takeUnless { it.isRecycled || it.width <= 0 || it.height <= 0 }
    val proceduralSpec = proceduralCoverSpec(book)
    val fallbackTint = calibrateCoverTint(proceduralSpec.tone.seedColor)
    val backdropTint = if (validCover != null) {
        extractCoverTintSync(validCover, defaultTint = fallbackTint)
    } else {
        fallbackTint
    }

    val bitmap = createBitmap(sizePx, sizePx)
    val canvas = Canvas(bitmap)
    val size = sizePx.toFloat()

    // 1. Dark-calibrated cover-tinted vertical backdrop fading toward #0F131A
    val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f,
            0f,
            0f,
            size,
            intArrayOf(
                backdropTint.toArgb(),
                lerp(backdropTint, MorsebookPalette.Canvas, 0.35f).toArgb(),
                MorsebookPalette.Canvas.toArgb(),
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, size, size, backdropPaint)

    // 2. Centered 2:3 cover frame geometry
    val coverHeight = (size * MEDIA_COVER_HEIGHT_FRACTION).roundToInt().toFloat().coerceAtLeast(1f)
    val coverWidth = (coverHeight * MEDIA_COVER_ASPECT_RATIO).roundToInt().toFloat().coerceAtLeast(1f)
    val left = (size - coverWidth) / 2f
    val top = (size - coverHeight) / 2f
    val coverRect = RectF(left, top, left + coverWidth, top + coverHeight)
    val cornerRadius = (coverWidth * 0.06f).coerceIn(4f, 16f)

    // 3. Soft ambient drop shadow behind the centered 2:3 cover (deterministic software layers)
    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val shadowPasses = arrayOf(
        Triple(coverWidth * 0.055f, coverWidth * 0.045f, 0.14f),
        Triple(coverWidth * 0.032f, coverWidth * 0.028f, 0.20f),
        Triple(coverWidth * 0.014f, coverWidth * 0.014f, 0.24f),
    )
    for ((spread, dy, alpha) in shadowPasses) {
        shadowPaint.color = Color.Black.copy(alpha = alpha).toArgb()
        val shadowRect = RectF(
            coverRect.left - spread,
            coverRect.top - spread * 0.3f + dy,
            coverRect.right + spread,
            coverRect.bottom + spread + dy,
        )
        canvas.drawRoundRect(shadowRect, cornerRadius + spread * 0.5f, cornerRadius + spread * 0.5f, shadowPaint)
    }

    // 4. Clean full-bleed 2:3 real cover or deterministic procedural Morse monogram cover
    val clipPath = Path().apply {
        addRoundRect(coverRect, cornerRadius, cornerRadius, Path.Direction.CW)
    }
    canvas.withClip(clipPath) {
        if (validCover != null) {
            val srcRect = centerCropSourceRect(validCover.width, validCover.height, coverWidth / coverHeight)
            val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            drawBitmap(validCover, srcRect, coverRect, imagePaint)
        } else {
            translate(coverRect.left, coverRect.top)
            drawProceduralCover(
                canvas = this,
                width = coverWidth,
                height = coverHeight,
                spec = proceduralSpec,
                tier = if (coverWidth >= 180f) ProceduralCoverTier.Hero else ProceduralCoverTier.Compact,
            )
        }
    }

    // 5. Whisper-thin 1 px translucent edge highlight matching BookCoverArt
    val stroke = 1f
    val inset = stroke / 2f
    val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        color = CoverEdgeHighlightColor.toArgb()
    }
    canvas.drawRoundRect(
        RectF(
            coverRect.left + inset,
            coverRect.top + inset,
            coverRect.right - inset,
            coverRect.bottom - inset,
        ),
        (cornerRadius - inset).coerceAtLeast(0f),
        (cornerRadius - inset).coerceAtLeast(0f),
        edgePaint,
    )

    return bitmap
}

private fun centerCropSourceRect(srcWidth: Int, srcHeight: Int, targetAspect: Float): Rect {
    val srcAspect = srcWidth.toFloat() / srcHeight.toFloat()
    return if (srcAspect > targetAspect) {
        val croppedWidth = (srcHeight * targetAspect).roundToInt().coerceIn(1, srcWidth)
        val left = (srcWidth - croppedWidth) / 2
        Rect(left, 0, left + croppedWidth, srcHeight)
    } else {
        val croppedHeight = (srcWidth / targetAspect).roundToInt().coerceIn(1, srcHeight)
        val top = (srcHeight - croppedHeight) / 2
        Rect(0, top, srcWidth, top + croppedHeight)
    }
}
