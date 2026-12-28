package com.github.danieladams456.morsebook

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.time.Duration
import kotlin.time.DurationUnit

@JvmSynthetic
internal fun createMorsePcmStream(options: StreamOptions): MorsePcmStream = DefaultMorsePcmStream(options)

private val codes = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toList().zip(
    ".- -... -.-. -.. . ..-. --. .... .. .--- -.- .-.. -- -. --- .--. --.- .-. ... - ..- ...- .-- -..- -.-- --.. ----- .---- ..--- ...-- ....- ..... -.... --... ---.. ----.".split(' ')
).toMap()

private val charUnits = codes.mapValues { (_, code) ->
    code.sumOf { if (it == '.') 1 else 3 } + code.length - 1
}

private fun Char?.isAsciiLetter() = this != null && (this in 'A'..'Z' || this in 'a'..'z')

private class DefaultMorsePcmStream(options: StreamOptions) : MorsePcmStream {
    private data class Word(val sourceOffset: Int, var sourceEndExclusive: Int, val messageOffset: Int) {
        fun range() = SourceRange(sourceOffset, sourceEndExclusive)
    }

    private val sampleRateHz = options.sampleRateHz
    private val words = mutableListOf<Word>()
    private val message = buildString {
        val text = options.text
        var word: Word? = null
        for ((offset, c) in text.withIndex()) {
            val key = if (c in 'a'..'z') c.uppercaseChar() else c
            if (key in codes) {
                if (word == null) {
                    if (isNotEmpty()) append(' ')
                    word = Word(offset, offset + 1, length)
                    words.add(word)
                } else {
                    word.sourceEndExclusive = offset + 1
                }
                append(key)
            } else {
                val joinsLetters = (c == '\'' || c == '’') &&
                    text.getOrNull(offset - 1).isAsciiLetter() && text.getOrNull(offset + 1).isAsciiLetter()
                if (!joinsLetters) word = null
            }
        }
    }
    private val wordStartUnits = LongArray(words.size).also { starts ->
        var unit = 0L
        var wordIndex = 0
        for (i in message.indices) {
            val c = message[i]
            if (c == ' ') {
                unit += 7
            } else {
                if (i == 0 || message[i - 1] == ' ') starts[wordIndex++] = unit
                else unit += 3
                unit += charUnits.getValue(c)
            }
        }
    }

    private var unitSamples = 0.0
    private var rampSamples = 0
    private var phaseStep = 0.0
    private var nextWord = wordIndex(options.textStartOffset)
    private var next = words.getOrNull(nextWord)?.messageOffset ?: 0
    private var segmentStartUnit = wordStartUnits.getOrElse(nextWord) { 0L }
    private var segmentUnits = 0
    private var pattern = ""
    private var mark = 0
    private var keyed = false
    private var position = 0
    private var duration = 0
    private var phase = 0.0
    private var roundingError = 0.0

    private fun wordIndex(sourceOffset: Int): Int {
        require(sourceOffset >= 0) { "source offset must be nonnegative" }
        val index = words.binarySearchBy(sourceOffset) { it.sourceOffset }
        return if (index >= 0) index else (-index - 2).coerceAtLeast(0)
    }

    private fun seekToIndex(index: Int): SourceRange? {
        val word = words.getOrNull(index) ?: return null
        nextWord = index
        next = word.messageOffset
        segmentStartUnit = wordStartUnits[index]
        segmentUnits = 0
        pattern = ""
        mark = 0
        keyed = false
        position = 0
        duration = 0
        phase = 0.0
        roundingError = 0.0
        return word.range()
    }

    @Synchronized
    override fun seekToWord(sourceOffset: Int): SourceRange? = seekToIndex(wordIndex(sourceOffset))

    @Synchronized
    override fun seekByDuration(offset: Duration, wpm: Int): SourceRange? {
        require(wpm in WPM_RANGE) { "WPM must be between 5 and 100" }
        if (words.isEmpty()) return null
        val targetIndex = when {
            offset.isInfinite() -> if (offset.isNegative()) 0 else words.lastIndex
            else -> {
                val currentUnits = segmentStartUnit + if (duration > 0) segmentUnits * (position.toDouble() / duration) else 0.0
                val targetUnits = currentUnits + offset.toDouble(DurationUnit.MILLISECONDS) * wpm / 1200.0
                when {
                    targetUnits <= 0.0 -> 0
                    targetUnits >= wordStartUnits.last().toDouble() -> words.lastIndex
                    else -> {
                        val floorUnits = floor(targetUnits).toLong()
                        val index = wordStartUnits.binarySearch(floorUnits)
                        if (index >= 0) index else (-index - 2).coerceAtLeast(0)
                    }
                }
            }
        }
        return seekToIndex(targetIndex)
    }

    private fun startSegment(options: SynthesisOptions, starts: MutableList<WordPosition>, frameOffset: Int): Boolean {
        val units: Int
        if (keyed && mark < pattern.length) {
            keyed = false
            units = 1
        } else if (keyed && next < message.length) {
            keyed = false
            units = if (message[next] == ' ') {
                next++
                7
            } else 3
        } else {
            if (mark == pattern.length) {
                if (next == message.length) return false
                val word = words.getOrNull(nextWord)
                if (word != null && word.messageOffset == next) {
                    starts.add(WordPosition(word.sourceOffset, word.sourceEndExclusive, frameOffset))
                    nextWord++
                    unitSamples = sampleRateHz * 1.2 / options.wpm
                    rampSamples = minOf(sampleRateHz * 0.005, unitSamples / 2).roundToInt()
                    phaseStep = 2 * PI * options.toneHz / sampleRateHz
                }
                pattern = codes.getValue(message[next++])
                mark = 0
            }
            keyed = true
            units = if (pattern[mark++] == '.') 1 else 3
        }
        segmentStartUnit += segmentUnits
        segmentUnits = units
        val exact = units * unitSamples + roundingError
        duration = exact.roundToInt()
        roundingError = exact - duration
        position = 0
        return true
    }

    @Synchronized
    override fun read(options: SynthesisOptions, buffer: ShortArray, bufferWriteOffset: Int, length: Int): ReadResult {
        require(bufferWriteOffset in 0..buffer.size && length in 0..buffer.size - bufferWriteOffset)
        val starts = mutableListOf<WordPosition>()
        var written = 0
        while (written < length) {
            if (position == duration && !startSegment(options, starts, written)) break
            val count = minOf(length - written, duration - position)
            repeat(count) {
                val value = if (keyed) {
                    val edge = minOf(position, duration - 1 - position)
                    val gain = if (edge >= rampSamples) 1.0
                        else (1 - cos(PI * edge / rampSamples)) / 2
                    (24000 * gain * sin(phase)).roundToInt().toShort()
                } else 0.toShort()
                buffer[bufferWriteOffset + written++] = value
                phase += phaseStep
                if (phase >= 2 * PI) phase -= 2 * PI
                position++
            }
        }
        return ReadResult(written, starts)
    }
}
