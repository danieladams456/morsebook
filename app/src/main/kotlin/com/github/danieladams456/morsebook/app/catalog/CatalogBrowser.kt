package com.github.danieladams456.morsebook.app.catalog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.github.danieladams456.morsebook.catalog.ContentSearch
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.CatalogEdition
import com.github.danieladams456.morsebook.catalog.CatalogSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class CatalogBrowserModel(
    private val library: LibraryCoordinator,
    private val loadIndex: () -> ContentSearch,
    private val importer: BookImporter,
    private val onBookInstalled: (String) -> Unit,
) : ViewModel() {
    constructor(
        library: LibraryCoordinator,
        loadIndex: () -> ContentSearch,
        importer: BookImporter,
    ) : this(library, loadIndex, importer, {})
    val books = library.books
    val unavailableTitles = library.unavailableTitles
    val pendingDeletionTitles = library.pendingDeletionTitles
    var query by mutableStateOf("")
        private set
    var results by mutableStateOf(emptyList<CatalogBook>())
        private set
    var selected by mutableStateOf<CatalogSelection?>(null)
        private set
    var searching by mutableStateOf(false)
        private set
    var adding by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var openedBook by mutableStateOf<String?>(null)
        private set

    var fallback by mutableStateOf<CatalogEdition?>(null)
        private set

    fun acknowledgeFallback() {
        openedBook = fallback?.id
        fallback = null
    }

    private fun startLoad() = viewModelScope.async(Dispatchers.IO) { loadIndex() }
    private var index = startLoad()
    private var searchJob: Job? = null

    fun search(value: String) {
        searchJob?.cancel()
        query = value
        results = emptyList()
        error = null
        searching = value.isNotBlank()
        if (!searching) return
        searchJob = viewModelScope.launch {
            delay(150)
            try {
                if (index.isCancelled) index = startLoad()
                val catalog = index.await()
                results = withContext(Dispatchers.IO) { catalog.search(value, 101) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn’t open the catalog."
            }
            searching = false
        }
    }

    fun select(book: CatalogBook?) {
        selected = book
        error = null
    }

    var reset by mutableStateOf<ResetRequired?>(null)
        private set
    var repairId by mutableStateOf<String?>(null)
        private set

    fun repair(id: String) {
        if (repairId != null) return
        repairId = id
        adding = true
        viewModelScope.launch {
            try {
                val entry = withContext(Dispatchers.IO) { index.await().edition(id) }
                adding = false
                if (entry == null) error = "This edition is no longer in the catalog."
                else {
                    selected = entry
                    openOrAdd(entry)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                adding = false
                error = "Couldn’t open the catalog."
            }
        }
    }

    fun cancelReset() { reset = null }

    fun confirmReset() {
        val request = reset ?: return
        reset = null
        install { library.confirmReset(request) }
    }

    fun openOrAdd(entry: CatalogSelection) = install { library.openOrAdd(entry, importer) }

    private fun install(operation: suspend () -> CatalogEdition) {
        if (adding) return
        adding = true
        error = null
        viewModelScope.launch {
            try {
                val installed = operation()
                onBookInstalled(installed.id)
                if (installed.id == selected?.id) openedBook = installed.id else fallback = installed
            } catch (e: ResetRequired) {
                reset = e
            } catch (e: RepairPending) {
                error = "Couldn’t finish repairing ${e.book.title}. Try again or restart the app."
            } catch (e: DeletionPending) {
                error = "Deletion pending for ${e.entry.title} (${e.entry.id}). Will retry at startup."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn’t add this edition. Check your connection and try again."
            } finally {
                adding = false
            }
        }
    }
}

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
    fetchCoverPreview: (suspend (morsebook.v1.Book) -> Unit)? = null,
    bottomBarClearance: Dp = 0.dp,
) {
    val books by model.books.collectAsStateWithLifecycle()
    val installedById = remember(books) { books.associateBy { it.id } }
    val entry = model.selected
    val previewId = entry?.id
    LaunchedEffect(previewId) {
        val target = entry ?: return@LaunchedEffect
        fetchCoverPreview?.invoke(target.metadata)
    }
    val scroll = key(model.query) { rememberLazyListState() }
    val back = {
        if (!model.adding) {
            if (entry != null && model.repairId == null) model.select(null) else close()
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
            dismissButton = { TextButton(onClick = model::cancelReset) { Text("Cancel") } }
        )
    }
    model.fallback?.let { other ->
        val provider = other.providerName
        val edition = other.number?.let { "eBook #$it" } ?: other.metadata.source.externalId
        AlertDialog(
            onDismissRequest = model::acknowledgeFallback,
            title = { Text("Using $provider") },
            text = { Text("The preferred edition was unavailable. Opening ${other.title} ($edition) with its own reading progress.") },
            confirmButton = { TextButton(onClick = model::acknowledgeFallback) { Text("Continue") } }
        )
    }
    Scaffold { padding ->
        Column(Modifier.padding(padding).imePadding().fillMaxSize().padding(horizontal = 20.dp)) {
            IconButton(onClick = back, enabled = !model.adding) {
                Icon(
                    MorsebookIcons.Back,
                    contentDescription = "Back",
                    tint = if (!model.adding) MaterialTheme.colorScheme.onSurface else MorsebookTheme.colors.mutedText,
                )
            }
            Text(if (entry == null) "Find Books" else "Book Details",
                style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 12.dp))
            if (entry == null && model.repairId != null) {
                Text(
                    model.error ?: "Finding edition…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (model.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (entry == null) {
                OutlinedTextField(
                    value = model.query,
                    onValueChange = model::search,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    label = { Text("Search by title or author", fontFamily = FontFamily.SansSerif) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        focusedLabelColor = MaterialTheme.colorScheme.primary,
                        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        cursorColor = MaterialTheme.colorScheme.primary,
                    ),
                )
                when {
                    model.query.isBlank() -> Text(
                        "Search Standard Ebooks and Project Gutenberg.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    model.searching -> MorsebookProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    model.error != null -> {
                        Text(
                            model.error.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        TextButton(onClick = { model.search(model.query) }) { Text("Retry") }
                    }
                    model.results.isEmpty() -> Text(
                        "No books found.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    else -> LazyColumn(
                        state = scroll,
                        contentPadding = PaddingValues(bottom = bottomBarClearance),
                    ) {
                        items(model.results.take(100), key = { it.id }) { book ->
                            ListItem(
                                headlineContent = { Text(book.title, style = MaterialTheme.typography.titleMedium) },
                                leadingContent = {
                                    BookCoverArt(
                                        book = book.metadata,
                                        installed = installedById[book.id],
                                        size = CoverArtSize.Thumbnail,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        book.compactAuthors.ifBlank { "Unknown author" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                                modifier = Modifier
                                    .testTag("catalog-row-${book.id}")
                                    .clickable { model.select(book) },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        if (model.results.size > 100) item {
                            Text(
                                "Refine your search to see more books.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MorsebookTheme.colors.mutedText,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        }
                    }
                }
            } else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(entry.title, style = MaterialTheme.typography.headlineLarge)
                if (entry.subtitle.isNotBlank()) {
                    Text(
                        entry.subtitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    entry.authors.ifBlank { "Unknown author" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    entry.providerName + entry.number?.let { " · eBook #$it" }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MorsebookTheme.colors.mutedText,
                )
                if (entry.subjects.isNotBlank()) {
                    Text(
                        entry.subjects,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val installed = books.any { it.id == entry.id }
                if (installed) {
                    Text(
                        "This edition is in your Library.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val unavailable by model.unavailableTitles.collectAsStateWithLifecycle()
                val pending by model.pendingDeletionTitles.collectAsStateWithLifecycle()
                if (entry.id in pending) {
                    Text(
                        "Deletion pending. Will retry at startup.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else Button(enabled = !model.adding, onClick = { model.openOrAdd(entry) }) {
                    Text(when {
                        model.adding && entry.id in unavailable -> "Repairing…"
                        model.adding -> "Adding…"
                        entry.id in unavailable -> "Repair book"
                        installed -> "Open in Library"
                        else -> "Add to Library"
                    })
                }
                if (model.adding) MorsebookProgressIndicator(Modifier.fillMaxWidth())
                model.error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (bottomBarClearance > 0.dp) {
                    Spacer(Modifier.height(bottomBarClearance))
                }
            }
        }
    }
}
