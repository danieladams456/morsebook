package com.github.danieladams456.morsebook.app.catalog

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.CoverBackdrop
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.app.ui.rememberCoverArtBitmap
import com.github.danieladams456.morsebook.app.ui.rememberCoverTint
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.CatalogEdition
import com.github.danieladams456.morsebook.catalog.CatalogSelection
import com.github.danieladams456.morsebook.catalog.ContentSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val FIND_BOOKS_SEARCH_FIELD_TEST_TAG = "find-books-search-field"
internal const val FIND_BOOKS_CLEAR_BUTTON_TEST_TAG = "find-books-clear-button"
internal const val FIND_BOOKS_IN_LIBRARY_TAG_PREFIX = "find-books-in-library-"
internal const val BOOK_DETAILS_COVER_TEST_TAG = "book-details-cover"
internal const val BOOK_DETAILS_PORTRAIT_HEADER_TEST_TAG = "book-details-portrait-header"
internal const val BOOK_DETAILS_COMPACT_HEADER_TEST_TAG = "book-details-compact-header"
internal const val BOOK_DETAILS_CTA_TEST_TAG = "book-details-cta"
internal const val BOOK_DETAILS_SUBJECTS_DIVIDER_TEST_TAG = "book-details-subjects-divider"
internal val BOOK_DETAILS_COMPACT_COVER_SIZE = CoverArtSize(width = 96.dp, cornerRadius = 8.dp, shadowElevation = 8.dp)
internal val BOOK_DETAILS_COMPACT_HEIGHT_THRESHOLD = 460.dp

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
    var initialFocusConsumed: Boolean = false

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
private fun CatalogTopBar(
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

@Composable
internal fun FindBooksScreen(
    query: String,
    results: List<CatalogBook>,
    searching: Boolean,
    error: String?,
    installedById: Map<String, Book>,
    shouldRequestInitialFocus: Boolean = false,
    onInitialFocusConsumed: () -> Unit = {},
    onQueryChange: (String) -> Unit,
    onRetry: () -> Unit,
    onSelect: (CatalogBook) -> Unit,
    onBack: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    bottomBarClearance: Dp = 0.dp,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var isSearchFocused by remember { mutableStateOf(false) }
    val dismissKeyboard: () -> Unit = remember(focusManager, keyboardController) {
        {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }
    val dismissOnDrag = remember(dismissKeyboard) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f && isSearchFocused) {
                    isSearchFocused = false
                    dismissKeyboard()
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(shouldRequestInitialFocus) {
        if (shouldRequestInitialFocus) {
            focusRequester.requestFocus()
            keyboardController?.show()
            onInitialFocusConsumed()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CatalogTopBar(
                title = "Find Books",
                backEnabled = true,
                onBack = {
                    dismissKeyboard()
                    onBack()
                },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier
                .padding(insets)
                .consumeWindowInsets(insets)
                .imePadding()
                .fillMaxSize()
                .padding(horizontal = 20.dp),
        ) {
            FindBooksSearchBar(
                query = query,
                onQueryChange = onQueryChange,
                onSearchAction = dismissKeyboard,
                onFocusChanged = { isSearchFocused = it },
                focusRequester = focusRequester,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 8.dp),
            )

            when {
                query.isBlank() -> {
                    Text(
                        text = "Search classic books offline by title or author.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                searching -> {
                    MorsebookProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                    )
                }
                error != null -> {
                    Column(
                        modifier = Modifier.padding(top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(onClick = onRetry) { Text("Retry") }
                    }
                }
                results.isEmpty() -> {
                    Text(
                        text = "No books found.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(dismissOnDrag),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(
                            top = 8.dp,
                            bottom = 16.dp + bottomBarClearance,
                        ),
                    ) {
                        items(results.take(100), key = { it.id }) { book ->
                            val installed = installedById[book.id]
                            CatalogResultCard(
                                book = book,
                                installedBook = installed,
                                onClick = {
                                    dismissKeyboard()
                                    onSelect(book)
                                },
                            )
                        }
                        if (results.size > 100) {
                            item(key = "refine-prompt") {
                                Text(
                                    text = "Refine your search to see more books.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MorsebookTheme.colors.mutedText,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FindBooksSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearchAction: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    TextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        shape = CircleShape,
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            color = MaterialTheme.colorScheme.onSurface,
        ),
        placeholder = {
            Text(
                text = "Search by title or author",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics {},
            )
        },
        leadingIcon = {
            Icon(
                imageVector = MorsebookIcons.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(20.dp),
            )
        },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.testTag(FIND_BOOKS_CLEAR_BUTTON_TEST_TAG),
                ) {
                    Icon(
                        imageVector = MorsebookIcons.Close,
                        contentDescription = "Clear search",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearchAction() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            cursorColor = MaterialTheme.colorScheme.primary,
        ),
        modifier = modifier
            .focusRequester(focusRequester)
            .onFocusChanged { onFocusChanged(it.isFocused) }
            .testTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG)
            .semantics {
                contentDescription = "Search by title or author"
                text = AnnotatedString("Search by title or author")
            },
    )
}

@Composable
private fun CatalogResultCard(
    book: CatalogBook,
    installedBook: Book?,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("catalog-row-${book.id}")
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BookCoverArt(
                book = book.metadata,
                installed = installedBook,
                size = CoverArtSize.Compact,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = book.compactAuthors.ifBlank { "Unknown author" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (installedBook != null) {
                    Row(
                        modifier = Modifier.testTag("$FIND_BOOKS_IN_LIBRARY_TAG_PREFIX${book.id}"),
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
                            text = "In Library",
                            style = MaterialTheme.typography.labelSmall,
                            color = MorsebookTheme.colors.mutedText,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun BookDetailsScreen(
    entry: CatalogSelection,
    installedBook: Book?,
    isUnavailable: Boolean,
    isPendingDeletion: Boolean,
    adding: Boolean,
    error: String?,
    onBack: () -> Unit,
    onPrimaryAction: () -> Unit,
    coverReloadKey: Any = Unit,
    bottomBarClearance: Dp = 0.dp,
    coverBitmapOverride: Bitmap? = null,
) {
    val coverBitmap = coverBitmapOverride ?: rememberCoverArtBitmap(
        book = entry.metadata,
        coverFile = installedBook?.coverFile,
        installed = installedBook,
        size = CoverArtSize.Hero,
        reloadKey = coverReloadKey,
    )
    val backdropTint = rememberCoverTint(entry.metadata, coverBitmap)
    val installed = installedBook != null
    val ctaLabel = when {
        adding && isUnavailable -> "Repairing…"
        adding -> "Adding…"
        isUnavailable -> "Repair book"
        installed -> "Open in Library"
        else -> "Add to Library"
    }

    CoverBackdrop(
        tint = backdropTint,
        modifier = Modifier.fillMaxSize(),
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                CatalogTopBar(
                    title = "Book Details",
                    backEnabled = !adding,
                    onBack = onBack,
                )
            },
        ) { insets ->
            BoxWithConstraints(
                modifier = Modifier
                    .padding(insets)
                    .fillMaxSize(),
            ) {
                val compactHeight = maxHeight < BOOK_DETAILS_COMPACT_HEIGHT_THRESHOLD
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .padding(top = 8.dp, bottom = 16.dp + bottomBarClearance),
                ) {
                    if (compactHeight) {
                        BookDetailsCompactHeader(
                            entry = entry,
                            coverBitmap = coverBitmap,
                            installed = installed,
                            isPendingDeletion = isPendingDeletion,
                            adding = adding,
                            ctaLabel = ctaLabel,
                            onPrimaryAction = onPrimaryAction,
                        )
                    } else {
                        BookDetailsPortraitHeader(
                            entry = entry,
                            coverBitmap = coverBitmap,
                            installed = installed,
                            isPendingDeletion = isPendingDeletion,
                            adding = adding,
                            ctaLabel = ctaLabel,
                            onPrimaryAction = onPrimaryAction,
                        )
                    }

                    if (adding) {
                        Spacer(Modifier.height(14.dp))
                        MorsebookProgressIndicator(Modifier.fillMaxWidth())
                    }

                    if (error != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = if (compactHeight) TextAlign.Start else TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (entry.subjects.isNotBlank()) {
                        Spacer(Modifier.height(22.dp))
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.testTag(BOOK_DETAILS_SUBJECTS_DIVIDER_TEST_TAG),
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = "SUBJECTS",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 1.2.sp,
                            ),
                            color = MorsebookTheme.colors.mutedText,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = entry.subjects,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BookDetailsPortraitHeader(
    entry: CatalogSelection,
    coverBitmap: Bitmap?,
    installed: Boolean,
    isPendingDeletion: Boolean,
    adding: Boolean,
    ctaLabel: String,
    onPrimaryAction: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(BOOK_DETAILS_PORTRAIT_HEADER_TEST_TAG),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BookCoverArt(
            book = entry.metadata,
            bitmap = coverBitmap,
            size = CoverArtSize.Hero,
            modifier = Modifier.testTag(BOOK_DETAILS_COVER_TEST_TAG),
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = entry.title,
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (entry.subtitle.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = entry.subtitle,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = entry.authors.ifBlank { "Unknown author" },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (installed) {
            Spacer(Modifier.height(8.dp))
            InstalledEditionCue()
        }
        Spacer(Modifier.height(20.dp))
        if (isPendingDeletion) {
            Text(
                text = "Deletion pending. Will retry at startup.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        } else {
            BookDetailsPrimaryCta(
                label = ctaLabel,
                enabled = !adding,
                onClick = onPrimaryAction,
                modifier = Modifier
                    .widthIn(max = 340.dp)
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
private fun BookDetailsCompactHeader(
    entry: CatalogSelection,
    coverBitmap: Bitmap?,
    installed: Boolean,
    isPendingDeletion: Boolean,
    adding: Boolean,
    ctaLabel: String,
    onPrimaryAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(BOOK_DETAILS_COMPACT_HEADER_TEST_TAG),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        BookCoverArt(
            book = entry.metadata,
            bitmap = coverBitmap,
            size = BOOK_DETAILS_COMPACT_COVER_SIZE,
            modifier = Modifier.testTag(BOOK_DETAILS_COVER_TEST_TAG),
        )
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (entry.subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = entry.subtitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = entry.authors.ifBlank { "Unknown author" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (installed) {
                Spacer(Modifier.height(6.dp))
                InstalledEditionCue()
            }
            Spacer(Modifier.height(12.dp))
            if (isPendingDeletion) {
                Text(
                    text = "Deletion pending. Will retry at startup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                BookDetailsPrimaryCta(
                    label = ctaLabel,
                    enabled = !adding,
                    onClick = onPrimaryAction,
                    modifier = Modifier.heightIn(min = 44.dp),
                )
            }
        }
    }
}

@Composable
private fun InstalledEditionCue() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = MorsebookIcons.Check,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = "This edition is in your Library.",
            style = MaterialTheme.typography.bodySmall,
            color = MorsebookTheme.colors.mutedText,
        )
    }
}

@Composable
private fun BookDetailsPrimaryCta(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
            disabledContentColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.75f),
        ),
        modifier = modifier.testTag(BOOK_DETAILS_CTA_TEST_TAG),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}
