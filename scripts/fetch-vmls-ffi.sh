#!/usr/bin/env bash
# Fetch the immutable VMLS engine bundle (vmls-ffi) from its source-pinned
# public release (republished on this repository; vennel is private).
# The feea45f asset is published from hosted CI. Local qualification uses
# the already verified archive directly with scripts/prepare-vmls-ffi.py.
set -euo pipefail

if (( $# == 2 )) && [[ "$1" == "--admin2" ]]; then
    url='https://github.com/forgesworn/kithmoot-android/releases/download/vmls-ffi-android-8b247ec/vmls-ffi-android.zip'
    output="$2"
elif (( $# == 1 )); then
    url='https://github.com/forgesworn/kithmoot-android/releases/download/vmls-ffi-android-feea45f/vmls-ffi-android.zip'
    output="$1"
else
    echo "usage: scripts/fetch-vmls-ffi.sh [--admin2] OUTPUT_ARCHIVE" >&2
    exit 2
fi

mkdir -p "$(dirname "$output")"
temporary="$(mktemp "${output}.XXXXXX")"
trap 'rm -f "${temporary}"' EXIT
# A failed transfer leaves the previous archive untouched. The preparation
# script separately pins the archive digest, manifest source commit and every
# contained file, so this URL is a transport rather than a trust root.
curl --fail --location --silent --show-error \
    --proto '=https' --tlsv1.2 \
    "${url}" \
    --output "${temporary}"
mv "${temporary}" "$output"
trap - EXIT
