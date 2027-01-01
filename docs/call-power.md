# Android call power checks

## Behaviour to verify

Ordinary audio calls follow Android’s display timeout. The ongoing call
notification, microphone service, echo cancellation, mute, recording and
transport recovery retain their own lifecycles. An active local camera or
screen share, visible incoming video, recording, broadcast or active room
sharing during a call can still keep the display on.

A listen-only connection disables WebRTC microphone capture before audio
slots are negotiated. Enabling a microphone or sharing app audio enables
the input path. Muting a microphone keeps its track and silences its output.
Turning it off releases the input when it is no longer needed.

When the app is hidden, local and incoming audio callbacks skip waveform
work. The 50 ms meter loop parks. Speech statistics move from a 200 ms
interval to 2 s to retain the incoming audio quality window. These intervals
exclude time spent reading the peers. Returning to the call discards partial
readings and restores the meters.

The camera still requests 1280 × 720 at 30 fps from the sensor. WebRTC
limits the source before background processing and encoding. The limits are
upper bounds and the phone can deliver fewer frames.

| Camera condition | Maximum output before encoding |
| --- | --- |
| Severe or higher thermal status | 480 × 270 at 10 fps |
| Light or moderate thermal status | 480 × 270 at 12 fps |
| Background or face effect, or Battery Saver | 640 × 360 at 15 fps |
| Otherwise | The current audience limit, up to 1280 × 720 at 30 fps |

The first matching condition applies. The audience limit can only reduce
these dimensions and rates further. The default plain background already
uses the effects path. A 640 × 360 limit at light throttling would leave
that path unchanged.

The app checks when the camera starts, when the audience or effects
change, and at the existing two-second call health check. A warmer reading
lowers the limit right away. To raise it again, the app must observe 90
seconds below the relevant threshold. A failed reading or a gap longer
than ten seconds interrupts recovery. A phone that cools from severe to
normal can clear both limits in the same 90 seconds.

Changing the output limit keeps the same camera session, media track
and privacy effects. It leaves the microphone, screen share, incoming
video and sender bitrate limits alone. A lower limit reduces the maximum
number of pixels sent for processing. Actual power use and temperature
still depend on the phone and the rest of the call.

## Repeating the camera cooling check

Run the following only on a disposable Android 15 emulator with an emulated
front camera and both debug APKs installed. The test changes the virtual
device’s reported thermal status and restores automatic reporting on exit.
It does not heat a physical phone.

```sh
adb -s "$EMULATOR_SERIAL" shell am instrument -w \
  -e cameraCooling true \
  -e class dev.forgesworn.kithmoot.media.CameraCoolingDeviceTest#cameraResizesOnTheSameTrackAndWaitsForCooling \
  dev.forgesworn.kithmoot.test/androidx.test.runner.AndroidJUnitRunner
```

Confirm that frames arrive on the same track while the device goes from
cool to light to severe and back. The light phase covers both a plain
camera feed and the default background effect. The camera should remain
limited immediately after cooling and recover after sustained relief.
The test saves counts and dimensions to `cache/camera-cooling.json` in the
debug app. The JVM tests cover frame rate limits, smaller calls and groups,
brief recoveries and missing readings. A virtual camera cannot measure how
warm a handset feels.

## Local checks on 16 December 2026

The first patch (baf53957) used Android 0.6.252 (7cdf82cb). The debug APK
SHA-256 was `186d2506c79bf08c3c724265797e9d4281a16fbf0b91e2f4af21b07fcee96c84`.
The app unit suite passed 4,025 tests with four integration tests skipped.

On a disposable API 35 Google APIs ARM64 emulator with Play services
disabled, the first version of this patch still opened two Android audio
recorders for one speaker and one listener. The existing mute check failed
three times. Restricting input to the microphone or shared audio fixed that
failure. Three consecutive runs of SoloMicrophoneActivityTest then passed.
One speaker used one recorder. Two connected listeners used none. The
receiver’s incoming packet count advanced while the sender’s UI meters
were parked. The test drove app visibility directly. Leave and rejoin and
the Compose display flag test also passed.

