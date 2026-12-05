package com.github.danieladams456.morsebook.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import com.github.danieladams456.morsebook.app.playback.*
import java.io.IOException

private const val VisibleLines = 6

@Composable
internal fun ChapterTextPane(chapter: ChapterKey, state: PlaybackState, playback: PlaybackControls) {
    val offset = state.bookmarks[chapter] ?: 0
    val live = state.passage?.takeIf { it.chapter == chapter }
    var preview by remember(chapter, offset) { mutableStateOf<ChapterPassage?>(null) }
    var failed by remember(chapter, offset) { mutableStateOf(false) }
    val needsPreview = live == null && state.phase == Phase.Paused
    LaunchedEffect(playback, chapter, offset, needsPreview) {
        if (needsPreview && preview == null) {
            failed = false
            try {
                preview = playback.preview(chapter, offset)
            } catch (_: IOException) {
                failed = true
            }
        }
    }
    val passage = live ?: preview
    if (passage != null) {
        key(chapter) { PassageWindow(passage) { playback.seek(chapter, it) } }
    } else if (failed) {
        Text("Couldn’t load chapter text.")
    }
}

@Composable
private fun PassageWindow(passage: ChapterPassage, seek: (Int) -> Unit) {
    val onSeek by rememberUpdatedState(seek)
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val typography = MaterialTheme.typography.bodyLarge
    val foreground = MaterialTheme.colorScheme.onSurface
    val highlight = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = constraints.maxWidth
        val layout = remember(measurer, passage.text, width, typography) {
            measurer.measure(AnnotatedString(passage.text), style = typography, constraints = Constraints.fixedWidth(width))
        }
        val word = passage.word
        val path = remember(layout, word) {
            word?.let { layout.getPathForRange(it.start, it.endExclusive) }
        }
        val activeLine = word?.let { layout.getLineForOffset(it.start) } ?: 0
        val first = (activeLine - 2).coerceIn(0, maxOf(0, layout.lineCount - VisibleLines))
        val last = minOf(first + VisibleLines, layout.lineCount) - 1
        val top = layout.getLineTop(first)
        val height = with(LocalDensity.current) { (layout.getLineBottom(last) - top).toDp() }
        val visibleText = remember(layout, first) {
            AnnotatedString(passage.text.substring(layout.getLineStart(first), layout.getLineEnd(last)))
        }
        // Recreate the viewport at its target when the window regains focus or text reflows.
        key(layout, LocalWindowInfo.current.isWindowFocused) {
            val scroll = remember { Animatable(top) }
            var previous by remember { mutableIntStateOf(first) }
            LaunchedEffect(first) {
                val adjacent = first == previous + 1
                previous = first
                if (adjacent) scroll.animateTo(top, tween(120)) else scroll.snapTo(top)
            }
            Canvas(Modifier.fillMaxWidth().height(height).semantics { text = visibleText }
                .pointerInput(layout) {
                    detectTapGestures { tap ->
                        onSeek(layout.getOffsetForPosition(Offset(tap.x, tap.y + scroll.value)))
                    }
                }) {
                clipRect {
                    translate(top = -scroll.value) {
                        if (path != null) drawPath(path, highlight)
                        drawText(layout, color = foreground)
                    }
                }
            }
        }
    }
}
