"""Regression checks for emulator update launch and launcher-only recovery."""
import pathlib
import subprocess
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "emulator-update-test.sh"

class EmulatorUpdateTest(unittest.TestCase):
    def test_shell_syntax(self):
        subprocess.run(["bash", "-n", str(SCRIPT)], check=True)

    def test_launcher_recovery_is_bounded_and_requires_real_ui(self):
        body = SCRIPT.read_text()
        start = body.index("ui_check_with_launcher_recovery() {")
        end = body.index("\n}", start)
        recovery = body[start:end]
        self.assertIn("Pixel Launcher isn", recovery)
        self.assertIn("crashed && return 1", recovery)
        self.assertIn("alive || return 1", recovery)
        self.assertIn("am force-stop com.google.android.apps.nexuslauncher", recovery)
        self.assertIn('ui_has_app "${name}" && return 0', recovery)
        self.assertTrue(recovery.endswith("  return 1"))
        self.assertIn("resolve-activity --brief", body)
        self.assertIn("am start -W", body)

if __name__ == "__main__":
    unittest.main()
