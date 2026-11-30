package com.github.danieladams456.morsebook.app.playback

import com.github.danieladams456.morsebook.*
import kotlin.test.*
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.Chapter

class PlaybackTest {
    private var text = "E 😀 E T"
    private val settings = SynthesisOptions(20, 600)
    private val key = ChapterKey("book", "one")
    private val skipped = ChapterKey("book", "two")
    private val destination = ChapterKey("book", "three")
    private var book: Book? = null
    private var failLoad = false
    private var grantsFocus = true
    private var brokenOutput = false
    private var rejectStart = false
    private var rejectRead = false
    private var abandoned = 0
    private val track = FakeOutput()
    private val writes = mutableListOf<Triple<String, ChapterKey, Int>>()
    private val readEdits = mutableListOf<Pair<ChapterKey, Boolean>>()
    private val reading = object : ReadingWriter {
        override fun started(chapter: ChapterKey, offset: Int) {
            check(!rejectStart)
            writes += Triple("start", chapter, offset)
        }
        override fun checkpoint(chapter: ChapterKey, offset: Int) {
            track.events += "checkpoint"
            writes += Triple("pause", chapter, offset)
        }
        override fun setRead(chapter: ChapterKey, read: Boolean) {
            check(!rejectRead)
            readEdits += chapter to read
        }
    }
    private val player = PlaybackController(
        { if (failLoad) throw java.io.IOException("missing chapter") else text }, object : AudioDevice {
            override fun acquireFocus() = grantsFocus
            override fun abandonFocus() { abandoned++ }
            override fun open(): PcmOutput {
                check(!brokenOutput)
                return track.apply { head = 0; accepted.clear() }
            }
        }, reading = reading, lookupBook = { book }
    )

    @Test fun displayAdvancesOnlyAfterEachFirstFrameAndPauseSavesItsStart() {
        track.bufferSizeFrames = 100000
        val positions = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(track.bufferSizeFrames)).wordPositions
        player.select(key)
        player.changeSettings(settings)
        val session = player.play()
        repeat(100) { player.tick(session) }
        assertEquals(ChapterPassage(key, text, WordRange(0, 5)), player.state.passage)
        assertTrue(writes.isEmpty())

