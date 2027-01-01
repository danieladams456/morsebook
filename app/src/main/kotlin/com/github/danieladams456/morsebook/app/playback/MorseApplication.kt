package com.github.danieladams456.morsebook.app.playback

import android.app.Application
import androidx.room.Room
import com.github.danieladams456.morsebook.app.catalog.CoverCache
import com.github.danieladams456.morsebook.app.catalog.CoverFetcher
import com.github.danieladams456.morsebook.app.catalog.CoverLoader
import com.github.danieladams456.morsebook.app.catalog.CoverRepository
import com.github.danieladams456.morsebook.app.catalog.LibraryCoordinator
import com.github.danieladams456.morsebook.app.catalog.LibraryPlayback
import com.github.danieladams456.morsebook.app.catalog.LocalLibrary
import com.github.danieladams456.morsebook.app.catalog.NetworkCoverFetcher
import com.github.danieladams456.morsebook.app.catalog.createHttpClient
import com.github.danieladams456.morsebook.app.data.ReadingDatabase
import com.github.danieladams456.morsebook.app.data.loadReading
import com.github.danieladams456.morsebook.app.ui.CoverBitmapCache

open class MorseApplication : Application() {
    internal val reading by lazy { Room.databaseBuilder(this, ReadingDatabase::class.java, "reading.db").build().reading() }
    internal val library by lazy { LocalLibrary(filesDir.resolve("books"), repairHistory = { book, reset, text ->
        reading.repairBook(book, reset, text)
    }) }
    internal val coordinator get() = playback.coordinator
    private val playbackLazy = lazy { createPlaybackRuntime() }
    val playback: PlaybackRuntime get() = playbackLazy.value
    @Volatile private var coverFetcherDisabled = false
    internal val httpClient by lazy { createHttpClient() }
    internal val coverCache by lazy { CoverCache(cacheDir.resolve("covers")) }
    internal val coverLoader by lazy {
        CoverLoader(coverCache, if (coverFetcherDisabled) null else createCoverFetcher())
    }
    internal val covers by lazy { CoverRepository(coverLoader, { coordinator }) }
    private val coverBitmapsLazy = lazy { CoverBitmapCache() }
    internal val coverBitmaps: CoverBitmapCache get() = coverBitmapsLazy.value

    internal open fun createPlaybackRuntime(): PlaybackRuntime = PlaybackRuntime(this)

    internal fun disableCoverFetcher() {
        coverFetcherDisabled = true
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (coverBitmapsLazy.isInitialized()) {
            coverBitmaps.onTrimMemory(level)
        }
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        if (coverBitmapsLazy.isInitialized()) {
            coverBitmaps.evictAll()
        }
    }

    override fun onTerminate() {
        if (playbackLazy.isInitialized()) {
            playback.closeMedia()
        }
        super.onTerminate()
    }

    open fun createCoverFetcher(): CoverFetcher? = NetworkCoverFetcher(httpClient)

    internal fun createCoordinator(
        commands: LibraryPlayback,
        clearHistory: (String) -> Unit,
        repaired: (ReadingSnapshot) -> Unit,
        restore: suspend (ReadingSnapshot) -> Unit
    ) = LibraryCoordinator({ library }, clearHistory, commands, prepareRepair = { book, text ->
        val snapshot = loadReading(listOf(book), reading) { text(it.chapter) }
        check(snapshot.historyStatus == HistoryStatus.Loaded) { "Reading history unavailable" }
        fun() { repaired(snapshot) }
    }) { installed ->
        restore(loadReading(installed.books.value, reading) { installed.loadChapterText(it.book, it.chapter) })
    }
}
