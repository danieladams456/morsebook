package com.github.danieladams456.morsebook.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Shared Book-level menu entries used by both `Library` card long-press and `Book` top-bar `⋮`.
 */
@Composable
internal fun BookActionMenuItems(
    canResetProgress: Boolean,
    canDelete: Boolean,
    onResetProgress: () -> Unit,
    onDeleteBook: () -> Unit,
) {
    if (canResetProgress) {
        DropdownMenuItem(
            text = { Text("Reset progress") },
            onClick = onResetProgress,
        )
    }
    if (canDelete) {
        DropdownMenuItem(
            text = { Text("Delete book") },
            onClick = onDeleteBook,
        )
    }
}

/**
 * Shared Chapter-level menu entries used by both `Book` chapter-row long-press and `Now Playing`
 * top-bar `⋮`.
 * - Unread: `Mark as read`
 * - Partially read: `Mark as read`, `Reset progress`
 * - Read: `Mark as unread`
 */
@Composable
internal fun ChapterActionMenuItems(
    isRead: Boolean,
    isPartial: Boolean,
    onMarkRead: () -> Unit,
    onMarkUnread: () -> Unit,
) {
    if (isRead) {
        DropdownMenuItem(
            text = { Text("Mark as unread") },
            onClick = onMarkUnread,
        )
    } else {
        DropdownMenuItem(
            text = { Text("Mark as read") },
            onClick = onMarkRead,
        )
        if (isPartial) {
            DropdownMenuItem(
                text = { Text("Reset progress") },
                onClick = onMarkUnread,
            )
        }
    }
}

@Composable
internal fun ResetBookProgressDialog(
    bookTitle: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reset reading progress?") },
        text = {
            Text("This clears all bookmarks and read status for $bookTitle.")
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Reset") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
internal fun DeleteBookDialog(
    bookId: String,
    bookTitle: String,
    onDeleteBook: suspend (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(bookId) { mutableStateOf(false) }
    var failed by remember(bookId) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Delete $bookTitle?") },
        text = {
            Text(
                if (failed) {
                    "Couldn’t delete this book. Try again."
                } else {
                    "This removes the book and its reading progress from this device."
                },
            )
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    failed = false
                    busy = true
                    scope.launch {
                        try {
                            onDeleteBook(bookId)
                            onDismiss()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text("Delete") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}
