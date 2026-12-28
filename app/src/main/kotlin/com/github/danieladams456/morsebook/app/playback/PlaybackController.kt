package com.github.danieladams456.morsebook.app.playback

import com.github.danieladams456.morsebook.*
import com.github.danieladams456.morsebook.app.data.Book
import kotlin.time.Duration

data class ChapterKey(val book: String, val chapter: String)
data class WordRange(val start: Int, val endExclusive: Int)
private fun WordPosition.range() = WordRange(sourceStart, sourceEndExclusive)
private fun SourceRange.wordRange() = WordRange(start, endExclusive)
private fun MorsePcmStream.completedBefore(word: WordRange?): WordRange? {
    if (word == null || word.start <= 0) return null
    return wordAt(word.start - 1)?.wordRange()?.takeIf { it.start < word.start }
}

data class ChapterPassage(
    val chapter: ChapterKey,
    val text: String,
    val word: WordRange?,
    val completedWord: WordRange? = null
)

enum class StartupError { FocusDenied, PlaybackFailed, CompletionSaveFailed }
enum class HistoryStatus { Loading, Loaded, Unavailable }
enum class Phase { Paused, Starting, Playing }
enum class PlaybackTextMode { FullText, CompletedWords, Hidden }
val DEFAULT_TEXT_MODE = PlaybackTextMode.FullText
data class ReadingSnapshot(
    val lastPlayed: ChapterKey? = null,
    val bookmarks: Map<ChapterKey, Int> = emptyMap(),
    val readChapters: Set<ChapterKey> = emptySet(),
    val historyStatus: HistoryStatus = HistoryStatus.Loaded
) {
    fun playbackState() = PlaybackState(
        selected = lastPlayed, lastPlayed = lastPlayed, bookmarks = bookmarks,
        readChapters = readChapters, historyStatus = historyStatus
    )
}

