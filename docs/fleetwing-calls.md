# Fleetwing in native Android calls

In **Settings → Calls**, turn on **Require Fleetwing for calls (experimental)**
on each device. Leave and reopen the room. Join with the usual call controls.
To go back, turn it off on each device and reopen the room again. The default
is off. The choice belongs to this installation. An open call keeps its mode.

- **Waiting for signed media** means the call requires Fleetwing.
- **Received signed media** means at least one incoming frame on a current
  connection passed verification. Check each person's actual media separately.
- **Some devices cannot exchange media** means the settings or clients differ.
  Chat remains available. Compatible pairs can talk, so a group can split.
  A device requiring Fleetwing will never retry with ordinary media.

The switch covers live Opus and VP8 on the ordinary fixed-slot WebRTC mesh.
Chat, admission, recording permissions, network settings and relay selection
are independent. A separate meeting service is unnecessary. There can be one
connection per other device. This implementation does not use a forwarder.

## Gallery in ordinary calls

Updated fixed-slot clients advertise `cameraVisible` on offers and answers.
Only a peer that advertises this field receives subsequent, sequenced
`camera-view` updates on that same connection. Each viewer can ask to
pause off-page cameras independently. A page change leaves microphones,
screen shares, publication permissions and speech protection alone.
Older peers keep sending. Local recording and broadcast output can require
all cameras.

For 8–15 other devices the camera steps down to 480×270 at 12 fps and
240 kbit/s per recipient. At 16 or more it steps down to 320×180 at 10 fps
and 120 kbit/s. With 32 devices, 31 connections per phone still carry
separate audio and may each need a camera encoder. The 32-person target
needs physical testing.

On GrapheneOS without Google Play, join an ordinary room with desktop
and web peers. Work up to 32 simultaneous microphone and camera publishers.
Page through the grid, rotate the phone, scroll the speaker strip and
return to the first page. Verify audible off-page speakers, resumed video,
uninterrupted shares and no repair loop while cameras are paused. Repeat
after a network change and with a recording in progress. Measure heat,
audio gaps and video recovery on the intended relay route.

## Privacy boundaries

For a private route, configure a trusted relay separately, turn on **Hide my IP
address on calls** and check the selected path. Fleetwing alone leaves the
default STUN and TURN settings unchanged. The relay can observe connection
metadata. A participant or compromised device can copy decoded media.

