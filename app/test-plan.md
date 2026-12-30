# Morsebook Android MVP test plan

The installed MVP verification results include the calibrated fixtures, signed release outcomes, and outstanding checks. [Issue #10 verification results](https://github.com/danieladams456/morsebook/issues/10#issuecomment-7503573591)

The most expensive playback bug is silently saving the wrong place. Drive the controller from tests that can advance the speaker’s playback head independently of the render queue. Use the device to establish that Android really advances that head, keeps the service alive behind the lock screen, and restores durable state after process loss. Use Maestro for the handful of promises a listener can verify through the shipped UI.

This plan covers all five screens, playback, and on-device persistence. It also covers finding and downloading Standard Ebooks and Gutenberg books for offline playback. The layers and cadence below adapt Android’s testing pyramid to a media app. [Functional requirements](functional-requirements.md) · [Architecture](architecture.md) · [Android testing strategies](https://developer.android.com/training/testing/fundamentals/strategies)

## Starting point

Prepare the [offline catalog](../README.md#build-android-with-the-offline-catalog) before Android tests. The neutral `:catalog` project stages the pin. Kotlin modules include `:core`, `:cli` and `:app`. They use JUnit 4, JDK 25 and Java 17 targets. Core already exercises mark/gap timing, buffer slices, option changes and positions across resumes. CLI tests cover rendering. App tests validate the generated catalog and the original installed Protobuf fixtures. The Python/NumPy validator independently measures generated WAV files and tests its ability to detect bad pitch, truncation and word gaps. Keep these checks as the synthesis reference. [Root build](../build.gradle.kts) · [Validator instructions](../validator/README.md)

Run the [catalog gates](../tools/catalog/README.md#catalog-verification) on
the same resolved asset. With networking disabled and no OPFs, the pinned
pair must pass even after a scoring change. Python fixtures change one author
without changing counts, roll back only the manifest, swap tied results and
editions, alter a generated score and append a second gzip member. Exercise
integer bounds in Python and Gradle. Kotlin fixtures reject chapters and
revision on alternate editions and verify that installation clears stale
revision when a download supplies none. Keep named search examples separate
from generic reader tests.

Run `./gradlew --offline :core:validateCatalog` with a warm cache and confirm
no Android tasks run. Add `:app:assembleDebug` and compare the SHA-256 of
`catalog/build/generated/offlineCatalog/catalog.pb.gz` with the APK's
`assets/catalog.pb.gz`. Both consumers must use the same staged bytes.
Python fixtures rescore unchanged source facts, compare study and published
group order, and inject failures before writing, during encoding and after
partial publication to check that only caches and baseline inputs survive.

Normal builds start with an empty Library. Android instrumentation copies the two installed books from the test APK. For process-loss and Maestro journeys, `./gradlew -PdeviceFixtures :app:installDebug` packages the same fixtures and a test application in the debug APK so clearing app data works offline.

## When to write the test

| Implementation slice | Order | First piece of evidence |
| --- | --- | --- |
| Catalog validation, bookmark resolution, progress fraction and successor selection | **TDD**. Start with a small table of literal inputs and expected results. Implement one failing example at a time. | A read chapter between two eligible chapters is skipped. A later eligible chapter in another book is never returned. |
| Playback controller, checkpoint scheduling and settings changes | **TDD**. Start with a failing command sequence against fakes. Add the smallest transition, rerun, then refactor while green. | Queue three words, advance the head into the second, pause, and assert that the second word’s source offset was saved before flush. Extend to cancellation and late callbacks before wiring up AudioTrack. |
| Repository contracts, ViewModels and navigation decisions | **TDD** for observable behavior. Run the reading contract against a fake first, then against Room on Android. | Playing chapter 2 and selecting 5 yields selected chapter 5 and last-played chapter 2. Test that distinction before implementing either icon or startup routing. |
| Compose interactions | Write the component behavior test alongside the first functional screen, before filling in the action handler. Build the visual layout first where the design is still changing. | Long-press a partial chapter, choose Mark as read, and verify the row exposes its new state. Record visual baselines once the layout has been reviewed. |
| AudioTrack, focus, foreground service, notification, Room/DataStore and lifecycle wiring | **Code first in a thin vertical slice**, followed immediately by integration tests on an emulator. Android must supply the actual behavior. Keep policy in the already-tested controller. | Deliver Play → advancing head → first durable bookmark on one chapter. Exercise real database reopen and real service lifecycle before expanding to the entire book. |
| Release flows and visual regressions | **Test second** when labels, navigation and rendered output exist. Write the acceptance expectations before implementation so the authoring agent has an independent oracle. | Run the checked-in Maestro flows on fixture-enabled debug builds and the manual release checks below on the signed candidate. Make a deliberate local regression and confirm the relevant assertion fails. |

For a reported bug, first reproduce it at the lowest layer that can observe it, fix it there, and retain the regression case. A lock-screen-only failure needs a device reproducer even when the eventual fix is a few lines of Kotlin.

## Host tests and fixtures

Place Kotlin policy, repository contract and ViewModel tests in `app/src/test`. Use JUnit 4 and coroutine test dispatchers with virtual time. Construct a small ordered catalog with two books, mixed statuses, a partially read successor with a known bookmark, and a chapter long enough for multiple checkpoints. Include punctuation, unsupported characters and a supplementary Unicode character before a playable word. Specify expected UTF-16 offsets directly in the fixture. Validate every shipping asset for stable unique identifiers, chapter order and at least one playable word.

Give the controller a fake focus owner, audio output, clock, reading store and settings store. The output records frames submitted, frames played, session identity, pause and flush. Tests explicitly move the head and deliver events from old sessions. A recording repository exposes committed writes and their order. In a second set of feature tests, run the real core stream through the fake output so that conversion of read-relative frame offsets to chapter-relative playback positions is exercised.

| Case | Observable pass condition |
| --- | --- |
| Play and startup | Unread and read chapters start at their first playable word. Partial chapters resume at the saved word. Queuing audio leaves history untouched. The first played frame commits partially read status, starting offset and both last-played IDs together. Focus denial or output initialization failure releases resources, returns to paused and preserves prior history. |
| Startup race | Pause or switch just before the first played frame, then repeat just after it with the callback still pending. Only the second run records the start. A delayed start or completion from the old output cannot change the current selection, icons or history. |
| Position and periodic saves | Cover several word starts in one read, a word spanning reads, exact boundaries and later words already queued. Advance virtual playback across successive ten-second intervals and verify a committed audible-word offset each time. Interleave a pending periodic save with switch, restart, manual mark and completion. The newest transition survives. |
| Settings and interruptions | Change speed and tone mid-word and verify that staged words with zero accepted frames use the final pair. Delay the settings write and verify playback, pause, and chapter completion are independent of the save. A paused edit preserves position and silence. Focus loss during play checkpoints and releases output. |
| Selection, restart and status | Reopening the playing chapter or browsing lists leaves playback running. Selecting another chapter pauses and checkpoints the outgoing one without starting the destination. Restart from playing and paused returns to the first word in the same mode. Manual mark-read/mark-unread clears the bookmark. Marking the playing chapter read pauses it and keeps it selected. Editing another chapter leaves output advancing. |
| Save failures | Reject one save and then repeated saves during periodic checkpoints, pause, focus loss, chapter switches, seek and restart. Check continued audio, ten-second spacing, output release and paused selection as appropriate. Verify the warning survives saves to another chapter. Recover using the newest word and check that stale ticks cannot undo a seek or status edit. Reopen from committed history while a save is pending. |
| Settings recovery | Store a speed just outside each bound with a valid tone at its limit, then reverse the roles. Only the invalid field should take its default. |
| Long playback | Sample across the sign bit and multiple unsigned wraps. Start a short fixture just before a simulated wrap, check the highlighted word and ten-second save, then seek and verify completion against the reset head. |
| Service-first recovery | Block the library directory with a file before the activity opens. Verify the service stops and the activity offers Retry without showing an empty library. Restore the fixture directory and retry in place. Fail library startup and verify that both queued and subsequent Play requests stop the service. On successful recovery, throw during audio focus acquisition and verify that the next command still runs. |
| Library concurrency | Hold deletion of B at history removal while A plays. Before releasing B, check PCM writes, focus loss, replay and Pause on A. Reject selection, Play and status edits on B. Verify a rejected status edit shows a retry message and leaves the saved bookmark intact after rollback. Hold a download separately and check that two deletes can proceed in sequence. |
| Deletion recovery | Queue Play, fail history removal and deliver the stale request after rollback. Check the restored files, paused selection and bookmark. A seek during deletion must report completion without moving the bookmark. Block rollback and check quarantine. Restart with a pending deletion and verify cleanup precedes selection restoration. |
| Acquisition | Pass BOM-prefixed, indented CRLF text and an HTTP 200 HTML response through Gutenberg import. Reject HTML even after leading comments or an XML declaration. Keep literal HTML examples inside valid books. Reject malformed ZIP entry names as conversion failures. Check provider order after acquisition and conversion errors, including a damaged middle edition. Stop on cancellation, programmer error, local storage failure or an exact repair. |
| Compatible repair | Shorten a chapter, shift a word across an in-range bookmark and include punctuation and a non-BMP separator. Compare literal UTF-16 word starts in Room, paused highlights and progress fractions after repair and cold start. Require reset consent for incompatible chapter lists. |
| Automatic continuation | Exercise skipped read chapters and a bookmarked successor. Only hearing the final frame completes a chapter. Auto-continuation marks it read and plays the eligible successor at its normal start. With none, completion leaves the chapter selected and paused, and Play replays it. |
| Screen state and recovery | Missing reading rows display as unread. Partial progress uses floating-point division of the audible or saved word’s UTF-16 offset by the original string length. A shortened chapter clamps to the last playable word. Icons follow actual starts, including automatic starts, and survive pause. Missing or removed last-played ID routes to Library. A valid one opens Now Playing paused. |

## Compose behavior and appearance

Use Compose Testing APIs with Robolectric and a ComponentActivity in `app/src/test`. Feed immutable screen states into component tests, then connect real ViewModels to fake repositories for feature tests. Match accessible names, roles, selection, enabled state and progress semantics. Add a stable test tag where repeated chapter titles or icons would otherwise be ambiguous.

- **Library and Book** — assert fixture titles and full chapter order. Cover all three status indicators and the independent Now Playing icon on the same row. Exercise taps, long-press menu options and Back. Count controller commands to detect playback restarted by navigation or recomposition.
- **Now Playing** — assert chapter title, Play/Pause, Restart, CW speed and tone callbacks. Verify auto-continuation changes the displayed chapter and settings appear consistently across chapters.
- **Recreation** — restore the Compose state and recreate the activity with the same controller. Verify the back stack, selection and saved scroll position, with no incidental Play, Pause or Select. Exercise compact and expanded windows and large fonts using DeviceConfigurationOverride.

### Compose screenshot policy

Landscape (`610×400`, `610×500`, `900×400`, `900×500`) and large-tablet (`900×1000`) screenshot specs are permanently dropped because UI 2.0 (`#104`) locks this release to portrait-only; only introduce landscape/tablet previews if a future milestone supports them. The `DesignSystem` screenshot test is also permanently dropped because `DesignSystemTest.kt` already asserts color tokens, WCAG ≥ 4.5:1 contrast ratios, serif/sans typography + `tnum`, 24 dp icon viewports/paths, dark system bars, and adaptive launcher icon rendering in fast JVM tests.

Committed screenshot baselines under `app/src/screenshotTestDefaultDebug/reference/` and the PR CI / `invoke host` screenshot verification gate are **temporarily paused during UI 2.0 redesign churn (`#93`–`#103`)** so intermediate visual revisions do not accumulate dead binary PNG history in Git. During `#93`–`#103`, verify UI changes with Robolectric Compose behavior tests (using `DeviceConfigurationOverride` for viewport and font-scale checks) plus local visual inspection. The AGP `screenshotTests` configuration in `app/build.gradle.kts` and standalone `invoke screenshots` task (`:app:testDebugScreenshotTestDefaultTestSuite`) remain in place for `#104`.

When re-enabling committed baselines once in `#104`:
- Use 3–4 portrait phone viewports (e.g., compact phone, standard phone, compact-height for Book Details’ horizontal fallback, and large font scale `1.5×`/`2.0×`) with an explicit lower density (`device = "spec:width=...dp,height=...dp,dpi=240"`), cutting pixel count ~3.1× versus default 420 dpi while preserving exact `dp`/`sp` layout.
- Apply the multi-viewport portrait annotation only to 1 canonical state per screen; test state/component variations (`#93`, `#94`, `#95`, `#97`, `#99`, `#100`, `#101`) at a single tight viewport.
- Use clean, deterministic, low-entropy synthetic cover fixtures in previews (keeping full bitmap/WebP decoding tests in `app/src/test`).
- Pin the renderer, fonts and locale, review expected/actual/diff images before accepting any changed baseline, and squash-merge PRs that add or update screenshot baselines so review-loop tweaks do not permanently store multiple full PNG revisions on `main`.

Reserve device screenshots for system surfaces such as the playback notification if a visual requirement arises. [Suite setup and task names](https://developer.android.com/studio/preview/compose-screenshot-testing-with-testsuites)

## Android integration and recovery

Use AndroidJUnitRunner in `app/src/androidTest`. Run DAO and transaction cases with real in-memory Room on Android SQLite, including rollback of a failed start transaction. For recovery, close and reopen a file-backed database and Preferences DataStore in an isolated directory. Verify both settings, all three reading statuses, cleared and retained bookmarks, and last-played IDs. Check packaged backup rules cover both stores for cloud backup and device transfer on supported API levels.

Use a debug-only observer for head advancement, service state and committed bookmarks. Give each event a stream ID and monotonic timestamp. Keep process-loss orchestration in a separate host script or test package so killing the app leaves the test runner alive.

1. Play chapter 2, select chapter 5 without playing it, then recreate the activity. Expect chapter 5 paused. Kill the app process while preserving task and data, verify its PID changes on relaunch through Recents, and expect chapter 2 paused even if Android restores the old back stack. Both icons identify chapter 2.
2. With a long chapter playing, press Home, lock a dedicated device and observe at least two periodic commits as the real output head crosses known word starts. Check intervals against the ten-second playback target, recording scheduling delay separately. Capture the last committed offset, terminate the process without invoking Pause or clearing data, and reopen. Verify that offset, the paused state and replay from the saved word on Play. A clean stop alone misses this failure mode.
3. Exercise notification playback controls through UI Automator. Verify that notification and screen control the same session, focus loss checkpoints the audible word, and idle playback releases focus and track resources. Include a physical phone for release playback and screen-lock checks. Restore device lock and audio settings during teardown.

### What the emulator can establish about audio

The local `medium_phone` AVD (API 36, Google Play image) booted headlessly and supported screen capture and UI hierarchy inspection. During a bundled clip, `adb shell dumpsys audio` identified the preview app’s player by UID/PID, showed `state:started` and later reported release of the same player. A generic media Pause command left the player started. The host audio driver failed to initialize on this machine. This smoke check exercised the preview player. The following Morsebook checks are planned for the app.

| Question | Test and pass condition | Limit of the evidence |
| --- | --- | --- |
| Did Morsebook supply PCM? | In the debug audio adapter, record the positive count returned by each real AudioTrack write, converted from the overload’s bytes or samples to frames. Keep counts per stream. A fake that accepts partial writes verifies all accepted samples stay in order with no duplicates or omissions across retries. | Android can accept buffered frames before playback starts, including frames containing silence. |
| Is the virtual track consuming frames? | During Play, poll the real playback head until two samples on the same stream show advancement within a bounded timeout. Repeat with the activity backgrounded and screen locked. After Pause settles, require a stable head over an observation window or a released track, and verify that no replacement stream starts. Sample the stopped head before a flush resets it. | The head measures progress through Android’s virtual output. Physical speaker output, distortion and Bluetooth latency require a real output route. [AudioTrack reference](https://developer.android.com/reference/android/media/AudioTrack) |
| Does the media card control the correct stream? | Open the notification shade with UI Automator. Tap Morsebook’s Pause action, check the paused chapter and head/teardown condition above, then tap Play if offered and verify advancement resumes from its bookmark. On failure capture the shade, UI tree and current audio configuration for the app UID. | A card may remain visible while paused. A changed icon, foreground service or dispatched command alone establishes no frame movement. Use dumpsys for diagnosis and corroboration on the pinned image. |

### Tests that cover the remaining gaps

1. **Waveform at the app output boundary, before merge.** Play the validator’s known `AE T` fixture at 20 WPM, 600 Hz and 48 kHz through the app’s real worker and AudioTrack. In the debug test, copy only the accepted sample range after each successful write into a per-stream capture. Export the completed mono PCM16 clip as WAV and run `python3 validator/check_audio.py <capture.wav>` on the host. Its independent score checks mark count, mark and gap durations, and pitch. This catches silence, truncation and incorrect settings even when the head advances. Compare uninterrupted PCM around a settings change against the old pair through the last submitted word and its gap, followed by the new pair from the first eligible word. [Validator fixtures](../validator/acceptance.py) · [Measurement tolerances](../validator/README.md)
2. **Buffering and interruption races, on the JVM.** Hold the fake head on word two while the adapter accepts word three. Trigger focus loss or pause, then deliver a stale callback. Assert that the committed bookmark and first word replayed both identify word two. Separately, change settings with the next word staged and vary the accepted frame count around its start. Check that only words with zero accepted frames can be regenerated. This deterministically covers a boundary that is difficult to hit with a tap on either device.
3. **Sound reaching the listener, on the Pixel 11 before release.** Run the signed candidate with the speaker at a comfortable volume. Play a known chapter, lock the screen across two checkpoint intervals, operate Pause/Play from the notification, and change tone and speed mid-word. Listen for continued Morse while locked, silence after pause, and a clean restart of the same word at the changed setting. Repeat on a paired headset if that route is being qualified, including disconnecting it and checking where audio resumes. Record build, Android version, route and any dropout or unexpected output. For a reproducible acoustic defect, record the known passage through an external microphone and compare mark/gap timing with the fixture, accounting for room noise and recording delay. The validator’s digital tolerances apply to the PCM capture.

## Maestro and the AI authoring loop

Keep a small suite of plain YAML flows in `.maestro/`. Each starts from a known installation state and uses the fixture-enabled debug APK. Choose fixtures by stable visible titles or accessibility identifiers. For automatic continuation, choose a short fixture chapter and a bounded wait derived from its duration at the selected speed. Keep timing and exact bookmark assertions in the lower layers that can observe them.

| Flow | Assertions visible on the installed app |
| --- | --- |
| First listen, paused seek, and restore | Play Chapter II of *The Call of the Wild* until its Book row (`chapter-row-02`) shows Last played. Pause, swipe inside the anchored `chapter-passage` reading pane until `sync to audio` appears, seek by tapping inside the pane, capture the sought passage text via `copyTextFrom`, and select Chapter V without playing it. Relaunch with data retained and verify Chapter II opens paused on the exact sought passage, with Last played in `chapter-row-02` and `book-row-pg-215`. |
| CW settings | Verify 20 WPM and 500 Hz. Establish actual playback in Chapter II, open Playback settings to change speed and sidetone while playing, then edit speed while paused. Verify the final pair after opening Chapter V and after relaunch restores Chapter II. |
| Manual reading status and chapter selection | Mark Chapter III read (`chapter-row-03`). Play Chapter II, wait for its Last played indicator (`chapter-row-02`), and select Chapter IV. Verify it opens paused and Chapter II keeps Last played. Mark Chapter III unread and verify its indicator and menu change. |
| Finish and replay | Scroll to the bottom of Chapter XXIII of *Riders of the Purple Sage* inside the anchored `chapter-passage` pane. Seek near the end of the chapter while paused and play the final word(s) to completion. Verify Chapter XXIII stays selected and its Book row (`chapter-row-23`) becomes Read. Reopen the chapter at the start, replay, and verify the row becomes Partially read. |

For each flow or regression, use this authoring cycle:

1. Give the agent the requirement, initial state and expected visible outcome. Have it draft the assertions before inspecting the app.
2. Install the intended APK on a disposable emulator. Use the Android CLI’s emulator, layout, input and screen commands to explore the real screen and discover stable selectors. Inspect subcommand help on the installed CLI for flags.
3. Have the agent write conventional Maestro actions and explicit assertions. Use state-based waits with timeouts. Every flow must run locally with AI credentials absent. Exclude Journeys, model-based visual assertions and generated actions at runtime.
4. Run the exact YAML with the local Maestro CLI. On failure, inspect the first failed step, hierarchy, screenshot and app log. Correct the selector, fixture or product defect indicated by the evidence. Preserve the requirement’s expected outcome. Repeat from clean state, and confirm the test detects a deliberately broken outcome during development.
5. Review and commit the YAML and fixture assumptions. CI replays those files with a pinned Maestro version and archives JUnit XML, failure screenshots and logs. The same cycle can produce Kotlin tests with deterministic assertions. [Maestro reports and artifacts](https://docs.maestro.dev/maestro-flows/workspace-management/test-reports-and-artifacts)

## Execution and rollout

Run commands from the repository root. Follow the [host setup and test matrix](../README.md#run-host-and-device-tests) before going offline.

| When | Command or gate |
| --- | --- |
| On each change | `invoke host --offline` runs the active offline host suite (`fixtures` and `checks`; Compose screenshots are paused during UI 2.0 until `#104`). For a fast synthesis-only iteration use `./gradlew :core:test`. |
| Each app change | `./gradlew :app:testDebugUnitTest` runs controller, ViewModel and Robolectric tests. Standalone `invoke screenshots --offline` remains available when working on previews or re-enabling baselines in `#104`. Apply JaCoCo to tested modules and publish line/branch reports for changes to playback and recovery logic. Review uncovered transitions alongside the behavioral cases above. |
| Before merge | Run `invoke full` on a disposable emulator and review captured audio measurements and device results (plus preview diffs once screenshot baselines are re-enabled in `#104`). |
| After merge or nightly | Run all debug Maestro flows and the external process-loss/lock driver. Rotate emulator jobs across the minimum supported API and the current target API once those are chosen. Archive API, APK revision, logs and timestamped checkpoint evidence for failures. |
| Release candidate | Install the signed, optimized APK on a clean emulator and physical phone. Run the manual checks below on both devices and complete the Pixel 11 listening check above. |

### Signed release checks

The flows in `.maestro/` clear app data and require debug fixtures. On the signed APK, use the public UI and keep app data between steps.

1. Start offline with clean app data. Verify the Library is empty. In Find Books, search for `frankenstein prometheus` and open a Project Gutenberg result.
2. Enable networking, tap Add to Library and wait for the chapter list. Disable networking for the remaining checks. Confirm the same catalog entry now offers Open in Library.
3. Play a chapter, change speed and tone, then pause. Relaunch and verify that the chapter opens paused at the saved passage with the chosen settings. Check Last played in the Library.
4. Resume playback, background the app and lock the screen. Verify continued audio and notification controls. Mark another chapter read and unread, then delete the book and confirm the Library is empty.

Implement in vertical slices. Start with the catalog, core adapter and Play/Pause controller; add durable bookmarks and cold start; then implement selection, settings and completion. With each slice, the implementer owns its host tests and adds the first integration assertion at the Android boundary it introduces. Add the matching Maestro flow when the interaction is usable. A release passes when the existing audio acceptance, MVP behavior cases, device recovery checks and candidate flows pass, and any intended visual changes have reviewed baselines.

## Catalog publication

Run the offline catalog fixtures for gzip equivalence, changed editions, equal-count substitutions, removal thresholds, override integrity and pending release recovery. Check a manual dry run for the removal summary and downloadable report. Confirm a retry after publication or branch update repairs the proposal without creating another release.
