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

From the repository root, run `./local_test.sh --host-only` for offline checks
including Compose screenshots. It passes `--offline` to Gradle and exits before
looking for Maestro or a device. Run `./local_test.sh` for the same stages with
dependency downloads enabled, followed by the device journeys. The full run
uses Maestro 2.13.0 and the disposable `morsebook-pixel6-api34` emulator, or an
already running disposable Pixel 6 API 34 emulator selected by `ANDROID_SERIAL`.
It clears app data and uninstalls the app.

### One-time setup and cache warmup

Install JDK 25, Android SDK platform 37.1, Python 3.11+ and
[protoc 37.1](tools/catalog/README.md#setup). Set `ANDROID_HOME` to the SDK
path or set `sdk.dir` in this worktree's `local.properties`. Use one Python environment
for catalog tests and Gradle's validator. Repeat binding generation in each
new worktree and whenever either schema changes.

```sh
python3 -m venv .venv
. .venv/bin/activate
python3 -m pip install -r tools/catalog/requirements.txt -r validator/requirements-dev.txt
protoc -Icore/src/main/proto -Itools/catalog/proto --python_out=tools/catalog \
  morsebook/v1/book.proto morsebook/v1/snapshot.proto
```

Before going offline, run all three stages online once to cache the Gradle
distribution, build and screenshot dependencies, Robolectric SDKs and
[pinned catalog asset](#build-android-with-the-offline-catalog).

```sh
./tools/host-checks.sh fixtures
./tools/host-checks.sh checks
./tools/host-checks.sh screenshots
```

Reactivate the environment in new shells. To retry one stage offline, use
`./tools/host-checks.sh --offline checks` with the desired stage name.
The comparison reads the resolved asset and committed Standard Ebooks
snapshot directly. It needs no provider refresh, CSV or OPF cache.

| Stage | Local and PR/main CI | Catalog publication |
| --- | --- | --- |
| `fixtures` | buildSrc tests and Python catalog tests | Once before refresh |
| `checks` | Gradle check (including validator and CLI audio), reader validation, debug APK and snapshot comparison | Separate candidate verification, reader, catalog tests and APK gates |
| `screenshots` | Compose verification, independently runnable in CI after failures | Skipped |
| Device | Full local run and CI exercise instrumentation, audio capture, process loss and Maestro | Candidate offline search journey |

PR CI also checks schema compatibility with Buf when relevant. CI collects
test reports and device evidence even after failures.
