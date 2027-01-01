package com.github.danieladams456.morsebook.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowserModel
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.HistoryStatus
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.StartupError
import com.github.danieladams456.morsebook.app.ui.CoverBitmapCache
import com.github.danieladams456.morsebook.app.ui.CoverFileResolver
import com.github.danieladams456.morsebook.app.ui.LocalCoverBitmaps
import com.github.danieladams456.morsebook.app.ui.LocalCoverFileResolver
import com.github.danieladams456.morsebook.app.ui.LocalReducedMotion
import com.github.danieladams456.morsebook.app.ui.calmCrossfadeTransform
import com.github.danieladams456.morsebook.app.ui.expandedNowPlayingEnterTransform
import com.github.danieladams456.morsebook.app.ui.expandedNowPlayingPopTransform
import com.github.danieladams456.morsebook.app.ui.hierarchicalPopTransform
import com.github.danieladams456.morsebook.app.ui.hierarchicalPushTransform
import com.github.danieladams456.morsebook.app.ui.isPostInstallBookTransition
import com.github.danieladams456.morsebook.app.ui.miniPlayerEnterTransition
import com.github.danieladams456.morsebook.app.ui.miniPlayerExitTransition
import kotlin.time.Duration.Companion.seconds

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
    val fontScale = LocalDensity.current.fontScale
    val miniPlayerClearance = if (miniPlayerTarget != null) miniPlayerClearanceForFontScale(fontScale) else 0.dp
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
        when (val top = backStack.lastOrNull()) {
            is Route.Catalog -> {
                val model = activeCatalogModel
                if (model == null) {
                    popRoute()
                } else if (!model.adding && !(top.repairId != null && model.repairId == null)) {
                    if (model.selected != null && model.repairId == null && top.repairId == null) {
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
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val reducedMotion = LocalReducedMotion.current

    CompositionLocalProvider(
        LocalCoverBitmaps provides resolvedCoverBitmaps,
        LocalCoverFileResolver provides resolvedCoverFileResolver,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .semantics { testTagsAsResourceId = true },
        ) {
            NavDisplay(
                backStack = backStack,
                onBack = handleBack,
                entryDecorators = entryDecorators,
                transitionSpec = {
                    val fromKey = initialState.entries.lastOrNull()?.contentKey
                    val toKey = targetState.entries.lastOrNull()?.contentKey
                    if (isPostInstallBookTransition(fromKey, toKey)) {
                        calmCrossfadeTransform(reducedMotion = reducedMotion)
                    } else {
                        hierarchicalPushTransform(rtl = rtl, reducedMotion = reducedMotion)
                    }
                },
                popTransitionSpec = {
                    val fromKey = initialState.entries.lastOrNull()?.contentKey
                    val toKey = targetState.entries.lastOrNull()?.contentKey
                    if (isPostInstallBookTransition(fromKey, toKey)) {
                        calmCrossfadeTransform(reducedMotion = reducedMotion)
                    } else {
                        hierarchicalPopTransform(rtl = rtl, reducedMotion = reducedMotion)
                    }
                },
                predictivePopTransitionSpec = {
                    hierarchicalPopTransform(rtl = rtl, reducedMotion = reducedMotion)
                },
                entryProvider = entryProvider {
                    entry<Route.Library>(clazzContentKey = { routeContentKey(it) }) {
                        val libraryScroll = rememberLazyListState()
                        LibraryScreen(
                            books = books,
                            unavailable = unavailable,
                            pending = pending,
                            playbackState = playbackState,
                            onOpenBook = { id -> pushIfTop(Route.Library, Route.Book(id)) },
                            onOpenCatalog = if (catalogFactory != null) ({ pushIfTop(Route.Library, Route.Catalog()) }) else null,
                            onRepairBook = if (catalogFactory != null) ({ id -> pushIfTop(Route.Library, Route.Catalog(repairId = id)) }) else null,
                            onDeleteBook = deleteBook,
                            onResetProgress = { id -> playback.resetBookProgress(id) },
                            bottomBarClearance = miniPlayerClearance,
                            listState = libraryScroll,
                        )
                    }

                    entry<Route.Book>(clazzContentKey = { routeContentKey(it) }) { route ->
                        val book = books.find { it.id == route.bookId } ?: return@entry
                        val bookScroll = rememberLazyListState()
                        BookScreen(
                            book = book,
                            playbackState = playbackState,
                            onBack = { popIfTop(route) },
                            onOpenChapter = { id ->
                                val follow = id == playbackState.lastPlayed || id == playbackState.activeChapter
                                if (pushIfTop(
                                        route,
                                        Route.NowPlaying(
                                            bookId = book.id,
                                            chapterId = id.chapter,
                                            presentation = NowPlayingPresentation.Hierarchical,
                                            followActive = follow,
                                        ),
                                    )
                                ) {
                                    playback.pauseIfNot(id)
                                }
                            },
                            onHeroNowPlaying = { id ->
                                pushIfTop(
                                    route,
                                    Route.NowPlaying(
                                        bookId = book.id,
                                        chapterId = id.chapter,
                                        presentation = NowPlayingPresentation.Hierarchical,
                                        followActive = true,
                                    ),
                                )
                            },
                            onHeroPlay = { id ->
                                val follow = id == playbackState.lastPlayed || id == playbackState.activeChapter
                                if (pushIfTop(
                                        route,
                                        Route.NowPlaying(
                                            bookId = book.id,
                                            chapterId = id.chapter,
                                            presentation = NowPlayingPresentation.Hierarchical,
                                            followActive = follow,
                                        ),
                                    )
                                ) {
                                    playback.requestPlay(id)
                                }
                            },
                            onSetChapterRead = playback::setRead,
                            onResetProgress = { playback.resetBookProgress(book.id) },
                            onDeleteBook = deleteBook,
                            bottomBarClearance = miniPlayerClearance,
                            listState = bookScroll,
                        )
                    }

                    entry<Route.NowPlaying>(
                        clazzContentKey = { routeContentKey(it) },
                        metadata = { route ->
                            if (route.presentation == NowPlayingPresentation.Expanded) {
                                expandedNowPlayingTransitionMetadata(reducedMotion = reducedMotion)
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
                                playbackState.activeChapter == null && playbackState.startupError?.chapter == routeKey -> routeKey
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
                            isRepair = route.repairId != null,
                            fetchCoverPreview = fetchCoverPreview,
                            bottomBarClearance = miniPlayerClearance,
                        )
                    }
                },
            )

            // Keep the Mini Player completely stationary across all 4 browse screens, and smoothly
            // glide/fade it out and back in synced with Now Playing transitions; once hidden,
            // AnimatedVisibility unmounts it so TalkBack/touch cannot leak through.
            val miniPlayerVisible = miniPlayerTarget != null && !isOnNowPlaying
            val currentMiniPlayerTarget by rememberUpdatedState(miniPlayerTarget)
            var miniPlayerComposed by remember { mutableStateOf(false) }
            var retainedMiniPlayerTarget by remember { mutableStateOf(miniPlayerTarget) }
            if (miniPlayerTarget != null) {
                retainedMiniPlayerTarget = miniPlayerTarget
            } else if (!miniPlayerComposed) {
                retainedMiniPlayerTarget = null
            }
            AnimatedVisibility(
                visible = miniPlayerVisible,
                enter = miniPlayerEnterTransition(reducedMotion = reducedMotion),
                exit = miniPlayerExitTransition(reducedMotion = reducedMotion),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .fillMaxWidth(),
            ) {
                DisposableEffect(Unit) {
                    miniPlayerComposed = true
                    onDispose {
                        miniPlayerComposed = false
                        if (currentMiniPlayerTarget == null) retainedMiniPlayerTarget = null
                    }
                }
                val target = miniPlayerTarget ?: retainedMiniPlayerTarget
                if (target != null) {
                    val (miniBook, miniChapter) = target
                    val miniKey = ChapterKey(miniBook.id, miniChapter.id)
                    Column(modifier = Modifier.fillMaxWidth()) {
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
                                if (!miniPlayerVisible) return@MiniPlayer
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
                            onBack15 = {
                                if (miniPlayerVisible) playback.seekBy(miniKey, (-15).seconds)
                            },
                            onPlayPause = {
                                if (!miniPlayerVisible) return@MiniPlayer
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
}

private fun expandedNowPlayingTransitionMetadata(reducedMotion: Boolean): Map<String, Any> =
    NavDisplay.transitionSpec { expandedNowPlayingEnterTransform(reducedMotion = reducedMotion) } +
        NavDisplay.popTransitionSpec { expandedNowPlayingPopTransform(reducedMotion = reducedMotion) } +
        NavDisplay.predictivePopTransitionSpec { expandedNowPlayingPopTransform(reducedMotion = reducedMotion) }
