package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val COVER_PALETTE_MAX_COLORS = 16
private const val BLACK_MAX_LIGHTNESS = 0.05f
private const val WHITE_MIN_LIGHTNESS = 0.95f
private const val MAX_TINT_SATURATION = 0.48f
private const val MIN_TINT_LIGHTNESS = 0.11f
private const val MAX_TINT_LIGHTNESS = 0.22f
private const val TINT_BLEND_RATIO = 0.60f
private const val MIN_TEXT_CONTRAST_RATIO = 4.5

/**
 * Keeps AndroidX Palette's near-black/near-white rejection while omitting its skin-tone I-line
 * filter (`hue 10°..37°, sat <= 0.82`) so warm sepia, leather, and amber book covers retain
 * their authentic warm hue instead of falling back to a cold default.
 */
private val BOOK_COVER_PALETTE_FILTER = Palette.Filter { _, hsl ->
    hsl[2] > BLACK_MAX_LIGHTNESS && hsl[2] < WHITE_MIN_LIGHTNESS
}

internal val DefaultCoverTint: Color = MorsebookPalette.SurfaceContainerLow

/**
 * Extracts a dark-calibrated representative tint from a decoded cover [bitmap] using AndroidX
 * Palette synchronously on [dispatcher] (defaulting to [Dispatchers.Default]).
 *
 * Procedural covers should supply their own seed color directly to [calibrateCoverTint] rather
 * than running Palette quantization.
 */
internal suspend fun extractCoverTint(
    bitmap: Bitmap,
    defaultTint: Color = DefaultCoverTint,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): Color = withContext(dispatcher) {
    extractCoverTintSync(bitmap, defaultTint)
}

internal fun extractCoverTintSync(
    bitmap: Bitmap,
    defaultTint: Color = DefaultCoverTint,
): Color {
    if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return defaultTint
    if (bitmap.config == Bitmap.Config.HARDWARE) return defaultTint
    val palette = Palette.from(bitmap)
        .maximumColorCount(COVER_PALETTE_MAX_COLORS)
        .clearFilters()
        .addFilter(BOOK_COVER_PALETTE_FILTER)
        .generate()
    val seedRgb = selectSeedRgb(palette) ?: return defaultTint
    return calibrateCoverTint(Color(seedRgb))
}

/**
 * Clamps any arbitrary [seed] color into Morsebook's nocturnal surface range anchored on
 * [MorsebookPalette.Canvas], guaranteeing >= 4.5:1 WCAG AA contrast for all foreground text tokens
 * (including [MorsebookPalette.MutedText]).
 */
internal fun calibrateCoverTint(seed: Color): Color {
    if (seed == Color.Unspecified || seed.alpha <= 0f) return DefaultCoverTint
    val canvasArgb = MorsebookPalette.Canvas.toArgb()
    val mutedTextArgb = MorsebookPalette.MutedText.toArgb()
    val opaqueSeed = ColorUtils.setAlphaComponent(seed.toArgb(), 0xFF)

    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(opaqueSeed, hsl)
    hsl[1] = hsl[1].coerceIn(0f, MAX_TINT_SATURATION)
    hsl[2] = hsl[2].coerceIn(MIN_TINT_LIGHTNESS, MAX_TINT_LIGHTNESS)

    val clampedSeed = ColorUtils.HSLToColor(hsl)
    var candidate = ColorUtils.blendARGB(canvasArgb, clampedSeed, TINT_BLEND_RATIO)
    if (ColorUtils.calculateContrast(mutedTextArgb, candidate) >= MIN_TEXT_CONTRAST_RATIO) {
        return Color(candidate)
    }

    // High-luminance hues (e.g. yellow/cyan) can exceed the AA ceiling even at low HSL lightness.
    // Binary-search blend factor toward Canvas so contrast stays >= 4.5:1 while keeping hue.
    var low = 0f
    var high = 1f
    repeat(10) {
        val mid = (low + high) / 2f
        val trial = ColorUtils.blendARGB(canvasArgb, candidate, mid)
        if (ColorUtils.calculateContrast(mutedTextArgb, trial) >= MIN_TEXT_CONTRAST_RATIO) {
            low = mid
        } else {
            high = mid
        }
    }
    candidate = ColorUtils.blendARGB(canvasArgb, candidate, low)
    return Color(candidate)
}

private fun selectSeedRgb(palette: Palette): Int? =
    palette.darkVibrantSwatch?.rgb
        ?: palette.vibrantSwatch?.rgb
        ?: palette.lightVibrantSwatch?.rgb
        ?: palette.darkMutedSwatch?.rgb
        ?: palette.mutedSwatch?.rgb
        ?: palette.lightMutedSwatch?.rgb
        ?: palette.dominantSwatch?.rgb