Both CameraLifecycleProfileTest cases passed. The default, raw and
backdrop modes delivered frames. Across three hide, resume, switch and
restart cycles, the hidden and stopped phases delivered zero frames.
The emulator did not establish a handset frame rate or thermal response.

A JDK 21 host microbenchmark ran seven trials of 30,000 fixed 480-sample
PCM16 blocks per version, draining once per five blocks. After the first
trial, the JVM thread allocation counter reported 5,305 bytes per block
before and 348–355 after the first patch. A second change copies the
bounded input once per callback and clears the temporary bytes before
returning. Repeating the benchmark gave 5,305.6 bytes per block before
and 294.4 after, with matching checksums of RMS and selected peaks.
This covers the waveform meter alone, excluding UI rendering.

## Pixel 10 Pro XL on 16 December 2026

GrapheneOS 2026113000, Android 17, disposable secondary user without
Google Play. The phone was plugged in at 100%. No charge drain, time to
empty or sustained reduction in temperature can be inferred from these runs.

PhysicalCallPowerTest connected two WebRTC engines in one process, with
in-memory signalling, no external peer or ICE server and no media export.
Only one endpoint published a microphone and, for video, the default camera
background. Both endpoints shared one speaker route. There was no remote
screen rendering or human check of sound or picture quality. Each phase
had five seconds to settle before measurement. Brightness
was fixed at 60 with Battery Saver off. For the hidden and listener phases
the fixture set visibility directly on both engines with the display on.
Process CPU includes both endpoints and can exceed 1,000 ms per second
when multiple cores are busy.

### Comparison with debugging disabled

Both probe builds used the debug variant in temporary source copies
with `isDebuggable = false`. ART reported `status=speed` for both after
`cmd package compile -f -m speed dev.forgesworn.kithmoot.callprobe`.
These builds use the same application code as the two debug probes below.
They do not include release shrinking or store signing.

| Source | Application APK SHA-256 |
| --- | --- |
| 7cdf82cb | `92a4d9e8aefe99791666e7c42c6f5b1569697048317b0ed9ff268f7fb9058cb0` |
| With changes including bulk waveform reads | `4091f1696abb674769322b4a89f83e1dae20d54b0ecee55689185ce122f83687` |

One original run followed by one revised run, 18 seconds per phase.
Every interval started and ended with the display on, battery at 35.7 °C
and thermal status NONE. CPU time is normalised by the measured elapsed
time. The small sample and fixed order limit precision.

| Phase | Original CPU ms/s | Revised CPU ms/s | Reduction | Original → revised active recorders |
| --- | ---: | ---: | ---: | ---: |
| Audio, meters visible | 1,811 | 1,139 | 37% | 2 → 1 |
| Audio, meters hidden | 1,574 | 728 | 54% | 2 → 1 |
| Both listening, meters hidden | 1,088 | 161 | 85% | 1 → 0 |
| Video with microphone | 1,600 | 1,253 | 22% | 2 → 1 |

Audio packet counts increased by 1,808 on both visible runs, by 1,807 and
1,806 when hidden, and by 1,804 and 1,808 during video. The original
receiver decoded 66 frames and the revised one decoded 64. Both rates
were low at about 3.6 fps. The video comparison includes the audio changes
and does not isolate camera cost. A separate peer is needed to assess
sustained frame rate and picture quality on a normal call.

### Debug comparison

The first complete pair measured 25 seconds per phase with these debug APKs.

| Source | SHA-256 |
| --- | --- |
| 7cdf82cb | `cc56771f99b90af7ecbb0c7a6d1811b385ab4f1a52a1d22689a46cf7482ac17f` |
| With changes including bulk waveform reads | `08d6f228699e1f660efb96e12d2ffc1551845a5876619c99553264b6dc5f2c06` |

