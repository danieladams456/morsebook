package com.github.danieladams456.morsebook

class CoreChecks {
    private val options = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ)
    private val unit = 2880

    @org.junit.Test
    fun seeksReuseTheStreamAndResetSynthesisEvenAtEof() {
        val text = "😀 ! E, T-don’t! "
        val e = text.indexOf('E')
        val t = text.indexOf('T')
        val dont = text.indexOf("don")
        val stream: MorsePcmStream = DefaultMorsePcmStream(StreamOptions(text, 8000))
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
            val fresh = DefaultMorsePcmStream(StreamOptions(text, 8000, offset))
            check(stream.seekToWord(offset) == SourceRange(start, end))
            val read = stream.read(options, actual)
            check(read == fresh.read(options, expected))
            check(read.wordPositions.first() == WordPosition(start, end, 0))
            check(read.wordPositions.map { it.sourceStart } == listOf(e, t, dont).filter { it >= start })
            check(actual.take(read.framesWritten) == expected.take(read.framesWritten))
            check(stream.read(options, actual).framesWritten == 0)
        }
        val empty: MorsePcmStream = DefaultMorsePcmStream(StreamOptions("😀?!", 8000))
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
            val preview = DefaultMorsePcmStream(source).read(options, ShortArray(1))
            check(preview == ReadResult(1, listOf(expected)))
            check(DefaultMorsePcmStream(source).read(options, ShortArray(8192)).wordPositions.first() == expected)
        }
        val empty = DefaultMorsePcmStream(StreamOptions("😀 !", DEFAULT_SAMPLE_RATE_HZ))
        check(empty.read(options, ShortArray(1)) == ReadResult(0, emptyList()))
    }

    @org.junit.Test
    fun hyphenSplitsHighlightsAndTrailingPunctuationStaysOutsideTheRange() {
        val text = "one-two.\""
        val stream = DefaultMorsePcmStream(StreamOptions(text, 8000))
        val positions = stream.read(options, ShortArray(32000)).wordPositions
        check(positions.map { text.substring(it.sourceStart, it.sourceEndExclusive) } == listOf("one", "two"))
        check(positions.first().frameOffset == 0 && positions.last().frameOffset > 0)

        val resumed = DefaultMorsePcmStream(StreamOptions(text, 8000, text.indexOf('w')))
        check(resumed.read(options, ShortArray(1)) == ReadResult(1, listOf(WordPosition(4, 7, 0))))
    }

    @org.junit.Test
    fun internalApostrophesJoinLettersForAudioHighlightAndResume() {
        for (apostrophe in listOf("'", "’")) {
            val word = "don${apostrophe}t"
            val text = "'$word'"
            check(render(text, 4096).contentEquals(render("DONT", 4096)))
            val expected = WordPosition(1, 1 + word.length, 0)
            val stream = DefaultMorsePcmStream(StreamOptions(text, 8000))
            check(stream.read(options, ShortArray(32000)).wordPositions == listOf(expected))
            for (offset in 1..text.lastIndex) {
                val resumed = DefaultMorsePcmStream(StreamOptions(text, 8000, offset))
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
        val stream = DefaultMorsePcmStream(StreamOptions(text, 48000))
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
        val stream = DefaultMorsePcmStream(StreamOptions("AE T", 48000))
        val prefix = ShortArray(16 * unit)
        check(stream.read(options, prefix, 0, 317).framesWritten == 317)
        check(stream.read(SynthesisOptions(25, 900), prefix, 317, 1).framesWritten == 1)
        val latest = SynthesisOptions(40, 800)
        check(stream.read(latest, prefix, 318).framesWritten == prefix.size - 318)
        check(prefix.contentEquals(original.copyOf(prefix.size)))
        val tail = ShortArray(3 * unit / 2)
        check(stream.read(latest, tail).framesWritten == tail.size && stream.read(latest, tail).framesWritten == 0)
        val expected = ShortArray(tail.size)
        check(DefaultMorsePcmStream(StreamOptions("T", 48000)).read(latest, expected).framesWritten == expected.size)
        check(tail.contentEquals(expected))
    }

    @org.junit.Test
    fun longWordReportsItsPositionOnlyInTheReadWhereItStarts() {
        val text = "TTTT E"
        val stream = DefaultMorsePcmStream(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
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
        val stream = DefaultMorsePcmStream(StreamOptions(text, 48000))
        val prefix = ShortArray(18 * unit)
        check(stream.read(options, prefix) == ReadResult(prefix.size, listOf(
            WordPosition(first, first + 1, 0), WordPosition(first + 2, first + 3, 8 * unit)
        )))
        val tail = ShortArray(12 * unit + 2)
        check(stream.read(options, tail, 1, 0) == ReadResult(0, emptyList()))
        val expected = ReadResult(11 * unit, listOf(WordPosition(second, second + 1, 0), WordPosition(third, third + 1, 8 * unit)))
        check(stream.read(options, tail, 1) == expected)
        check(stream.read(options, tail) == ReadResult(0, emptyList()))
        val resumed = DefaultMorsePcmStream(StreamOptions(text, 48000, textStartOffset = second + 1))
        check(resumed.read(options, tail) == expected)
        val last = DefaultMorsePcmStream(StreamOptions(text, 48000, textStartOffset = text.length + 10))
        check(last.read(options, tail, 0, 1).framesWritten == 1)
        check(last.read(options, tail) == ReadResult(3 * unit - 1, emptyList()))
    }
}
