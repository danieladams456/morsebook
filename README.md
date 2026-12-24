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
