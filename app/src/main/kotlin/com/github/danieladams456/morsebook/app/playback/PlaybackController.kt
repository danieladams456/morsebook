package com.github.danieladams456.morsebook.app.playback

import com.github.danieladams456.morsebook.*

data class ChapterKey(val book: String, val chapter: String)
enum class StartupError { FocusDenied, PlaybackFailed }
enum class Phase { Paused, Starting, Playing }
data class PlaybackState(
    val selected: ChapterKey? = null,
    val phase: Phase = Phase.Paused,
    val lastPlayed: ChapterKey? = null,
    val bookmarks: Map<ChapterKey, Int> = emptyMap(),
    val audibleWord: Int? = null,
    val startupError: StartupError? = null
)

interface AudioDevice {
    fun acquireFocus(): Boolean
    fun abandonFocus()
    fun open(): PcmOutput
}

interface PcmOutput : AutoCloseable {
    val bufferSizeFrames: Int
    fun start()
    fun write(samples: ShortArray, offset: Int, length: Int): Int
    fun playedFrames(): Long
    fun pause()
    fun flush()
}

/** All commands, including head observations, run on the same playback worker. */
class PlaybackController(
    private val text: (ChapterKey) -> String,
    private val device: AudioDevice,
    private val changed: (PlaybackState) -> Unit = {}
) {
    var state = PlaybackState()
        private set(value) { field = value; changed(value) }
    var settings = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ)
    private var generation = 0L
    private var output: PcmOutput? = null
    private var queue: RenderQueue? = null

    fun select(chapter: ChapterKey) {
        if (chapter == state.selected) return
        pause()
        state = state.copy(selected = chapter, audibleWord = null, startupError = null)
    }

    fun play(): Long {
        val chapter = state.selected ?: return generation
        if (output != null) return generation
        state = state.copy(startupError = null)
        if (!device.acquireFocus()) {
            state = state.copy(startupError = StartupError.FocusDenied)
            return generation
        }
        generation++
        try {
            val chapterText = text(chapter)
            val track = device.open()
            output = track
            queue = RenderQueue(chapterText, state.bookmarks[chapter] ?: 0, settings, track.bufferSizeFrames)
            track.start()
            state = state.copy(phase = Phase.Starting)
        } catch (e: java.io.IOException) {
            release(StartupError.PlaybackFailed)
        } catch (e: RuntimeException) {
            release(StartupError.PlaybackFailed)
        }
        return generation
    }

    fun tick(session: Long) {
        if (session != generation) return
        val track = output ?: return
        val rendered = checkNotNull(queue)
        try {
            val head = track.playedFrames()
            observe(head)
            if (rendered.finished(head)) {
                pause()
            } else {
                rendered.feed(track)
            }
        } catch (e: RuntimeException) {
            if (state.phase == Phase.Starting) release(StartupError.PlaybackFailed) else pause()
        }
    }

    private fun observe(head: Long) {
        val chapter = state.selected ?: return
        val word = queue?.wordAt(head) ?: return
        if (state.phase == Phase.Starting) {
            state = state.copy(phase = Phase.Playing, lastPlayed = chapter,
                audibleWord = word, bookmarks = state.bookmarks + (chapter to word))
        } else if (word != state.audibleWord) {
            state = state.copy(audibleWord = word)
        }
    }

    fun pause() {
        val track = output ?: return
        try {
            track.pause()
            observe(track.playedFrames())
        } finally {
            val chapter = state.selected
            val word = state.audibleWord
            if (state.phase == Phase.Playing && chapter != null && word != null) {
                state = state.copy(bookmarks = state.bookmarks + (chapter to word))
            }
            release()
        }
    }

    private fun release(error: StartupError? = null) {
        generation++
        val track = output
        output = null
        queue = null
        try {
            track?.flush()
        } finally {
            try { track?.close() } finally {
                device.abandonFocus()
                state = state.copy(phase = Phase.Paused, startupError = error)
            }
        }
    }
}

private class RenderQueue(text: String, offset: Int, private val settings: SynthesisOptions, bufferSizeFrames: Int) {
    private val stream = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, offset))
    private data class Start(val frame: Long, val word: Int)
    private val starts = ArrayDeque<Start>()
    private val samples = ShortArray(bufferSizeFrames)
    private var writeOffset = samples.size
    private var rendered = 0L
    private var eof = false
    private var audible: Int? = null

    fun feed(output: PcmOutput) {
        if (writeOffset == samples.size) {
            if (eof) return
            val read = stream.read(settings, samples)
            eof = read.framesWritten < samples.size
            if (read.framesWritten == 0) return
            for (word in read.wordPositions) {
                starts += Start(rendered + word.frameOffset, word.sourceStart)
            }
            rendered += read.framesWritten
            if (eof) samples.fill(0, fromIndex = read.framesWritten)
            writeOffset = 0
        }
        val remaining = samples.size - writeOffset
        val written = output.write(samples, writeOffset, remaining)
        check(written in 0..remaining) { "Audio output rejected PCM ($written)" }
        writeOffset += written
    }

    fun wordAt(head: Long): Int? {
        while (starts.isNotEmpty() && starts.first().frame < head) audible = starts.removeFirst().word
        return audible
    }

    fun finished(head: Long) = eof && head >= rendered
}
