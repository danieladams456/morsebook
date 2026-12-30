# morsebook
The best Morse code listening experience

Build the Kotlin modules with JDK 25. They target Java 17.

## Core
CW synthesizer optimized for pleasant, low-fatigue listening.  Think Elecraft sidetone.

## CLI
Render audio files for human and programmatic spectrum analysis.  This allows us to iterate on the sound outside the end-user app.

## App
Provide the user experience of top-tier audiobook apps with the advantage of a ridiculously compressed text-based library (and Morse code practice.)

## Validator
Python scripts used by the agentic loop to validate the produced audio files.

## Build Android with the offline catalog

With JDK 25 and the Android SDK installed, run

```sh
./gradlew :core:validateCatalog :app:assembleDebug
```

[The committed manifest](catalog/manifest.json) selects the exact GitHub Release
asset. Gradle downloads it on the first build and verifies its compressed length
and SHA-256 on every build. Android builds require no Python, provider feeds or
GitHub credentials. The reader check validates the catalog contents and search
results. APK and bundle builds check the embedded bytes.

The cache at `$GRADLE_USER_HOME/caches/morsebook/catalog/<sha256>/catalog.pb.gz`
(default Gradle home `~/.gradle`) survives clean and is shared across checkouts.
After warming dependencies and the catalog, try

```sh
./gradlew clean :app:assembleDebug --offline
```

For a missing or damaged catalog, run `./gradlew :catalog:resolveCatalog` online.
If you already have the pinned release asset, seed the cache offline instead.

```sh
./gradlew --offline :catalog:seedCatalogCache -PcatalogFile=/path/to/catalog.pb.gz
```

The file must match the committed pin. See [catalog publication](tools/catalog/README.md#catalog-publication)
for refreshing and testing a new catalog.

## Run host and device tests

Run `invoke --list` from the repository root to see the [test tasks](tasks.py).

| Command | What runs |
| --- | --- |
| `invoke host --offline` | All active host stages with Gradle offline (`fixtures` and `checks`; Compose screenshots are paused during UI 2.0). No Maestro or device required. |
| `invoke host` | The same stages with dependency downloads enabled. |
| `invoke device` | Only the disposable emulator journeys. |
| `invoke full` | Host checks followed by device journeys. |

The existing `./local_test.sh --host-only` and `./local_test.sh` commands forward
to `invoke host --offline` and `invoke full` respectively.

Device tests **clear app data and uninstall the app**. They require Maestro
2.13.0 and `adb` on your PATH. For automatic startup and cleanup, install the
[Android CLI](https://developer.android.com/tools/agents/android-cli) and put
`android` on your PATH. Create the disposable Pixel 6 AVD once using the SDK
command-line tools (Linux x86-64 example matching CI).

```sh
image='system-images;android-34;google_apis;x86_64'
sdkmanager "emulator" "platform-tools" "$image"
avdmanager create avd --name morsebook-pixel6-api34 --package "$image" --device pixel_6
```

To skip the launcher and reuse a running disposable Pixel 6 API 34 emulator, set `ANDROID_SERIAL`
to its serial. The runner leaves that emulator running.

On a freshly prepared disposable emulator, `invoke instrumentation` runs the
Android tests alone. Then `invoke audio` checks their PCM captures and writes
measurements to `build/device-evidence/audio.txt`. These are the same two
stages CI uses. Use `invoke device` for automatic setup and the full journey.

### One-time setup and cache warmup

Install JDK 25, Android SDK platform 37.1, Python 3.11+ and
[protoc 37.1](tools/catalog/README.md#setup). Set `ANDROID_HOME` to the SDK
path or set `sdk.dir` in this worktree's `local.properties`. Use one Python environment
for catalog tests and Gradle's validator. Repeat binding generation in each
new worktree and whenever either schema changes.

```sh
python3 -m venv .venv
. .venv/bin/activate
python3 -m pip install -r requirements-dev.txt -r tools/catalog/requirements.txt -r validator/requirements-dev.txt
protoc -Icore/src/main/proto -Itools/catalog/proto --python_out=tools/catalog \
  morsebook/v1/book.proto morsebook/v1/snapshot.proto
```

Before going offline, run the host suite online once to cache the Gradle
distribution, build dependencies, Robolectric SDKs and
[pinned catalog asset](#build-android-with-the-offline-catalog).

```sh
invoke host
```

Reactivate the environment in new shells. To retry one stage offline, use
`invoke checks --offline`, substituting `fixtures` or standalone `screenshots`
as needed.
The comparison reads the resolved asset and committed Standard Ebooks
snapshot directly. It needs no provider refresh, CSV or OPF cache.

| Stage | Local and PR/main CI | Catalog publication |
| --- | --- | --- |
| `fixtures` | Runner tests, buildSrc tests and Python catalog tests | Once before refresh |
| `checks` | Gradle check (including validator and CLI audio), reader validation, debug APK and snapshot comparison | Separate candidate verification, reader, catalog tests and APK gates |
| `screenshots` | Paused from `host` and PR/main CI during UI 2.0 (`#93`–`#103`); standalone `invoke screenshots` remains available for `#104` | Skipped |
| Device journeys | Local `invoke device` manages the emulator. CI provisions its own emulator. Both use `invoke instrumentation` and `invoke audio`, then check process loss and run Maestro. | Candidate offline search journey |

PR CI also checks schema compatibility with Buf when relevant. CI collects
test reports and device evidence even after failures.
