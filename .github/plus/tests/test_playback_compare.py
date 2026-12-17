"""Tests of playback-compare.sh (P5-05/06/08): a hung adb call fails the job within minutes."""
import unittest
from pathlib import Path

SCRIPT = (Path(__file__).resolve().parents[1] / "playback-compare.sh").read_text()


class PlaybackCompare(unittest.TestCase):
    def test_every_adb_call_is_bounded(self):
        # On Android 9 one adb call never returned (run 48696214618, 35 minutes of silence).
        self.assertRegex(SCRIPT, r'(?m)^adb\(\) \{ timeout "\$\{NUVIO_ADB_TIMEOUT:-[0-9]+\}" adb "\$@"; \}$')
        self.assertLess(SCRIPT.index("adb() {"), SCRIPT.index("adb wait-for-device"))
        self.assertIn('timeout 900 bash "${here}/device-test-host.sh"', SCRIPT)


if __name__ == "__main__":
    unittest.main()
