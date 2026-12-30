package com.github.danieladams456.morsebook.app

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.ChapterKey

internal sealed interface Route {
    data object Library : Route
    data class Book(val bookId: String) : Route
    data class NowPlaying(val bookId: String, val chapterId: String) : Route
    data class Catalog(val repairId: String? = null) : Route
}

internal fun initialBackStack(books: List<Book>, selected: ChapterKey?): SnapshotStateList<Route> {
    val routes = mutableStateListOf<Route>(Route.Library)
    if (selected != null) {
        val book = books.find { it.id == selected.book }
        if (book != null) {
            routes += Route.Book(book.id)
            if (book.chapters.any { it.id == selected.chapter }) {
                routes += Route.NowPlaying(book.id, selected.chapter)
            }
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
        val seen = HashSet<Route>()
        var index = 0
        while (index < saved.size) {
            val route = when (saved[index++]) {
                "library" -> Route.Library
                "book" -> {
                    if (index >= saved.size) return@listSaver fallback()
                    Route.Book(saved[index++])
                }
                "now_playing" -> {
                    if (index + 1 >= saved.size) return@listSaver fallback()
                    Route.NowPlaying(saved[index++], saved[index++])
                }
                "catalog" -> Route.Catalog(repairId = null)
                "repair" -> {
                    if (index >= saved.size) return@listSaver fallback()
                    Route.Catalog(repairId = saved[index++])
                }
                else -> return@listSaver fallback()
            }
            if (seen.add(route)) routes += route
        }
        if (routes.firstOrNull() != Route.Library) return@listSaver fallback()
        mutableStateListOf<Route>().apply { addAll(routes) }
    },
)
