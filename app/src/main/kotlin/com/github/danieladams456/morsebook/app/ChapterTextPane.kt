package com.github.danieladams456.morsebook.app

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.lifecycle.ViewModel
import com.github.danieladams456.morsebook.app.playback.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException

private const val VisibleLines = 15
private const val FollowLine = 7
private sealed interface FollowMode {
    data object Following : FollowMode
    data object Manual : FollowMode
    class Syncing(val tappedOffset: Int?, val seekId: Long?) : FollowMode
}

// The preview loads asynchronously on a new Activity. Keep its anchor scoped to the Now Playing entry.
internal class ChapterViewport : ViewModel() {
    private var chapter: ChapterKey? = null
    private var anchor = mutableStateOf<Int?>(null)

    fun anchorFor(selected: ChapterKey, initial: Int? = null): MutableState<Int?> {
        if (chapter != selected) {
            anchor = mutableStateOf(initial)
            chapter = selected
        }
        return anchor
    }
}

@Composable
internal fun ChapterTextPane(
    chapter: ChapterKey,
    state: PlaybackState,
    playback: PlaybackControls,
    retainedAnchor: MutableState<Int?>? = null,
    fillAvailableHeight: Boolean = false,
) {
    val offset = state.bookmarks[chapter] ?: 0
    val live = state.passage?.takeIf { it.chapter == chapter }
    val manualAnchor = retainedAnchor ?: rememberSaveable(chapter) { mutableStateOf<Int?>(null) }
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
        key(chapter) {
            PassageWindow(
                passage = passage,
                completedSeekId = state.completedSeekId,
                viewportAnchor = manualAnchor,
                fillAvailableHeight = fillAvailableHeight,
            ) { playback.seek(chapter, it) }
        }
    } else if (failed) {
        Text(
            "Couldn’t load chapter text.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
internal fun PassageWindow(
    passage: ChapterPassage,
    completedSeekId: Long,
    viewportAnchor: MutableState<Int?>,
    fillAvailableHeight: Boolean = false,
    seek: (Int) -> Long,
) {
    val onSeek by rememberUpdatedState(seek)
    var manualAnchor by viewportAnchor
    var mode by remember {
        mutableStateOf<FollowMode>(if (manualAnchor != null) FollowMode.Manual else FollowMode.Following)
    }
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val typography = MaterialTheme.typography.bodyLarge
    val foreground = MaterialTheme.colorScheme.onSurface
    val highlight = MaterialTheme.colorScheme.primaryContainer
    BoxWithConstraints(if (fillAvailableHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
        val width = constraints.maxWidth
        val layout = remember(measurer, passage.text, width, typography) {
            measurer.measure(AnnotatedString(passage.text), style = typography, constraints = Constraints.fixedWidth(width))
        }
        val density = LocalDensity.current
        val visibleLines = if (fillAvailableHeight && constraints.hasBoundedHeight && layout.lineCount > 0) {
            val syncStripReserve = with(density) { 48.dp.toPx() }
            val proseBudget = (constraints.maxHeight.toFloat() - syncStripReserve).coerceAtLeast(1f)
            var count = layout.getLineForVerticalPosition(proseBudget) + 1
            while (count > 1 && layout.getLineBottom(count - 1) > proseBudget) {
                count--
            }
            count.coerceIn(1, layout.lineCount)
        } else {
            VisibleLines
        }
        val followLine = if (fillAvailableHeight && constraints.hasBoundedHeight) {
            (visibleLines / 2).coerceAtLeast(0)
        } else {
            FollowLine
        }
        val word = passage.word
        val path = remember(layout, word) {
            word?.let { layout.getPathForRange(it.start, it.endExclusive) }
        }
        val activeLine = word?.let { layout.getLineForOffset(it.start) } ?: 0
        val lastFirst = maxOf(0, layout.lineCount - visibleLines)
        val first = (activeLine - followLine).coerceIn(0, lastFirst)
        val viewportHeight = layout.getLineBottom(minOf(visibleLines, layout.lineCount) - 1)
        val maxOffset = layout.getLineBottom(layout.lineCount - 1) - viewportHeight
        fun topForFirstLine(line: Int) = if (line == lastFirst) maxOffset else layout.getLineTop(line)
        val target = topForFirstLine(first)
        val syncing = mode as? FollowMode.Syncing
        // A seek runs on the playback worker. Aim at the tap until it publishes the resolved word.
        val seekPending by rememberUpdatedState(syncing?.seekId?.let { it > completedSeekId } == true)
        val tappedOffset = syncing?.tappedOffset
        val syncTarget = if (tappedOffset != null && seekPending) {
            val wordStart = word?.takeIf { tappedOffset in it.start until it.endExclusive }?.start ?: tappedOffset
            val tappedFirst = (layout.getLineForOffset(wordStart) - followLine).coerceIn(0, lastFirst)
            topForFirstLine(tappedFirst)
        } else target
        val liveTarget by rememberUpdatedState(syncTarget)
        val height = with(LocalDensity.current) { viewportHeight.toDp() }
        var offset by remember(layout, visibleLines) {
            val initial = manualAnchor?.let {
                layout.getLineTop(layout.getLineForOffset(it.coerceIn(0, passage.text.length)))
                    .coerceIn(0f, maxOffset)
            } ?: target
            mutableFloatStateOf(initial)
        }
        var previous by remember(layout, visibleLines) { mutableIntStateOf(first) }
        val scope = rememberCoroutineScope()
        val scroll = rememberScrollableState { delta ->
            val next = (offset - delta).coerceIn(0f, maxOffset)
            val consumed = offset - next
            if (consumed != 0f) {
                manualAnchor = layout.getLineStart(layout.getLineForVerticalPosition(next))
                mode = FollowMode.Manual
                offset = next
            }
            consumed
        }
        val syncToAudio by rememberUpdatedState<(Int?) -> Unit> { tappedOffset ->
            scope.launch {
                scroll.stopScroll()
                manualAnchor = null
                mode = FollowMode.Syncing(tappedOffset, tappedOffset?.let(onSeek))
            }
        }
        LaunchedEffect(layout, mode, first) {
            if (mode != FollowMode.Following) return@LaunchedEffect
            val adjacent = first == previous + 1
            previous = first
            if (offset != target) {
                animate(offset, target, animationSpec = tween(if (adjacent) 120 else 240)) { value, _ ->
                    if (mode == FollowMode.Following) offset = value
                }
            }
        }
        LaunchedEffect(layout, mode) {
            val request = syncing ?: return@LaunchedEffect
            val start = offset
            // Keep the animation running as playback moves its destination.
            animate(0f, 1f, animationSpec = tween(240)) { fraction, _ ->
                if (mode == request) offset = start + (liveTarget - start) * fraction
            }
            if (seekPending) snapshotFlow { seekPending }.first { !it }
            if (mode == request) mode = FollowMode.Following
        }
        val canvas = @Composable {
            Canvas(
                Modifier.fillMaxWidth().height(height)
                    .semantics {
                        testTagsAsResourceId = true
                        val startLine = layout.getLineForVerticalPosition(offset)
                        val bottom = offset + viewportHeight
                        val endLine = layout.getLineForVerticalPosition(Math.nextDown(bottom))
                        text = AnnotatedString(
                            passage.text.substring(layout.getLineStart(startLine), layout.getLineEnd(endLine))
                        )
                    }
                    .testTag("chapter-passage")
                    .pointerInput(layout, visibleLines) {
                        detectPassageTaps { tap ->
                            syncToAudio(layout.getOffsetForPosition(tap + Offset(0f, offset)))
                        }
                    }
                    .scrollable(scroll, Orientation.Vertical)
            ) {
                clipRect {
                    translate(top = -offset) {
                        if (path != null) drawPath(path, highlight)
                        drawText(layout, color = foreground)
                    }
                }
            }
        }
        if (fillAvailableHeight) {
            Box(Modifier.fillMaxSize()) {
                canvas()
                if (mode == FollowMode.Manual) {
                    TextButton(
                        onClick = { syncToAudio(null) },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 4.dp),
                    ) { Text("sync to audio") }
                }
            }
        } else {
            Column {
                canvas()
                if (mode == FollowMode.Manual) {
                    TextButton(onClick = { syncToAudio(null) }) { Text("sync to audio") }
                }
            }
        }
    }
}

private suspend fun PointerInputScope.detectPassageTaps(onTap: (Offset) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        while (true) {
            val touch = awaitPointerEvent().changes.singleOrNull() ?: break
            val distance = (touch.position - down.position).getDistance()
            if (touch.isConsumed || distance > viewConfiguration.touchSlop) break
            if (!touch.pressed) {
                touch.consume()
                onTap(touch.position)
                break
            }
            if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
        }
    }
}
