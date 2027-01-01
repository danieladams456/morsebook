package com.github.danieladams456.morsebook.app

import android.graphics.Bitmap
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.HistoryStatus
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.bookProgressPercent
import com.github.danieladams456.morsebook.app.playback.chapterProgressFraction
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.CoverBackdrop
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookLinearProgressBar
import com.github.danieladams456.morsebook.app.ui.MorsebookPrimaryPillButton
import com.github.danieladams456.morsebook.app.ui.MorsebookSecondaryPillButton
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.app.ui.PlaybackEqualizerIndicator
import com.github.danieladams456.morsebook.app.ui.STARTED_MIN_VISUAL_PROGRESS
import com.github.danieladams456.morsebook.app.ui.rememberCoverArtBitmap
import com.github.danieladams456.morsebook.app.ui.rememberCoverTint
import morsebook.v1.Chapter

internal const val BOOK_SCREEN_TEST_TAG = "book-screen"
internal const val BOOK_HERO_COVER_TEST_TAG = "book-hero-cover"
internal const val BOOK_HERO_ACTION_TEST_TAG = "book-hero-action"
internal const val BOOK_STICKY_TITLE_TEST_TAG = "book-sticky-title"
internal const val BOOK_OVERFLOW_BUTTON_TEST_TAG = "book-overflow-button"
internal val BOOK_HERO_COVER_SIZE = CoverArtSize(width = 136.dp, cornerRadius = 10.dp, shadowElevation = 10.dp)
internal val BOOK_COMPACT_HERO_COVER_SIZE = CoverArtSize(width = 72.dp, cornerRadius = 8.dp, shadowElevation = 6.dp)
private val BOOK_COMPACT_HERO_HEIGHT_THRESHOLD = 520.dp

internal sealed interface BookHeroAction {
    data class NowPlaying(val chapter: ChapterKey) : BookHeroAction
    data class StartListening(val chapter: ChapterKey) : BookHeroAction
    data class Continue(val chapter: ChapterKey) : BookHeroAction
    data object ResetProgress : BookHeroAction
}

internal fun resolveBookHeroAction(book: Book, state: PlaybackState): BookHeroAction? {
    val chapters = book.chapters
    if (chapters.isEmpty()) return null

    val active = state.activeChapter
    if (state.phase != Phase.Paused && active != null && active.book == book.id) {
        if (chapters.any { it.id == active.chapter }) {
            return BookHeroAction.NowPlaying(active)
        }
    }

    val allRead = chapters.all { ChapterKey(book.id, it.id) in state.readChapters }
    if (allRead) return BookHeroAction.ResetProgress

    val hasAnyProgress = chapters.any {
        val key = ChapterKey(book.id, it.id)
        key in state.readChapters || key in state.bookmarks
    }
    val lastPlayedInBook = state.lastPlayed?.takeIf { lp ->
        lp.book == book.id && chapters.any { it.id == lp.chapter }
    }
    if (!hasAnyProgress && lastPlayedInBook == null) {
        return BookHeroAction.StartListening(ChapterKey(book.id, chapters.first().id))
    }

    val continueTarget = if (lastPlayedInBook != null && lastPlayedInBook !in state.readChapters) {
        lastPlayedInBook
    } else {
        val firstPartial = chapters.firstOrNull {
            val key = ChapterKey(book.id, it.id)
            key in state.bookmarks && key !in state.readChapters
        }
        val target = firstPartial ?: chapters.first { ChapterKey(book.id, it.id) !in state.readChapters }
        ChapterKey(book.id, target.id)
    }
    return BookHeroAction.Continue(continueTarget)
}

internal fun bookHasProgressOrLastPlayed(book: Book, state: PlaybackState): Boolean {
    if (state.lastPlayed?.book == book.id) return true
    return book.chapters.any {
        val key = ChapterKey(book.id, it.id)
        key in state.readChapters || key in state.bookmarks
    }
}

