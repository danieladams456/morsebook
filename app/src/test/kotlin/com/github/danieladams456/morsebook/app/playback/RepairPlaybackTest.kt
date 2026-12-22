package com.github.danieladams456.morsebook.app.playback

import androidx.test.core.app.ApplicationProvider
import com.github.danieladams456.morsebook.app.catalog.*
import com.github.danieladams456.morsebook.app.data.PlaybackSettings
import com.github.danieladams456.morsebook.app.data.playbackSettingsStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RepairPlaybackTest {
    private val app = ApplicationProvider.getApplicationContext<MorseApplication>()
    private val MorseApplication.store by playbackSettingsStore()
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val entry = catalogBook(11, "Alice", "Carroll", "")
    private val key = ChapterKey(entry.id, "1")
    private val books = app.filesDir.resolve("books")
    private val target = books.resolve(entry.id)
    private val replacement = books.resolve(".repairs/${entry.id}")

    @After fun stop() { worker.shutdownNow() }

    private fun seed() {
        LocalLibrary(books).addGutenberg(entry) { "Hello world." }
        worker.submit { app.reading.started(key, 6) }.get(10, TimeUnit.SECONDS)
    }

    private fun drain() { worker.submit {}.get(10, TimeUnit.SECONDS) }

    @Test fun coldNotificationLeavesRecoveryToPlaybackWorkerBeforeRestoringSelection() {
        seed()
        assertTrue(target.copyRecursively(replacement))
        assertTrue(target.resolve("1.txt").delete())
        val release = CountDownLatch(1)
        worker.execute { release.await() }
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store))
        runtime.media.notification(null, Phase.Paused)
        release.countDown()
        drain()

        assertFalse(replacement.exists())
        assertEquals(key, runtime.state.value.selected)
        assertEquals(6, runtime.state.value.bookmarks[key])
    }

    @Test fun failedHistoryReadKeepsReplacementForOfflineRetry() {
        seed()
        val staged = app.filesDir.resolve("replacement")
        assertTrue(target.renameTo(staged))
        assertTrue(target.mkdir())
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store))
        drain()
        assertTrue(target.delete())
        assertTrue(staged.renameTo(replacement))

        // After the old target was moved, only the adoption reads remain. Room rejects both
        // on the main thread. A failed read must not publish the book with an empty bookmark.
        val library = app.library
        assertFailsWith<RepairPending> { library.addGutenberg(entry) { error("Unexpected download") } }
        assertTrue(replacement.exists())
        assertTrue(library.books.value.isEmpty())
        runtime.select(key)
        drain()
        assertNull(runtime.state.value.selected)

        worker.submit { library.addGutenberg(entry) { error("Unexpected download") } }.get(10, TimeUnit.SECONDS)
        drain()
        assertEquals(entry.id, library.books.value.single().id)
        assertEquals(6, runtime.state.value.bookmarks[key])
    }
}
