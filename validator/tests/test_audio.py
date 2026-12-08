import tempfile
import unittest
import wave
from pathlib import Path

import numpy as np

from validator.check_audio import validate


class AudioChecks(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "fixture.wav"

    def write(self, hz=600, word_gap=420, last_mark_ms=180, last_mark_hz=None):
        blocks = []
        for i, ms in enumerate([60, 60, 180, 180, 60, word_gap, last_mark_ms]):
            t = np.arange(ms * 48) / 48000
            pitch = last_mark_hz if i == 6 and last_mark_hz is not None else hz
            blocks.append(18000 * np.sin(2 * np.pi * pitch * t) if i % 2 == 0 else np.zeros_like(t))
        with wave.open(str(self.path), "wb") as wav:
            wav.setparams((1, 2, 48000, 0, "NONE", ""))
            wav.writeframes(np.concatenate(blocks).astype("<i2").tobytes())

    def test_good(self):
        self.write()
        validate(self.path)

    def test_truncated(self):
        self.write()
        with self.path.open("r+b") as wav:
            wav.truncate(self.path.stat().st_size - 96)
        with self.assertRaisesRegex(ValueError, "payload expected"):
            validate(self.path)

    def test_pitch(self):
        self.write(hz=650)
        with self.assertRaisesRegex(ValueError, "segment 1 expected 600 Hz, measured 650"):
            validate(self.path)

    def test_word_gap(self):
        self.write(word_gap=180)
        with self.assertRaisesRegex(ValueError, "segment 6 expected 420 ms, measured 180"):
            validate(self.path)

    def test_settings_change_keeps_the_old_word_gap_and_changes_the_next_mark(self):
        timings = (60, 60, 180, 180, 60, 420, 144)
        pitches = (600, 600, 600, 700)
        self.write(last_mark_ms=144, last_mark_hz=700)
        validate(self.path, expected_ms=timings, mark_hz=pitches)
        self.write(word_gap=336, last_mark_ms=144, last_mark_hz=700)
        with self.assertRaisesRegex(ValueError, "segment 6 expected 420 ms, measured 336"):
            validate(self.path, expected_ms=timings, mark_hz=pitches)
        self.write(last_mark_ms=144)
        with self.assertRaisesRegex(ValueError, "segment 7 expected 700 Hz, measured 600"):
            validate(self.path, expected_ms=timings, mark_hz=pitches)
