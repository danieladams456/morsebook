package com.github.danieladams456.morsebook.app

import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import com.github.danieladams456.morsebook.app.playback.*
import com.github.danieladams456.morsebook.app.ui.LocalReducedMotion
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookPalette
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal const val CHAPTER_PASSAGE_TEST_TAG = "chapter-passage"
internal const val COMPLETED_EMPTY_PROMPT_TEST_TAG = "completed-empty-prompt"
internal const val COMPLETED_EMPTY_CARET_TEST_TAG = "completed-empty-caret"
internal const val COMPLETED_EMPTY_PROMPT_TEXT = "Words appear as you hear them."

private const val VisibleLines = 15
private const val FollowLine = 7

private val ImmediateTrailingPunctuation = setOf(
    '.', ',', '!', '?', ';', ':', ')', ']', '}', '”', '’', '"', '\'', '…',
)

/**
 * Returns the exclusive UTF-16 reveal boundary for [PlaybackTextMode.CompletedWords]:
 * `0` before any word completes, or [WordRange.endExclusive] plus any immediately following
 * closing/sentence punctuation so punctuation lands naturally alongside its word.
 */
internal fun revealedTextEnd(text: String, completedWord: WordRange?): Int {
    if (completedWord == null || text.isEmpty()) return 0
    var end = completedWord.endExclusive.coerceIn(0, text.length)
    while (end < text.length && text[end] in ImmediateTrailingPunctuation) {
        end++
    }
    return end
}

private sealed interface FollowMode {
    data object Following : FollowMode
    data object Manual : FollowMode
    class Syncing(val tappedOffset: Int?, val seekId: Long?) : FollowMode
}

private data class WordSegmentRect(
    val exactLeft: Float,
    val exactRight: Float,
    val top: Float,
    val bottom: Float,
)

private fun wordLineRects(layout: TextLayoutResult, word: WordRange, textLength: Int): List<WordSegmentRect> {
    if (textLength <= 0 || layout.lineCount <= 0 || word.endExclusive <= word.start) return emptyList()
    val start = word.start.coerceIn(0, textLength - 1)
    val endExclusive = word.endExclusive.coerceIn(start + 1, textLength)
    val firstLine = layout.getLineForOffset(start)
    val lastLine = layout.getLineForOffset(endExclusive - 1)
    return (firstLine..lastLine).mapNotNull { line ->
        val segStart = maxOf(start, layout.getLineStart(line))
        val segEndExclusive = minOf(endExclusive, layout.getLineEnd(line, visibleEnd = true))
        if (segStart >= segEndExclusive) return@mapNotNull null
        val startBox = layout.getBoundingBox(segStart)
        val endBox = layout.getBoundingBox(segEndExclusive - 1)
        WordSegmentRect(
            exactLeft = minOf(startBox.left, endBox.left),
            exactRight = maxOf(startBox.right, endBox.right),
            top = layout.getLineTop(line),
            bottom = layout.getLineBottom(line),
        )
    }
}

