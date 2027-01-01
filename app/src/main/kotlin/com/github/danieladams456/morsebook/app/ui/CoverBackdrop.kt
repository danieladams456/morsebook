package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import morsebook.v1.Book as Metadata

internal const val COVER_BACKDROP_TEST_TAG = "cover-backdrop"
internal const val COVER_BACKDROP_CROSSFADE_MS = 400
private const val COVER_BACKDROP_MID_STOP = 0.28f
private const val COVER_BACKDROP_END_STOP = 0.56f
private const val COVER_BACKDROP_MID_CANVAS_BLEND = 0.35f

/**
 * Provides the dark-calibrated fallback backdrop tint for coverless books (e.g. procedural
 * covers supplying their own seed color directly to [calibrateCoverTint] without Palette).
 */
internal val LocalCoverFallbackTint = staticCompositionLocalOf<(Metadata) -> Color> {
    { book -> calibrateCoverTint(proceduralCoverSpec(book).tone.seedColor) }
}

/** Dispatcher used by [rememberCoverTint] when running AndroidX Palette quantization. */
internal val LocalCoverTintDispatcher = staticCompositionLocalOf<CoroutineDispatcher> {
    Dispatchers.Default
}

/**
 * Builds the vertical gradient color stops for [CoverBackdrop], fading smoothly from a
 * dark-calibrated [tint] at the top into [MorsebookPalette.Canvas] before the reading prose
 * or primary content settles.
 */
internal fun coverBackdropGradientStops(tint: Color): Array<Pair<Float, Color>> = arrayOf(
    0.0f to tint,
    COVER_BACKDROP_MID_STOP to lerp(tint, MorsebookPalette.Canvas, COVER_BACKDROP_MID_CANVAS_BLEND),
    COVER_BACKDROP_END_STOP to MorsebookPalette.Canvas,
    1.0f to MorsebookPalette.Canvas,
)

/**
 * Resolves a dark-calibrated representative backdrop tint for [book] from its decoded [bitmap],
 * falling back to [LocalCoverFallbackTint] when cover artwork is unavailable.
 */
@Composable
internal fun rememberCoverTint(
    book: Metadata,
    bitmap: Bitmap?,
): Color {
    val fallbackResolver = LocalCoverFallbackTint.current
    val dispatcher = LocalCoverTintDispatcher.current
    val inspectionMode = LocalInspectionMode.current
    val fallbackTint = remember(book.id, book.title, fallbackResolver) { fallbackResolver(book) }
    val initialTint = remember(book.id, bitmap, fallbackTint, inspectionMode) {
        if (inspectionMode && bitmap != null) {
            extractCoverTintSync(bitmap, defaultTint = fallbackTint)
        } else {
            fallbackTint
        }
    }
    var tint by remember { mutableStateOf(initialTint) }

    LaunchedEffect(book.id, bitmap, fallbackTint, dispatcher, inspectionMode) {
        if (!inspectionMode) {
            tint = if (bitmap == null) {
                fallbackTint
            } else {
                extractCoverTint(bitmap, defaultTint = fallbackTint, dispatcher = dispatcher)
            }
        }
    }
    return if (inspectionMode) initialTint else tint
}

/**
 * Shared edge-to-edge cover-tinted atmospheric backdrop for single-book screens
 * (Now Playing, and reusable by Book and Book Details). Smoothly crossfades its vertical wash
 * into [MorsebookPalette.Canvas] whenever [tint] changes across books.
 */
@Composable
internal fun CoverBackdrop(
    tint: Color,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val resolvedTint = if (reducedMotion) {
        tint
    } else {
        animateColorAsState(
            targetValue = tint,
            animationSpec = tween(durationMillis = COVER_BACKDROP_CROSSFADE_MS),
            label = "coverBackdropTint",
        ).value
    }
    Box(
        modifier = modifier
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        colorStops = coverBackdropGradientStops(resolvedTint),
                    ),
                )
            }
            .testTag(COVER_BACKDROP_TEST_TAG),
        content = content,
    )
}
