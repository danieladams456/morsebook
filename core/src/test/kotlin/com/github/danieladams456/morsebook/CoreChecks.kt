package com.github.danieladams456.morsebook

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class CoreChecks {
    private val options = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ)
    private val unit = 2880

    @org.junit.Test
    fun seeksReuseTheStreamAndResetSynthesisEvenAtEof() {
        val text = "😀 ! E, T-don’t! "
        val e = text.indexOf('E')
        val t = text.indexOf('T')
        val dont = text.indexOf("don")
        val stream: MorsePcmStream = MorsePcmStream.open(StreamOptions(text, 8000))
        val expected = ShortArray(32000)
        val actual = ShortArray(expected.size)
        stream.read(options, actual, length = 721)
        check(stream.seekToWord(e + 1) == SourceRange(e, e + 1))
        check(stream.read(options, actual, length = 721).wordPositions == listOf(WordPosition(e, e + 1, 0)))
        for ((offset, start, end) in listOf(
            Triple(t + 1, t, t + 1), // Forward onto punctuation.
            Triple(t, t, t + 1), // Rewind within the same word.
            Triple(dont + 3, dont, dont + 5), // UTF-16 offset of the apostrophe.
            Triple(1, e, e + 1), // Backward onto the leading surrogate pair.
            Triple(text.length + 10, dont, dont + 5)
        )) {
            val fresh = MorsePcmStream.open(StreamOptions(text, 8000, offset))
            check(stream.seekToWord(offset) == SourceRange(start, end))
            val read = stream.read(options, actual)
            check(read == fresh.read(options, expected))
            check(read.wordPositions.first() == WordPosition(start, end, 0))
            check(read.wordPositions.map { it.sourceStart } == listOf(e, t, dont).filter { it >= start })
            check(actual.take(read.framesWritten) == expected.take(read.framesWritten))
            check(stream.read(options, actual).framesWritten == 0)
        }
        val empty: MorsePcmStream = MorsePcmStream.open(StreamOptions("😀?!", 8000))
        check(empty.seekToWord(2) == null)
        check(empty.read(options, actual) == ReadResult(0, emptyList()))
    }

    @org.junit.Test
    fun oneFramePreviewMatchesFirstNormalReadAtRequestedBookmark() {
        val text = "😀 ! Alpha,  — Beta! "
        val first = text.indexOf("Alpha")
        val last = text.indexOf("Beta")
        for ((offset, expected) in listOf(
            0 to WordPosition(first, first + "Alpha".length, 0),
            first + 2 to WordPosition(first, first + "Alpha".length, 0),
            last - 1 to WordPosition(first, first + "Alpha".length, 0),
            last to WordPosition(last, last + "Beta".length, 0),
            text.length + 10 to WordPosition(last, last + "Beta".length, 0)
        )) {
            val source = StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ, offset)
            val preview = MorsePcmStream.open(source).read(options, ShortArray(1))
            check(preview == ReadResult(1, listOf(expected)))
            check(MorsePcmStream.open(source).read(options, ShortArray(8192)).wordPositions.first() == expected)
        }
        val empty = MorsePcmStream.open(StreamOptions("😀 !", DEFAULT_SAMPLE_RATE_HZ))
        check(empty.read(options, ShortArray(1)) == ReadResult(0, emptyList()))
    }

    @org.junit.Test
    fun hyphenSplitsHighlightsAndTrailingPunctuationStaysOutsideTheRange() {
        val text = "one-two.\""
        val stream = MorsePcmStream.open(StreamOptions(text, 8000))
        val positions = stream.read(options, ShortArray(32000)).wordPositions
        check(positions.map { text.substring(it.sourceStart, it.sourceEndExclusive) } == listOf("one", "two"))
        check(positions.first().frameOffset == 0 && positions.last().frameOffset > 0)

        val resumed = MorsePcmStream.open(StreamOptions(text, 8000, text.indexOf('w')))
        check(resumed.read(options, ShortArray(1)) == ReadResult(1, listOf(WordPosition(4, 7, 0))))
    }

    @org.junit.Test
    fun internalApostrophesJoinLettersForAudioHighlightAndResume() {
        for (apostrophe in listOf("'", "’")) {
            val word = "don${apostrophe}t"
            val text = "'$word'"
            check(render(text, 4096).contentEquals(render("DONT", 4096)))
            val expected = WordPosition(1, 1 + word.length, 0)
            val stream = MorsePcmStream.open(StreamOptions(text, 8000))
            check(stream.read(options, ShortArray(32000)).wordPositions == listOf(expected))
            for (offset in 1..text.lastIndex) {
                val resumed = MorsePcmStream.open(StreamOptions(text, 8000, offset))
                check(resumed.read(options, ShortArray(1)) == ReadResult(1, listOf(expected)))
            }
        }
    }

    @org.junit.Test
    fun separatorRunsGiveOneWordGapAndOnlyLettersCanJoinAcrossAnApostrophe() {
        val expected = render("E T", 4096)
        for (separator in listOf("-", "...  ", "😀", "''", " ’", "' ")) {
            check(render("--E${separator}T!!", 257).contentEquals(expected))
        }
        for (text in listOf("3'4", "E’4", "3'T")) {
            check(render(text, 257).contentEquals(render("${text.first()} ${text.last()}", 4096)))
        }
    }

    private fun render(text: String, size: Int): ShortArray {
        val stream = MorsePcmStream.open(StreamOptions(text, 48000))
        val buffer = ShortArray(size + 2) { -123 }
        val result = mutableListOf<Short>()
        while (true) {
            val n = stream.read(options, buffer, 1, size).framesWritten
            if (n == 0) break
            result.addAll(buffer.slice(1..n))
            check(buffer.first() == (-123).toShort() && buffer.last() == (-123).toShort())
            if (n < size) check(stream.read(options, buffer).framesWritten == 0)
        }
        check(stream.read(options, buffer).framesWritten == 0)
        return result.toShortArray()
    }

    @org.junit.Test
    fun streamOptionsValidateRateAndOffsetAtConstruction() {
        for (rate in listOf(7999, 192001)) {
            check(runCatching { StreamOptions("E", rate) }.exceptionOrNull() is IllegalArgumentException)
        }
        check(runCatching { StreamOptions("E", 48000, -1) }.exceptionOrNull() is IllegalArgumentException)
        check(StreamOptions("", 8000).textStartOffset == 0)
        check(StreamOptions("E", 192000).sampleRateHz == 192000)
    }

    @org.junit.Test
    fun readsAreContinuousAcrossBufferSlices() {
        check(render("A E T", 4096).contentEquals(render(" a!e \t t ", 257)))
        check(render(" ? ", 1).isEmpty())
    }

    @org.junit.Test
    fun marksAndGapsFollowStandardTiming() {
        val original = render("AE T", 4096)
        var start = 0
        for ((i, units) in listOf(1, 1, 3, 3, 1, 7, 3).withIndex()) {
            val end = start + units * unit
            check(original.slice(start until end).any { it != 0.toShort() } == (i % 2 == 0))
            start = end
        }
        check(start == original.size)
    }

    @org.junit.Test
    fun latestOptionsApplyAfterTheFollowingGap() {
        val original = render("AE T", 4096)
        val stream = MorsePcmStream.open(StreamOptions("AE T", 48000))
        val prefix = ShortArray(16 * unit)
        check(stream.read(options, prefix, 0, 317).framesWritten == 317)
        check(stream.read(SynthesisOptions(25, 900), prefix, 317, 1).framesWritten == 1)
        val latest = SynthesisOptions(40, 800)
        check(stream.read(latest, prefix, 318).framesWritten == prefix.size - 318)
        check(prefix.contentEquals(original.copyOf(prefix.size)))
        val tail = ShortArray(3 * unit / 2)
        check(stream.read(latest, tail).framesWritten == tail.size && stream.read(latest, tail).framesWritten == 0)
        val expected = ShortArray(tail.size)
        check(MorsePcmStream.open(StreamOptions("T", 48000)).read(latest, expected).framesWritten == expected.size)
        check(tail.contentEquals(expected))
    }

    @org.junit.Test
    fun longWordReportsItsPositionOnlyInTheReadWhereItStarts() {
        val text = "TTTT E"
        val stream = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
        val halfSecond = ShortArray(DEFAULT_SAMPLE_RATE_HZ / 2)
        check(stream.read(options, halfSecond) ==
            ReadResult(halfSecond.size, listOf(WordPosition(0, 4, 0))))

        repeat(2) {
            halfSecond.fill(0)
            check(stream.read(options, halfSecond) == ReadResult(halfSecond.size, emptyList()))
            check(halfSecond.any { it != 0.toShort() })
        }

        // Four dashes, three character gaps and the word gap total 28 Morse units.
        val nextWordFrame = 28 * unit - 3 * halfSecond.size
        check(stream.read(options, halfSecond) ==
            ReadResult(nextWordFrame + unit, listOf(WordPosition(5, text.length, nextWordFrame))))
    }

    @org.junit.Test
    fun positionsFollowPlayedWordsAcrossSlicesAndResumes() {
        val text = "😀E!T  ... E T!  "
        val first = text.indexOf('E')
        val second = text.lastIndexOf('E')
        val third = text.lastIndexOf('T')
        val stream = MorsePcmStream.open(StreamOptions(text, 48000))
        val prefix = ShortArray(18 * unit)
        check(stream.read(options, prefix) == ReadResult(prefix.size, listOf(
            WordPosition(first, first + 1, 0), WordPosition(first + 2, first + 3, 8 * unit)
        )))
        val tail = ShortArray(12 * unit + 2)
        check(stream.read(options, tail, 1, 0) == ReadResult(0, emptyList()))
        val expected = ReadResult(11 * unit, listOf(WordPosition(second, second + 1, 0), WordPosition(third, third + 1, 8 * unit)))
        check(stream.read(options, tail, 1) == expected)
        check(stream.read(options, tail) == ReadResult(0, emptyList()))
        val resumed = MorsePcmStream.open(StreamOptions(text, 48000, textStartOffset = second + 1))
        check(resumed.read(options, tail) == expected)
        val last = MorsePcmStream.open(StreamOptions(text, 48000, textStartOffset = text.length + 10))
        check(last.read(options, tail, 0, 1).framesWritten == 1)
        check(last.read(options, tail) == ReadResult(3 * unit - 1, emptyList()))
    }

    @org.junit.Test
    fun seekByDurationResolvesWordBoundariesAcrossWpmClampsAndResetsSynthesis() {
        // Units per word + following gap:
        // E(1)+7=8, T(3)+7=10 -> 18, AE(9)+7=16 -> 34, don't(DONT: 9+3+11+3+5+3+3=37)+7=44 -> 78, E(1) -> total 79
        val text = "😀 ! E T AE don’t E!"
        val e1 = SourceRange(text.indexOf('E'), text.indexOf('E') + 1)
        val t = SourceRange(text.indexOf('T'), text.indexOf('T') + 1)
        val ae = SourceRange(text.indexOf("AE"), text.indexOf("AE") + 2)
        val dont = SourceRange(text.indexOf("don"), text.indexOf("don") + 5)
        val e2 = SourceRange(text.lastIndexOf('E'), text.lastIndexOf('E') + 1)

        val stream = MorsePcmStream.open(StreamOptions(text, 8000))
        // At 20 WPM, 1 unit = 60 ms: word starts are 0, 480ms, 1080ms, 2040ms, 4680ms.
        check(stream.seekByDuration(479.milliseconds, 20) == e1)
        check(stream.seekByDuration(480.milliseconds, 20) == t)
        check(stream.seekByDuration(Duration.ZERO, 20) == t)
        check(stream.seekByDuration(600.milliseconds, 20) == ae) // 8 + 10 = 18 units
        check(stream.seekByDuration(959.milliseconds, 20) == ae) // Still inside AE's gap
        check(stream.seekByDuration(960.milliseconds, 20) == dont) // 18 + 16 = 34 units
        check(stream.seekByDuration((-1).milliseconds, 20) == ae) // Tiny backward crosses into previous word
        check(stream.seekByDuration((-600).milliseconds, 20) == t)
        check(stream.seekByDuration((-15).seconds, 20) == e1) // Clamp at start
        check(stream.seekByDuration(-Duration.INFINITE, 20) == e1)
        check(stream.seekByDuration(15.seconds, 20) == e2) // Clamp at end
        check(stream.seekByDuration(Duration.INFINITE, 20) == e2)

        // Same duration spans fewer units at 10 WPM (120 ms/unit) and more at 40 WPM (30 ms/unit).
        check(stream.seekToWord(0) == e1)
        check(stream.seekByDuration(1080.milliseconds, 10) == t) // 9 units -> inside T [8, 18)
        check(stream.seekToWord(0) == e1)
        check(stream.seekByDuration(1080.milliseconds, 20) == ae) // 18 units -> AE [18, 34)
        check(stream.seekToWord(0) == e1)
        check(stream.seekByDuration(1080.milliseconds, 40) == dont) // 36 units -> don't [34, 78)

        // Subsequent read matches a fresh stream opened at the target word (phase/rounding reset).
        val actual = ShortArray(32000)
        val expected = ShortArray(32000)
        val read = stream.read(options, actual)
        val fresh = MorsePcmStream.open(StreamOptions(text, 8000, dont.start)).read(options, expected)
        check(read == fresh)
        check(actual.take(read.framesWritten) == expected.take(read.framesWritten))

        // Invalid WPM and unplayable text.
        for (bad in listOf(4, 101)) {
            check(runCatching { stream.seekByDuration(1.seconds, bad) }.exceptionOrNull() is IllegalArgumentException)
        }
        val empty = MorsePcmStream.open(StreamOptions("😀?!", 8000))
        check(empty.seekByDuration(1.seconds, 20) == null)
        check(runCatching { empty.seekByDuration(1.seconds, 4) }.exceptionOrNull() is IllegalArgumentException)
    }

    @org.junit.Test
    fun seekByDurationTracksIntraWordReadProgressWpmChangesAndEof() {
        // Word starts in units: E(0), TTTT(8), E(36); totalUnits = 37.
        val text = "E TTTT E"
        val first = SourceRange(0, 1)
        val middle = SourceRange(2, 6)
        val last = SourceRange(7, 8)
        val stream = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))

        // Read word 0 at 10 WPM (8 units = 8 * 5760 = 46080 frames), then half of word 1's first dash + more at 20 WPM.
        val word0Frames = 8 * (DEFAULT_SAMPLE_RATE_HZ * 12 / 100)
        check(stream.read(SynthesisOptions(10, DEFAULT_TONE_HZ), ShortArray(word0Frames)).framesWritten == word0Frames)
        // Advance 10 units into TTTT at 20 WPM (now at unit 18, 10 units into TTTT).
        val tenUnitsAt20 = 10 * unit
        check(stream.read(options, ShortArray(tenUnitsAt20)).framesWritten == tenUnitsAt20)
        // Rewind 5 units (300ms at 20 WPM) -> unit 13, still inside TTTT -> restarts TTTT.
        check(stream.seekByDuration((-300).milliseconds, 20) == middle)
        // Advance 10 units into TTTT again (to unit 18), then rewind 11 units (660ms at 20 WPM) -> unit 7 -> word 0.
        check(stream.read(options, ShortArray(tenUnitsAt20)).framesWritten == tenUnitsAt20)
        check(stream.seekByDuration((-660).milliseconds, 20) == first)

        // Read all the way to EOF (totalUnits = 37).
        val drain = ShortArray(DEFAULT_SAMPLE_RATE_HZ * 4)
        while (stream.read(options, drain).framesWritten > 0) {}
        // At EOF (unit 37), 0s or forward clamps to last word; -60ms (-1 unit) lands at unit 36 (last word);
        // -61ms lands at unit 35.98 (middle word); -1800ms (-30 units) lands at unit 7 (first word).
        check(stream.seekByDuration(Duration.ZERO, 20) == last)
        while (stream.read(options, drain).framesWritten > 0) {}
        check(stream.seekByDuration(5.seconds, 20) == last)
        while (stream.read(options, drain).framesWritten > 0) {}
        check(stream.seekByDuration((-60).milliseconds, 20) == last)
        while (stream.read(options, drain).framesWritten > 0) {}
        check(stream.seekByDuration((-61).milliseconds, 20) == middle)
        while (stream.read(options, drain).framesWritten > 0) {}
        check(stream.seekByDuration((-1800).milliseconds, 20) == first)
        val afterEof = stream.read(options, ShortArray(unit))
        check(afterEof == ReadResult(unit, listOf(WordPosition(0, 1, 0))))
    }

    @org.junit.Test
    fun seekByDurationPreservesExactWordBoundariesAfterPartialReads() {
        // At 8 kHz and 40 WPM, 1 unit = 240 frames = 30 ms; word 2 starts at 8 units = 240 ms.
        // Reading 1,008 frames advances 126 ms (4.2 units = 1 + 7 * 768 / 1680).
        val exact = MorsePcmStream.open(StreamOptions("E E", 8000))
        check(exact.read(SynthesisOptions(40, DEFAULT_TONE_HZ), ShortArray(1008)).framesWritten == 1008)
        check(exact.seekByDuration(114.milliseconds, 40) == SourceRange(2, 3))

        val justBefore = MorsePcmStream.open(StreamOptions("E E", 8000))
        check(justBefore.read(SynthesisOptions(40, DEFAULT_TONE_HZ), ShortArray(1008)).framesWritten == 1008)
        check(justBefore.seekByDuration(113_999_999.nanoseconds, 40) == SourceRange(0, 1))
    }
}
