package com.github.danieladams456.morsebook.app.playback

import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.github.danieladams456.morsebook.*
import com.github.danieladams456.morsebook.app.catalog.*
import com.github.danieladams456.morsebook.catalog.NormalizedChapter
import com.github.danieladams456.morsebook.app.data.PlaybackSettings
import com.github.danieladams456.morsebook.app.data.playbackSettingsStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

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

    private fun seed(offset: Int = 6) {
        LocalLibrary(books).addGutenberg(entry) { "Hello world." }
        worker.submit { app.reading.started(key, offset) }.get(10, TimeUnit.SECONDS)
    }

    private fun drain() { worker.submit {}.get(10, TimeUnit.SECONDS) }

    @Test fun coldNotificationWaitsForRecoveryBeforeRestoringSelection() = runTest {
        seed()
        assertTrue(target.copyRecursively(replacement))
        assertTrue(target.resolve("1.txt").delete())
        val release = CountDownLatch(1)
        worker.execute { release.await() }
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store))
        try {
            runtime.media.notification(null, Phase.Paused)
            release.countDown()
            runtime.ready.await()
            drain()

            assertFalse(replacement.exists())
            assertEquals(key, runtime.state.value.lastPlayed)
            assertEquals(6, runtime.state.value.bookmarks[key])
        } finally {
            release.countDown()
            runtime.closeMedia()
        }
    }

    @Test fun startupRealignsLegacyBookmarkAfterOldDirectoryWasMoved() = runTest {
        seed(offset = 9) // The old repair left the bookmark inside "world".
        assertTrue(target.renameTo(replacement))
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store))
        runtime.ready.await()
        drain()

        val state = runtime.state.value
        assertEquals(key, state.lastPlayed)
        assertEquals(Phase.Paused, state.phase)
        val saved = worker.submit<Int?> { app.reading.chapters().single().offset }.get(10, TimeUnit.SECONDS)
        assertEquals(6, saved)
        assertEquals(6, state.bookmarks[key])
        assertEquals(6f / "Hello world.".length, state.progress(key, "Hello world.".length))
        val preview = runtime.preview(key, state.bookmarks.getValue(key))
        assertEquals(WordRange(6, 11), preview.word)
    }

    @Test fun failedHistoryReadKeepsReplacementForOfflineRetry() = runTest {
        seed()
        val staged = app.filesDir.resolve("replacement")
        assertTrue(target.renameTo(staged))
        assertTrue(target.mkdir())
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store))
        runtime.ready.await()
        drain()
        assertTrue(target.delete())
        assertTrue(staged.renameTo(replacement))

        // Room rejects the history read on the main thread. Keep the staged book retryable.
        val library = app.library
        assertFailsWith<RepairPending> { library.addGutenberg(entry) { error("Unexpected download") } }
        assertTrue(replacement.exists())
        assertTrue(library.books.value.isEmpty())
        runtime.seekBy(key, (-15).seconds)
        drain()
        assertNull(runtime.state.value.lastPlayed)

        runtime.coordinator.repair(entry.preferred, BookImporter { error("Unexpected download") })
        drain()
        assertEquals(entry.id, library.books.value.single().id)
        assertEquals(6, runtime.state.value.bookmarks[key])
    }

    @Test fun blockedDeletionAllowsOtherBookmarksAndTransportCommands() = runTest {
        seed()
        val other = catalogBook(22, "Other", "Author", "")
        LocalLibrary(books).addGutenberg(other) { "Another story." }
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        var closes = 0
        val writeCount = java.util.concurrent.atomic.AtomicInteger()
        val writes = MutableStateFlow(0)
        val audio = object : AudioDevice {
            override fun acquireFocus() = true
            override fun abandonFocus() = Unit
            override fun open() = object : PcmOutput {
                override val bufferSizeFrames = 4096
                override fun start() = Unit
                override fun write(samples: ShortArray, offset: Int, length: Int): Int {
                    writes.value = writeCount.incrementAndGet()
                    return length
                }
                override fun playedFrames() = 1L
                override fun pause() = Unit
                override fun flush() = Unit
                override fun close() { closes++ }
            }
        }
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store), audio, clearHistory = {
            entered.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS))
            app.reading.deleteBook(it)
        })
        runtime.ready.await()
        val owner = PlaybackService()
        suspend fun play() {
            runtime.start(runtime.nextRequest(), key, owner) {}
            drain()
            runtime.state.first { it.phase == Phase.Playing }
        }
        play()
        val deletion = async(Dispatchers.IO) { runtime.coordinator.deleteBook(other.id) }
        try {
            entered.await()
            val blocked = ChapterKey(other.id, "1")
            runtime.setRead(blocked, true)
            runtime.requestPlay(blocked)
            drain()
            assertEquals(key, runtime.state.value.lastPlayed)
            assertEquals(key, runtime.state.value.activeChapter)
            assertFalse(blocked in runtime.state.value.readChapters)
            val before = writes.value
            runtime.seek(key, 0)
            writes.first { it > before }
            runtime.focusLost()
            drain()
            assertEquals(1, closes)
            play()
            runtime.pause()
            drain()
            assertEquals(Phase.Paused, runtime.state.value.phase)
            assertEquals(0, runtime.state.value.bookmarks[key])
            assertEquals(0, worker.submit<Int?> { app.reading.chapters().single().offset }.get(5, TimeUnit.SECONDS))
            assertEquals(2, closes)
            assertFalse(deletion.isCompleted)
        } finally {
            release.countDown()
        }
        deletion.await()
    }

    @Test fun failedClearRestoresPausedSelectionAndInvalidatesQueuedPlay() = runTest {
        seed()
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store), clearHistory = {
            throw java.io.IOException("History unavailable")
        })
        runtime.ready.await()
        val ticket = runtime.nextRequest()
        assertFailsWith<java.io.IOException> { runtime.coordinator.deleteBook(entry.id) }
        val stopped = CompletableDeferred<Unit>()
        runtime.start(ticket, key, PlaybackService()) { stopped.complete(Unit) }
        stopped.await()
        drain()
        assertEquals(key, runtime.state.value.lastPlayed)
        assertEquals(Phase.Paused, runtime.state.value.phase)
        assertEquals(6, runtime.state.value.bookmarks[key])
        assertTrue(target.exists())
    }

    @Test fun failedStartupRejectsQueuedAndLaterStarts() = runTest {
        val release = CompletableDeferred<Unit>()
        val failingStore = object : DataStore<Preferences> by app.store {
            override val data = flow<Preferences> {
                release.await()
                error("Settings unavailable")
            }
        }
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(failingStore))
        val owner = PlaybackService()
        val queued = CompletableDeferred<Unit>()
        runtime.start(runtime.nextRequest(), key, owner) { queued.complete(Unit) }
        release.complete(Unit)
        assertFailsWith<IllegalStateException> { runtime.ready.await() }
        queued.await()
        val later = CompletableDeferred<Unit>()
        runtime.start(runtime.nextRequest(), key, owner) { later.complete(Unit) }
        later.await()
        assertEquals(Phase.Paused, runtime.state.value.phase)
    }

    @Test fun queuedPlayFocusFailureStillAllowsStartupAndFollowingCommands() = runTest {
        seed()
        val release = CountDownLatch(1)
        worker.execute { release.await() }
        val audio = object : AudioDevice {
            override fun acquireFocus(): Boolean = error("Focus unavailable")
            override fun abandonFocus() = Unit
            override fun open(): PcmOutput = error("Unexpected audio")
        }
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store), audio)
        val stopped = CompletableDeferred<Unit>()
        var failure: StartupError? = null
        runtime.start(runtime.nextRequest(), key, PlaybackService()) {
            failure = runtime.state.value.startupErrorFor(key)
            stopped.complete(Unit)
        }
        runtime.seek(key, 0)
        release.countDown()
        runtime.ready.await()
        stopped.await()
        drain()
        assertEquals(StartupError.PlaybackFailed, failure)
        assertEquals(Phase.Paused, runtime.state.value.phase)
        assertEquals(0, runtime.state.value.bookmarks[key])
    }

    @Test fun reservedSeekCompletesWithoutChangingTheBookmark() = duringFailedDeletion { runtime ->
        val seek = runtime.seek(key, 0)
        runtime.seekBy(key, (-15).seconds)
        drain()
        assertEquals(seek, runtime.state.value.completedSeekId)
        assertEquals(6, runtime.state.value.bookmarks[key])
    }

    @Test fun runtimeSeekByUpdatesBookmarkWhilePausedAndPlaying() = runTest {
        // "E " * 20: each word + gap = 8 units = 480ms at 20 WPM.
        val chapterText = "E ".repeat(20)
        LocalLibrary(books).addGutenberg(entry) { chapterText }
        worker.submit { app.reading.started(key, 20) }.get(10, TimeUnit.SECONDS)
        val starts = java.util.concurrent.atomic.AtomicInteger()
        val flushes = java.util.concurrent.atomic.AtomicInteger()
        val running = java.util.concurrent.atomic.AtomicBoolean(false)
        val head = java.util.concurrent.atomic.AtomicLong(0L)
        val accepted = mutableListOf<Short>()
        val acceptedCount = MutableStateFlow(0)
        val audio = object : AudioDevice {
            override fun acquireFocus() = true
            override fun abandonFocus() = Unit
            override fun open() = object : PcmOutput {
                override val bufferSizeFrames = 4096
                override fun start() {
                    running.set(true)
                    starts.incrementAndGet()
                }
                override fun write(samples: ShortArray, offset: Int, length: Int): Int {
                    if (!running.get()) return 0
                    val size = synchronized(accepted) {
                        accepted.addAll(samples.slice(offset until offset + length))
                        accepted.size
                    }
                    acceptedCount.value = size
                    head.set(1L)
                    return length
                }
                override fun playedFrames() = head.get()
                override fun pause() { running.set(false) }
                override fun flush() {
                    synchronized(accepted) { accepted.clear() }
                    acceptedCount.value = 0
                    head.set(0L)
                    flushes.incrementAndGet()
                }
                override fun close() { running.set(false) }
            }
        }
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store), audio)
        runtime.ready.await()
        drain()
        assertEquals(20, runtime.state.value.bookmarks[key])

        // Paused backward seek by 960ms (-2 words: 20 -> 16).
        runtime.seekBy(key, (-960).milliseconds)
        drain()
        assertEquals(Phase.Paused, runtime.state.value.phase)
        assertEquals(16, runtime.state.value.bookmarks[key])
        assertEquals(16, worker.submit<Int?> { app.reading.chapters().single().offset }.get(10, TimeUnit.SECONDS))

        // Start playback and verify playing seekBy flushes, restarts output, and renders from the target word.
        val owner = PlaybackService()
        runtime.start(runtime.nextRequest(), key, owner) {}
        drain()
        runtime.state.first { it.phase == Phase.Playing }
        val startsBefore = starts.get()
        val flushesBefore = flushes.get()
        runtime.seekBy(key, (-960).milliseconds) // 16 -> 12
        drain()
        acceptedCount.first { it >= 4096 }
        assertEquals(Phase.Playing, runtime.state.value.phase)
        assertTrue(running.get())
        assertEquals(startsBefore + 1, starts.get())
        assertEquals(flushesBefore + 1, flushes.get())
        assertEquals(12, runtime.state.value.audibleWord)
        assertEquals(12, runtime.state.value.bookmarks[key])
        assertEquals(12, worker.submit<Int?> { app.reading.chapters().single().offset }.get(10, TimeUnit.SECONDS))
        val expected = ShortArray(4096)
        MorsePcmStream.open(StreamOptions(chapterText, DEFAULT_SAMPLE_RATE_HZ, 12))
            .read(runtime.state.value.settings, expected)
        val rendered = synchronized(accepted) { accepted.take(expected.size) }
        assertEquals(expected.toList(), rendered)
        runtime.destroyed(owner)
        drain()
    }

    @Test fun reservedReadEditShowsToastAndPreservesProgressAfterRollback() = duringFailedDeletion { runtime ->
        runtime.setRead(key, true)
        drain()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Chapter status unchanged. Try again when the book is available.",
            ShadowToast.getTextOfLatestToast())
        assertFalse(key in runtime.state.value.readChapters)
        assertEquals(6, runtime.state.value.bookmarks[key])
    }

    private fun duringFailedDeletion(action: (PlaybackRuntime) -> Unit) = runTest {
        seed()
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store), clearHistory = {
            entered.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS))
            throw java.io.IOException("Rollback")
        })
        runtime.ready.await()
        val deletion = async(Dispatchers.IO) {
            assertFailsWith<java.io.IOException> { runtime.coordinator.deleteBook(entry.id) }
        }
        try {
            entered.await()
            action(runtime)
        } finally {
            release.countDown()
        }
        deletion.await()
        assertFalse(key in runtime.state.value.readChapters)
        assertEquals(6, runtime.state.value.bookmarks[key])
        assertEquals(6, worker.submit<Int?> { app.reading.chapters().single().offset }.get(5, TimeUnit.SECONDS))
    }

    @Test fun startupFinishesInterruptedDeletionBeforeRestoringSelection() = runTest {
        seed()
        val pending = books.resolve(".deleting/${entry.id}")
        checkNotNull(pending.parentFile).mkdirs()
        assertTrue(target.renameTo(pending))
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store))
        runtime.ready.await()
        drain()
        assertNull(runtime.state.value.lastPlayed)
        assertNull(runtime.state.value.activeChapter)
        assertTrue(worker.submit<Boolean> { app.reading.chapters().isEmpty() }.get(5, TimeUnit.SECONDS))
        assertFalse(pending.exists())
    }

    private fun simpleAudio(head: Long = 1L): AudioDevice = object : AudioDevice {
        override fun acquireFocus() = true
        override fun abandonFocus() = Unit
        override fun open() = object : PcmOutput {
            override val bufferSizeFrames = 4096
            override fun start() = Unit
            override fun write(samples: ShortArray, offset: Int, length: Int) = length
            override fun playedFrames() = head
            override fun pause() = Unit
            override fun flush() = Unit
            override fun close() = Unit
        }
    }

    @Test fun pauseIfNotCancelsOtherPendingPlayAndPreservesSameChapterPendingPlay() = runTest {
        LocalLibrary(books).commit(
            entry.preferred,
            ImportedBook(
                listOf(
                    NormalizedChapter("One", "Hello world."),
                    NormalizedChapter("Two", "Goodbye world."),
                ),
            ),
            repairing = false,
        )
        val chapter1 = ChapterKey(entry.id, "1")
        val chapter2 = ChapterKey(entry.id, "2")
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store), simpleAudio())
        runtime.ready.await()
        val owner = PlaybackService()

        // Pending Play for chapter1 is cancelled when opening chapter2 even while phase is still Paused.
        runtime.requestPlay(chapter1)
        val intent1 = assertNotNull(shadowOf(app).nextStartedService)
        assertEquals(Phase.Paused, runtime.state.value.phase)
        runtime.pauseIfNot(chapter2)
        val rejected = CompletableDeferred<Unit>()
        runtime.start(intent1.getLongExtra("request", -1), chapter1, owner) { rejected.complete(Unit) }
        rejected.await()
        drain()
        assertEquals(Phase.Paused, runtime.state.value.phase)
        assertNull(runtime.state.value.activeChapter)

        // Pending Play for chapter2 is preserved when opening chapter2.
        runtime.requestPlay(chapter2)
        val intent2 = assertNotNull(shadowOf(app).nextStartedService)
        runtime.pauseIfNot(chapter2)
        runtime.start(intent2.getLongExtra("request", -1), chapter2, owner) {}
        drain()
        assertEquals(chapter2, runtime.state.value.activeChapter)
        assertNotEquals(Phase.Paused, runtime.state.value.phase)

        runtime.destroyed(owner)
        drain()
    }

    @Test fun reservePreservesPendingPlayForAnotherBookWhilePausingActiveBook() = runTest {
        seed()
        val other = catalogBook(22, "Other", "Author", "")
        LocalLibrary(books).addGutenberg(other) { "Another story." }
        val otherKey = ChapterKey(other.id, "1")
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store), simpleAudio())
        runtime.ready.await()
        val owner = PlaybackService()

        // Start playing book A (which is also lastPlayed), then issue a pending Play for book B.
        runtime.requestPlay(key)
        val intentA = assertNotNull(shadowOf(app).nextStartedService)
        runtime.start(intentA.getLongExtra("request", -1), key, owner) {}
        drain()
        assertEquals(key, runtime.state.value.activeChapter)

        runtime.requestPlay(otherKey)
        val intentB = assertNotNull(shadowOf(app).nextStartedService)

        // Deleting book A must pause A without invalidating book B's pending ticket.
        runtime.coordinator.deleteBook(entry.id)
        drain()
        assertEquals(Phase.Paused, runtime.state.value.phase)

        runtime.start(intentB.getLongExtra("request", -1), otherKey, owner) {}
        drain()
        assertEquals(otherKey, runtime.state.value.activeChapter)
        assertNotEquals(Phase.Paused, runtime.state.value.phase)

        runtime.destroyed(owner)
        drain()
    }

    @Test fun setReadOnActiveChapterPreservesPendingPlayForAnotherChapter() = runTest {
        LocalLibrary(books).commit(
            entry.preferred,
            ImportedBook(
                listOf(
                    NormalizedChapter("One", "Hello world."),
                    NormalizedChapter("Two", "Goodbye world."),
                ),
            ),
            repairing = false,
        )
        val chapter1 = ChapterKey(entry.id, "1")
        val chapter2 = ChapterKey(entry.id, "2")
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store), simpleAudio(head = 0L))
        runtime.ready.await()
        val owner = PlaybackService()

        // Chapter 1 is active; user requests chapter 2 and marks chapter 1 read before service delivery.
        runtime.requestPlay(chapter1)
        val intent1 = assertNotNull(shadowOf(app).nextStartedService)
        runtime.start(intent1.getLongExtra("request", -1), chapter1, owner) {}
        drain()
        assertEquals(chapter1, runtime.state.value.activeChapter)

        runtime.requestPlay(chapter2)
        val intent2 = assertNotNull(shadowOf(app).nextStartedService)
        runtime.setRead(chapter1, true)
        drain()
        assertTrue(chapter1 in runtime.state.value.readChapters)
        assertEquals(Phase.Paused, runtime.state.value.phase)

        // Chapter 2's pending ticket must remain valid.
        runtime.start(intent2.getLongExtra("request", -1), chapter2, owner) {}
        drain()
        assertEquals(chapter2, runtime.state.value.activeChapter)
        assertNotEquals(Phase.Paused, runtime.state.value.phase)

        runtime.destroyed(owner)
        drain()
    }

    @Test fun resetBookProgressOnActiveBookPreservesPendingPlayForAnotherBook() = runTest {
        seed()
        val other = catalogBook(22, "Other", "Author", "")
        LocalLibrary(books).addGutenberg(other) { "Another story." }
        val otherKey = ChapterKey(other.id, "1")
        val runtime = PlaybackRuntime(app, worker, PlaybackSettings(app.store), simpleAudio(head = 0L))
        runtime.ready.await()
        val owner = PlaybackService()

        // Book A is active while Play for book B is awaiting service delivery.
        runtime.requestPlay(key)
        val intentA = assertNotNull(shadowOf(app).nextStartedService)
        runtime.start(intentA.getLongExtra("request", -1), key, owner) {}
        drain()
        assertEquals(key, runtime.state.value.activeChapter)

        runtime.requestPlay(otherKey)
        val intentB = assertNotNull(shadowOf(app).nextStartedService)
        runtime.resetBookProgress(entry.id)
        drain()
        assertEquals(Phase.Paused, runtime.state.value.phase)
        assertNull(runtime.state.value.bookmarks[key])
        assertNull(runtime.state.value.lastPlayed)

        // Book B's pending ticket must remain valid.
        runtime.start(intentB.getLongExtra("request", -1), otherKey, owner) {}
        drain()
        assertEquals(otherKey, runtime.state.value.activeChapter)
        assertNotEquals(Phase.Paused, runtime.state.value.phase)

        // Resetting a book does still cancel a pending Play targeting that same book.
        runtime.requestPlay(key)
        val staleA = assertNotNull(shadowOf(app).nextStartedService)
        runtime.resetBookProgress(entry.id)
        val rejected = CompletableDeferred<Unit>()
        runtime.start(staleA.getLongExtra("request", -1), key, owner, rejectedWhileActive = { rejected.complete(Unit) }) {}
        rejected.await()
        drain()
        assertEquals(otherKey, runtime.state.value.activeChapter)

        runtime.destroyed(owner)
        drain()
    }
}
