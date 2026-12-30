# Morsebook Android app architecture

One activity presents the five [screens](../GLOSSARY.md). Playback and library state belong to the application process. A foreground service keeps active playback running while the activity is off screen.

## Modules and ownership

The Android app and CLI depend on `:core`. Synthesis and word boundaries live in the core root package. Search, provider normalization and the reader live in its catalog package. The CLI writes WAV files and the independent Python validator measures them. Synthesis and catalog code share a Gradle module, so the CLI distribution also carries the protobuf runtime.

Source records store provider facts and omit scores. The [Python builder](../tools/catalog/README.md) and offline analysis both call `generate_groups()` to create scored `Book` records and order groups. The published catalog retains those scores. The neutral `:catalog` project resolves the pinned compressed asset once for the JVM audit and Android. Android adds it after asset merging and checks APK and bundle entries.

| State | Owner | Lifetime |
| --- | --- | --- |
| Book IDs, titles, chapter order and chapter text | Application-scoped local library of installed chapter files | Until deletion or replacement. Compatible repairs preserve chapter IDs. |
| Full-res cover art | Application-scoped `CoverCache` (`cacheDir/covers/`), durable `books/<id>/cover.img`, and in-memory `CoverBitmapCache` | Disk LRU cache holds up to 20 MiB / 14 days; installed covers and `.cover-unavailable` sentinels live with the book directory until deletion or repair; `CoverBitmapCache` holds decoded software `ARGB_8888` bitmaps within a 4–24 MiB LRU budget and trims on `onTrimMemory` / `onLowMemory`. |
| Chapter status and bookmark | Room reading DAO | Across launches. A missing row means unread. The only persisted position is the integer source offset of the audible word’s start. |
| Last book and chapter actually played | Room reading DAO | Across launches. Update when audio starts, including automatic continuation. Both Now Playing icons use this record. |
| CW speed, tone frequency and text mode | PlaybackSettings backed by Preferences DataStore | Across launches. The runtime queues the latest settings snapshot for saving. Use defaults on first launch. |
| Selected chapter, playback phase (paused, starting, playing), current audible word | Playback controller shared by UI and service in one process | Live session. Initialize paused from durable state on cold start. |
| Route, expanded menus and scrolling | MainActivity and Compose | Saveable route state survives same-process recreation. Menus are transient. |

MorseApplication lazily creates the Room DAO, LocalLibrary, PlaybackRuntime, shared `httpClient` (`OkHttpClient`), CoverCache, CoverLoader, CoverRepository and CoverBitmapCache (trimming/evicting on `onTrimMemory` and `onLowMemory`). `createCoverFetcher()` is an open hook returning `NetworkCoverFetcher(httpClient)` by default and `null` in offline fixture applications (`FixtureApplication`, `TestApplication`) so tests make zero cover network requests. The library exposes separate flows for installed, unavailable and pending-deletion books. LibraryCoordinator loads the initial reading snapshot with one-shot reads. PlaybackRuntime publishes a PlaybackState flow.

The snapshot contains committed bookmarks, read chapters, Last Played and load status. Playback initializes its paused selection from Last Played and merges repaired history without changing the live selection or phase. Room commits the partially read status, starting word and last-played IDs together when audio first advances.

Android backup rules exclude the Room database and DataStore files from cloud backup and device-to-device transfer.

### Catalog and installed books

The [v1 schema](../core/src/main/proto/morsebook/v1/book.proto) defines a CatalogEntry with an ordered list of Book editions. The offline search asset is a gzip stream of length-delimited CatalogEntry messages. Python groups and orders the editions. Each Book carries a stable edition ID, title, optional subtitle, a single source, individual display-ready authors and subjects. Only the source identifies a download target. Find Books reads it on demand. New libraries are empty.

For Gutenberg #1342 the catalog assigns `pg-1342` as the book ID and stores `1342` as the source’s external ID. Installation copies the full message, fills in ordered chapters and writes one undelimited `books/pg-1342/book.pb`. The directory name must equal the book ID. Each chapter has a separate UTF-8 `<chapter-id>.txt` file. Its length counts UTF-16 code units in the saved text, matching Kotlin `String.length` and Room offsets. The installer publishes the entire staged directory atomically with text and `book.pb` only—cover art is always fetched and persisted post-install and never blocks or fails installation or repair.

