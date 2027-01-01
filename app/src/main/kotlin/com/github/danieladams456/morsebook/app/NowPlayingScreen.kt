package com.github.danieladams456.morsebook.app

import android.graphics.Bitmap
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.HistoryStatus
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import com.github.danieladams456.morsebook.app.playback.StartupError
import com.github.danieladams456.morsebook.app.playback.bookProgressPercent
import com.github.danieladams456.morsebook.app.playback.chapterProgressFraction
import com.github.danieladams456.morsebook.app.playback.chapterProgressPercent
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.CoverBackdrop
import com.github.danieladams456.morsebook.app.ui.LocalReducedMotion
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.app.ui.rememberCoverArtBitmap
import com.github.danieladams456.morsebook.app.ui.rememberCoverTint
import kotlin.time.Duration.Companion.seconds
import morsebook.v1.Chapter

internal const val NOW_PLAYING_SCREEN_TEST_TAG = "now-playing-screen"
internal const val NOW_PLAYING_COVER_TEST_TAG = "now-playing-cover"
internal const val NOW_PLAYING_OVERFLOW_BUTTON_TEST_TAG = "now-playing-overflow-button"
internal const val PLAYBACK_STARTING_RING_TEST_TAG = "playback-starting-ring"
internal const val BACK_15_BUTTON_TEST_TAG = "back-15-button"
internal const val PLAYBACK_SETTINGS_TRIGGER_TEST_TAG = "playback-settings-trigger"
internal const val CHAPTER_PROGRESS_BAR_TEST_TAG = "chapter-progress-bar"
internal const val CHAPTER_PROGRESS_PERCENT_TEST_TAG = "chapter-progress-percent"
internal const val BOOK_PROGRESS_PERCENT_TEST_TAG = "book-progress-percent"
internal const val COVER_SCALE_PAUSED = 0.94f
internal const val COVER_SCALE_PLAYING = 1.0f

private const val BACK_STEP_SECONDS = 15

internal fun startupErrorMessage(error: StartupError): String = when (error) {
    StartupError.FocusDenied -> "Audio focus unavailable. Please try again."
    StartupError.PlaybackFailed -> "Couldn’t start playback. Please try again."
    StartupError.CompletionSaveFailed -> "Couldn’t save chapter completion."
}