private fun resolvePassageTapOffset(
    tap: Offset,
    scrollOffsetY: Float,
    layout: TextLayoutResult,
    completedOnly: Boolean,
    displayLength: Int,
): Int? {
    if (displayLength <= 0 || layout.lineCount <= 0) return null
    val contentPoint = tap + Offset(0f, scrollOffsetY)
    if (!completedOnly) {
        return layout.getOffsetForPosition(contentPoint)
    }
    if (contentPoint.y < 0f || contentPoint.y > layout.size.height.toFloat()) return null
    val line = layout.getLineForVerticalPosition(contentPoint.y)
    if (contentPoint.y < layout.getLineTop(line) || contentPoint.y > layout.getLineBottom(line)) return null
    if (contentPoint.x < layout.getLineLeft(line) || contentPoint.x > layout.getLineRight(line)) return null
    return layout.getOffsetForPosition(contentPoint).coerceIn(0, displayLength - 1)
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
    allowRetainedReadPassage: Boolean = true,
) {
    if (state.textMode == PlaybackTextMode.Hidden) return

    val offset = state.bookmarks[chapter] ?: 0
    val chapterActive = state.activeChapter == chapter && state.phase != Phase.Paused
    val chapterRead = chapter in state.readChapters
    val live = state.passage?.takeIf {
        it.chapter == chapter && (allowRetainedReadPassage || chapterActive || !chapterRead || chapter in state.bookmarks)
    }
    val manualAnchor = retainedAnchor ?: rememberSaveable(chapter) { mutableStateOf<Int?>(null) }
    var preview by remember(chapter, offset) { mutableStateOf<ChapterPassage?>(null) }
    var failed by remember(chapter, offset) { mutableStateOf(false) }
    val needsPreview = live == null && !chapterActive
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
        val effectivePhase = if (state.activeChapter == chapter) state.phase else Phase.Paused
        key(chapter, state.textMode) {
            PassageWindow(
                passage = passage,
                completedSeekId = state.completedSeekId,
                viewportAnchor = manualAnchor,
                textMode = state.textMode,
                phase = effectivePhase,
                chapterCompleted = chapterRead && !chapterActive,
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
    textMode: PlaybackTextMode = PlaybackTextMode.FullText,
    phase: Phase = Phase.Paused,
    chapterCompleted: Boolean = false,
    fillAvailableHeight: Boolean = false,
    seek: (Int) -> Long,
) {
    if (textMode == PlaybackTextMode.Hidden) return

    val completedOnly = textMode == PlaybackTextMode.CompletedWords
    val revealEnd = if (completedOnly) revealedTextEnd(passage.text, passage.completedWord) else passage.text.length
    val displayText = remember(passage.text, completedOnly, revealEnd) {
        if (completedOnly) passage.text.substring(0, revealEnd) else passage.text
    }
    val highlightWord = if (completedOnly) {
        passage.completedWord?.takeIf { it.start < displayText.length }
    } else {
        passage.word?.takeIf { it.start < displayText.length }
    }

    val reducedMotion = LocalReducedMotion.current
    val caretAlpha by if (completedOnly && phase == Phase.Playing && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "completedListeningCaret")
        transition.animateFloat(
            initialValue = 0.95f,
            targetValue = 0.28f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850, easing = EaseInOut),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "caretPulseAlpha",
        )
    } else {
        rememberUpdatedState(if (phase == Phase.Playing) 0.78f else 0.55f)
    }
    val showCaret = completedOnly && !chapterCompleted

    // Pre-first-word empty state in Completed mode:
    // - Paused: quiet muted prompt ("Words appear as you hear them.")
    // - Starting / Playing: gently pulsing gilt listening caret waiting for first word to complete
    if (completedOnly && displayText.isEmpty()) {
        LaunchedEffect(Unit) {
            if (viewportAnchor.value != null) viewportAnchor.value = null
        }
        val typography = MaterialTheme.typography.bodyLarge
        val primary = MaterialTheme.colorScheme.primary
        val lineHeightDp = with(LocalDensity.current) { typography.lineHeight.toDp() }
        Box(
            modifier = if (fillAvailableHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(lineHeightDp),
        ) {
            if (phase == Phase.Paused) {
                Text(
                    text = COMPLETED_EMPTY_PROMPT_TEXT,
                    style = typography,
                    color = MorsebookTheme.colors.mutedText,
                    modifier = Modifier.testTag(COMPLETED_EMPTY_PROMPT_TEST_TAG),
                )
            } else {
                Canvas(
                    modifier = Modifier
                        .size(width = 12.dp, height = lineHeightDp)
                        .testTag(COMPLETED_EMPTY_CARET_TEST_TAG),
                ) {
                    val caretWidth = 1.75.dp.toPx()
                    val vInset = size.height * 0.14f
                    drawRoundRect(
                        color = primary.copy(alpha = caretAlpha),
                        topLeft = Offset(0f, vInset),
                        size = Size(caretWidth, (size.height - 2f * vInset).coerceAtLeast(2f)),
                        cornerRadius = CornerRadius(caretWidth / 2f, caretWidth / 2f),
                    )
                }
            }
        }
        return
    }

    val onSeek by rememberUpdatedState(seek)
    var manualAnchor by viewportAnchor
    val hasValidInitialAnchor = manualAnchor?.let { !completedOnly || it < displayText.length } == true
    var mode by remember {
        mutableStateOf<FollowMode>(if (hasValidInitialAnchor) FollowMode.Manual else FollowMode.Following)
    }
    val highlightPillPath = remember { Path() }
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val typography = MaterialTheme.typography.bodyLarge
    val foreground = MaterialTheme.colorScheme.onSurface
    val highlightFill = MaterialTheme.colorScheme.primaryContainer
    val highlightText = MaterialTheme.colorScheme.onPrimaryContainer
    val highlightAccent = MaterialTheme.colorScheme.primary
    val canvasFade = MorsebookPalette.Canvas

    BoxWithConstraints(if (fillAvailableHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
        val width = constraints.maxWidth
        val layout = remember(measurer, displayText, width, typography) {
            measurer.measure(AnnotatedString(displayText), style = typography, constraints = Constraints.fixedWidth(width))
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
        } else if (density.fontScale >= 1.5f) {
            7
        } else {
            VisibleLines
        }
        val followLine = if (fillAvailableHeight && constraints.hasBoundedHeight) {
            (visibleLines / 2).coerceAtLeast(0)
        } else if (density.fontScale >= 1.5f) {
            visibleLines / 2
        } else {
            FollowLine
        }
        val highlightSegments = remember(layout, highlightWord, displayText.length) {
            highlightWord?.let { wordLineRects(layout, it, displayText.length) }.orEmpty()
        }
        val activeLine = highlightWord?.let {
            layout.getLineForOffset(it.start.coerceIn(0, displayText.length))
        } ?: 0
        val lastFirst = maxOf(0, layout.lineCount - visibleLines)
        val first = (activeLine - followLine).coerceIn(0, lastFirst)
        val viewportHeight = layout.getLineBottom(minOf(visibleLines, layout.lineCount) - 1)
        val maxOffset = (layout.getLineBottom(layout.lineCount - 1) - viewportHeight).coerceAtLeast(0f)
        fun topForFirstLine(line: Int) = if (line == lastFirst) maxOffset else layout.getLineTop(line)
        val target = topForFirstLine(first)
        val syncing = mode as? FollowMode.Syncing
        // A seek runs on the playback worker. Aim at the tap until it publishes the resolved word.
        val seekPending by rememberUpdatedState(syncing?.seekId?.let { it > completedSeekId } == true)
        val tappedOffset = syncing?.tappedOffset
        val syncTarget = if (tappedOffset != null && seekPending) {
            val clampedTap = tappedOffset.coerceIn(0, displayText.length)
            val wordStart = highlightWord?.takeIf { clampedTap in it.start until it.endExclusive }?.start ?: clampedTap
            val tappedFirst = (layout.getLineForOffset(wordStart.coerceIn(0, displayText.length)) - followLine)
                .coerceIn(0, lastFirst)
            topForFirstLine(tappedFirst)
        } else target
        val liveTarget by rememberUpdatedState(syncTarget)
        val height = with(LocalDensity.current) { viewportHeight.toDp() }
        // Key offset on structural viewport changes rather than incremental revealedText growth in
        // Completed mode, so new completed words animate smoothly and never interrupt manual scroll.
        val offsetKey = if (completedOnly) Triple(width, typography, visibleLines) else Pair(layout, visibleLines)
        var offset by remember(offsetKey) {
            val initial = manualAnchor
                ?.takeIf { !completedOnly || it < displayText.length }
                ?.let {
                    layout.getLineTop(layout.getLineForOffset(it.coerceIn(0, displayText.length)))
                        .coerceIn(0f, maxOffset)
                } ?: target
            mutableFloatStateOf(initial)
        }
        val clampedOffset = offset.coerceIn(0f, maxOffset)
        LaunchedEffect(maxOffset, displayText.length, completedOnly) {
            if (offset > maxOffset) offset = maxOffset
            val staleAnchor = manualAnchor != null && completedOnly && manualAnchor!! >= displayText.length
            if (staleAnchor || (completedOnly && maxOffset <= 0f)) {
                if (manualAnchor != null) manualAnchor = null
                if (mode == FollowMode.Manual) mode = FollowMode.Following
            }
        }
        var previous by remember(offsetKey) { mutableIntStateOf(first) }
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
        val syncToAudio by rememberUpdatedState<(Int?) -> Unit> { tapped ->
            scope.launch {
                scroll.stopScroll()
                manualAnchor = null
                mode = FollowMode.Syncing(tapped, tapped?.let(onSeek))
            }
        }
        val currentLayout by rememberUpdatedState(layout)
        val currentDisplayLength by rememberUpdatedState(displayText.length)
        val currentOffset by rememberUpdatedState(clampedOffset)
        LaunchedEffect(offsetKey, mode, target, reducedMotion) {
            if (mode != FollowMode.Following) return@LaunchedEffect
            val adjacent = first == previous + 1
            previous = first
            if (offset != target) {
                if (reducedMotion) {
                    offset = target
                } else {
                    animate(offset, target, animationSpec = tween(if (adjacent) 120 else 240)) { value, _ ->
                        if (mode == FollowMode.Following) offset = value
                    }
                }
            }
        }
        LaunchedEffect(offsetKey, mode, reducedMotion) {
            val request = syncing ?: return@LaunchedEffect
            if (reducedMotion) {
                offset = liveTarget
                if (seekPending) {
                    snapshotFlow { seekPending }.first { !it }
                    if (mode == request) offset = liveTarget
                }
                if (mode == request) mode = FollowMode.Following
                return@LaunchedEffect
            }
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
                        val startLine = layout.getLineForVerticalPosition(clampedOffset)
                        val bottom = clampedOffset + viewportHeight
                        val endLine = layout.getLineForVerticalPosition(Math.nextDown(bottom))
                        text = AnnotatedString(
                            displayText.substring(layout.getLineStart(startLine), layout.getLineEnd(endLine))
                        )
                    }
                    .testTag(CHAPTER_PASSAGE_TEST_TAG)
                    .pointerInput(completedOnly) {
                        detectPassageTaps { tap ->
                            val tapped = resolvePassageTapOffset(
                                tap = tap,
                                scrollOffsetY = currentOffset,
                                layout = currentLayout,
                                completedOnly = completedOnly,
                                displayLength = currentDisplayLength,
                            )
                            if (tapped != null) syncToAudio(tapped)
                        }
                    }
                    .scrollable(scroll, Orientation.Vertical),
            ) {
                val hPad = 3.dp.toPx()
                val vInset = 1.dp.toPx()
                val cornerPx = 4.dp.toPx()
                val accentHeight = 1.75.dp.toPx()

                clipRect {
                    translate(top = -clampedOffset) {
                        // 1. Rounded #3D2D16 highlight pill + subtle #DDA85B bottom accent behind active word
                        for (seg in highlightSegments) {
                            val pillLeft = (seg.exactLeft - hPad).coerceAtLeast(0f)
                            val pillRight = (seg.exactRight + hPad).coerceAtMost(size.width)
                            val pillTop = seg.top + vInset
                            val pillBottom = seg.bottom - vInset
                            val pillW = (pillRight - pillLeft).coerceAtLeast(0f)
                            val pillH = (pillBottom - pillTop).coerceAtLeast(0f)
                            if (pillW > 0f && pillH > 0f) {
                                drawRoundRect(
                                    color = highlightFill,
                                    topLeft = Offset(pillLeft, pillTop),
                                    size = Size(pillW, pillH),
                                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                                )
                                drawRoundRect(
                                    color = highlightAccent,
                                    topLeft = Offset(pillLeft, pillBottom - accentHeight),
                                    size = Size(pillW, accentHeight),
                                    cornerRadius = CornerRadius(accentHeight / 2f, accentHeight / 2f),
                                )
                            }
                        }

                        // 2. Base prose in low-glare #ECEFF5
                        drawText(layout, color = foreground)

                        // 3. Re-draw active word glyphs in #F9DFA8 over opaque #3D2D16 clipped to the rounded pill
                        for (seg in highlightSegments) {
                            val pillLeft = (seg.exactLeft - hPad).coerceAtLeast(0f)
                            val pillRight = (seg.exactRight + hPad).coerceAtMost(size.width)
                            val pillTop = seg.top + vInset
                            val pillBottom = seg.bottom - vInset
                            val segTop = pillTop
                            val segBottom = (pillBottom - accentHeight).coerceAtLeast(segTop)
                            highlightPillPath.reset()
                            highlightPillPath.addRoundRect(
                                RoundRect(
                                    left = pillLeft,
                                    top = pillTop,
                                    right = pillRight,
                                    bottom = pillBottom,
                                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                                ),
                            )
                            clipPath(highlightPillPath) {
                                clipRect(
                                    left = seg.exactLeft,
                                    top = segTop,
                                    right = seg.exactRight,
                                    bottom = segBottom,
                                ) {
                                    drawRect(
                                        color = highlightFill,
                                        topLeft = Offset(seg.exactLeft, segTop),
                                        size = Size(
                                            (seg.exactRight - seg.exactLeft).coerceAtLeast(0f),
                                            (segBottom - segTop).coerceAtLeast(0f),
                                        ),
                                    )
                                    drawText(layout, color = highlightText)
                                }
                            }
                        }

                        // 4. Subtle gilt listening caret (|) after latest completed word in Completed mode
                        if (showCaret && layout.lineCount > 0) {
                            val lastLine = layout.lineCount - 1
                            val lineTop = layout.getLineTop(lastLine)
                            val lineBottom = layout.getLineBottom(lastLine)
                            val lineRight = layout.getLineRight(lastLine)
                            val caretWidth = 1.75.dp.toPx()
                            val caretGap = 5.dp.toPx()
                            val caretVInset = (lineBottom - lineTop) * 0.14f
                            val caretX = (lineRight + caretGap).coerceAtMost((size.width - caretWidth).coerceAtLeast(0f))
                            drawRoundRect(
                                color = highlightAccent.copy(alpha = caretAlpha),
                                topLeft = Offset(caretX, lineTop + caretVInset),
                                size = Size(caretWidth, (lineBottom - lineTop - 2f * caretVInset).coerceAtLeast(2f)),
                                cornerRadius = CornerRadius(caretWidth / 2f, caretWidth / 2f),
                            )
                        }
                    }

                    // Gentle bottom fade into #0F131A when more lines continue below the viewport
                    if (fillAvailableHeight && clampedOffset < maxOffset - 1f) {
                        val fadeHeight = minOf(28.dp.toPx(), size.height * 0.25f)
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, canvasFade),
                                startY = size.height - fadeHeight,
                                endY = size.height,
                            ),
                            topLeft = Offset(0f, size.height - fadeHeight),
                            size = Size(size.width, fadeHeight),
                        )
                    }
                }
            }
        }

        if (fillAvailableHeight) {
            Box(Modifier.fillMaxSize()) {
                canvas()
                if (mode == FollowMode.Manual && maxOffset > 0f) {
                    SyncToAudioPill(
                        onClick = { syncToAudio(null) },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(bottom = 6.dp),
                    )
                }
            }
        } else {
            Column {
                canvas()
                if (mode == FollowMode.Manual && maxOffset > 0f) {
                    SyncToAudioPill(
                        onClick = { syncToAudio(null) },
                        modifier = Modifier
                            .align(Alignment.End)
                            .padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SyncToAudioPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.primary,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        shadowElevation = 4.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = MorsebookIcons.ArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = "sync to audio",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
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
