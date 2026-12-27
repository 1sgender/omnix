"""python -m unittest deploy/voice/test_voice.py — нужен только numpy."""

import sys
import unittest
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).parent))
import voice  # noqa: E402


class VoiceTest(unittest.TestCase):
    def test_resample_keeps_pitch_and_loudness(self):
        moment = np.arange(22_050) / 22_050
        out = voice.resample(np.sin(2 * np.pi * 1_000 * moment), 22_050, 16_000)
        self.assertEqual(len(out), 16_000)
        expected = np.sin(2 * np.pi * 1_000 * np.arange(16_000) / 16_000)
        self.assertLess(np.max(np.abs(out - expected)), 0.001)

    def test_resample_removes_what_the_new_rate_cannot_carry(self):
        moment = np.arange(22_050) / 22_050
        out = voice.resample(np.sin(2 * np.pi * 9_500 * moment), 22_050, 16_000)
        self.assertLess(np.max(np.abs(out)), 0.001)

    def test_long_text_is_cut_without_losing_words(self):
        text = "Первое предложение. " + "слово, " * 120 + "конец!  Второе?"
        parts = voice.sentences(text)
        self.assertTrue(all(len(part) <= voice.SENTENCE + 1 for part in parts))
        self.assertEqual("".join(" ".join(parts).split()), "".join(text.split()))

    def test_word_longer_than_a_part_is_cut_too(self):
        self.assertEqual("".join(voice.sentences("а" * 700)), "а" * 700)

    def test_marks_are_not_read_aloud(self):
        self.assertEqual(voice.sentences("**Готово!**  _Да_"), ["Готово!", "Да"])
        self.assertEqual(voice.sentences("*** …"), [])

    def test_voice_leaves_memory_after_silence_and_comes_back(self):
        class Sound:
            samples = [0.5] * 160
            sample_rate = 16_000

        class Model:
            def generate(self, text, sid, speed):
                return Sound()

        loaded = []
        speaker = voice.Voice(Path("."))
        speaker.load = lambda: loaded.append(1) or Model()
        self.assertEqual(speaker.speak("***"), b"")
        self.assertEqual(len(loaded), 0)
        first = speaker.speak("Да.")
        self.assertFalse(speaker.rest())
        self.assertTrue(speaker.rest(idle=0))
        self.assertFalse(speaker.rest(idle=0))
        self.assertEqual(speaker.speak("Да."), first)
        self.assertEqual(len(loaded), 2)


if __name__ == "__main__":
    unittest.main()
