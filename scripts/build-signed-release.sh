#!/usr/bin/env bash
# Build an unsigned release, then apply the production key and preview lineage.
set -euo pipefail
set +x
umask 077

cd "$(dirname "${BASH_SOURCE[0]}")/.."
for name in KITHMOOT_KEYSTORE KITHMOOT_STORE_PASSWORD KITHMOOT_KEY_ALIAS KITHMOOT_KEY_PASSWORD \
  KITHMOOT_CERT_SHA256 KITHMOOT_LINEAGE KITHMOOT_LINEAGE_SHA256; do
  if [[ -z "${!name:-}" ]]; then
    echo "Missing $name; see docs/android-release.md" >&2
    exit 2
  fi
done
[[ -f "$KITHMOOT_KEYSTORE" ]] || { echo "KITHMOOT_KEYSTORE is not a file" >&2; exit 2; }
[[ -f "$KITHMOOT_LINEAGE" ]] || { echo "KITHMOOT_LINEAGE is not a file" >&2; exit 2; }

normalise_sha() { printf '%s' "$1" | tr -d ':' | tr '[:upper:]' '[:lower:]'; }
expected_cert="$(normalise_sha "$KITHMOOT_CERT_SHA256")"
expected_lineage="$(normalise_sha "$KITHMOOT_LINEAGE_SHA256")"
for expected in "$expected_cert" "$expected_lineage"; do
  [[ "$expected" =~ ^[0-9a-f]{64}$ ]] || { echo "Certificate and lineage fingerprints must be SHA-256 values" >&2; exit 2; }
done
if command -v sha256sum >/dev/null 2>&1; then
  actual_lineage="$(sha256sum "$KITHMOOT_LINEAGE" | awk '{print $1}')"
else
  actual_lineage="$(shasum -a 256 "$KITHMOOT_LINEAGE" | awk '{print $1}')"
fi
[[ "$actual_lineage" == "$expected_lineage" ]] || { echo "Signing lineage does not match KITHMOOT_LINEAGE_SHA256" >&2; exit 1; }

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
build_tools="${ANDROID_BUILD_TOOLS:-$sdk/build-tools/35.0.0}"
for tool in apksigner aapt; do
  [[ -x "$build_tools/$tool" ]] || { echo "Set ANDROID_HOME or ANDROID_BUILD_TOOLS; $tool is missing" >&2; exit 2; }
done

# macOS Bash 3 treats an empty array as unset under set -u.
gradle_profile_args=(--no-daemon)
if [[ -n "${KITHMOOT_INVITATION_PROFILE:-}" ]]; then
  gradle_profile_args+=("-Pkithmoot.invitationProfile=${KITHMOOT_INVITATION_PROFILE}")
fi
if [[ -n "${KITHMOOT_ACCOUNT_NETWORK_DEFAULT:-}" ]]; then
  gradle_profile_args+=("-Pkithmoot.accountNetworkDefault=${KITHMOOT_ACCOUNT_NETWORK_DEFAULT}")
