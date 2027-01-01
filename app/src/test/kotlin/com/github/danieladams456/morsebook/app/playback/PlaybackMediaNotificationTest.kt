package com.github.danieladams456.morsebook.app.playback

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.media.MediaMetadata
import android.media.session.PlaybackState as SystemState
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.github.danieladams456.morsebook.app.R
import com.github.danieladams456.morsebook.app.catalog.ImportedBook
import com.github.danieladams456.morsebook.app.catalog.LocalLibrary
import com.github.danieladams456.morsebook.app.catalog.catalogBook
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.PlaybackSettings
import com.github.danieladams456.morsebook.app.ui.CoverBitmapCache
import com.github.danieladams456.morsebook.app.ui.CoverFileResolver
import com.github.danieladams456.morsebook.app.ui.MEDIA_ARTWORK_SIZE_PX
import com.github.danieladams456.morsebook.catalog.NormalizedChapter
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import morsebook.v1.Book as Metadata
import morsebook.v1.Chapter
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [RecordingMediaSessionShadow::class])
class PlaybackMediaNotificationTest {
    @get:Rule val temp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<MorseApplication>()
    private val notifications = app.getSystemService(NotificationManager::class.java)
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

    private fun awaitCondition(description: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(condition(), "Timed out waiting for: $description")
    }

