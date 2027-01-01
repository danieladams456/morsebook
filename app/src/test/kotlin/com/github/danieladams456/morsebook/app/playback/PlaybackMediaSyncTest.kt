package com.github.danieladams456.morsebook.app.playback

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState as SystemState
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.github.danieladams456.morsebook.app.catalog.ImportedBook
import com.github.danieladams456.morsebook.app.catalog.LocalLibrary
import com.github.danieladams456.morsebook.app.catalog.catalogBook
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.PlaybackSettings
import com.github.danieladams456.morsebook.catalog.NormalizedChapter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowMediaSession

@Implements(MediaSession::class)
class RecordingMediaSessionShadow : ShadowMediaSession() {
    @Implementation
    protected fun setCallback(callback: MediaSession.Callback?) {
        latestCallback = callback
    }

    @Implementation
    protected fun setCallback(callback: MediaSession.Callback?, handler: android.os.Handler?) {
        latestCallback = callback
    }

    @Implementation
    protected fun setMetadata(metadata: MediaMetadata?) {
        latestMetadata = metadata
        metadataUpdates++
    }

    @Implementation
    protected fun setPlaybackState(state: SystemState?) {
        latestPlaybackState = state
        playbackStateUpdates++
    }

    companion object {
        var latestCallback: MediaSession.Callback? = null
            private set
        var latestMetadata: MediaMetadata? = null
            private set
        var latestPlaybackState: SystemState? = null
            private set
        var metadataUpdates: Int = 0
            private set
        var playbackStateUpdates: Int = 0
            private set

        fun resetRecording() {
            latestCallback = null
            latestMetadata = null
            latestPlaybackState = null
            metadataUpdates = 0
            playbackStateUpdates = 0
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [RecordingMediaSessionShadow::class])
class PlaybackMediaSyncTest {
    private val app = ApplicationProvider.getApplicationContext<MorseApplication>()
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val entry = catalogBook(11, "Alice", "Carroll", "")
    private val chapter1 = ChapterKey(entry.id, "1")
    private val chapter2 = ChapterKey(entry.id, "2")
    private val bookDir = app.filesDir.resolve("books").resolve(entry.id)
    private val createdMedia = mutableListOf<PlaybackMedia>()

    private fun trackMedia(media: PlaybackMedia): PlaybackMedia = media.also { createdMedia += it }

    @Before fun resetRecorder() {
        RecordingMediaSessionShadow.resetRecording()
    }

    @After fun clearRecorder() {
        createdMedia.forEach(PlaybackMedia::close)
        createdMedia.clear()
        RecordingMediaSessionShadow.resetRecording()
    }

    private fun seedTwoChapterBook(lastPlayed: ChapterKey? = null): Book {
        val book = LocalLibrary(app.filesDir.resolve("books")).commit(
            entry.preferred,
            ImportedBook(
                listOf(
                    NormalizedChapter("Chapter One", "Hello world."),
                    NormalizedChapter("Chapter Two", "Goodbye world."),
                ),
            ),
            repairing = false,
        )
        if (lastPlayed != null) {
            val dbWorker = Executors.newSingleThreadExecutor()
            try {
                dbWorker.submit { app.reading.started(lastPlayed, 0) }.get(10, TimeUnit.SECONDS)
            } finally {
                dbWorker.shutdownNow()
            }
        }
        return book
    }

    private fun fakeControls(initial: PlaybackState): PlaybackControls = object : PlaybackControls {
        override val state: StateFlow<PlaybackState> = MutableStateFlow(initial)
        override suspend fun preview(chapter: ChapterKey, offset: Int) = error("Unused")
        override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
        override fun requestPlay(chapter: ChapterKey) = Unit
        override fun pause() = Unit
        override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
        override fun seekBy(chapter: ChapterKey, offset: Duration) = Unit
        override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
        override fun setTextMode(mode: PlaybackTextMode) = Unit
    }

    private fun awaitServiceStop(service: PlaybackService) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!shadowOf(service).isStoppedBySelf && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(service).isStoppedBySelf, "PlaybackService did not call stopSelf within timeout")
    }

