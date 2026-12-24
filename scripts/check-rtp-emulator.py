#!/usr/bin/env python3
"""Boot a fresh, silent, disposable AVD and run the signed RTP probe once.

check-rtp-emulator.py <web root> [command ...]

With a command, that runs in place of the probe and drives the phone through
ANDROID_SERIAL, on an image without Google apps and with an emulated camera.
RTP_TIMEOUT sets how many seconds it may take.
"""
from contextlib import contextmanager
import json
import os
import platform
from pathlib import Path
import re
import secrets
import signal
import socket
import subprocess
import sys
import tempfile


def run(*args, timeout=60, **options):
    return subprocess.run(args, check=True, timeout=timeout, text=True, **options)


def run_probe(command, web, env, directory, timeout=210):
    # Keep the browser profiles inside this run's disposable directory.
    # The private process group excludes the caller, emulator and adb server.
    with subprocess.Popen(command, cwd=web, env=dict(env, TMPDIR=directory),
                          start_new_session=True) as child:
        try:
            status = child.wait(timeout=timeout)
        except BaseException:
            # The process group is unique while its leader has yet to be
            # reaped. Never signal its old PID after wait() returned.
            if child.returncode is None:
                try:
                    os.killpg(child.pid, signal.SIGTERM)
                    child.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    os.killpg(child.pid, signal.SIGKILL)
                    child.wait()
                except ProcessLookupError:
                    pass
            raise
        if status:
            raise subprocess.CalledProcessError(status, child.args)


def free_port():
    for number in range(5560, 5682, 2):
        try:
            with socket.socket() as first, socket.socket() as second:
                first.bind(("127.0.0.1", number))
                second.bind(("127.0.0.1", number + 1))
                return number
        except OSError:
            continue
    raise RuntimeError("No disposable emulator port")


@contextmanager
def disposable_directory():
    directory = None
    try:
        with tempfile.TemporaryDirectory(prefix="km-rtp-", dir="/tmp") as directory:
            yield directory
    finally:
        if directory and not Path(directory).exists():
            print("Removed disposable AVD", flush=True)


