#!/usr/bin/env python3
"""Run opt-in camera or call endurance checks on an explicitly selected emulator.

Install the matching app and instrumentation APKs first. This runner neither
installs nor clears applications and refuses physical devices.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("suite", choices=["camera", "call"])
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--reports", required=True, type=Path)
    parser.add_argument("--seconds", type=int, default=2700)
    parser.add_argument("--browser-peer", choices=["released", "legacy"],
                        help="Browser fixture for the call check (default: released)")
    parser.add_argument("--browser-peer-sha256",
                        help="Require the packaged call fixture's peer.ts source SHA-256")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-[0-9]+", args.serial):
        parser.error("Choose a disposable emulator explicitly")
    if not 60 <= args.seconds <= 2700:
        parser.error("--seconds must be between 60 and 2700")
    if args.suite == "camera" and (args.browser_peer or args.browser_peer_sha256 is not None):
        parser.error("Browser peer options apply only to the call check")
    expected_sha256 = args.browser_peer_sha256
    if expected_sha256 is not None and re.fullmatch(r"[a-f0-9]{64}", expected_sha256) is None:
        parser.error("--browser-peer-sha256 must be a lower-case SHA-256 digest")
    browser_peer = args.browser_peer or "released"
    adb = [args.adb, "-s", args.serial]

    def shell(*command):
        return subprocess.run(adb + ["shell", *command], check=True,
                              capture_output=True, text=True, timeout=20).stdout.strip()

    if shell("getprop", "ro.kernel.qemu") != "1":
        parser.error("Refusing qualification on a physical device")
    if shell("getprop", "sys.boot_completed") != "1":
        parser.error("Wait for the selected emulator to finish booting")
    args.reports.mkdir(parents=True, exist_ok=True)
    package = "dev.forgesworn.kithmoot"
    command = adb + ["shell", "am", "instrument", "-w", "-r"]
    if args.suite == "camera":
        command += ["-e", "cameraProfile", "true", "-e", "class",
                    package + ".media.CameraLifecycleProfileTest"]
        expected_tests = 2
        filename = "camera-lifecycle-profile.json"
        timeout = 600
    else:
        command += ["-e", "callSoakSeconds", str(args.seconds), "-e", "callSoakBrowserPeer", browser_peer]
        if expected_sha256 is not None:
            command += ["-e", "callSoakBrowserPeerSha256", expected_sha256]
        command += ["-e", "class",
                    package + ".media.BrowserCallInteropTest#browserAndNativeSustainMediaAcrossRecovery"]
        expected_tests = 1
        filename = "call-soak.json"
        timeout = args.seconds + 240
    command += [package + ".test/androidx.test.runner.AndroidJUnitRunner"]
    # A previous successful report must never stand in for the current run.
    remote = f"/sdcard/Android/data/{package}/files/{filename}"
    shell("rm", "-f", remote)
    destination = args.reports / filename
    destination.unlink(missing_ok=True)
    partial = args.reports / f"partial-{filename}"
    partial.unlink(missing_ok=True)

    def save_partial_report():
        try:
            subprocess.run(adb + ["pull", remote, str(partial)],
                           capture_output=True, timeout=20)
        except (OSError, subprocess.TimeoutExpired):
            # A diagnostic pull must not replace the original test failure.
            pass

    log = args.reports / f"{args.suite}-instrumentation.txt"
    try:
        with log.open("w") as output:
            result = subprocess.run(command, stdout=output, stderr=subprocess.STDOUT, timeout=timeout)
    except subprocess.TimeoutExpired:
        # The adb client timing out does not stop instrumentation on Android.
        shell("am", "force-stop", package)
        save_partial_report()
        raise
    text = log.read_text()
    # am instrument returns zero for some crashes and skipped tests.
    passed = re.search(rf"^OK \({expected_tests} tests?\)$", text, re.M)
    completed = len(re.findall(r"^INSTRUMENTATION_STATUS_CODE: 0$", text, re.M))
    if (result.returncode or not passed or completed != expected_tests or
            re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|^INSTRUMENTATION_STATUS_CODE: -[234]$", text, re.M)):
        save_partial_report()
        raise RuntimeError(f"Qualification failed; inspect {log}\n{text[-8000:]}")
    subprocess.run(adb + ["pull", remote, str(partial)], check=True, timeout=20)
    report = json.loads(partial.read_text())
    if report.get("passed") is not True:
        raise RuntimeError("The device report does not confirm completion")
    if args.suite == "call":
        if report.get("elapsedMs", 0) < args.seconds * 1000:
            raise RuntimeError("The call ended before the requested duration")
        sha256 = report.get("browserPeerSha256")
        if (report.get("browserPeer") != browser_peer or not isinstance(sha256, str) or
                not re.fullmatch(r"[a-f0-9]{64}", sha256)):
            raise RuntimeError("The device report does not identify the requested browser peer; rebuild both APKs")
        if expected_sha256 is not None and sha256 != expected_sha256:
            raise RuntimeError(f"The device reported browser peer SHA-256 {sha256}, expected {expected_sha256}")
    partial.replace(destination)
    print(f"PASS: {args.suite}; report: {destination}")


if __name__ == "__main__":
    main()