    @Test fun syncRestoresPreExistingLastPlayedNotificationAndSession() {
        val book = seedTwoChapterBook()
        val controls = fakeControls(
            PlaybackState(
                lastPlayed = chapter1,
                phase = Phase.Paused,
                historyStatus = HistoryStatus.Loaded,
            ),
        )
        val media = trackMedia(PlaybackMedia(app, controls) { id -> book.takeIf { it.id == id } })
        shadowOf(Looper.getMainLooper()).idle()

        // Simulate PlaybackService.onStartCommand overwriting notification & session for a failing start.
        val starting = media.notification(chapter2, Phase.Starting)
        notifications.notify(PlaybackMedia.ID, starting)
        assertEquals("Chapter Two", shadowOf(notifications).getNotification(PlaybackMedia.ID)?.extras?.getString(Notification.EXTRA_TITLE))
        assertEquals("Chapter Two", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals(SystemState.STATE_PLAYING, RecordingMediaSessionShadow.latestPlaybackState?.state)

        // State stayed (chapter1, Paused), so the collector does not re-emit; sync() must restore it.
        media.sync()

        val restored = assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
        assertEquals("Chapter One", restored.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Alice · Carroll", restored.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(listOf("Replay 15s", "Play"), restored.actions.map { it.title })
        assertEquals(0, restored.flags and Notification.FLAG_ONGOING_EVENT)
        assertEquals("Chapter One", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals("Alice · Carroll", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_ARTIST))
        assertEquals("Alice", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_ALBUM))
        assertEquals("Carroll", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_AUTHOR))
        assertEquals(SystemState.STATE_PAUSED, RecordingMediaSessionShadow.latestPlaybackState?.state)
    }

