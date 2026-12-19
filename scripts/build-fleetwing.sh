#!/usr/bin/env bash
# Build the native frame callbacks against the same interface as our pinned AAR.
set -euo pipefail
# Native build tools have no role in signing the finished APK.
unset KITHMOOT_STORE_PASSWORD KITHMOOT_KEY_PASSWORD KITHMOOT_KEYSTORE KITHMOOT_LINEAGE
cd "$(dirname "$0")/.."
ndk="${ANDROID_NDK_HOME:-${ANDROID_HOME:?Set ANDROID_HOME}/ndk/27.1.12297006}"
python3 - <<'PYTHON'
import json
from pathlib import Path
pin = json.loads(Path("third-party/webrtc/android.json").read_text())
if pin["sha256"] != "05309229ae5a2d0428b522cfe991455217fa78e9065735db219b618e881b44fb":
    raise SystemExit("Review Fleetwing frame callback ABI for the new WebRTC SDK")
PYTHON
case "$(uname)" in
  Darwin) host=darwin-x86_64 ;;
  Linux) host=linux-x86_64 ;;
  *) echo 'Use macOS or Linux to build Fleetwing' >&2; exit 1 ;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
export ANDROID_NDK_HOME="$ndk"
for tuple in aarch64-linux-android:arm64-v8a x86_64-linux-android:x86_64; do
  triple="${tuple%:*}"
  out="app/build/fleetwing/jniLibs/${tuple#*:}"
  name="${triple//-/_}"
  compiler="$bin/${triple}33-clang"
  export "CC_${name}=$compiler" "CXX_${name}=$compiler++" "AR_${name}=$bin/llvm-ar"
  export "CARGO_TARGET_$(echo "$name" | tr '[:lower:]' '[:upper:]')_LINKER=$compiler"
  cargo build --manifest-path fleetwing/Cargo.toml --release --locked --target "$triple"
  mkdir -p "$out"
  # The pinned Chromium toolchain uses relative virtual tables only on arm64.
  # Recheck this ABI on both targets before upgrading the AAR.
  vtables=-fno-experimental-relative-c++-abi-vtables
  if [[ "$triple" = aarch64-linux-android ]]; then vtables=-fexperimental-relative-c++-abi-vtables; fi
  "$compiler++" -std=c++20 "$vtables" -O3 -fvisibility=hidden -fno-exceptions -fno-rtti -shared -static-libstdc++ \
    -Wl,-z,max-page-size=16384,-z,common-page-size=16384,--exclude-libs,ALL,--no-undefined,-s -Ithird-party/webrtc/include \
    fleetwing/bridge.cpp "fleetwing/target/$triple/release/libkithmoot_fleetwing.a" \
    -ldl -llog -lm -o "$out/libkithmoot_fleetwing.so"
done
python3 scripts/fleetwing-licences.py
