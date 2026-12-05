package com.github.danieladams456.morsebook

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val codes = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toList().zip(
    ".- -... -.-. -.. . ..-. --. .... .. .--- -.- .-.. -- -. --- .--. --.- .-. ... - ..- ...- .-- -..- -.-- --.. ----- .---- ..--- ...-- ....- ..... -.... --... ---.. ----.".split(' ')
).toMap()

private fun Char?.isAsciiLetter() = this != null && (this in 'A'..'Z' || this in 'a'..'z')

class DefaultMorsePcmStream(options: StreamOptions) : MorsePcmStream {
    private data class Word(val sourceOffset: Int, var sourceEndExclusive: Int, val messageOffset: Int) {
        fun range() = SourceRange(sourceOffset, sourceEndExclusive)
    }

    private data class Boundary(val wordIndex: Int, val phase: Double, val roundingError: Double)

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

    private var unitSamples = 0.0
    private var rampSamples = 0
    private var phaseStep = 0.0
    private var nextWord = wordIndex(options.textStartOffset)
    /** Resolved UTF-16 word start, or null for text with no playable content. */
    val startingWordOffset: Int? = words.getOrNull(nextWord)?.sourceOffset
    private var next = words.getOrNull(nextWord)?.messageOffset ?: 0
    private var pattern = ""
    private var mark = 0
    private var keyed = false
    private var position = 0
    private var duration = 0
    private var phase = 0.0
    private var roundingError = 0.0
    private val boundaries = mutableListOf<Boundary>()

    private fun wordIndex(sourceOffset: Int): Int {
        require(sourceOffset >= 0) { "source offset must be nonnegative" }
        val index = words.binarySearchBy(sourceOffset) { it.sourceOffset }
        return if (index >= 0) index else (-index - 2).coerceAtLeast(0)
    }

    /** Resolve a source offset without moving the stream. */
    fun wordAtSourceOffset(sourceOffset: Int): SourceRange? = words.getOrNull(wordIndex(sourceOffset))?.range()

    @Synchronized
    override fun seekToWord(sourceOffset: Int): SourceRange? {
        val index = wordIndex(sourceOffset)
        val word = words.getOrNull(index) ?: return null
        reset(Boundary(index, 0.0, 0.0))
        return word.range()
    }

    /** Re-render a word reported by the last read, carrying phase and sample rounding from its prefix. */
    @Synchronized
    fun rewindToWordInLastRead(sourceStart: Int) {
        val boundary = boundaries.first { words[it.wordIndex].sourceOffset == sourceStart }
        reset(boundary)
    }

    private fun reset(boundary: Boundary) {
        nextWord = boundary.wordIndex
        next = words[nextWord].messageOffset
        pattern = ""
        mark = 0
        keyed = false
        position = 0
        duration = 0
        phase = boundary.phase
        roundingError = boundary.roundingError
        boundaries.clear()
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
                    boundaries += Boundary(nextWord, phase, roundingError)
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
        val exact = units * unitSamples + roundingError
        duration = exact.roundToInt()
        roundingError = exact - duration
        position = 0
        return true
    }

    @Synchronized
    override fun read(options: SynthesisOptions, buffer: ShortArray, bufferWriteOffset: Int, length: Int): ReadResult {
        require(bufferWriteOffset in 0..buffer.size && length in 0..buffer.size - bufferWriteOffset)
        boundaries.clear()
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