    @Test fun syncClearsNotificationAndSessionWhenLastPlayedIsNull() {
        val book = seedTwoChapterBook()
        val controls = fakeControls(
            PlaybackState(
                lastPlayed = null,
                phase = Phase.Paused,
                historyStatus = HistoryStatus.Loaded,
            ),
        )
        val media = trackMedia(PlaybackMedia(app, controls) { id -> book.takeIf { it.id == id } })
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))

        // Simulate PlaybackService.onStartCommand posting a Starting foreground notification.
        val starting = media.notification(chapter1, Phase.Starting)
        notifications.notify(PlaybackMedia.ID, starting)
        assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
        assertEquals("Chapter One", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals(SystemState.STATE_PLAYING, RecordingMediaSessionShadow.latestPlaybackState?.state)
        val metadataUpdatesBeforeSync = RecordingMediaSessionShadow.metadataUpdates
        val stateUpdatesBeforeSync = RecordingMediaSessionShadow.playbackStateUpdates

        // State stayed (null, Paused); sync() must cancel the notification and clear MediaSession.
        media.sync()

        assertNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
        assertTrue(RecordingMediaSessionShadow.metadataUpdates > metadataUpdatesBeforeSync)
        assertTrue(RecordingMediaSessionShadow.playbackStateUpdates > stateUpdatesBeforeSync)
        assertNull(RecordingMediaSessionShadow.latestMetadata)
        assertNull(RecordingMediaSessionShadow.latestPlaybackState)
    }

    @Test fun serviceFinishStartSyncsToLastPlayedWhenForegroundStartFailsSynchronously() = runBlocking {
        seedTwoChapterBook(lastPlayed = chapter1)
        app.playback.ready.await()
        app.playback.media // Initialize observer before foreground start.
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(chapter1, app.playback.state.value.lastPlayed)
        assertEquals(Phase.Paused, app.playback.state.value.phase)
        assertEquals("Chapter One", shadowOf(notifications).getNotification(PlaybackMedia.ID)?.extras?.getString(Notification.EXTRA_TITLE))

        // Remove chapter 2 text so PlaybackController.play(chapter2) fails synchronously.
        assertTrue(bookDir.resolve("2.txt").delete())

        app.playback.requestPlay(chapter2)
        val startIntent = assertNotNull(shadowOf(app).nextStartedService)
        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        service.onStartCommand(startIntent, 0, 1)

        // Foreground start temporarily overwrote the notification and MediaSession with chapter 2.
        assertEquals("Chapter Two", shadowOf(service).lastForegroundNotification?.extras?.getString(Notification.EXTRA_TITLE))
        assertEquals("Chapter Two", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals(SystemState.STATE_PLAYING, RecordingMediaSessionShadow.latestPlaybackState?.state)

        awaitServiceStop(service)

        val state = app.playback.state.value
        assertEquals(Phase.Paused, state.phase)
        assertNull(state.activeChapter)
        assertEquals(chapter1, state.lastPlayed)
        assertEquals(StartupError.PlaybackFailed, state.startupErrorFor(chapter2))
        assertTrue(shadowOf(service).isForegroundStopped)
        assertFalse(shadowOf(service).notificationShouldRemoved)

        val restored = assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
        assertEquals("Chapter One", restored.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Alice · Carroll", restored.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(listOf("Replay 15s", "Play"), restored.actions.map { it.title })
        assertEquals(0, restored.flags and Notification.FLAG_ONGOING_EVENT)
        assertEquals("Chapter One", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals(SystemState.STATE_PAUSED, RecordingMediaSessionShadow.latestPlaybackState?.state)
    }

    @Test fun serviceFinishStartClearsNotificationAndSessionWhenStartFailsWithNoLastPlayed() = runBlocking {
        seedTwoChapterBook(lastPlayed = null)
        app.playback.ready.await()
        app.playback.media
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(app.playback.state.value.lastPlayed)
        assertEquals(Phase.Paused, app.playback.state.value.phase)
        assertNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))

        // Remove chapter 1 text so PlaybackController.play(chapter1) fails synchronously.
        assertTrue(bookDir.resolve("1.txt").delete())

        app.playback.requestPlay(chapter1)
        val startIntent = assertNotNull(shadowOf(app).nextStartedService)
        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        service.onStartCommand(startIntent, 0, 1)

        // Foreground start populated notification and MediaSession for chapter 1 before failing.
        assertEquals("Chapter One", shadowOf(service).lastForegroundNotification?.extras?.getString(Notification.EXTRA_TITLE))
        assertEquals("Chapter One", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals(SystemState.STATE_PLAYING, RecordingMediaSessionShadow.latestPlaybackState?.state)
        val metadataUpdatesBeforeFinish = RecordingMediaSessionShadow.metadataUpdates
        val stateUpdatesBeforeFinish = RecordingMediaSessionShadow.playbackStateUpdates

        awaitServiceStop(service)

        val state = app.playback.state.value
        assertEquals(Phase.Paused, state.phase)
        assertNull(state.activeChapter)
        assertNull(state.lastPlayed)
        assertEquals(StartupError.PlaybackFailed, state.startupErrorFor(chapter1))
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).notificationShouldRemoved)

        assertNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
        assertTrue(RecordingMediaSessionShadow.metadataUpdates > metadataUpdatesBeforeFinish)
        assertTrue(RecordingMediaSessionShadow.playbackStateUpdates > stateUpdatesBeforeFinish)
        assertNull(RecordingMediaSessionShadow.latestMetadata)
        assertNull(RecordingMediaSessionShadow.latestPlaybackState)
    }

    @Test fun serviceFinishStartSyncsToLastPlayedWhenStaleTicketRejectsStart() = runBlocking {
        seedTwoChapterBook(lastPlayed = chapter1)
        app.playback.ready.await()
        app.playback.media
        shadowOf(Looper.getMainLooper()).idle()

        // Invalidate the play ticket before the service processes onStartCommand.
        app.playback.requestPlay(chapter2)
        val staleIntent = assertNotNull(shadowOf(app).nextStartedService)
        app.playback.pause()

        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        service.onStartCommand(staleIntent, 0, 1)
        assertEquals("Chapter Two", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals(SystemState.STATE_PLAYING, RecordingMediaSessionShadow.latestPlaybackState?.state)

        awaitServiceStop(service)

        assertEquals(Phase.Paused, app.playback.state.value.phase)
        assertEquals(chapter1, app.playback.state.value.lastPlayed)
        assertNull(app.playback.state.value.startupError)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertFalse(shadowOf(service).notificationShouldRemoved)

        val restored = assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
        assertEquals("Chapter One", restored.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(listOf("Replay 15s", "Play"), restored.actions.map { it.title })
        assertEquals(0, restored.flags and Notification.FLAG_ONGOING_EVENT)
        assertEquals("Chapter One", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals(SystemState.STATE_PAUSED, RecordingMediaSessionShadow.latestPlaybackState?.state)
    }

    @Test fun serviceFinishStartClearsNotificationAndSessionOnPlayActionWithNoLastPlayed() = runBlocking {
        seedTwoChapterBook(lastPlayed = null)
        app.playback.ready.await()
        app.playback.media
        shadowOf(Looper.getMainLooper()).idle()

        val playIntent = Intent(app, PlaybackService::class.java).setAction(PlaybackMedia.PLAY)
        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        service.onStartCommand(playIntent, 0, 1)

        // Foreground start temporarily set MediaSession to PLAYING before worker saw target == null.
        assertEquals(SystemState.STATE_PLAYING, RecordingMediaSessionShadow.latestPlaybackState?.state)
        val metadataUpdatesBeforeFinish = RecordingMediaSessionShadow.metadataUpdates
        val stateUpdatesBeforeFinish = RecordingMediaSessionShadow.playbackStateUpdates

        awaitServiceStop(service)

        assertEquals(Phase.Paused, app.playback.state.value.phase)
        assertNull(app.playback.state.value.lastPlayed)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).notificationShouldRemoved)
        assertNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
        assertTrue(RecordingMediaSessionShadow.metadataUpdates > metadataUpdatesBeforeFinish)
        assertTrue(RecordingMediaSessionShadow.playbackStateUpdates > stateUpdatesBeforeFinish)
        assertNull(RecordingMediaSessionShadow.latestMetadata)
        assertNull(RecordingMediaSessionShadow.latestPlaybackState)
    }

    class ControllableAudioApplication : MorseApplication() {
        var openEntered: CountDownLatch? = null
        var releaseOpen: CountDownLatch? = null
        val head = AtomicLong(0L)
        val worker = Executors.newSingleThreadScheduledExecutor()

        override fun createCoverFetcher() = null

        override fun createPlaybackRuntime(): PlaybackRuntime = PlaybackRuntime(
            context = this,
            worker = worker,
            settings = PlaybackSettings(this),
            audioDevice = object : AudioDevice {
                override fun acquireFocus() = true
                override fun abandonFocus() = Unit
                override fun open(): PcmOutput {
                    openEntered?.countDown()
                    releaseOpen?.await(5, TimeUnit.SECONDS)
                    return object : PcmOutput {
                        override val bufferSizeFrames = 24_000
                        override fun start() = Unit
                        override fun write(samples: ShortArray, offset: Int, length: Int) = length
                        override fun playedFrames() = head.get()
                        override fun pause() = Unit
                        override fun flush() = Unit
                        override fun close() = Unit
                    }
                }
            },
        )
    }

    private fun awaitCondition(description: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(condition(), "Timed out waiting for: $description")
    }

    @Test
    @Config(application = ControllableAudioApplication::class)
    fun coldStartForegroundNotificationSurvivesMainLooperBeforeWorkerStarts() = runBlocking {
        val customApp = app as ControllableAudioApplication
        val openEntered = CountDownLatch(1)
        val releaseOpen = CountDownLatch(1)
        customApp.openEntered = openEntered
        customApp.releaseOpen = releaseOpen
        seedTwoChapterBook(lastPlayed = null)
        customApp.playback.ready.await()
        // Do NOT touch customApp.playback.media first: exercise the real cold-start lazy init path.

        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        try {
            customApp.playback.requestPlay(chapter1)
            val startIntent = assertNotNull(shadowOf(customApp).nextStartedService)
            service.onStartCommand(startIntent, 0, 1)

            assertTrue(openEntered.await(5, TimeUnit.SECONDS), "Worker did not enter AudioDevice.open")
            assertEquals(Phase.Paused, customApp.playback.state.value.phase)
            val metadataUpdatesBeforeIdle = RecordingMediaSessionShadow.metadataUpdates
            val stateUpdatesBeforeIdle = RecordingMediaSessionShadow.playbackStateUpdates
            // Draining the main looper while the worker is still opening audio must NOT let
            // PlaybackMedia's initial (null, Paused) emission clobber the foreground notification/session.
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(metadataUpdatesBeforeIdle, RecordingMediaSessionShadow.metadataUpdates)
            assertEquals(stateUpdatesBeforeIdle, RecordingMediaSessionShadow.playbackStateUpdates)
            assertEquals("Chapter One", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
            assertEquals(SystemState.STATE_PLAYING, RecordingMediaSessionShadow.latestPlaybackState?.state)
            assertEquals(
                "Chapter One",
                shadowOf(service).lastForegroundNotification?.extras?.getString(Notification.EXTRA_TITLE),
            )
            val active = assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
            assertEquals("Chapter One", active.extras.getString(Notification.EXTRA_TITLE))
            assertTrue((active.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        } finally {
            releaseOpen.countDown()
            customApp.playback.pause()
            awaitServiceStop(service)
            customApp.worker.shutdownNow()
        }
    }

    @Test
    @Config(application = ControllableAudioApplication::class)
    fun coldStartForNewChapterWithPreExistingLastPlayedSurvivesMainLooperBeforeWorkerStarts() = runBlocking {
        val customApp = app as ControllableAudioApplication
        val openEntered = CountDownLatch(1)
        val releaseOpen = CountDownLatch(1)
        customApp.openEntered = openEntered
        customApp.releaseOpen = releaseOpen
        seedTwoChapterBook(lastPlayed = chapter1)
        customApp.playback.ready.await()
        // Do NOT touch customApp.playback.media first: exercise cold-start lazy init when lastPlayed != null.

        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        try {
            customApp.playback.requestPlay(chapter2)
            val startIntent = assertNotNull(shadowOf(customApp).nextStartedService)
            service.onStartCommand(startIntent, 0, 1)

            assertTrue(openEntered.await(5, TimeUnit.SECONDS), "Worker did not enter AudioDevice.open")
            assertEquals(Phase.Paused, customApp.playback.state.value.phase)
            val metadataUpdatesBeforeIdle = RecordingMediaSessionShadow.metadataUpdates
            val stateUpdatesBeforeIdle = RecordingMediaSessionShadow.playbackStateUpdates
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(metadataUpdatesBeforeIdle, RecordingMediaSessionShadow.metadataUpdates)
            assertEquals(stateUpdatesBeforeIdle, RecordingMediaSessionShadow.playbackStateUpdates)
            val active = assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
            assertEquals("Chapter Two", active.extras.getString(Notification.EXTRA_TITLE))
            assertTrue((active.flags and Notification.FLAG_ONGOING_EVENT) != 0)
            assertEquals("Chapter Two", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
            assertEquals(SystemState.STATE_PLAYING, RecordingMediaSessionShadow.latestPlaybackState?.state)
        } finally {
            releaseOpen.countDown()
            customApp.playback.pause()
            awaitServiceStop(service)
            customApp.worker.shutdownNow()
        }
    }

    @Test
    @Config(application = ControllableAudioApplication::class)
    fun serviceResyncsNotificationAndSessionWhenStaleStartArrivesDuringActivePlayback() = runBlocking {
        val customApp = app as ControllableAudioApplication
        customApp.head.set(1L)
        seedTwoChapterBook(lastPlayed = chapter1)
        customApp.playback.ready.await()
        customApp.playback.media
        shadowOf(Looper.getMainLooper()).idle()

        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        try {
            customApp.playback.requestPlay(chapter1)
            val startIntent1 = assertNotNull(shadowOf(customApp).nextStartedService)
            service.onStartCommand(startIntent1, 0, 1)
            awaitCondition("chapter1 playing") {
                customApp.playback.state.value.phase == Phase.Playing &&
                    customApp.playback.state.value.activeChapter == chapter1
            }
            assertEquals("Chapter One", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
            assertEquals(SystemState.STATE_PLAYING, RecordingMediaSessionShadow.latestPlaybackState?.state)

            // Issue a start intent for chapter 2, then invalidate its ticket without pausing chapter 1
            // (matching e.g. reserving another book while chapter 1 continues playing).
            customApp.playback.requestPlay(chapter2)
            val staleIntent2 = assertNotNull(shadowOf(customApp).nextStartedService)
            customApp.playback.nextRequest(chapter2.book)

            service.onStartCommand(staleIntent2, 0, 2)
            assertEquals("Chapter Two", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))

            // Drain worker and main looper; service must stay alive on chapter 1 and restore notification/session.
            customApp.worker.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse(shadowOf(service).isStoppedBySelf)
            assertEquals(Phase.Playing, customApp.playback.state.value.phase)
            assertEquals(chapter1, customApp.playback.state.value.activeChapter)
            val activeNotification = assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
            assertEquals("Chapter One", activeNotification.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(listOf("Replay 15s", "Pause"), activeNotification.actions.map { it.title })
            assertTrue((activeNotification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
            assertEquals("Chapter One", RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
            assertEquals(SystemState.STATE_PLAYING, RecordingMediaSessionShadow.latestPlaybackState?.state)
        } finally {
            customApp.playback.pause()
            awaitServiceStop(service)
            customApp.worker.shutdownNow()
        }
    }

    @Test fun mediaSessionOnPlayPrefersActiveChapterDuringStartupAndFallsBackToLastPlayed() {
        val book = seedTwoChapterBook()
        val stateFlow = MutableStateFlow(
            PlaybackState(
                activeChapter = chapter2,
                phase = Phase.Starting,
                lastPlayed = chapter1,
                historyStatus = HistoryStatus.Loaded,
            ),
        )
        val requested = mutableListOf<ChapterKey>()
        val controls = object : PlaybackControls {
            override val state: StateFlow<PlaybackState> = stateFlow
            override suspend fun preview(chapter: ChapterKey, offset: Int) = error("Unused")
            override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
            override fun requestPlay(chapter: ChapterKey) { requested += chapter }
            override fun pause() = Unit
            override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
            override fun seekBy(chapter: ChapterKey, offset: Duration) = Unit
            override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
            override fun setTextMode(mode: PlaybackTextMode) = Unit
        }
        trackMedia(PlaybackMedia(app, controls) { id -> book.takeIf { it.id == id } })
        shadowOf(Looper.getMainLooper()).idle()

        val callback = assertNotNull(RecordingMediaSessionShadow.latestCallback)
        callback.onPlay()
        assertEquals(listOf(chapter2), requested)

        stateFlow.value = stateFlow.value.copy(activeChapter = null, phase = Phase.Paused)
        shadowOf(Looper.getMainLooper()).idle()
        callback.onPlay()
        assertEquals(listOf(chapter2, chapter1), requested)
    }
}
