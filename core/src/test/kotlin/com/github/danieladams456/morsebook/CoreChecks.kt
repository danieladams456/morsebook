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
        val unit8k = 480
        val expectedCounts = mapOf(e to unit8k, t to 3 * unit8k, dont to 35 * unit8k)
        val stream: MorsePcmStream = MorsePcmStream.open(StreamOptions(text, 8000))
        val expected = ShortArray(32000)
        val actual = ShortArray(expected.size)
        stream.read(options, actual, length = 721)
        check(stream.seekToWord(e + 1) == SourceRange(e, e + 1))
        check(stream.read(options, actual, length = 721).wordPositions == listOf(WordPosition(e, e + 1, 0, unit8k)))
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
            check(read.wordPositions.first() == WordPosition(start, end, 0, expectedCounts.getValue(start)))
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
            0 to WordPosition(first, first + "Alpha".length, 0, 49 * unit),
            first + 2 to WordPosition(first, first + "Alpha".length, 0, 49 * unit),
            last - 1 to WordPosition(first, first + "Alpha".length, 0, 49 * unit),
            last to WordPosition(last, last + "Beta".length, 0, 27 * unit),
            text.length + 10 to WordPosition(last, last + "Beta".length, 0, 27 * unit)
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
        check(resumed.read(options, ShortArray(1)) == ReadResult(1, listOf(WordPosition(4, 7, 0, 29 * 480))))
    }

    @org.junit.Test
    fun internalApostrophesJoinLettersForAudioHighlightAndResume() {
        for (apostrophe in listOf("'", "’")) {
            val word = "don${apostrophe}t"
            val text = "'$word'"
            check(render(text, 4096).contentEquals(render("DONT", 4096)))
            val expected = WordPosition(1, 1 + word.length, 0, 35 * 480)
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
            ReadResult(halfSecond.size, listOf(WordPosition(0, 4, 0, 21 * unit))))

        repeat(2) {
            halfSecond.fill(0)
            check(stream.read(options, halfSecond) == ReadResult(halfSecond.size, emptyList()))
            check(halfSecond.any { it != 0.toShort() })
        }

        // Four dashes, three character gaps and the word gap total 28 Morse units.
        val nextWordFrame = 28 * unit - 3 * halfSecond.size
        check(stream.read(options, halfSecond) ==
            ReadResult(nextWordFrame + unit, listOf(WordPosition(5, text.length, nextWordFrame, unit))))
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
            WordPosition(first, first + 1, 0, unit), WordPosition(first + 2, first + 3, 8 * unit, 3 * unit)
        )))
        val tail = ShortArray(12 * unit + 2)
        check(stream.read(options, tail, 1, 0) == ReadResult(0, emptyList()))
        val expected = ReadResult(11 * unit, listOf(WordPosition(second, second + 1, 0, unit), WordPosition(third, third + 1, 8 * unit, 3 * unit)))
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
        check(afterEof == ReadResult(unit, listOf(WordPosition(0, 1, 0, unit))))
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

    @org.junit.Test
    fun wordAtResolvesWordsWithoutMutatingStreamState() {
        val text = "😀 ! E, T-don’t! "
        val e = SourceRange(text.indexOf('E'), text.indexOf('E') + 1)
        val t = SourceRange(text.indexOf('T'), text.indexOf('T') + 1)
        val dont = SourceRange(text.indexOf("don"), text.indexOf("don") + 5)

        val stream = MorsePcmStream.open(StreamOptions(text, 8000))
        val reference = MorsePcmStream.open(StreamOptions(text, 8000))
        val firstChunk = ShortArray(721)
        val refFirst = ShortArray(721)
        check(stream.read(options, firstChunk) == reference.read(options, refFirst))

        check(stream.wordAt(0) == e)
        check(stream.wordAt(1) == e)
        check(stream.wordAt(e.start) == e)
        check(stream.wordAt(e.endExclusive) == e)
        check(stream.wordAt(t.start - 1) == e)
        check(stream.wordAt(t.start) == t)
        check(stream.wordAt(dont.start - 1) == t)
        check(stream.wordAt(dont.start) == dont)
        check(stream.wordAt(dont.start + 3) == dont)
        check(stream.wordAt(text.length + 10) == dont)
        check(runCatching { stream.wordAt(-1) }.exceptionOrNull() is IllegalArgumentException)

        // Calling wordAt mid-stream does not disturb synthesis position or PCM output.
        val rest = ShortArray(32000)
        val refRest = ShortArray(32000)
        val actualRead = stream.read(options, rest)
        val expectedRead = reference.read(options, refRest)
        check(actualRead == expectedRead)
        check(rest.take(actualRead.framesWritten) == refRest.take(expectedRead.framesWritten))

        // Works after EOF as well.
        check(stream.wordAt(t.start) == t)

        // Unplayable text returns null and still validates nonnegative offset.
        val empty = MorsePcmStream.open(StreamOptions("😀?!", 8000))
        check(empty.wordAt(0) == null)
        check(empty.wordAt(5) == null)
        check(runCatching { empty.wordAt(-1) }.exceptionOrNull() is IllegalArgumentException)
    }

    @org.junit.Test
    fun wordPositionFrameCountMatchesMarkEndAcrossMultiWordPartialBuffersSpeedsAndFractionalUnits() {
        // Exact integer unitSamples (48 kHz, 20 WPM -> 2880 frames/unit):
        // AE = 9 units, T = 3 units, don't = 35 units, E = 1 unit.
        val text = "AE T don’t E"
        val stream = MorsePcmStream.open(StreamOptions(text, 48000))
        val pcm = mutableListOf<Short>()
        val absoluteWords = mutableListOf<Pair<Int, WordPosition>>()
        val buf = ShortArray(3000) // Smaller than a single word so words span multiple reads.
        while (true) {
            val base = pcm.size
            val res = stream.read(options, buf)
            if (res.framesWritten == 0) break
            for (wp in res.wordPositions) absoluteWords += base + wp.frameOffset to wp
            pcm.addAll(buf.take(res.framesWritten))
        }
        check(absoluteWords.size == 4)
        check(absoluteWords.map { it.second.frameCount } == listOf(9 * unit, 3 * unit, 35 * unit, 1 * unit))
        for ((i, entry) in absoluteWords.withIndex()) {
            val (start, wp) = entry
            val end = start + wp.frameCount
            // Final mark has non-zero energy inside the last unit before end.
            check(pcm.subList(end - unit, end).any { it != 0.toShort() })
            if (i + 1 < absoluteWords.size) {
                val nextStart = absoluteWords[i + 1].first
                check(nextStart - end == 7 * unit)
                check(pcm.subList(end, nextStart).all { it == 0.toShort() })
            } else {
                check(end == pcm.size)
            }
        }

        // Speed changes between words: each word's frameCount uses its own synthesis WPM.
        val speedText = "AE T E"
        val speedStream = MorsePcmStream.open(StreamOptions(speedText, 48000))
        // Read word 0 (AE = 9 units + 7-unit gap = 16 units at 20 WPM = 46080 frames).
        val w0 = speedStream.read(SynthesisOptions(20, 500), ShortArray(16 * unit))
        check(w0.wordPositions == listOf(WordPosition(0, 2, 0, 9 * unit)))
        // Read word 1 (T = 3 units + 7-unit gap = 10 units at 40 WPM -> 1440 frames/unit).
        val unit40 = 1440
        val w1 = speedStream.read(SynthesisOptions(40, 500), ShortArray(10 * unit40))
        check(w1.wordPositions == listOf(WordPosition(3, 4, 0, 3 * unit40)))
        // Read final word (E = 1 unit at 10 WPM -> 5760 frames/unit).
        val unit10 = 5760
        val w2 = speedStream.read(SynthesisOptions(10, 500), ShortArray(10000))
        check(w2 == ReadResult(unit10, listOf(WordPosition(5, 6, 0, unit10))))

        // Fractional unitSamples: floor guarantees frameCount <= actual synthesized frames and at most 1 frame early.
        for ((sampleRate, wpm) in listOf(48000 to 23, 8000 to 17, 44100 to 23, 44100 to 37)) {
            val fracOpts = SynthesisOptions(wpm, 600)
            val fracText = "CQ DE K1ABC TEST E"
            val fracStream = MorsePcmStream.open(StreamOptions(fracText, sampleRate))
            val rendered = mutableListOf<Short>()
            val words = mutableListOf<Pair<Int, WordPosition>>()
            val chunk = ShortArray(1024)
            while (true) {
                val base = rendered.size
                val r = fracStream.read(fracOpts, chunk)
                if (r.framesWritten == 0) break
                for (wp in r.wordPositions) words += base + wp.frameOffset to wp
                rendered.addAll(chunk.take(r.framesWritten))
            }
            check(words.size == 5)
            // Verify each word's frameCount against exact segment-by-segment synthesized frame sums
            // as well as silence in the trailing gap and the EOF bound.
            val codes = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toList().zip(
                ".- -... -.-. -.. . ..-. --. .... .. .--- -.- .-.. -- -. --- .--. --.- .-. ... - ..- ...- .-- -..- -.-- --.. ----- .---- ..--- ...-- ....- ..... -.... --... ---.. ----.".split(' ')
            ).toMap()
            val unitSamples = sampleRate * 1.2 / wpm
            var err = 0.0
            fun step(units: Int): Int {
                val exact = units * unitSamples + err
                val d = Math.round(exact).toInt()
                err = exact - d
                return d
            }
            val expectedActualEnds = mutableListOf<Int>()
            var cursor = 0
            val tokens = fracText.split(' ')
            for ((ti, token) in tokens.withIndex()) {
                for ((ci, ch) in token.withIndex()) {
                    if (ci > 0) cursor += step(3)
                    val pat = codes.getValue(ch)
                    for ((mi, sym) in pat.withIndex()) {
                        if (mi > 0) cursor += step(1)
                        cursor += step(if (sym == '.') 1 else 3)
                    }
                }
                expectedActualEnds += cursor
                if (ti + 1 < tokens.size) cursor += step(7)
            }
            check(cursor == rendered.size)
            for ((i, entry) in words.withIndex()) {
                val (start, wp) = entry
                val end = start + wp.frameCount
                val actualEnd = expectedActualEnds[i]
                check(wp.frameCount > 0)
                check(end in (actualEnd - 1)..actualEnd)
                if (i + 1 < words.size) {
                    val nextStart = words[i + 1].first
                    // Final mark sample at actualEnd - 1 is 0 (cosine ramp edge = 0), so [end, nextStart) is silent.
                    check(rendered.subList(end, nextStart).all { it == 0.toShort() })
                } else {
                    check(end in (rendered.size - 1)..rendered.size)
                }
            }
        }
    }
}