data class PlaybackState(
    val selected: ChapterKey? = null,
    val phase: Phase = Phase.Paused,
    val lastPlayed: ChapterKey? = null,
    val bookmarks: Map<ChapterKey, Int> = emptyMap(),
    val unsavedChapters: Set<ChapterKey> = emptySet(),
    val passage: ChapterPassage? = null,
    val startupError: StartupError? = null,
    val readChapters: Set<ChapterKey> = emptySet(),
    val historyStatus: HistoryStatus = HistoryStatus.Loaded,
    val settings: SynthesisOptions = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ),
    val textMode: PlaybackTextMode = DEFAULT_TEXT_MODE,
    val completedSeekId: Long = 0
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
    /** Monotonic frames played since open or the most recent flush. */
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
    private var activeStream: ChapterStream? = null

    fun restore(
        history: ReadingSnapshot,
        settings: SynthesisOptions = state.settings,
        textMode: PlaybackTextMode = state.textMode
    ) {
        restore(history.playbackState().copy(settings = settings, textMode = textMode))
    }

    internal fun restore(history: PlaybackState) {
        check(output == null)
        activeStream = null
        state = history
    }

    // Unavailable editions were excluded from startup restoration. Merge just
    // this edition without interrupting playback or changing the current route.
    fun restoreRepaired(history: ReadingSnapshot) {
        state = state.copy(
            // Another book may have started since the repair read this snapshot.
            lastPlayed = state.lastPlayed ?: history.lastPlayed,
            bookmarks = state.bookmarks + history.bookmarks,
            readChapters = state.readChapters + history.readChapters
        )
    }

    fun select(chapter: ChapterKey) {
        if (chapter == state.selected) {
            if (state.phase == Phase.Paused && chapter in state.readChapters && chapter !in state.bookmarks && state.passage != null) {
                state = state.copy(passage = null, startupError = null)
            }
            return
        }
        pause()
        activeStream = null
        state = state.copy(selected = chapter, passage = null, startupError = null)
    }

    fun forgetBook(id: String) {
        if (state.selected?.book == id) {
            check(output == null)
            activeStream = null
            state = state.copy(selected = null, passage = null, startupError = null)
        }
        state = state.copy(
            lastPlayed = state.lastPlayed?.takeUnless { it.book == id },
            unsavedChapters = state.unsavedChapters.filterTo(mutableSetOf()) { it.book != id },
            bookmarks = state.bookmarks.filterKeys { it.book != id },
            readChapters = state.readChapters.filterTo(mutableSetOf()) { it.book != id }
        )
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

    private fun updateRead(chapter: ChapterKey, read: Boolean, clearPassage: Boolean = true) {
        reading?.setRead(chapter, read)
        state = state.copy(
            bookmarks = state.bookmarks - chapter,
            unsavedChapters = state.unsavedChapters - chapter,
            readChapters = if (read) state.readChapters + chapter else state.readChapters - chapter,
            passage = if (clearPassage && state.selected == chapter) null else state.passage
        )
    }

    fun play(): Long {
        val chapter = state.selected ?: return generation
        if (state.phase != Phase.Paused) return generation
        generation++
        open(chapter)
        return generation
    }

    private class ChapterStream(val chapter: ChapterKey, val source: String) {
        val pcm = MorsePcmStream.open(StreamOptions(source, DEFAULT_SAMPLE_RATE_HZ))
    }

    private fun streamFor(chapter: ChapterKey): ChapterStream {
        activeStream?.takeIf { it.chapter == chapter }?.let { return it }
        return ChapterStream(chapter, text(chapter)).also {
            if (chapter == state.selected) activeStream = it
        }
    }

    fun preview(chapter: ChapterKey, offset: Int): ChapterPassage {
        val stream = streamFor(chapter)
        val word = stream.pcm.wordAt(offset)?.wordRange()
        return ChapterPassage(chapter, stream.source, word, stream.pcm.completedBefore(word))
    }

    private fun open(chapter: ChapterKey) {
        state = state.copy(startupError = null)
        try {
            if (!device.acquireFocus()) {
                state = state.copy(phase = Phase.Paused, startupError = StartupError.FocusDenied)
                return
            }
            val stream = streamFor(chapter)
            val startWord = stream.pcm.seekToWord(state.bookmarks[chapter] ?: 0)?.wordRange()
            val track = device.open()
            output = track
            queue = RenderQueue(stream.source, stream.pcm, track.bufferSizeFrames, stream.pcm.completedBefore(startWord))
            lastSaveHead = 0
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
        if (!resume && chapter !in state.bookmarks) {
            if (state.passage != null) state = state.copy(passage = null, startupError = null)
            return generation
        }
        try {
            stopOutput(saveAudibleWord = false)
            val first = streamFor(chapter).pcm.wordAt(0)?.start
            if (first != null && chapter in state.bookmarks) {
                savePosition(chapter, first, passage = null)
            } else {
                state = state.copy(passage = null, startupError = null)
            }
            if (resume) open(chapter)
        } catch (e: java.io.IOException) {
            state = state.copy(startupError = StartupError.PlaybackFailed)
        } catch (e: RuntimeException) {
            state = state.copy(startupError = StartupError.PlaybackFailed)
        }
        return generation
    }

    fun seek(chapter: ChapterKey, sourceOffset: Int, requestId: Long = state.completedSeekId + 1): Long {
        val track = output
        try {
            if (state.selected != chapter) return generation
            val stream = streamFor(chapter)
            val word = stream.pcm.seekToWord(sourceOffset)?.wordRange() ?: return generation
            if (track != null) {
                track.pause()
                if (!observe(track.playedFrames())) {
                    release(StartupError.PlaybackFailed)
                    return generation
                }
            }
            val completed = stream.pcm.completedBefore(word)
            savePosition(chapter, word.start, ChapterPassage(chapter, stream.source, word, completed))
            if (track != null) {
                track.flush()
                queue = RenderQueue(stream.source, stream.pcm, track.bufferSizeFrames, completed)
                lastSaveHead = 0
                generation++
                track.start()
            }
        } catch (_: java.io.IOException) {
            state = state.copy(startupError = StartupError.PlaybackFailed)
        } catch (_: RuntimeException) {
            if (track == null) state = state.copy(startupError = StartupError.PlaybackFailed)
            else release(StartupError.PlaybackFailed)
        } finally {
            completeSeek(requestId)
        }
        return generation
    }

    // A rejected seek also settles the passage UI's wait for this request.
    internal fun completeSeek(requestId: Long) {
        state = state.copy(completedSeekId = requestId)
    }

    fun seekBy(offset: Duration): Long {
        val chapter = state.selected ?: return generation
        val track = output
        try {
            if (track != null) {
                track.pause()
                if (!observe(track.playedFrames())) {
                    release(StartupError.PlaybackFailed)
                    return generation
                }
            }
            val stream = streamFor(chapter)
            val first = stream.pcm.wordAt(0)?.start
            if (first == null) {
                track?.start()
                return generation
            }
            val anchor = if (track != null && state.phase == Phase.Playing)
                state.audibleWord ?: state.bookmarks[chapter] ?: 0
            else
                state.bookmarks[chapter] ?: 0
            stream.pcm.seekToWord(anchor)
            val word = checkNotNull(stream.pcm.seekByDuration(offset, state.settings.wpm)).wordRange()
            if (track == null && chapter !in state.bookmarks && word.start == first) {
                if (state.passage != null) state = state.copy(passage = null, startupError = null)
                return generation
            }
            val completed = stream.pcm.completedBefore(word)
            savePosition(chapter, word.start, ChapterPassage(chapter, stream.source, word, completed))
            if (track != null) {
                track.flush()
                queue = RenderQueue(stream.source, stream.pcm, track.bufferSizeFrames, completed)
                lastSaveHead = 0
                generation++
                track.start()
            }
        } catch (_: java.io.IOException) {
            if (track == null) state = state.copy(startupError = StartupError.PlaybackFailed)
            else release(StartupError.PlaybackFailed)
        } catch (_: RuntimeException) {
            if (track == null) state = state.copy(startupError = StartupError.PlaybackFailed)
            else release(StartupError.PlaybackFailed)
        }
        return generation
    }

    fun changeSettings(settings: SynthesisOptions): Long {
        if (state.settings != settings) state = state.copy(settings = settings)
        return generation
    }

    fun changeTextMode(textMode: PlaybackTextMode): Long {
        if (state.textMode != textMode) state = state.copy(textMode = textMode)
        return generation
    }

    fun tick(session: Long): Long {
        if (session != generation) return generation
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
                lastSaveHead = head
                if (checkpoint()) onCommit("periodic", session, head, checkNotNull(state.audibleWord))
            }
            rendered.feed(track, state.settings)
            val first = rendered.firstWord
            if (state.phase == Phase.Starting && first != null) {
                val starting = ChapterPassage(checkNotNull(state.selected), rendered.text, first, rendered.completedWord)
                if (starting != state.passage) {
                    state = state.copy(passage = starting)
                }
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
            updateRead(chapter, read = true, clearPassage = false)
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
        val word = rendered.advance(head) ?: return true
        val passage = ChapterPassage(chapter, rendered.text, word, rendered.completedWord)
        if (state.phase == Phase.Starting) {
            val first = checkNotNull(rendered.firstWord).start
            try {
                reading?.started(chapter, first)
            } catch (e: RuntimeException) {
                return false
            }
            onCommit("start", generation, head, first)
            state = state.copy(
                phase = Phase.Playing,
                lastPlayed = chapter,
                unsavedChapters = state.unsavedChapters - chapter,
                readChapters = state.readChapters - chapter,
                passage = passage,
                bookmarks = state.bookmarks + (chapter to first)
            )
        } else if (passage != state.passage) {
            state = state.copy(passage = passage)
        }
        return true
    }

    fun pause() {
        stopOutput(saveAudibleWord = true)
    }

    private fun stopOutput(saveAudibleWord: Boolean) {
        val track = output ?: return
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
    }

    private fun checkpoint(): Boolean {
        if (state.phase != Phase.Playing) return false
        return savePosition(checkNotNull(state.selected), checkNotNull(state.audibleWord), state.passage)
    }

    // Retry only at a normal save, using the current position rather than replaying an old write.
    private fun savePosition(chapter: ChapterKey, offset: Int, passage: ChapterPassage?): Boolean {
        val saved = try {
            reading?.checkpoint(chapter, offset)
            true
        } catch (_: RuntimeException) {
            false
        }
        state = state.copy(
            bookmarks = state.bookmarks + (chapter to offset),
            unsavedChapters = if (saved) state.unsavedChapters - chapter else state.unsavedChapters + chapter,
            readChapters = state.readChapters - chapter,
            passage = passage,
            startupError = null
        )
        return saved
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

private class RenderQueue(
    val text: String,
    private val stream: MorsePcmStream,
    bufferSizeFrames: Int,
    initialCompleted: WordRange? = null
) {
    private data class QueuedWord(val startFrame: Long, val endFrame: Long, val word: WordRange)
    private val words = ArrayDeque<QueuedWord>()
    private val samples = ShortArray(bufferSizeFrames)
    private var writeOffset = samples.size
    private var submitted = 0L
    private var rendered = 0L
    private var renderSettings: SynthesisOptions? = null
    private var eof = false
    private var audible: WordRange? = null
    var completedWord: WordRange? = initialCompleted
        private set
    var firstWord: WordRange? = null
        private set

    fun feed(output: PcmOutput, settings: SynthesisOptions) {
        if (writeOffset == samples.size) {
            if (eof) return
            if (!render(settings, 0, submitted)) return
            writeOffset = 0
        } else if (settings != renderSettings) {
            val boundary = words.firstOrNull { it.startFrame >= submitted }
            if (boundary != null) {
                // Keep every frame before the boundary, including the preceding word's remaining gap.
                val bufferStart = submitted - writeOffset
                val offset = (boundary.startFrame - bufferStart).toInt()
                stream.seekToWord(boundary.word.start)
                while (words.last().startFrame > boundary.startFrame) words.removeLast()
                words.removeLast()
                render(settings, offset, bufferStart)
            }
        }
        val remaining = samples.size - writeOffset
        val written = output.write(samples, writeOffset, remaining)
        check(written in 0..remaining) { "Audio output rejected PCM ($written)" }
        writeOffset += written
        submitted += written
    }

    private fun render(settings: SynthesisOptions, offset: Int, bufferStart: Long): Boolean {
        val read = stream.read(settings, samples, offset)
        renderSettings = settings
        val end = offset + read.framesWritten
        rendered = bufferStart + end
        eof = end < samples.size
        if (read.framesWritten == 0) return false
        for (word in read.wordPositions) {
            val range = word.range()
            if (firstWord == null) firstWord = range
            val startFrame = bufferStart + offset + word.frameOffset
            words += QueuedWord(startFrame, startFrame + word.frameCount, range)
        }
        if (eof) samples.fill(0, fromIndex = end)
        return true
    }

    fun advance(head: Long): WordRange? {
        while (words.isNotEmpty() && words.first().endFrame <= head) {
            val finished = words.removeFirst().word
            audible = finished
            completedWord = finished
        }
        words.firstOrNull()?.takeIf { it.startFrame < head }?.let { audible = it.word }
        return audible
    }

    fun finished(head: Long) = eof && head >= rendered
}
