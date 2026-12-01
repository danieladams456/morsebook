package com.github.danieladams456.morsebook.app.playback

import com.github.danieladams456.morsebook.*
import com.github.danieladams456.morsebook.app.data.Book

data class ChapterKey(val book: String, val chapter: String)
data class WordRange(val start: Int, val endExclusive: Int)
private fun WordPosition.range() = WordRange(sourceStart, sourceEndExclusive)

data class ChapterPassage(val chapter: ChapterKey, val text: String, val word: WordRange?)

internal fun previewPassage(chapter: ChapterKey, text: String, offset: Int, settings: SynthesisOptions): ChapterPassage {
    val stream = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, offset))
    val word = stream.read(settings, ShortArray(1)).wordPositions.firstOrNull()
    return ChapterPassage(chapter, text, word?.range())
}

enum class StartupError { FocusDenied, PlaybackFailed, CompletionSaveFailed }
enum class HistoryStatus { Loading, Loaded, Unavailable }
enum class Phase { Paused, Starting, Playing }
data class PlaybackState(
    val selected: ChapterKey? = null,
    val phase: Phase = Phase.Paused,
    val lastPlayed: ChapterKey? = null,
    val bookmarks: Map<ChapterKey, Int> = emptyMap(),
    val passage: ChapterPassage? = null,
    val startupError: StartupError? = null,
    val readChapters: Set<ChapterKey> = emptySet(),
    val historyStatus: HistoryStatus = HistoryStatus.Loaded,
    val settings: SynthesisOptions = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ)
) {
    val audibleWord: Int? get() = passage?.word?.start
}

fun PlaybackState.progress(chapter: ChapterKey, length: Int): Float? {
    val saved = bookmarks[chapter] ?: return null
    val offset = if (selected == chapter && phase == Phase.Playing) audibleWord ?: saved else saved
    return offset.toFloat() / length
}

internal fun PlaybackState.successor(book: Book?): ChapterKey? {
    val current = selected ?: return null
    if (book == null || book.id != current.book) return null
    val index = book.chapters.indexOfFirst { it.id == current.chapter }
    if (index < 0) return null
    for (i in index + 1 until book.chapters.size) {
        val candidate = ChapterKey(book.id, book.chapters[i].id)
        if (candidate !in readChapters) return candidate
    }
    return null
}

