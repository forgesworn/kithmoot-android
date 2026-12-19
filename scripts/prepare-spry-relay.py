#!/usr/bin/env python3
"""Verify and unpack the one reviewed spry-turn Android relay library bundle.

The built-in call relay (kithmoot docs/design/2026-10-28-built-in-relay.md,
stage A3) runs spry-turn's supervised node inside the app through
libspry_relay.so and the JNI class dev.forgesworn.spry.SpryRelayNative. Only
the two libraries, Spry's three notices and the release's provenance record
are unpacked, into app/build/spry-relay, after the archive digest, its exact file list, the
source commit, the ABI version and every file hash have been checked.
"""

import hashlib
import json
import os
import shutil
import sys
import tarfile
import tempfile
from pathlib import Path

EXPECTED_ARCHIVE_SHA256 = "632eb598adcc7306cf83ea9a07fa628cf2dea70242eff01af89ea80e1d0e5bd7"
EXPECTED_COMMIT = "8db0f6e1da2748949df0b7e31f7cecb8a46b13a3"
EXPECTED_RELEASE = "v0.4.1"
EXPECTED_ABI = 1
# Exact provenance bytes from the archive pinned above bind the library hashes
# to the reviewed release even when the original archive is no longer kept.
EXPECTED_PROVENANCE_SHA256 = "2073436d28c5f90fdf1b8fb45d62c8142dad1a3a399fb1c75a01ea7a972043f2"
PREFIX = "spry-relay-v0.4.1-android/"
ARCHIVE_FILES = {
    "Cargo.lock",
    "LICENSE",
    "NOTICE",
    "README.md",
    "SHA256SUMS",
    "THIRD_PARTY_LICENSES.txt",
    "consumer-rules.pro",
    "docs/embedding.md",
    "docs/supervised-mode.md",
    "include/spry_relay.h",
    "jniLibs/arm64-v8a/libspry_relay.so",
    "jniLibs/x86_64/libspry_relay.so",
    "provenance.json",
}
LIBRARIES = {"jniLibs/arm64-v8a/libspry_relay.so", "jniLibs/x86_64/libspry_relay.so"}
# Spry's licence, notice and third-party licences ship in the APK as assets
# under spry/, beside the library they cover.
NOTICES = {"LICENSE", "NOTICE", "THIRD_PARTY_LICENSES.txt"}
NOTICE_DIRECTORY = "notices/spry/"
PREPARED_FILES = LIBRARIES | {"provenance.json"} | {NOTICE_DIRECTORY + name for name in NOTICES}
# The keep rules the app copies into proguard-rules.pro; a change upstream
# must be reviewed here, not picked up silently.
EXPECTED_CONSUMER_RULES_SHA256 = "8ab4f9de201c4543e15cc45ba6ecfad7167f126095c5833e5f333232469576f8"


def sha256_bytes(content: bytes) -> str:
    return hashlib.sha256(content).hexdigest()


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def fail(message: str) -> None:
    raise SystemExit(f"error: {message}")


def check_provenance(provenance: dict) -> dict:
    if provenance.get("kind") != "spry-turn-release-artefact" or provenance.get("target") != "android":
        fail("spry relay provenance is not for the Android library")
    if provenance.get("gitCommit") != EXPECTED_COMMIT or provenance.get("name") != EXPECTED_RELEASE:
        fail("spry relay provenance does not identify the reviewed release")
    if provenance.get("abiVersion") != EXPECTED_ABI or provenance.get("jniClass") != "dev.forgesworn.spry.SpryRelayNative":
        fail("spry relay provenance has an unexpected ABI or JNI class")
    files = provenance.get("files")
    if not isinstance(files, dict) or set(files) != ARCHIVE_FILES - {"SHA256SUMS", "provenance.json"}:
        fail("spry relay provenance has an unexpected file set")
    return files


def main() -> None:
    if len(sys.argv) != 2:
        fail("usage: scripts/prepare-spry-relay.py ARCHIVE|--verify-prepared")
    repository = Path(__file__).resolve().parent.parent
    output = repository / "app/build/spry-relay"
    if sys.argv[1] == "--verify-prepared":
        verify_prepared(output)
        return
    archive = Path(sys.argv[1]).resolve()
    if not archive.is_file():
        fail(f"spry relay archive does not exist: {archive}")
    if sha256_file(archive) != EXPECTED_ARCHIVE_SHA256:
        fail("spry relay archive SHA-256 does not match the reviewed release")

    with tarfile.open(archive, "r:gz") as bundle:
        members = {}
        for member in bundle.getmembers():
            if member.isdir():
                continue
            if not member.isfile() or not member.name.startswith(PREFIX):
                fail("spry relay archive holds a link or a file outside its folder")
            members[member.name[len(PREFIX):]] = member
        if set(members) != ARCHIVE_FILES:
            fail("spry relay archive has an unexpected file set")
        read = lambda name: bundle.extractfile(members[name]).read()
        provenance_bytes = read("provenance.json")
        if sha256_bytes(provenance_bytes) != EXPECTED_PROVENANCE_SHA256:
            fail("spry relay provenance differs from the reviewed release")
        files = check_provenance(json.loads(provenance_bytes))
        contents = {name: read(name) for name in files}
        for name, expected in files.items():
            if sha256_bytes(contents[name]) != expected:
                fail(f"spry relay checksum failed for {name}")
        if sha256_bytes(contents["consumer-rules.pro"]) != EXPECTED_CONSUMER_RULES_SHA256:
            fail("spry relay keep rules changed; review them and update proguard-rules.pro")

        # Replacement is confined to this generated build directory.
        output.parent.mkdir(parents=True, exist_ok=True)
        temporary = Path(tempfile.mkdtemp(prefix="spry-relay-", dir=output.parent))
        try:
            for name in LIBRARIES:
                destination = temporary / name
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes(contents[name])
            for name in NOTICES:
                if not contents[name]:
                    fail(f"spry relay archive has an empty {name}")
                destination = temporary / (NOTICE_DIRECTORY + name)
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes(contents[name])
            (temporary / "provenance.json").write_bytes(provenance_bytes)
            if output.exists():
                shutil.rmtree(output)
            os.replace(temporary, output)
        except BaseException:
            shutil.rmtree(temporary, ignore_errors=True)
            raise


def verify_prepared(output: Path) -> None:
    """Refuse stale or modified generated files before Android compilation."""
    try:
        provenance_bytes = (output / "provenance.json").read_bytes()
        provenance = json.loads(provenance_bytes)
    except (OSError, ValueError):
        fail("spry relay provenance is missing or invalid; prepare the pinned bundle first")
    if sha256_bytes(provenance_bytes) != EXPECTED_PROVENANCE_SHA256:
        fail("prepared spry relay differs from the reviewed release; prepare the pinned bundle first")
    files = check_provenance(provenance)
    actual = {path.relative_to(output).as_posix() for path in output.rglob("*") if path.is_file()}
    if actual != PREPARED_FILES:
        fail("prepared spry relay directory has an unexpected file set")
    for name in LIBRARIES:
        if sha256_file(output / name) != files[name]:
            fail(f"prepared spry relay checksum failed for {name}")
    for name in NOTICES:
        if sha256_file(output / (NOTICE_DIRECTORY + name)) != files[name]:
            fail(f"prepared spry relay checksum failed for {name}")


if __name__ == "__main__":
    main()
