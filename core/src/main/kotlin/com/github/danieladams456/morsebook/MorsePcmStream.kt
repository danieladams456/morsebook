package com.github.danieladams456.morsebook

import kotlin.time.Duration

const val DEFAULT_SAMPLE_RATE_HZ = 48_000
val WPM_RANGE = 5..100
val TONE_HZ_RANGE = 300..1200

const val DEFAULT_WPM = 20
const val DEFAULT_TONE_HZ = 500

/** Playback begins at the latest playable word start at or before [textStartOffset],
 * measured in UTF-16 code units. Text with no playable words yields an empty stream.
 */
data class StreamOptions(val text: String, val sampleRateHz: Int, val textStartOffset: Int = 0) {
    init {
        require(sampleRateHz in 8000..192000) { "sample rate must be between 8 and 192 kHz" }
        require(textStartOffset >= 0) { "text start offset must be nonnegative" }
    }
}

data class SynthesisOptions(val wpm: Int, val toneHz: Int) {
    init {
        require(wpm in WPM_RANGE) { "WPM must be between 5 and 100" }
        require(toneHz in TONE_HZ_RANGE) { "tone must be between 300 and 1200 Hz" }
    }
}

/** A word's range in original UTF-16 offsets, including straight or curly apostrophes between ASCII letters.
 * The range starts at the first character and ends just past the last. [frameOffset] marks
 * its first frame relative to this read, independent of the destination slice. [frameCount]
 * is the number of frames from the word's first mark through its final mark (including
 * intra-character and inter-character gaps, excluding any trailing inter-word gap), and may
 * extend past [ReadResult.framesWritten] when a word spans multiple reads. For fractional
 * unit sample lengths, [frameCount] rounds down (`floor`) so it never exceeds the actual
 * synthesized frames (exact for integer unit sample lengths, at most 1 frame early otherwise).
 */
data class WordPosition(
    val sourceStart: Int,
    val sourceEndExclusive: Int,
    val frameOffset: Int,
    val frameCount: Int
)

data class ReadResult(val framesWritten: Int, val wordPositions: List<WordPosition>)

/** A playable word's range in the original UTF-16 text. */
data class SourceRange(val start: Int, val endExclusive: Int)

interface MorsePcmStream {
    companion object {
        fun open(options: StreamOptions): MorsePcmStream = createMorsePcmStream(options)
    }

    /** Resolve [sourceOffset] as in [StreamOptions] and [seekToWord] without mutating playback state.
     * Requires `sourceOffset >= 0`. Returns null if the text has no playable words.
     */
    fun wordAt(sourceOffset: Int): SourceRange?

    /** Resolve [sourceOffset] as in [StreamOptions] and begin the next read at that word's first mark.
     * Works during playback and after EOF. Returns null if the text has no playable words.
     */
    fun seekToWord(sourceOffset: Int): SourceRange?

    /** Seek by [offset] relative to the stream's current Morse-unit position at [wpm],
     * resolving to the covering playable word (clamped to the first and last playable words)
     * and beginning the next read at that word's first mark. Works during playback and after EOF.
     * Returns null if the text has no playable words.
     */
    fun seekByDuration(offset: Duration, wpm: Int): SourceRange?

    /** Fills the buffer slice and reports each word in the read containing its first frame.
     * Each new word uses this read's options for the whole word and its following gap.
     * The tone must be below half the stream's sample rate. At EOF, framesWritten is zero.
     */
    fun read(
        options: SynthesisOptions,
        buffer: ShortArray,
        bufferWriteOffset: Int = 0,
        length: Int = buffer.size - bufferWriteOffset
    ): ReadResult
}
