"""Run after :app:installDebug and :app:installDebugAndroidTest on the chosen device."""
import argparse
import re
import subprocess
import sys
import wave
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("output", type=Path, help="destination WAV for the chapter audio")
parser.add_argument("--adb", default="adb")
parser.add_argument("--serial", required=True)
args = parser.parse_args()
adb = [args.adb, "-s", args.serial]
result = subprocess.check_output(adb + [
    "shell", "am", "instrument", "-w", "-e", "class",
    "com.github.danieladams456.morsebook.app.playback.AudioFixtureTest",
    "com.github.danieladams456.morsebook.test/androidx.test.runner.AndroidJUnitRunner",
], text=True)
if not re.search(r"^OK \([1-9]\d* tests?\)$", result, re.MULTILINE):
    raise SystemExit(result)
samples = subprocess.check_output(adb + [
    "shell", "-T", "run-as",
    "com.github.danieladams456.morsebook", "cat", "cache/ae-t.pcm",
])
with wave.open(str(args.output), "wb") as wav:
    wav.setparams((1, 2, 48000, 0, "NONE", "not compressed"))
    # The device test validates transport padding. Score only the chapter waveform.
    wav.writeframes(samples[:54720 * 2])
validator = Path(__file__).resolve().parents[2] / "validator" / "check_audio.py"
subprocess.run([sys.executable, str(validator), str(args.output)], check=True)
