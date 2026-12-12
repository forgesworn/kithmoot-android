#!/usr/bin/env bash
# Synthetic native capture/export qualification; never runs on a physical phone.
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
: "${ANDROID_SERIAL:?Choose a disposable emulator explicitly}"
case "$ANDROID_SERIAL" in
  emulator-[0-9]*) ;;
  *) echo 'Recording qualification requires a disposable emulator.' >&2; exit 2 ;;
esac
adb_bin="$ANDROID_HOME/platform-tools/adb"
classes='dev.forgesworn.kithmoot.media.recording.AacRecordingTest,dev.forgesworn.kithmoot.media.recording.AvRecordingTest,dev.forgesworn.kithmoot.media.recording.IsolatedRecordingPlayerTest,dev.forgesworn.kithmoot.media.recording.NativeVideoSinkTest,dev.forgesworn.kithmoot.media.recording.RecordingVideoSceneTest,dev.forgesworn.kithmoot.media.recording.RecordingOwnerUiTest,dev.forgesworn.kithmoot.media.recording.RecordingPlaybackUiTest,dev.forgesworn.kithmoot.media.recording.RecordingUploadJournalAndroidTest'
case "${1:-full}" in
  full) classes="dev.forgesworn.kithmoot.media.BrowserCallInteropTest#nativeRecordingExportsBothSidesOfTheBrowserCall,dev.forgesworn.kithmoot.media.BrowserCallInteropTest#nativeVideoRecordingExportsBothSidesOfTheBrowserCall,dev.forgesworn.kithmoot.media.BrowserCallInteropTest#nativeVideoContinuesAfterBrowserReoffer,dev.forgesworn.kithmoot.media.BrowserCallInteropTest#nativeReceivesVideoWithoutSdpSsrc,dev.forgesworn.kithmoot.media.BrowserCallInteropTest#browserDecodesTheMaskedNativeMicrophone,dev.forgesworn.kithmoot.media.BrowserCallInteropTest#browserDecodesOnlyTheApprovedScreenRegions,dev.forgesworn.kithmoot.media.BrowserCallInteropTest#browserDecodesOnlyTheComposedScreenAreas,dev.forgesworn.kithmoot.media.PlaybackCaptureTest#protectedProjectionCoversTheSourceAndLeavesPlaybackOff,$classes"; expected=39 ;;
  local-capture) expected=31 ;;
  codecs) classes='dev.forgesworn.kithmoot.media.recording.AacRecordingTest,dev.forgesworn.kithmoot.media.recording.AvRecordingTest'; expected=5 ;;
  *) echo 'Choose full, local-capture or codecs.' >&2; exit 2 ;;
esac
[[ "$("$adb_bin" -s "$ANDROID_SERIAL" get-state 2>/dev/null)" == device ]] || {
  echo 'The selected disposable emulator is not online.' >&2; exit 2;
}
[[ "$("$adb_bin" -s "$ANDROID_SERIAL" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || {
  echo 'Refusing recording qualification on a physical device.' >&2; exit 2;
}
[[ "$("$adb_bin" -s "$ANDROID_SERIAL" shell getprop sys.boot_completed | tr -d '\r')" == 1 ]] || {
  echo 'Wait for the disposable emulator to complete its boot before running qualification.' >&2; exit 2;
}
cd "$(dirname "$0")/.."
reports="${KITHMOOT_RECORDING_REPORTS:-$PWD/app/build/reports/native-recording}"
mkdir -p "$reports"
# Readiness is part of this gate, not an optional caller convention.
python3 scripts/check-recording-emulator-ready.py --adb "$adb_bin" \
  --serial "$ANDROID_SERIAL" --reports "$reports"
# Feature worktrees can precede the version installed by another candidate.
# Android permits this downgrade for debuggable APKs; this script is restricted
# to a deliberately selected disposable emulator above.
"$adb_bin" -s "$ANDROID_SERIAL" install -r -d app/build/outputs/apk/debug/app-debug.apk
"$adb_bin" -s "$ANDROID_SERIAL" install -r -d app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Do bytecode verification before Android's process-start deadline. A large
# freshly installed debug/test APK can otherwise ANR in DexFileVerifier before
# any application or test code runs on a loaded disposable emulator.
"$adb_bin" -s "$ANDROID_SERIAL" shell cmd package compile -m verify -f dev.forgesworn.kithmoot
"$adb_bin" -s "$ANDROID_SERIAL" shell cmd package compile -m verify -f dev.forgesworn.kithmoot.test
"$adb_bin" -s "$ANDROID_SERIAL" shell am instrument -w -r \
  -e class "$classes" \
  dev.forgesworn.kithmoot.test/androidx.test.runner.AndroidJUnitRunner | tee "$reports/instrumentation.txt"
# am instrument can exit zero even when the test process fails.
rg -q "^OK \\($expected tests\\)" "$reports/instrumentation.txt"
if rg -q 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|^INSTRUMENTATION_STATUS_CODE: (-2|-3|-4)$' "$reports/instrumentation.txt"; then
  echo 'Capture qualification contains a failure or skipped test.' >&2
  exit 1
fi

[[ "$(rg -c '^INSTRUMENTATION_STATUS_CODE: 0$' "$reports/instrumentation.txt")" -eq "$expected" ]]
