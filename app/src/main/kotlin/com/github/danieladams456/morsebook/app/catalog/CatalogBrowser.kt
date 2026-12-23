package com.github.danieladams456.morsebook.app.catalog

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.danieladams456.morsebook.catalog.ContentSearch
import com.github.danieladams456.morsebook.catalog.CatalogBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class CatalogBrowserModel(
    private val library: LocalLibrary,
    private val loadIndex: () -> ContentSearch,
    private val importer: BookImporter
) : ViewModel() {
    val books = library.books
    val unavailableTitles = library.unavailableTitles
    val pendingDeletionTitles = library.pendingDeletionTitles
    var query by mutableStateOf("")
        private set
    var results by mutableStateOf(emptyList<CatalogBook>())
        private set
    var selected by mutableStateOf<CatalogBook?>(null)
        private set
    var searching by mutableStateOf(false)
        private set
    var adding by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var openedBook by mutableStateOf<String?>(null)
        private set

    var fallback by mutableStateOf<CatalogBook?>(null)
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
                    select(entry)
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
        install(request.entry, request)
    }

    fun openOrAdd(entry: CatalogBook) = install(entry, null)

    private fun install(entry: CatalogBook, approved: ResetRequired?) {
        if (adding) return
        adding = true
        error = null
        viewModelScope.launch {
            try {
                val installed = withContext(Dispatchers.IO) {
                    when {
                        approved != null -> {
                            library.add(entry, importer = BookImporter { approved.replacement }, resetApproved = true)
                            entry
                        }
                        repairId != null || entry.id in unavailableTitles.value -> {
                            library.add(entry, importer = importer)
                            entry
                        }
                        else -> library.addFirstAvailable(entry, importer)
                    }
                }
                if (installed.id == (selected ?: entry).id) openedBook = installed.id else fallback = installed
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

@Composable
internal fun CatalogBrowser(model: CatalogBrowserModel, close: () -> Unit, open: (String) -> Unit) {
    val books by model.books.collectAsState()
    val entry = model.selected
    val scroll = key(model.query) { rememberLazyListState() }
    val back = {
        if (!model.adding) {
            if (entry != null && model.repairId == null) model.select(null) else close()
        }
    }
    BackHandler(onBack = back)
    LaunchedEffect(model.openedBook) {
        model.openedBook?.let(open)
    }
    model.reset?.let { request ->
        AlertDialog(
            onDismissRequest = model::cancelReset,
            title = { Text("Reset reading progress?") },
            text = {
                val provider = request.entry.number?.let { "Project Gutenberg eBook #$it" } ?: "Standard Ebooks"
                Text("The chapters for ${request.entry.title} ($provider) couldn’t be matched. Repairing will erase this edition’s bookmarks, read status and Last Played entry.")
            },
            confirmButton = { TextButton(onClick = model::confirmReset) { Text("Reset and repair") } },
            dismissButton = { TextButton(onClick = model::cancelReset) { Text("Cancel") } }
        )
    }
    model.fallback?.let { other ->
        val provider = if (other.number != null) "Project Gutenberg" else "Standard Ebooks"
        val edition = other.number?.let { "eBook #$it" } ?: other.metadata.source.externalId
        AlertDialog(
            onDismissRequest = model::acknowledgeFallback,
            title = { Text("Using $provider") },
            text = { Text("The preferred edition was unavailable. Opening ${other.title} ($edition) with its own reading progress.") },
            confirmButton = { TextButton(onClick = model::acknowledgeFallback) { Text("Continue") } }
        )
    }
    Scaffold { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 20.dp)) {
            TextButton(onClick = back, enabled = !model.adding) { Text("Back") }
            Text(if (entry == null) "Find Books" else "Book Details",
                style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 12.dp))
            if (entry == null && model.repairId != null) {
                Text(model.error ?: "Finding edition…")
            } else if (entry == null) {
                OutlinedTextField(model.query, model::search, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Search by title or author") })
                when {
                    model.query.isBlank() -> Text("Search Standard Ebooks and Project Gutenberg.")
                    model.searching -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    model.error != null -> {
                        Text(model.error.orEmpty())
                        TextButton(onClick = { model.search(model.query) }) { Text("Retry") }
                    }
                    model.results.isEmpty() -> Text("No books found.")
                    else -> LazyColumn(state = scroll) {
                        items(model.results.take(100), key = { it.id }) { book ->
                            ListItem(headlineContent = { Text(book.title) },
                                supportingContent = { Text(book.authors.ifBlank { "Unknown author" }) },
                                modifier = Modifier.clickable { model.select(book) })
                            HorizontalDivider()
                        }
                        if (model.results.size > 100) item { Text("Refine your search to see more books.") }
                    }
                }
            } else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(entry.title, style = MaterialTheme.typography.titleLarge)
                Text(entry.authors.ifBlank { "Unknown author" })
                entry.number?.let { Text("Project Gutenberg · eBook #$it") }
                if (entry.metadata.source.type == morsebook.v1.SourceType.STANDARD_EBOOKS) {
                    Text("Standard Ebooks")
                }
                if (entry.subjects.isNotBlank()) Text(entry.subjects)
                val installed = books.any { it.id == entry.id }
                if (installed) Text("This edition is in your Library.")
                val unavailable by model.unavailableTitles.collectAsState()
                val pending by model.pendingDeletionTitles.collectAsState()
                if (entry.id in pending) {
                    Text("Deletion pending. Will retry at startup.")
                } else Button(enabled = !model.adding, onClick = { model.openOrAdd(entry) }) {
                    Text(when {
                        model.adding && entry.id in unavailable -> "Repairing…"
                        model.adding -> "Adding…"
                        entry.id in unavailable -> "Repair book"
                        installed -> "Open in Library"
                        else -> "Add to Library"
                    })
                }
                if (model.adding) LinearProgressIndicator(Modifier.fillMaxWidth())
                model.error?.let { Text(it) }
            }
        }
    }
}