fi
./gradlew "${gradle_profile_args[@]}" :protocol:test :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
unsigned=app/build/outputs/apk/release/app-release-unsigned.apk
[[ -s "$unsigned" ]] || { echo "Unsigned release APK was not produced" >&2; exit 1; }
unzip -p "$unsigned" lib/arm64-v8a/libvmls_ffi.so | cmp - app/build/vmls-admin2-ffi/jniLibs/arm64-v8a/libvmls_ffi.so || {
  echo "Unsigned APK does not carry the verified Private groups engine" >&2
  exit 1
}
unsigned_badging="$("$build_tools/aapt" dump badging "$unsigned")"
version_name="$(printf '%s\n' "$unsigned_badging" | sed -n "s/^package:.*versionName='\([^']*\)'.*/\1/p")"
version_code="$(printf '%s\n' "$unsigned_badging" | sed -n "s/^package:.*versionCode='\([0-9][0-9]*\)'.*/\1/p")"
[[ "$version_name" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Production versionName must be a numeric release version" >&2; exit 1; }
[[ "$version_code" =~ ^[0-9]+$ && "$version_code" -gt 25 ]] || { echo "Production versionCode must be greater than established 0.6.2 code 25" >&2; exit 1; }
output="app/build/outputs/apk/release/kithmoot-${version_name}-production.apk"
rm -f "$output" "$output.idsig"
"$build_tools/apksigner" sign \
  --ks "$KITHMOOT_KEYSTORE" \
  --ks-key-alias "$KITHMOOT_KEY_ALIAS" \
  --ks-pass env:KITHMOOT_STORE_PASSWORD \
  --key-pass env:KITHMOOT_KEY_PASSWORD \
  --lineage "$KITHMOOT_LINEAGE" \
  --min-sdk-version 33 \
  --rotation-min-sdk-version 33 \
  --v1-signing-enabled false \
  --v2-signing-enabled false \
  --v3-signing-enabled true \
  --v4-signing-enabled false \
  --out "$output" \
  "$unsigned"

# These checks match in the shell itself. With pipefail, `printf | grep -q` can
# report "not found" for text that is there: grep leaves at the first match and
# printf then fails on the closed pipe. That refuses a good APK and, worse, lets
# a debuggable one through.
has_line_starting() { [[ $'\n'"$1" == *$'\n'"$2"* ]]; }

verification="$("$build_tools/apksigner" verify --verbose --print-certs "$output")"
actual_cert="$(printf '%s\n' "$verification" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | head -1 | tr '[:upper:]' '[:lower:]')"
[[ "$actual_cert" == "$expected_cert" ]] || { echo "APK signing certificate does not match KITHMOOT_CERT_SHA256" >&2; exit 1; }
[[ "$verification" == *'Verified using v1 scheme (JAR signing): false'* ]] || { echo "APK unexpectedly uses v1 signing" >&2; exit 1; }
[[ "$verification" == *'Verified using v2 scheme (APK Signature Scheme v2): false'* ]] || { echo "APK unexpectedly uses v2 signing" >&2; exit 1; }
[[ "$verification" == *'Verified using v3 scheme (APK Signature Scheme v3): true'* ]] || { echo "APK does not use v3 signing" >&2; exit 1; }
shopt -s nocasematch
if [[ "$verification" == *'certificate DN:'*'CN=Android Debug'* ]]; then
  echo "Refusing an APK signed with an Android debug certificate" >&2
  exit 1
fi
shopt -u nocasematch

badging="$("$build_tools/aapt" dump badging "$output")"
has_line_starting "$badging" "package: name='dev.forgesworn.kithmoot'" || { echo "Unexpected application ID" >&2; exit 1; }
signed_version_name="$(printf '%s\n' "$badging" | sed -n "s/^package:.*versionName='\([^']*\)'.*/\1/p")"
signed_version_code="$(printf '%s\n' "$badging" | sed -n "s/^package:.*versionCode='\([0-9][0-9]*\)'.*/\1/p")"
[[ "$signed_version_name" == "$version_name" && "$signed_version_code" == "$version_code" ]] || { echo "Signed APK version changed from its unsigned input" >&2; exit 1; }
has_line_starting "$badging" "sdkVersion:'33'" || { echo "Production minSdk must be 33" >&2; exit 1; }
has_line_starting "$badging" "targetSdkVersion:'35'" || { echo "Production targetSdk must be 35" >&2; exit 1; }
if has_line_starting "$badging" 'application-debuggable'; then
  echo "Refusing a debuggable APK" >&2
  exit 1
fi

if command -v sha256sum >/dev/null 2>&1; then
  apk_sha="$(sha256sum "$output" | awk '{print $1}')"
else
  apk_sha="$(shasum -a 256 "$output" | awk '{print $1}')"
fi
printf 'Verified production APK: %s\nCertificate SHA-256: %s\nLineage SHA-256: %s\nAPK SHA-256: %s\n' \
  "$output" "$actual_cert" "$actual_lineage" "$apk_sha"
