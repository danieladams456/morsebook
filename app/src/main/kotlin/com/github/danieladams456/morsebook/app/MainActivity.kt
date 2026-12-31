package com.github.danieladams456.morsebook.app

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.seconds
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowser
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowserModel
import com.github.danieladams456.morsebook.app.catalog.PendingCleanup
import com.github.danieladams456.morsebook.app.catalog.ProviderImporter
import com.github.danieladams456.morsebook.app.catalog.openCatalog
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.*
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.CoverBitmapCache
import com.github.danieladams456.morsebook.app.ui.CoverFileResolver
import com.github.danieladams456.morsebook.app.ui.LocalCoverBitmaps
import com.github.danieladams456.morsebook.app.ui.LocalCoverFileResolver
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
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
                val recovery by app.playback.recovery.collectAsStateWithLifecycle()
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
                val coverFileResolver = remember(covers) { CoverFileResolver(covers::resolveCoverFile) }
                val books by installed.books.collectAsStateWithLifecycle()
                val pending by installed.pendingDeletionTitles.collectAsStateWithLifecycle()
                val unavailable by installed.unavailableTitles.collectAsStateWithLifecycle()
                LibraryBrowser(books, app.playback, catalogFactory = {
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
                    ensureInstalledCover = { book -> covers.ensureInstalledCover(book) },
                    coverBitmaps = app.coverBitmaps,
                    coverFileResolver = coverFileResolver)
            }
        }
    }
}

