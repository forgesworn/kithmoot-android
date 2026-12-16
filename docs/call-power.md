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
| Background or face effect, Battery Saver or moderate thermal status | 640 × 360 at 15 fps |
| Otherwise | Existing audience limits of 720p30, 540p24 or 360p15 |

The default plain background uses the effects path. Its compositor already
limits the long side to 640 pixels. Camera limits are reevaluated on start,
on effect and audience changes, and at the existing 2 s health check.
The sender bitrate ceilings and screen-share format stay unchanged.

## Local checks on 16 December 2026

Built from Android 0.6.252 (7cdf82cb) with these changes. The debug APK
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
before and 348–355 after, with matching checksums of RMS and selected
peaks. This covers the waveform meter alone, excluding UI rendering.

## Matched handset comparison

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
