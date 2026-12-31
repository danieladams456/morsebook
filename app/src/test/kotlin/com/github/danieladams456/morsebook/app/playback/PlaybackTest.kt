package com.github.danieladams456.morsebook.app.playback

import com.github.danieladams456.morsebook.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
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
    private var rejectCheckpoint = false
    private var attempts = 0
    private var rejectRead = false
    private var rejectReset = false
    private var abandoned = 0
    private var opens = 0
    private val track = FakeOutput()
    private val writes = mutableListOf<Triple<String, ChapterKey, Int>>()
    private val readEdits = mutableListOf<Pair<ChapterKey, Boolean>>()
    private val resetBooks = mutableListOf<String>()
    private val reading = object : ReadingWriter {
        override fun started(chapter: ChapterKey, offset: Int) {
            check(!rejectStart)
            writes += Triple("start", chapter, offset)
        }
        override fun checkpoint(chapter: ChapterKey, offset: Int) {
            attempts++
            check(!rejectCheckpoint)
            track.events += "checkpoint"
            writes += Triple("pause", chapter, offset)
        }
        override fun setRead(chapter: ChapterKey, read: Boolean) {
            check(!rejectRead)
            readEdits += chapter to read
        }
        override fun resetBook(bookId: String) {
            check(!rejectReset)
            resetBooks += bookId
        }
    }
    private val player = PlaybackController(
        { if (failLoad) throw java.io.IOException("missing chapter") else text }, object : AudioDevice {
            override fun acquireFocus() = grantsFocus
            override fun abandonFocus() { abandoned++ }
            override fun open(): PcmOutput {
                check(!brokenOutput)
                opens++
                return track.apply { head = 0; accepted.clear() }
            }
        }, reading = reading, lookupBook = { book }
    )

    @Test fun headExtendsAcrossSignAndRepeatedWrapsUntilFlush() {
        val head = PlaybackHead()
        assertEquals(1L shl 31, head.sample(Int.MIN_VALUE))
        assertEquals(0xffff_ffffL, head.sample(-1))
        assertEquals(0x1_0000_0000L, head.sample(0))
        assertEquals(0x1_ffff_ffffL, head.sample(-1))
        assertEquals(0x2_0000_0007L, head.sample(7))
        head.reset()
        assertEquals(3L, head.sample(3))
    }

    @Test fun wrappedHeadAdvancesHighlightAndCheckpointThenSeekCompletesFromZero() {
        text = "E ".repeat(24)
        val interval = 10 * DEFAULT_SAMPLE_RATE_HZ
        // Skip the already played prefix. The short fixture spans the counter wrap.
        track.prefix = (1L shl 32) - interval
        val positions = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(interval)).wordPositions
        player.restore(PlaybackState(settings = settings))
        val session = player.play(key)
        repeat(600) { player.tick(session) }
        track.head = 1
        player.tick(session)
        assertEquals(0, player.state.audibleWord)
        track.head = interval
        player.tick(session)
        val word = positions.last().sourceStart
        assertEquals(word, player.state.audibleWord)
        assertEquals(Triple("pause", key, word), writes.last())

        val last = text.length - 2
        val seek = player.seek(key, last)
        repeat(25) { player.tick(seek) }
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(last, player.state.audibleWord)
        track.head = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, last))
            .read(settings, ShortArray(24000)).framesWritten
        player.tick(seek)
        assertEquals(Phase.Paused, player.state.phase)
        assertTrue(key in player.state.readChapters)
    }

    @Test fun repairedBookmarkDoesNotReplaceMoreRecentPlayback() {
        val repaired = ChapterKey("repaired", "one")
        val snapshot = ReadingSnapshot(lastPlayed = repaired, bookmarks = mapOf(repaired to 6))
        player.restore(PlaybackState(lastPlayed = key))
        player.restoreRepaired(snapshot)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(6, player.state.bookmarks[repaired])
    }

    @Test fun displayAdvancesOnlyAfterEachFirstFrameAndPauseSavesItsStart() {
        track.bufferSizeFrames = 100000
        val positions = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(track.bufferSizeFrames)).wordPositions
        player.changeSettings(settings)
        val session = player.play(key)
        repeat(100) { player.tick(session) }
        assertEquals(ChapterPassage(key, text, WordRange(0, 1)), player.state.passage)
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
        val render = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, reference)
        assertEquals(listOf(0, 5, 7), render.wordPositions.map { it.sourceStart })
        player.changeSettings(settings)
        val session = player.play(key)
        repeat(100) { player.tick(session) }
        assertEquals(reference.take(render.framesWritten), track.accepted.take(render.framesWritten))
        assertEquals(Phase.Starting, player.state.phase)
        assertEquals(key, player.state.activeChapter)
        assertNull(player.state.lastPlayed)
        track.head = render.wordPositions[1].frameOffset + 7
        player.pause()
        assertEquals(key, player.state.lastPlayed)
        assertNull(player.state.activeChapter)
        assertEquals(5, player.state.bookmarks[key])
        assertEquals(listOf("pause", "head", "checkpoint", "flush", "close"), track.events.takeLast(5))
        val resumed = player.play(key)
        player.tick(session)
        assertTrue(track.accepted.isEmpty())
        player.tick(resumed)
        assertTrue(track.accepted.isNotEmpty())
        assertEquals(reference.drop(render.wordPositions[1].frameOffset).take(track.accepted.size), track.accepted)
    }

    @Test fun settingsEditsReplaceOnlyWordsWithNoSubmittedFrames() {
        text = "E EE T"
        val original = SynthesisOptions(23, 613)
        fun stream() = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
        val old = stream().read(original, ShortArray(100000))
        val b = old.wordPositions[1].frameOffset
        for (acceptedInB in listOf(-17, 0, 1)) {
            val latest = SynthesisOptions(if (acceptedInB == 0) 17 else 29, 721)
            player.restore(PlaybackState(settings = original))
            track.bufferSizeFrames = 100000
            track.acceptThrough = b + acceptedInB
            val session = player.play(key)
            repeat(100) { player.tick(session) }
            assertEquals(track.acceptThrough, track.accepted.size)
            track.head = 500
            player.tick(session)
            assertEquals(0, player.state.audibleWord)
            val beforeEdit = player.state
            val oldWrites = writes.toList()
            val audioEvents = track.events.toList()
            val opened = opens
            player.changeSettings(original.copy(wpm = 27))
            player.changeSettings(SynthesisOptions(27, latest.toneHz))
            assertEquals(session, player.changeSettings(latest))
            assertEquals(audioEvents, track.events)
            assertEquals(oldWrites, writes)
            assertEquals(beforeEdit.copy(settings = latest), player.state)
            track.acceptThrough = Int.MAX_VALUE
            repeat(110) { player.tick(session) }

            val restartWord = old.wordPositions[if (acceptedInB > 0) 2 else 1]
            val boundary = restartWord.frameOffset
            val reference = stream()
            val expected = ShortArray(100000)
            reference.read(original, expected, length = boundary)
            reference.seekToWord(restartWord.sourceStart)
            val tail = reference.read(latest, expected, boundary)
            val end = boundary + tail.framesWritten
            assertEquals(expected.toList(), track.accepted)
            assertEquals(opened, opens)
            assertEquals(audioEvents.filter { it != "head" }, track.events.filter { it != "head" })
            assertEquals(0, player.state.audibleWord)
            track.head = b
            player.tick(session)
            assertEquals(0, player.state.audibleWord)
            track.head++
            player.tick(session)
            assertEquals(2, player.state.audibleWord)
            val c = boundary + tail.wordPositions.last().frameOffset
            track.head = c
            player.tick(session)
            assertEquals(2, player.state.audibleWord)
            track.head++
            player.tick(session)
            assertEquals(5, player.state.audibleWord)
            assertEquals(0, player.state.bookmarks[key])
            track.head = end - 1
            player.tick(session)
            assertEquals(Phase.Playing, player.state.phase)
            if (acceptedInB == 0) {
                track.head = end
                player.tick(session)
                assertEquals(Phase.Paused, player.state.phase)
                assertEquals(key to true, readEdits.last())
                assertNull(player.state.bookmarks[key])
            } else {
                player.pause()
                assertEquals(Triple("pause", key, 5), writes.last())
            }
        }
    }

    @Test fun pauseBeforeFirstFrameAndStartupFailureLeaveHistoryAndLastPlayedUntouched() {
        val previous = ChapterKey("book", "previous")
        val history = mapOf(previous to 5, key to 7)
        player.restore(PlaybackState(lastPlayed = previous, bookmarks = history))
        val canceled = player.play(key)
        assertEquals(key, player.state.activeChapter)
        assertEquals(previous, player.state.lastPlayed)
        player.tick(canceled)
        player.pause()
        track.head = 42
        player.tick(canceled)
        assertNull(player.state.activeChapter)
        assertEquals(previous, player.state.lastPlayed)
        assertEquals(history, player.state.bookmarks)
        grantsFocus = false
        player.play(key)
        assertEquals(Phase.Paused, player.state.phase)
        assertNull(player.state.activeChapter)
        assertEquals(previous, player.state.lastPlayed)
        assertEquals(StartupError.FocusDenied, player.state.startupErrorFor(key))
        assertNull(player.state.startupErrorFor(previous))
        val focusErrorId = assertNotNull(player.state.startupError).id
        grantsFocus = true
        brokenOutput = true
        player.play(key)
        assertEquals(Phase.Paused, player.state.phase)
        assertNull(player.state.activeChapter)
        assertEquals(previous, player.state.lastPlayed)
        assertEquals(history, player.state.bookmarks)
        assertTrue(writes.isEmpty())
        assertEquals(StartupError.PlaybackFailed, player.state.startupErrorFor(key))
        assertTrue(assertNotNull(player.state.startupError).id > focusErrorId)
        assertEquals(2, abandoned)
    }

    @Test fun switchingPlaybackSamplesAnUnreportedStartAndRejectsOldCompletion() {
        val first = player.play(key)
        player.tick(first)
        track.head = 1
        val second = ChapterKey("book", "two")
        val next = player.play(second)
        assertEquals(0, player.state.bookmarks[key])
        assertEquals(key, player.state.lastPlayed)
        assertEquals(second, player.state.activeChapter)
        track.head = 100000
        player.tick(first)
        assertEquals(Phase.Starting, player.state.phase)
        assertEquals(key, player.state.lastPlayed)
        track.head = 0
        player.tick(next)
        track.head = 1
        player.tick(next)
        assertEquals(second, player.state.lastPlayed)
        assertEquals(second, player.state.activeChapter)
        assertEquals(Phase.Playing, player.state.phase)
    }

    private fun restoreBook() {
        book = Book(key.book, "Book", listOf(key, skipped, destination).map { Chapter(it.chapter, it.chapter, 8) })
        player.restore(PlaybackState(lastPlayed = key, readChapters = setOf(skipped),
            bookmarks = mapOf(destination to 5), settings = settings))
    }

    @Test fun finalFrameCompletesSourceAndSuccessorBecomesLastPlayedWhenHeard() {
        restoreBook()
        val frames = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(100000)).framesWritten
        val original = player.play(key)
        repeat(100) { player.tick(original) }
        track.head = frames - 1
        player.tick(original)
        assertEquals(key, player.state.activeChapter)
        assertTrue(readEdits.isEmpty())
        track.head = frames
        val next = player.tick(original)
        assertEquals(listOf(key to true), readEdits)
        assertNull(player.state.bookmarks[key])
        assertEquals(destination, player.state.activeChapter)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(Phase.Starting, player.state.phase)
        player.tick(original)
        assertTrue(track.accepted.isEmpty())
        player.tick(next)
        assertTrue(track.accepted.isNotEmpty())
        track.head = 1
        player.tick(next)
        assertEquals(destination, player.state.lastPlayed)
        assertEquals(destination, player.state.activeChapter)
        assertEquals(5, player.state.audibleWord)
    }

    @Test fun settingsChangeAtFinalFrameLeavesCompletionToThePlaybackTick() {
        restoreBook()
        val original = reachUnobservedFinalFrame()
        val before = player.state
        val edited = SynthesisOptions(25, 700)
        player.changeSettings(edited)
        assertEquals(before.copy(settings = edited), player.state)
        val next = player.tick(original)
        assertEquals(listOf(key to true), readEdits)
        assertNull(player.state.bookmarks[key])
        assertEquals(destination, player.state.activeChapter)
        assertEquals(key, player.state.lastPlayed)

        player.tick(original)
        player.tick(next)
        track.head = 1
        player.tick(next)
        assertEquals(destination, player.state.lastPlayed)
        val pcm = ShortArray(100000)
        val frames = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, 5))
            .read(edited, pcm).framesWritten
        repeat(25) { player.tick(next) }
        assertEquals(pcm.take(frames), track.accepted.take(frames))
        assertEquals(listOf(key to true), readEdits)
    }

    @Test fun rejectedCompletionSaveKeepsTheBookmarkAndReportsTheFailure() {
        restoreBook()
        val original = reachUnobservedFinalFrame()
        rejectRead = true
        player.tick(original)

        assertEquals(Phase.Paused, player.state.phase)
        assertNull(player.state.activeChapter)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(mapOf(key to 0, destination to 5), player.state.bookmarks)
        assertEquals(setOf(skipped), player.state.readChapters)
        assertEquals(StartupError.CompletionSaveFailed, player.state.startupErrorFor(key))
        assertTrue(readEdits.isEmpty())
        assertEquals("close", track.events.last())
    }

    private fun reachUnobservedFinalFrame(): Long {
        val original = player.play(key)
        repeat(100) { player.tick(original) }
        track.head = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(100000)).framesWritten
        return original
    }

    @Test fun partialFinalBufferOfPlayingChapterPadsWithSilence() {
        text = "AE T"
        player.changeSettings(settings)
        // 54,720 frames fill four buffers and about 2% of the fifth.
        track.bufferSizeFrames = 13612
        val session = player.play(key)
        player.tick(session)
        track.head = 1
        repeat(100) { player.tick(session) }
        val pcm = ShortArray(54720)
        MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ)).read(settings, pcm)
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
        val first = player.play(key)
        repeat(100) { player.tick(first) }
        track.head = 54719
        player.pause()
        assertEquals(3, player.state.bookmarks[key])

        val resumed = player.play(key)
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
        assertEquals(key, player.state.lastPlayed)
        assertEquals(setOf(key), player.state.readChapters)
        assertNull(player.state.bookmarks[key])
        val replay = player.play(key)
        player.tick(replay)
        track.head = 1
        player.tick(replay)
        assertEquals(0, player.state.bookmarks[key])
        assertTrue(player.state.readChapters.isEmpty())
    }

    @Test fun cancelDuringPrimingDoesNotBookmarkOrWriteMoreSilence() {
        text = "T"
        player.changeSettings(settings)
        val session = player.play(key)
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
        val session = player.play(key)
        repeat(3) { player.tick(session) }
        assertEquals(Phase.Paused, player.state.phase)
        assertTrue(track.accepted.isEmpty())
    }

    @Test fun rejectedFirstWriteReportsStartupFailure() {
        track.rejectWrites = true
        player.tick(player.play(key))
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(StartupError.PlaybackFailed, player.state.startupErrorFor(key))
        assertTrue(player.state.bookmarks.isEmpty())
        assertEquals(1, abandoned)
    }

    @Test fun trackStartFailureClosesTheOpenedTrack() {
        track.failStart = true
        player.play(key)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(StartupError.PlaybackFailed, player.state.startupErrorFor(key))
        assertEquals(listOf("flush", "close"), track.events)
        assertEquals(1, abandoned)
        assertNull(player.state.startupErrorFor(ChapterKey("book", "two")))
    }

    @Test fun loadFailureReleasesFocusAndRetryClearsError() {
        failLoad = true
        player.play(key)
        assertEquals(StartupError.PlaybackFailed, player.state.startupErrorFor(key))
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(1, abandoned)
        assertTrue(player.state.bookmarks.isEmpty())
        failLoad = false
        player.play(key)
        assertNull(player.state.startupError)
        assertEquals(Phase.Starting, player.state.phase)
    }

    @Test fun rejectedStartTransactionReleasesOutputAndLeavesHistoryIntact() {
        val previous = ChapterKey("book", "previous")
        val history = PlaybackState(lastPlayed = previous, bookmarks = mapOf(previous to 5))
        player.restore(history)
        rejectStart = true
        val session = player.play(key)
        player.tick(session)
        track.head = 1
        player.tick(session)
        assertEquals(Phase.Paused, player.state.phase)
        assertNull(player.state.activeChapter)
        assertEquals(previous, player.state.lastPlayed)
        assertEquals(mapOf(previous to 5), player.state.bookmarks)
        assertEquals(StartupError.PlaybackFailed, player.state.startupErrorFor(key))
        assertEquals(ChapterPassage(key, text, WordRange(0, 1)), player.state.passage)
        assertTrue(writes.isEmpty())
        assertEquals("close", track.events.last())
        assertEquals(1, abandoned)
    }

    @Test fun peekingAndSeekingAnotherChapterPreservesLastAudibleChapter() {
        val two = ChapterKey("book", "02")
        val five = ChapterKey("book", "05")
        val stream = player.play(two)
        player.tick(stream)
        assertTrue(writes.isEmpty())
        track.head = 1
        player.tick(stream)
        assertEquals(listOf(Triple("start", two, 0)), writes)
        // Re-requesting play on already-playing chapter leaves it playing
        player.play(two)
        assertEquals(Phase.Playing, player.state.phase)
        repeat(30) { player.tick(stream) }
        assertTrue(track.accepted.size >= 25000)
        track.head = 25000
        player.tick(stream)
        assertEquals(0.625f, player.state.progress(two, text.length))
        // Pausing to peek at chapter 5 preserves lastPlayed = two and checkpoints two
        player.pause()
        assertEquals(listOf(Triple("start", two, 0), Triple("pause", two, 5)), writes)
        assertEquals(0.625f, player.state.progress(two, text.length))
        assertNull(player.state.progress(five, text.length))
        assertEquals(two, player.state.lastPlayed)
        val beforeLateCallback = player.state
        player.tick(stream)
        assertEquals(beforeLateCallback, player.state)
        // Preview, tap-to-seek, and seekBy all work on peeked chapter five without altering lastPlayed
        val preview = player.preview(five, 0)
        assertEquals(five, preview.chapter)
        player.seek(five, 5)
        assertEquals(5, player.state.bookmarks[five])
        assertEquals(two, player.state.lastPlayed)
        player.seekBy(five, (-15).seconds)
        assertEquals(0, player.state.bookmarks[five])
        assertEquals(two, player.state.lastPlayed)
        assertEquals(Phase.Paused, player.state.phase)
    }

    @Test fun everyTenSecondsOfPlayedFramesCommitsTheAudibleWordAndIgnoresOldTicks() {
        text = "E ".repeat(100)
        player.changeSettings(settings)
        val session = player.play(key)
        val reference = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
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
        player.pause()
        val committed = writes.toList()
        track.head += 10 * DEFAULT_SAMPLE_RATE_HZ
        player.tick(session)
        assertEquals(committed, writes)
    }

    @Test fun failedPeriodicSaveRetriesAtNextIntervalWhilePlaying() {
        text = "E ".repeat(100)
        player.changeSettings(settings)
        val session = player.play(key)
        rejectCheckpoint = true
        for (second in 0..20) {
            repeat(52) { player.tick(session) }
            track.head = second * DEFAULT_SAMPLE_RATE_HZ + 1
            if (second == 20) rejectCheckpoint = false
            player.tick(session)
            assertEquals(second / 10, attempts)
            assertEquals(Phase.Playing, player.state.phase)
            if (second == 10) {
                assertEquals(setOf(key), player.state.unsavedChapters)
                assertTrue(player.state.bookmarks.getValue(key) > 0)
            }
        }
        assertTrue(player.state.unsavedChapters.isEmpty())
        assertEquals(player.state.audibleWord, writes.last().third)
    }

    @Test fun persistentFailureThroughFocusLossReleasesOutputAndFirstFrameRecovers() {
        text = "E ".repeat(100)
        player.changeSettings(settings)
        val session = player.play(key)
        rejectCheckpoint = true
        for (second in 0..21) {
            repeat(52) { player.tick(session) }
            track.head = second * DEFAULT_SAMPLE_RATE_HZ + 1
            player.tick(session)
            assertEquals(second / 10, attempts)
            assertEquals(Phase.Playing, player.state.phase)
        }
        val latest = player.state.audibleWord
        player.pause()
        assertEquals(3, attempts)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals("close", track.events.last())
        assertEquals(1, abandoned)
        assertEquals(latest, player.state.bookmarks[key])
        assertEquals(setOf(key), player.state.unsavedChapters)
        assertEquals(0, writes.single().third)
        rejectCheckpoint = false
        val resumed = player.play(key)
        player.tick(resumed)
        track.head = 1
        player.tick(resumed)
        assertEquals(latest, writes.last().third)
        assertTrue(player.state.unsavedChapters.isEmpty())
    }

    @Test fun manualReadAndBookDeletionClearOnlyAffectedPendingProgress() {
        val other = ChapterKey("other", "one")
        rejectCheckpoint = true
        for (chapter in listOf(key, destination, other)) {
            player.seek(chapter, 5)
        }
        assertEquals(setOf(key, destination, other), player.state.unsavedChapters)
        player.setRead(key, true)
        assertEquals(setOf(destination, other), player.state.unsavedChapters)
        assertTrue(key in player.state.readChapters)
        player.forgetBook(key.book)
        assertEquals(setOf(other), player.state.unsavedChapters)
        assertEquals(mapOf(other to 5), player.state.bookmarks)
    }

    @Test fun failedPauseKeepsOutgoingProgressUntilSameChapterSaves() {
        val session = player.play(key)
        player.tick(session)
        track.head = 1
        player.tick(session)
        rejectCheckpoint = true
        player.pause()
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(1, abandoned)
        assertEquals(setOf(key), player.state.unsavedChapters)
        rejectCheckpoint = false
        player.seek(destination, 5)
        assertEquals(setOf(key), player.state.unsavedChapters)
        player.seek(key, 5)
        assertTrue(player.state.unsavedChapters.isEmpty())
    }

    @Test fun failedSeekSaveStillPlaysTheTappedWordAndPauseRetries() {
        val session = player.play(key)
        player.tick(session)
        track.head = 1
        player.tick(session)

        rejectCheckpoint = true
        val seek = player.seek(key, 5)
        assertEquals(setOf(key), player.state.unsavedChapters)
        assertEquals(5, player.state.bookmarks[key])
        assertEquals(0, writes.last().third)
        player.preview(key, 0)
        player.tick(seek)
        val expected = ShortArray(track.accepted.size)
        MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, 5)).read(player.state.settings, expected)
        assertTrue(expected.isNotEmpty())
        assertEquals(expected.toList(), track.accepted)
        track.head = 1
        player.tick(seek)
        assertEquals(5, player.state.audibleWord)

        rejectCheckpoint = false
        player.pause()
        assertEquals(Triple("pause", key, 5), writes.last())
    }

    @Test fun failedPausedSeekRemainsSilentAndNextPlayStartsAtTheTappedWord() {
        rejectCheckpoint = true
        player.seek(key, 5, requestId = 1)
        assertEquals(setOf(key), player.state.unsavedChapters)
        assertEquals(ChapterPassage(key, text, WordRange(5, 6), WordRange(0, 1)), player.state.passage)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(0, opens)
        assertTrue(writes.isEmpty())

        val session = player.play(key)
        player.tick(session)
        val expected = ShortArray(track.accepted.size)
        val resumed = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, 5))
            .read(player.state.settings, expected)
        assertEquals(5, resumed.wordPositions.first().sourceStart)
        assertTrue(expected.isNotEmpty())
        assertEquals(expected.toList(), track.accepted)
        track.head = 1
        player.tick(session)
        assertEquals(Triple("start", key, 5), writes.single())
    }

    @Test fun playingSeekDiscardsQueuedAudioResetsTheIntervalAndRejectsStaleChapterTaps() {
        text = "E ".repeat(100)
        player.restore(PlaybackState(settings = settings))
        val old = player.play(key)
        val interval = 10 * DEFAULT_SAMPLE_RATE_HZ
        repeat(510) { player.tick(old) }
        track.head = 9 * DEFAULT_SAMPLE_RATE_HZ
        player.tick(old)
        assertEquals(listOf(Triple("start", key, 0)), writes)
        val seekOffset = 43 // Separator after the word at 42.
        val newSettings = SynthesisOptions(25, 760)
        player.changeSettings(newSettings)
        val seek = player.seek(key, seekOffset)
        assertEquals(42, player.state.audibleWord)
        assertEquals(Triple("pause", key, 42), writes.last())
        assertTrue(track.accepted.isEmpty())
        player.tick(old)
        assertTrue(track.accepted.isEmpty())
        assertEquals(1, opens)
        repeat(510) { player.tick(seek) }
        val expected = ShortArray(interval)
        val positions = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, 42))
            .read(newSettings, expected).wordPositions
        assertEquals(expected.toList(), track.accepted.take(interval))
        val finalWord = positions.last().sourceStart
        track.head = interval - 1
        player.tick(seek)
        assertEquals(listOf(Triple("start", key, 0), Triple("pause", key, 42)), writes)
        track.head++
        player.tick(seek)
        assertEquals(Triple("pause", key, finalWord), writes.last())
        assertEquals(finalWord, player.state.audibleWord)
        // Stale seek for another chapter while key is actively playing is ignored without disturbing playback
        val activeState = player.state
        val saved = writes.toList()
        player.seek(destination, 1, requestId = 17)
        assertEquals(activeState.copy(completedSeekId = 17), player.state)
        assertEquals(saved, writes)
    }

    @Test fun settingsEditAtNineSecondsLeavesTheOriginalCheckpointInterval() {
        text = "E ".repeat(100)
        player.restore(PlaybackState(settings = settings))
        val session = player.play(key)
        repeat(510) { player.tick(session) }
        track.head = 9 * DEFAULT_SAMPLE_RATE_HZ
        player.tick(session)
        val before = player.state
        val updated = SynthesisOptions(25, 710)
        player.changeSettings(updated)
        assertEquals(before.copy(settings = updated), player.state)
        track.head = 10 * DEFAULT_SAMPLE_RATE_HZ - 1
        player.tick(session)
        assertEquals(listOf(Triple("start", key, 0)), writes)
        track.head++
        player.tick(session)
        assertEquals(listOf(Triple("start", key, 0), Triple("pause", key, 40)), writes)
        assertEquals(1, opens)
        assertEquals(0, abandoned)
    }

    @Test fun pausedSeekStartsTheNewIntervalOnResume() {
        text = "E ".repeat(100)
        player.restore(PlaybackState(settings = settings))
        val old = player.play(key)
        repeat(510) { player.tick(old) }
        track.head = 9 * DEFAULT_SAMPLE_RATE_HZ
        player.pause()
        player.seek(key, 42)
        assertEquals(Triple("pause", key, 42), writes.last())
        val saved = writes.toList()
        player.tick(old)
        assertEquals(saved, writes)
        assertEquals(Phase.Paused, player.state.phase)

        val resumed = player.play(key)
        repeat(510) { player.tick(resumed) }
        track.head = 10 * DEFAULT_SAMPLE_RATE_HZ - 1
        player.tick(resumed)
        assertEquals(saved + Triple("start", key, 42), writes)
        track.head++
        player.tick(resumed)
        assertEquals(Triple("pause", key, 82), writes.last())
    }

    @Test fun settingReadStatusCreatesReadStateAndClearsPartialBookmarks() {
        val partial = ChapterKey("book", "partial")
        val history = PlaybackState(lastPlayed = partial, bookmarks = mapOf(partial to 5))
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
        val session = player.play(key)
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
        assertNull(player.state.activeChapter)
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
        player.restore(PlaybackState(bookmarks = mapOf(other to 5)))
        val session = player.play(key)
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
        assertEquals(key, player.state.activeChapter)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(mapOf(key to 0), player.state.bookmarks)
        assertTrue(player.state.readChapters.isEmpty())
        assertTrue(track.events.all { it == "head" })
        assertEquals(listOf(other to true, other to false), readEdits)
    }

    @Test fun playingSeekByRewindsFromAudibleWordFlushesAudioAndResetsCheckpointInterval() {
        // Each "E " is 8 units = 480 ms at 20 WPM. 100 words span 48 seconds.
        text = "E ".repeat(100)
        player.restore(PlaybackState(settings = settings))
        val old = player.play(key)
        val interval = 10 * DEFAULT_SAMPLE_RATE_HZ
        repeat(510) { player.tick(old) }
        // Advance audible head to 9s (word index 18 at offset 36, while stream has buffered further ahead).
        track.head = 9 * DEFAULT_SAMPLE_RATE_HZ
        player.tick(old)
        assertEquals(36, player.state.audibleWord)
        assertEquals(listOf(Triple("start", key, 0)), writes)

        // Change WPM to 40 (8 units = 240ms) before seeking back 2.4s (10 words: 18 -> 8, offset 16).
        val faster = SynthesisOptions(40, 760)
        player.changeSettings(faster)
        val sought = player.seekBy(key, (-2400).milliseconds)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(16, player.state.audibleWord)
        assertEquals(16, player.state.bookmarks[key])
        assertEquals(Triple("pause", key, 16), writes.last())
        assertTrue(track.accepted.isEmpty())
        assertEquals(1, opens)
        // Old session ticks are ignored.
        player.tick(old)
        assertTrue(track.accepted.isEmpty())

        // Resumed audio matches fresh render at the target word and new settings, with a fresh 10s interval.
        repeat(510) { player.tick(sought) }
        val expected = ShortArray(interval)
        val positions = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, 16))
            .read(faster, expected).wordPositions
        assertEquals(expected.toList(), track.accepted.take(interval))
        val finalWord = positions.last().sourceStart
        track.head = interval - 1
        player.tick(sought)
        assertEquals(listOf(Triple("start", key, 0), Triple("pause", key, 16)), writes)
        track.head++
        player.tick(sought)
        assertEquals(Triple("pause", key, finalWord), writes.last())
        assertEquals(finalWord, player.state.audibleWord)
    }

    @Test fun playingSeekByHandlesForwardSeekClampingRapidRepeatsAndUnsavedProgress() {
        // Leading emoji + 20 "E " words (offsets 3, 5, ..., 41; each 8 units = 480ms at 20 WPM).
        text = "😀 " + "E ".repeat(20)
        player.restore(PlaybackState(settings = settings))
        val session = player.play(key)
        repeat(100) { player.tick(session) }
        track.head = 1
        player.tick(session)
        assertEquals(3, player.state.audibleWord)

        // Forward 4.8s at 20 WPM -> +10 words (offset 23).
        val forward = player.seekBy(key, 4800.milliseconds)
        assertEquals(23, player.state.audibleWord)
        assertEquals(23, player.state.bookmarks[key])
        assertEquals(Phase.Playing, player.state.phase)

        // Two rapid backward seeks before head advances: 23 -> 19 -> 15 (-960ms = -2 words each).
        player.seekBy(key, (-960).milliseconds)
        assertEquals(19, player.state.audibleWord)
        rejectCheckpoint = true
        val secondBack = player.seekBy(key, (-960).milliseconds)
        assertEquals(15, player.state.audibleWord)
        assertEquals(15, player.state.bookmarks[key])
        assertEquals(setOf(key), player.state.unsavedChapters)
        assertEquals(Phase.Playing, player.state.phase)

        // Clamping past chapter start -> first playable word (offset 3), still playing despite failed checkpoint.
        val startClamped = player.seekBy(key, (-15).seconds)
        assertEquals(3, player.state.audibleWord)
        assertEquals(3, player.state.bookmarks[key])
        assertEquals(setOf(key), player.state.unsavedChapters)

        // Clamping past chapter end -> last playable word (offset 41), recovers checkpoint, then finishes cleanly.
        rejectCheckpoint = false
        val endClamped = player.seekBy(key, 60.seconds)
        assertEquals(41, player.state.audibleWord)
        assertEquals(41, player.state.bookmarks[key])
        assertTrue(player.state.unsavedChapters.isEmpty())
        player.tick(forward)
        player.tick(secondBack)
        player.tick(startClamped)
        assertTrue(track.accepted.isEmpty())
        repeat(25) { player.tick(endClamped) }
        val lastFrames = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, 41))
            .read(settings, ShortArray(24000)).framesWritten
        track.head = lastFrames
        player.tick(endClamped)
        assertEquals(Phase.Paused, player.state.phase)
        assertTrue(key in player.state.readChapters)
        assertNull(player.state.bookmarks[key])
    }

    @Test fun pausedSeekByRespectsWpmClampsPreservesUnreadAndReadStatusAndHandlesFailures() {
        // Leading emoji + 10 "E " words (offsets 3, 5, ..., 21).
        text = "😀 " + "E ".repeat(10)
        val previous = ChapterKey("book", "previous")

        // Unread chapter: backward seek clamping to first word is a no-op (stays unread, no Room write).
        player.restore(PlaybackState(lastPlayed = previous, settings = settings))
        player.seekBy(key, (-15).seconds)
        assertEquals(Phase.Paused, player.state.phase)
        assertNull(player.state.bookmarks[key])
        assertNull(player.state.passage)
        assertTrue(writes.isEmpty())
        assertEquals(0, opens)

        // Read chapter: backward seek clamping to first word also stays read without writing.
        player.restore(PlaybackState(lastPlayed = previous, readChapters = setOf(key), settings = settings))
        player.seekBy(key, (-15).seconds)
        assertTrue(key in player.state.readChapters)
        assertNull(player.state.bookmarks[key])
        assertTrue(writes.isEmpty())

        // Read chapter: forward seek past first word bookmarks target, clears read status, preserves lastPlayed.
        // At 10 WPM, 8 units = 960ms -> +1920ms advances 2 words (3 -> 7).
        player.changeSettings(SynthesisOptions(10, 600))
        player.seekBy(key, 1920.milliseconds)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(7, player.state.bookmarks[key])
        assertEquals(WordRange(7, 8), player.state.passage?.word)
        assertFalse(key in player.state.readChapters)
        assertEquals(previous, player.state.lastPlayed)
        assertEquals(Triple("pause", key, 7), writes.last())
        assertEquals(0, opens)

        // At 40 WPM, 8 units = 240ms -> +960ms advances 4 words (7 -> 15).
        player.changeSettings(SynthesisOptions(40, 600))
        player.seekBy(key, 960.milliseconds)
        assertEquals(15, player.state.bookmarks[key])
        assertEquals(WordRange(15, 16), player.state.passage?.word)

        // Failed checkpoint while paused keeps in-memory bookmark and marks unsaved; clamping to start still updates bookmark.
        rejectCheckpoint = true
        player.seekBy(key, (-15).seconds)
        assertEquals(3, player.state.bookmarks[key])
        assertEquals(WordRange(3, 4), player.state.passage?.word)
        assertEquals(setOf(key), player.state.unsavedChapters)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(0, opens)

        // Next play starts at the sought word and clears unsavedChapters once audio starts.
        rejectCheckpoint = false
        val resumed = player.play(key)
        player.tick(resumed)
        track.head = 1
        player.tick(resumed)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(3, player.state.audibleWord)
        assertEquals(Triple("start", key, 3), writes.last())
        assertTrue(player.state.unsavedChapters.isEmpty())

        // Forward past end while paused clamps to last playable word without marking read.
        player.pause()
        player.seekBy(key, 60.seconds)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(21, player.state.bookmarks[key])
        assertFalse(key in player.state.readChapters)
    }

    @Test fun seekByOnEmptyChapterAndStartingPhaseResolvesCleanly() {
        // Empty/unplayable chapter while paused and starting does not crash or corrupt state.
        text = "😀?!"
        player.seekBy(key, (-15).seconds)
        assertEquals(Phase.Paused, player.state.phase)
        assertNull(player.state.bookmarks[key])
        assertNull(player.state.startupError)
        val emptySession = player.play(key)
        player.seekBy(key, (-15).seconds)
        repeat(3) { player.tick(emptySession) }
        assertEquals(Phase.Paused, player.state.phase)
        assertNull(player.state.startupError)

        // Starting phase before first audio frame: seeks cleanly and keeps lastPlayed until audio advances.
        text = "E ".repeat(20)
        val previous = ChapterKey("book", "previous")
        player.restore(PlaybackState(lastPlayed = previous, bookmarks = mapOf(key to 10), settings = settings))
        val starting = player.play(key)
        val rewound = player.seekBy(key, (-960).milliseconds) // 2 words back: 10 -> 6
        assertEquals(Phase.Starting, player.state.phase)
        assertEquals(6, player.state.bookmarks[key])
        assertEquals(previous, player.state.lastPlayed)
        player.tick(starting)
        assertTrue(track.accepted.isEmpty())
        player.tick(rewound)
        track.head = 1
        player.tick(rewound)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(6, player.state.audibleWord)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(Triple("start", key, 6), writes.last())
    }

    @Test fun seekByDuringStartingAfterFailedCompletionSaveAnchorsAtBookmark() {
        // 10 "E " words (offsets 0, 2, ..., 18; each 8 units = 480ms at 20 WPM).
        text = "E ".repeat(10)
        player.restore(PlaybackState(settings = settings))
        val session = player.play(key)
        repeat(250) { player.tick(session) }
        val totalFrames = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(300_000)).framesWritten
        // Reach final frame with rejected completion save: passage stays at last word (18) while bookmark stays at 0.
        rejectRead = true
        track.head = totalFrames
        player.tick(session)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(StartupError.CompletionSaveFailed, player.state.startupErrorFor(key))
        assertEquals(0, player.state.bookmarks[key])
        assertEquals(18, player.state.audibleWord)

        // Reopen playback (Phase.Starting) and seek forward 960ms (+2 words) before first tick:
        // must anchor at bookmark 0 (0 -> 4), not stale last word 18.
        rejectRead = false
        val restarted = player.play(key)
        assertEquals(Phase.Starting, player.state.phase)
        val sought = player.seekBy(key, 960.milliseconds)
        assertEquals(Phase.Starting, player.state.phase)
        assertEquals(4, player.state.bookmarks[key])
        assertEquals(4, player.state.audibleWord)
        player.tick(restarted)
        assertTrue(track.accepted.isEmpty())
        player.tick(sought)
        track.head = 1
        player.tick(sought)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(4, player.state.audibleWord)
        assertEquals(Triple("start", key, 4), writes.last())
    }

    @Test fun completedWordAdvancesAtMarkEndAcrossMultiWordAndPartialBuffers() {
        // At 48 kHz, 20 WPM: 1 unit = 2880 frames.
        // E = 1u (2880), gap 7u (20160) -> TTTT starts at 8u (23040), TTTT = 21u (60480),
        // gap 7u (20160) -> A starts at 36u (103680), A = 5u (14400) -> EOF at 41u (118080).
        text = "E TTTT A"
        val e = WordRange(0, 1)
        val tttt = WordRange(2, 6)
        val a = WordRange(7, 8)
        // Small buffer so TTTT spans multiple RenderQueue reads.
        track.bufferSizeFrames = 16000
        player.restore(PlaybackState(settings = settings))
        val session = player.play(key)
        repeat(200) { player.tick(session) }
        assertEquals(ChapterPassage(key, text, e, null), player.state.passage)

        // Word 0 starts playing: audible but not yet completed.
        track.head = 1
        player.tick(session)
        assertEquals(ChapterPassage(key, text, e, null), player.state.passage)
        track.head = 2879
        player.tick(session)
        assertEquals(ChapterPassage(key, text, e, null), player.state.passage)

        // Word 0 finishes its final mark: completedWord updates immediately while word stays E.
        track.head = 2880
        player.tick(session)
        assertEquals(ChapterPassage(key, text, e, e), player.state.passage)

        // End of inter-word gap: still E, completed E.
        track.head = 23040
        player.tick(session)
        assertEquals(ChapterPassage(key, text, e, e), player.state.passage)

        // Word 1 (TTTT) starts playing across partial buffers: word becomes TTTT, completedWord stays E.
        track.head = 23041
        player.tick(session)
        assertEquals(ChapterPassage(key, text, tttt, e), player.state.passage)
        track.head = 50000 // Mid-word across buffer boundaries.
        player.tick(session)
        assertEquals(ChapterPassage(key, text, tttt, e), player.state.passage)
        track.head = 23040 + 60480 - 1
        player.tick(session)
        assertEquals(ChapterPassage(key, text, tttt, e), player.state.passage)

        // Word 1 finishes its final mark.
        track.head = 23040 + 60480
        player.tick(session)
        assertEquals(ChapterPassage(key, text, tttt, tttt), player.state.passage)

        // Final word starts playing: concealed until final mark finishes.
        track.head = 103681
        player.tick(session)
        assertEquals(ChapterPassage(key, text, a, tttt), player.state.passage)
        track.head = 118079
        player.tick(session)
        assertEquals(ChapterPassage(key, text, a, tttt), player.state.passage)

        // Final frame completes the final word and finishes the chapter, retaining completed passage.
        track.head = 118080
        player.tick(session)
        assertEquals(Phase.Paused, player.state.phase)
        assertTrue(key in player.state.readChapters)
        assertNull(player.state.bookmarks[key])
        assertEquals(ChapterPassage(key, text, a, a), player.state.passage)
    }

    @Test fun midWordPauseConcealsIncompleteWordAndResumeReplaysCleanly() {
        // E(0..1) = 2880 frames, gap = 20160 -> TTTT(2..6) starts at 23040, frameCount = 60480 -> end at 83520.
        // A(7..8) starts at 103680, frameCount = 14400.
        text = "E TTTT A"
        val e = WordRange(0, 1)
        val tttt = WordRange(2, 6)
        track.bufferSizeFrames = 120000
        player.restore(PlaybackState(settings = settings))
        val session = player.play(key)
        repeat(200) { player.tick(session) }

        // Advance into TTTT mid-word (before its mark-end at 83520) and pause.
        track.head = 40000
        player.pause()
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(tttt.start, player.state.bookmarks[key])
        assertEquals(ChapterPassage(key, text, tttt, e), player.state.passage)

        // Resume replays TTTT from its first mark with completedWord still initialized to E.
        val resumed = player.play(key)
        repeat(200) { player.tick(resumed) }
        assertEquals(ChapterPassage(key, text, tttt, e), player.state.passage)
        track.head = 1
        player.tick(resumed)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(ChapterPassage(key, text, tttt, e), player.state.passage)
        track.head = 60479
        player.tick(resumed)
        assertEquals(ChapterPassage(key, text, tttt, e), player.state.passage)
        track.head = 60480
        player.tick(resumed)
        assertEquals(ChapterPassage(key, text, tttt, tttt), player.state.passage)

        // Pausing during the 7-unit inter-word gap after TTTT finishes keeps existing bookmark semantics
        // (bookmarks audibleWord = TTTT) and retains completedWord = TTTT while paused.
        track.head = 60480 + 5000
        player.pause()
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(tttt.start, player.state.bookmarks[key])
        assertEquals(ChapterPassage(key, text, tttt, tttt), player.state.passage)

        // Resuming from that bookmark replays TTTT with completedWord reset to E until TTTT completes again.
        val resumedAgain = player.play(key)
        repeat(200) { player.tick(resumedAgain) }
        assertEquals(ChapterPassage(key, text, tttt, e), player.state.passage)
        track.head = 1
        player.tick(resumedAgain)
        assertEquals(ChapterPassage(key, text, tttt, e), player.state.passage)
        track.head = 60480
        player.tick(resumedAgain)
        assertEquals(ChapterPassage(key, text, tttt, tttt), player.state.passage)
    }

    @Test fun speedChangeMidBufferUpdatesMarkEndTimingAtomically() {
        text = "E EE T"
        val e = WordRange(0, 1)
        val ee = WordRange(2, 4)
        val t = WordRange(5, 6)
        val original = SynthesisOptions(20, 600) // 2880 frames/unit
        val faster = SynthesisOptions(40, 700)   // 1440 frames/unit
        val old = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(original, ShortArray(100000))
        val eeStart = old.wordPositions[1].frameOffset // 8 * 2880 = 23040

        // Case 1: 0 frames of EE submitted when WPM changes -> EE and T re-render at 40 WPM.
        player.restore(PlaybackState(settings = original))
        track.bufferSizeFrames = 100000
        track.acceptThrough = eeStart
        val s1 = player.play(key)
        repeat(100) { player.tick(s1) }
        track.head = 1
        player.tick(s1)
        player.changeSettings(faster)
        track.acceptThrough = Int.MAX_VALUE
        repeat(110) { player.tick(s1) }

        // E still finishes at 20 WPM (2880).
        track.head = 2879
        player.tick(s1)
        assertEquals(ChapterPassage(key, text, e, null), player.state.passage)
        track.head = 2880
        player.tick(s1)
        assertEquals(ChapterPassage(key, text, e, e), player.state.passage)

        // EE (5 units) finishes at 40 WPM (5 * 1440 = 7200 frames after eeStart).
        val eeEndFast = eeStart + 5 * 1440
        track.head = eeEndFast - 1
        player.tick(s1)
        assertEquals(ChapterPassage(key, text, ee, e), player.state.passage)
        track.head = eeEndFast
        player.tick(s1)
        assertEquals(ChapterPassage(key, text, ee, ee), player.state.passage)

        // T (3 units) starts after 7-unit gap at 40 WPM and finishes at 40 WPM.
        val tStartFast = eeEndFast + 7 * 1440
        val tEndFast = tStartFast + 3 * 1440
        track.head = tEndFast - 1
        player.tick(s1)
        assertEquals(ChapterPassage(key, text, t, ee), player.state.passage)
        track.head = tEndFast
        player.tick(s1)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(ChapterPassage(key, text, t, t), player.state.passage)

        // Case 2: 1 frame of EE already submitted -> EE keeps 20 WPM mark-end, T uses 40 WPM mark-end.
        player.restore(PlaybackState(settings = original))
        track.bufferSizeFrames = 100000
        track.acceptThrough = eeStart + 1
        val s2 = player.play(key)
        repeat(100) { player.tick(s2) }
        track.head = 1
        player.tick(s2)
        player.changeSettings(faster)
        track.acceptThrough = Int.MAX_VALUE
        repeat(110) { player.tick(s2) }

        val eeEndSlow = eeStart + 5 * 2880
        track.head = eeEndSlow - 1
        player.tick(s2)
        assertEquals(ChapterPassage(key, text, ee, e), player.state.passage)
        track.head = eeEndSlow
        player.tick(s2)
        assertEquals(ChapterPassage(key, text, ee, ee), player.state.passage)

        val tStartAfterSlowEe = eeEndSlow + 7 * 2880
        val tEndAfterSlowEe = tStartAfterSlowEe + 3 * 1440
        track.head = tEndAfterSlowEe - 1
        player.tick(s2)
        assertEquals(ChapterPassage(key, text, t, ee), player.state.passage)
        track.head = tEndAfterSlowEe
        player.tick(s2)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(ChapterPassage(key, text, t, t), player.state.passage)
    }

    @Test fun seekSeekByPreviewAndBookmarkRestoreInitializeCompletedWordToPrecedingWord() {
        text = "😀 ! Alpha Beta Gamma"
        val alpha = WordRange(text.indexOf("Alpha"), text.indexOf("Alpha") + 5)
        val beta = WordRange(text.indexOf("Beta"), text.indexOf("Beta") + 4)
        val gamma = WordRange(text.indexOf("Gamma"), text.indexOf("Gamma") + 5)
        player.restore(PlaybackState(settings = settings))

        // preview() sets completedWord to preceding word (or null for first playable word even after leading emoji).
        assertEquals(ChapterPassage(key, text, alpha, null), player.preview(key, 0))
        assertEquals(ChapterPassage(key, text, alpha, null), player.preview(key, alpha.start + 2))
        assertEquals(ChapterPassage(key, text, beta, alpha), player.preview(key, beta.start))
        assertEquals(ChapterPassage(key, text, gamma, beta), player.preview(key, gamma.start + 1))

        // Paused seek resets completedWord consistently.
        player.seek(key, gamma.start)
        assertEquals(ChapterPassage(key, text, gamma, beta), player.state.passage)
        player.seek(key, alpha.start)
        assertEquals(ChapterPassage(key, text, alpha, null), player.state.passage)

        // Paused seekBy resets completedWord consistently.
        player.seekBy(key, 60.seconds) // Clamp to Gamma.
        assertEquals(ChapterPassage(key, text, gamma, beta), player.state.passage)
        player.seekBy(key, (-60).seconds) // Clamp to Alpha.
        assertEquals(ChapterPassage(key, text, alpha, null), player.state.passage)

        // Playing seek backward and forward resets completedWord and conceals sought word until completed.
        val session = player.play(key)
        repeat(100) { player.tick(session) }
        track.head = 1
        player.tick(session)
        assertEquals(ChapterPassage(key, text, alpha, null), player.state.passage)

        // Preview during active playback does not disturb stream state.
        assertEquals(ChapterPassage(key, text, gamma, beta), player.preview(key, gamma.start))

        val soughtBeta = player.seek(key, beta.start)
        assertEquals(ChapterPassage(key, text, beta, alpha), player.state.passage)
        repeat(200) { player.tick(soughtBeta) }
        val betaFrames = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, beta.start))
            .read(settings, ShortArray(1)).wordPositions.single().frameCount
        track.head = betaFrames - 1
        player.tick(soughtBeta)
        assertEquals(ChapterPassage(key, text, beta, alpha), player.state.passage)
        track.head = betaFrames
        player.tick(soughtBeta)
        assertEquals(ChapterPassage(key, text, beta, beta), player.state.passage)

        // Playing seekBy backward to Alpha resets completedWord to null.
        val soughtAlpha = player.seekBy(key, (-60).seconds)
        assertEquals(ChapterPassage(key, text, alpha, null), player.state.passage)
        repeat(200) { player.tick(soughtAlpha) }
        track.head = 1
        player.tick(soughtAlpha)
        assertEquals(ChapterPassage(key, text, alpha, null), player.state.passage)
        player.pause()

        // Cold bookmark restore initializes completedWord to preceding word on play.
        player.restore(PlaybackState(bookmarks = mapOf(key to gamma.start), settings = settings))
        val restored = player.play(key)
        repeat(200) { player.tick(restored) }
        assertEquals(ChapterPassage(key, text, gamma, beta), player.state.passage)
        track.head = 1
        player.tick(restored)
        assertEquals(ChapterPassage(key, text, gamma, beta), player.state.passage)
    }

    @Test fun chapterCompletionWithFractionalUnitsRetainsPassageAndResetsOnReplayOrExplicitStatusEdit() {
        // Fractional unitSamples: 23 WPM at 48 kHz -> 2504.3478... frames/unit.
        text = "E T"
        val e = WordRange(0, 1)
        val t = WordRange(2, 3)
        val fractional = SynthesisOptions(23, 600)
        val totalFrames = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(fractional, ShortArray(100000)).framesWritten

        player.restore(PlaybackState(settings = fractional))
        val session = player.play(key)
        repeat(100) { player.tick(session) }
        track.head = totalFrames
        player.tick(session)

        // No successor: chapter completes, marked read, bookmark cleared, completed passage retained.
        assertEquals(Phase.Paused, player.state.phase)
        assertTrue(key in player.state.readChapters)
        assertNull(player.state.bookmarks[key])
        assertEquals(ChapterPassage(key, text, t, t), player.state.passage)

        // Replaying from finished state starts cleanly at word 0 with completedWord = null.
        val replay = player.play(key)
        repeat(100) { player.tick(replay) }
        assertEquals(ChapterPassage(key, text, e, null), player.state.passage)
        track.head = 1
        player.tick(replay)
        assertEquals(ChapterPassage(key, text, e, null), player.state.passage)

        // Pausing right at EOF also completes chapter and retains the completed passage.
        track.head = totalFrames
        player.pause()
        assertEquals(Phase.Paused, player.state.phase)
        assertTrue(key in player.state.readChapters)
        assertEquals(ChapterPassage(key, text, t, t), player.state.passage)

        // Explicit mark unread/read clears passage so UI falls back to preview(..., 0) with completedWord = null.
        player.setRead(key, false)
        assertNull(player.state.passage)
        assertEquals(ChapterPassage(key, text, e, null), player.preview(key, 0))

        // Finish again and verify paused seekBy backward to first word clears retained completed passage without bookmarking.
        val third = player.play(key)
        repeat(100) { player.tick(third) }
        track.head = totalFrames
        player.tick(third)
        assertEquals(ChapterPassage(key, text, t, t), player.state.passage)
        player.seekBy(key, (-10).seconds)
        assertNull(player.state.passage)
        assertNull(player.state.bookmarks[key])
        assertTrue(key in player.state.readChapters)
        assertEquals(ChapterPassage(key, text, e, null), player.preview(key, 0))
    }

    @Test fun chapterCompletionWithSuccessorAdvancesToSuccessorAndResetsCompletedWord() {
        restoreBook() // destination has bookmark at 5 ("E 😀 E T" -> word 1, preceded by word 0 at 0..1).
        val frames = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(100000)).framesWritten
        val session = player.play(key)
        repeat(100) { player.tick(session) }
        track.head = frames
        val next = player.tick(session)
        assertEquals(destination, player.state.activeChapter)
        assertNull(player.state.passage)
        repeat(100) { player.tick(next) }
        assertEquals(ChapterPassage(destination, text, WordRange(5, 6), WordRange(0, 1)), player.state.passage)
    }

    @Test fun textModeRestoresUpdatesImmediatelyAndLeavesPlaybackAndAudioUnchanged() {
        val emissions = mutableListOf<PlaybackState>()
        val observed = PlaybackController(
            { text },
            object : AudioDevice {
                override fun acquireFocus() = grantsFocus
                override fun abandonFocus() { abandoned++ }
                override fun open(): PcmOutput {
                    opens++
                    return track.apply { head = 0; accepted.clear() }
                }
            },
            reading = reading,
            lookupBook = { book },
            changed = { emissions += it }
        )

        observed.restore(ReadingSnapshot(lastPlayed = key), settings = settings, textMode = PlaybackTextMode.CompletedWords)
        assertEquals(PlaybackTextMode.CompletedWords, observed.state.textMode)

        // Setting the same text mode is a no-op and does not emit duplicate state.
        val countBeforeNoOp = emissions.size
        val noOpGeneration = observed.changeTextMode(PlaybackTextMode.CompletedWords)
        assertEquals(countBeforeNoOp, emissions.size)

        // Start playback and partially write the first buffer so a re-render would be observable
        // if synthesis settings had changed (different phase/samples or re-seeking).
        val expected = ShortArray(100000)
        val totalFrames = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, expected).framesWritten
        val session = observed.play(key)
        assertNotEquals(noOpGeneration, session)
        track.acceptThrough = 997
        observed.tick(session)
        track.head = 1
        observed.tick(session)
        assertEquals(Phase.Playing, observed.state.phase)

        // Switching text mode mid-playback updates state without changing generation, phase,
        // bookmarks, flush count, or rendered PCM frames.
        assertEquals(session, observed.changeTextMode(PlaybackTextMode.Hidden))
        assertEquals(PlaybackTextMode.Hidden, observed.state.textMode)
        assertEquals(Phase.Playing, observed.state.phase)
        assertEquals(settings, observed.state.settings)
        assertEquals(mapOf(key to 0), observed.state.bookmarks)
        assertFalse("flush" in track.events)

        track.acceptThrough = Int.MAX_VALUE
        repeat(100) { observed.tick(session) }
        assertEquals(expected.take(totalFrames), track.accepted.take(totalFrames))

        // Text mode survives seek, pause, and chapter completion.
        observed.seek(key, 5)
        assertEquals(PlaybackTextMode.Hidden, observed.state.textMode)
        observed.pause()
        assertEquals(PlaybackTextMode.Hidden, observed.state.textMode)
        assertEquals(session + 2, observed.changeTextMode(PlaybackTextMode.FullText))
        assertEquals(PlaybackTextMode.FullText, observed.state.textMode)

        assertEquals(session + 2, observed.changeTextMode(PlaybackTextMode.CompletedWords))
        val completionSession = observed.play(destination)
        repeat(100) { observed.tick(completionSession) }
        track.head = totalFrames
        observed.tick(completionSession)
        assertEquals(Phase.Paused, observed.state.phase)
        assertTrue(destination in observed.state.readChapters)
        assertEquals(PlaybackTextMode.CompletedWords, observed.state.textMode)
    }

    @Test fun autoContinueStartupFailureTagsFromAutoContinueWhileExplicitPlayDoesNot() {
        book = Book("book", "Title", listOf(Chapter("one", "One", text.length), Chapter("two", "Two", text.length)))
        val totalFrames = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(100000)).framesWritten
        player.changeSettings(settings)

        // Explicit play failure on skipped chapter has fromAutoContinue = false.
        grantsFocus = false
        player.play(skipped)
        assertEquals(StartupError.FocusDenied, player.state.startupErrorFor(skipped))
        assertEquals(false, player.state.startupError?.fromAutoContinue)

        // Play chapter one to completion and deny focus for automatic continuation to chapter two.
        grantsFocus = true
        val session = player.play(key)
        repeat(100) { player.tick(session) }
        track.head = 1
        player.tick(session)
        assertEquals(key, player.state.lastPlayed)
        grantsFocus = false
        track.head = totalFrames
        player.tick(session)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(StartupError.FocusDenied, player.state.startupErrorFor(skipped))
        assertEquals(true, player.state.startupError?.fromAutoContinue)
    }

    @Test fun seekAndSeekByPreserveAutoContinueFlagOnStartupFailure() {
        book = Book("book", "Title", listOf(Chapter("one", "One", text.length), Chapter("two", "Two", text.length)))
        val totalFrames = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
            .read(settings, ShortArray(100000)).framesWritten
        player.changeSettings(settings)

        fun startAutoContinueToSkipped() {
            rejectStart = false
            track.failStart = false
            player.restore(PlaybackState(settings = settings))
            val session = player.play(key)
            repeat(100) { player.tick(session) }
            track.head = 1
            player.tick(session)
            track.head = totalFrames
            val auto = player.tick(session)
            assertEquals(skipped, player.state.activeChapter)
            assertEquals(Phase.Starting, player.state.phase)
            assertEquals(key, player.state.lastPlayed)
            // Feed first word without advancing head so observe() can run on seek/seekBy.
            player.tick(auto)
            assertEquals(Phase.Starting, player.state.phase)
        }

        // 1. seek() observation failure during auto-continue preserves fromAutoContinue = true.
        startAutoContinueToSkipped()
        rejectStart = true
        track.head = 1
        player.seek(skipped, 0)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(StartupError.PlaybackFailed, player.state.startupErrorFor(skipped))
        assertEquals(true, player.state.startupError?.fromAutoContinue)

        // 2. seek() active-track exception during auto-continue preserves fromAutoContinue = true.
        startAutoContinueToSkipped()
        track.failStart = true
        player.seek(skipped, 0)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(StartupError.PlaybackFailed, player.state.startupErrorFor(skipped))
        assertEquals(true, player.state.startupError?.fromAutoContinue)

        // 3. seekBy() observation failure during auto-continue preserves fromAutoContinue = true.
        startAutoContinueToSkipped()
        rejectStart = true
        track.head = 1
        player.seekBy(skipped, (-15).seconds)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(StartupError.PlaybackFailed, player.state.startupErrorFor(skipped))
        assertEquals(true, player.state.startupError?.fromAutoContinue)

        // 4. seekBy() active-track exception during auto-continue preserves fromAutoContinue = true.
        startAutoContinueToSkipped()
        track.failStart = true
        player.seekBy(skipped, (-15).seconds)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(key, player.state.lastPlayed)
        assertEquals(StartupError.PlaybackFailed, player.state.startupErrorFor(skipped))
        assertEquals(true, player.state.startupError?.fromAutoContinue)

        // 5. Established playback after auto-continue succeeds clears fromAutoContinue back to false.
        startAutoContinueToSkipped()
        track.head = 1
        track.failStart = true
        player.seek(skipped, 0)
        assertEquals(Phase.Paused, player.state.phase)
        assertEquals(skipped, player.state.lastPlayed)
        assertEquals(StartupError.PlaybackFailed, player.state.startupErrorFor(skipped))
        assertEquals(false, player.state.startupError?.fromAutoContinue)
    }

    @Test fun resetBookProgressPausesActiveBookClearsOnlyTargetBookAndHandlesPersistenceFailure() {
        val otherBook = ChapterKey("other", "01")
        val otherRead = ChapterKey("other", "02")
        player.restore(
            PlaybackState(
                lastPlayed = key,
                bookmarks = mapOf(destination to 5, otherBook to 3),
                readChapters = setOf(skipped, otherRead),
                settings = settings,
            ),
        )
        val session = player.play(key)
        repeat(30) { player.tick(session) }
        track.head = 1
        player.tick(session)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(key, player.state.activeChapter)

        // Failed persistence pauses the active book without wiping in-memory state.
        rejectReset = true
        assertFailsWith<IllegalStateException> { player.resetBookProgress(key.book) }
        assertEquals(Phase.Paused, player.state.phase)
        assertNull(player.state.activeChapter)
        assertEquals(key, player.state.lastPlayed)
        assertTrue(skipped in player.state.readChapters)
        assertTrue(resetBooks.isEmpty())

        // Successful reset clears bookmarks, readChapters, unsavedChapters, lastPlayed, passage, startupError for book only.
        rejectReset = false
        rejectCheckpoint = true
        player.seek(destination, 5)
        assertTrue(destination in player.state.unsavedChapters)
        rejectCheckpoint = false

        player.resetBookProgress(key.book)
        assertEquals(listOf(key.book), resetBooks)
        assertNull(player.state.lastPlayed)
        assertNull(player.state.passage)
        assertNull(player.state.startupError)
        assertEquals(mapOf(otherBook to 3), player.state.bookmarks)
        assertEquals(setOf(otherRead), player.state.readChapters)
        assertTrue(player.state.unsavedChapters.isEmpty())

        // Resetting a non-playing book leaves playback on another book running uninterrupted.
        val otherSession = player.play(otherBook)
        repeat(30) { player.tick(otherSession) }
        track.head = 1
        player.tick(otherSession)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(otherBook, player.state.activeChapter)

        player.restoreRepaired(ReadingSnapshot(bookmarks = mapOf(key to 2), readChapters = setOf(skipped)))
        player.resetBookProgress(key.book)
        assertEquals(Phase.Playing, player.state.phase)
        assertEquals(otherBook, player.state.activeChapter)
        assertEquals(otherBook, player.state.lastPlayed)
        assertNull(player.state.bookmarks[key])
        assertFalse(skipped in player.state.readChapters)
    }

    private class FakeOutput : PcmOutput {
        override var bufferSizeFrames = 24000
        var rejectWrites = false
        var blockWrites = false
        var acceptThrough = Int.MAX_VALUE
        var failStart = false
        var head = 0
        var prefix = 0L
        private val counter = PlaybackHead()
        val events = mutableListOf<String>()
        val accepted = mutableListOf<Short>()
        override fun playedFrames(): Long { events += "head"; return counter.sample((prefix + head).toInt()) - prefix }
        override fun write(samples: ShortArray, offset: Int, length: Int): Int {
            if (rejectWrites) return -1
            if (blockWrites) return 0
            val count = minOf(length, 997, acceptThrough - accepted.size)
            accepted.addAll(samples.slice(offset until offset + count))
            return count
        }
        override fun start() {
            check(!failStart)
            if (flushed) accepted.clear()
            flushed = false
        }
        override fun pause() { events += "pause" }
        override fun flush() { events += "flush"; head = 0; prefix = 0; counter.reset(); flushed = true }
        private var flushed = false
        override fun close() { events += "close" }
    }
}