interface ReadingWriter {
    fun setRead(chapter: ChapterKey, read: Boolean)
    fun started(chapter: ChapterKey, offset: Int)
    fun checkpoint(chapter: ChapterKey, offset: Int)
}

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
    private val reading: ReadingWriter? = null,
    private val lookupBook: (String) -> Book? = { null },
    private val onCommit: (String, Long, Long, Int) -> Unit = { _, _, _, _ -> },
    private val changed: (PlaybackState) -> Unit = {}
) {
    var state = PlaybackState()
        private set(value) { field = value; changed(value) }
    private var generation = 0L
    private var lastSaveHead = 0L
    private var output: PcmOutput? = null
    private var queue: RenderQueue? = null

    fun restore(history: PlaybackState) {
        check(output == null)
        state = history
    }

    fun select(chapter: ChapterKey) {
        if (chapter == state.selected) return
        pause()
        state = state.copy(selected = chapter, passage = null, startupError = null)
    }

    private fun successor() = state.successor(state.selected?.book?.let(lookupBook))

    fun next(source: ChapterKey): Long {
        if (state.selected != source) return generation
        val destination = successor() ?: return generation
        val resume = state.phase != Phase.Paused
        select(destination)
        return if (resume) play() else generation
    }

    fun setRead(chapter: ChapterKey, read: Boolean) {
        val selected = chapter == state.selected
        if (selected) pause()
        updateRead(chapter, read)
    }

    private fun updateRead(chapter: ChapterKey, read: Boolean) {
        reading?.setRead(chapter, read)
        state = state.copy(
            bookmarks = state.bookmarks - chapter,
            readChapters = if (read) state.readChapters + chapter else state.readChapters - chapter,
            passage = if (state.selected == chapter) null else state.passage
        )
    }

    fun play(): Long {
        val chapter = state.selected ?: return generation
        if (state.phase != Phase.Paused) return generation
        generation++
        open(chapter)
        return generation
    }

    private class ChapterStream(val source: String, offset: Int) {
        val pcm = DefaultMorsePcmStream(StreamOptions(source, DEFAULT_SAMPLE_RATE_HZ, offset))
    }

    private fun createStream(chapter: ChapterKey, offset: Int): ChapterStream {
        val source = state.passage?.takeIf { it.chapter == chapter }?.text ?: text(chapter)
        return ChapterStream(source, offset)
    }

    private fun open(chapter: ChapterKey, prepared: ChapterStream? = null) {
        state = state.copy(startupError = null)
        if (!device.acquireFocus()) {
            state = state.copy(phase = Phase.Paused, startupError = StartupError.FocusDenied)
            return
        }
        try {
            val stream = prepared ?: createStream(chapter, state.bookmarks[chapter] ?: 0)
            val track = device.open()
            output = track
            queue = RenderQueue(stream.source, stream.pcm, state.settings, track.bufferSizeFrames)
            track.start()
            state = state.copy(phase = Phase.Starting)
        } catch (e: java.io.IOException) {
            release(StartupError.PlaybackFailed)
        } catch (e: RuntimeException) {
            release(StartupError.PlaybackFailed)
        }
    }

    fun restart(): Long {
        val chapter = state.selected ?: return generation
        val resume = state.phase != Phase.Paused
        if (!resume && chapter !in state.bookmarks) return generation
        try {
            stopOutput(saveAudibleWord = false)
            val stream = createStream(chapter, 0)
            val first = stream.pcm.startingWordOffset
            val bookmarks = if (first != null && chapter in state.bookmarks) {
                reading?.checkpoint(chapter, first)
                state.bookmarks + (chapter to first)
            } else state.bookmarks
            state = state.copy(bookmarks = bookmarks, passage = null, startupError = null)
            if (resume) open(chapter, stream)
        } catch (e: java.io.IOException) {
            state = state.copy(startupError = StartupError.PlaybackFailed)
        } catch (e: RuntimeException) {
            state = state.copy(startupError = StartupError.PlaybackFailed)
        }
        return generation
    }

    fun changeSettings(settings: SynthesisOptions): Long {
        if (state.settings == settings) return generation
        val resume = state.phase != Phase.Paused
        val completed = stopOutput(saveAudibleWord = true)
        val destination = if (completed && state.startupError == null) successor() else null
        state = state.copy(
            settings = settings,
            selected = destination ?: state.selected,
            phase = if (destination != null || (resume && !completed)) Phase.Starting else Phase.Paused
        )
        return generation
    }

    fun tick(session: Long): Long {
        if (session != generation) return generation
        // Defer the replacement track to the next worker tick so Pause or a further edit can cancel it.
        if (state.phase == Phase.Starting && output == null) {
            open(checkNotNull(state.selected))
            return generation // Allow commands queued during preparation to run before supplying PCM.
        }
        val track = output ?: return generation
        val rendered = checkNotNull(queue)
        try {
            val head = track.playedFrames()
            if (!observe(head)) {
                release(StartupError.PlaybackFailed)
                return generation
            }
            if (rendered.finished(head)) {
                finishChapter()
                return generation
            }
            if (state.phase == Phase.Playing && head - lastSaveHead >= 10L * DEFAULT_SAMPLE_RATE_HZ) {
                checkpoint()
                lastSaveHead = head
                onCommit("periodic", session, head, checkNotNull(state.audibleWord))
            }
            rendered.feed(track)
            val first = rendered.firstWord
            if (state.phase == Phase.Starting && first != null && first != state.passage?.word) {
                state = state.copy(passage = ChapterPassage(checkNotNull(state.selected), rendered.text, first))
            }
        } catch (e: RuntimeException) {
            if (state.phase == Phase.Starting) release(StartupError.PlaybackFailed) else pause()
        }
        return generation
    }

    private fun finishChapter() {
        val chapter = state.selected
        val heard = state.phase == Phase.Playing
        release()
        if (!heard || chapter == null) return
        if (!saveCompletion(chapter)) return
        successor()?.let { destination ->
            select(destination)
            play()
        }
    }

    private fun saveCompletion(chapter: ChapterKey): Boolean {
        try {
            updateRead(chapter, true)
        } catch (_: RuntimeException) {
            state = state.copy(startupError = StartupError.CompletionSaveFailed)
            return false
        }
        return true
    }

    /** A rejected start transaction leaves the previous reading history intact. */
    private fun observe(head: Long): Boolean {
        val chapter = state.selected ?: return true
        val rendered = queue ?: return true
        val word = rendered.wordAt(head) ?: return true
        if (state.phase == Phase.Starting) {
            val first = checkNotNull(rendered.firstWord).start
            try {
                reading?.started(chapter, first)
            } catch (e: RuntimeException) {
                return false
            }
            lastSaveHead = head
            onCommit("start", generation, head, first)
            state = state.copy(
                phase = Phase.Playing,
                lastPlayed = chapter,
                readChapters = state.readChapters - chapter,
                passage = ChapterPassage(chapter, rendered.text, word),
                bookmarks = state.bookmarks + (chapter to first)
            )
        } else if (word != state.passage?.word) {
            state = state.copy(passage = ChapterPassage(chapter, rendered.text, word))
        }
        return true
    }

    fun pause() {
        stopOutput(saveAudibleWord = true)
    }

    private fun stopOutput(saveAudibleWord: Boolean): Boolean {
        val track = output
        if (track == null) {
            if (state.phase == Phase.Starting) {
                generation++
                state = state.copy(phase = Phase.Paused)
            }
            return false
        }
        var completed = false
        try {
            track.pause()
            val head = track.playedFrames()
            observe(head)
            completed = saveAudibleWord && state.phase == Phase.Playing && queue?.finished(head) == true
        } finally {
            try {
                if (saveAudibleWord && !completed) checkpoint()
            } finally {
                release()
            }
        }
        if (completed) saveCompletion(checkNotNull(state.selected))
        return completed
    }

    private fun checkpoint() {
        val chapter = state.selected
        val word = state.audibleWord
        if (state.phase == Phase.Playing && chapter != null && word != null) {
            reading?.checkpoint(chapter, word)
            state = state.copy(bookmarks = state.bookmarks + (chapter to word))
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

private class RenderQueue(val text: String, private val stream: MorsePcmStream, private val settings: SynthesisOptions, bufferSizeFrames: Int) {
    private data class Start(val frame: Long, val word: WordRange)
    private val starts = ArrayDeque<Start>()
    private val samples = ShortArray(bufferSizeFrames)
    private var writeOffset = samples.size
    private var rendered = 0L
    private var eof = false
    private var audible: WordRange? = null
    var firstWord: WordRange? = null
        private set

    fun feed(output: PcmOutput) {
        if (writeOffset == samples.size) {
            if (eof) return
            val read = stream.read(settings, samples)
            eof = read.framesWritten < samples.size
            if (read.framesWritten == 0) return
            for (word in read.wordPositions) {
                val range = word.range()
                if (firstWord == null) firstWord = range
                starts += Start(rendered + word.frameOffset, range)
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

    fun wordAt(head: Long): WordRange? {
        while (starts.isNotEmpty() && starts.first().frame < head) audible = starts.removeFirst().word
        return audible
    }

    fun finished(head: Long) = eof && head >= rendered
}
