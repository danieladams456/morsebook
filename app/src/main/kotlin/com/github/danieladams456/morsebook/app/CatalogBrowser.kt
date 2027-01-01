package com.github.danieladams456.morsebook.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowserModel
import com.github.danieladams456.morsebook.app.ui.LocalReducedMotion
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.app.ui.calmCrossfadeTransform
import com.github.danieladams456.morsebook.app.ui.hierarchicalPopTransform
import com.github.danieladams456.morsebook.app.ui.hierarchicalPushTransform
import com.github.danieladams456.morsebook.catalog.CatalogSelection

private val CatalogSelection.providerName: String
    get() = when (metadata.source.type) {
        morsebook.v1.SourceType.STANDARD_EBOOKS -> "Standard Ebooks"
        morsebook.v1.SourceType.PROJECT_GUTENBERG -> "Project Gutenberg"
        else -> error("Unsupported provider")
    }

private sealed interface CatalogPane {
    data object FindBooks : CatalogPane
    data object RepairLookup : CatalogPane
    data class BookDetails(val entry: CatalogSelection) : CatalogPane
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

    val currentPane = when {
        entry != null -> CatalogPane.BookDetails(entry)
        repairActive -> CatalogPane.RepairLookup
        else -> CatalogPane.FindBooks
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val reducedMotion = LocalReducedMotion.current

    AnimatedContent(
        targetState = currentPane,
        contentKey = { pane ->
            when (pane) {
                CatalogPane.FindBooks -> "find-books"
                CatalogPane.RepairLookup -> "repair-lookup"
                is CatalogPane.BookDetails -> "book-details:${pane.entry.id}"
            }
        },
        transitionSpec = {
            when {
                initialState is CatalogPane.FindBooks && targetState is CatalogPane.BookDetails ->
                    hierarchicalPushTransform(rtl = rtl, reducedMotion = reducedMotion)
                initialState is CatalogPane.BookDetails && targetState is CatalogPane.FindBooks ->
                    hierarchicalPopTransform(rtl = rtl, reducedMotion = reducedMotion)
                else -> calmCrossfadeTransform(reducedMotion = reducedMotion)
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        label = "catalogBrowserPane",
    ) { pane ->
        when (pane) {
            is CatalogPane.BookDetails -> {
                val paneEntry = pane.entry
                val installedBook = installedById[paneEntry.id]
                BookDetailsScreen(
                    entry = paneEntry,
                    installedBook = installedBook,
                    isUnavailable = paneEntry.id in unavailable,
                    isPendingDeletion = paneEntry.id in pending,
                    adding = model.adding,
                    error = model.error,
                    onBack = {
                        // Guard against double-taps while BookDetails is fading out.
                        if (model.selected?.id == paneEntry.id && !model.adding && !(isRepair && model.repairId == null)) {
                            if (!repairActive) model.select(null) else close()
                        }
                    },
                    onPrimaryAction = {
                        if (model.selected?.id == paneEntry.id) model.openOrAdd(paneEntry)
                    },
                    coverReloadKey = if (entry?.id == paneEntry.id) coverPreviewVersion else 0,
                    bottomBarClearance = bottomBarClearance,
                )
            }
            CatalogPane.RepairLookup -> {
                RepairLookupScreen(
                    error = model.error,
                    backEnabled = model.repairId != null && !model.adding,
                    onBack = {
                        if (model.selected == null && !model.adding && !(isRepair && model.repairId == null)) {
                            close()
                        }
                    },
                )
            }
            CatalogPane.FindBooks -> {
                FindBooksScreen(
                    query = model.query,
                    results = model.results,
                    searching = model.searching,
                    error = model.error,
                    installedById = installedById,
                    shouldRequestInitialFocus = !repairActive &&
                        model.selected == null &&
                        !model.initialFocusConsumed &&
                        model.query.isBlank(),
                    onInitialFocusConsumed = { model.initialFocusConsumed = true },
                    onQueryChange = model::search,
                    onRetry = { model.search(model.query) },
                    onSelect = { selectedBook ->
                        if (model.selected == null) model.select(selectedBook)
                    },
                    onBack = {
                        if (model.selected == null && !model.adding && !(isRepair && model.repairId == null)) {
                            close()
                        }
                    },
                    listState = scroll,
                    bottomBarClearance = bottomBarClearance,
                )
            }
        }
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = 4.dp, end = 8.dp)
                .semantics { heading() },
        )
    }
}
