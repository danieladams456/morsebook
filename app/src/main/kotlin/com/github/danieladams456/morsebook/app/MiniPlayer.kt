package com.github.danieladams456.morsebook.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.chapterProgressFraction
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import morsebook.v1.Chapter

internal const val MINI_PLAYER_TEST_TAG = "mini-player"
internal const val MINI_PLAYER_BODY_TEST_TAG = "mini-player-body"
internal const val MINI_PLAYER_BACK_15_TEST_TAG = "mini-player-back-15"
internal const val MINI_PLAYER_PLAY_PAUSE_TEST_TAG = "mini-player-play-pause"
internal const val MINI_PLAYER_PROGRESS_TEST_TAG = "mini-player-progress"
internal val MINI_PLAYER_CLEARANCE = 96.dp

internal fun miniPlayerClearanceForFontScale(fontScale: Float): Dp =
    MINI_PLAYER_CLEARANCE + ((fontScale - 1f).coerceAtLeast(0f) * 44f).dp

/**
 * Persistent floating Mini Player displayed across browse screens (`Library`, `Book`,
 * `Find Books`, and `Book Details`) whenever `lastPlayed` resolves to an installed chapter.
 */
@Composable
internal fun MiniPlayer(
    book: Book,
    chapter: Chapter,
    playbackState: PlaybackState,
    onOpenNowPlaying: () -> Unit,
    onBack15: () -> Unit,
    onPlayPause: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val key = ChapterKey(book.id, chapter.id)
    val active = playbackState.phase != Phase.Paused && playbackState.activeChapter == key
    val progress = playbackState.chapterProgressFraction(key, chapter.textLengthUtf16)
    val trackColor = MorsebookTheme.colors.progressTrack
    val progressColor = MaterialTheme.colorScheme.primary

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag(MINI_PLAYER_TEST_TAG),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Open Now Playing",
                            onClick = onOpenNowPlaying,
                        )
                        .testTag(MINI_PLAYER_BODY_TEST_TAG)
                        .padding(end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BookCoverArt(
                        book = book,
                        size = CoverArtSize.Thumbnail,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 14.sp,
                                lineHeight = 19.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = chapter.title,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                IconButton(
                    onClick = onBack15,
                    modifier = Modifier.testTag(MINI_PLAYER_BACK_15_TEST_TAG),
                ) {
                    Icon(
                        imageVector = MorsebookIcons.Replay15,
                        contentDescription = "Back 15 seconds",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(24.dp),
                    )
                }

                IconButton(
                    onClick = onPlayPause,
                    modifier = Modifier.testTag(MINI_PLAYER_PLAY_PAUSE_TEST_TAG),
                ) {
                    Icon(
                        imageVector = if (active) MorsebookIcons.Pause else MorsebookIcons.Play,
                        contentDescription = if (active) "Pause" else "Play",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .progressSemantics(progress)
                    .semantics { contentDescription = "Chapter progress" }
                    .testTag(MINI_PLAYER_PROGRESS_TEST_TAG),
            ) {
                drawRect(color = trackColor, topLeft = Offset.Zero, size = size)
                val fillWidth = size.width * progress.coerceIn(0f, 1f)
                if (fillWidth > 0f) {
                    drawRect(
                        color = progressColor,
                        topLeft = Offset.Zero,
                        size = Size(fillWidth, size.height),
                    )
                }
            }
        }
    }
}
