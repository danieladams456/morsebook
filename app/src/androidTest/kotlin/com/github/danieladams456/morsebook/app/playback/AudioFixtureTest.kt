package com.github.danieladams456.morsebook.app.playback

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.danieladams456.morsebook.SynthesisOptions
import com.github.danieladams456.morsebook.app.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AudioFixtureTest {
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
            player.settings = SynthesisOptions(20, 600)
            player.select(key)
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
                    assertEquals(3, player.state.bookmarks[key])
                } finally { player.pause() }
            }
            assertEquals(2, peakHeads.size)
            assertTrue("resumed track must play the final word", peakHeads[1] >= 8640L)
        }
    }

    @Test fun acceptedFixtureReachesAnAdvancingAndroidTrack() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val heads = mutableListOf<Long>()
            val contentFrames = 54720L
            var bufferFrames = 0
            val capture = File(context.cacheDir, "ae-t.pcm")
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
                player.settings = SynthesisOptions(20, 600)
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
}