| Phase | Original CPU ms/s | Revised CPU ms/s | Original → revised active recorders |
| --- | ---: | ---: | ---: |
| Audio, meters visible | 2,422 | 1,632 | 2 → 1 |
| Audio, meters hidden | 2,312 | 814 | 2 → 1 |
| Both listening, meters hidden | 1,901 | 243 | 1 → 0 |
| Video with microphone | 2,804 | 1,801 | 2 → 1 |

The hidden receiver gained 2,506 audio packets before and 2,510 after.
The revised meters stayed parked. Android reported thermal status NONE in
both runs. The original battery reading was 33.2 °C and the revised reading
was 34.3 °C. Only 84 and 81 frames respectively decoded over the video
windows. A reverse-order debug pair after requesting compilation reported
ART status `verify`. The revised receiver decoded only nine frames and the
original decoded none. Thermal status reached LIGHT and battery temperature
reached 36.3 °C. That pair is excluded. Earlier setup attempts with failed
audio initialisation or a varying display state are also excluded.

### Screen timeout

With a 15-second timeout and the revised app's microphone foreground
service running, the display slept by timeout and MainActivity stopped.
The test then set both test engines hidden. Over 30.37 seconds with the
display off the receiver gained 3,042 audio packets. Both meters stayed
parked. Android reported one recorder, unsilenced at both samples. This
exercises actual screen sleep and the foreground service. The test owns
the two engines outside RoomViewModel and does not exercise the full
room UI, incoming call flow or a locked two-phone conversation.

### Repeating the local probe

After normal native preparation, build with
`./gradlew -Pkithmoot.callProbe=true :app:assembleDebug :app:assembleDebugAndroidTest`.
This selects a separate debug application ID and omits unrelated exported
instrumentation fixtures. Verify both APK IDs before installing them only
for a newly created, active disposable secondary user. Grant microphone and
camera access only there. Run the following with the authorised phone and
user ID selected explicitly.

```sh
adb -s "$ANDROID_SERIAL" shell am instrument --user "$PROBE_USER" -w -r \
  -e class dev.forgesworn.kithmoot.media.PhysicalCallPowerTest \
  -e localCallPower true -e phaseSeconds 25 \
  dev.forgesworn.kithmoot.callprobe.test/androidx.test.runner.AndroidJUnitRunner
```

For audio alone, set the test user's timeout to 15 seconds and include
`-e screenOffAudio true -e phaseSeconds 30` in place of the duration above.
Save only the aggregate LOCAL_POWER rows. Remove the two probe packages,
return to the original user and remove the disposable user afterwards.

### Verification and clean-up

The final normal app build passed 4,026 unit tests with four skipped.
All 754 protocol tests passed. Debug, instrumentation and unsigned release
APKs built. Lint reported zero errors, with 50 debug and 43 release warnings.
The test user's permissions were revoked and both probe packages removed.
The original user was restored, the disposable user deleted and the Pixel
returned to its locked, dozing state with the original 0.6.252 (275) install.

## Unplugged Pixel 10 Pro XL on 16 December 2026

The same GrapheneOS build ran both WebRTC endpoints in a new secondary
user without Play services. The screen timed out during both audio calls.
The fixture activated the microphone foreground service and followed the
activity stopping by setting its two engines hidden. The receiver's actual
inbound audio counter advanced in every 15-second interval. This was a local
media test with in-memory signalling, so no incoming-call screen or ringtone
was expected. There was no external peer, mobile network load, remote video
renderer or human assessment of sound quality.

Both application builds had debugging disabled and ART reported `speed`.
The original 7cdf82cb application used a separate `.callprobebase` suffix
so both versions could be tested in one unplugged session. Its SHA-256 was
`24119e9cf6d4a3a43ed8a3685daaa75ffa2cbbdd404d43dc052c28a94be55ce0`.
The revised APK from 49725f22 matched the `4091f169…` application above.
The test recorded aggregate counters only. No audio or camera frames were
saved.