The [Fleetwing signed frame draft](https://github.com/forgesworn/fleetwing/blob/v0.1.0/docs/signed-v1.md)
uses the [SFrame standard](https://www.rfc-editor.org/rfc/rfc9605.html) with
an experimental signature extension. It has no independent security review.
Recorded signalling and later compromise of a recipient device key can expose
past grants. This mode makes no forward secrecy claim and requires no MLS.

## Wire compatibility and implementation

Follow the [KithMoot v1 wire profile](https://github.com/forgesworn/kithmoot/blob/77cf12578127a710b095c15480cc94fb1f0bc952/docs/fleetwing-calls.md#kithmoot-wire-profile-version-1).
The room advertises signed-frame support only with a current call join and
profile 2. A pair binds signals to the call, active room epoch and both join
tokens in device-key order. Leaving, rejoining or changing epoch invalidates
that pair. Each connection direction has fresh keys. Only the existing
recipient-encrypted, device-signed offers and answers carry the 352-byte
grant. Keep grants out of logs, presence and SDP.

Microphone, camera, screen and screen audio each have independent signing,
encryption and replay state. Track replacement and ICE restart on the same
connection retain that state. The Opus TOC or VP8 frame prefix stays visible
to the packetiser and is authenticated along with the direction and role.
The native callbacks drop invalid or duplicate frames before decode.

Kotlin handles the roster, negotiation, policy and control messages.
`fleetwing/bridge.cpp` installs reference-counted WebRTC callbacks. Its
per-slot lock serialises access and retirement. Rust calls the pinned
[Fleetwing library](https://github.com/forgesworn/fleetwing/tree/a9f7ff4ff3852ffae92b8ff02aa0acf64954df5a)
on the native destination buffer. Encoded frames stay out of JNI and Kotlin.
The AAR pin guards an ABI dependency. The SDK uses relative C++ virtual
tables on arm64 and ordinary virtual tables on x86_64. Recheck both before
changing the SDK. See [the header provenance](../third-party/webrtc/README.md).

## Build and automated checks

Follow [the project build steps](../README.md#running-it). Set `ANDROID_HOME`
and install CMake, Python 3.9+, Rust 1.94.1 with both Android targets and
the NDK. The default NDK is 27.1.12297006. Set `ANDROID_NDK_HOME` for a
different installation. Gradle builds the shared library from the locked
source and packages its notices in `assets/fleetwing-licences.txt`.

```sh
cargo test --locked --manifest-path fleetwing/Cargo.toml
./gradlew :protocol:test :app:testDebugUnitTest :app:testReleaseUnitTest
./gradlew :app:lintDebug :app:lintRelease :app:assembleRelease
```

The Rust tests compare the signed bytes with the web Wasm for Opus, VP8 key
and delta frames, then check replay, scope and corruption handling. Both clients
use Fleetwing, so these are integration tests of the same core. JVM tests cover
presence, malformed signalling, grant handling, slot order and attendance.

## Opt-in physical test

Use two explicitly selected test phones. Connect only the first to a VPN.
Use an authorised private Spry instance reachable from both networks over UDP
with two temporary logins. Keep public STUN out of the probe build.

```sh
./gradlew -Pkithmoot.callProbe=true -Pkithmoot.defaultStun= :app:assembleDebug :app:assembleDebugAndroidTest
```

Check both APK package names before installing them. They must be
`dev.forgesworn.kithmoot.callprobe` and its `.test` package. Use fresh
probe installations, grant the probe RECORD_AUDIO for the silent track and
leave the main app alone. The Android test refuses the main package.
Run the ordinary unit suites with the standard defaults in a separate build.

`scripts/check-fleetwing-phones.py` accepts a JSON array on standard input
with two objects in VPN then control order, each with `host` (IPv4), `port`,
`user` and `password`. Pipe the logins from the operator's credential helper.
Avoid credentials in arguments and shell history. Repeat with `ordinary`
and `mixed` in place of `signed`.

```sh
python3 scripts/check-fleetwing-phones.py --vpn "$VPN_SERIAL" --control "$CONTROL_SERIAL" signed
```

The driver creates a disposable room and forwards signed room events over
ADB reverse. A silent Opus track and moving synthetic camera and screen tracks
travel over relay-only WebRTC. The camera detaches and returns. A pass needs
bidirectional chat, progress on all three tracks and, in signed mode, rising
signed and verified counters. Mixed settings require working chat with no
peer connection. Both probes check their default networks and compare salted
mapped addresses. To prove VPN routing, also compare those digests to both
live TURN allocation sources using the driver's optional `observe` callback.
The command alone cannot establish that last match.

Revoke the probe's microphone permission, uninstall both probe packages from
both phones and stop any temporary relay after testing. The driver removes
its reverse mappings and configuration. It leaves installation and relay
lifecycle to the operator.

The test does not exercise real speech, camera capture, Android screen
capture permission, long sessions, VPN handover, restrictive TCP-only
networks or multi-party capacity. Test those separately before relying on
the feature for a group call.

## Forwarded media compatibility test

The experimental forwarded profile uses a different frame layout from
ordinary WebRTC calls. It signs the entire compressed sample with its
routing and timing metadata. The ordinary call setting above still
selects the WebRTC path.

`protocol/src/test/resources/forwarded-fleetwing.txt` is a byte-for-byte
copy of KithMoot web's `test/fixtures/forwarded-fleetwing.txt`. The web
wire notes describe the public test inputs. Each row contains a role,
binding, public verification key, signed frame and captured KRF2 packet.

- Run `./gradlew :protocol:test --tests '*ForwardedAudienceTest'` to
  reconstruct the 32-device audience in reverse order, check the
  binding, open the outer envelope and compare the signed frame.
- Run `cargo test --manifest-path fleetwing/Cargo.toml --locked` to
  reproduce those signed frames with the pinned native library, verify
  each sample, and check timestamp and replay rejection.

These are JVM and host Rust tests with synthetic samples. Live grant
delivery, fragmentation, forwarding, playback and physical GrapheneOS
acceptance remain open for this profile.

The shared `forwarded-grants.json` fixture exercises a browser-created,
device-addressed signal. `ForwardedGrantsTest` verifies the recipient,
publisher, joins, generation, publication list, grant checksum and
single-use installation. The ordinary mesh reader ignores this message.
The installer sees a 32-byte key followed by the 32-byte verification
key. Its input buffer is cleared when the callback returns. A future
media owner must also retire installed receivers when the group closes.
The tests run locally without a room, relay or handset.
