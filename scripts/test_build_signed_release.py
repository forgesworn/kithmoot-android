"""The signed release checks, run against stand-in Android build tools.

The tools print far more than a pipe holds, as a real APK's badging can. A check
that pipes into `grep -q` under pipefail then gives the wrong answer every time,
not just now and then.
"""
import hashlib
import os
import shutil
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "build-signed-release.sh"
CERTIFICATE = "ab" * 32
FILLER = "".join(f"application-label-x{i}:'KithMoot'\n" for i in range(12000))
BADGING = (
    "package: name='dev.forgesworn.kithmoot' versionCode='999' versionName='9.9.9'\n"
    "sdkVersion:'33'\n"
    "targetSdkVersion:'35'\n"
)
VERIFICATION = (
    "Verifies\n"
    "Verified using v1 scheme (JAR signing): false\n"
    "Verified using v2 scheme (APK Signature Scheme v2): false\n"
    "Verified using v3 scheme (APK Signature Scheme v3): true\n"
    "Signer #1 certificate DN: CN=KithMoot\n"
    f"Signer #1 certificate SHA-256 digest: {CERTIFICATE}\n"
)


def executable(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    path.chmod(0o755)


class BuildSignedReleaseTest(unittest.TestCase):
    def build(self, badging=BADGING, verification=VERIFICATION):
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root)
        (root / "scripts").mkdir()
        shutil.copy(SCRIPT, root / "scripts")
        engine = root / "app/build/vmls-admin2-ffi/jniLibs/arm64-v8a/libvmls_ffi.so"
        engine.parent.mkdir(parents=True)
        engine.write_bytes(b"engine")
        with zipfile.ZipFile(root / "unsigned.apk", "w") as apk:
            apk.writestr("lib/arm64-v8a/libvmls_ffi.so", b"engine")
        release = "app/build/outputs/apk/release"
        executable(root / "gradlew",
                   f"#!/bin/sh\nmkdir -p {release}\ncp unsigned.apk {release}/app-release-unsigned.apk\n")
        (root / "unsigned.txt").write_text(BADGING)
        (root / "badging.txt").write_text(badging + FILLER)
        (root / "verification.txt").write_text(verification + FILLER)
        executable(root / "tools/aapt",
                   '#!/bin/sh\ncase "$3" in *unsigned*) cat unsigned.txt ;; *) cat badging.txt ;; esac\n')
        executable(root / "tools/apksigner", (
            '#!/bin/sh\n[ "$1" = verify ] && exec cat verification.txt\n'
            'while [ "$1" != --out ]; do shift; done\ncp "$3" "$2"\n'))
        lineage = root / "lineage"
        lineage.write_bytes(b"lineage")
        (root / "keystore").write_bytes(b"keystore")
        environment = dict(
            os.environ,
            ANDROID_BUILD_TOOLS=str(root / "tools"),
            KITHMOOT_KEYSTORE=str(root / "keystore"),
            KITHMOOT_STORE_PASSWORD="synthetic",
            KITHMOOT_KEY_ALIAS="synthetic",
            KITHMOOT_KEY_PASSWORD="synthetic",
            KITHMOOT_CERT_SHA256=CERTIFICATE,
            KITHMOOT_LINEAGE=str(lineage),
            KITHMOOT_LINEAGE_SHA256=hashlib.sha256(b"lineage").hexdigest(),
        )
        return subprocess.run(["bash", str(root / "scripts" / SCRIPT.name)], env=environment,
                              capture_output=True, text=True, timeout=60)

    def test_a_good_apk_is_accepted(self):
        result = self.build()
        self.assertEqual((0, ""), (result.returncode, result.stderr))
        self.assertIn("Verified production APK: ", result.stdout)

    def test_a_bad_apk_is_refused_for_its_own_reason(self):
        cases = [
            ("Refusing a debuggable APK", {"badging": BADGING + "application-debuggable\n"}),
            ("Unexpected application ID",
             {"badging": BADGING.replace("dev.forgesworn.kithmoot'", "dev.forgesworn.kithmoot.other'")}),
            ("Signed APK version changed from its unsigned input", {"badging": BADGING.replace("999", "998")}),
            ("Production minSdk must be 33", {"badging": BADGING.replace("sdkVersion:'33'", "sdkVersion:'26'")}),
            ("Production targetSdk must be 35",
             {"badging": BADGING.replace("targetSdkVersion:'35'", "targetSdkVersion:'34'")}),
            ("Refusing an APK signed with an Android debug certificate",
             {"verification": VERIFICATION.replace("CN=KithMoot", "C=US, O=Android, CN=ANDROID DEBUG")}),
            ("APK signing certificate does not match KITHMOOT_CERT_SHA256",
             {"verification": VERIFICATION.replace(CERTIFICATE, "cd" * 32)}),
            ("APK unexpectedly uses v1 signing",
             {"verification": VERIFICATION.replace("(JAR signing): false", "(JAR signing): true")}),
            ("APK unexpectedly uses v2 signing",
             {"verification": VERIFICATION.replace("Scheme v2): false", "Scheme v2): true")}),
            ("APK does not use v3 signing",
             {"verification": VERIFICATION.replace("Scheme v3): true", "Scheme v3): false")}),
        ]
        for message, changes in cases:
            with self.subTest(message):
                result = self.build(**changes)
                self.assertEqual((1, message + "\n"), (result.returncode, result.stderr))


if __name__ == "__main__":
    unittest.main()
