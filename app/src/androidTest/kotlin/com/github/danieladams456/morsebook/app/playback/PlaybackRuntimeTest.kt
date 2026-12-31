package com.github.danieladams456.morsebook.app.playback

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.danieladams456.morsebook.app.MainActivity
import com.github.danieladams456.morsebook.app.data.PlaybackPreferences
import com.github.danieladams456.morsebook.app.data.PlaybackSettings
import com.github.danieladams456.morsebook.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackRuntimeTest {
    @Test fun chapterSwitchKeepsAudibleBookmarkWhileSettingsWriteIsHeld() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val catalog = (context.applicationContext as MorseApplication).library
        val a = ChapterKey("pg-215", "02")
        val b = ChapterKey(a.book, "04")
        val entered = CountDownLatch(1)
        val releaseWrite = CompletableDeferred<Unit>()
        val saved = CountDownLatch(2)
        val store = object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                entered.countDown()
                releaseWrite.await()
                return transform(data.value).also {
                    data.value = it
                    saved.countDown()
                }
            }
        }
        var ticket = -1L
        val capture = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName? {
                ticket = service.getLongExtra("request", -1)
                return service.component
            }
        }
        lateinit var scheduledTick: Runnable
        val worker = object : ScheduledThreadPoolExecutor(1) {
            override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit)
                : java.util.concurrent.ScheduledFuture<*> {
                scheduledTick = command
                return super.scheduleWithFixedDelay(command, 1, 1, TimeUnit.DAYS)
            }
        }
        val bufferFrames = 240000
        val accepted = mutableListOf<Short>()
        var head = 0L
        var opened = 0
        val audio = object : AudioDevice {
            override fun acquireFocus() = true
            override fun abandonFocus() = Unit
            override fun open(): PcmOutput {
                opened++
                accepted.clear()
                head = 0
                return object : PcmOutput {
                    override val bufferSizeFrames = bufferFrames
                    override fun start() = Unit
                    override fun pause() = Unit
                    override fun flush() = Unit
                    override fun close() = Unit
                    override fun playedFrames() = head
                    override fun write(samples: ShortArray, offset: Int, length: Int): Int {
                        accepted.addAll(samples.slice(offset until offset + length))
                        return length
                    }
                }
            }
        }
        val settings = PlaybackSettings(store)
        val runtime = PlaybackRuntime(capture, worker, settings, audio)
        kotlinx.coroutines.runBlocking { runtime.ready.await() }
        val owner = PlaybackService()
        fun drain() { worker.submit {}.get(5, TimeUnit.SECONDS) }
        fun play(chapter: ChapterKey) {
            runtime.requestPlay(chapter)
            runtime.start(ticket, chapter, owner) {}
            drain()
        }
        fun tick(frame: Long) {
            val tick = scheduledTick
            worker.submit { head = frame; tick.run() }.get(5, TimeUnit.SECONDS)
        }
        try {
            runtime.setRead(a, false)
            runtime.setRead(b, false)
            play(a)
            tick(0)
            tick(1)
            val initial = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ)
            val second = MorsePcmStream.open(StreamOptions(catalog.loadChapterText(a.book, a.chapter),
                DEFAULT_SAMPLE_RATE_HZ)).read(initial, ShortArray(bufferFrames)).wordPositions[1]
            runtime.adjustSettings(wpmDelta = 1)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            runtime.adjustSettings(toneDelta = 10)
            worker.submit { head = second.frameOffset.toLong() + 1 }.get(5, TimeUnit.SECONDS)
            runtime.pause()
            drain()
            val paused = runtime.state.value
            assertEquals(second.sourceStart, paused.bookmarks[a])
            assertEquals(a, paused.lastPlayed)
            assertNull(paused.activeChapter)
            assertEquals(Phase.Paused, paused.phase)
            tick(bufferFrames.toLong())
            releaseWrite.complete(Unit)
            assertTrue(saved.await(5, TimeUnit.SECONDS))
            drain()
            assertSame(paused, runtime.state.value)
            assertEquals(1, opened)

            val final = SynthesisOptions(DEFAULT_WPM + 1, DEFAULT_TONE_HZ + 10)
            assertEquals(PlaybackPreferences(final, DEFAULT_TEXT_MODE),
                kotlinx.coroutines.runBlocking { settings.load() })
            play(b)
            tick(0)
            assertEquals(a, runtime.state.value.lastPlayed)
            val expected = ShortArray(bufferFrames)
            MorsePcmStream.open(StreamOptions(catalog.loadChapterText(b.book, b.chapter), DEFAULT_SAMPLE_RATE_HZ))
                .read(final, expected)
            assertEquals(expected.toList(), accepted)
            tick(1)
            assertEquals(b, runtime.state.value.lastPlayed)
        } finally {
            releaseWrite.complete(Unit)
            runtime.destroyed(owner)
            drain()
            worker.shutdownNow()
        }
    }

    @Test fun restoredPlayStaleCommandsAndServiceOwnership() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val book = (context.applicationContext as MorseApplication).library.books.value.single { it.id == "pg-215" }
            val chapter = ChapterKey(book.id, book.chapters.first().id)
            var ticket = -1L
            val capture = object : ContextWrapper(context) {
                override fun startForegroundService(service: Intent): ComponentName? {
                    ticket = service.getLongExtra("request", -1)
                    return service.component
                }
            }
            val worker = Executors.newSingleThreadScheduledExecutor()
            val runtime = PlaybackRuntime(capture, worker)
            kotlinx.coroutines.runBlocking { runtime.ready.await() }
            val old = PlaybackService()
            val current = PlaybackService()
            fun drain() { worker.submit {}.get(5, TimeUnit.SECONDS) }
            var stops = 0
            try {
                runtime.requestPlay(chapter)
                runtime.pause()
                runtime.start(ticket, chapter, old) { stops++ }
                drain()
                assertEquals(1, stops)
                assertEquals(Phase.Paused, runtime.state.value.phase)

                val missing = ChapterKey(book.id, "missing")
                runtime.requestPlay(missing)
                runtime.start(ticket, missing, old) { stops++ }
                drain()
                assertEquals(2, stops)
                assertEquals(StartupError.PlaybackFailed, runtime.state.value.startupErrorFor(missing))

                runtime.requestPlay(chapter)
                runtime.start(ticket, chapter, old) { stops++ }
                drain()
                assertEquals(chapter, runtime.state.value.activeChapter)
                assertNotEquals(Phase.Paused, runtime.state.value.phase)
                runtime.requestPlay(chapter)
                runtime.start(ticket, chapter, current) { stops++ }
                runtime.destroyed(old)
                drain()
                assertNotEquals(Phase.Paused, runtime.state.value.phase)
                assertNull(runtime.state.value.startupError)
                val latestStop = CountDownLatch(1)
                runtime.requestPlay(chapter)
                val staleTicket = ticket
                runtime.nextRequest(chapter.book) // Invalidate the new start while current still owns playback.
                runtime.start(staleTicket, chapter, current) { latestStop.countDown() }
                drain()
                assertEquals(1L, latestStop.count)
                assertNotEquals(Phase.Paused, runtime.state.value.phase)
                runtime.pause()
                assertTrue(latestStop.await(5, TimeUnit.SECONDS))
                drain()
                assertEquals(2, stops)
                assertEquals(Phase.Paused, runtime.state.value.phase)

                runtime.requestPlay(chapter)
                runtime.setRead(chapter, true)
                val canceledByEdit = CountDownLatch(1)
                runtime.start(ticket, chapter, current) { canceledByEdit.countDown() }
                drain()
                assertEquals(0L, canceledByEdit.count)
                assertEquals(Phase.Paused, runtime.state.value.phase)
                assertTrue(chapter in runtime.state.value.readChapters)

                val other = ChapterKey(book.id, book.chapters[1].id)
                runtime.requestPlay(chapter)
                runtime.setRead(other, true)
                runtime.start(ticket, chapter, current) { stops++ }
                drain()
                assertNotEquals(Phase.Paused, runtime.state.value.phase)
                assertTrue(other in runtime.state.value.readChapters)
                runtime.setRead(other, false)
                runtime.destroyed(current)
                drain()
                assertEquals(Phase.Paused, runtime.state.value.phase)
            } finally {
                runtime.destroyed(old)
                runtime.destroyed(current)
                drain()
                worker.shutdownNow()
            }
        }
    }
}