        for ((previous, next) in positions.zipWithNext()) {
            track.head = next.frameOffset
            player.tick(session)
            assertEquals(WordRange(previous.sourceStart, previous.sourceEndExclusive), player.state.passage?.word)
            track.head++
            player.tick(session)
            assertEquals(WordRange(next.sourceStart, next.sourceEndExclusive), player.state.passage?.word)
            assertEquals(0, player.state.bookmarks[key])
        }
        val last = player.state.passage
        player.pause()
        assertEquals(last, player.state.passage)
        assertEquals(positions.last().sourceStart, player.state.bookmarks[key])
    }

    @Test fun pauseAndResumeUseWordTwoWhileThreeWordsAreQueued() {
        val reference = ShortArray(100000)
        val render = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, reference)
        assertEquals(listOf(0, 5, 7), render.wordPositions.map { it.sourceStart })
        player.select(key)
        player.changeSettings(settings)
        val session = player.play()
        repeat(100) { player.tick(session) }
        assertEquals(reference.take(render.framesWritten), track.accepted.take(render.framesWritten))
        assertEquals(Phase.Starting, player.state.phase)
        assertNull(player.state.lastPlayed)
        track.head = render.wordPositions[1].frameOffset + 7
        player.pause()
        assertEquals(key, player.state.lastPlayed)
        assertEquals(5, player.state.bookmarks[key])
        assertEquals(listOf("pause", "head", "checkpoint", "flush", "close"), track.events.takeLast(5))
        val resumed = player.play()
        player.tick(session)
        assertTrue(track.accepted.isEmpty())
        player.tick(resumed)
        assertTrue(track.accepted.isNotEmpty())
        assertEquals(reference.drop(render.wordPositions[1].frameOffset).take(track.accepted.size), track.accepted)
    }

    @Test fun midWordEditsRebuildFromAudibleBookmarkAndDiscardQueuedTail() {
        for (edited in listOf(SynthesisOptions(25, 500), SynthesisOptions(20, 700))) {
            val defaults = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ)
            player.restore(PlaybackState(selected = key))
            val original = player.play()
            repeat(100) { player.tick(original) }
            val old = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
                .read(defaults, ShortArray(100000))
            assertTrue(track.accepted.size > old.wordPositions[2].frameOffset)
            track.head = old.wordPositions[1].frameOffset + 500
            val rebuilt = player.changeSettings(edited)
            assertEquals(Triple("pause", key, 5), writes.last())
            assertEquals(listOf("pause", "head", "checkpoint", "flush", "close"), track.events.takeLast(5))
            player.tick(original)
            repeat(100) { player.tick(rebuilt) }
            val expected = ShortArray(100000)
            val read = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, 5)).read(edited, expected)
            assertEquals(expected.take(read.framesWritten), track.accepted.take(read.framesWritten))
            assertTrue(track.accepted.drop(read.framesWritten).all { it == 0.toShort() })
            player.pause()
        }
    }

    @Test fun restartWhilePlayingRewindsAndIgnoresTicksFromTheDiscardedStream() {
        text = "😀 E T A"
        val reference = ShortArray(100000)
        val rendered = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, reference)
        val (first, second, third) = rendered.wordPositions
        player.restore(PlaybackState(selected = key, bookmarks = mapOf(key to second.sourceStart), settings = settings))
        val original = player.play()
        repeat(100) { player.tick(original) }
        track.head = third.frameOffset - second.frameOffset + 1
        player.tick(original)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(third.sourceStart, player.state.audibleWord)

        val restarted = player.restart()
        assertEquals(Phase.Starting, player.state.phase)
        assertEquals(first.sourceStart, player.state.bookmarks[key])
        assertEquals(first.sourceStart, writes.last().third)
        val rewind = player.state
        val savedWrites = writes.toList()
        val audioEvents = track.events.toList()
        player.tick(original)
        assertEquals(rewind, player.state)
        assertEquals(savedWrites, writes)
        assertEquals(audioEvents, track.events)

        repeat(100) { player.tick(restarted) }
        assertEquals(reference.take(rendered.framesWritten), track.accepted.take(rendered.framesWritten))
        track.head = 1
        player.tick(restarted)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(first.sourceStart, player.state.audibleWord)
    }

    @Test fun restartWhilePausedSavesFirstPlayableWordAndWaitsForPlay() {
        text = "😀 E T A"
        val previous = ChapterKey("book", "previous")
        player.restore(PlaybackState(selected = key, lastPlayed = previous, bookmarks = mapOf(key to 5), settings = settings))
        val restarted = player.restart()
        player.tick(restarted)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(previous, player.state.lastPlayed)
        assertEquals(3, player.state.bookmarks[key])
        assertEquals(listOf(Triple("pause", key, 3)), writes)
        assertTrue(track.accepted.isEmpty())

        val resumed = player.play()
        player.tick(resumed)
        track.head = 1
        player.tick(resumed)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(3, player.state.audibleWord)
    }

    @Test fun consecutiveEditsAndPauseOrSwitchCancelPendingRebuild() {
        player.restore(PlaybackState(selected = key, bookmarks = mapOf(key to 5)))
        for (switch in listOf(false, true)) {
            player.select(key)
            val old = player.play()
            player.tick(old)
            track.head = 1
            val first = player.changeSettings(SynthesisOptions(26, 500))
            val second = player.changeSettings(SynthesisOptions(26, 750))
            player.tick(first)
            if (switch) {
                player.select(ChapterKey("book", "two"))
            } else {
                player.tick(second)
                assertTrue(track.accepted.isEmpty())
                player.pause()
            }
            val before = track.events.size
            player.tick(second)
            val paused = player.changeSettings(SynthesisOptions(20, 500))
            player.tick(paused)
            assertEquals(before, track.events.size)
            assertEquals(Phase.Paused, player.state.phase)
            assertEquals(5, player.state.bookmarks[key])
        }
    }

    @Test fun pauseBeforeFirstFrameAndStartupFailureLeaveHistoryUntouched() {
        val previous = ChapterKey("book", "previous")
        val history = mapOf(previous to 5, key to 7)
        player.restore(PlaybackState(lastPlayed = previous, bookmarks = history))
        player.select(key)
        val canceled = player.play()
        player.tick(canceled)
        player.pause()
        track.head = 42
        player.tick(canceled)
        assertEquals(previous, player.state.lastPlayed)
        assertEquals(history, player.state.bookmarks)
        grantsFocus = false
        player.play()
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(StartupError.FocusDenied, player.state.startupError)
        grantsFocus = true
        brokenOutput = true
        player.play()
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(previous, player.state.lastPlayed)
        assertEquals(history, player.state.bookmarks)
        assertTrue(writes.isEmpty())
        assertEquals(StartupError.PlaybackFailed, player.state.startupError)
        assertEquals(2, abandoned)
    }

    @Test fun switchSamplesAnUnreportedStartAndRejectsOldCompletion() {
        player.select(key)
        val first = player.play()
        player.tick(first)
        track.head = 1
        val second = ChapterKey("book", "two")
        player.select(second)
        assertEquals(0, player.state.bookmarks[key])
        assertEquals(key, player.state.lastPlayed)
        val next = player.play()
        track.head = 100000
        player.tick(first)
        assertEquals(Phase.Starting, player.state.phase)
        assertEquals(key, player.state.lastPlayed)
        track.head = 0
        player.tick(next)
        track.head = 1
        player.tick(next)
        assertEquals(second, player.state.lastPlayed)
        assertEquals(Phase.Playing, player.state.phase)
    }

    private fun restoreBook() {
        book = Book(key.book, "Book", listOf(key, skipped, destination).map { Chapter(it.chapter, it.chapter, 8) })
        player.restore(PlaybackState(selected = key, readChapters = setOf(skipped),
            bookmarks = mapOf(destination to 5), settings = settings))
    }

    @Test fun pausedNextSkipsReadChaptersAndStopsAtEndOfBook() {
        restoreBook()
        player.next(key)
        val paused = player.state
        assertEquals(destination, paused.selected)
        assertEquals(Phase.Paused, paused.phase)
        assertNull(paused.lastPlayed)
        assertEquals(5, paused.bookmarks[destination])
        player.next(destination)
        assertEquals(paused, player.state)
        assertTrue(track.events.isEmpty())
    }

    @Test fun playingNextCheckpointsSourceAndResumesBookmarkedSuccessor() {
        restoreBook()
        val original = player.play()
        repeat(100) { player.tick(original) }
        track.head = 25000
        val next = player.next(key)
        assertEquals(Triple("pause", key, 5), writes.last())
        assertEquals(key, player.state.lastPlayed)
        assertEquals(destination, player.state.selected)
        assertEquals(Phase.Starting, player.state.phase)
        player.tick(original)
        assertTrue(track.accepted.isEmpty())
        player.tick(next)
        track.head = 1
        player.tick(next)
        assertEquals(Triple("start", destination, 5), writes.last())
        assertTrue(readEdits.isEmpty())
    }

    @Test fun finalFrameCompletesSourceAndSuccessorBecomesLastPlayedWhenHeard() {
        restoreBook()
        val frames = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(100000)).framesWritten
        val original = player.play()
        repeat(100) { player.tick(original) }
        track.head = frames - 1
        player.tick(original)
        assertEquals(key, player.state.selected)
        assertTrue(readEdits.isEmpty())
        track.head = frames
        val next = player.tick(original)
        assertEquals(listOf(key to true), readEdits)
        assertNull(player.state.bookmarks[key])
        assertEquals(destination, player.state.selected)
        assertEquals(key, player.state.lastPlayed)
        player.tick(original)
        assertTrue(track.accepted.isEmpty())
        player.tick(next)
        track.head = 1
        player.tick(next)
        assertEquals(destination, player.state.lastPlayed)
        assertEquals(5, player.state.audibleWord)
    }

    @Test fun settingsChangeAtFinalFramePreservesCompletion() {
        val edited = SynthesisOptions(25, 700)
        for (hasSuccessor in listOf(true, false)) {
            restoreBook()
            if (!hasSuccessor) book = null
            val original = reachUnobservedFinalFrame()

            val rebuilt = player.changeSettings(edited)
            assertEquals(edited, player.state.settings)
            assertTrue(key in player.state.readChapters)
            assertNull(player.state.bookmarks[key])
            assertEquals(key, player.state.lastPlayed)
            assertEquals(if (hasSuccessor) destination else key, player.state.selected)
            assertEquals(if (hasSuccessor) Phase.Starting else Phase.Paused, player.state.phase)
            player.tick(original)
            player.tick(rebuilt)
            if (hasSuccessor) {
                player.tick(rebuilt)
                track.head = 1
                player.tick(rebuilt)
                assertEquals(Triple("start", destination, 5), writes.last())
                assertEquals(destination, player.state.lastPlayed)
                player.pause()
            } else {
                assertEquals(Phase.Paused, player.state.phase)
                assertEquals(key, player.state.lastPlayed)
            }
        }
    }

    @Test fun rejectedCompletionSaveKeepsTheBookmarkAndReportsTheFailure() {
        for (editSettings in listOf(false, true)) {
            restoreBook()
            val original = reachUnobservedFinalFrame()
            rejectRead = true
            if (editSettings) player.changeSettings(SynthesisOptions(25, 700)) else player.tick(original)

            assertEquals(Phase.Paused, player.state.phase)
            assertEquals(key, player.state.selected)
            assertEquals(key, player.state.lastPlayed)
            assertEquals(mapOf(key to 0, destination to 5), player.state.bookmarks)
            assertEquals(setOf(skipped), player.state.readChapters)
            assertEquals(StartupError.CompletionSaveFailed, player.state.startupError)
            assertTrue(readEdits.isEmpty())
            assertEquals("close", track.events.last())
        }
    }

    private fun reachUnobservedFinalFrame(): Long {
        val original = player.play()
        repeat(100) { player.tick(original) }
        track.head = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(100000)).framesWritten
        return original
    }

    @Test fun partialFinalBufferOfPlayingChapterPadsWithSilence() {
        text = "AE T"
        player.select(key)
        player.changeSettings(settings)
        // 54,720 frames fill four buffers and about 2% of the fifth.
        track.bufferSizeFrames = 13612
        val session = player.play()
        player.tick(session)
        track.head = 1
        repeat(100) { player.tick(session) }
        val pcm = ShortArray(54720)
        DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ)).read(settings, pcm)
        assertEquals(pcm.toList(), track.accepted.take(pcm.size))
        assertEquals(5 * track.bufferSizeFrames, track.accepted.size)
        assertTrue(track.accepted.drop(pcm.size).all { it == 0.toShort() })
        track.head = pcm.size
        player.tick(session)
        assertEquals(Phase.Paused, player.state.phase)
    }

    @Test fun resumeOnFinalWordPrimesTrackAndFinishesAtRealBoundary() {
        text = "AE T"
        player.changeSettings(settings)
        player.select(key)
        val first = player.play()
        repeat(100) { player.tick(first) }
        track.head = 54719
        player.pause()
        assertEquals(3, player.state.bookmarks[key])

        val resumed = player.play()
        repeat(9) { player.tick(resumed) }
        track.blockWrites = true
        val before = track.accepted.size
        player.tick(resumed)
        assertTrue(before in 8640 until track.bufferSizeFrames)
        assertEquals(before, track.accepted.size)
        track.blockWrites = false
        repeat(100) { player.tick(resumed) }
        assertEquals(track.bufferSizeFrames, track.accepted.size)
        assertTrue(track.accepted.drop(8640).all { it == 0.toShort() })
        track.head = 8640
        player.tick(resumed)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(key, player.state.selected)
        assertEquals(setOf(key), player.state.readChapters)
        assertNull(player.state.bookmarks[key])
        val replay = player.play()
        player.tick(replay)
        track.head = 1
        player.tick(replay)
        assertEquals(0, player.state.bookmarks[key])
        assertTrue(player.state.readChapters.isEmpty())
    }

    @Test fun cancelDuringPrimingDoesNotBookmarkOrWriteMoreSilence() {
        text = "T"
        player.changeSettings(settings)
        player.select(key)
        val session = player.play()
        repeat(9) { player.tick(session) }
        val accepted = track.accepted.size
        assertTrue(accepted in 8640 until track.bufferSizeFrames)
        player.pause()
        player.tick(session)
        assertEquals(accepted, track.accepted.size)
        assertNull(player.state.lastPlayed)
        assertTrue(player.state.bookmarks.isEmpty())
    }

    @Test fun emptyChapterCompletesWithoutPadding() {
        text = ""
        player.select(key)
        val session = player.play()
        repeat(3) { player.tick(session) }
        assertEquals(Phase.Paused, player.state.phase)
        assertTrue(track.accepted.isEmpty())
    }

    @Test fun rejectedFirstWriteReportsStartupFailure() {
        player.select(key)
        track.rejectWrites = true
        player.tick(player.play())
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(StartupError.PlaybackFailed, player.state.startupError)
        assertTrue(player.state.bookmarks.isEmpty())
        assertEquals(1, abandoned)
    }

    @Test fun trackStartFailureClosesTheOpenedTrack() {
        player.select(key)
        track.failStart = true
        player.play()
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(StartupError.PlaybackFailed, player.state.startupError)
        assertEquals(listOf("flush", "close"), track.events)
        assertEquals(1, abandoned)
        player.select(ChapterKey("book", "two"))
        assertNull(player.state.startupError)
    }

    @Test fun loadFailureReleasesFocusAndRetryClearsError() {
        player.select(key)
        failLoad = true
        player.play()
        assertEquals(StartupError.PlaybackFailed, player.state.startupError)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(1, abandoned)
        assertTrue(player.state.bookmarks.isEmpty())
        failLoad = false
        player.play()
        assertNull(player.state.startupError)
        assertEquals(Phase.Starting, player.state.phase)
    }

    @Test fun rejectedStartTransactionReleasesOutputAndLeavesHistoryIntact() {
        val previous = ChapterKey("book", "previous")
        val history = PlaybackState(selected = key, lastPlayed = previous, bookmarks = mapOf(previous to 5))
        player.restore(history)
        rejectStart = true
        val session = player.play()
        player.tick(session)
        track.head = 1
        player.tick(session)
        assertEquals(history.copy(startupError = StartupError.PlaybackFailed, passage = ChapterPassage(key, text, WordRange(0, 5))), player.state)
        assertTrue(writes.isEmpty())
        assertEquals("close", track.events.last())
        assertEquals(1, abandoned)
    }

    @Test fun browsingAndSelectionPreserveTheLastAudibleChapter() {
        val two = ChapterKey("book", "02")
        val five = ChapterKey("book", "05")
        player.select(two)
        val stream = player.play()
        player.tick(stream)
        assertTrue(writes.isEmpty())
        track.head = 1
        player.tick(stream)
        assertEquals(listOf(Triple("start", two, 0)), writes)
        player.select(two)
        assertEquals(Phase.Playing, player.state.phase)
        repeat(30) { player.tick(stream) }
        assertTrue(track.accepted.size >= 25000)
        track.head = 25000
        player.tick(stream)
        assertEquals(0.625f, player.state.progress(two, text.length))
        player.select(five)
        assertEquals(listOf(Triple("start", two, 0), Triple("pause", two, 5)), writes)
        assertEquals(0.625f, player.state.progress(two, text.length))
        assertNull(player.state.progress(five, text.length))
        assertEquals(two, player.state.lastPlayed)
        val beforeLateCallback = player.state
        player.tick(stream)
        assertEquals(beforeLateCallback, player.state)
        assertEquals(2, writes.size)
        assertEquals(five, player.state.selected)
        assertEquals(Phase.Paused, player.state.phase)
    }

    @Test fun everyTenSecondsOfPlayedFramesCommitsTheAudibleWordAndIgnoresOldTicks() {
        text = "E ".repeat(100)
        player.changeSettings(settings)
        player.select(key)
        val session = player.play()
        val reference = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(21 * DEFAULT_SAMPLE_RATE_HZ))
        val expected = mutableListOf(Triple("start", key, 0))
        for (second in 0..20) {
            repeat(52) { player.tick(session) }
            track.head = second * DEFAULT_SAMPLE_RATE_HZ + 1
            player.tick(session)
            if (second == 10 || second == 20) {
                val word = reference.wordPositions.last { it.frameOffset < track.head }.sourceStart
                expected += Triple("pause", key, word)
            }
            assertEquals(expected, writes)
        }
        player.select(ChapterKey("book", "five"))
        val committed = writes.toList()
        track.head += 10 * DEFAULT_SAMPLE_RATE_HZ
        player.tick(session)
        assertEquals(committed, writes)
    }

    @Test fun settingReadStatusCreatesReadStateAndClearsPartialBookmarks() {
        val partial = ChapterKey("book", "partial")
        val history = PlaybackState(selected = partial, lastPlayed = partial, bookmarks = mapOf(partial to 5))
        player.restore(history)

        player.setRead(key, true)
        assertEquals(history.copy(readChapters = setOf(key)), player.state)
        player.setRead(partial, true)
        assertEquals(history.copy(readChapters = setOf(key, partial), bookmarks = emptyMap()), player.state)
        player.setRead(partial, false)
        assertEquals(history.copy(readChapters = setOf(key), bookmarks = emptyMap()), player.state)
        assertEquals(listOf(key to true, partial to true, partial to false), readEdits)
        assertTrue(track.events.isEmpty())
    }

    @Test fun markingPlayingChapterReadPausesAndRejectsDelayedCheckpoint() {
        text = "E ".repeat(100)
        player.changeSettings(settings)
        player.select(key)
        val session = player.play()
        player.tick(session)
        track.head = 1
        repeat(600) { player.tick(session) }
        track.head += 10 * DEFAULT_SAMPLE_RATE_HZ
        player.tick(session)
        assertEquals(Phase.Playing, player.state.phase)
        assertTrue(checkNotNull(player.state.bookmarks[key]) > 0)
        assertEquals("pause", writes.last().first)

        player.setRead(key, true)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(key, player.state.selected)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(setOf(key), player.state.readChapters)
        assertNull(player.state.progress(key, text.length))
        assertEquals("close", track.events.last())

        val edited = player.state
        val committed = writes.toList()
        track.head += 10 * DEFAULT_SAMPLE_RATE_HZ
        player.tick(session)
        assertEquals(edited, player.state)
        assertEquals(committed, writes)
        assertEquals(listOf(key to true), readEdits)
    }

    @Test fun editingAnotherChapterLeavesTheActiveTrackAdvancing() {
        val other = ChapterKey("book", "other")
        player.restore(PlaybackState(selected = key, bookmarks = mapOf(other to 5)))
        val session = player.play()
        repeat(30) { player.tick(session) }
        track.head = 1
        player.tick(session)
        assertEquals(0, player.state.audibleWord)

        player.setRead(other, true)
        player.setRead(other, false)
        track.head = 25000
        player.tick(session)
        assertEquals(5, player.state.audibleWord)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(key, player.state.selected)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(mapOf(key to 0), player.state.bookmarks)
        assertTrue(player.state.readChapters.isEmpty())
        assertTrue(track.events.all { it == "head" })
        assertEquals(listOf(other to true, other to false), readEdits)
    }

    private class FakeOutput : PcmOutput {
        override var bufferSizeFrames = 24000
        var rejectWrites = false
        var blockWrites = false
        var failStart = false
        var head = 0
        val events = mutableListOf<String>()
        val accepted = mutableListOf<Short>()
        override fun playedFrames(): Long { events += "head"; return head.toLong() }
        override fun write(samples: ShortArray, offset: Int, length: Int): Int {
            if (rejectWrites) return -1
            if (blockWrites) return 0
            val count = minOf(length, 997)
            accepted.addAll(samples.slice(offset until offset + count))
            return count
        }
        override fun start() { check(!failStart) }
        override fun pause() { events += "pause" }
        override fun flush() { events += "flush" }
        override fun close() { events += "close" }
    }
}