    private fun writeSolidCoverFile(color: Int): File {
        val file = temp.newFile("cover_${System.nanoTime()}.png")
        val bmp = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawRect(0f, 0f, 200f, 300f, Paint().apply { this.color = color })
        }
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun notificationUsesCustomIconNormalizedMetadataNoDurationAndCorrectDispatchTargets() {
        val metadata = Metadata.newBuilder()
            .setId("pg-1404")
            .setTitle("The Federalist Papers")
            .addAuthors("Alexander Hamilton")
            .addAuthors("James Madison")
            .addAuthors("John Jay")
            .addChapters(Chapter.newBuilder().setId("01").setTitle("Federalist No. 1").setTextLengthUtf16(500))
            .build()
        val book = Book(metadata)
        val key = ChapterKey(book.id, "01")
        val stateFlow = MutableStateFlow(
            PlaybackState(activeChapter = key, lastPlayed = key, phase = Phase.Playing, historyStatus = HistoryStatus.Loaded),
        )
        val controls = recordingControls(stateFlow)
        val artworkExecutor = Executors.newSingleThreadExecutor()
        var media: PlaybackMedia? = null
        try {
            media = trackMedia(
                PlaybackMedia(
                    context = app,
                    controls = controls,
                    lookupBook = { id -> book.takeIf { it.id == id } },
                    artworkDispatcher = artworkExecutor.asCoroutineDispatcher(),
                ),
            )
            awaitCondition("playing notification posted with artwork") {
                RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null
            }

            val playing = assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
            assertEquals(R.drawable.ic_notification_morsebook, playing.smallIcon.resId)
            assertEquals("Federalist No. 1", playing.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(
                "The Federalist Papers · Alexander Hamilton, James Madison & 1 other",
                playing.extras.getString(Notification.EXTRA_TEXT),
            )
            assertEquals(listOf("Replay 15s", "Pause"), playing.actions.map { it.title })

            // Replay 15s and Pause dispatch through non-exported BroadcastReceiver (no foreground-service flicker)
            val replayPending = shadowOf(playing.actions[0].actionIntent)
            assertTrue(replayPending.isBroadcast)
            assertEquals(PlaybackMedia.REPLAY_15, replayPending.savedIntent.action)
            assertEquals(PlaybackMediaReceiver::class.java.name, replayPending.savedIntent.component?.className)

            val pausePending = shadowOf(playing.actions[1].actionIntent)
            assertTrue(pausePending.isBroadcast)
            assertEquals(PlaybackMedia.PAUSE, pausePending.savedIntent.action)
            assertEquals(PlaybackMediaReceiver::class.java.name, pausePending.savedIntent.component?.className)
            assertEquals(
                listOf(0, 1),
                playing.extras.getIntArray(Notification.EXTRA_COMPACT_ACTIONS)?.toList(),
            )

            // Verify receiver is explicitly non-exported in manifest
            val receiverInfo = app.packageManager.getReceiverInfo(
                android.content.ComponentName(app, PlaybackMediaReceiver::class.java),
                PackageManager.ComponentInfoFlags.of(0),
            )
            assertFalse(receiverInfo.exported, "PlaybackMediaReceiver must be non-exported")

            // Verify normalized MediaMetadata and omission of duration/seek
            val mediaMeta = assertNotNull(RecordingMediaSessionShadow.latestMetadata)
            assertEquals("Federalist No. 1", mediaMeta.getString(MediaMetadata.METADATA_KEY_TITLE))
            assertEquals("The Federalist Papers", mediaMeta.getString(MediaMetadata.METADATA_KEY_ALBUM))
            assertEquals("Alexander Hamilton, James Madison & John Jay", mediaMeta.getString(MediaMetadata.METADATA_KEY_AUTHOR))
            assertEquals("Alexander Hamilton, James Madison & John Jay", mediaMeta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST))
            assertEquals(
                "The Federalist Papers · Alexander Hamilton, James Madison & 1 other",
                mediaMeta.getString(MediaMetadata.METADATA_KEY_ARTIST),
            )
            assertFalse(mediaMeta.containsKey(MediaMetadata.METADATA_KEY_DURATION))

            val sessionState = assertNotNull(RecordingMediaSessionShadow.latestPlaybackState)
            assertEquals(SystemState.STATE_PLAYING, sessionState.state)
            assertEquals(SystemState.PLAYBACK_POSITION_UNKNOWN, sessionState.position)
            assertEquals(0L, sessionState.actions and SystemState.ACTION_SEEK_TO)
            assertTrue((sessionState.actions and SystemState.ACTION_REWIND) != 0L)
            assertEquals(listOf(PlaybackMedia.REPLAY_15), sessionState.customActions.map { it.action })

            // Transition to Paused -> Play dispatches via ForegroundService
            stateFlow.value = stateFlow.value.copy(activeChapter = null, phase = Phase.Paused)
            shadowOf(Looper.getMainLooper()).idle()

            val paused = assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
            assertEquals(listOf("Replay 15s", "Play"), paused.actions.map { it.title })
            val playPending = shadowOf(paused.actions[1].actionIntent)
            assertTrue(playPending.isForegroundService)
            assertEquals(PlaybackMedia.PLAY, playPending.savedIntent.action)
            assertEquals(PlaybackService::class.java.name, playPending.savedIntent.component?.className)
            assertEquals(SystemState.STATE_PAUSED, RecordingMediaSessionShadow.latestPlaybackState?.state)
            assertEquals(SystemState.PLAYBACK_POSITION_UNKNOWN, RecordingMediaSessionShadow.latestPlaybackState?.position)
        } finally {
            media?.close()
            artworkExecutor.shutdownNow()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun artworkRendersOffMainThreadAndUpdatesReactivelyWhenCoverDownloadFinishes() {
        val metadata = Metadata.newBuilder()
            .setId("pg-215")
            .setTitle("The Call of the Wild")
            .addAuthors("Jack London")
            .addChapters(Chapter.newBuilder().setId("01").setTitle("Chapter I").setTextLengthUtf16(500))
            .build()
        val initialBook = Book(metadata, coverFile = null)
        val booksFlow = MutableStateFlow(listOf(initialBook))
        val key = ChapterKey(initialBook.id, "01")
        val stateFlow = MutableStateFlow(
            PlaybackState(lastPlayed = key, phase = Phase.Paused, historyStatus = HistoryStatus.Loaded),
        )
        val ranOffMainThread = AtomicBoolean(false)
        val renderThread = Executors.newSingleThreadExecutor { runnable ->
            Thread({
                ranOffMainThread.set(Looper.myLooper() != Looper.getMainLooper())
                runnable.run()
            }, "test-artwork-worker")
        }
        val blockRender = CountDownLatch(1)
        var media: PlaybackMedia? = null
        try {
            media = trackMedia(
                PlaybackMedia(
                    context = app,
                    controls = recordingControls(stateFlow),
                    lookupBook = { id -> booksFlow.value.find { it.id == id } },
                    booksFlow = { booksFlow },
                    coverBitmaps = CoverBitmapCache(),
                    artworkDispatcher = renderThread.asCoroutineDispatcher(),
                ),
            )

            awaitCondition("initial procedural square artwork rendered off-thread") {
                RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null
            }
            assertTrue(ranOffMainThread.get(), "Artwork must render off the main thread")

            val proceduralArt = assertNotNull(
                RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART),
            )
            assertEquals(MEDIA_ARTWORK_SIZE_PX, proceduralArt.width)
            assertEquals(MEDIA_ARTWORK_SIZE_PX, proceduralArt.height)
            val proceduralCenter = proceduralArt.getPixel(MEDIA_ARTWORK_SIZE_PX / 2, MEDIA_ARTWORK_SIZE_PX / 2)

            // Simulate post-install / on-demand cover download completing via LocalLibrary.books update
            val downloadedCover = writeSolidCoverFile(AndroidColor.rgb(34, 150, 82))
            // Gate the worker thread briefly to verify existing procedural artwork is retained
            // (no blank/null artwork flicker) while the downloaded cover renders off-thread.
            val enteredRender = CountDownLatch(1)
            renderThread.execute {
                enteredRender.countDown()
                blockRender.await(5, TimeUnit.SECONDS)
            }
            assertTrue(enteredRender.await(5, TimeUnit.SECONDS))
            booksFlow.value = listOf(initialBook.copy(coverFile = downloadedCover))
            shadowOf(Looper.getMainLooper()).idle()
            val midUpgradeArt = RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            assertTrue(
                midUpgradeArt === proceduralArt,
                "Expected same-book procedural artwork to stay visible while downloaded cover renders",
            )
            blockRender.countDown()

            awaitCondition("reactive real cover artwork updated") {
                val latest = RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                latest != null && latest !== proceduralArt
            }
            val updatedArt = assertNotNull(
                RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART),
            )
            val updatedCenter = updatedArt.getPixel(MEDIA_ARTWORK_SIZE_PX / 2, MEDIA_ARTWORK_SIZE_PX / 2)
            assertNotEquals(proceduralCenter, updatedCenter)
            assertTrue(
                AndroidColor.green(updatedCenter) > 130 && AndroidColor.red(updatedCenter) < 60,
                "Expected downloaded green cover at center, got #${Integer.toHexString(updatedCenter)}",
            )
            assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID)?.getLargeIcon())
        } finally {
            blockRender.countDown()
            media?.close()
            renderThread.shutdownNow()
        }
    }

    @Test fun coldStartNotificationIsSafeBeforeRecoveryAndUpgradesOnceLoaded() {
        val lookupCount = AtomicInteger(0)
        val booksFlowAccessCount = AtomicInteger(0)
        val metadata = Metadata.newBuilder()
            .setId("pg-215")
            .setTitle("The Call of the Wild")
            .addAuthors("Jack London")
            .addChapters(Chapter.newBuilder().setId("01").setTitle("Chapter I").setTextLengthUtf16(500))
            .build()
        val book = Book(metadata)
        val booksFlow = MutableStateFlow(listOf(book))
        val key = ChapterKey(book.id, "01")
        val stateFlow = MutableStateFlow(
            PlaybackState(activeChapter = key, phase = Phase.Starting, historyStatus = HistoryStatus.Loading),
        )
        val artworkExecutor = Executors.newSingleThreadExecutor()
        var media: PlaybackMedia? = null
        try {
            media = trackMedia(
                PlaybackMedia(
                    context = app,
                    controls = recordingControls(stateFlow),
                    lookupBook = {
                        lookupCount.incrementAndGet()
                        book.takeIf { b -> b.id == it }
                    },
                    booksFlow = {
                        booksFlowAccessCount.incrementAndGet()
                        booksFlow
                    },
                    artworkDispatcher = artworkExecutor.asCoroutineDispatcher(),
                ),
            )
            shadowOf(Looper.getMainLooper()).idle()

            // Cold-start notification must never touch library lookups while recovery is still Loading
            val cold = media.notification(key, Phase.Starting)
            assertEquals(0, lookupCount.get())
            assertEquals(0, booksFlowAccessCount.get())
            assertEquals(R.drawable.ic_notification_morsebook, cold.smallIcon.resId)
            assertEquals("MorseBook", cold.extras.getString(Notification.EXTRA_TITLE))
            assertNull(cold.extras.getString(Notification.EXTRA_TEXT))
            assertEquals(listOf("Replay 15s", "Pause"), cold.actions.map { it.title })
            assertNull(RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))

            // Once library recovery completes, metadata & square artwork populate automatically
            stateFlow.value = stateFlow.value.copy(historyStatus = HistoryStatus.Loaded)
            awaitCondition("metadata upgraded after recovery") {
                RecordingMediaSessionShadow.latestMetadata?.getString(MediaMetadata.METADATA_KEY_TITLE) == "Chapter I" &&
                    RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null
            }
            assertTrue(lookupCount.get() > 0)
            assertTrue(booksFlowAccessCount.get() > 0)
            val upgraded = assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
            assertEquals("Chapter I", upgraded.extras.getString(Notification.EXTRA_TITLE))
            assertEquals("The Call of the Wild · Jack London", upgraded.extras.getString(Notification.EXTRA_TEXT))
        } finally {
            media?.close()
            artworkExecutor.shutdownNow()
        }
    }

    @Test fun mediaSessionRewindAndCustomActionTrigger15SecondRewind() {
        val stateFlow = MutableStateFlow(
            PlaybackState(lastPlayed = ChapterKey("pg-1", "01"), phase = Phase.Paused, historyStatus = HistoryStatus.Loaded),
        )
        val rewinds = mutableListOf<Duration>()
        val controls = recordingControls(stateFlow, onSeekCurrentBy = { rewinds += it })
        trackMedia(PlaybackMedia(app, controls) { null })
        shadowOf(Looper.getMainLooper()).idle()

        val callback = assertNotNull(RecordingMediaSessionShadow.latestCallback)
        callback.onRewind()
        callback.onCustomAction(PlaybackMedia.REPLAY_15, null)
        callback.onCustomAction("unrelated.action", null)
        assertEquals(listOf((-15).seconds, (-15).seconds), rewinds)
    }

    class RewindTestApplication : MorseApplication() {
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
                override fun open(): PcmOutput = object : PcmOutput {
                    override val bufferSizeFrames = 24_000
                    override fun start() = Unit
                    override fun write(samples: ShortArray, offset: Int, length: Int) = length
                    override fun playedFrames() = head.get()
                    override fun pause() = Unit
                    override fun flush() = Unit
                    override fun close() = Unit
                }
            },
        )
    }

    @Test
    @Config(application = RewindTestApplication::class)
    fun replay15ReceiverAndHeadsetRewindWorkWhilePausedAndPlayingWithoutStartingService() = runBlocking {
        val customApp = app as RewindTestApplication
        val entry = catalogBook(215, "The Call of the Wild", "Jack London", "")
        val chapterText = (1..80).joinToString(" ") { "word$it" }
        val word40Offset = chapterText.indexOf("word40")
        val chapterKey = ChapterKey(entry.id, "1")
        LocalLibrary(customApp.filesDir.resolve("books")).commit(
            entry.preferred,
            ImportedBook(listOf(NormalizedChapter("Chapter One", chapterText))),
            repairing = false,
        )
        val dbWorker = Executors.newSingleThreadExecutor()
        try {
            dbWorker.submit { customApp.reading.started(chapterKey, word40Offset) }.get(10, TimeUnit.SECONDS)
        } finally {
            dbWorker.shutdownNow()
        }

        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        try {
            customApp.playback.ready.await()
            customApp.playback.media
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Phase.Paused, customApp.playback.state.value.phase)
            assertEquals(word40Offset, customApp.playback.state.value.bookmarks[chapterKey])

            // 1. Paused Replay 15s via BroadcastReceiver rewinds saved bookmark and stays paused with zero service start
            val receiver = PlaybackMediaReceiver()
            receiver.onReceive(customApp, Intent(customApp, PlaybackMediaReceiver::class.java).setAction(PlaybackMedia.REPLAY_15))
            awaitCondition("paused rewind updated bookmark") {
                (customApp.playback.state.value.bookmarks[chapterKey] ?: word40Offset) < word40Offset
            }
            val afterFirstPausedRewind = customApp.playback.state.value.bookmarks.getValue(chapterKey)
            assertEquals(Phase.Paused, customApp.playback.state.value.phase)
            assertNull(shadowOf(customApp).nextStartedService, "Paused Replay 15s must not start PlaybackService")

            // 2. Paused headset ACTION_REWIND also rewinds bookmark and stays paused
            val callback = assertNotNull(RecordingMediaSessionShadow.latestCallback)
            callback.onRewind()
            awaitCondition("second paused rewind moved earlier") {
                customApp.playback.state.value.bookmarks.getValue(chapterKey) < afterFirstPausedRewind
            }
            assertEquals(Phase.Paused, customApp.playback.state.value.phase)
            assertNull(shadowOf(customApp).nextStartedService)

            // 3. Start playing from mid-chapter, then trigger Replay 15s while playing -> rewinds and keeps playing
            customApp.playback.seek(chapterKey, word40Offset)
            awaitCondition("seek to word40 settled") {
                customApp.playback.state.value.bookmarks[chapterKey] == word40Offset
            }
            customApp.head.set(1L)
            customApp.playback.requestPlay(chapterKey)
            val startIntent = assertNotNull(shadowOf(customApp).nextStartedService)
            service.onStartCommand(startIntent, 0, 1)
            awaitCondition("playback reached Playing") {
                customApp.playback.state.value.phase == Phase.Playing &&
                    customApp.playback.state.value.audibleWord == word40Offset
            }

            receiver.onReceive(customApp, Intent(customApp, PlaybackMediaReceiver::class.java).setAction(PlaybackMedia.REPLAY_15))
            awaitCondition("playing Replay 15s rewound while staying active") {
                customApp.playback.state.value.bookmarks.getValue(chapterKey) < word40Offset
            }
            assertEquals(Phase.Playing, customApp.playback.state.value.phase)

            // 4. Pause via BroadcastReceiver pauses playback without starting another service command
            receiver.onReceive(customApp, Intent(customApp, PlaybackMediaReceiver::class.java).setAction(PlaybackMedia.PAUSE))
            awaitCondition("broadcast Pause stopped playback") {
                customApp.playback.state.value.phase == Phase.Paused
            }
            assertNull(shadowOf(customApp).nextStartedService, "Broadcast Pause must not start PlaybackService")
        } finally {
            customApp.playback.pause()
            customApp.worker.shutdownNow()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(application = RewindTestApplication::class)
    fun duplicatePlayStartWhileAlreadyPlayingResyncsMediaAndPreservesReactiveCoverUpdates() = runBlocking {
        val customApp = app as RewindTestApplication
        val entry = catalogBook(215, "The Call of the Wild", "Jack London", "")
        val chapterKey = ChapterKey(entry.id, "1")
        LocalLibrary(customApp.filesDir.resolve("books")).commit(
            entry.preferred,
            ImportedBook(listOf(NormalizedChapter("Chapter One", "Hello world from the Klondike."))),
            repairing = false,
        )

        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        try {
            customApp.playback.ready.await()
            customApp.head.set(1L)
            customApp.playback.requestPlay(chapterKey)
            val firstIntent = assertNotNull(shadowOf(customApp).nextStartedService)
            service.onStartCommand(firstIntent, 0, 1)
            awaitCondition("initial play reached Playing with procedural artwork") {
                customApp.playback.state.value.phase == Phase.Playing &&
                    RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null
            }
            val proceduralArt = assertNotNull(
                RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART),
            )

            // Deliver a duplicate valid PLAY intent while already Playing the exact same chapter.
            val duplicatePlay = Intent(customApp, PlaybackService::class.java).setAction(PlaybackMedia.PLAY)
            service.onStartCommand(duplicatePlay, 0, 2)
            customApp.worker.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(Phase.Playing, customApp.playback.state.value.phase)
            // Reactive cover download completing afterward must NOT be blocked by foregroundOverrideActive.
            val downloadedCover = writeSolidCoverFile(AndroidColor.rgb(34, 150, 82))
            assertTrue(customApp.library.saveCover(entry.id, downloadedCover))

            awaitCondition("cover download propagated to MediaSession after duplicate PLAY") {
                val latest = RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                latest != null && latest !== proceduralArt
            }
            val updatedArt = assertNotNull(
                RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART),
            )
            val center = updatedArt.getPixel(MEDIA_ARTWORK_SIZE_PX / 2, MEDIA_ARTWORK_SIZE_PX / 2)
            assertTrue(
                AndroidColor.green(center) > 130 && AndroidColor.red(center) < 60,
                "Expected downloaded green cover at center after duplicate PLAY, got #${Integer.toHexString(center)}",
            )
        } finally {
            customApp.playback.pause()
            customApp.worker.shutdownNow()
        }
    }

    @Test fun closeWaitsForInFlightAndSupersededArtworkRenders() {
        val metadata = Metadata.newBuilder()
            .setId("pg-215")
            .setTitle("The Call of the Wild")
            .addAuthors("Jack London")
            .addChapters(Chapter.newBuilder().setId("01").setTitle("Chapter I").setTextLengthUtf16(500))
            .build()
        val book = Book(metadata)
        val key = ChapterKey(book.id, "01")
        val stateFlow = MutableStateFlow(
            PlaybackState(lastPlayed = key, phase = Phase.Paused, historyStatus = HistoryStatus.Loaded),
        )
        val renderEntered = CountDownLatch(1)
        val releaseRender = CountDownLatch(1)
        val renderExited = AtomicBoolean(false)
        val closeReturned = AtomicBoolean(false)
        val closeBlockedWhileRendering = AtomicBoolean(false)
        val artworkExecutor = Executors.newSingleThreadExecutor()
        val releaser = Executors.newSingleThreadExecutor()
        var media: PlaybackMedia? = null
        try {
            media = trackMedia(
                PlaybackMedia(
                    context = app,
                    controls = recordingControls(stateFlow),
                    lookupBook = { id -> book.takeIf { it.id == id } },
                    coverBitmaps = CoverBitmapCache(),
                    resolveCoverFile = CoverFileResolver { _, _ ->
                        renderEntered.countDown()
                        releaseRender.await(5, TimeUnit.SECONDS)
                        renderExited.set(true)
                        null
                    },
                    artworkDispatcher = artworkExecutor.asCoroutineDispatcher(),
                ),
            )
            assertTrue(renderEntered.await(5, TimeUnit.SECONDS), "Artwork render did not start")

            // Cancel artworkJob before close() (simulating a foreground notification override
            // while an earlier render is still active off-thread).
            media.notification(key, Phase.Starting)

            val releaseTask = releaser.submit {
                Thread.sleep(100)
                closeBlockedWhileRendering.set(!closeReturned.get())
                releaseRender.countDown()
            }

            media.close()
            closeReturned.set(true)
            releaseTask.get(5, TimeUnit.SECONDS)

            assertTrue(closeBlockedWhileRendering.get(), "close() returned while superseded artwork render was still running")
            assertTrue(renderExited.get(), "In-flight artwork render had not exited when close() returned")
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))
        } finally {
            releaseRender.countDown()
            media?.close()
            releaser.shutdownNow()
            artworkExecutor.shutdownNow()
        }
    }

    @Test fun closeSkipsQueuedArtworkRenderWithoutDeadlocking() {
        val metadata = Metadata.newBuilder()
            .setId("pg-215")
            .setTitle("The Call of the Wild")
            .addAuthors("Jack London")
            .addChapters(Chapter.newBuilder().setId("01").setTitle("Chapter I").setTextLengthUtf16(500))
            .build()
        val book = Book(metadata)
        val key = ChapterKey(book.id, "01")
        val stateFlow = MutableStateFlow(
            PlaybackState(lastPlayed = key, phase = Phase.Paused, historyStatus = HistoryStatus.Loaded),
        )
        val gateEntered = CountDownLatch(1)
        val releaseGate = CountDownLatch(1)
        val resolveCalls = AtomicInteger(0)
        val renderThread = Executors.newSingleThreadExecutor()
        var media: PlaybackMedia? = null
        try {
            renderThread.execute {
                gateEntered.countDown()
                releaseGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(gateEntered.await(5, TimeUnit.SECONDS))

            media = trackMedia(
                PlaybackMedia(
                    context = app,
                    controls = recordingControls(stateFlow),
                    lookupBook = { id -> book.takeIf { it.id == id } },
                    coverBitmaps = CoverBitmapCache(),
                    resolveCoverFile = CoverFileResolver { _, _ ->
                        resolveCalls.incrementAndGet()
                        null
                    },
                    artworkDispatcher = renderThread.asCoroutineDispatcher(),
                ),
            )
            // Must return promptly even while renderThread is still gated behind an unrelated task.
            media.close()
            releaseGate.countDown()
            renderThread.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, resolveCalls.get(), "Queued render must not execute after close()")
            assertNull(RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))
        } finally {
            media?.close()
            releaseGate.countDown()
            renderThread.shutdownNow()
        }
    }

    @Test fun concurrentCloseWaitsForInFlightRenderBeforeReturning() {
        val metadata = Metadata.newBuilder()
            .setId("pg-215")
            .setTitle("The Call of the Wild")
            .addAuthors("Jack London")
            .addChapters(Chapter.newBuilder().setId("01").setTitle("Chapter I").setTextLengthUtf16(500))
            .build()
        val book = Book(metadata)
        val key = ChapterKey(book.id, "01")
        val stateFlow = MutableStateFlow(
            PlaybackState(lastPlayed = key, phase = Phase.Paused, historyStatus = HistoryStatus.Loaded),
        )
        val renderEntered = CountDownLatch(1)
        val releaseRender = CountDownLatch(1)
        val renderExited = AtomicBoolean(false)
        val close1Started = CountDownLatch(1)
        val close2Returned = AtomicBoolean(false)
        val artworkExecutor = Executors.newSingleThreadExecutor()
        val closers = Executors.newFixedThreadPool(2)
        var media: PlaybackMedia? = null
        try {
            media = trackMedia(
                PlaybackMedia(
                    context = app,
                    controls = recordingControls(stateFlow),
                    lookupBook = { id -> book.takeIf { it.id == id } },
                    artworkDispatcher = artworkExecutor.asCoroutineDispatcher(),
                    renderArtwork = { _, _ ->
                        renderEntered.countDown()
                        releaseRender.await(5, TimeUnit.SECONDS)
                        renderExited.set(true)
                        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                    },
                ),
            )
            assertTrue(renderEntered.await(5, TimeUnit.SECONDS), "Artwork render did not start")

            val close1 = closers.submit {
                close1Started.countDown()
                media.close()
            }
            assertTrue(close1Started.await(5, TimeUnit.SECONDS))
            Thread.sleep(50)

            val close2 = closers.submit {
                media.close()
                close2Returned.set(true)
            }
            Thread.sleep(100)
            val secondReturnedEarly = close2Returned.get()
            releaseRender.countDown()
            close1.get(5, TimeUnit.SECONDS)
            close2.get(5, TimeUnit.SECONDS)

            assertFalse(secondReturnedEarly, "Concurrent close() returned while in-flight artwork render was still running")
            assertTrue(renderExited.get(), "In-flight render had not exited when concurrent close() calls completed")
            assertNull(RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))
        } finally {
            releaseRender.countDown()
            media?.close()
            closers.shutdownNow()
            artworkExecutor.shutdownNow()
        }
    }

    @Test fun closeDoesNotDispatchBackToMainDispatcherAfterQueuedOrInFlightRenderCancels() {
        val metadata = Metadata.newBuilder()
            .setId("pg-215")
            .setTitle("The Call of the Wild")
            .addAuthors("Jack London")
            .addChapters(Chapter.newBuilder().setId("01").setTitle("Chapter I").setTextLengthUtf16(500))
            .build()
        val book = Book(metadata)
        val key = ChapterKey(book.id, "01")
        val afterClose = AtomicBoolean(false)
        val dispatchesAfterClose = AtomicInteger(0)
        val delegateMain = Dispatchers.Main.immediate
        val countingMain = object : CoroutineDispatcher() {
            override fun isDispatchNeeded(context: CoroutineContext): Boolean =
                delegateMain.isDispatchNeeded(context)

            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (afterClose.get()) dispatchesAfterClose.incrementAndGet()
                delegateMain.dispatch(context, block)
            }
        }

        // Case 1: queued render skipped on close()
        val gateEntered = CountDownLatch(1)
        val releaseGate = CountDownLatch(1)
        val queuedExecutor = Executors.newSingleThreadExecutor()
        var queuedMedia: PlaybackMedia? = null
        try {
            queuedExecutor.execute {
                gateEntered.countDown()
                releaseGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(gateEntered.await(5, TimeUnit.SECONDS))

            val stateFlow = MutableStateFlow(
                PlaybackState(lastPlayed = key, phase = Phase.Paused, historyStatus = HistoryStatus.Loaded),
            )
            queuedMedia = trackMedia(
                PlaybackMedia(
                    context = app,
                    controls = recordingControls(stateFlow),
                    lookupBook = { id -> book.takeIf { it.id == id } },
                    coverBitmaps = CoverBitmapCache(),
                    mainDispatcher = countingMain,
                    artworkDispatcher = queuedExecutor.asCoroutineDispatcher(),
                ),
            )
            queuedMedia.close()
            afterClose.set(true)
            releaseGate.countDown()
            queuedExecutor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(
                0,
                dispatchesAfterClose.get(),
                "Queued artwork render must not dispatch a stale resumption onto mainDispatcher after close()",
            )
        } finally {
            queuedMedia?.close()
            releaseGate.countDown()
            queuedExecutor.shutdownNow()
        }

        // Case 2: in-flight render cancelled by close()
        afterClose.set(false)
        val renderEntered = CountDownLatch(1)
        val releaseRender = CountDownLatch(1)
        val activeExecutor = Executors.newSingleThreadExecutor()
        val releaser = Executors.newSingleThreadExecutor()
        var activeMedia: PlaybackMedia? = null
        try {
            val stateFlow = MutableStateFlow(
                PlaybackState(lastPlayed = key, phase = Phase.Paused, historyStatus = HistoryStatus.Loaded),
            )
            activeMedia = trackMedia(
                PlaybackMedia(
                    context = app,
                    controls = recordingControls(stateFlow),
                    lookupBook = { id -> book.takeIf { it.id == id } },
                    mainDispatcher = countingMain,
                    artworkDispatcher = activeExecutor.asCoroutineDispatcher(),
                    renderArtwork = { _, _ ->
                        renderEntered.countDown()
                        releaseRender.await(5, TimeUnit.SECONDS)
                        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                    },
                ),
            )
            assertTrue(renderEntered.await(5, TimeUnit.SECONDS), "In-flight render did not start")
            afterClose.set(true)
            val releaseTask = releaser.submit {
                Thread.sleep(50)
                releaseRender.countDown()
            }
            activeMedia.close()
            releaseTask.get(5, TimeUnit.SECONDS)
            activeExecutor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(
                0,
                dispatchesAfterClose.get(),
                "Cancelled in-flight artwork render must not dispatch back onto mainDispatcher during/after close()",
            )
        } finally {
            releaseRender.countDown()
            activeMedia?.close()
            releaser.shutdownNow()
            activeExecutor.shutdownNow()
        }
    }

    @Test fun artworkOutOfMemoryDegradesGracefullyAndAllowsLaterRenderRecovery() {
        val metadata = Metadata.newBuilder()
            .setId("pg-215")
            .setTitle("The Call of the Wild")
            .addAuthors("Jack London")
            .addChapters(Chapter.newBuilder().setId("01").setTitle("Chapter I").setTextLengthUtf16(500))
            .build()
        val book = Book(metadata)
        val key = ChapterKey(book.id, "01")
        val stateFlow = MutableStateFlow(
            PlaybackState(lastPlayed = key, phase = Phase.Paused, historyStatus = HistoryStatus.Loaded),
        )
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        val attempts = AtomicInteger(0)
        val firstAttemptDone = CountDownLatch(1)
        val artworkExecutor = Executors.newSingleThreadExecutor()
        var media: PlaybackMedia? = null
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            uncaught += throwable
            firstAttemptDone.countDown()
        }
        try {
            media = trackMedia(
                PlaybackMedia(
                    context = app,
                    controls = recordingControls(stateFlow),
                    lookupBook = { id -> book.takeIf { it.id == id } },
                    artworkDispatcher = artworkExecutor.asCoroutineDispatcher(),
                    renderArtwork = { _, _ ->
                        if (attempts.incrementAndGet() == 1) {
                            try {
                                throw OutOfMemoryError("simulated low-memory render")
                            } finally {
                                firstAttemptDone.countDown()
                            }
                        }
                        Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
                    },
                ),
            )
            assertTrue(firstAttemptDone.await(5, TimeUnit.SECONDS), "Artwork attempt did not run")
            artworkExecutor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(uncaught.isEmpty(), "Expected OOM during artwork render to degrade gracefully, got $uncaught")
            assertNotNull(shadowOf(notifications).getNotification(PlaybackMedia.ID))
            assertNull(RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))

            // A subsequent sync() should retry cleanly without being stuck on the failed request.
            media.sync()
            awaitCondition("artwork recovered on subsequent render") {
                RecordingMediaSessionShadow.latestMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null
            }
            assertEquals(2, attempts.get())
            assertTrue(uncaught.isEmpty(), "Expected zero uncaught exceptions after recovery, got $uncaught")
        } finally {
            media?.close()
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
            artworkExecutor.shutdownNow()
        }
    }

    private fun recordingControls(
        stateFlow: MutableStateFlow<PlaybackState>,
        onSeekCurrentBy: (Duration) -> Unit = {},
    ): PlaybackControls = object : PlaybackControls {
        override val state: StateFlow<PlaybackState> = stateFlow
        override suspend fun preview(chapter: ChapterKey, offset: Int) = error("Unused")
        override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
        override fun requestPlay(chapter: ChapterKey) = Unit
        override fun pause() = Unit
        override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
        override fun seekBy(chapter: ChapterKey, offset: Duration) = Unit
        override fun seekCurrentBy(offset: Duration) = onSeekCurrentBy(offset)
        override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
        override fun setTextMode(mode: PlaybackTextMode) = Unit
    }
}
