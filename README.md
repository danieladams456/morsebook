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
## Standard Ebooks catalog

The [maintainer CLI](tools/standardebooks/README.md) builds and inspects a
local Standard Ebooks snapshot independently of Gradle and Android.