private fun bookSummaryText(book: Book, state: PlaybackState): String {
    val total = book.chapters.size
    if (total == 0) return ""
    val readCount = book.chapters.count { ChapterKey(book.id, it.id) in state.readChapters }
    val hasBookmark = book.chapters.any { ChapterKey(book.id, it.id) in state.bookmarks }
    val chapterWord = if (total == 1) "chapter" else "chapters"
    return when {
        readCount == total -> if (total == 1) "1 chapter · Read" else "All $total chapters read"
        readCount > 0 || hasBookmark -> "$readCount of $total $chapterWord · ${state.bookProgressPercent(book)}%"
        else -> "$total $chapterWord"
    }
}

@Composable
internal fun BookScreen(
    book: Book,
    playbackState: PlaybackState,
    onBack: () -> Unit,
    onOpenChapter: (ChapterKey) -> Unit,
    onHeroNowPlaying: (ChapterKey) -> Unit,
    onHeroPlay: (ChapterKey) -> Unit,
    onSetChapterRead: (ChapterKey, Boolean) -> Unit,
    onResetProgress: (() -> Unit)? = null,
    onDeleteBook: (suspend (String) -> Unit)? = null,
    bottomBarClearance: Dp = 0.dp,
    listState: LazyListState = rememberLazyListState(),
    coverBitmapOverride: Bitmap? = null,
) {
    val coverBitmap = coverBitmapOverride ?: rememberCoverArtBitmap(
        book = book.metadata,
        coverFile = book.coverFile,
        installed = book,
        size = BOOK_HERO_COVER_SIZE,
    )
    val backdropTint = rememberCoverTint(book.metadata, coverBitmap)
    val heroAction = remember(book, playbackState, onResetProgress) {
        resolveBookHeroAction(book, playbackState)?.takeUnless {
            it is BookHeroAction.ResetProgress && onResetProgress == null
        }
    }
    val canResetProgress = onResetProgress != null && bookHasProgressOrLastPlayed(book, playbackState)
    val hasOverflowMenu = canResetProgress || onDeleteBook != null

    var overflowOpen by remember { mutableStateOf(false) }
    var showResetConfirm by rememberSaveable(book.id) { mutableStateOf(false) }
    var showDeleteConfirm by rememberSaveable(book.id) { mutableStateOf(false) }

    val heroIndex = if (playbackState.historyStatus == HistoryStatus.Unavailable) 1 else 0
    val stickyTitleAlpha by remember(listState, heroIndex) {
        derivedStateOf {
            val heroInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "hero" }
            if (heroInfo == null) {
                if (listState.firstVisibleItemIndex > heroIndex) 1f else 0f
            } else {
                val scrolledPastPx = -heroInfo.offset
                val fadeStartPx = heroInfo.size * 0.55f
                val fadeSpanPx = (heroInfo.size * 0.25f).coerceAtLeast(1f)
                ((scrolledPastPx - fadeStartPx) / fadeSpanPx).coerceIn(0f, 1f)
            }
        }
    }

    CoverBackdrop(
        tint = backdropTint,
        modifier = Modifier
            .fillMaxSize()
            .testTag(BOOK_SCREEN_TEST_TAG),
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = MorsebookIcons.Back,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (stickyTitleAlpha > 0.01f) {
                            Text(
                                text = book.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .graphicsLayer { alpha = stickyTitleAlpha }
                                    .testTag(BOOK_STICKY_TITLE_TEST_TAG),
                            )
                        }
                    }

                    if (hasOverflowMenu) {
                        Box {
                            IconButton(
                                onClick = { overflowOpen = true },
                                modifier = Modifier.testTag(BOOK_OVERFLOW_BUTTON_TEST_TAG),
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
                                BookActionMenuItems(
                                    canResetProgress = canResetProgress,
                                    canDelete = onDeleteBook != null,
                                    onResetProgress = {
                                        overflowOpen = false
                                        showResetConfirm = true
                                    },
                                    onDeleteBook = {
                                        overflowOpen = false
                                        showDeleteConfirm = true
                                    },
                                )
                            }
                        }
                    }
                }
            },
        ) { insets ->
            BoxWithConstraints(
                modifier = Modifier
                    .padding(insets)
                    .fillMaxSize(),
            ) {
                val compactHero = maxHeight < BOOK_COMPACT_HERO_HEIGHT_THRESHOLD
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        bottom = 16.dp + bottomBarClearance,
                    ),
                ) {
                    if (playbackState.historyStatus == HistoryStatus.Unavailable) {
                        item(key = "history-unavailable") {
                            Row(
                                modifier = Modifier.padding(bottom = 8.dp),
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
                                    text = "Reading history unavailable",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }

                    item(key = "hero") {
                        BookHeroHeader(
                            book = book,
                            coverBitmap = coverBitmap,
                            summary = bookSummaryText(book, playbackState),
                            action = heroAction,
                            compact = compactHero,
                            onAction = { action ->
                                when (action) {
                                    is BookHeroAction.NowPlaying -> onHeroNowPlaying(action.chapter)
                                    is BookHeroAction.StartListening -> onHeroPlay(action.chapter)
                                    is BookHeroAction.Continue -> onHeroPlay(action.chapter)
                                    BookHeroAction.ResetProgress -> showResetConfirm = true
                                }
                            },
                            modifier = Modifier.padding(
                                top = 4.dp,
                                bottom = if (compactHero) 12.dp else 18.dp,
                            ),
                        )
                    }

                    items(book.chapters, key = { it.id }) { chapter ->
                        val key = ChapterKey(book.id, chapter.id)
                        val isRead = key in playbackState.readChapters
                        val isPartial = !isRead && key in playbackState.bookmarks
                        val isLastPlayed = playbackState.lastPlayed == key
                        val isPlaying = playbackState.phase == Phase.Playing && playbackState.activeChapter == key
                        val progress = if (isPartial) {
                            playbackState.chapterProgressFraction(key, chapter.textLengthUtf16)
                        } else {
                            null
                        }
                        ChapterRow(
                            chapter = chapter,
                            isLastPlayed = isLastPlayed,
                            isPlaying = isPlaying,
                            isRead = isRead,
                            isPartial = isPartial,
                            partialProgress = progress,
                            onClick = { onOpenChapter(key) },
                            onMarkRead = { onSetChapterRead(key, true) },
                            onMarkUnread = { onSetChapterRead(key, false) },
                        )
                    }
                }
            }
        }
    }

    if (showResetConfirm && onResetProgress != null) {
        ResetBookProgressDialog(
            bookTitle = book.title,
            onConfirm = {
                showResetConfirm = false
                onResetProgress()
            },
            onDismiss = { showResetConfirm = false },
        )
    }

    if (showDeleteConfirm && onDeleteBook != null) {
        DeleteBookDialog(
            bookId = book.id,
            bookTitle = book.title,
            onDeleteBook = onDeleteBook,
            onDismiss = { showDeleteConfirm = false },
        )
    }
}

