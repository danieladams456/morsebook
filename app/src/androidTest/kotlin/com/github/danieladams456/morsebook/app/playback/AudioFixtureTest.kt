package com.github.danieladams456.morsebook.app.playback

import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.danieladams456.morsebook.*
import com.github.danieladams456.morsebook.app.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class AudioFixtureTest {
    @Test fun settingsEditKeepsAnAcceptedWordAndItsGapInTheAndroidCapture() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val accepted = mutableListOf<Short>()
            val audio = AndroidAudio(context, {}) { samples, offset, count ->
                accepted.addAll(samples.slice(offset until offset + count))
            }
            val device = object : AudioDevice by audio {
                override fun open(): PcmOutput {
                    val track = audio.open()
                    return object : PcmOutput by track {
                        override fun write(samples: ShortArray, offset: Int, length: Int): Int =
                            track.write(samples, offset, if (accepted.isEmpty()) minOf(length, 256) else length)
                    }
                }
            }
            val player = PlaybackController({ "AE T" }, device)
            player.restore(PlaybackState(selected = ChapterKey("fixture", "mixed"), settings = SynthesisOptions(20, 600)))
            val session = player.play()
            try {
                player.tick(session)
                assertEquals(256, accepted.size)
                player.changeSettings(SynthesisOptions(25, 700))
                val deadline = SystemClock.elapsedRealtime() + 10000
                while (player.state.phase != Phase.Paused && SystemClock.elapsedRealtime() < deadline) {
                    player.tick(session)
                    SystemClock.sleep(10)
                }
                assertEquals(Phase.Paused, player.state.phase)
                assertEquals(setOf(ChapterKey("fixture", "mixed")), player.state.readChapters)
                writeCapture(captureFile(context, "ae-t-mixed.pcm"), accepted)
            } finally { player.pause() }
        }
    }

    @Test fun finalWordResumesOnAFreshAndroidTrack() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val key = ChapterKey("fixture", "ae-t")
            val audio = AndroidAudio(context, {})
            val peakHeads = mutableListOf<Long>()
            val device = object : AudioDevice by audio {
                override fun open(): PcmOutput {
                    val track = audio.open()
                    val index = peakHeads.size
                    peakHeads += 0L
                    return object : PcmOutput by track {
                        override fun playedFrames() = track.playedFrames().also {
                            peakHeads[index] = maxOf(peakHeads[index], it)
                        }
                    }
                }
            }
            val player = PlaybackController({ "AE T" }, device)
            player.restore(PlaybackState(selected = key, bookmarks = mapOf(key to 3),
                settings = SynthesisOptions(20, 600)))
            repeat(2) {
                val session = player.play()
                try {
                    assertEquals(Phase.Starting, player.state.phase)
                    val deadline = SystemClock.elapsedRealtime() + 10000
                    while (player.state.phase != Phase.Paused && SystemClock.elapsedRealtime() < deadline) {
                        player.tick(session)
                        SystemClock.sleep(10)
                    }
                    assertEquals(Phase.Paused, player.state.phase)
                    assertTrue(key in player.state.readChapters)
                    assertNull(player.state.bookmarks[key])
                } finally { player.pause() }
            }
            assertEquals(2, peakHeads.size)
            assertTrue("resumed track must play the final word", peakHeads[0] >= 8640L)
            assertTrue("replay must play the whole chapter", peakHeads[1] >= 54720L)
        }
    }

    @Test fun acceptedFixtureReachesAnAdvancingAndroidTrack() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val heads = mutableListOf<Long>()
            val contentFrames = 54720L
            var bufferFrames = 0
            val capture = captureFile(context, "ae-t.pcm")
            capture.outputStream().buffered().use { pcm ->
                val audio = AndroidAudio(context, {}) { samples, offset, count ->
                    for (i in offset until offset + count) {
                        val sample = samples[i].toInt()
                        pcm.write(sample and 255)
                        pcm.write(sample shr 8 and 255)
                    }
                }
                val device = object : AudioDevice by audio {
                    override fun open(): PcmOutput {
                        val track = audio.open()
                        bufferFrames = track.bufferSizeFrames
                        return object : PcmOutput by track {
                            override fun playedFrames() = track.playedFrames().also { heads += it }
                        }
                    }
                }
                val player = PlaybackController({ "AE T" }, device)
                player.changeSettings(SynthesisOptions(20, 600))
                player.select(ChapterKey("fixture", "ae-t"))
                val session = player.play()
                try {
                    val deadline = SystemClock.elapsedRealtime() + 10000
                    while (player.state.phase != Phase.Paused && SystemClock.elapsedRealtime() < deadline) {
                        player.tick(session)
                        SystemClock.sleep(10)
                    }
                    assertEquals(Phase.Paused, player.state.phase)
                    assertTrue("real playback head must advance twice", heads.filter { it > 0 }.distinct().size >= 2)
                    assertTrue(heads.max() >= contentFrames)
                } finally { player.pause() }
            }
            val paddedFrames = (contentFrames + bufferFrames - 1) / bufferFrames * bufferFrames
            assertTrue(capture.length() in contentFrames * 2..paddedFrames * 2)
            capture.inputStream().use { input ->
                assertEquals(contentFrames * 2, input.skip(contentFrames * 2))
                assertTrue(input.readBytes().all { it == 0.toByte() })
            }
        }
    }

    @Test fun playingSeekFlushesTheAndroidTrackAndPlaysTheSelectedWord() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val chapter = ChapterKey("fixture", "seek")
            val text = "T AE T"
            var opened = 0
            val accepted = mutableListOf<Short>()
            val audio = AndroidAudio(context, {}) { samples, offset, count ->
                accepted.addAll(samples.slice(offset until offset + count))
            }
            val device = object : AudioDevice by audio {
                override fun open(): PcmOutput = audio.open().also { opened++ }
            }
            val player = PlaybackController({ text }, device)
            player.select(chapter)
            val old = player.play()
            try {
                val deadline = SystemClock.elapsedRealtime() + 10000
                while (player.state.phase == Phase.Starting && SystemClock.elapsedRealtime() < deadline) {
                    player.tick(old)
                    SystemClock.sleep(10)
                }
                assertEquals(Phase.Playing, player.state.phase)
                val latest = SynthesisOptions(25, 700)
                player.changeSettings(latest)
                val seek = player.seek(chapter, 5)
                assertEquals(5, player.state.bookmarks[chapter])
                accepted.clear()
                while (player.state.phase != Phase.Paused && SystemClock.elapsedRealtime() < deadline) {
                    player.tick(seek)
                    SystemClock.sleep(10)
                }
                assertEquals(Phase.Paused, player.state.phase)
                assertTrue(chapter in player.state.readChapters)
                assertEquals(1, opened)
                val expected = ShortArray(100000)
                val read = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, 5))
                    .read(latest, expected)
                assertEquals(expected.take(read.framesWritten), accepted.take(read.framesWritten))
                assertTrue(accepted.drop(read.framesWritten).all { it == 0.toShort() })
                writeCapture(captureFile(context, "ae-t-seek.pcm"), accepted)
            } finally { player.pause() }
        }
    }

    private fun captureFile(context: Context, name: String): File {
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        return File(directory ?: context.cacheDir.path, name)
    }

    private fun writeCapture(file: File, samples: List<Short>) {
        val pcm = ByteBuffer.allocate(samples.size * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { pcm.putShort(it) }
        file.writeBytes(pcm.array())
    }
}
