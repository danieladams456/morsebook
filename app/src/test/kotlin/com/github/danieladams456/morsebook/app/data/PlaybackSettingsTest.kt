package com.github.danieladams456.morsebook.app.data

import android.content.Context
import com.github.danieladams456.morsebook.app.TestApplication
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.github.danieladams456.morsebook.DEFAULT_TONE_HZ
import com.github.danieladams456.morsebook.DEFAULT_WPM
import com.github.danieladams456.morsebook.DEFAULT_SAMPLE_RATE_HZ
import com.github.danieladams456.morsebook.MorsePcmStream
import com.github.danieladams456.morsebook.StreamOptions
import com.github.danieladams456.morsebook.SynthesisOptions
import com.github.danieladams456.morsebook.app.playback.*
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackSettingsTest {
    private val defaultSynthesis = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ)
    private val defaults = PlaybackPreferences(defaultSynthesis, DEFAULT_TEXT_MODE)
    private val Context.testStore by playbackSettingsStore()

    @Test fun outOfRangeValuesDefaultIndependently() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = PlaybackSettings(context.testStore)
        suspend fun load(speed: Int, tone: Int, mode: String = "completed_words"): PlaybackPreferences {
            context.testStore.edit {
                it[intPreferencesKey("wpm")] = speed
                it[intPreferencesKey("tone_hz")] = tone
                it[stringPreferencesKey("text_mode")] = mode
            }
            return settings.load()
        }
        assertEquals(PlaybackPreferences(SynthesisOptions(DEFAULT_WPM, 300), PlaybackTextMode.CompletedWords), load(4, 300))
        assertEquals(PlaybackPreferences(SynthesisOptions(DEFAULT_WPM, 1200), PlaybackTextMode.CompletedWords), load(101, 1200))
        assertEquals(PlaybackPreferences(SynthesisOptions(5, DEFAULT_TONE_HZ), PlaybackTextMode.CompletedWords), load(5, 299))
        assertEquals(PlaybackPreferences(SynthesisOptions(100, DEFAULT_TONE_HZ), PlaybackTextMode.CompletedWords), load(100, 1201))
    }

    @Test fun textModeRoundTripsForAllEntries() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = PlaybackSettings(context.testStore)
        val synthesis = SynthesisOptions(32, 680)
        for (mode in PlaybackTextMode.entries) {
            val expected = PlaybackPreferences(synthesis, mode)
            settings.save(expected)
            assertEquals(expected, settings.load())
        }
    }

    @Test fun missingInvalidAndWrongTypedFieldsFallBackIndependently() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = PlaybackSettings(context.testStore)

        // Missing text_mode keeps valid speed and tone.
        context.testStore.edit {
            it.clear()
            it[intPreferencesKey("wpm")] = 27
            it[intPreferencesKey("tone_hz")] = 750
        }
        assertEquals(PlaybackPreferences(SynthesisOptions(27, 750), DEFAULT_TEXT_MODE), settings.load())

        // Blank and unknown text_mode strings default cleanly while keeping valid speed and tone.
        for (invalid in listOf("", "unknown_mode", "Hidden")) {
            context.testStore.edit { it[stringPreferencesKey("text_mode")] = invalid }
            assertEquals(PlaybackPreferences(SynthesisOptions(27, 750), DEFAULT_TEXT_MODE), settings.load())
        }

        // Wrong-typed text_mode falls back without discarding valid speed and tone, and saving heals it.
        context.testStore.edit {
            it.clear()
            it[intPreferencesKey("wpm")] = 27
            it[intPreferencesKey("tone_hz")] = 750
            it[intPreferencesKey("text_mode")] = 99
        }
        assertEquals(PlaybackPreferences(SynthesisOptions(27, 750), DEFAULT_TEXT_MODE), settings.load())
        val healed = PlaybackPreferences(SynthesisOptions(27, 750), PlaybackTextMode.Hidden)
        settings.save(healed)
        assertEquals(healed, settings.load())

        // Wrong-typed speed or tone falls back independently while preserving valid text_mode.
        context.testStore.edit {
            it.clear()
            it[stringPreferencesKey("wpm")] = "fast"
            it[intPreferencesKey("tone_hz")] = 620
            it[stringPreferencesKey("text_mode")] = "hidden"
        }
        assertEquals(PlaybackPreferences(SynthesisOptions(DEFAULT_WPM, 620), PlaybackTextMode.Hidden), settings.load())

        context.testStore.edit {
            it.clear()
            it[intPreferencesKey("wpm")] = 28
            it[stringPreferencesKey("tone_hz")] = "high"
            it[stringPreferencesKey("text_mode")] = "completed_words"
        }
        assertEquals(PlaybackPreferences(SynthesisOptions(28, DEFAULT_TONE_HZ), PlaybackTextMode.CompletedWords), settings.load())
    }

    @Test fun corruptPreferencesRecoverAndAcceptTheNextEdit() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.preferencesDataStoreFile("playback")
        file.parentFile!!.mkdirs()
        file.writeBytes(byteArrayOf(0x80.toByte()))

        val settings = PlaybackSettings(context.testStore)
        assertEquals(defaults, settings.load())
        val edited = PlaybackPreferences(SynthesisOptions(27, 750), PlaybackTextMode.Hidden)
        settings.save(edited)
        assertEquals(edited, settings.load())
    }

    @Test fun failedReadReturnsCoreDefaults() = runBlocking {
        val store = object : DataStore<Preferences> {
            override val data = flow<Preferences> { throw IOException("unavailable") }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                error("A read failure should not overwrite preferences")
        }
        assertEquals(defaults, PlaybackSettings(store).load())
    }

    @Test fun unavailableSettingsDirectoryKeepsLibraryUsableAndReportsUnsavedEdit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = context.preferencesDataStoreFile("playback").parentFile!!
        directory.writeText("blocks the settings directory")
        val worker = Executors.newSingleThreadScheduledExecutor()
        try {
            val runtime = PlaybackRuntime(context, worker, PlaybackSettings(context.testStore))
            runBlocking { runtime.ready.await() }
            worker.submit {}.get(10, TimeUnit.SECONDS)
            assertEquals(HistoryStatus.Loaded, runtime.state.value.historyStatus)
            assertEquals(DEFAULT_TEXT_MODE, runtime.state.value.textMode)
            runtime.setTextMode(PlaybackTextMode.Hidden)
            worker.submit {}.get(10, TimeUnit.SECONDS)
            assertEquals(PlaybackTextMode.Hidden, runtime.state.value.textMode)
            await {
                shadowOf(Looper.getMainLooper()).idle()
                ShadowToast.shownToastCount() == 1
            }
            assertEquals("Settings couldn’t be saved", ShadowToast.getTextOfLatestToast())

            runtime.adjustSettings(wpmDelta = 1)
            worker.submit {}.get(10, TimeUnit.SECONDS)
            assertEquals(DEFAULT_WPM + 1, runtime.state.value.settings.wpm)
            await {
                shadowOf(Looper.getMainLooper()).idle()
                ShadowToast.shownToastCount() == 2
            }
            assertEquals("Settings couldn’t be saved", ShadowToast.getTextOfLatestToast())
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun startupRestoresTextModeAndIgnoresNoOpTextModeWrites() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val writes = AtomicInteger()
        val stored = PlaybackPreferences(SynthesisOptions(31, 640), PlaybackTextMode.CompletedWords)
        val settings = PlaybackSettings(context.testStore)
        runBlocking { settings.save(stored) }
        val counted = object : DataStore<Preferences> by context.testStore {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                writes.incrementAndGet()
                return context.testStore.updateData(transform)
            }
        }
        val worker = Executors.newSingleThreadScheduledExecutor()
        try {
            val runtime = PlaybackRuntime(context, worker, PlaybackSettings(counted))
            runBlocking { runtime.ready.await() }
            worker.submit {}.get(10, TimeUnit.SECONDS)
            assertEquals(stored.synthesis, runtime.state.value.settings)
            assertEquals(PlaybackTextMode.CompletedWords, runtime.state.value.textMode)

            runtime.setTextMode(PlaybackTextMode.CompletedWords)
            worker.submit {}.get(10, TimeUnit.SECONDS)
            assertEquals(0, writes.get())

            runtime.setTextMode(PlaybackTextMode.Hidden)
            await { runBlocking { settings.load().textMode == PlaybackTextMode.Hidden } }
            assertEquals(1, writes.get())
            assertEquals(stored.copy(textMode = PlaybackTextMode.Hidden), runBlocking { settings.load() })
        } finally {
            worker.shutdownNow()
        }
    }

    @Config(application = TestApplication::class)
    @Test fun delayedSavesConflateWhilePausedAndWhileTheFinalWordCompletes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val catalog = (context.applicationContext as MorseApplication).library
        val book = catalog.books.value.single { it.id == "pg-215" }
        val chapter = ChapterKey(book.id, book.chapters.first().id)
        val successor = ChapterKey(book.id, book.chapters[1].id)
        val source = catalog.loadChapterText(chapter.book, chapter.chapter)
        val starts = LinkedBlockingQueue<Int>()
        val commits = LinkedBlockingQueue<Int>()
        val releases = Channel<Unit>(Channel.UNLIMITED)
        val writes = AtomicInteger()
        val settings = PlaybackSettings(context.testStore)
        val delayed = object : DataStore<Preferences> by context.testStore {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                val write = writes.incrementAndGet()
                starts.add(write)
                releases.receive()
                return context.testStore.updateData(transform).also { commits.add(write) }
            }
        }
        val tracks = mutableListOf<TestTrack>()
        val audio = object : AudioDevice {
            override fun acquireFocus() = true
            override fun abandonFocus() = Unit
            override fun open() = TestTrack().also { tracks += it }
        }
        val worker = Executors.newSingleThreadScheduledExecutor()
        val runtime = PlaybackRuntime(context, worker, PlaybackSettings(delayed), audio)
        val owner = PlaybackService()
        fun drain() { worker.submit {}.get(10, TimeUnit.SECONDS) }
        fun started(write: Int) { assertEquals(write, starts.poll(10, TimeUnit.SECONDS)) }
        fun commit(write: Int, expected: PlaybackPreferences) {
            releases.trySend(Unit)
            assertEquals(write, commits.poll(10, TimeUnit.SECONDS))
            assertEquals(expected, runBlocking { settings.load() })
        }
        try {
            runBlocking { runtime.ready.await() }
            runtime.select(chapter)
            runtime.adjustSettings(wpmDelta = 1)
            started(1)
            runtime.setTextMode(PlaybackTextMode.CompletedWords)
            runtime.adjustSettings(toneDelta = 40)
            runtime.adjustSettings(wpmDelta = 2)
            runtime.setTextMode(PlaybackTextMode.Hidden)
            runtime.adjustSettings(toneDelta = 60)
            drain()
            val pausedPair = SynthesisOptions(DEFAULT_WPM + 3, DEFAULT_TONE_HZ + 100)
            val pausedPrefs = PlaybackPreferences(pausedPair, PlaybackTextMode.Hidden)
            assertEquals(pausedPair, runtime.state.value.settings)
            assertEquals(PlaybackTextMode.Hidden, runtime.state.value.textMode)
            assertEquals(Phase.Paused, runtime.state.value.phase)
            assertEquals(0, tracks.size)
            commit(1, PlaybackPreferences(defaultSynthesis.copy(wpm = DEFAULT_WPM + 1), DEFAULT_TEXT_MODE))
            started(2)
            commit(2, pausedPrefs)

            runtime.seek(chapter, source.length)
            runtime.start(runtime.nextRequest(), chapter, owner) {}
            drain()
            val lastWord = runtime.state.value.bookmarks.getValue(chapter)
            val track = tracks.single()
            val finalWordFrames = MorsePcmStream.open(StreamOptions(source, DEFAULT_SAMPLE_RATE_HZ, lastWord))
                .read(pausedPair, ShortArray(100000)).framesWritten
            await { track.submitted.get() > 0 }
            track.head.set(1)
            await { runtime.state.value.phase == Phase.Playing }

            runtime.adjustSettings(toneDelta = 30)
            started(3)
            val submitted = track.submitted.get()
            runtime.adjustSettings(wpmDelta = 2)
            runtime.setTextMode(PlaybackTextMode.FullText)
            runtime.adjustSettings(toneDelta = 50)
            runtime.setTextMode(PlaybackTextMode.CompletedWords)
            runtime.adjustSettings(wpmDelta = 1)
            drain()
            val finalPair = pausedPair.copy(wpm = pausedPair.wpm + 3, toneHz = pausedPair.toneHz + 80)
            val finalPrefs = PlaybackPreferences(finalPair, PlaybackTextMode.CompletedWords)
            assertEquals(finalPair, runtime.state.value.settings)
            assertEquals(PlaybackTextMode.CompletedWords, runtime.state.value.textMode)
            assertEquals(lastWord, runtime.state.value.bookmarks[chapter])
            assertEquals(chapter, runtime.state.value.lastPlayed)
            track.acceptThrough.set(Int.MAX_VALUE)
            await { track.submitted.get() > submitted && track.submitted.get() >= finalWordFrames }
            track.head.set(finalWordFrames.toLong())
            await { runtime.state.value.selected == successor }
            drain()
            assertEquals(setOf(chapter), runtime.state.value.readChapters)
            assertEquals(2, tracks.size)
            assertEquals(chapter, runtime.state.value.lastPlayed)
            assertEquals(PlaybackTextMode.CompletedWords, runtime.state.value.textMode)

            runtime.pause()
            runtime.destroyed(owner)
            drain()
            assertEquals(Phase.Paused, runtime.state.value.phase)
            commit(3, PlaybackPreferences(pausedPair.copy(toneHz = pausedPair.toneHz + 30), PlaybackTextMode.Hidden))
            started(4)
            commit(4, finalPrefs)
            assertEquals(4, writes.get())
            assertEquals(2, tracks.size)
        } finally {
            releases.cancel()
            runtime.destroyed(owner)
            drain()
            worker.shutdownNow()
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out waiting for playback or settings" }
            Thread.sleep(10)
        }
    }

    private class TestTrack : PcmOutput {
        override val bufferSizeFrames = 24000
        val submitted = AtomicInteger()
        val head = AtomicLong()
        val acceptThrough = AtomicInteger(997)
        override fun start() = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun close() = Unit
        override fun playedFrames() = head.get()
        override fun write(samples: ShortArray, offset: Int, length: Int): Int =
            minOf(length, 997, acceptThrough.get() - submitted.get()).also { submitted.addAndGet(it) }
    }
}