Full-res cover art uses a two-layer pipeline (`CoverRepository` → `CoverLoader` → `CoverCache` + `CoverFetcher`, plus `LibraryCoordinator`) without modifying `book.proto` or rewriting `book.pb`:
- **URL derivation** (`CoverRepository`): Standard Ebooks derives the textless GitHub Raw cover (`https://raw.githubusercontent.com/standardebooks/<repo>/master/images/cover.jpg`, using the 100-character underscore slug matching `tools/catalog/github.py`) and never extracts titled EPUB covers; Project Gutenberg derives `https://www.gutenberg.org/cache/epub/<number>/images/cover.jpg`.
- **Layer 1 (`CoverLoader` over `CoverCache` in `cacheDir/covers/` and `CoverFetcher`)**: `CoverCache` stores extensionless files keyed by lowercase hex `SHA-256(url)` via temp file + atomic move and enforces a 20 MiB LRU cap and 14-day TTL. `CoverFetcher` (`NetworkCoverFetcher` + `transcodeCoverImage`) validates HTTP `Content-Type` before reading the body, checks JPEG/PNG/WebP portrait bounds (`width >= 240`, aspect `1.15..1.9`, decompression-bomb limits), downsamples preserving aspect ratio to fit within `600 × 900` without upscaling, and encodes lossy WebP (quality 82) before writing to disk. `CoverLoader` enforces a 3-permit concurrency cap across distinct URLs, coalesces concurrent requests per URL with ref-counted cancellation, caches session 404/invalid URLs in a bounded map, and applies a 15-second transient failure cooldown.
- **Layer 2 (`books/<id>/cover.img` and `.cover-unavailable` via `CoverRepository` + `LibraryCoordinator`)**: Promoted post-install via `LibraryCoordinator` under its mutation mutex (without reserving playback). Missing, empty or corrupt cover files never fail book validation or quarantine a book. A 404/410/oversize/invalid response writes 0-byte `.cover-unavailable` to stop future retries; transient failures persist nothing and retry once per book navigation after the cooldown; disabled fetchers never write `.cover-unavailable`. List screens (**Library** and **Find Books**) never initiate cover downloads; **Book Details** previews into Layer 1 (cancelling on Back, or handing off seamlessly to post-install promotion on add/repair), and **Book** / **Now Playing** ensure the durable cover on navigation.
- **Display and in-memory LRU cache (`CoverBitmapCache` + `BookCoverArt`)**: `CoverBitmapCache` decodes cover files and embedded thumbnails off the main thread (`Dispatchers.IO`) with `inJustDecodeBounds` safety checks, power-of-two `inSampleSize` downsampling for target pixel dimensions, and software `ARGB_8888` bitmaps (never recycled on eviction, reusable directly with `extractCoverTint`). Synchronous `peek*` lookups perform zero disk I/O while off-thread loads validate `(length, lastModifiedMillis)` stamps with a SHA-256 content-digest fallback when `mtime` advances on a same-length file (so `CoverCache` disk-LRU access-time updates reuse cached bitmaps across all sizes while genuine content replacements or deletions still invalidate automatically). `BookCoverArt` renders both Standard Ebooks and Project Gutenberg covers clean and full-bleed in a 2:3 frame with subtle ambient elevation and an exact 1 px translucent edge highlight, falling through installed file → Layer 1 cache → embedded thumbnail → a consistent 2:3 pluggable fallback slot.

The Library reopens these files independently of search. Room keys remain the book and chapter IDs. Preserve both across upgrades. Add fields with fresh numbers and defaults that work for older records. Reserve removed field numbers and names. Keep the [initial binary fixtures](src/fixtures/assets/books) unchanged when testing future readers. Development installs predating the final v1 field numbering need a data reset.

## Screens and data flow

LibraryBrowser collects playback state with `collectAsStateWithLifecycle()` and navigates with a Navigation 3 `NavDisplay` over a saveable `SnapshotStateList<Route>`. `ChapterViewport` is scoped to its `Route.NowPlaying` entry, and Find Books and Book Details share a `CatalogBrowserModel` scoped to `Route.Catalog`; popping either entry clears its `ViewModelStore`.