@Composable
private fun BookHeroHeader(
    book: Book,
    coverBitmap: Bitmap?,
    summary: String,
    action: BookHeroAction?,
    compact: Boolean,
    onAction: (BookHeroAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (compact) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            BookCoverArt(
                book = book.metadata,
                bitmap = coverBitmap,
                size = BOOK_COMPACT_HERO_COVER_SIZE,
                crossfadeUpgrade = true,
                modifier = Modifier.testTag(BOOK_HERO_COVER_TEST_TAG),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                if (book.subtitle.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = book.subtitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (book.authors.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = book.authors,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (summary.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MorsebookTheme.colors.mutedText,
                    )
                }
                if (action != null) {
                    Spacer(Modifier.height(10.dp))
                    BookHeroActionButton(
                        action = action,
                        compact = true,
                        onClick = { onAction(action) },
                    )
                }
            }
        }
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BookCoverArt(
            book = book.metadata,
            bitmap = coverBitmap,
            size = BOOK_HERO_COVER_SIZE,
            crossfadeUpgrade = true,
            modifier = Modifier.testTag(BOOK_HERO_COVER_TEST_TAG),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = book.title,
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (book.subtitle.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = book.subtitle,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (book.authors.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = book.authors,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (summary.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MorsebookTheme.colors.mutedText,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(Modifier.height(14.dp))
            BookHeroActionButton(
                action = action,
                compact = false,
                onClick = { onAction(action) },
            )
        }
    }
}

@Composable
private fun BookHeroActionButton(
    action: BookHeroAction,
    compact: Boolean,
    onClick: () -> Unit,
) {
    when (action) {
        is BookHeroAction.NowPlaying -> {
            MorsebookPrimaryPillButton(
                onClick = onClick,
                compact = compact,
                modifier = Modifier.testTag(BOOK_HERO_ACTION_TEST_TAG),
            ) {
                Icon(
                    imageVector = MorsebookIcons.ActivePlayback,
                    contentDescription = null,
                    tint = LocalContentColor.current,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = "Now Playing",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
        is BookHeroAction.StartListening -> {
            MorsebookPrimaryPillButton(
                onClick = onClick,
                compact = compact,
                modifier = Modifier.testTag(BOOK_HERO_ACTION_TEST_TAG),
            ) {
                Icon(
                    imageVector = MorsebookIcons.Play,
                    contentDescription = null,
                    tint = LocalContentColor.current,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = "Start listening",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
        is BookHeroAction.Continue -> {
            MorsebookPrimaryPillButton(
                onClick = onClick,
                compact = compact,
                modifier = Modifier.testTag(BOOK_HERO_ACTION_TEST_TAG),
            ) {
                Icon(
                    imageVector = MorsebookIcons.Play,
                    contentDescription = null,
                    tint = LocalContentColor.current,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = "Continue",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
        BookHeroAction.ResetProgress -> {
            MorsebookSecondaryPillButton(
                onClick = onClick,
                compact = compact,
                modifier = Modifier.testTag(BOOK_HERO_ACTION_TEST_TAG),
            ) {
                Text(
                    text = "Reset progress",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                )
            }
        }
    }
}

@Composable
private fun ChapterRow(
    chapter: Chapter,
    isLastPlayed: Boolean,
    isPlaying: Boolean,
    isRead: Boolean,
    isPartial: Boolean,
    partialProgress: Float?,
    onClick: () -> Unit,
    onMarkRead: () -> Unit,
    onMarkUnread: () -> Unit,
) {
    var menuOpen by remember(chapter.id) { mutableStateOf(false) }
    val containerColor = if (isLastPlayed) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        Color.Transparent
    }
    val titleColor = when {
        isLastPlayed -> MaterialTheme.colorScheme.onSurface
        isRead -> MorsebookTheme.colors.mutedText
        else -> MaterialTheme.colorScheme.onSurface
    }
    val rowShape = RoundedCornerShape(14.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .testTag("chapter-row-${chapter.id}"),
    ) {
        Surface(
            shape = rowShape,
            color = containerColor,
            contentColor = titleColor,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(rowShape)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuOpen = true },
                    onLongClickLabel = "Change reading status",
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = chapter.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = titleColor,
                        modifier = Modifier.weight(1f),
                    )
                    if (isRead) {
                        Icon(
                            imageVector = MorsebookIcons.Check,
                            contentDescription = "Read",
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (isLastPlayed || isPlaying) {
                        PlaybackEqualizerIndicator(
                            isPlaying = isPlaying,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (partialProgress != null) {
                    MorsebookLinearProgressBar(
                        progress = partialProgress,
                        minVisualFill = STARTED_MIN_VISUAL_PROGRESS,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "Partially read" },
                    )
                }
            }
        }

        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
        ) {
            ChapterActionMenuItems(
                isRead = isRead,
                isPartial = isPartial,
                onMarkRead = {
                    menuOpen = false
                    onMarkRead()
                },
                onMarkUnread = {
                    menuOpen = false
                    onMarkUnread()
                },
            )
        }
    }
}
