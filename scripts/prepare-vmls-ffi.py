#!/usr/bin/env python3
"""Verify the exact VMLS Android bundle selected for the requested profile."""

import hashlib
import json
import os
import shutil
import sys
import tempfile
import zipfile
from pathlib import Path
from typing import NamedTuple

EXPECTED_ARCHIVE_SHA256 = "0de096b79e7ef3a7d98c97dac74ea0582d5b1856d8bdb8d646d911b82aceaa26"
EXPECTED_COMMIT = "feea45fc4ca172b05ea671579df51e936c5804b6"
# Exact manifest bytes from the archive pinned above bind its payload hashes
# to the reviewed artifact even when the original ZIP is no longer retained.
EXPECTED_MANIFEST_SHA256 = "7ae7edf6658ba386cc4cd3ece43877b7e6ab970e69f2922de505f7b16385a946"
EXPECTED_TEXT_MANIFEST_SHA256 = "ce443a3d85d8baf01eb2dc390bb9bb9ec04aa16ac86512c2cd4d262d3ce6b3d0"
EXPECTED_FILES = {
    "jniLibs/arm64-v8a/libvmls_ffi.so",
    "jniLibs/x86_64/libvmls_ffi.so",
    "kotlin/dev/forgesworn/vmls/ffi/vmls_ffi.kt",
    "manifest.json",
    "manifest.txt",
}


class Bundle(NamedTuple):
    directory: str
    archive: str
    commit: str
    manifest: str
    text_manifest: str


STANDARD = Bundle("vmls-ffi", EXPECTED_ARCHIVE_SHA256, EXPECTED_COMMIT,
                  EXPECTED_MANIFEST_SHA256, EXPECTED_TEXT_MANIFEST_SHA256)
# Vennel Android bundle run 50285251683. These identify the inner archive
# and its manifests, not the outer GitHub Actions transfer archive.
ADMIN2 = Bundle(
    "vmls-admin2-ffi",
    "078c9592031afed7980140cb7d998abc1882a8ffcc481c30f5dbbceb69927435",
    "8b247ec0e03f66b154f98104cfd2f61b3bb1a83d",
    "9cbb9c074b04b0241442b5118fafc74dd226f444051b3d6e6a748490b16b2c6d",
    "cca96be44161c7b349352385e39ae79174b935e61dd7b3749905f6078f312bf6",
)


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def fail(message: str) -> None:
    raise SystemExit(f"error: {message}")


def verify_prepared(output: Path, pin: Bundle = STANDARD) -> None:
    files = {str(path.relative_to(output)) for path in output.rglob("*") if path.is_file()}
    if files != EXPECTED_FILES or any(path.is_symlink() for path in output.rglob("*")) or output.is_symlink():
        fail("prepared VMLS bundle has an unexpected file set or symlink")
    if sha256_file(output / "manifest.json") != pin.manifest or sha256_file(output / "manifest.txt") != pin.text_manifest:
        fail("prepared VMLS manifest does not match the reviewed archive")
    manifest = json.loads((output / "manifest.json").read_text())
    if manifest.get("format") != 1 or manifest.get("source_commit") != pin.commit or manifest.get("min_sdk") != 26:
        fail("prepared VMLS manifest does not identify the reviewed source")
    records = manifest["files"]
    if len(records) != 3 or {r["path"] for r in records} != EXPECTED_FILES - {"manifest.json", "manifest.txt"}:
        fail("prepared VMLS manifest has an unexpected payload set")
    for record in records:
        path = output / record["path"]
        if path.stat().st_size != record["bytes"] or sha256_file(path) != record["sha256"]:
            fail("prepared VMLS checksum failed: " + record["path"])


def main() -> None:
    repository = Path(__file__).resolve().parent.parent
    args = sys.argv[1:]
    pin = STANDARD
    if args[:1] == ["--admin2"]:
        pin = ADMIN2
        args = args[1:]
    output = repository / "app/build" / pin.directory
    if args == ["--verify-prepared"]:
        verify_prepared(output, pin)
        return
    if len(args) != 1:
        fail("usage: scripts/prepare-vmls-ffi.py [--admin2] ARCHIVE | --verify-prepared")
    archive = Path(args[0]).resolve()
    if not archive.is_file():
        fail(f"VMLS archive does not exist: {archive}")
    if sha256_file(archive) != pin.archive:
        fail("VMLS archive SHA-256 does not match the reviewed artifact")

    with zipfile.ZipFile(archive) as bundle:
        entries = [entry.filename for entry in bundle.infolist() if not entry.is_dir()]
        if len(entries) != len(EXPECTED_FILES) or set(entries) != EXPECTED_FILES:
            fail("VMLS archive has an unexpected file set")
        manifest = json.loads(bundle.read("manifest.json"))
        if manifest.get("format") != 1 or manifest.get("source_commit") != pin.commit:
            fail("VMLS manifest does not identify the reviewed source commit")
        if manifest.get("min_sdk") != 26:
            fail("VMLS manifest has an incompatible minimum SDK")
        records = manifest.get("files")
        if not isinstance(records, list) or {record.get("path") for record in records} != EXPECTED_FILES - {"manifest.json", "manifest.txt"}:
            fail("VMLS manifest has an unexpected native or binding file set")
        for record in records:
            path = record["path"]
            content = bundle.read(path)
            if record.get("bytes") != len(content) or record.get("sha256") != hashlib.sha256(content).hexdigest():
                fail(f"VMLS manifest checksum failed for {path}")

        # Replacement is confined to this generated build directory. The
        # caller cannot redirect cleanup at another path.
        output.parent.mkdir(parents=True, exist_ok=True)
        temporary = Path(tempfile.mkdtemp(prefix="vmls-ffi-", dir=output.parent))
        try:
            for name in EXPECTED_FILES:
                destination = temporary / name
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes(bundle.read(name))
            verify_prepared(temporary, pin)
            if output.exists():
                shutil.rmtree(output)
            os.replace(temporary, output)
        except BaseException:
            shutil.rmtree(temporary, ignore_errors=True)
            raise


if __name__ == "__main__":
    main()
