package com.github.danieladams456.morsebook.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.compareLibraryTitles
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.HistoryStatus
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.bookProgressFraction
import com.github.danieladams456.morsebook.app.playback.bookProgressPercent
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.CoverEdgeHighlightColor
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookLinearProgressBar
import com.github.danieladams456.morsebook.app.ui.MorsebookPrimaryPillButton
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.app.ui.PlaybackEqualizerIndicator
import com.github.danieladams456.morsebook.app.ui.STARTED_MIN_VISUAL_PROGRESS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal const val LIBRARY_EMPTY_STATE_TEST_TAG = "library-empty-state"
internal const val LIBRARY_EMPTY_CTA_TEST_TAG = "library-empty-cta"
internal const val LIBRARY_BOOK_PROGRESS_BAR_PREFIX = "library-progress-"
internal const val LIBRARY_BOOK_COMPLETED_PREFIX = "library-completed-"
internal const val LIBRARY_UNAVAILABLE_ROW_PREFIX = "library-unavailable-"
internal const val LIBRARY_PENDING_ROW_PREFIX = "library-pending-"

internal sealed interface LibraryListEntry {
    val id: String
    val title: String
    val stableKey: String

    data class Installed(val book: Book) : LibraryListEntry {
        override val id: String get() = book.id
        override val title: String get() = book.title
        override val stableKey: String get() = book.id
    }

    data class Unavailable(override val id: String, override val title: String) : LibraryListEntry {
        override val stableKey: String get() = "unavailable:$id"
    }

    data class PendingDeletion(override val id: String, override val title: String) : LibraryListEntry {
        override val stableKey: String get() = "pending:$id"
    }
}

/**
 * Builds the sorted Library presentation list:
 * - Pins the installed `lastPlayed` book first (when present, with no extra gap).
 * - Interleaves all remaining installed, unavailable, and pending-deletion entries alphabetically
 *   by [compareLibraryTitles].
 */
internal fun orderedLibraryEntries(
    books: List<Book>,
    unavailable: Map<String, String>,
    pending: Map<String, String>,
    lastPlayedBookId: String?,
): List<LibraryListEntry> {
    val pinnedBook = lastPlayedBookId?.let { id -> books.find { it.id == id } }
    val remaining = buildList<LibraryListEntry>(books.size + unavailable.size + pending.size) {
        for (book in books) {
            if (pinnedBook == null || book.id != pinnedBook.id) {
                add(LibraryListEntry.Installed(book))
            }
        }
        for ((id, title) in unavailable) {
            add(LibraryListEntry.Unavailable(id, title))
        }
        for ((id, title) in pending) {
            add(LibraryListEntry.PendingDeletion(id, title))
        }
    }.sortedWith { a, b -> compareLibraryTitles(a.title, a.id, b.title, b.id) }

    return if (pinnedBook != null) {
        buildList(remaining.size + 1) {
            add(LibraryListEntry.Installed(pinnedBook))
            addAll(remaining)
        }
    } else {
        remaining
    }
}

private enum class BookProgressKind {
    Unread,
    Started,
    Completed,
}

private fun PlaybackState.bookProgressKind(book: Book): BookProgressKind {
    val chapters = book.chapters
    if (chapters.isEmpty()) return BookProgressKind.Unread
    var readCount = 0
    var hasBookmark = false
    for (chapter in chapters) {
        val key = ChapterKey(book.id, chapter.id)
        if (key in readChapters) {
            readCount++
        } else if (key in bookmarks) {
            hasBookmark = true
        }
    }
    return when {
        readCount == chapters.size -> BookProgressKind.Completed
        readCount > 0 || hasBookmark -> BookProgressKind.Started
        else -> BookProgressKind.Unread
    }
}

