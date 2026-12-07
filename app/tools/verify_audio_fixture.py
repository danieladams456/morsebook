"""Run after :app:installDebug and :app:installDebugAndroidTest on the chosen device."""
import argparse
import re
import subprocess
import sys
import wave
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "validator"))
from check_audio import PRIMARY_MS, validate


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("output", type=Path, help="destination WAV for the chapter audio")
parser.add_argument("--adb", default="adb")
parser.add_argument("--serial", required=True)
args = parser.parse_args()
adb = [args.adb, "-s", args.serial]
package = "com.github.danieladams456.morsebook"
fixtures = [
    ("cache/ae-t.pcm", args.output, PRIMARY_MS, 600),
    ("cache/ae-t-seek.pcm", args.output.with_name(f"{args.output.stem}-seek.wav"), (144,), 700),
]
subprocess.run(adb + [
    "shell", "run-as", package, "rm", "-f", *(cache_file for cache_file, _, _, _ in fixtures),
], check=True)
result = subprocess.check_output(adb + [
    "shell", "am", "instrument", "-w", "-e", "class",
    f"{package}.app.playback.AudioFixtureTest",
    f"{package}.test/androidx.test.runner.AndroidJUnitRunner",
], text=True)
if not re.search(r"^OK \([1-9]\d* tests?\)$", result, re.MULTILINE):
    raise SystemExit(result)


def export(cache_file, destination, frames):
    samples = subprocess.check_output(adb + [
        "shell", "-T", "run-as", package, "cat", cache_file,
    ])
    with wave.open(str(destination), "wb") as wav:
        wav.setparams((1, 2, 48000, 0, "NONE", "not compressed"))
        wav.writeframes(samples[:frames * 2])


for cache_file, path, timings, hz in fixtures:
    export(cache_file, path, sum(timings) * 48)
    _, measured, pitches = validate(path, expected_ms=timings, hz=hz)
    print(path, "ms:", measured, "Hz:", pitches)