@Composable
internal fun NowPlayingScreen(
    book: Book,
    chapter: Chapter,
    playbackState: PlaybackState,
    playback: PlaybackControls,
    anchor: MutableState<Int?>?,
    onBack: () -> Unit,
    presentation: NowPlayingPresentation = NowPlayingPresentation.Hierarchical,
    followActive: Boolean = false,
    coverBitmapOverride: Bitmap? = null,
) {
    val key = ChapterKey(book.id, chapter.id)
    val isActiveChapter = playbackState.activeChapter == key
    val isPlaying = isActiveChapter && playbackState.phase == Phase.Playing
    val isStarting = isActiveChapter && playbackState.phase == Phase.Starting
    val active = isActiveChapter && playbackState.phase != Phase.Paused
    val isRead = key in playbackState.readChapters
    val isPartial = !isRead && key in playbackState.bookmarks
    val isHiddenMode = playbackState.textMode == PlaybackTextMode.Hidden
    var showSettingsSheet by remember { mutableStateOf(false) }
    var overflowOpen by remember(key) { mutableStateOf(false) }

    // Retain an end-of-chapter completed passage only if playback finished during this screen visit;
    // reopening an already-read chapter from Book starts cleanly at offset 0.
    var allowRetainedReadPassage by rememberSaveable(key.book, key.chapter) {
        mutableStateOf(
            !(playbackState.phase == Phase.Paused && key in playbackState.readChapters && key !in playbackState.bookmarks),
        )
    }
    LaunchedEffect(active) {
        if (active) allowRetainedReadPassage = true
    }

    val requestedCoverSize = if (isHiddenMode) CoverArtSize.Hero else CoverArtSize.Compact
    val coverBitmap = if (coverBitmapOverride != null) {
        coverBitmapOverride
    } else {
        val decoded = rememberCoverArtBitmap(book.metadata, book.coverFile, book, requestedCoverSize)
        // Retain the active book's previously decoded bitmap while switching Compact <-> Hero sizes
        // so toggling Full/Completed/Hidden never flashes a procedural fallback cover or tint.
        var retained by remember(book.id, book.coverFile?.absolutePath, book.metadata.coverArt.thumbnailWebp) {
            mutableStateOf(decoded)
        }
        if (decoded != null) retained = decoded
        (decoded ?: retained)?.takeUnless { it.isRecycled }
    }
    val backdropTint = rememberCoverTint(book.metadata, coverBitmap)
    val reducedMotion = LocalReducedMotion.current
    val coverScale = if (reducedMotion) {
        COVER_SCALE_PLAYING
    } else {
        animateFloatAsState(
            targetValue = if (isPlaying) COVER_SCALE_PLAYING else COVER_SCALE_PAUSED,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "nowPlayingCoverScale",
        ).value
    }

    val displayedStartupError = playbackState.startupErrorFor(key)
        ?: playbackState.startupError?.takeIf {
            followActive && it.fromAutoContinue && it.chapter.book == book.id
        }?.error

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag(NOW_PLAYING_SCREEN_TEST_TAG)
            .semantics {
                paneTitle = "Now Playing"
            },
    ) {
        CoverBackdrop(
            tint = backdropTint,
            modifier = Modifier.fillMaxSize(),
        ) {
            Scaffold(
                containerColor = Color.Transparent,
            ) { insets ->
                BoxWithConstraints(
                    Modifier
                        .padding(insets)
                        .fillMaxSize()
                        .padding(horizontal = 20.dp),
                ) {
                    val fontScale = LocalDensity.current.fontScale
                    val minSplitHeight = (420f + ((fontScale - 1f).coerceAtLeast(0f) * 180f)).dp
                    val compactViewport = maxHeight < minSplitHeight
                    val containerModifier = if (compactViewport) {
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    } else {
                        Modifier.fillMaxSize()
                    }
                    Column(containerModifier) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.offset(x = (-12).dp),
                            ) {
                                Icon(
                                    imageVector = if (presentation == NowPlayingPresentation.Expanded) {
                                        MorsebookIcons.ChevronDown
                                    } else {
                                        MorsebookIcons.Back
                                    },
                                    contentDescription = if (presentation == NowPlayingPresentation.Expanded) {
                                        "Collapse Now Playing"
                                    } else {
                                        "Back"
                                    },
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            Box(Modifier.offset(x = 12.dp)) {
                                IconButton(
                                    onClick = { overflowOpen = true },
                                    modifier = Modifier.testTag(NOW_PLAYING_OVERFLOW_BUTTON_TEST_TAG),
                                ) {
                                    Icon(
                                        imageVector = MorsebookIcons.MoreVert,
                                        contentDescription = "More options",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                DropdownMenu(
                                    expanded = overflowOpen,
                                    onDismissRequest = { overflowOpen = false },
                                ) {
                                    ChapterActionMenuItems(
                                        isRead = isRead,
                                        isPartial = isPartial,
                                        onMarkRead = {
                                            overflowOpen = false
                                            anchor?.value = null
                                            playback.setRead(key, true)
                                        },
                                        onMarkUnread = {
                                            overflowOpen = false
                                            anchor?.value = null
                                            playback.setRead(key, false)
                                        },
                                    )
                                }
                            }
                        }

                        if (playbackState.historyStatus == HistoryStatus.Unavailable) {
                            Text(
                                "Reading history unavailable",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }

                        if (isHiddenMode) {
                            NowPlayingHiddenCoverFocus(
                                book = book,
                                chapter = chapter,
                                coverBitmap = coverBitmap,
                                coverScale = coverScale,
                                modifier = if (compactViewport) {
                                    Modifier.fillMaxWidth().padding(vertical = 8.dp)
                                } else {
                                    Modifier.weight(1f).fillMaxWidth()
                                },
                            )
                        } else {
                            NowPlayingCompactHeader(
                                book = book,
                                chapter = chapter,
                                coverBitmap = coverBitmap,
                                coverScale = coverScale,
                                modifier = Modifier.padding(bottom = 14.dp),
                            )

                            if (compactViewport) {
                                ChapterTextPane(
                                    chapter = key,
                                    state = playbackState,
                                    playback = playback,
                                    retainedAnchor = anchor,
                                    fillAvailableHeight = false,
                                    allowRetainedReadPassage = allowRetainedReadPassage,
                                )
                            } else {
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    ChapterTextPane(
                                        chapter = key,
                                        state = playbackState,
                                        playback = playback,
                                        retainedAnchor = anchor,
                                        fillAvailableHeight = true,
                                        allowRetainedReadPassage = allowRetainedReadPassage,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        NowPlayingInlineMessages(
                            startupError = displayedStartupError,
                            hasUnsavedProgress = playbackState.unsavedChapters.isNotEmpty(),
                        )

                        NowPlayingProgressSection(
                            book = book,
                            chapterKey = key,
                            chapterLengthUtf16 = chapter.textLengthUtf16,
                            playbackState = playbackState,
                        )

                        NowPlayingTransportRow(
                            active = active,
                            starting = isStarting,
                            wpm = playbackState.settings.wpm,
                            toneHz = playbackState.settings.toneHz,
                            onBack15 = { playback.seekBy(key, (-BACK_STEP_SECONDS).seconds) },
                            onPlayPause = {
                                if (active) playback.pause() else playback.requestPlay(key)
                            },
                            onOpenSettings = { showSettingsSheet = true },
                        )
                    }
                }
            }
        }
    }

    if (showSettingsSheet) {
        PlaybackSettingsSheet(
            settings = playbackState.settings,
            textMode = playbackState.textMode,
            onAdjustSettings = { wpmDelta, toneDelta ->
                playback.adjustSettings(wpmDelta = wpmDelta, toneDelta = toneDelta)
            },
            onSelectTextMode = playback::setTextMode,
            onDismiss = { showSettingsSheet = false },
        )
    }
}

@Composable
internal fun NowPlayingCompactHeader(
    book: Book,
    chapter: Chapter,
    coverBitmap: Bitmap?,
    coverScale: Float,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BookCoverArt(
            book = book.metadata,
            bitmap = coverBitmap,
            size = CoverArtSize.Compact,
            crossfadeUpgrade = true,
            modifier = Modifier
                .testTag(NOW_PLAYING_COVER_TEST_TAG)
                .graphicsLayer {
                    scaleX = coverScale
                    scaleY = coverScale
                },
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = book.title,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = chapter.title,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, lineHeight = 19.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (book.compactAuthors.isNotBlank()) {
                Text(
                    text = book.compactAuthors,
                    style = MaterialTheme.typography.bodySmall,
                    color = MorsebookTheme.colors.mutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun NowPlayingHiddenCoverFocus(
    book: Book,
    chapter: Chapter,
    coverBitmap: Bitmap?,
    coverScale: Float,
    modifier: Modifier = Modifier,
) {
    val minCoverHeight = 64.dp
    val minCoverSize = remember { CoverArtSize(width = minCoverHeight / 1.5f) }
    val textContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = book.title,
                style = MaterialTheme.typography.headlineLarge.copy(fontSize = 22.sp, lineHeight = 28.sp),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = chapter.title,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (book.compactAuthors.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = book.compactAuthors,
                    style = MaterialTheme.typography.bodySmall,
                    color = MorsebookTheme.colors.mutedText,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    val coverContent: @Composable (CoverArtSize) -> Unit = { coverSize ->
        BookCoverArt(
            book = book.metadata,
            bitmap = coverBitmap,
            size = coverSize,
            crossfadeUpgrade = true,
            modifier = Modifier
                .testTag(NOW_PLAYING_COVER_TEST_TAG)
                .graphicsLayer {
                    scaleX = coverScale
                    scaleY = coverScale
                },
        )
    }

    val scrollState = rememberScrollState()
    BoxWithConstraints(modifier = modifier) {
        val viewportHeight = if (constraints.hasBoundedHeight) maxHeight else null
        SubcomposeLayout(
            modifier = if (viewportHeight != null) {
                Modifier.fillMaxSize().verticalScroll(scrollState)
            } else {
                Modifier.fillMaxWidth()
            },
        ) { layoutConstraints ->
            val looseConstraints = layoutConstraints.copy(
                minWidth = 0,
                minHeight = 0,
                maxHeight = androidx.compose.ui.unit.Constraints.Infinity,
            )
            val textPlaceables = subcompose("text", textContent).map { it.measure(looseConstraints) }
            val textHeightPx = textPlaceables.sumOf { it.height }
            val viewportHeightPx = viewportHeight?.roundToPx()
            val compactSpacing = viewportHeightPx != null && viewportHeightPx < 260.dp.roundToPx()
            val spacerHeightPx = (if (compactSpacing) 10.dp else 20.dp).roundToPx()

            val maxWidthDp = if (layoutConstraints.hasBoundedWidth) layoutConstraints.maxWidth.toDp() else CoverArtSize.Hero.width
            val availableCoverHeightDp = if (viewportHeightPx != null) {
                (viewportHeightPx - textHeightPx - spacerHeightPx).toDp()
                    .coerceIn(minCoverHeight, CoverArtSize.Hero.height)
            } else {
                CoverArtSize.Hero.height
            }
            val coverWidthDp = (availableCoverHeightDp / 1.5f)
                .coerceAtMost(CoverArtSize.Hero.width)
                .coerceAtMost(maxWidthDp)
                .coerceAtLeast(minCoverSize.width)
            val coverSize = if (coverWidthDp >= CoverArtSize.Hero.width) {
                CoverArtSize.Hero
            } else {
                CoverArtSize(width = coverWidthDp)
            }

            val coverPlaceables = subcompose("cover") { coverContent(coverSize) }.map { it.measure(looseConstraints) }
            val coverHeightPx = coverPlaceables.maxOfOrNull { it.height } ?: 0
            val totalHeightPx = coverHeightPx + spacerHeightPx + textHeightPx
            val layoutWidth = if (layoutConstraints.hasBoundedWidth) {
                layoutConstraints.maxWidth
            } else {
                maxOf(
                    coverPlaceables.maxOfOrNull { it.width } ?: 0,
                    textPlaceables.maxOfOrNull { it.width } ?: 0,
                )
            }
            val layoutHeight = if (viewportHeightPx != null) maxOf(viewportHeightPx, totalHeightPx) else totalHeightPx
            val startY = ((layoutHeight - totalHeightPx) / 2).coerceAtLeast(0)

            layout(layoutWidth, layoutHeight) {
                var y = startY
                coverPlaceables.forEach { placeable ->
                    placeable.placeRelative((layoutWidth - placeable.width) / 2, y)
                }
                y += coverHeightPx + spacerHeightPx
                textPlaceables.forEach { placeable ->
                    placeable.placeRelative((layoutWidth - placeable.width) / 2, y)
                    y += placeable.height
                }
            }
        }
    }
}

@Composable
internal fun NowPlayingProgressSection(
    book: Book,
    chapterKey: ChapterKey,
    chapterLengthUtf16: Int,
    playbackState: PlaybackState,
    modifier: Modifier = Modifier,
) {
    val chapterFraction = playbackState.chapterProgressFraction(chapterKey, chapterLengthUtf16)
    val chapterPercent = playbackState.chapterProgressPercent(chapterKey, chapterLengthUtf16)
    val bookPercent = playbackState.bookProgressPercent(book)

    Column(modifier = modifier.fillMaxWidth()) {
        MorsebookProgressIndicator(
            progress = { chapterFraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .testTag(CHAPTER_PROGRESS_BAR_TEST_TAG),
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$chapterPercent%",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag(CHAPTER_PROGRESS_PERCENT_TEST_TAG),
            )
            Text(
                text = "Book $bookPercent%",
                style = MaterialTheme.typography.labelMedium,
                color = MorsebookTheme.colors.mutedText,
                modifier = Modifier.testTag(BOOK_PROGRESS_PERCENT_TEST_TAG),
            )
        }
    }
}

@Composable
internal fun NowPlayingTransportRow(
    active: Boolean,
    starting: Boolean,
    wpm: Int,
    toneHz: Int,
    onBack15: () -> Unit,
    onPlayPause: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            IconButton(
                onClick = onBack15,
                modifier = Modifier.testTag(BACK_15_BUTTON_TEST_TAG),
            ) {
                Icon(
                    imageVector = MorsebookIcons.Replay15,
                    contentDescription = "Back 15 seconds",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        PlayPauseHeroButton(
            active = active,
            starting = starting,
            onClick = onPlayPause,
        )

        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            PlaybackSettingsTrigger(
                wpm = wpm,
                toneHz = toneHz,
                onClick = onOpenSettings,
            )
        }
    }
}

@Composable
internal fun PlaybackSettingsTrigger(
    wpm: Int,
    toneHz: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val compactLayout = LocalDensity.current.fontScale >= 1.5f
    val triggerModifier = modifier
        .clip(MaterialTheme.shapes.small)
        .clickable(
            role = Role.Button,
            onClickLabel = "Open playback settings",
            onClick = onClick,
        )
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .padding(horizontal = if (compactLayout) 4.dp else 8.dp, vertical = 6.dp)
        .testTag(PLAYBACK_SETTINGS_TRIGGER_TEST_TAG)
        .semantics(mergeDescendants = true) {
            contentDescription = "Playback settings"
        }

    if (compactLayout) {
        Column(
            modifier = triggerModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                imageVector = MorsebookIcons.PlaybackSettings,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "$wpm WPM",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$toneHz Hz",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Row(
            modifier = triggerModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = MorsebookIcons.PlaybackSettings,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Column(horizontalAlignment = Alignment.Start) {
                Text(
                    text = "$wpm WPM",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$toneHz Hz",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun PlayPauseHeroButton(
    active: Boolean,
    starting: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = if (active) "Pause" else "Play"
    Box(
        modifier = modifier.size(76.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (starting) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(74.dp)
                    .testTag(PLAYBACK_STARTING_RING_TEST_TAG),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                strokeWidth = 2.5.dp,
                strokeCap = StrokeCap.Round,
            )
        }
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .size(64.dp)
                .semantics {
                    contentDescription = description
                    role = Role.Button
                },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (active) MorsebookIcons.Pause else MorsebookIcons.Play,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

@Composable
internal fun NowPlayingInlineMessages(
    startupError: StartupError?,
    hasUnsavedProgress: Boolean,
    modifier: Modifier = Modifier,
) {
    val errorText = startupError?.let(::startupErrorMessage)
    if (errorText == null && !hasUnsavedProgress) return
    Column(
        modifier = modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (errorText != null) {
            UnderstatedErrorLine(errorText)
        }
        if (hasUnsavedProgress) {
            UnderstatedErrorLine("Some reading progress couldn’t be saved.")
        }
    }
}

@Composable
private fun UnderstatedErrorLine(message: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = MorsebookIcons.Error,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}
