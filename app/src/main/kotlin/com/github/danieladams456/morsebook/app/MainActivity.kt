package com.github.danieladams456.morsebook.app

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import com.github.danieladams456.morsebook.TONE_HZ_RANGE
import com.github.danieladams456.morsebook.WPM_RANGE
import com.github.danieladams456.morsebook.app.catalog.PendingCleanup
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowser
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowserModel
import com.github.danieladams456.morsebook.app.catalog.ProviderImporter
import com.github.danieladams456.morsebook.app.catalog.openCatalog
import com.github.danieladams456.morsebook.app.playback.*
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val TONE_STEP_HZ = 10

class MainActivity : ComponentActivity() {
    private val passageViewport by viewModels<ChapterViewport>()

    private companion object {
        // Activity recreation keeps the route. A new process must initialize it from Room.
        val processId = java.util.UUID.randomUUID().toString()
        const val PROCESS_KEY = "morsebook.process"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PROCESS_KEY, processId)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState?.takeIf { it.getString(PROCESS_KEY) == processId })
        val app = application as MorseApplication
        setContent {
            MorsebookTheme {
                val recovery by app.playback.recovery.collectAsState()
                if (recovery != Recovery.Ready) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
                            if (recovery == Recovery.Loading) CircularProgressIndicator()
                            else Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text("Couldn’t open your library.", color = MaterialTheme.colorScheme.error)
                                Button(onClick = app.playback::retryRecovery) { Text("Retry") }
                            }
                        }
                    }
                    return@MorsebookTheme
                }
                val installed = app.coordinator
                val covers = app.covers
                val books by installed.books.collectAsState()
                val pending by installed.pendingDeletionTitles.collectAsState()
                val unavailable by installed.unavailableTitles.collectAsState()
                LibraryBrowser(books, app.playback, passageViewport, catalogFactory = {
                    CatalogBrowserModel(
                        installed,
                        { openCatalog(app) },
                        ProviderImporter(app.httpClient),
                        onBookInstalled = { id -> covers.promoteInstalledCover(id) },
                    )
                }, deleteBook = { id ->
                    try {
                        installed.deleteBook(id)
                    } catch (failure: PendingCleanup) {
                        android.util.Log.w("Library", "Book deletion pending recovery", failure)
                        Toast.makeText(app, "Deletion incomplete. Will retry at startup.", Toast.LENGTH_LONG).show()
                    }
                }, unavailable = unavailable, pending = pending,
                    fetchCoverPreview = { book -> covers.fetchPreview(book) },
                    ensureInstalledCover = { book -> covers.ensureInstalledCover(book) })
            }
        }
    }
}