- **Library** lists installed books and marks the book last played. Opening a book changes only the route. Its plus button opens **Find Books**.
- **Find Books** searches the title, subtitle and authors of the first supported edition in each entry and displays that edition. Selecting a result opens Book Details.
- **Book Details** shows the edition and provider. Adding or repairing an edition publishes its chapters to the local library and opens Book.
- **Book** takes a book ID and joins the ordered chapters with reading progress. Unread rows have no progress indicator, partially read rows show the audible or saved word’s position within the chapter text, and read rows show a checkmark. The last-played icon is independent of status. Tapping a chapter selects it and opens Now Playing. Long-press actions send explicit mark-read or mark-unread commands.
- **Now Playing** follows the controller's selected chapter, including automatic transitions. It renders a compact 2:3 cover-above-prose layout over a shared edge-to-edge cover-tinted atmospheric backdrop (`CoverBackdrop` + `rememberCoverTint`), fading smoothly into `#0F131A` before the open borderless reading surface, with smooth tint crossfades across Book changes, a solid circular antique-gilt Play/Pause hero button with a subtle circular loading ring during `Phase.Starting`, and a gentle cover scale spring between paused (`0.94×`) and playing (`1.0×`). For example, playing chapter 2 and then opening chapter 5 shows chapter 5 paused. Chapter 2 keeps its icon until another chapter actually plays.

The process playback runtime owns the current LibraryCoordinator. Activity and service launches share its startup result. On an I/O dispatcher the coordinator opens LocalLibrary, which discards unfinished staging, retries confirmed repairs and validates installed folders. It then retries pending deletions before loading history. PlaybackRuntime queues early commands until the controller receives the initial snapshot and settings. After successful recovery it submits each command separately in arrival order, so a playback failure cannot invalidate the library. If recovery fails, the runtime publishes Failed and rejects both queued and later service starts, invoking each stop callback. Retry creates a fresh coordinator on the same runtime and returns to Loading. Only Ready exposes the library, including a genuinely empty one. Commands rejected during a failed attempt stay rejected across retries. Media receives a metadata lookup and can post a cold-start notification without opening the library.

The coordinator serializes all editions’ file and history mutations with one mutex. It releases the mutex for downloads and conversion, then checks installation state again before committing. The worker acknowledges a reservation for the affected edition and pauses it if selected. Other editions can keep playing. A live repair reads history against staged text and queues the snapshot only after publication succeeds. The UI presents confirmation, fallback and failure messages. See [library recovery](library-decisions.md).

The UI waits for history loading to finish. It opens Now Playing paused for a restored selection or Library otherwise. A failed history read surfaces a warning. Activity recreation keeps a selected but unplayed chapter. After process death MainActivity discards saved routes from the previous process and uses durable history instead.

## Playback and recovery

Play starts PlaybackService in the foreground with a media notification. It forwards requests to PlaybackRuntime, whose single worker serializes controller commands, focus changes, audio ticks and checkpoints. AndroidAudio handles focus and AudioTrack output. Pausing releases audio resources. The runtime, paused selection and settings writer survive service teardown until process exit.

Play enters the starting phase while the runtime acquires focus and prepares output. When the playback head first advances into this chapter’s frames, the controller enters playing and commits the chapter status, starting word and last-played IDs together. Apply the same rule to automatic continuation. If focus is denied or output initialization fails before that point, release the attempt’s resources and return to paused with the attempted chapter selected. Its prior status, resume position and the last-played record survive the failure.

Pause or a chapter switch during startup samples the playback head before flushing. If a frame already played, process the start transition before checkpointing. Otherwise cancel the attempt without a reading-state write. Ignore late events from the canceled attempt.

| Command | Transition |
| --- | --- |
| Play | Resume a partially read chapter at its saved word. Start an unread or read chapter at the first playable word. As audio starts, mark the chapter partially read and record it as last played. |
| Pause or select another chapter | Capture the audible word before flushing queued audio. Pause saves that position. Switching also selects the destination paused and preserves both chapters' statuses. Selecting the current chapter leaves the session as it is. |
| Seek | A tap seeks to the selected word and checkpoints it. Restart seeks to the first playable word and updates any existing bookmark. Both preserve playing or paused mode. |
| Next | Select the next eligible chapter, continuing playback if active. |
| Mark read or unread | Persist the chosen status and clear the bookmark. Marking the playing chapter read pauses it and keeps it selected. Editing another chapter leaves playback running. |
| Final audio frame heard | Mark the chapter read. Start the first later unread or partially read chapter in this book at its usual starting position. If there is none, keep the finished chapter selected and paused. Its next Play starts at the first playable word. |

### From PCM frames to saved words

Request a 500 ms mono PCM16 AudioTrack buffer, respecting the platform minimum. The worker renders into one reusable array sized to the actual track buffer and retries any unwritten portion before reading again. Pad each nonempty partial final read with silence, including a chapter that fits in its first read. Complete playback when the head reaches the last real frame. If word 12 is audible while word 13 is queued, Pause saves word 12 and Resume begins at its first mark. PlaybackState.progress computes the progress ratio on demand for display by dividing the audible or saved word’s source offset by the catalog’s chapter text length using floating-point division. Both values use UTF-16 code units, so the Book screen can draw the bar without opening the chapter text file.

