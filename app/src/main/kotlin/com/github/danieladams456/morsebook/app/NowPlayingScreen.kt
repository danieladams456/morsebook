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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.HistoryStatus
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.StartupError
import com.github.danieladams456.morsebook.app.playback.bookProgressPercent
import com.github.danieladams456.morsebook.app.playback.chapterProgressFraction
import com.github.danieladams456.morsebook.app.playback.chapterProgressPercent
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.CoverBackdrop
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.app.ui.rememberCoverArtBitmap
import com.github.danieladams456.morsebook.app.ui.rememberCoverTint
import kotlin.time.Duration.Companion.seconds
import morsebook.v1.Chapter

internal const val NOW_PLAYING_SCREEN_TEST_TAG = "now-playing-screen"
internal const val NOW_PLAYING_COVER_TEST_TAG = "now-playing-cover"
internal const val PLAYBACK_STARTING_RING_TEST_TAG = "playback-starting-ring"
internal const val BACK_15_BUTTON_TEST_TAG = "back-15-button"
internal const val PLAYBACK_SETTINGS_TRIGGER_TEST_TAG = "playback-settings-trigger"
internal const val CHAPTER_PROGRESS_BAR_TEST_TAG = "chapter-progress-bar"
internal const val CHAPTER_PROGRESS_PERCENT_TEST_TAG = "chapter-progress-percent"
internal const val BOOK_PROGRESS_PERCENT_TEST_TAG = "book-progress-percent"
internal const val COVER_SCALE_PAUSED = 0.94f
internal const val COVER_SCALE_PLAYING = 1.0f

private const val BACK_STEP_SECONDS = 15

@Composable
internal fun NowPlayingScreen(
    book: Book,
    chapter: Chapter,
    playbackState: PlaybackState,
    playback: PlaybackControls,
    anchor: MutableState<Int?>?,
    onBack: () -> Unit,
    coverBitmapOverride: Bitmap? = null,
) {
    val key = ChapterKey(book.id, chapter.id)
    val selected = playbackState.selected == key
    val isPlaying = selected && playbackState.phase == Phase.Playing
    val active = selected && playbackState.phase != Phase.Paused
    var showSettingsSheet by remember { mutableStateOf(false) }

    val coverBitmap = coverBitmapOverride
        ?: rememberCoverArtBitmap(book.metadata, book.coverFile, book, CoverArtSize.Compact)
    val backdropTint = rememberCoverTint(book.metadata, coverBitmap)
    val coverScale by animateFloatAsState(
        targetValue = if (isPlaying) COVER_SCALE_PLAYING else COVER_SCALE_PAUSED,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "nowPlayingCoverScale",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag(NOW_PLAYING_SCREEN_TEST_TAG)
            .semantics {
                testTagsAsResourceId = true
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
                    val compactViewport = maxHeight < 420.dp || fontScale >= 1.5f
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
                                    MorsebookIcons.Back,
                                    contentDescription = "Back",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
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

                        NowPlayingCompactHeader(
                            book = book,
                            chapter = chapter,
                            coverBitmap = coverBitmap,
                            coverScale = coverScale,
                            modifier = Modifier.padding(bottom = 14.dp),
                        )

                        if (compactViewport) {
                            if (selected) {
                                ChapterTextPane(
                                    chapter = key,
                                    state = playbackState,
                                    playback = playback,
                                    retainedAnchor = anchor,
                                    fillAvailableHeight = false,
                                )
                            }
                        } else {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                if (selected) {
                                    ChapterTextPane(
                                        chapter = key,
                                        state = playbackState,
                                        playback = playback,
                                        retainedAnchor = anchor,
                                        fillAvailableHeight = true,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        NowPlayingInlineMessages(
                            startupError = if (selected) playbackState.startupError else null,
                            hasUnsavedProgress = playbackState.unsavedChapters.isNotEmpty(),
                        )

                        NowPlayingProgressSection(
                            book = book,
                            chapterKey = key,
                            chapterLengthUtf16 = chapter.textLengthUtf16,
                            playbackState = playbackState,
                        )

                        NowPlayingTransportRow(
                            selected = selected,
                            phase = playbackState.phase,
                            wpm = playbackState.settings.wpm,
                            toneHz = playbackState.settings.toneHz,
                            onBack15 = { playback.seekBy((-BACK_STEP_SECONDS).seconds) },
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
    selected: Boolean,
    phase: Phase,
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
                enabled = selected,
                modifier = Modifier.testTag(BACK_15_BUTTON_TEST_TAG),
            ) {
                Icon(
                    imageVector = MorsebookIcons.Replay15,
                    contentDescription = "Back 15 seconds",
                    tint = if (selected) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MorsebookTheme.colors.mutedText
                    },
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        PlayPauseHeroButton(
            phase = phase,
            selected = selected,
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
    Row(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(
                role = Role.Button,
                onClickLabel = "Open playback settings",
                onClick = onClick,
            )
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(PLAYBACK_SETTINGS_TRIGGER_TEST_TAG)
            .semantics(mergeDescendants = true) {
                contentDescription = "Playback settings"
            },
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

@Composable
internal fun PlayPauseHeroButton(
    phase: Phase,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = selected && phase != Phase.Paused
    val starting = selected && phase == Phase.Starting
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
    val errorText = when (startupError) {
        StartupError.FocusDenied -> "Audio focus unavailable. Please try again."
        StartupError.PlaybackFailed -> "Couldn’t start playback. Please try again."
        StartupError.CompletionSaveFailed -> "Couldn’t save chapter completion."
        null -> null
    }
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
