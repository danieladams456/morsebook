ASCII letters are case insensitive. Digits use International Morse. A straight or curly apostrophe between ASCII letters is silent and stays inside the word, so `don't` and `don’t` both play as `DONT`. All other runs of unplayable characters separate words with a single word gap. Playback starts and ends at a mark. Marks last one or three units. Gaps within characters, between characters and between words last one, three and seven units respectively. Each unit is 1.2 / WPM seconds. Fractional samples carry forward between segments. Each mark has a raised-cosine attack and release of up to 5 ms.

Call `MorsePcmStream.open` with `StreamOptions` containing the original text, sample rate, and optional text start offset. Offsets are UTF-16 code units. The stream resolves an offset to the latest playable word starting at or before it, or the first playable word if the offset precedes it. `wordAt(sourceOffset)` resolves that word read-only without mutating playback state, and `seekToWord(sourceOffset)` uses the same rule to seek and return the resolved source range. `seekByDuration(offset, wpm)` seeks relative to the stream’s current Morse-unit position at `wpm`, resolving to the covering word (clamped to the first and last playable words). The next read begins at that word’s first mark, including after EOF or when seeking within the current word. Unplayable text returns no range and produces no frames.

Pass the WPM and tone together on each `read`. A word uses the pair supplied when its first frame is rendered, including for its trailing gap. A read can span multiple words and reports each word that starts in that read using a frame offset relative to the requested slice along with `frameCount` through the word’s final mark (excluding any trailing inter-word gap, floored by at most one frame for fractional unit sample lengths so it never exceeds synthesized frames). For buffered output, seek to the first word whose frames are still entirely local and render again with the new settings. Seeking starts with fresh tone phase and sample rounding.

The stream derives mark timing, ramp length in samples, and tone phase increment from its sample rate and the settings in effect at the start of each word.

```kotlin
val stream = MorsePcmStream.open(StreamOptions(text = "CQ TEST", sampleRateHz = 48_000))
val buffer = ShortArray(4096)
val settings = SynthesisOptions(wpm = 20, toneHz = 500)
val first = stream.read(settings, buffer)
// After consuming the first buffer, pass the edited settings on the same stream.
val next = stream.read(settings.copy(wpm = 25, toneHz = 600), buffer)
```