Publish each speed or tone edit immediately. Settings changes use the current AudioTrack and leave the playback session and reading history intact. A text seek attempts to save the resolved word on the playback worker, resets the checkpoint interval, and leaves a paused chapter paused. If saving fails, show the warning and keep the selected word as the in-memory bookmark.

Attempt a checkpoint every ten seconds of played audio, including with the screen locked. Each attempt starts the next interval even if Room rejects the write. Keep playing on a periodic failure. Pause and focus loss still release output, and chapter selection still opens the destination paused.

The controller keeps the latest attempted position in its bookmark map and tracks unsaved chapter keys. Now Playing shows a warning while any key remains. The next normal save for that chapter uses the current position. A successful start, checkpoint, status change or completion clears only that chapter’s key. Deleting a book drops its keys. There is no queued retry that could replay an obsolete offset. A rejected first-frame transaction stops playback with prior history intact. A rejected completion leaves playback paused and prevents automatic continuation.

Serialize periodic saves with pause, switch, restart, manual status edits and completion. Associate frame callbacks with their stream instance so a flushed track cannot overwrite a later position or complete a different chapter. After process loss, restore the last committed word and wait for Play.

### Core stream interface

Call `MorsePcmStream.open` with `StreamOptions` containing the full chapter text, sample rate and an optional UTF-16 text start offset. Pass speed and tone to each `read`. Core starts at the latest playable word beginning at or before the offset, using the first word if the offset precedes it. This also resolves bookmarks after chapter edits. Reuse the selected chapter’s stream for seeks, calling `seekToWord` or `seekByDuration` to reset synthesis at the resolved word. A playing seek flushes the output and resets the frame mappings. Track the exclusive frame accepted by the output across partial writes. When settings change, re-render the local buffer starting at the first word with zero accepted frames, preserving the preceding gap and starting synthesis fresh at that boundary. PlaybackSettings validates stored speed, tone and text mode independently against the same core ranges and valid text modes used by synthesis and the controls. Only a missing or invalid field takes its default. Persist settings with an application-scoped writer that saves the newest pending snapshot after the current write. [Core API](../core/src/main/kotlin/com/github/danieladams456/morsebook/MorsePcmStream.kt)

The worker calls `read` with its existing PCM buffer. The returned `ReadResult` contains the frame count and a `WordPosition` for each word whose first mark begins in this read, including `frameCount` through the word’s final mark (excluding the trailing inter-word gap). Source offsets stay relative to the original chapter across resumes. Frame offsets are relative to the first frame written by this call. `wordAt` resolves offsets read-only without mutating stream state. The CLI uses `framesWritten` to write the PCM to its output file.

AndroidAudio extends the unsigned 32-bit AudioTrack head by accumulating successive frame deltas modulo 2³². The worker samples many times per wrap. A new output or a flush starts the count at zero, keeping the head and render queue on the same timeline.

The worker adds the read’s starting frame to each reported frame offset and tracks both start and mark-end frames together. The latest start crossed by the playback head supplies the audible word and bookmark, even halfway through a read; the latest mark-end reached by the head supplies `completedWord` on `ChapterPassage`. A read can contain several word starts or continue a long word without introducing a new one.

For highlighting, each word supplies the half-open UTF-16 range `[sourceStart, sourceEndExclusive)`. The range covers the printed word, including any straight or curly apostrophe directly between ASCII letters. Playback skips that apostrophe and uses the usual letter gap. Any other run of unplayable characters between words produces one seven-unit gap. [Word definition](../GLOSSARY.md#language)

## Verification

Root `check` runs module checks, validator tests and CLI audio acceptance. The JVM playback tests use a controllable playback head to separate rendered frames from audible progress. [Local and CI host checks](../README.md#run-host-and-device-tests) add buildSrc and Python catalog fixtures, the JVM catalog audit, debug assembly and the pin and snapshot comparison (Compose screenshot baselines are paused during UI 2.0 until `#104`).

[PR CI](../.github/workflows/ci.yml) and the full local suite also cover instrumentation, captured audio, lock-screen checkpoints, process loss and Maestro journeys. See the [test plan](test-plan.md) for manual and release checks.

## Catalog publication

The publication workflow compares uncompressed framed streams and exact provider IDs against main. It verifies compressed assets and the companion snapshot before reusing a release. A signed branch and human-reviewed PR promote the pin.