@Composable
internal fun LibraryBrowser(
    books: List<Book>,
    playback: PlaybackControls,
    viewport: ChapterViewport? = null,
    catalogFactory: (() -> CatalogBrowserModel)? = null,
    deleteBook: (suspend (String) -> Unit)? = null,
    unavailable: Map<String, String> = emptyMap(),
    pending: Map<String, String> = emptyMap(),
    fetchCoverPreview: (suspend (morsebook.v1.Book) -> Unit)? = null,
    ensureInstalledCover: (suspend (Book) -> Unit)? = null,
    coverBitmaps: CoverBitmapCache? = null,
    coverFileResolver: CoverFileResolver? = null,
) {
    val resolvedCoverBitmaps = coverBitmaps ?: LocalCoverBitmaps.current ?: remember { CoverBitmapCache() }
    val resolvedCoverFileResolver = coverFileResolver ?: LocalCoverFileResolver.current
    val playbackState by playback.state.collectAsStateWithLifecycle()
    if (playbackState.historyStatus == HistoryStatus.Loading) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading reading history" })
            }
        }
        return
    }

    val backStack = rememberSaveable(saver = routeBackStackSaver()) {
        initialBackStack(books, playbackState.lastPlayed)
    }

    // A removal may finish during activity recreation.
    LaunchedEffect(books) {
        val installedIds = books.mapTo(mutableSetOf()) { it.id }
        backStack.removeAll { route ->
            when (route) {
                is Route.Book -> route.bookId !in installedIds
                is Route.NowPlaying -> route.bookId !in installedIds
                Route.Library, is Route.Catalog -> false
            }
        }
        if (backStack.isEmpty()) backStack += Route.Library
    }

    val activeBook = when (val top = backStack.lastOrNull()) {
        is Route.Book -> books.find { it.id == top.bookId }
        is Route.NowPlaying -> {
            val followedBookId = if (top.followActive) {
                (playbackState.activeChapter ?: playbackState.lastPlayed)?.book
                    ?.takeIf { top.presentation == NowPlayingPresentation.Expanded || it == top.bookId }
            } else null
            books.find { it.id == (followedBookId ?: top.bookId) }
        }
        else -> null
    }
    LaunchedEffect(activeBook?.id) {
        val target = activeBook ?: return@LaunchedEffect
        ensureInstalledCover?.invoke(target)
    }

    val miniPlayerTarget = remember(books, playbackState.lastPlayed) {
        val key = playbackState.lastPlayed ?: return@remember null
        val book = books.find { it.id == key.book } ?: return@remember null
        val chapter = book.chapters.find { it.id == key.chapter } ?: return@remember null
        book to chapter
    }
    val miniPlayerClearance = if (miniPlayerTarget != null) MINI_PLAYER_CLEARANCE else 0.dp
    var activeNowPlayingEntries by remember { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }
    var lastHandledErrorId by rememberSaveable { mutableLongStateOf(playbackState.startupError?.id ?: 0L) }
    val isOnNowPlaying = backStack.lastOrNull() is Route.NowPlaying
    LaunchedEffect(playbackState.startupError, playbackState.lastPlayed, isOnNowPlaying) {
        val failure = playbackState.startupError ?: return@LaunchedEffect
        if (failure.id == lastHandledErrorId) return@LaunchedEffect
        lastHandledErrorId = failure.id
        if (
            !isOnNowPlaying &&
            (failure.chapter == playbackState.lastPlayed ||
                (failure.fromAutoContinue && failure.chapter.book == playbackState.lastPlayed?.book)) &&
            (failure.error == StartupError.FocusDenied || failure.error == StartupError.PlaybackFailed)
        ) {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = startupErrorMessage(failure.error),
                duration = SnackbarDuration.Short,
            )
        }
    }

    var activeCatalogModel by remember { mutableStateOf<CatalogBrowserModel?>(null) }
    fun pushIfTop(expectedTop: Route, target: Route): Boolean {
        val top = backStack.lastOrNull() ?: return false
        if (routeContentKey(top) != routeContentKey(expectedTop) || routeContentKey(expectedTop) == routeContentKey(target)) {
            return false
        }
        backStack += target
        return true
    }
    fun popRoute() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }
    fun popIfTop(route: Route) {
        val top = backStack.lastOrNull() ?: return
        if (backStack.size > 1 && routeContentKey(top) == routeContentKey(route)) {
            backStack.removeAt(backStack.lastIndex)
        }
    }
    val handleBack: () -> Unit = {
        when (backStack.lastOrNull()) {
            is Route.Catalog -> {
                val model = activeCatalogModel
                if (model == null) {
                    popRoute()
                } else if (!model.adding) {
                    if (model.selected != null && model.repairId == null) {
                        model.select(null)
                    } else {
                        popRoute()
                    }
                }
            }
            else -> popRoute()
        }
    }

    val saveableDecorator = rememberSaveableStateHolderNavEntryDecorator<Route>()
    val viewModelDecorator = if (LocalViewModelStoreOwner.current != null) {
        rememberViewModelStoreNavEntryDecorator<Route>()
    } else {
        null
    }
    val entryDecorators = remember(saveableDecorator, viewModelDecorator) {
        listOfNotNull(saveableDecorator, viewModelDecorator)
    }

    CompositionLocalProvider(
        LocalCoverBitmaps provides resolvedCoverBitmaps,
        LocalCoverFileResolver provides resolvedCoverFileResolver,
    ) {
        Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
            NavDisplay(
                backStack = backStack,
                onBack = handleBack,
                entryDecorators = entryDecorators,
                transitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                popTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                predictivePopTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                entryProvider = entryProvider {
                    entry<Route.Library>(clazzContentKey = { routeContentKey(it) }) {
                        val libraryScroll = rememberLazyListState()
                        LibraryScreenScaffold(
                            title = "Library",
                            historyUnavailable = playbackState.historyStatus == HistoryStatus.Unavailable,
                            titleAction = if (catalogFactory != null) ({
                                IconButton(onClick = { pushIfTop(Route.Library, Route.Catalog()) }) {
                                    Icon(
                                        MorsebookIcons.Add,
                                        contentDescription = "Find Books",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }) else null,
                        ) {
                            LazyColumn(
                                state = libraryScroll,
                                contentPadding = PaddingValues(bottom = miniPlayerClearance),
                            ) {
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
                                    if (deleteBook != null) DeleteBookAction(
                                        id,
                                        title,
                                        deleteBook,
                                        unavailable = true,
                                        repair = if (catalogFactory != null) ({ pushIfTop(Route.Library, Route.Catalog(repairId = id)) }) else null,
                                    )
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                                items(books, key = { it.id }) { item ->
                                    Box(Modifier.testTag("book-row-${item.id}")) {
                                        BrowseRow(
                                            item.title,
                                            playbackState.lastPlayed?.book == item.id,
                                            supportingText = item.compactAuthors.takeIf { it.isNotBlank() },
                                            leadingContent = {
                                                BookCoverArt(
                                                    book = item,
                                                    size = CoverArtSize.Thumbnail,
                                                )
                                            },
                                        ) { pushIfTop(Route.Library, Route.Book(item.id)) }
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                        }
                    }

                    entry<Route.Book>(clazzContentKey = { routeContentKey(it) }) { route ->
                        val book = books.find { it.id == route.bookId } ?: return@entry
                        val bookScroll = rememberScrollState()
                        LibraryScreenScaffold(
                            title = book.title,
                            titleStyle = MaterialTheme.typography.headlineLarge,
                            historyUnavailable = playbackState.historyStatus == HistoryStatus.Unavailable,
                            onBack = { popIfTop(route) },
                            topAction = if (deleteBook != null) ({
                                key(book.id) { DeleteBookAction(book.id, book.title, deleteBook) }
                            }) else null,
                        ) {
                            Column(
                                Modifier
                                    .verticalScroll(bookScroll)
                                    .padding(bottom = miniPlayerClearance),
                            ) {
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
                                    Box(Modifier.testTag("chapter-row-${item.id}")) {
                                        BrowseRow(
                                            item.title,
                                            playbackState.lastPlayed == id,
                                            playbackState.progress(id, item.textLengthUtf16),
                                            read,
                                            onLongClick = { menuOpen = true },
                                        ) {
                                            val follow = id == playbackState.lastPlayed || id == playbackState.activeChapter
                                            if (pushIfTop(
                                                    route,
                                                    Route.NowPlaying(
                                                        bookId = book.id,
                                                        chapterId = item.id,
                                                        presentation = NowPlayingPresentation.Hierarchical,
                                                        followActive = follow,
                                                    ),
                                                )
                                            ) {
                                                if (playbackState.phase != Phase.Paused && playbackState.activeChapter != id) {
                                                    playback.pause()
                                                }
                                            }
                                        }
                                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                            DropdownMenuItem(
                                                text = { Text(if (read) "Mark as unread" else "Mark as read") },
                                                onClick = {
                                                    menuOpen = false
                                                    playback.setRead(id, !read)
                                                },
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                        }
                    }

                    entry<Route.NowPlaying>(
                        clazzContentKey = { routeContentKey(it) },
                        metadata = { route ->
                            if (route.presentation == NowPlayingPresentation.Expanded) {
                                expandedNowPlayingTransitionMetadata()
                            } else {
                                emptyMap()
                            }
                        },
                    ) { route ->
                        DisposableEffect(Unit) {
                            activeNowPlayingEntries++
                            onDispose { activeNowPlayingEntries-- }
                        }
                        val routeKey = ChapterKey(route.bookId, route.chapterId)
                        LaunchedEffect(playbackState.lastPlayed, route) {
                            if (!route.followActive && playbackState.lastPlayed == routeKey) {
                                val key = routeContentKey(route)
                                val idx = backStack.indexOfLast { routeContentKey(it) == key }
                                if (idx >= 0) backStack[idx] = route.copy(followActive = true)
                            }
                        }
                        val displayedKey = if (route.followActive) {
                            val followed = playbackState.activeChapter ?: playbackState.lastPlayed
                            val followedResolvable = followed != null &&
                                books.any { b -> b.id == followed.book && b.chapters.any { it.id == followed.chapter } }
                            when {
                                !followedResolvable -> routeKey
                                route.presentation == NowPlayingPresentation.Expanded -> followed
                                followed.book == route.bookId -> followed
                                else -> routeKey
                            }
                        } else {
                            routeKey
                        }
                        val book = books.find { it.id == displayedKey.book } ?: return@entry
                        val chapter = book.chapters.find { it.id == displayedKey.chapter }
                        if (chapter == null) {
                            LaunchedEffect(route) { popIfTop(route) }
                            return@entry
                        }
                        val entryViewport = viewport ?: if (LocalViewModelStoreOwner.current != null) {
                            viewModel<ChapterViewport>()
                        } else {
                            null
                        }
                        val key = ChapterKey(book.id, chapter.id)
                        val anchor = entryViewport?.let { vp ->
                            rememberSaveable(
                                key.book,
                                key.chapter,
                                vp,
                                saver = listSaver<MutableState<Int?>, String>(
                                    save = { state ->
                                        val offset = state.value ?: return@listSaver emptyList()
                                        listOf(key.book, key.chapter, offset.toString())
                                    },
                                    restore = { saved ->
                                        val restored = if (
                                            saved.size == 3 && saved[0] == key.book && saved[1] == key.chapter
                                        ) {
                                            saved[2].toIntOrNull()
                                        } else {
                                            null
                                        }
                                        vp.anchorFor(key, initial = restored)
                                    },
                                ),
                            ) { vp.anchorFor(key) }
                        }
                        NowPlayingScreen(
                            book = book,
                            chapter = chapter,
                            playbackState = playbackState,
                            playback = playback,
                            anchor = anchor,
                            onBack = { popIfTop(route) },
                            presentation = route.presentation,
                            followActive = route.followActive,
                        )
                    }

                    entry<Route.Catalog>(clazzContentKey = { routeContentKey(it) }) { route ->
                        val factory = catalogFactory
                        if (factory == null) {
                            LaunchedEffect(route) { popIfTop(route) }
                            return@entry
                        }
                        val model = viewModel<CatalogBrowserModel> { factory() }
                        DisposableEffect(model) {
                            activeCatalogModel = model
                            onDispose {
                                if (activeCatalogModel === model) activeCatalogModel = null
                            }
                        }
                        LaunchedEffect(model, route.repairId) {
                            route.repairId?.let(model::repair)
                        }
                        CatalogBrowser(
                            model = model,
                            close = { popIfTop(route) },
                            open = { id ->
                                if (backStack.lastOrNull() == route) {
                                    while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
                                    pushIfTop(Route.Library, Route.Book(id))
                                }
                            },
                            canOpen = backStack.lastOrNull() == route && activeNowPlayingEntries == 0,
                            fetchCoverPreview = fetchCoverPreview,
                            bottomBarClearance = miniPlayerClearance,
                        )
                    }
                },
            )
            val showMiniPlayer = miniPlayerTarget != null &&
                !isOnNowPlaying &&
                activeNowPlayingEntries == 0
            if (showMiniPlayer) {
                val (miniBook, miniChapter) = miniPlayerTarget
                val miniKey = ChapterKey(miniBook.id, miniChapter.id)
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .fillMaxWidth(),
                ) {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    ) { data ->
                        Snackbar(
                            snackbarData = data,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    MiniPlayer(
                        book = miniBook,
                        chapter = miniChapter,
                        playbackState = playbackState,
                        onOpenNowPlaying = {
                            val currentTop = backStack.lastOrNull()
                            if (currentTop != null && currentTop !is Route.NowPlaying) {
                                pushIfTop(
                                    currentTop,
                                    Route.NowPlaying(
                                        bookId = miniBook.id,
                                        chapterId = miniChapter.id,
                                        presentation = NowPlayingPresentation.Expanded,
                                        followActive = true,
                                    ),
                                )
                            }
                        },
                        onBack15 = { playback.seekBy(miniKey, (-15).seconds) },
                        onPlayPause = {
                            if (playbackState.phase != Phase.Paused && playbackState.activeChapter == miniKey) {
                                playback.pause()
                            } else {
                                playback.requestPlay(miniKey)
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

private fun expandedNowPlayingTransitionMetadata(): Map<String, Any> =
    NavDisplay.transitionSpec {
        ContentTransform(
            targetContentEnter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
            ),
            initialContentExit = ExitTransition.KeepUntilTransitionsFinished,
            targetContentZIndex = 1f,
        )
    } + NavDisplay.popTransitionSpec {
        ContentTransform(
            targetContentEnter = EnterTransition.None,
            initialContentExit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            ),
            targetContentZIndex = -1f,
        )
    } + NavDisplay.predictivePopTransitionSpec {
        ContentTransform(
            targetContentEnter = EnterTransition.None,
            initialContentExit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            ),
            targetContentZIndex = -1f,
        )
    }

@Composable
private fun LibraryScreenScaffold(
    title: String,
    historyUnavailable: Boolean,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.headlineMedium,
    onBack: (() -> Unit)? = null,
    topAction: (@Composable () -> Unit)? = null,
    titleAction: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold { insets ->
        Column(Modifier.padding(insets).fillMaxSize().padding(horizontal = 20.dp)) {
            if (onBack != null) Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        MorsebookIcons.Back,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                topAction?.invoke()
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    modifier = Modifier.weight(1f).padding(vertical = 16.dp),
                    style = titleStyle,
                )
                titleAction?.invoke()
            }
            if (historyUnavailable) {
                Text(
                    "Reading history unavailable",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            content()
        }
    }
}

@Composable
private fun DeleteBookAction(
    id: String,
    title: String,
    deleteBook: suspend (String) -> Unit,
    unavailable: Boolean = false,
    repair: (() -> Unit)? = null,
) {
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
            modifier = Modifier.clickable { confirm = true },
        )
    } else {
        TextButton(onClick = { confirm = true }) { Text("Delete book") }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { if (!busy) confirm = false },
        title = { Text(if (unavailable) "Unable to load $title" else "Delete $title?") },
        text = {
            Text(
                if (failed) "Couldn’t delete this book. Try again."
                else if (unavailable) "Some book files may be missing or damaged. Removing this book also deletes its reading progress from this device."
                else "This removes the book and its reading progress from this device.",
            )
        },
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
        dismissButton = { TextButton(enabled = !busy, onClick = { confirm = false }) { Text("Cancel") } },
    )
}

@Composable
private fun BrowseRow(
    title: String,
    lastPlayed: Boolean,
    progress: Float? = null,
    read: Boolean = false,
    supportingText: String? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    open: () -> Unit,
) {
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
            onClick = open,
            onLongClick = onLongClick,
            onLongClickLabel = "Change reading status",
        ),
    )
}
