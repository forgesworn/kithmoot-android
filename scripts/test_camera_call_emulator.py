import json
import runpy
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


RUNNER = Path(__file__).with_name("check-camera-call-emulator.py")
SOURCE_SHA256 = "a" * 64


class CameraCallRunnerTest(unittest.TestCase):
    def setUp(self):
        reports = self.enterContext(tempfile.TemporaryDirectory())
        self.reports = Path(reports)
        self.report = {
            "passed": True, "elapsedMs": 125_000,
            "browserPeer": "released", "browserPeerSha256": SOURCE_SHA256,
        }
        self.instrumentation = []

    def run_fixture(self, *args, suite="call"):
        def adb(command, **kwargs):
            self.assertEqual(command[:3], ["fake-adb", "-s", "emulator-5564"])
            verb = command[3:6]
            if verb[:2] == ["shell", "getprop"]:
                return subprocess.CompletedProcess(command, 0, stdout="1")
            if verb == ["shell", "rm", "-f"]:
                return subprocess.CompletedProcess(command, 0, stdout="")
            if verb == ["shell", "am", "instrument"]:
                self.instrumentation = command
                count = 1 if suite == "call" else 2
                tests = "1 test" if count == 1 else "2 tests"
                kwargs["stdout"].write("INSTRUMENTATION_STATUS_CODE: 0\n" * count)
                kwargs["stdout"].write(f"OK ({tests})\n")
                return subprocess.CompletedProcess(command, 0)
            if verb[0] == "pull":
                Path(command[-1]).write_text(json.dumps(self.report))
                return subprocess.CompletedProcess(command, 0)
            self.fail(f"Unexpected adb command: {command}")

        command = [str(RUNNER), suite, "--adb", "fake-adb", "--serial", "emulator-5564",
                   "--reports", str(self.reports), "--seconds", "125", *args]
        with patch.object(sys, "argv", command), patch("subprocess.run", side_effect=adb):
            runpy.run_path(str(RUNNER), run_name="__main__")

    def test_defaults_to_the_released_peer(self):
        self.run_fixture("--browser-peer-sha256", SOURCE_SHA256)
        args = self.instrumentation
        self.assertEqual(args[args.index("callSoakBrowserPeer") + 1], "released")
        self.assertEqual(args[args.index("callSoakBrowserPeerSha256") + 1], SOURCE_SHA256)
        self.assertEqual(json.loads((self.reports / "call-soak.json").read_text()), self.report)

    def test_legacy_requires_an_explicit_selection(self):
        self.report["browserPeer"] = "legacy"
        self.run_fixture("--browser-peer", "legacy")
        args = self.instrumentation
        self.assertEqual(args[args.index("callSoakBrowserPeer") + 1], "legacy")

    def test_success_from_an_older_apk_does_not_pass(self):
        del self.report["browserPeer"]
        del self.report["browserPeerSha256"]
        previous = self.reports / "call-soak.json"
        previous.write_text(json.dumps({"passed": True}))
        with self.assertRaisesRegex(RuntimeError, "does not identify the requested browser peer"):
            self.run_fixture()
        self.assertFalse(previous.exists())
        self.assertTrue((self.reports / "partial-call-soak.json").is_file())

    def test_rejects_a_mismatched_source_digest(self):
        with self.assertRaisesRegex(RuntimeError, "expected"):
            self.run_fixture("--browser-peer-sha256", "b" * 64)

    def test_camera_check_requires_no_browser_asset(self):
        self.report = {"passed": True}
        self.run_fixture(suite="camera")
        self.assertNotIn("callSoakBrowserPeer", self.instrumentation)
        self.assertTrue((self.reports / "camera-lifecycle-profile.json").is_file())


if __name__ == "__main__":
    unittest.main()