def main():
    home = Path(os.environ["ANDROID_HOME"])
    web = Path(sys.argv[1]).resolve(strict=True)
    relay = Path(os.environ["E2E_SPRY_RELAY_BINARY"]).resolve(strict=True)
    runner = web / "test/rtp-android.mjs"
    command = sys.argv[2:]
    if not runner.is_file() or not (web / "dist/src/realtime/rtp-admission.js").is_file():
        raise RuntimeError("Build the matching web library and supply its repository root")
    outputs = Path(__file__).resolve().parents[1] / "app/build/outputs/apk"
    apks = [outputs / "debug/app-debug.apk", outputs / "androidTest/debug/app-debug-androidTest.apk"]
    if not all(p.is_file() for p in apks):
        raise RuntimeError("Build both debug probe APKs first")
    abi = "arm64-v8a" if platform.machine() in ("arm64", "aarch64") else "x86_64"
    kind = "default" if command else "google_apis"
    image = f"system-images;android-35;{kind};{abi}"
    if not home.joinpath(*image.split(";")).is_dir():
        raise RuntimeError("Missing local disposable emulator image")
    name = "rtp-probe-" + secrets.token_hex(5)
    port = free_port()
    serial = "emulator-" + str(port)
    package = "dev.forgesworn.kithmoot.callprobe"
    for apk, expected in zip(apks, [package, package + ".test"]):
        if json.loads((apk.parent / "output-metadata.json").read_text())["applicationId"] != expected:
            raise RuntimeError("Expected the callProbe build")
    # A separate directory keeps the local user's AVDs and snapshots intact.
    with disposable_directory() as directory:
        env = dict(os.environ, ANDROID_AVD_HOME=directory, ANDROID_SERIAL=serial,
                   E2E_SPRY_RELAY_BINARY=str(relay), PATH=str(home / "platform-tools") + os.pathsep + os.environ["PATH"])
        def adb(*args, timeout=45):
            return run("adb", "-s", serial, *args, env=env, timeout=timeout, stdout=subprocess.PIPE).stdout.strip()

        # Reuse only the SDK's system image. The emulator creates blank
        # writable storage inside the temporary directory, with no snapshots.
        avd = Path(directory) / (name + ".avd")
        avd.mkdir()
        (avd.parent / (name + ".ini")).write_text(f"avd.ini.encoding=UTF-8\npath={avd}\ntarget=android-35\n")
        arch = "arm64" if abi == "arm64-v8a" else "x86_64"
        (avd / "config.ini").write_text(
            f"AvdId={name}\navd.ini.displayname={name}\navd.ini.encoding=UTF-8\n"
            f"abi.type={abi}\nhw.cpu.arch={arch}\nhw.cpu.ncore=4\nhw.ramSize=2560\n"
            f"image.sysdir.1=system-images/android-35/{kind}/{abi}/\n"
            f"tag.id={kind}\ntag.ids={kind}\ntarget=android-35\nPlayStore.enabled=false\n"
            "disk.dataPartition.size=4G\nhw.lcd.width=720\nhw.lcd.height=1280\nhw.lcd.density=320\n"
            f"hw.camera.front={'emulated' if command else 'none'}\nhw.camera.back=none\nhw.audioInput=yes\nhw.sdCard=no\n")
        emulator = None
        verified = False
        installed = []
        granted = False
        try:
            emulator = subprocess.Popen([home / "emulator/emulator", "-avd", name, "-port", str(port),
                                         "-no-snapshot", "-no-window", "-no-boot-anim", "-no-audio",
                                         "-no-metrics", "-gpu", "swiftshader_indirect", "-memory", "2560"],
                                        env=env, stdout=subprocess.DEVNULL)
            adb("wait-for-device", timeout=80)
            if (emulator.poll() is not None or adb("shell", "getprop", "ro.kernel.qemu") != "1"
                    or adb("emu", "avd", "name").splitlines()[0] != name):
                raise RuntimeError("Refusing any other device")
            verified = True
            adb("shell", 'until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 1; done', timeout=120)
            if env.get("RTP_WIFI_ONLY") == "1":
                # Only on the fresh AVD verified above. Keep one interface
                # throughout gathering to isolate a cold-boot network change.
                # The boot property can precede the phone service used by svc.
                adb("shell", 'until service check phone 2>/dev/null | grep -q ": found"; do sleep 1; done', timeout=40)
                # Some fresh images have no Wi-Fi route when mobile data
                # is disabled at boot. Explicitly start the virtual radio.
                adb("shell", 'until service check wifi 2>/dev/null | grep -q ": found"; do sleep 1; done', timeout=40)
                adb("shell", "svc", "wifi", "enable")
                adb("shell", "svc", "data", "disable")
                # The first Wi-Fi route can disappear during installation.
                # Require three consecutive samples, including immediately
                # before launch. Allow one radio restart per disposable boot.
                restarted = False
                def ensure_wifi():
                    nonlocal restarted
                    route = ('n=0; for i in $(seq 1 18); do '
                             'if ip -4 route get 10.0.2.2 2>/dev/null | grep -q "dev wlan"; '
                             'then n=$((n+1)); else n=0; fi; '
                             'if [ "$n" -ge 3 ]; then echo ready; break; fi; sleep 1; done')
                    if adb("shell", route, timeout=25) == "ready":
                        return
                    if not restarted:
                        restarted = True
                        print("Retrying disposable Wi-Fi before probe launch", flush=True)
                        adb("shell", "svc", "wifi", "disable")
                        adb("shell", "svc", "wifi", "enable")
                        if adb("shell", route, timeout=25) == "ready":
                            return
                    raise RuntimeError("Disposable emulator has no stable Wi-Fi route")
                ensure_wifi()
            # On a cold boot sys.boot_completed can precede the virtual NIC.
            adb("shell", 'until ip -4 route get 10.0.2.2 2>/dev/null | grep -q "src 10.0.2."; do sleep 1; done', timeout=40)
            print("Booted isolated", abi, "API", adb("shell", "getprop", "ro.build.version.sdk"), flush=True)
            for path, expected in zip(apks, [package, package + ".test"]):
                if "Success" not in adb("install", "-t", str(path), timeout=90):
                    raise RuntimeError("Probe installation failed")
                if not adb("shell", "pm", "path", expected).startswith("package:"):
                    raise RuntimeError("Expected a callProbe APK")
                installed.append(expected)
            if command and adb("shell", "pm", "list", "packages", "com.google.android.gms"):
                raise RuntimeError("Expected an image without Google apps")
            adb("shell", "pm", "grant", package, "android.permission.RECORD_AUDIO")
            granted = True
            # Compare network state on cold starts without recording addresses.
            def network_status():
                route = adb("shell", "ip -4 route get 10.0.2.2 2>/dev/null || true")
                state = adb("shell", "dumpsys", "connectivity")
                return {"wifiRoute": "dev wlan" in route, "mobileRoute": "dev rmnet" in route,
                        "activeNetwork": "Active default network: none" not in state and
                                         "Active default network:" in state,
                        "validated": "VALIDATED" in state}
            if env.get("RTP_WIFI_ONLY") == "1":
                ensure_wifi()
            initial = network_status()
            print("Initial network", initial, flush=True)
            if env.get("RTP_WIFI_ONLY") == "1" and not initial["wifiRoute"]:
                raise RuntimeError("Disposable emulator lost Wi-Fi before launch")
            try:
                run_probe(command or ["node", str(runner)], web, env, directory, int(env.get("RTP_TIMEOUT", "210")))
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                # Count categories only. Never echo native logs, SDP or addresses.
                print("Final network", network_status(), flush=True)
                # The runner can report a process death with no entry in
                # the crash buffer. Keep numeric exit reasons only.
                try:
                    exits = adb("shell", "dumpsys", "activity", "exit-info", package, timeout=10)
                    print("Probe exit reasons", re.findall(r"\breason=(\d{1,3})\b", exits)[:4], flush=True)
                except subprocess.SubprocessError:
                    print("Probe exit reasons unavailable", flush=True)
                crashes = adb("logcat", "-d", "-b", "crash").lower()
                print("Emulator crash indicators", {kind: crashes.count(kind) for kind in
                      ("fatal exception", "outofmemoryerror", "nosuchmethoderror", "unsatisfiedlinkerror",
                       "fatal signal", "sigabrt", "sigsegv", "securityexception")}, flush=True)
                output = adb("logcat", "-d", "-s", "libjingle", "org.webrtc.Logging", "WebRTC")
                print("WebRTC log indicators", {kind: output.lower().count(kind) for kind in
                      ("allocate error", "unreachable", "stun timeout", "failed to create", "permission denied",
                       "network is down", "network changed", "turnport", "failed to send", "networkmonitor",
                       "network available", "network lost", "no networks", "no route", "allocation failed")}, flush=True)
                raise
        finally:
            try:
                if verified and emulator.poll() is None:
                    if granted:
                        adb("shell", "pm", "revoke", package, "android.permission.RECORD_AUDIO")
                    for item in reversed(installed):
                        adb("uninstall", item)
            finally:
                if emulator and emulator.poll() is None:
                    try:
                        if verified:
                            adb("emu", "kill", timeout=10)
                        else:
                            emulator.terminate()
                        emulator.wait(timeout=20)
                    finally:
                        if emulator.poll() is None:
                            emulator.kill()
                            emulator.wait(timeout=10)


if __name__ == "__main__":
    main()