@Composable
internal fun LibraryScreen(
    books: List<Book>,
    unavailable: Map<String, String>,
    pending: Map<String, String>,
    playbackState: PlaybackState,
    onOpenBook: (String) -> Unit,
    onOpenCatalog: (() -> Unit)?,
    onRepairBook: ((String) -> Unit)?,
    onDeleteBook: (suspend (String) -> Unit)?,
    onResetProgress: ((String) -> Unit)? = null,
    bottomBarClearance: Dp = 0.dp,
    listState: LazyListState = rememberLazyListState(),
) {
    val entries = remember(books, unavailable, pending, playbackState.lastPlayed?.book) {
        orderedLibraryEntries(books, unavailable, pending, playbackState.lastPlayed?.book)
    }
    var resetTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteTargetTitle by rememberSaveable { mutableStateOf("") }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { insets ->
        Column(
            modifier = Modifier
                .padding(insets)
                .fillMaxSize()
                .padding(horizontal = 20.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Library",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                if (onOpenCatalog != null) {
                    IconButton(onClick = onOpenCatalog) {
                        Icon(
                            imageVector = MorsebookIcons.Add,
                            contentDescription = "Find Books",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            if (playbackState.historyStatus == HistoryStatus.Unavailable) {
                Row(
                    modifier = Modifier.padding(bottom = 10.dp),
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

            if (entries.isEmpty()) {
                LibraryEmptyState(
                    onOpenCatalog = onOpenCatalog,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(bottom = bottomBarClearance),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp + bottomBarClearance),
                ) {
                    items(entries, key = { it.stableKey }) { entry ->
                        when (entry) {
                            is LibraryListEntry.Installed -> {
                                val installedBook = entry.book
                                val canResetProgress = onResetProgress != null &&
                                    bookHasProgressOrLastPlayed(installedBook, playbackState)
                                InstalledBookCard(
                                    book = installedBook,
                                    playbackState = playbackState,
                                    isLastPlayed = playbackState.lastPlayed?.book == installedBook.id,
                                    isPlaying = playbackState.phase == Phase.Playing &&
                                        playbackState.activeChapter?.book == installedBook.id,
                                    canResetProgress = canResetProgress,
                                    canDelete = onDeleteBook != null,
                                    onClick = { onOpenBook(installedBook.id) },
                                    onRequestResetProgress = {
                                        resetTargetId = installedBook.id
                                    },
                                    onRequestDeleteBook = {
                                        deleteTargetId = installedBook.id
                                        deleteTargetTitle = installedBook.title
                                    },
                                )
                            }
                            is LibraryListEntry.Unavailable -> {
                                UnavailableBookCard(
                                    id = entry.id,
                                    title = entry.title,
                                    onDeleteBook = onDeleteBook,
                                    onRepairBook = onRepairBook?.let { repair -> { repair(entry.id) } },
                                )
                            }
                            is LibraryListEntry.PendingDeletion -> {
                                PendingDeletionBookCard(
                                    id = entry.id,
                                    title = entry.title,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val activeResetBook = resetTargetId?.let { id -> books.find { it.id == id } }
    if (activeResetBook != null && onResetProgress != null) {
        ResetBookProgressDialog(
            bookTitle = activeResetBook.title,
            onConfirm = {
                resetTargetId = null
                onResetProgress(activeResetBook.id)
            },
            onDismiss = { resetTargetId = null },
        )
    }

    val activeDeleteId = deleteTargetId
    if (activeDeleteId != null && onDeleteBook != null) {
        val resolvedTitle = books.find { it.id == activeDeleteId }?.title ?: deleteTargetTitle
        DeleteBookDialog(
            bookId = activeDeleteId,
            bookTitle = resolvedTitle,
            onDeleteBook = onDeleteBook,
            onDismiss = { deleteTargetId = null },
        )
    }
}

@Composable
private fun InstalledBookCard(
    book: Book,
    playbackState: PlaybackState,
    isLastPlayed: Boolean,
    isPlaying: Boolean,
    canResetProgress: Boolean,
    canDelete: Boolean,
    onClick: () -> Unit,
    onRequestResetProgress: () -> Unit,
    onRequestDeleteBook: () -> Unit,
) {
    var menuOpen by remember(book.id) { mutableStateOf(false) }
    val hasMenu = canResetProgress || canDelete
    val progressKind = playbackState.bookProgressKind(book)
    val progressFraction = if (progressKind == BookProgressKind.Started) {
        playbackState.bookProgressFraction(book)
    } else {
        0f
    }
    val progressPercent = if (progressKind == BookProgressKind.Started) {
        playbackState.bookProgressPercent(book)
    } else {
        0
    }
    val cardShape = RoundedCornerShape(16.dp)

    Box(Modifier.fillMaxWidth().testTag("book-row-${book.id}")) {
        Surface(
            shape = cardShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = if (hasMenu) ({ menuOpen = true }) else null,
                    onLongClickLabel = if (hasMenu) "Book options" else null,
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                BookCoverArt(
                    book = book,
                    size = CoverArtSize.Compact,
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isLastPlayed || isPlaying) {
                            PlaybackEqualizerIndicator(
                                isPlaying = isPlaying,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(18.dp),
                            )
                        }
                    }

                    val authors = book.compactAuthors
                    val showMetadataRow = authors.isNotBlank() || progressKind != BookProgressKind.Unread
                    if (showMetadataRow) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (authors.isNotBlank()) {
                                Text(
                                    text = authors,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }

                            when (progressKind) {
                                BookProgressKind.Completed -> {
                                    Row(
                                        modifier = Modifier
                                            .testTag("$LIBRARY_BOOK_COMPLETED_PREFIX${book.id}")
                                            .semantics(mergeDescendants = true) {},
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            imageVector = MorsebookIcons.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "Read",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.secondary,
                                        )
                                    }
                                }
                                BookProgressKind.Started -> {
                                    Text(
                                        text = "$progressPercent%",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MorsebookTheme.colors.mutedText,
                                    )
                                }
                                BookProgressKind.Unread -> Unit
                            }
                        }
                    }

                    if (progressKind == BookProgressKind.Started) {
                        Spacer(Modifier.height(4.dp))
                        MorsebookLinearProgressBar(
                            progress = progressFraction,
                            minVisualFill = STARTED_MIN_VISUAL_PROGRESS,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("$LIBRARY_BOOK_PROGRESS_BAR_PREFIX${book.id}"),
                        )
                    }
                }
            }
        }

        if (hasMenu) {
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
            ) {
                BookActionMenuItems(
                    canResetProgress = canResetProgress,
                    canDelete = canDelete,
                    onResetProgress = {
                        menuOpen = false
                        onRequestResetProgress()
                    },
                    onDeleteBook = {
                        menuOpen = false
                        onRequestDeleteBook()
                    },
                )
            }
        }
    }
}

@Composable
private fun UnavailableBookCard(
    id: String,
    title: String,
    onDeleteBook: (suspend (String) -> Unit)?,
    onRepairBook: (() -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    var confirm by rememberSaveable(id) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val interactive = onDeleteBook != null || onRepairBook != null

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MorsebookTheme.colors.mutedText,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("$LIBRARY_UNAVAILABLE_ROW_PREFIX$id")
            .then(
                if (interactive) {
                    Modifier.clickable(
                        role = Role.Button,
                        onClick = {
                            failed = false
                            confirm = true
                        },
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        StatusCardBody(
            title = title,
            status = "Unable to load",
            statusColor = MaterialTheme.colorScheme.error,
        )
    }

    if (confirm && interactive) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirm = false },
            title = { Text("Unable to load $title") },
            text = {
                Text(
                    if (failed) {
                        "Couldn’t delete this book. Try again."
                    } else {
                        "Some book files may be missing or damaged. Removing this book also deletes its reading progress from this device."
                    },
                )
            },
            confirmButton = {
                if (onRepairBook != null) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            confirm = false
                            onRepairBook()
                        },
                    ) { Text("Repair book") }
                }
                if (onDeleteBook != null) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            failed = false
                            busy = true
                            scope.launch {
                                try {
                                    onDeleteBook(id)
                                    confirm = false
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    failed = true
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    ) { Text("Remove book") }
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { confirm = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun PendingDeletionBookCard(
    id: String,
    title: String,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MorsebookTheme.colors.mutedText,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("$LIBRARY_PENDING_ROW_PREFIX$id"),
    ) {
        StatusCardBody(
            title = title,
            status = "Deletion pending. Will retry at startup.",
            statusColor = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun StatusCardBody(
    title: String,
    status: String,
    statusColor: androidx.compose.ui.graphics.Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(CoverArtSize.Compact.cornerRadius),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, CoverEdgeHighlightColor),
            modifier = Modifier.size(CoverArtSize.Compact.width, CoverArtSize.Compact.height),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = MorsebookIcons.Error,
                    contentDescription = null,
                    tint = statusColor.copy(alpha = 0.85f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MorsebookTheme.colors.mutedText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor,
            )
        }
    }
}

@Composable
private fun LibraryEmptyState(
    onOpenCatalog: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.testTag(LIBRARY_EMPTY_STATE_TEST_TAG),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Your library is empty",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Browse classic books offline and add them to start listening in Morse code.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (onOpenCatalog != null) {
                Spacer(Modifier.height(4.dp))
                MorsebookPrimaryPillButton(
                    onClick = onOpenCatalog,
                    modifier = Modifier.testTag(LIBRARY_EMPTY_CTA_TEST_TAG),
                ) {
                    Text(
                        text = "Find Books",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}
