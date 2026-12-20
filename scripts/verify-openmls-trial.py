"""Verify the Vennel development OpenMLS 0.9.2 suite 1 debug build.

Use the hosted Android library build from Vennel 8b247ec0e03f66b154f98104cfd2f61b3bb1a83d.
The run is 50285251683. Check its source manifest against these three pins.
Ordinary and release builds retain their original pins.
"""
from hashlib import sha256
from pathlib import Path

FILES = {
    "jniLibs/arm64-v8a/libvmls_ffi.so": "ba49a2bb046455fe4882ee7ba5761483a03303d8ee1a3040bcfb11bd70ccbe5c",
    "jniLibs/x86_64/libvmls_ffi.so": "6f0216514222d1a1087a55816d86d7e2928fa6c718b2473fc088d31463548586",
    "kotlin/dev/forgesworn/vmls/ffi/vmls_ffi.kt": "0c9c009ddd2edb5d16bc6d28e3fb733330cc0dbbfc1d95b4447290b99a89fba9"
}


def verify(build):
    trial = build / "openmls-trial"
    nodes = list(trial.rglob("*"))
    expected = {name for name in FILES if name.startswith("jniLibs/")}
    if trial.is_symlink() or any(p.is_symlink() for p in nodes):
        raise SystemExit("Unexpected link in trial inputs")
    if {str(p.relative_to(trial)) for p in nodes if not p.is_dir()} != expected:
        raise SystemExit("Unexpected trial library set")
    for name, digest in FILES.items():
        root = trial if name in expected else build / "vmls-ffi"
        f = root / name
        if not f.is_file() or f.is_symlink() or sha256(f.read_bytes()).hexdigest() != digest:
            raise SystemExit(f"Unexpected OpenMLS trial digest for {name}")


if __name__ == "__main__":
    verify(Path(__file__).resolve().parents[1] / "app/build")
