#!/usr/bin/env bash
# Build a standalone synthetic receive test. No ADB, app, credentials or network.
set -euo pipefail
cd "$(dirname "$0")/.."
ndk="${ANDROID_NDK_HOME:-${ANDROID_HOME:?Set ANDROID_HOME}/ndk/27.1.12297006}"
case "$(uname)" in
  Darwin) host=darwin-x86_64 ;;
  Linux) host=linux-x86_64 ;;
  *) echo 'Use macOS or Linux' >&2; exit 1 ;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
export CC_aarch64_linux_android="$bin/aarch64-linux-android33-clang"
export AR_aarch64_linux_android="$bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
cargo test --offline --locked --release --manifest-path fleetwing/Cargo.toml --target aarch64-linux-android \
  --no-run --lib --message-format=json | python3 -c '
import json, sys
paths = [p for line in sys.stdin if (p := json.loads(line).get("executable"))]
if len(paths) != 1:
    raise SystemExit("expected one native test binary")
print(paths[0])
'
