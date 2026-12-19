#!/usr/bin/env bash
# Pin the same Rust compiler and NDK in verification and APK packaging jobs.
set -euo pipefail
rustup toolchain install 1.94.1 --profile minimal --target aarch64-linux-android,x86_64-linux-android
echo 'RUSTUP_TOOLCHAIN=1.94.1' >> "${GITHUB_ENV:?Run in GitHub Actions}"
echo "ANDROID_NDK_HOME=$ANDROID_HOME/ndk/27.1.12297006" >> "$GITHUB_ENV"
sdkmanager 'ndk;27.1.12297006'
