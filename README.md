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

## Build the Android catalog

Follow the [Python setup](tools/catalog/README.md#setup) once.
During [the catalog migration](https://github.com/danieladams456/morsebook/issues/61), run this before the first Android build.

```sh
tools/catalog/.venv/bin/python tools/catalog/build.py --skip-se-refresh
./gradlew :core:validateCatalog :app:assembleDebug
```

This downloads Gutenberg’s CSV and combines it with the tracked Standard Ebooks
snapshot. Gradle verifies the compressed bytes before staging and again inside the APK.
The inputs survive Gradle clean. With the CSV cached, use `--offline` on the Python command. Maintainers can
[refresh both inputs](tools/catalog/README.md#publish-the-android-catalog)
by running the same Python command without flags.
