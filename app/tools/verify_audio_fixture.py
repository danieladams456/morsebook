"""Export and verify captures copied to the host by :app:connectedDebugAndroidTest."""
import argparse
import sys
import wave
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "validator"))
from check_audio import PRIMARY_MS, validate


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("output", type=Path, help="destination WAV for the chapter audio")
parser.add_argument("--captures", type=Path, help="directory containing the instrumentation PCM captures",
                    default=Path(__file__).resolve().parents[1] /
                    "build/outputs/connected_android_test_additional_output/debugAndroidTest/connected")
args = parser.parse_args()
fixtures = [
    ("ae-t", args.output, PRIMARY_MS, (600, 600, 600, 600)),
    ("ae-t-seek", args.output.with_name(f"{args.output.stem}-seek.wav"), (144,), (700,)),
    ("ae-t-mixed", args.output.with_name(f"{args.output.stem}-mixed.wav"),
     (*PRIMARY_MS[:-1], 144), (600, 600, 600, 700)),
]


def export(fixture, destination, frames):
    captures = list(args.captures.rglob(f"{fixture}.pcm"))
    if len(captures) != 1:
        raise ValueError(f"{fixture}: expected one capture under {args.captures}, found {len(captures)}")
    samples = captures[0].read_bytes()
    if len(samples) < frames * 2 or any(samples[frames * 2:]):
        raise ValueError(f"{fixture}: expected {frames} signal frames followed by zero padding")
    with wave.open(str(destination), "wb") as wav:
        wav.setparams((1, 2, 48000, 0, "NONE", "not compressed"))
        wav.writeframes(samples[:frames * 2])


args.output.parent.mkdir(parents=True, exist_ok=True)
for fixture, path, timings, pitches_hz in fixtures:
    export(fixture, path, sum(timings) * 48)
    _, measured, pitches = validate(path, expected_ms=timings, mark_hz=pitches_hz)
    print(path, "ms:", [round(ms, 2) for ms in measured], "Hz:", [round(float(hz), 2) for hz in pitches])
