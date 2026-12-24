# Morsebook Android app architecture

This draft covers the three-screen, on-device MVP in the [functional requirements](functional-requirements.md). The proposed Android app has one activity for navigation and a foreground service for active playback. Screens can disappear while the listener keeps hearing Morse and the app keeps saving their place.

## Modules and ownership

Gradle builds the Android app and CLI against the shared Kotlin core and its generated Protobuf classes. The [standalone Python builder](../tools/catalog/README.md) uses the same schema to prepare the Android catalog. Keep Compose, Android audio APIs and persistence in `:app`, with packages for UI, data and playback. Use constructor injection and share repository instances between the activity and service through an application-scoped container. [Android architecture recommendations](https://developer.android.com/topic/architecture/recommendations)

| State | Owner | Lifetime |
| --- | --- | --- |
| Book IDs, titles, chapter order and chapter text | Application-scoped local library of installed chapter files | App installation. Give each book and chapter a stable ID across updates. |
| Chapter status and bookmark | Reading repository backed by Room | Across launches. A missing row means unread. The only persisted position is the integer source offset of the audible word’s start. |
| Last book and chapter actually played | Reading repository, in the same Room database | Across launches. Update when audio starts, including automatic continuation. Both Now Playing icons use this record. |
| CW speed and tone frequency | Settings repository backed by Preferences DataStore | Across launches. Save each change and expose the pair as a flow. Use core defaults on first launch. |
| Selected chapter, playback phase (paused, starting, playing), current audible word | Playback controller shared by UI and service in one process | Live session. Initialize paused from durable state on cold start. |
| Back stack, expanded menus and scrolling | Navigation host and Compose | UI lifetime, with saved UI state for recreation. |

Storage returns a reading snapshot containing committed bookmarks, read chapters, Last Played and load status. Playback initializes its paused selection from Last Played and merges repaired history without changing the live selection or phase. Room groups a chapter's transition to partially read and its last-played update in one transaction when playback starts. The controller uses a pure Kotlin function to select the next eligible chapter at completion. [Data layer](https://developer.android.com/topic/architecture/data-layer) · [Domain layer](https://developer.android.com/topic/architecture/domain-layer)

Keep reading history and settings on the originating device. Configure Android backup rules for the supported OS versions to exclude the Room database and DataStore files from cloud backup and device-to-device transfer. [Android backup rules](https://developer.android.com/identity/data/autobackup)

### Catalog and installed books

The [v1 schema](../core/src/main/proto/morsebook/v1/book.proto) defines a CatalogEntry with an ordered list of Book editions. The offline search asset is a gzip stream of length-delimited CatalogEntry messages. Python groups and orders the editions. Each Book carries a stable edition ID, title, a single source, individual authors and subjects. Only the source identifies a download target. Find Books reads it on demand. New libraries are empty.

For Gutenberg #1342 the catalog assigns `pg-1342` as the book ID and stores `1342` as the source’s external ID. Installation copies the full message, fills in ordered chapters and writes one undelimited `books/pg-1342/book.pb`. The directory name must equal the book ID. Each chapter has a separate UTF-8 `<chapter-id>.txt` file. Its length counts UTF-16 code units in the saved text, matching Kotlin `String.length` and Room offsets. An optional supplied cover lives alongside these files as `cover.jpg` or `cover.png`. The installer publishes the entire staged directory atomically.

The Library reopens these files independently of search. Room keys remain the book and chapter IDs. Preserve both across upgrades. Add fields with fresh numbers and defaults that work for older records. Reserve removed field numbers and names. Keep the [initial binary fixtures](src/fixtures/assets/books) unchanged when testing future readers. Development installs predating the final v1 field numbering need a data reset.

## Screens and data flow

Each destination has a ViewModel that combines repository flows and live playback state into an immutable `StateFlow` of screen state. The route collects with `collectAsStateWithLifecycle()` and passes values and callbacks to the screen composable. A tap invokes a ViewModel action. Playback actions reach the controller, and the resulting state flows back to every observing screen. A screen may stop collecting at any time. The service keeps playback and checkpointing active independently. [Guide to app architecture](https://developer.android.com/topic/architecture) · [UI layer](https://developer.android.com/topic/architecture/ui-layer)

- **Library** lists installed books and marks the book last played. Opening a book changes only the route. Its plus button opens **Find Books**.
- **Find Books** searches the title and authors of the first supported edition in each entry and displays that edition. Selecting a result opens **Book Details**. Adding an edition publishes its chapters to the local library and opens **Book**.
- **Book** takes a book ID and joins the ordered chapters with reading progress. Unread rows have no progress indicator, partially read rows show the audible or saved word’s position within the chapter text, and read rows show a checkmark. The last-played icon is independent of status. Tapping a chapter selects it and opens Now Playing. Long-press actions send explicit mark-read or mark-unread commands.
- **Now Playing** follows the controller's selected chapter, including automatic transitions. It renders Play/Pause, Restart and the two app-wide settings. For example, playing chapter 2 and then opening chapter 5 shows chapter 5 paused. Chapter 2 keeps its icon until another chapter actually plays.

On cold start, load installed metadata, settings and reading state before choosing the initial route. Open Now Playing paused if the stored chapter exists, otherwise open Library. Restore the back stack and reconnect to the live selection when the activity is recreated in the same process. After process death, the cold-start rule takes precedence even if Android supplies saved navigation state. Recreating the UI must never issue a select, pause or play command as a side effect of drawing a screen.

## Playback and recovery

A user-initiated Play starts a foreground service of type `mediaPlayback` with a playback notification. Declare the foreground-service permissions for media playback. The service owns audio focus, a streaming `AudioTrack`, and the worker that pulls PCM from `MorsePcmStream`. Route UI commands, notification controls, focus loss and playback completion through one serialized controller. Whenever active playback pauses, persist the source offset of the audible word’s start and release audio resources when idle. Keep the paused selection available while the process lives. The choice of a higher-level player remains open. [Foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types#media)

Play enters the starting phase while the service acquires focus and prepares output. When the playback head first advances into this chapter’s frames, the controller enters playing and commits the chapter status, starting word and last-played IDs together. Apply the same rule to automatic continuation. If focus is denied or output initialization fails before that point, release the attempt’s resources and return to paused with the attempted chapter selected. Its prior status, resume position and the last-played record survive the failure.

Pause or a chapter switch during startup samples the playback head before flushing. If a frame already played, process the start transition before checkpointing. Otherwise cancel the attempt without a reading-state write. Ignore late events from the canceled attempt.

| Command | Transition |
| --- | --- |
| Play | Resume a partially read chapter at its saved word. Start an unread or read chapter at the first playable word. As audio starts, mark the chapter partially read and record it as last played. |
| Pause or select another chapter | Capture the audible word before flushing queued audio. Pause saves that position. Switching also selects the destination paused and preserves both chapters' statuses. Selecting the current chapter leaves the session as it is. |
| Seek | A tap seeks to the selected word and checkpoints it. Restart seeks to the first playable word and updates any existing bookmark. Both preserve playing or paused mode. |
| Mark read or unread | Persist the chosen status and clear the bookmark. Marking the playing chapter read pauses it and keeps it selected. Editing another chapter leaves playback running. |
| Final audio frame heard | Mark the chapter read. Start the first later unread or partially read chapter in this book at its usual starting position. If there is none, keep the finished chapter selected and paused. Its next Play starts at the first playable word. |

### From PCM frames to saved words

Request a 500 ms mono PCM16 AudioTrack buffer, respecting the platform minimum. The worker renders into one reusable array sized to the actual track buffer and retries any unwritten portion before reading again. Pad each nonempty partial final read with silence, including a chapter that fits in its first read. Complete playback when the head reaches the last real frame. If word 12 is audible while word 13 is queued, Pause saves word 12 and Resume begins at its first mark. The Book ViewModel computes the progress ratio on demand for display by dividing the audible or saved word’s source offset by the catalog’s chapter text length using floating-point division. Both values use UTF-16 code units, so the Book screen can draw the bar without opening the chapter text file.

Publish each speed or tone edit immediately. Settings changes use the current AudioTrack and leave the playback session and reading history intact. A text seek attempts to save the resolved word on the playback worker, resets the checkpoint interval, and leaves a paused chapter paused. If saving fails, show the warning and keep the selected word as the in-memory bookmark.

Attempt a checkpoint every ten seconds of played audio, including with the screen locked. Each attempt starts the next interval even if Room rejects the write. Keep playing on a periodic failure. Pause and focus loss still release output, and chapter selection still opens the destination paused.

The controller keeps the latest attempted position in its bookmark map and tracks unsaved chapter keys. Now Playing shows a warning while any key remains. The next normal save for that chapter uses the current position. A successful start, checkpoint, status change or completion clears only that chapter’s key. Deleting a book drops its keys. There is no queued retry that could replay an obsolete offset. A rejected first-frame transaction stops playback with prior history intact. A rejected completion leaves playback paused and prevents automatic continuation.

Serialize periodic saves with pause, switch, restart, manual status edits and completion. Associate frame callbacks with their stream instance so a flushed track cannot overwrite a later position or complete a different chapter. After process loss, restore the last committed word and wait for Play.

### Core stream interface

Call `MorsePcmStream.open` with `StreamOptions` containing the full chapter text, sample rate and an optional UTF-16 text start offset. Pass speed and tone to each `read`. Core starts at the latest playable word beginning at or before the offset, using the first word if the offset precedes it. This also resolves bookmarks after chapter edits. Reuse the selected chapter’s stream for seeks, calling `seekToWord` to reset synthesis at the resolved word. A playing seek flushes the output and resets the frame mappings. Track the exclusive frame accepted by the output across partial writes. When settings change, re-render the local buffer starting at the first word with zero accepted frames, preserving the preceding gap and starting synthesis fresh at that boundary. Persist settings with an application-scoped writer that saves the newest pending pair after the current write. [Core API](../core/src/main/kotlin/com/github/danieladams456/morsebook/MorsePcmStream.kt)

The worker calls `read` with its existing PCM buffer. The returned `ReadResult` contains the frame count and a `WordPosition` for each word whose first mark begins in this read. Source offsets stay relative to the original chapter across resumes. Frame offsets are relative to the first frame written by this call. The CLI uses `framesWritten` to write the PCM to its output file.

The worker adds the read’s starting frame to each reported frame offset. The latest start crossed by the playback head supplies the bookmark, even halfway through a read. A read can contain several word starts or continue a long word without introducing a new one.

For highlighting, each word supplies the half-open UTF-16 range `[sourceStart, sourceEndExclusive)`. The range covers the printed word, including any straight or curly apostrophe directly between ASCII letters. Playback skips that apostrophe and uses the usual letter gap. Any other run of unplayable characters between words produces one seven-unit gap. [Word definition](../GLOSSARY.md#language)

## Implementation references and checks

In the inspected Now in Android checkout, `ForYouViewModel` uses `stateIn` to expose observable screen state. The outer `ForYouScreen` collects it with lifecycle awareness and passes callbacks to a content composable. Its user-data repository hides the preferences data source, and its ViewModel tests supply fake repositories. Those are direct models for Morsebook's Book screen, settings repository and screen tests. [ViewModel][nia-vm] · [Screen][nia-screen] · [Repository][nia-repo] · [ViewModel tests][nia-test]

Test chapter selection and status transitions on the JVM with a fake catalog, reading repository and audio output whose played-frame count advances independently of queued frames. Cover pause mid-word, skipped read chapters, stale completion after a switch, and finishing the last eligible chapter. With later words staged locally, test settings changes immediately before and after the device accepts the first frame of a word. Verify continuous PCM, device-head highlighting, and that only eligible words use the new settings. Exercise focus denial, output initialization failure and cancellation before the first frame. Check that a stale start callback cannot move the last-played icon. Use Android integration tests for Room transactions and routing. Play chapter 2, select chapter 5 without playing it, and recreate the activity. Expect chapter 5 paused. Repeat with process death and task restoration. Expect chapter 2 paused. On a device, verify that locking the screen preserves audio and checkpoints, then kill the process and check that reopening restores the saved word paused.

The planned Now Playing bar can observe the same controller. Catalog search and normalization live in the core catalog package. The app catalog package owns browsing, downloading, and publishing local chapters.

[nia-vm]: https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/feature/foryou/impl/src/main/kotlin/com/google/samples/apps/nowinandroid/feature/foryou/impl/ForYouViewModel.kt
[nia-screen]: https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/feature/foryou/impl/src/main/kotlin/com/google/samples/apps/nowinandroid/feature/foryou/impl/ForYouScreen.kt
[nia-repo]: https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/core/data/src/main/kotlin/com/google/samples/apps/nowinandroid/core/data/repository/OfflineFirstUserDataRepository.kt
[nia-test]: https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/feature/foryou/impl/src/test/kotlin/com/google/samples/apps/nowinandroid/feature/foryou/impl/ForYouViewModelTest.kt
