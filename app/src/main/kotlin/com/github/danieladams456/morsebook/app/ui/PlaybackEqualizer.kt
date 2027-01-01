package com.github.danieladams456.morsebook.app.ui

import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

private const val VIEWPORT = 24f
private const val BASELINE_Y = 18f
private const val MAX_TOP_Y = 6f
private const val MAX_BAR_HEIGHT = BASELINE_Y - MAX_TOP_Y
private const val STROKE_WIDTH = 2.2f

// Resting bar heights matching MorsebookIcons.ActivePlayback (y = 10..18, 6..18, 12..18).
private const val STATIC_BAR_1 = 8f / MAX_BAR_HEIGHT
private const val STATIC_BAR_2 = 12f / MAX_BAR_HEIGHT
private const val STATIC_BAR_3 = 6f / MAX_BAR_HEIGHT

/**
 * 3-bar equalizer indicator matching [MorsebookIcons.ActivePlayback] geometry.
 * Renders statically when paused (last-played marker) or under reduced motion, and gently
 * animates with staggered low-amplitude breathing while [isPlaying] is true.
 */
@Composable
internal fun PlaybackEqualizerIndicator(
    isPlaying: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String = "Last played",
) {
    val reducedMotion = LocalReducedMotion.current
    val animate = isPlaying && !reducedMotion

    val bar1State: State<Float>?
    val bar2State: State<Float>?
    val bar3State: State<Float>?
    if (animate) {
        val transition = rememberInfiniteTransition(label = "playbackEqualizer")
        bar1State = transition.animateFloat(
            initialValue = 0.42f,
            targetValue = 0.86f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 920, easing = EaseInOut),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "equalizerBar1",
        )
        bar2State = transition.animateFloat(
            initialValue = 1.00f,
            targetValue = 0.54f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 760, easing = EaseInOut),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "equalizerBar2",
        )
        bar3State = transition.animateFloat(
            initialValue = 0.34f,
            targetValue = 0.78f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1080, easing = EaseInOut),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "equalizerBar3",
        )
    } else {
        bar1State = null
        bar2State = null
        bar3State = null
    }

    Canvas(
        modifier = modifier.semantics {
            this.contentDescription = contentDescription
            if (isPlaying) {
                stateDescription = "Playing"
            }
        },
    ) {
        val bar1 = bar1State?.value ?: STATIC_BAR_1
        val bar2 = bar2State?.value ?: STATIC_BAR_2
        val bar3 = bar3State?.value ?: STATIC_BAR_3
        val scaleX = size.width / VIEWPORT
        val scaleY = size.height / VIEWPORT
        val strokePx = STROKE_WIDTH * minOf(scaleX, scaleY)
        val bottomY = BASELINE_Y * scaleY

        fun drawBar(xViewport: Float, heightFraction: Float) {
            val x = xViewport * scaleX
            val topY = (BASELINE_Y - (MAX_BAR_HEIGHT * heightFraction)) * scaleY
            drawLine(
                color = tint,
                start = Offset(x, topY),
                end = Offset(x, bottomY),
                strokeWidth = strokePx,
                cap = StrokeCap.Round,
            )
        }

        drawBar(7f, bar1)
        drawBar(12f, bar2)
        drawBar(17f, bar3)
    }
}
