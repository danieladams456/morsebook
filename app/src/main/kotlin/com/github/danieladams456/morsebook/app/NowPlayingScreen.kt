package com.github.danieladams456.morsebook.app

import android.graphics.Bitmap
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.danieladams456.morsebook.TONE_HZ_RANGE
import com.github.danieladams456.morsebook.WPM_RANGE
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.HistoryStatus
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.StartupError
import com.github.danieladams456.morsebook.app.playback.progress
import com.github.danieladams456.morsebook.app.playback.successor
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.CoverBackdrop
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.app.ui.rememberCoverArtBitmap
import com.github.danieladams456.morsebook.app.ui.rememberCoverTint
import morsebook.v1.Chapter

internal const val NOW_PLAYING_SCREEN_TEST_TAG = "now-playing-screen"
internal const val NOW_PLAYING_COVER_TEST_TAG = "now-playing-cover"
internal const val PLAYBACK_STARTING_RING_TEST_TAG = "playback-starting-ring"
internal const val COVER_SCALE_PAUSED = 0.94f
internal const val COVER_SCALE_PLAYING = 1.0f

private const val TONE_STEP_HZ = 10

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
    var passageReset by remember(key) { mutableIntStateOf(0) }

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
                    // Keep reading prose fixed-budget on standard viewports while letting
                    // tiny/scaled viewports scroll cleanly until #96 moves CW controls to the sheet.
                    val fontScale = LocalDensity.current.fontScale
                    val compactViewport = maxHeight < 420.dp || fontScale > 1.2f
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
                            modifier = Modifier.padding(bottom = 12.dp),
                        )

                        if (selected) {
                            val paneContainerModifier = if (compactViewport) {
                                Modifier.fillMaxWidth()
                            } else {
                                Modifier.weight(1f).fillMaxWidth()
                            }
                            Box(paneContainerModifier) {
                                key(passageReset) {
                                    ChapterTextPane(
                                        chapter = key,
                                        state = playbackState,
                                        playback = playback,
                                        retainedAnchor = anchor,
                                        fillAvailableHeight = !compactViewport,
                                    )
                                }
                            }
                        } else if (!compactViewport) {
                            Spacer(Modifier.weight(1f))
                        }

                        Spacer(Modifier.height(8.dp))

                        NowPlayingInlineMessages(
                            startupError = if (selected) playbackState.startupError else null,
                            hasUnsavedProgress = playbackState.unsavedChapters.isNotEmpty(),
                        )

                        val progress = when {
                            key in playbackState.readChapters -> 1f
                            chapter.textLengthUtf16 > 0 -> playbackState.progress(key, chapter.textLengthUtf16) ?: 0f
                            else -> 0f
                        }
                        MorsebookProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        )

                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                enabled = selected,
                                onClick = {
                                    anchor?.value = null
                                    passageReset++
                                    playback.restart()
                                },
                            ) { Text("Restart") }

                            PlayPauseHeroButton(
                                phase = playbackState.phase,
                                selected = selected,
                                onClick = {
                                    if (active) playback.pause() else playback.requestPlay(key)
                                },
                            )

                            TextButton(
                                enabled = selected && playbackState.successor(book) != null,
                                onClick = { playback.next(key) },
                            ) { Text("Next") }
                        }

                        val settings = playbackState.settings
                        NowPlayingSettingRow(
                            label = "CW speed",
                            value = "${settings.wpm} WPM",
                            canDecrease = settings.wpm > WPM_RANGE.first,
                            canIncrease = settings.wpm < WPM_RANGE.last,
                            decrease = { playback.adjustSettings(wpmDelta = -1) },
                            increase = { playback.adjustSettings(wpmDelta = 1) },
                        )
                        NowPlayingSettingRow(
                            label = "Tone",
                            value = "${settings.toneHz} Hz",
                            canDecrease = settings.toneHz > TONE_HZ_RANGE.first,
                            canIncrease = settings.toneHz < TONE_HZ_RANGE.last,
                            decrease = { playback.adjustSettings(toneDelta = -TONE_STEP_HZ) },
                            increase = { playback.adjustSettings(toneDelta = TONE_STEP_HZ) },
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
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
        modifier = modifier.fillMaxWidth().padding(bottom = 4.dp),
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

@Composable
private fun NowPlayingSettingRow(
    label: String,
    value: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    decrease: () -> Unit,
    increase: () -> Unit,
) {
    Row(
        modifier = Modifier.height(38.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$label $value", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        IconButton(onClick = decrease, enabled = canDecrease, modifier = Modifier.size(38.dp)) {
            Icon(
                MorsebookIcons.Minus,
                contentDescription = "Decrease $label",
                tint = if (canDecrease) MaterialTheme.colorScheme.onSurface else MorsebookTheme.colors.mutedText,
            )
        }
        IconButton(onClick = increase, enabled = canIncrease, modifier = Modifier.size(38.dp)) {
            Icon(
                MorsebookIcons.Add,
                contentDescription = "Increase $label",
                tint = if (canIncrease) MaterialTheme.colorScheme.onSurface else MorsebookTheme.colors.mutedText,
            )
        }
    }
}
