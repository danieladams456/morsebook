package com.github.danieladams456.morsebook.app

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.ChapterKey

internal enum class NowPlayingPresentation {
    Hierarchical,
    Expanded,
}

internal sealed interface Route {
    data object Library : Route
    data class Book(val bookId: String) : Route
    data class NowPlaying(
        val bookId: String,
        val chapterId: String,
        val presentation: NowPlayingPresentation = NowPlayingPresentation.Hierarchical,
        val followActive: Boolean = false,
    ) : Route
    data class Catalog(val repairId: String? = null) : Route
}

/**
 * Stable Navigation 3 content key for [route].
 *
 * Excludes [Route.NowPlaying.followActive] so promoting a peeked Now Playing entry to follow
 * active playback after pressing Play keeps its [ChapterViewport] ViewModelStore, saved UI state,
 * and transition state intact.
 */
internal fun routeContentKey(route: Route): String = when (route) {
    Route.Library -> "library"
    is Route.Book -> "book:${route.bookId}"
    is Route.NowPlaying -> "now_playing:${route.bookId}:${route.chapterId}:${route.presentation.name}"
    is Route.Catalog -> if (route.repairId == null) "catalog" else "repair:${route.repairId}"
}

internal fun initialBackStack(books: List<Book>, lastPlayed: ChapterKey?): SnapshotStateList<Route> {
    val routes = mutableStateListOf<Route>(Route.Library)
    if (lastPlayed != null) {
        val book = books.find { it.id == lastPlayed.book }
        if (book != null && book.chapters.any { it.id == lastPlayed.chapter }) {
            routes += Route.Book(book.id)
            routes += Route.NowPlaying(
                bookId = book.id,
                chapterId = lastPlayed.chapter,
                presentation = NowPlayingPresentation.Hierarchical,
                followActive = true,
            )
        }
    }
    return routes
}

internal fun routeBackStackSaver(): Saver<SnapshotStateList<Route>, Any> = listSaver(
    save = { stack ->
        buildList<String> {
            for (route in stack) {
                when (route) {
                    Route.Library -> add("library")
                    is Route.Book -> {
                        add("book")
                        add(route.bookId)
                    }
                    is Route.NowPlaying -> {
                        add("now_playing")
                        add(route.bookId)
                        add(route.chapterId)
                        add(route.presentation.name)
                        add(route.followActive.toString())
                    }
                    is Route.Catalog -> {
                        val repair = route.repairId
                        if (repair == null) {
                            add("catalog")
                        } else {
                            add("repair")
                            add(repair)
                        }
                    }
                }
            }
        }
    },
    restore = { saved ->
        fun fallback() = mutableStateListOf<Route>(Route.Library)
        if (saved.isEmpty()) return@listSaver fallback()
        val routes = mutableListOf<Route>()
        val seenKeys = HashSet<String>()
        var index = 0
        while (index < saved.size) {
            val route = when (saved[index++]) {
                "library" -> Route.Library
                "book" -> {
                    if (index >= saved.size) return@listSaver fallback()
                    Route.Book(saved[index++])
                }
                "now_playing" -> {
                    if (index + 3 >= saved.size) return@listSaver fallback()
                    val bookId = saved[index++]
                    val chapterId = saved[index++]
                    val presentation = runCatching { NowPlayingPresentation.valueOf(saved[index++]) }
                        .getOrElse { return@listSaver fallback() }
                    val followActive = saved[index++].toBooleanStrictOrNull()
                        ?: return@listSaver fallback()
                    Route.NowPlaying(bookId, chapterId, presentation, followActive)
                }
                "catalog" -> Route.Catalog(repairId = null)
                "repair" -> {
                    if (index >= saved.size) return@listSaver fallback()
                    Route.Catalog(repairId = saved[index++])
                }
                else -> return@listSaver fallback()
            }
            if (seenKeys.add(routeContentKey(route))) routes += route
        }
        if (routes.firstOrNull() != Route.Library) return@listSaver fallback()
        mutableStateListOf<Route>().apply { addAll(routes) }
    },
)
