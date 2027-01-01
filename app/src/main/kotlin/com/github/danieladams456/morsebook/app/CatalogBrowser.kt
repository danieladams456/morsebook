package com.github.danieladams456.morsebook.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowserModel
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.catalog.CatalogSelection

private val CatalogSelection.providerName: String
    get() = when (metadata.source.type) {
        morsebook.v1.SourceType.STANDARD_EBOOKS -> "Standard Ebooks"
        morsebook.v1.SourceType.PROJECT_GUTENBERG -> "Project Gutenberg"
        else -> error("Unsupported provider")
    }

@Composable
internal fun CatalogBrowser(
    model: CatalogBrowserModel,
    close: () -> Unit,
    open: (String) -> Unit,
    canOpen: Boolean = true,
    isRepair: Boolean = false,
    fetchCoverPreview: (suspend (morsebook.v1.Book) -> Unit)? = null,
    bottomBarClearance: Dp = 0.dp,
) {
    val books by model.books.collectAsStateWithLifecycle()
    val unavailable by model.unavailableTitles.collectAsStateWithLifecycle()
    val pending by model.pendingDeletionTitles.collectAsStateWithLifecycle()
    val installedById = remember(books) { books.associateBy { it.id } }
    val entry = model.selected
    val previewId = entry?.id
    var coverPreviewVersion by remember(previewId) { mutableIntStateOf(0) }
    LaunchedEffect(previewId) {
        val target = entry ?: return@LaunchedEffect
        fetchCoverPreview?.invoke(target.metadata)
        coverPreviewVersion++
    }
    val scroll = key(model.query) { rememberLazyListState() }
    val repairActive = isRepair || model.repairId != null
    val back = {
        if (!model.adding && !(isRepair && model.repairId == null)) {
            if (entry != null && !repairActive) model.select(null) else close()
        }
    }
    LaunchedEffect(model.openedBook, canOpen) {
        if (canOpen) model.openedBook?.let(open)
    }
    model.reset?.let { request ->
        AlertDialog(
            onDismissRequest = model::cancelReset,
            title = { Text("Reset reading progress?") },
            text = {
                val provider = request.entry.providerName + request.entry.number?.let { " eBook #$it" }.orEmpty()
                Text("The chapters for ${request.entry.title} ($provider) couldn’t be matched. Repairing will erase this edition’s bookmarks, read status and Last Played entry.")
            },
            confirmButton = { TextButton(onClick = model::confirmReset) { Text("Reset and repair") } },
            dismissButton = { TextButton(onClick = model::cancelReset) { Text("Cancel") } },
        )
    }
    model.fallback?.let { other ->
        val provider = other.providerName
        val edition = other.number?.let { "eBook #$it" } ?: other.metadata.source.externalId
        AlertDialog(
            onDismissRequest = model::acknowledgeFallback,
            title = { Text("Using $provider") },
            text = { Text("The preferred edition was unavailable. Opening ${other.title} ($edition) with its own reading progress.") },
            confirmButton = { TextButton(onClick = model::acknowledgeFallback) { Text("Continue") } },
        )
    }

    if (entry != null) {
        val installedBook = installedById[entry.id]
        BookDetailsScreen(
            entry = entry,
            installedBook = installedBook,
            isUnavailable = entry.id in unavailable,
            isPendingDeletion = entry.id in pending,
            adding = model.adding,
            error = model.error,
            onBack = back,
            onPrimaryAction = { model.openOrAdd(entry) },
            coverReloadKey = coverPreviewVersion,
            bottomBarClearance = bottomBarClearance,
        )
    } else if (repairActive) {
        RepairLookupScreen(
            error = model.error,
            backEnabled = model.repairId != null && !model.adding,
            onBack = back,
        )
    } else {
        FindBooksScreen(
            query = model.query,
            results = model.results,
            searching = model.searching,
            error = model.error,
            installedById = installedById,
            shouldRequestInitialFocus = !repairActive && !model.initialFocusConsumed && model.query.isBlank(),
            onInitialFocusConsumed = { model.initialFocusConsumed = true },
            onQueryChange = model::search,
            onRetry = { model.search(model.query) },
            onSelect = model::select,
            onBack = back,
            listState = scroll,
            bottomBarClearance = bottomBarClearance,
        )
    }
}

@Composable
private fun RepairLookupScreen(
    error: String?,
    backEnabled: Boolean,
    onBack: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CatalogTopBar(
                title = "Find Books",
                backEnabled = backEnabled,
                onBack = onBack,
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier
                .padding(insets)
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = error ?: "Finding edition…",
                style = MaterialTheme.typography.bodyMedium,
                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (error == null) {
                MorsebookProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun CatalogTopBar(
    title: String,
    backEnabled: Boolean,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, enabled = backEnabled) {
            Icon(
                imageVector = MorsebookIcons.Back,
                contentDescription = "Back",
                tint = if (backEnabled) MaterialTheme.colorScheme.onSurface else MorsebookTheme.colors.mutedText,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}
