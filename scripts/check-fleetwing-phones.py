#!/usr/bin/env python3
"""Join two explicitly selected .callprobe installations over private TURN.

Read one JSON array of two short-lived relay logins from stdin, VPN first.
No APK installation, settings changes or relay provisioning. See docs/fleetwing-calls.md.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import json
import secrets
import socket
import subprocess
import sys
import threading

PACKAGE = "dev.forgesworn.kithmoot.callprobe"
PATH = "files/fw-test.json"


def forward(reader, other):
    try:
        for line in reader:
            other.sendall(line)
    except OSError:
        pass


def run_pair(adb, logins, mode, observe=None):
    shared = dict(call=secrets.token_hex(16), seed=secrets.token_hex(32), salt=secrets.token_hex(24))
    tokens = [secrets.token_hex(24) for _ in range(2)]
    with ExitStack() as stack:
        listener = stack.enter_context(socket.socket())
        listener.bind(("127.0.0.1", 0))
        listener.listen()
        listener.settimeout(25)
        port = listener.getsockname()[1]
        endpoint = f"tcp:{port}"
        for i in range(2):
            if not adb(i, "shell", "pm", "path", PACKAGE).startswith("package:"):
                raise RuntimeError("Install the disposable probe first")
            adb(i, "reverse", "--no-rebind", endpoint, endpoint)
            stack.callback(adb, i, "reverse", "--remove", endpoint)
            config = {k: logins[i][k] for k in ("host", "port", "user", "password")}
            config.update(shared, token=tokens[i], usb=port, vpn=i == 0, mixed=mode == "mixed",
                          signed=mode == "signed" or (mode == "mixed" and i == 0))
            stack.callback(adb, i, "shell", "run-as", PACKAGE, "rm", "-f", PATH)
            adb(i, "shell", f"run-as {PACKAGE} sh -c 'mkdir -p files && cat > {PATH}'",
                data=json.dumps(config))

        def instrument(i):
            result = adb(i, "shell", "am", "instrument", "-w", "-e", "fleetwingProbe", "true",
                         "-e", "class", "dev.forgesworn.kithmoot.media.FleetwingPhysicalTest",
                         PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner")
            for line in result.splitlines():
                if "FW " in line:
                    print("VPN" if i == 0 else "control", line.split("FW ", 1)[1], flush=True)
            expected = "mismatch blocked" if mode == "mixed" else "media passed"
            if "OK (1 test)" not in result or "FW " + expected not in result:
                raise RuntimeError(f"Probe failed on phone {i+1}")

        workers = stack.enter_context(ThreadPoolExecutor(max_workers=2))
        jobs = [workers.submit(instrument, i) for i in range(2)]
        sockets, readers, observed = {}, {}, {}
        for _ in jobs:
            client = stack.enter_context(listener.accept()[0])
            client.settimeout(60)
            reader = stack.enter_context(client.makefile("rb"))
            token, digest = reader.readline(256).decode().strip().split()
            if token not in tokens or tokens.index(token) in sockets:
                raise RuntimeError("Unexpected control connection")
            i = tokens.index(token)
            sockets[i], readers[i], observed[i] = client, reader, digest
        if observed[0] == observed[1]:
            raise RuntimeError("Both default networks report the same exit")
        for i in range(2):
            sockets[i].sendall(b"start\n")
            threading.Thread(target=forward, args=(readers[i], sockets[1-i]), daemon=True).start()
        if observe and mode != "mixed":
            observe(shared["salt"], observed)
        for job in jobs:
            job.result()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--vpn", required=True, help="VPN phone serial")
    parser.add_argument("--control", required=True, help="Ordinary phone serial")
    parser.add_argument("mode", choices=["signed", "ordinary", "mixed"])
    args = parser.parse_args()
    if args.vpn == args.control:
        parser.error("Use distinct phones")
    serials = [args.vpn, args.control]

    def adb(i, *command, data=None):
        result = subprocess.run([args.adb, "-s", serials[i], *command], input=data, text=True,
                                capture_output=True, check=True, timeout=100)
        return result.stdout

    run_pair(adb, json.load(sys.stdin), args.mode)


if __name__ == "__main__":
    main()