### Screen-off audio

One ten-minute call per build, original first. Each had 41 samples with
the display off, no external power, Battery Saver off, the same speaker
route and Android thermal status NONE. Both runs started at a displayed
100%. Charge comes from Android's whole-phone counter, read in µAh.

| Measured over ten minutes | Original | Revised |
| --- | ---: | ---: |
| Charge counter start → end (µAh) | 5,305,000 → 5,260,000 | 5,255,000 → 5,220,000 |
| Charge used | 45 mAh | 35 mAh |
| Process CPU ms/s | 1,587 | 802 |
| Incoming audio packets | 59,988 | 60,000 |
| Active, unsilenced recorders | 2 | 1 |
| Battery temperature start → end | 33.5 → 32.2 °C | 32.2 → 32.2 °C |

The difference was 10 mAh, about 22% less charge in this pair. The
counter advanced in steps of 2.5 mAh. The reduction is four such steps.
The phone was cooling after unplugging and the second call started cooler.
One pair cannot establish a general battery-life improvement or less heat.

### Video

Reconnecting USB interrupted the first revised video call. The last
unplugged sample was at 510 seconds. The phone used 102.5 mAh and reported
a battery temperature change from 30.7 to 33.6 °C. The receiver gained
51,002 audio packets and decoded 1,818 video frames (3.56 fps). The next
sample was plugged in and excluded. The original video call had not started. There is no paired video battery
result. The owner returned to the original profile. Both application and
instrumentation pairs, the local test files and the disposable profile were
removed. The 0.6.252 (275) installation and its update time were unchanged.

### Running a single unplugged phase

Use the same explicit local test opt-in, device and disposable user as
above. Add `-e batteryPhase audio` or `-e batteryPhase video` and use
`-e phaseSeconds 600`. The test checks for external power and a supported
charge counter before starting. It records a row at each end and every
15 seconds in between. The audio phase needs a short display timeout.
The video phase keeps the display awake and uses the default camera effect.
Discard samples with external power, lost transport or changed conditions.
If unplugging also disconnects USB, arrange on-device execution and
capture of the test runner's output before unplugging.

## Longer two-phone comparison still needed

Use the same GrapheneOS handset without Google Play, build variant, peer,
audio route, network, display brightness, timeout and room size on both
revisions. Record the revision and installed APK digest. Start each run
unplugged at a similar charge and temperature. Keep the peer talking and
moving in the same way. Use at least two 10-minute runs per condition,
alternating the order and allowing the phone to cool between runs.

1. Make an audio-only call. Let the display time out. Check sound in both
   directions, mute and unmute, notification controls and fresh meters on
   return. Repeat with the display manually locked from the start.
2. Make a video call with the default background, then a separate call with
   effects off in a suitable test space. Verify the far end’s received
   dimensions, frame cadence and continuity. Check face protection, camera
   switches, hiding and resuming, and screen-share readability separately.
3. Repeat with Battery Saver enabled and then disabled. Verify the camera
   adapts and recovers. Record naturally occurring thermal status changes.
4. Hang up. Confirm the camera and microphone release and the display times
   out. Discard comparisons with dropped calls, missing sound, different
   media settings, charging or a change of network route.

The existing opt-in PhysicalCallProbeTest runs only in a separate .callprobe
build on a disposable secondary Android user. Every 15 s its local test
output includes process CPU milliseconds, display state, power saving,
Android thermal status, plugged state, battery temperature in tenths of a
degree Celsius when available, and remaining charge in µAh when supported.
Compare charge drop per hour over the connected interval, the change in
temperature, highest thermal status and process CPU time. Charge and battery
temperature cover the entire device. Record missing counters as unavailable.
A virtual camera and host allocation measurements cannot establish handset
temperature or battery life.