@Composable
internal fun LibraryBrowser(books: List<Book>, playback: PlaybackControls, viewport: ChapterViewport? = null,
                            catalogFactory: (() -> CatalogBrowserModel)? = null, deleteBook: (suspend (String) -> Unit)? = null,
                            unavailable: Map<String, String> = emptyMap(), pending: Map<String, String> = emptyMap(),
                            fetchCoverPreview: (suspend (morsebook.v1.Book) -> Unit)? = null,
                            ensureInstalledCover: (suspend (Book) -> Unit)? = null) {
    val playbackState by playback.state.collectAsState()
    if (playbackState.historyStatus == HistoryStatus.Loading) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading reading history" })
            }
        }
        return
    }
    var bookId by rememberSaveable { mutableStateOf(playbackState.selected?.book) }
    var chapterId by rememberSaveable { mutableStateOf(playbackState.selected?.chapter) }
    var findingBooks by rememberSaveable { mutableStateOf(false) }
    var repairId by rememberSaveable { mutableStateOf<String?>(null) }
    if ((findingBooks || repairId != null) && catalogFactory != null) {
        val model = viewModel<CatalogBrowserModel>(rememberViewModelStoreOwner()) { catalogFactory() }
        LaunchedEffect(model) { repairId?.let(model::repair) }
        CatalogBrowser(model, close = { findingBooks = false; repairId = null }, open = { id ->
            repairId = null
            bookId = id
            chapterId = null
            findingBooks = false
        }, fetchCoverPreview = fetchCoverPreview)
        return
    }
    val book = books.find { it.id == bookId }
    val activeBookId = book?.id
    LaunchedEffect(activeBookId) {
        val target = book ?: return@LaunchedEffect
        ensureInstalledCover?.invoke(target)
    }
    val displayedId = if (chapterId != null) {
        playbackState.selected?.takeIf { it.book == bookId }?.chapter ?: chapterId
    } else null
    val chapter = book?.chapters?.find { it.id == displayedId }
    // A removal may finish during activity recreation.
    LaunchedEffect(bookId, book) {
        if (bookId != null && book == null) {
            chapterId = null
            bookId = null
            viewport?.clear()
        }
    }
    val libraryScroll = rememberLazyListState()
    val bookScroll = key(bookId) { rememberScrollState() }
    val back: () -> Unit = {
        if (chapterId != null) {
            chapterId = null
            viewport?.clear()
        } else bookId = null
    }
    BackHandler(book != null, onBack = back)

    Scaffold { insets ->
        Column(Modifier.padding(insets).fillMaxSize().padding(horizontal = 20.dp)) {
            if (book != null) Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = back) {
                    Icon(
                        MorsebookIcons.Back,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (chapter == null && deleteBook != null) key(book.id) {
                    DeleteBookAction(book.id, book.title, deleteBook)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (chapter != null) "Now Playing" else book?.title ?: "Library",
                    modifier = Modifier.weight(1f).padding(vertical = 16.dp),
                    style = if (chapter == null && book != null) {
                        MaterialTheme.typography.headlineLarge
                    } else {
                        MaterialTheme.typography.headlineMedium
                    }
                )
                if (book == null && catalogFactory != null) {
                    IconButton(onClick = { findingBooks = true }) {
                        Icon(
                            MorsebookIcons.Add,
                            contentDescription = "Find Books",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            if (playbackState.historyStatus == HistoryStatus.Unavailable) {
                Text(
                    "Reading history unavailable",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            when {
                chapter != null -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(chapter.title, style = MaterialTheme.typography.titleLarge)
                    val key = ChapterKey(book.id, chapter.id)
                    val progress = when {
                        key in playbackState.readChapters -> 1f
                        chapter.textLengthUtf16 > 0 -> playbackState.progress(key, chapter.textLengthUtf16) ?: 0f
                        else -> 0f
                    }
                    MorsebookProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    )
                    val selected = playbackState.selected == key
                    val active = selected && playbackState.phase != Phase.Paused
                    var passageReset by remember(key) { mutableIntStateOf(0) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = {
                            if (active) playback.pause() else playback.requestPlay(key)
                        }) { Text(if (active) "Pause" else "Play") }
                        TextButton(enabled = selected, onClick = {
                            viewport?.anchorFor(key)?.value = null
                            passageReset++
                            playback.restart()
                        }) { Text("Restart") }
                        TextButton(enabled = selected && playbackState.successor(book) != null,
                            onClick = { playback.next(key) }) { Text("Next") }
                    }
                    if (selected) when (playbackState.startupError) {
                        StartupError.FocusDenied -> Text(
                            "Audio focus unavailable. Please try again.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        StartupError.PlaybackFailed -> Text(
                            "Couldn’t start playback. Please try again.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        StartupError.CompletionSaveFailed -> Text(
                            "Couldn’t save chapter completion.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        null -> Unit
                    }
                    if (playbackState.unsavedChapters.isNotEmpty()) {
                        Text(
                            "Some reading progress couldn’t be saved.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    val settings = playbackState.settings
                    SettingControl("CW speed", "${settings.wpm} WPM", settings.wpm > WPM_RANGE.first, settings.wpm < WPM_RANGE.last,
                        { playback.adjustSettings(wpmDelta = -1) }, { playback.adjustSettings(wpmDelta = 1) })
                    SettingControl("Tone", "${settings.toneHz} Hz", settings.toneHz > TONE_HZ_RANGE.first, settings.toneHz < TONE_HZ_RANGE.last,
                        { playback.adjustSettings(toneDelta = -TONE_STEP_HZ) }, { playback.adjustSettings(toneDelta = TONE_STEP_HZ) })
                    if (selected) {
                        Spacer(Modifier.height(8.dp))
                        key(passageReset) {
                            ChapterTextPane(key, playbackState, playback, viewport?.anchorFor(key))
                        }
                    }
                }
                book != null -> Column(Modifier.verticalScroll(bookScroll)) {
                    if (book.subtitle.isNotBlank()) {
                        Text(
                            book.subtitle,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (book.authors.isNotBlank()) {
                        Text(
                            book.authors,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    book.chapters.forEach { item ->
                        val id = ChapterKey(book.id, item.id)
                        val read = id in playbackState.readChapters
                        var menuOpen by remember(id) { mutableStateOf(false) }
                        Box {
                            BrowseRow(
                                item.title, playbackState.lastPlayed == id,
                                playbackState.progress(id, item.textLengthUtf16), read,
                                onLongClick = { menuOpen = true }
                            ) {
                                playback.select(id)
                                chapterId = item.id
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (read) "Mark as unread" else "Mark as read") },
                                    onClick = {
                                        menuOpen = false
                                        playback.setRead(id, !read)
                                    }
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
                else -> LazyColumn(state = libraryScroll) {
                    if (books.isEmpty() && unavailable.isEmpty() && pending.isEmpty()) {
                        item {
                            Text(
                                "Your library is empty. Use Find Books to add a book.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(pending.entries.toList(), key = { "pending:${it.key}" }) { (_, title) ->
                        ListItem(
                            headlineContent = {
                                Text(title, style = MaterialTheme.typography.titleMedium, color = MorsebookTheme.colors.mutedText)
                            },
                            supportingContent = {
                                Text(
                                    "Deletion pending. Will retry at startup.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    items(unavailable.entries.toList(), key = { "unavailable:${it.key}" }) { (id, title) ->
                        if (deleteBook != null) DeleteBookAction(id, title, deleteBook, unavailable = true,
                            repair = if (catalogFactory != null) ({ repairId = id }) else null)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    items(books, key = { it.id }) { item ->
                        BrowseRow(item.title, playbackState.lastPlayed?.book == item.id,
                            supportingText = item.compactAuthors.takeIf { it.isNotBlank() },
                            leadingContent = coverThumbnail(item.metadata.coverArt)) { bookId = item.id }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteBookAction(id: String, title: String, deleteBook: suspend (String) -> Unit,
                             unavailable: Boolean = false, repair: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    var confirm by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    if (unavailable) {
        ListItem(
            headlineContent = {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MorsebookTheme.colors.mutedText)
            },
            supportingContent = {
                Text("Unable to load", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
            modifier = Modifier.clickable { confirm = true }
        )
    } else {
        TextButton(onClick = { confirm = true }) { Text("Delete book") }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { if (!busy) confirm = false },
        title = { Text(if (unavailable) "Unable to load $title" else "Delete $title?") },
        text = { Text(if (failed) "Couldn’t delete this book. Try again."
            else if (unavailable) "Some book files may be missing or damaged. Removing this book also deletes its reading progress from this device."
            else "This removes the book and its reading progress from this device.") },
        confirmButton = {
            if (repair != null) TextButton(enabled = !busy, onClick = {
                confirm = false
                repair()
            }) { Text("Repair book") }
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        deleteBook(id)
                        confirm = false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed = true
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (unavailable) "Remove book" else "Delete") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { confirm = false }) { Text("Cancel") } }
    )
}

@Composable
private fun BrowseRow(title: String, lastPlayed: Boolean, progress: Float? = null, read: Boolean = false,
                      supportingText: String? = null,
                      leadingContent: (@Composable () -> Unit)? = null,
                      onLongClick: (() -> Unit)? = null, open: () -> Unit) {
    ListItem(
        headlineContent = {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = if (read) MorsebookTheme.colors.mutedText else MaterialTheme.colorScheme.onSurface,
            )
        },
        leadingContent = leadingContent,
        supportingContent = when {
            read -> ({
                Icon(
                    MorsebookIcons.Check,
                    contentDescription = "Read",
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(18.dp),
                )
            })
            progress != null -> ({
                MorsebookProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.padding(top = 6.dp).semantics { contentDescription = "Partially read" },
                )
            })
            !supportingText.isNullOrBlank() -> ({
                Text(
                    supportingText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            })
            else -> null
        },
        trailingContent = if (lastPlayed) ({
            Icon(
                MorsebookIcons.ActivePlayback,
                contentDescription = "Last played",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }) else null,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = Modifier.fillMaxWidth().combinedClickable(
            onClick = open, onLongClick = onLongClick, onLongClickLabel = "Change reading status"
        )
    )
}

@Composable
private fun SettingControl(label: String, value: String, canDecrease: Boolean, canIncrease: Boolean,
                           decrease: () -> Unit, increase: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label $value", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        IconButton(onClick = decrease, enabled = canDecrease) {
            Icon(
                MorsebookIcons.Minus,
                contentDescription = "Decrease $label",
                tint = if (canDecrease) MaterialTheme.colorScheme.onSurface else MorsebookTheme.colors.mutedText,
            )
        }
        IconButton(onClick = increase, enabled = canIncrease) {
            Icon(
                MorsebookIcons.Add,
                contentDescription = "Increase $label",
                tint = if (canIncrease) MaterialTheme.colorScheme.onSurface else MorsebookTheme.colors.mutedText,
            )
        }
    }
}
