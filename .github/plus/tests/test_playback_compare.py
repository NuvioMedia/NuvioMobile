"""Tests of playback-compare.sh (P5-05/06/08): a hung adb call fails the job within minutes."""
import re
import subprocess
import unittest
from pathlib import Path

SCRIPT = (Path(__file__).resolve().parents[1] / "playback-compare.sh").read_text()


class PlaybackCompare(unittest.TestCase):
    def test_every_adb_call_is_bounded(self):
        # On Android 9 one adb call never returned (run 48696214618, 35 minutes of silence).
        self.assertRegex(SCRIPT, r'(?m)^adb\(\) \{ timeout "\$\{NUVIO_ADB_TIMEOUT:-[0-9]+\}" adb "\$@"; \}$')
        self.assertLess(SCRIPT.index("adb() {"), SCRIPT.index("adb wait-for-device"))
        self.assertIn('timeout --kill-after=10s "${NUVIO_HOST_TIMEOUT:-300}" bash', SCRIPT)

    def run_setup(self, statuses):
        source = re.search(r"(?ms)^setup_host\(\) \{\n.*?^\}", SCRIPT).group()
        # Mock the external timeout call and track invocations on stderr. The
        # counter uses a file because command substitutions run in a subshell.
        script = r"""
counter="$(mktemp)"
trap 'rm -f "$counter"' EXIT
echo 0 > "$counter"
timeout() {
  local n; n="$(cat "$counter")"; echo "$((n+1))" > "$counter"
  echo "attempt-$((n+1))" >&2
  local code="${codes[n]:-99}"
  if [[ "$code" == 0 ]]; then echo "export NUVIO_TEST_HOST=debug"; fi
  return "$code"
}
adb() { return 0; }
"""
        script += "\ncodes=(" + " ".join(map(str, statuses)) + ")\n" + source + "\nsetup_host app test\n"
        return subprocess.run(["bash", "-c", script], text=True, capture_output=True)

    def test_setup_timeout_retries_once(self):
        r = self.run_setup([124, 0])
        self.assertEqual(0, r.returncode, r.stderr)
        self.assertIn("attempt-2", r.stderr)
        self.assertIn("export NUVIO_TEST_HOST=debug", r.stdout)

    def test_second_timeout_fails(self):
        r = self.run_setup([124, 124, 0])
        self.assertEqual(124, r.returncode)
        self.assertNotIn("attempt-3", r.stderr)

    def test_real_setup_error_is_not_retried(self):
        r = self.run_setup([1, 0])
        self.assertEqual(1, r.returncode)
        self.assertNotIn("attempt-2", r.stderr)

    def test_workflow_keeps_three_pairs_and_both_android_versions(self):
        root = Path(__file__).resolve().parents[3]
        workflow = (root / ".github/workflows/playback-compare.yml").read_text()
        self.assertIn("playback-compare.sh 3 ", workflow)
        self.assertIn("api: [34, 28]", workflow)


if __name__ == "__main__":
    unittest.main()
