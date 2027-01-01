# Fleetwing in native Android calls

Join with the usual call controls. Two devices on the default setting use
ordinary WebRTC. If someone requires Fleetwing, a compatible device uses
signed media with that caller automatically. Other ordinary connections
can continue.

To accept **only** signed media, enable **Settings → Calls → Require
Fleetwing for calls (experimental)** and reopen the room. The choice starts
off and belongs to this installation. Matching another caller does not
change it. Older versions may need the requirement enabled on both devices
before reopening the room.

Open **More → Connection details** to see whether signed media has arrived.
If devices cannot exchange media, the warning stays on the call screen.

- **Waiting for signed media** means the app is waiting for a verified
  frame on a connection that uses Fleetwing.
- **Received signed media** means at least one incoming frame on a current
  connection passed verification. Check each person's actual media separately.
- **Some devices cannot exchange media** means a required connection has
  no compatible peer yet. If it persists, check both clients support signed
  media. Chat remains available and compatible pairs can talk.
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
profile 2. In the roster, `fleetwing: 1` requires signed frames and
`fleetwingReady: 1` means a device can honour a requirement. Two devices
that advertise only readiness use ordinary media. An older requiring peer
recognises only the requirement flag. A compatible default device can adopt
that requirement for the rest of the join when every other caller already
requires it. An existing ordinary connection takes precedence over admitting
that older peer.

A pair binds signals to the call, active room epoch and both join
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

## Browser and emulator

Use a disposable API 35 Android emulator with `-no-audio -no-snapshot` and
`-camera-front emulated -camera-back emulated`. Build the debug probe with
the command below. Check the emulator name and the two package names before
installing either APK. Use the emulator’s actual serial throughout.

```sh
./gradlew -Pkithmoot.callProbe=true -Pkithmoot.defaultStun= :app:assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5592 install -t app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5592 install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

Only use `dev.forgesworn.kithmoot.callprobe` and its `.test` package.
From the web checkout run the browser test in `docs/fleetwing-calls.md`
under **Mixed settings on desktop and Android**. The test grants the probe
camera and microphone access, uses a local relay over ADB reverse and tests
both choices of which caller requires signed media. The Electron variant
uses a loopback Spry relay and verifies that both ends use TURN while only
three of six signalling connections answer history requests. Both variants
check two-way chat, Opus packets and decoded VP8 frames. Host audio is
disabled. Always stop and delete the disposable emulator after the run.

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
bidirectional chat, progress on all three tracks and, in both signed and
mixed modes, rising signed and verified counters at both ends.
Both probes check their default networks and compare salted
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

## Rooms whose node forwards their calls

A debug build made with `-Pkithmoot.forwardedCalls=true` asks for this when it
creates a timed room on a node that offers it. The room then reserves the node's
forwarder for its whole life. Release builds never ask. A device admitted to
such a room uses the forwarder whatever its build, and nothing else.

`scripts/check-rtp-emulator.py` runs the trials. KithMoot web's
`docs/forwarded-calls.md` describes them and the design.

## Signed RTP forwarding trial

This trial is separate from both the ordinary mesh and the experimental
KRF2 data channel. It has no settings switch. Do not enable it in rooms
on the strength of a JVM or throughput test.

`ForwardedRtpGroup` takes an already approved set of devices, their current
joins and a complete list of permitted track IDs. It allows two presenters.
A sending slot generates a fresh encryption key and signing seed. The native
bridge replaces the seed with its verification key before the grant is
wrapped separately for each other device. Receiver records must match the
approved publisher, role, track, generation and membership. A failed native
installation retires the group. A malformed or stale event is ignored.
The group owner must close every slot on a change of approval.

`ForwardedRtpSlots` registers the native callbacks on fresh one-way Opus and
VP8 transceivers before negotiation. It requires the current node lease,
relay-only ICE, frame encryption and a separate current approval check.
The Android bridge takes a non-negative signed 32-bit epoch. Larger epochs
are refused before use. The operator sees RTP headers, packet sizes, timing
and the authenticated codec prefix. The frame binding uses the domain
`kithmoot/forwarded/fleetwing/rtp/v1`. The additional authenticated data is
`kithmoot/forwarded/rtp/v1/<role>/` followed by that prefix.

The trial now requires a keeper signature on the exact node, room, call,
epoch, relay operator, device joins, track IDs, roles and generation.
`SignedRtpCall` checks the current roster on admission and recheck. A
higher signed serial for the current call and epoch retires the old
generation even if its replacement cannot start. An unchanged plan can
receive a longer permit. The permit lasts at most five minutes. Expiry
uses both wall and elapsed time.

`ForwardedRtpSlots` additionally requires a live node call lease. The
earlier of the two deadlines causes a recheck on the call executor.
The native peer makes a complete relay-only offer. Before applying an
answer the client checks the operator signature over the plan digest,
a generation-specific routing label and the exact offer and answer.
The label lets the operator route without receiving the device key or
join token. The browser and JVM tests share the signed test vector
`protocol/src/test/resources/forwarded-rtp-admission.json`.

`readRtpDecision` opens an individually addressed keeper decision using
the existing encrypted signalling reader. It checks the inner author,
recipient, freshness, room, plan and permit before returning the approved
layout. Pass the result through `SignedRtpCall` for the current join,
roster, serial and route checks. The ordinary mesh ignores this type.
The shared `forwarded-rtp-decision.json` fixture uses disposable test
keys. It exercises the Kotlin reader with an envelope generated on web.

`RoomSession.signedRtpCall()` provides a view of current admission for
the trial. An owner still needs to deliver the signed plan privately,
recheck immediately on membership or access changes, handle signalling,
explicit capture consent and device claims, refresh the lease and retire
all media on failure.

The trial disables native audio recording and playout before adding any
transceivers. It checks one ordered bundle, media kind, unique identifiers
and complementary directions against the approved slots before applying
the signed answer. Once connected, call `verifyRoute` on the serial call
dispatcher. It requires a succeeded pair with relay candidates at both
ends. Missing or ambiguous selection retires the trial.

Use `syncMedia` on the same dispatcher whenever a role, source, mute,
gallery page or sound choice changes. Only pass explicitly consented
local tracks. A microphone also needs the current claim. Remote sound
needs the monitor claim and explicit per-publication gains. Sibling
devices never supply audio to this device. The current Android recorder
can mix the microphone and presentation. The trial withholds that mix
and requires a separate consent for presentation sound with the
microphone off. A caller must stop outgoing sound before changing the
input mix. Independent simultaneous microphone and presentation sound
from this Android source remains open.

Video sinks use publication ids from the current approval. Provide up
to nine cameras in priority order and up to two presentations. Sample
`cameraBudgetChanged` once a second and, on a change, repeat `syncMedia`
with the latest choices. Two consecutive impaired observations reduce
the camera budget to one, then zero if the problem continues. Recovery
adds one camera after five healthy samples. An incomplete report cannot
restore traffic. Send returned camera selections to the approved operator
in sequence. The control connection and enforcement on a real Android
call still need integration. The JVM checks cover policy and generated
layouts, including 68 slots at 32 devices. They measure no media capacity.

For a scheduled refresh, the experimental controller must call
`ForwardedRtpSlots.rotateLogin` on the serial call dispatcher immediately
after installing the new login. The old allocation retains its own wall
clock and elapsed time bounds. Installing new credentials cannot extend
it. A move to another relay URL requires a fresh connection.

On an unchanged route the peer restarts ICE, gathers the complete local
relay offer and checks the operator's proof before applying the answer.
Both descriptions must use fresh bundled ICE identities and preserve the
ordered media sections, directions, MIDs and certificate fingerprints.
The node's existing selection proof checks the new relay candidate and
rechecks it before the old deadline. Unavailable proof, a late reply
after withdrawal, reversion to the previous allocation, cancellation or
expiry closes the trial. Neither application logs nor diagnostic receipts
need the SDP, credentials or ICE identities.

The ordinary call path never invokes this trial. The local instrumentation
exercises native forwarding. Physical GrapheneOS acceptance remains open.

### Reproduce the checks

Use JDK 21 and the prepared dependencies described above.

```sh
./gradlew :protocol:test
./gradlew :app:testDebugUnitTest --tests '*Fleetwing*' --tests '*NodeCallLease*' --tests '*NodeCallRotation*' --tests '*ForwardedRtp*' --tests '*MediaRoster*'
cargo test --locked --manifest-path fleetwing/Cargo.toml
cargo test --locked --manifest-path fleetwing/Cargo.toml --release signed_audio_receiver_load -- --ignored --nocapture
scripts/build-fleetwing-receiver-check.sh
```

The last command needs the cached pinned Rust dependencies and Android
arm64 target. It prints the path to a standalone test executable and does
not install anything. On an authorised test device, run the binary with
`forwarded_tests` and then `signed_audio_receiver_load --ignored --nocapture`.
Remove the transient executable afterwards. The four-role vector lives at
`protocol/src/test/resources/forwarded-rtp.txt`. It uses public test data.
The JVM checks use an installer double. The restart tests use a simulated
peer and virtual clock with the app's selection proof. They do not exercise
the native WebRTC implementation. Host and Android Rust checks
exercise the actual slot transform without the Java or C++ callback layer.

### Measurements on 23 December 2026

One physical Pixel 10 Pro XL on Android 17 ran the two forwarded vector
tests and 500 batches per load. Each batch opens one signed 60-byte
synthetic input per stream. The 20 ms budget assumes 50 frames per second
per stream. The final two streams represent shared audio. Sender work was
outside the timed section.

| Streams | Required frames/s | Mean µs | p95 µs | Max µs | Batches over 20 ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| 7 | 350 | 350 | 717 | 1305 | 0 |
| 13 | 650 | 448 | 456 | 472 | 0 |
| 33 | 1650 | 1142 | 1151 | 1436 | 0 |
| 36 | 1800 | 1246 | 1258 | 1516 | 0 |

The load test ran in a 2.22 s burst. Thermal status remained 0 and the
battery sensor read 26.7 °C at both ends. Such a short run cannot establish
sustained performance or battery cost. The test did not establish
GrapheneOS without Play. This test measures neither
Opus decoding and mixing nor the cost of simultaneous video, presentation,
camera capture, transport or playback. Repeat on GrapheneOS without Play
and measure the combined workload in a sustained call.

### Local native forwarding exercise

Use the matching web checkout with its library built and a local Spry
executable. Prepare the native dependencies, JDK 21, Android SDK and an
API 35 Google APIs emulator image for the host architecture. From this
repository run

```sh
./gradlew -Pkithmoot.callProbe=true -Pkithmoot.defaultStun= :app:assembleDebug :app:assembleDebugAndroidTest
export E2E_SPRY_RELAY_BINARY=/absolute/path/to/spry-turn
python3 scripts/check-rtp-emulator.py /absolute/path/to/kithmoot
```

The script creates an empty AVD in a separate directory. It checks the
emulator identifier and AVD name before installing the debug probe and
its instrumentation. It revokes the test audio permission, uninstalls
the packages and removes the AVD on exit. Only this debug variant can
resolve the fixture's signed TURN hostname to the emulator host. Release
and ordinary debug builds use the approved URLs unchanged.

The test runs three peers in one Android process. Each has its own
WebRTC factory and native audio device. Device keys stay on the emulator. The web keeper receives
synthetic joins over a local control socket and returns individually
encrypted approvals. Each client also tries one wrong recipient key.
Through attempt 9, clients exchange encrypted publication grants in memory. The
coordinator sends only routing labels, publication IDs, signed-plan
digest, SDP and operator logins to the separate forwarding process.

Each peer sends a muted microphone and a generated camera. Two also
send a generated 320 × 240 screen. The two screen sound positions stay
empty. The test checks signed frame progress, a distinct luminance range
at each remote video sink and packet counts at the operator. One viewer
drops a camera from its page, then restores it. Both screens, the other
viewer and all microphone subscriptions must continue. Withdrawing the
first microphone must stop only its two paths, then both must resume.
A membership change must retire all three clients’ media and prevent
any later update on the retired generation.

This checks the native code path under artificial conditions. It cannot
measure audible speech, real screen capture or text legibility. It
provides no evidence of independent device capacity or GrapheneOS
acceptance without Play.

### Native results on 23 December 2026

The [emulator ledger](evidence/forwarded-rtp-emulator-20261223.json)
includes setup and media failures. The first SDK image lookup failed.
On attempt 2, all routes connected but native audio activation returned
false. The code now reads the resulting enabled state. Attempts 3 and
4 stopped at the local relay offer guard. Those runs did not collect
candidate details, so the cause is unknown.

On attempts 5 and 6 the operator forwarded unexpected RTP. On attempt
6 it received 284 packets on each reserved screen sound position.
The recorder was muted. Packet counts cannot establish what those
packets contained. Native send encodings now start inactive. The owner
explicitly deactivates a superseded encoding before detaching its track.
Attempt 7 passed all three gallery phases with zero reserved packets
from connection to shutdown.

From attempt 8, forwarded Fleetwing send transforms also start dormant,
even after key installation. The owner withdraws signing before removing
a source. Signing and withdrawal use the same native lock. The ordinary
pairwise transform has unchanged initial behaviour. A microphone
withdrawal test exposed shared recording state in the fixture. With
one WebRTC factory in attempt 8 all three microphones stopped.

Attempt 9 used separate factories. Each selected exactly one relay
candidate. In the mute interval after draining, the first microphone
sent zero packets. The other two sent 208 and 213 packets respectively.
The ten intended video paths still decoded the expected pattern. All six
remote microphone paths progressed again after restoring the first mic.
No reserved audio packets arrived. The clients retired their media and
the operator checked all 30 transceivers for shutdown and cleared packet
history. The test observes activity after a warm-up period and does not
measure the duration of an audible interruption.

From attempt 10, three native RoomSessions authenticated with a local
node fixture. The keeper wrapped the signed decision for each device.
The clients used their authenticated subscriptions to receive those
decisions and exchanged six addressed grants through the same node.
The fixture routes its test socket through the emulator host only.
Attempt 10 found no relay candidates on any of the three connections.
Attempt 11 passed all five phases and an explicit departure recheck.

From attempt 12, the owner observes the live room, including roster,
epoch and credential changes. A clock rechecks silent expiry. Cancelling
the owner also closes the media. Attempts 12 and 13 found zero relay
candidates again. The network appeared active before and after attempt
13. The reason for those setup failures remains unknown. Attempt 14
passed. The measured time from initiating a local departure to all three
observers stopping was 1,169 ms. This includes propagation through the
room and native disposal. It does not measure when the final packet
left a sender. All 30 operator positions were cleared.

### Mixed native and browser sessions

Use the same script and probe APKs with the web repository's disposable
packaged Electron fixture. Set `RTP_ELECTRON_BINARY` to that fixture,
`RTP_ANDROID_MIXED=1` and prepare Chromium for Playwright. Run the
script from this repository with the matching web checkout as above.
Use a separate application data directory for every run. The controller
creates that directory and deletes it when the exercise ends.

The [mixed ledger](evidence/forwarded-rtp-mixed-20261223.json) records
one Android participant, one packaged Electron test presenter and one
Chromium presenter on the same host. Both presenters send a 720p chart
with a moving pointer, presentation sound, camera and microphone. The
native recorder and speaker are muted. The emulator sends a coloured
camera pattern. No actual screen or room is captured.

Mixed attempts 1 and 2 ended with zero Android relay candidates. Attempt
3 completed all three pages. The minimum overlap on the synthetic text
row was 95.7% for Android and 98.2% for the browsers. Android saw at
least 28 distinct pointer columns per screen per interval. It received
no frames on the deselected camera while the other viewer continued.
All three clients retired within 242 ms of the final acknowledgement.

On attempt 4 WebRTC first reported gathering complete with no network
interfaces. The first relay arrived 244 ms later. The operator could
not verify its selected pair and the exercise stopped. This observation
does not diagnose any earlier zero-candidate failure.

The Android owner now waits for a complete relay offer to remain
unchanged for at least 200 ms, or 500 ms if the initial description
was empty or changing. The wait ends after four seconds. Any direct
candidate in a complete description stops the attempt. After each
client verifies its selected pair, the fixture checks the independent
operator before enabling the first sender.

Attempt 5 also had an empty initial gathering. The offer became ready
after 717 ms. Both ends verified the routes. Text overlap reached at
least 95.5% on Android and 98.4% on the browsers. All three sessions
retired in 275 ms. Android-only attempt 15 passed all five phases
and retired in 242 ms. No run establishes human reading, audibility,
production route availability or the cause of a real call failure.

### Automatic Android gallery response

The mixed exercise now drops one in five packets of the desktop
microphone on its way to Android, then stops the loss once Android
requests zero cameras. This applies only to the disposable fixture.
Android decides which cameras to request from its own receiver counters.
Unselected inputs, outgoing tracks and ambiguous stats rows are excluded.
The test sends synthetic observations to its private coordinator.
The operator sees only the changing camera selection and test commands.

Attempt 6 timed out before the Android candidate summary. Its log
cannot distinguish waiting for the grants from preparing an offer
or gathering. Attempt 7 used `RTP_WIFI_ONLY=1` on the disposable AVD.
It passed with 45 deliberately omitted packets. The requested camera
count went from two to one, then zero, one and two. The final selection
came after 15,342 ms. The other camera recipients continued, both
screens produced at least 12 pictures per measured interval and the
four Android audio energy counters increased in every interval. The
four incoming sounds are two generated microphones and both shares.
The first microphone showed concealment in five intervals. Both
cameras decoded again after restoration.

The final 4,244 ms in this test includes 30 generated frame intervals,
the restored camera check and client withdrawal. It is not a standalone
departure measurement. This test does not measure intelligibility.

Attempts 8 and 9 used the same Android media code with the new browser
source and viewer controls and expiring operator routes. Attempt 8
stopped before installation. The Android boot property was set before
the service that disables simulated mobile data was available. Attempt 9
waited for that service on the disposable AVD. It passed after an empty
first gathering and a stable relay 1,815 ms later. Minimum chart overlap
was 95.4% on the emulator and 97.8% on the browsers.

During 21 sampling intervals 152 desktop microphone packets were omitted
for this listener. All four incoming energy counters advanced. The zero
camera page was requested at 17,322 ms and both cameras were requested
again at 28,020 ms. The test applies loss until the zero camera request.
The longer delay increased the number of omitted packets. This passing
check should not be used as a target response time. The subsequent
4,805 ms includes restored camera checks and withdrawal.

After attempt 9, the receiver counts sustained loss of audio packets
alongside concealment. Three or more missing packets representing at
least 5% of the interval count as pressure. Both signals in one sample
count once. Two successive impaired intervals trigger a reduction.
Attempt 10 began with the emulator on simulated Wi-Fi only. The
instrumentation crashed at startup before the call and the coordinator
timed out. The presenter and its temporary profile required separate
cleanup. There is no measurement of the new behaviour in that attempt.

The runner now puts browser profiles under its temporary directory,
starts the coordinator in a separate process group and terminates that
group on timeout. It counts selected crash indicators without printing
the device logs. Local subprocess checks covered a successful exit, a
nonzero exit and a timeout.

### Grant delivery on a busy room socket

The Android receiver now resolves the authenticated inner sender against
the approved publication map. It no longer needs a decryption attempt
per possible speaker. The explicit sender check remains available to
callers that know the publisher in advance.

A listener awaiting its own approval can keep one sealed grant from each
current remote device. It validates the sender and address, retains only
the wrapped event and checks for a change in the room snapshot. On
approval the listener consumes the queue once. The approved group
independently checks the signature, age, sender, tracks and generation
before installation.

The JVM test uses 32 device keys with a microphone and camera each and
two additional presentations with sound. All devices produce a total of
992 addressed envelopes. One listener receives the other 31 before
approval. An installer double counts 68 slots for that listener and
checks that all are subsequently retired. Duplicate and stale envelopes
are refused. The full protocol suite passed 799 tests. No codecs, actual
pictures, native decoder load or network capacity were measured here.

### Delayed approval during a three-client call

Attempt 11 stopped while unpacking the isolated runner on the M4, before
starting any clients. Attempt 12 used Android 44e2d65d and web 67dcec62
on that host. It ran a fresh API 35 emulator with simulated mobile data
off, packaged Electron and Chromium. Both senders' sealed grants reached
the Android listener before its decision. It buffered two grants, then
the three endpoints established relay pairs and exchanged ten tracks.
The lowest chart overlaps were 95.5% on Android and 97.6% in the browsers.

The operator omitted 40 desktop microphone packets for Android. The
receiver reported 8, 12, 10 and 10 missing packets in the first four
intervals. It requested one camera at 2,063 ms and zero at 4,112 ms.
Loss injection then stopped. It requested one camera again at 9,204 ms
and both at 14,316 ms. Both charts kept moving and all four audio
energy counters rose each interval. The following 3,159 ms included
restored camera checks and withdrawal. All 30 operator transceivers
were cleared and the disposable AVD was removed.

These times come from generated media on one computer. Attempt 9 used
a different machine and an earlier receiver. The comparison cannot
isolate the effect of the changed pressure rule. Android transmitted
a muted microphone. Physical GrapheneOS speech and reading remain open.

### Failed repeats with the revised operator

Attempt 13 used Android 44e2d65d and web 0d939ab9 on the M4. The
operator attempted to copy all eight remote inputs to the emulator.
In the first measured interval Android counted zero accepted audio
frames on all four inputs, zero signed video and zero decoded pictures.
Two previously measured screen widths of 1280 did not establish
progress. Browser presenters counted 34 incoming audio frames and
five camera frames each from Android over their wider observation.
The two browser chart scores were 98.0% and 98.1%. The test stopped at
the Android chart check. Operator copy counts cannot establish receipt.

Attempt 14 used the same pair of revisions on the M1. The instrumented
process reported a crash and no control socket arrived in the 25-second
startup window. The crash log category counts did not identify a cause.
This attempt contributed no media evidence.

### Packet observations on the Android receiver

Attempt 15 on the M4 used Android 4c1d3eda with web f7a4be2c. The
instrumented process reached the test socket in 2,402 ms. The startup
deadline is now 45 seconds. The media checks kept the same thresholds.
The operator confirmed all three pairs at the end of each page and
Android confirmed its relay pair before and after each native sample.

The incoming packet deltas in the evidence file list the four audio
inputs, two cameras and two screens, with the desktop before the browser
in each pair. The receiver matches a single native input to the approved
slot. Missing rows, changed receivers and reset counters yield no delta.
Every selected input advanced. The hidden camera had no usable delta,
zero signed and decoded frames, and zero operator copies in that phase.
The Android observation intervals were 3,854, 3,267 and 3,233 ms. The
operator measurements include warm-up and cover longer intervals.

The lowest chart overlap was 95.4% on Android and 98.5% in the browsers.
With 40 dropped microphone packets the first four intervals each reported
ten missing. Android reduced camera subscriptions at 2,047 and 4,082 ms
and restored them at 9,157 and 14,238 ms. All four audio signals advanced.
No real microphone, speech intelligibility, physical GrapheneOS playback
or independent network was tested. The isolated build passed 799 JVM
protocol tests and 71 focused application tests.

### Device requests on the room socket

The mixed trial now uses the pinned node room for the Android device's
signed, recipient-encrypted request. The local participant, device,
session and join come from the active room. The request includes the
room epoch, call, operator pin, serial, challenge and proposed tracks.
A request cannot open capture. The signed decision must name the same
challenge, serial and publications. The generic call signal reader
ignores this message type. The local fixture still controls the challenge
and supplies the operator pin.

Attempt 16 on the M1 passed with Android 4c9c4521 and web f59be90b.
The API 35 emulator and both browser engines joined through three
verified relay pairs. Both early grants were held until approval.
Minimum generated chart overlap was 95.6% on Android and 98.0% on the
two browsers. The test omitted 57 packets of the desktop microphone to
Android only. Android reduced its selected cameras from two to one and
then zero by 6,904 ms, restoring both by 19,647 ms. All four received
audio streams reported rising energy. The Android microphone was muted.
This does not measure audible phone speech or a physical GrapheneOS call.

The debug app and instrumentation builds succeeded. There were 800
passing protocol tests and 71 passing focused application tests.

### Signed invitations

The next revision receives the invitation on the current authenticated
room subscription. Android checks the room keeper, node, operator,
participant, session, call join, epoch, serial, freshness and requested
roles. It checks the same membership again before replying. It gets no
challenge from the instrumentation channel. A duplicate invitation or
one allowing fewer roles than requested cannot start publication.

Attempt 17 on the M1 passed with Android cbb065b0 and web 7f9913b6.
The Android API 35 emulator, Chromium and packaged Electron test app
exchanged invitations, requests, decisions and grants on the room relay.
The Android client held both early grants for its delayed approval. It
reported at least 95.6% overlap on the charts and the browsers at least
98.2%. Following 50 deliberate microphone packet omissions, its selected
cameras fell to zero by 6,155 ms and returned to two by 17,237 ms.
All four incoming audio energy counters advanced. The emulator microphone
was muted throughout. Across 17 attempts there are eight passes, eight
setup failures and one media failure. The latest debug builds, 801
protocol tests and 71 focused app tests passed. Physical listening,
capture and behaviour in the ordinary app are still unverified.

### Room microphone and playback claims

The signed trial now checks the live local join and monitor claim before
applying playback gains. It excludes other devices of this account. For
each remote participant only the microphone claim holder with one live
microphone advert can be heard. Presentation sound requires both the
screen and its audio from the same device. The presence track reference
is independent of the private publication identifier. The room watcher
can disable playback and withdraw the microphone without a UI update.
Only a fresh local media application can re-enable them.

[Attempt 18](evidence/forwarded-rtp-mixed-20261223.json) on the M1 passed
with Android bad5b567 and web 3b86cd96. A disposable Android API 35
emulator requested the two roles. The desktop and browser presenters
advertised their generated tracks. The Android client received four
sounds with increasing audio energy. With 41 microphone packets omitted,
the selected camera count fell to zero by 5,119 ms and returned to two
by 14,301 ms. Minimum chart overlap was 95.8% on Android and 98.0% in
the browsers. The local microphone was muted at the test audio device.
This run did not move the claims during playback. Nine of 18 mixed
attempts have passed, with eight setup errors and one media failure.
The debug packages built and 801 protocol and 73 focused app tests passed.

[Attempt 19](evidence/forwarded-rtp-mixed-20261223.json) exercised live
handover on Android 9aa4a42b with web aec69217. Releasing the monitor
left microphone transmission running. After releasing the microphone
and draining packets, both other clients received seven camera packets
and zero microphone packets. Android still received 36 packets on each
of its four audio tracks. Claiming both roles again left local audio off
until the fixture explicitly reapplied the capture and playback choices.
Both other clients then received 55 microphone packets. The emulator
audio device remained muted throughout. This verifies packet routing
and local controls with a synthetic source. It cannot establish audibility
or human consent in the ordinary app. Minimum chart overlap was 95.4%
on Android and 97.7% on the browsers. Ten mixed attempts passed, eight
failed during setup and one failed during media.

### Capture state in the signed trial

Only the current approved trial can publish its room adverts. Android
projects the attached native senders onto independent track references.
A microphone withdrawal keeps a muted reference. A stopped camera,
screen or share sound loses its advert. Closing the generation clears
only the tracks it owns. Each update uses the existing room announcement
path, which is best effort. No new ordinary room mode is enabled.

[Attempt 20](evidence/forwarded-rtp-mixed-20261223.json) on Android
4fd0e292 and web 6bff71ff used the API 35 emulator and two presenters.
Android waited for all four remote audio adverts. Both listeners saw
its microphone go from live to muted and back to live. Each received
seven camera packets and zero mic packets in the muted period, then
56 mic packets after explicit restart. Omitting 44 incoming packets
made Android reduce its two camera subscriptions to one and then zero,
before restoring both. The two presentation charts reached at least
95.6% overlap on Android and 97.7% in the browsers. The emulator input
was muted and the device removed afterwards.

The debug app and test packages built. All 801 protocol tests and 74
focused application tests passed. Eleven mixed runs passed, eight failed
in setup and one failed during media. These runs do not establish physical
microphone capture, listening or GrapheneOS acceptance.

### Ending and restarting a presentation

[Attempts 21 to 25](evidence/forwarded-rtp-mixed-20261223.json) added
a desktop stop and restart with another presenter still sharing. In 21
both presentations stopped advancing under load. In 22 the diagnostic
snapshot lacked the returning audio counter. Attempt 23 failed to
obtain an emulator Wi-Fi route. In 24 the replacement chart overlapped
the pointer probe. We kept all four failures. The app now takes fresh
audio snapshots independently of the slower camera adjustment timer.
The fixture keeps text outside the pointer area.

Attempt 25 used Android 87513f7f, web 32832609 and a fresh API 35
emulator on the M4. Android cleared the withdrawn share in 64 ms and
the browser in 71 ms. The operator received no further picture or sound
packets from it in the 480 ms observation. The other share advanced by
nine frames. After an explicit restart, all four incoming audio signals
advanced. Android received 19 HD frames of the new chart, with 96.8%
overlap and 15 pointer positions. The second share advanced 22 frames.
Omitting 41 audio packets earlier in this call had reduced the receiver
from two cameras to one and then zero. Both returned one at a time.

All 801 protocol and 77 focused application tests passed. Across the 25
mixed attempts, 12 passed, nine failed in setup, two during media and
two in measurement. The disposable emulator was removed. This leaves
physical GrapheneOS playback and capture unverified.

### Relay-only trial with the stock ICE defaults

Attempt 26 on the M4 used b4859150 and e99c3cee with no build override
for the empty STUN list. Android gathered one relay candidate and no
other candidates. All three clients used local authenticated Spry.
Android cleared the stopped share in 71 ms and the browser in 67 ms.
The other share advanced ten frames. After the restart Android saw all
four audio markers, 19 HD frames of the replacement and 15 pointer
positions. With 40 omitted audio packets the camera count fell to one,
then zero, and returned to two in steps.

Across 26 attempts, 13 passed, nine failed in setup, two during media
and two in measurement. The protocol suite passed 801 tests and the
selected app suite passed 157. The API 35 emulator was removed. These
generated sources do not establish physical GrapheneOS acceptance.

### Room-approved guest login with a paired node

[Mixed attempts 27 to 29](evidence/forwarded-rtp-mixed-node-20261223.json)
use the same emulator script and disposable packaged presenters. Set
RTP_PAIRED_NODE=1, RTP_ANDROID_MIXED=1, RTP_WIFI_ONLY=1 and
RTP_DELAY_APPROVAL=1. In addition to the existing local dependencies,
set E2E_NODE_SPRY_BINARY to a paired spry-node executable (tested with
8ada8c2) and E2E_NODE_SHELTER_BINARY to a local wok-roomd executable.
Build the matching web library. The controller expects the paired
node check in web revision 33e912f5 or later. Run one test at a time.

The controller supplies the test invitation and the guest's grant ID.
The emulator signs its own requests for access and TURN credentials
using NodeClient and a test-only certificate for the node TLS front.
The event socket uses a local adapter to that front. Only the isolated
callProbe variant on an emulator maps the signed test TURN host to the
development machine. The operator receives separate TURN-only logins.

In 27 the session correctly rejected the missing meeting end. The probe
now passes the signed room deadline. Attempts 28 and 29 on M4 passed.
Android gathered two relay candidates and zero other candidates in
each run. The two reported gathering errors are retained. In 29 the
controller omitted 40 packets to the native listener. It reduced its
two cameras to one and then zero, and restored them in steps. A stopped
presentation cleared in 70 ms on Android and 65 ms on the browser.
The second presentation advanced ten frames while the first was off.
The replacement had 96.8% chart overlap and 15 pointer positions on
Android. Releasing the microphone produced no outbound microphone
packets while the camera and all four incoming sounds continued.

In 29 the controller withdrew the signed grant after the call retired.
Android verified removal and received HTTP 403 when it requested
another login using the previous grant. Live removal during Android
playback, a physical GrapheneOS call and an ordinary room remain open.
All three disposable emulators were torn down.

### Withdrawal with media still attached

Add RTP_LIVE_WITHDRAWAL=1 to the paired mixed test above using web
9e52f800 and Android f15661ed. In [attempt 30](evidence/forwarded-rtp-mixed-node-20261223.json)
the controller withdrew the Android grant while all three devices were
on the call. The operator continued trying to send all eight incoming
tracks. No sender, sink or local lease was deliberately detached for
the measurement.

After eight 100 ms ticks to drain traffic, the operator counted 312
packet forwarding attempts towards Android in 1,216 ms. None of the
eight Android incoming frame counters advanced. At the operator all
eight browser and desktop input counters advanced. Neither Android
input counter advanced. The local lease was still within its deadline.
Android then verified the signed removal and received HTTP 403 when
it tried to renew. This measures relay enforcement after the drain
period. It gives no precise cutoff time. The controller ended the
remaining test call explicitly. Replacing the group keys while those
two clients carry on speaking needs a separate test.

### Remaining in a call when another guest is removed

[Mixed attempts 31 to 39](evidence/forwarded-rtp-guest-recovery-20261223.json)
use the paired node setup above. Use Android d783675a and web 9bb221a4
or 282441a3, which differ only in documentation. Set RTP_NATIVE_REMAIN=1
and leave RTP_LIVE_WITHDRAWAL unset. The fourth session is a temporary
Chromium guest. Two presenters and one Android member keep their original
device joins. Android uses a disposable room with an in-memory commit of
one verified successor. The saved-room vault and app controls are outside
this exercise.

A verified newer room epoch invalidates the Android forwarded call even
when local storage has yet to accept the update. The previous owner must
retire and clear its two presentations. The successor requires the same
continuing joins, operator and call, a signed removal, new publications
and a current choice of permitted roles. It cannot extend the existing
approval. The Android member requests a new relay login. The keeper
authorises the smaller group and clients check their new selected routes
before starting media.

In 31 Android did not retire while the room update was pending. The
adapter now checks the signed epoch floor. Attempt 32 had no emulator
Wi-Fi route. In 33 and 34 the two cameras and four incoming sounds
advanced, but both Android shares stopped. Receiver packet deltas for
the screens were unavailable. The operator counted forwarding attempts
and the two browser views kept advancing.

The same joins can still advertise the previous presentations during
replacement. In 35 and 36 the Android exercise detected the old
references and waited for new ones. Both passed. From 37 the Android
and web playback code rejects retired references per device. In 37
Android refused to authenticate the replacement answer and kept the
new media off. The cause is unresolved. The same client code completed
38 and 39. Both saw the retired references and kept them out of playout.

| Attempt | Guest packet counts unchanged | Longest quiet between presenters | New routes confirmed | Minimum Android chart overlap across pages |
| --- | ---: | ---: | ---: | ---: |
| 38 | 1,119 ms | 1,629 ms | 1,650 ms | 95.8% |
| 39 | 1,121 ms | 2,179 ms | 2,192 ms | 95.8% |

In both repeats, the node refused the guest's queued renewal with HTTP
403 and all ten of its incoming counters stayed flat for twelve samples
after recovery. This observation does not locate the exact last packet.
The operator cleared 48 old directions. Both 720p charts advanced across
three page checks. During subsequent microphone loss the Android viewer
reduced two cameras to one, then zero, and brought them back one at a
time. Stopping and restarting one presentation left the other active.
The two measured quiet intervals would interrupt conversation. They
measure generated sound at the desktop and browser listeners. Physical
Android playout, independent networks and ordinary rooms remain open.

### Private relay access and late listener recovery

Android keeps the signed node record identifier and device key alongside
each issued TURN login in memory. An initial login or delayed renewal
for another room or device cannot be installed even if the private
relay URLs are identical. These identifiers stay out of the TURN server
list and the login's printable representation. The node still checks
the signed grant. A local check alone cannot withdraw a remote allocation.

[Attempts 40 to 43](evidence/forwarded-rtp-guest-recovery-20261223.json)
used the same four-to-three removal procedure. All continuing devices
still need the new audience and encrypted grants. The two presenters can
start on their own new verified routes while Android connects. The
operator must withhold all traffic in both directions for an unconfirmed
port. Android rechecks its local offer before signalling, pins the exact
text and refuses a changed offer or unverified answer. This does not
establish the cause of the answer refusal in attempt 37.

| Attempt | Presenter start | Longest presenter quiet | Android confirmed | First page |
| --- | ---: | ---: | ---: | --- |
| 40 | 2,360 ms | 2,339 ms | 4,192 ms | Both shares, deliberate 1,100 ms hold |
| 41 | 767 ms | 744 ms | 1,218 ms | Both shares |
| 42 | 965 ms | 947 ms | 1,724 ms | Second picture missing, last native route unconfirmed |
| 43 | 840 ms | 813 ms | 1,651 ms | Both shares after three refresh requests each |

In 40 the forwarder copied 72 and 71 microphone packets between presenters
while the native port awaited confirmation. It sent none to or from that
port. The initial wait for Android's survivor approval took 1,838 ms.
The presentation hold therefore cannot explain all of the quiet.

In 42 Android authenticated 39 frames on the second share but displayed
none. Its final network sample could not confirm the relay pair even
though the operator still reported relay pairs. Neither a direct route
nor the reason for the missing picture was established. Attempt 43
requires affirmative native route samples before and after each page.
Requests were made during the existing warm-up after sink attachment.
A successful repeat alone cannot establish why 42 failed.

From attempt 44, Android reports a coarse route status without raw addresses
or candidate identifiers. The listener can request a fresh picture on
either presentation while the first screen viewers are attached. It only
requests missing pictures and makes at most three requests during the
existing warm-up. The private fixture checks that the operator still
reports connected relay pairs. This feedback uses the test controller.

Attempt 44 stopped before installation because the disposable Android
image had no Wi-Fi route. With RTP_DROP_INITIAL_PICTURE=1, attempt 45
discarded the first 57 packets of the second presentation for Android.
Android requested only that share at 411 ms. By then the operator had
copied 50 packets for the other picture and 20 or 21 packets for each
of the four sounds. Both shares displayed 38 frames in the first
measurement window. Android confirmed its relay at the beginning and
end of all three pages. The lowest Android chart overlap was 96.0%.
Presenter quiet reached 1,080 ms. The guest renewal returned HTTP 403.

Attempt 46 lost its Wi-Fi route after the initial setup check. No call
started. The runner now requires three consecutive Wi-Fi samples before
installation and again before launch. It permits at most one restart of
the disposable radio before launch and none during the call.

Attempt 47 used web 3c827ca3 and Android 32d4e7ac, without deliberately
holding the second picture. The probe recorded no requests for either
picture and confirmed its relay at all six checkpoints. Both charts
displayed 38 frames in the first measurement window. The removed guest's
counters stayed flat for 1,123 ms. While the Android port was pending,
25 microphone packets travelled in each direction between presenters.
Presenter quiet reached 909 ms and Android was confirmed at 1,987 ms.
Neither this repeat nor the controlled drop in 45 explains the lost
route observation in 42. These tests remain on one host.

### Listener-selected camera pages

The signed Android trial uses the local publication order for camera
pages. It excludes the phone's own camera, keeps authorised shares
outside the camera budget and accepts a pin only from current remote
camera ids. A one-tile pinned view shows that camera alone. Pinning
keeps it first when sound pressure reduces the allowed page size.
The operator receives temporary camera ids and a sequence on the
approved connection. The layout and pin stay local.

[Mixed attempt 48](evidence/forwarded-rtp-guest-recovery-20261223.json)
failed the initial progress check before removal. The exact missing
stream was unknown. The probe now reports counters for that interval
and requests missing first pictures up to three times during the same
warm-up. Attempt 49 requested the second camera once. All five remote
pictures and all 12 signed streams progressed. After removal the
second camera stayed pinned. When one camera was allowed, the first
received zero packets on this listener while the pinned one advanced.
Both screens stayed at 1,280 pixels wide. Presenter quiet reached
781 ms. Attempt 50 timed out at initial relay confirmation before the
deliberate picture interruption. Attempt 51 was deferred for host load.

[Native attempts 16 and 17](evidence/forwarded-rtp-emulator-20261223.json)
used three Android peers on one M1 emulator. The process stopped before
opening the control connection in 16. In 17 all three confirmed relay
pairs and exercised five phases. Active pictures advanced by at least
31 decoded frames per interval. The hidden picture had zero signed or
decoded frames. The first microphone stopped and restarted while
the same screen kept moving. All 30 directions retired. This emulator
trial cannot establish microphone audibility, human readability,
device thermals or sustained GrapheneOS capacity.

[Mixed attempt 54](evidence/forwarded-rtp-guest-recovery-20261223.json)
observed ten accepted signalling logins when nine were expected by the
replacement grant exchange. The fixture stopped. The total cannot
identify the extra connection. Later trials count accepted sign-ins
separately for each of the four positions before and after removal.

In 55 the second camera had 40 authenticated frames and no decoded
picture. Both shares progressed. The listener now requests missing
first pictures for selected cameras alongside both approved shares.
The controller permits at most three requests during the existing
warm-up. In replacement feedback, indices 0 and 1 are the screens
and 2 and 3 are the selected cameras. Initial guest feedback uses
the three cameras followed by both screens.

Attempt 56 withheld the second camera and share until Android
requested them at 418 ms. Both other pictures and the four remote
sound paths advanced. All pictures subsequently decoded 38 frames
each. Attempt 57 introduced no loss. At 414 ms Android requested only
the second camera, which had received five packets. All four pictures
subsequently decoded 40 frames each. Both runs confirmed the Android
relay pair throughout the three measurement windows, retained only
the pinned camera at a budget of one and ended with 3, 3, 1 and 2
sign-ins at the four positions. Quiet between presenters during
withdrawal reached 728 ms in 56 and 1,832 ms in 57. Neither count
describes sound heard at a physical phone. The earlier extra login
and the variability in recovery remain unexplained.

### Checking Android sound and the relay together

In [mixed trial 58](evidence/forwarded-rtp-guest-recovery-20261223.json)
the keeper issued the next invitation while Android finished disposing
of the retired connection. The native client still needed the new
roster, fresh room access and TURN login, a signed response, a new
approval and verified relay pairs. All 48 old directions were retired.
The removed guest's queued renewal received HTTP 403. No packets
reached that guest in the 1,122 ms exclusion sample.

The controller saw the two presenters ready at 62 ms, Android at
1,215 ms and the keeper decision at 1,246 ms. The replacement
presenters started at 1,783 ms. Android confirmed at 2,132 ms. The
longest measured presenter silence was 1,757 ms. On the emulator's
own clock, checking access took 1,012 ms after confirming the roster.
Getting the TURN login took a further 6 ms. These clocks have different
origins. New timing fields separate the start of the access request,
a new TLS connection if needed, headers and response. They contain
no addresses, keys or credentials.

Attempt 59 stopped at the host load check. Attempts 60 and 61 on M1
stopped before withdrawal. Attempt 60 combined route confirmation
and audio checks. In 61 the first sample reported `NO_SELECTION`
and a second sample showed all five audio counters. At that revision
an expired stats request, an empty report and missing pair selection
looked the same. This cannot identify which occurred or establish
that speech stopped.

The updated Android check takes the route and audio counters from one
report. A missed one-second deadline returns `STATS_TIMEOUT`, an empty
report returns `EMPTY_REPORT` and a populated report with no selected
pair returns `NO_SELECTION`. Only `CONFIRMED` with the expected audio
tracks lets the trial continue. The check still requires authorisation
before and after the wait.

On 24 December attempt 62 used web 47c2f725 and Android b8060c37
with the same four roles on one M4. The first report confirmed
the selected relay pair and all five sound counters. After the guest
was removed, its queued renewal received HTTP 403. The original
connection still reported connected. Its ten inbound tracks received
no more packets over 1,123 ms. Both replacement screens measured
1,280 pixels wide and the generated charts reached at least 95.6%
overlap. All four remaining audio counters advanced in each of the
three measurement windows. Every route sample was confirmed.

The emulator took 11 ms from roster confirmation to fresh access
and a further 11 ms to get its TURN login. The controller observed
presenter readiness at 58 ms, native readiness at 260 ms, signed
approval at 292 ms and presenter restart at 680 ms. Android confirmed
at 1,155 ms. Quiet measured 648 and 664 ms between presenters.

Attempt 63 repeated the workload with the same binaries. Fresh
access took 43 ms and the TURN login another 10 ms. The controller
observed native readiness at 272 ms, approval at 306 ms, presenter
restart at 764 ms and Android confirmation at 1,505 ms. At 431 ms
into picture warm-up Android requested both missing camera pictures.
Both presentations were already advancing. All four pictures then
decoded at least 39 frames in the first measurement window. The
minimum chart overlap was again 95.6%. All four audio counters
advanced in every window. The guest remained connected, received
HTTP 403 on renewal and received no packets during 1,129 ms.

The presenters experienced 728 and 739 ms of quiet. These two runs
cannot establish why the earlier access check took a second, or why
the two M1 checks failed. They do not measure audible phone playout,
physical GrapheneOS performance or capacity across independent hosts.

### Mixed attempt 64 on 24 December

[Attempt 64](evidence/forwarded-rtp-guest-recovery-20261223.json)
used the same Android test APK and paired node as attempts 62 and 63.
The web clients now waited for a verified relay pair before reporting
answer completion. On one M4 the Android emulator was ready for approval
at 260 ms. The controller checked both presenter routes independently at
669 ms. Publishing restarted at 691 ms and the controller received
Android confirmation at 1,157 ms. The presenters experienced up to
669 ms of quiet. This falls within the previous two results.

The queued renewal received HTTP 403. All ten incoming guest counters
stayed flat for 1,122 ms while the transport still appeared connected.
All 48 previous directions retired. In each replacement window all four
audio counters advanced. Android requested camera pictures at 424 ms
during warm-up. All four pictures decoded at least 39 frames in the first
window. Both 1280 × 720 shares reached at least 95.7% chart overlap.
The emulator counters cannot establish physical phone playback.

### Android microphone feedback in a private room

The forwarded sender now follows the local microphone from its media
source to its outbound RTP and receiver report. It uses the timestamps
on individual statistics, ignores reports from a retired source and
leaves presentation sound out of the microphone decision. Sampling the
reception diagnostics alone makes no change. On changed audio feedback
the call owner passes fresh captures, gains and room claims to
`syncRoomMedia`. A local pause or tighter limit survives automatic
recovery. A paused camera keeps its local capture, loses permission to
sign frames and disappears from the room's active sources. Presentation
motion can slow to two frames per second with resolution prioritised.

Both standard and call probe builds passed 82 focused tests. The
standard packages were correctly rejected before emulator creation in
[attempt 65](evidence/forwarded-rtp-guest-recovery-20261223.json).
Use the separate call probe packages above and set RTP_NATIVE_UPLOAD=1
on the paired mixed run to exercise the following additional step.

[Attempt 66](evidence/forwarded-rtp-guest-recovery-20261223.json) used
Android 6df3746f and web 582a1993 on one M4. The keeper removed a fourth
guest. The queued renewal returned HTTP 403. All ten received packet
counters stayed flat for 1,121 ms while the guest remained connected.
Both presenters restarted by 747 ms and the controller received Android
confirmation at 1,723 ms. The longest measured presenter quiet was
728 ms. Both 1,280 × 720 shares reached at least 95.5% chart overlap.

After gallery recovery the lab operator omitted every fifth microphone
packet before native sender feedback. It dropped 51 out of 255. Android
observed this loss through normal RTCP reports and limited its camera at
1,024 ms. The camera paused at 2,051 ms. The lab ended loss at 5,100 ms.
Android tried the low setting at 16,285 ms, intermediate at 26,533 ms
and normal at 36,744 ms. Both viewers saw the camera advance at full
settings by 37,771 ms. All times start at the upload test.

Across 37 intervals the route remained confirmed and every interval
carried at least 50 signed microphone frames out, 40 microphone packets
into the operator and 50 signed frames on each incoming sound stream.
Both incoming slides advanced by at least 11 pictures per interval.
Across 12 complete pause intervals after draining, the camera signed
zero frames and the operator received zero camera packets. Later,
releasing the microphone claim stopped both outgoing microphone paths
while camera packets continued. Reclaiming alone sent no sound until a
fresh capture update. Both viewers then received 55 microphone packets.

The silent Android recorder measures transport. This does not measure
audible speech or a physical GrapheneOS device. The web and desktop
clients presented in this run. The native screen sender needs its own
test under upload pressure.

### Two native presenters under microphone loss

[Native publisher trials 1 and 2](evidence/forwarded-rtp-native-publishers-20261224.json)
used three separate peer factories and room sessions in one disposable
API 35 emulator on the M4. A local test keeper authorised the group.
All three native sessions verified a relay pair through local Spry.
Both runs hid and restored a single camera at one viewer, withdrew and
restored a microphone, then retired all three sessions on departure.
The first used the small moving patterns. The second added two
generated 1280 × 720 slides and a separate loss interval before departure.

To repeat the second run use Android 242f1e2a and web aac6db34 or later.
Use the isolated call probe builds and local relay binary from the
emulator instructions above. Run the native fixture with these flags.

```sh
RTP_WIFI_ONLY=1 RTP_ANDROID_MIXED=0 RTP_ANDROID_PRESENTER_UPLOAD=1 \
  python3 scripts/check-rtp-emulator.py /absolute/path/to/kithmoot
```

The operator omitted 51 of 255 microphone packets before receiver
accounting. The first presenter's camera paused after 2,062 ms. Over
twelve complete pause windows the operator saw no camera packets from
that presenter. Neither viewer accepted or decoded any frames from
that camera. Each viewer decoded two or three frames of the affected
slide per roughly one-second window, and ten of the other slide. All
four views showed at least six pointer positions by the end of the
injected loss. All six microphone paths advanced by at least 40 signed
frames per interval throughout the 38 intervals. No unbound presentation
sound was transmitted. The recovered camera reached both viewers at full
settings 33,994 ms after loss stopped. On departure the room watchers
retired all three sessions in 313 ms and the operator cleared 30 directions.

For each interval the last decoded HD text sample on each view matched
the original thresholded 600 × 24 mask. This narrow comparison checks
18-pixel generated monochrome text. Real capture, human readability,
intelligibility and independent physical devices remain untested here.

### Preparing a replacement relay during grant exchange

The isolated trial can start an empty peer after a signed replacement
decision on the approved private node. The old peer has retired.
Recording and playback are off and no media transceivers exist yet.
Negotiation requires all grants and rechecks room membership, lifetime,
the approved relay login and the empty peer. An unclaimed preparation
expires after ten seconds. This is optional and off by default.

Use `RTP_PREPARE_RELAY=1` with the continuing Android and native upload
trial to exercise this on all three continuing endpoints. Both packaged
Electron and Chromium are presenters. The fourth guest is removed.
[Attempt 67](evidence/forwarded-rtp-guest-recovery-20261223.json) used
Android 0ec5b22b and web 29c429d1 with one disposable emulator on the M4.
The admission decision took 815 ms. The Android preparation overlapped
101 ms of grant exchange. The first gathering completion included a
relay candidate. The presenter streams restarted after 1,167 ms and
the longest quiet was 1,133 ms. Android confirmed its replacement at
1,634 ms. No packet travelled through the pending Android port. The
removed guest received HTTP 403 on renewal and all ten counters stayed
flat over 1,129 ms while connected.

The subsequent publisher test omitted 62 of 310 microphone packets.
The Android camera paused after 3,073 ms. It transmitted no packets in
thirteen complete pause intervals after draining. All four incoming
sound streams and both slides advanced in every interval. Both viewers
received the recovered camera by 41,074 ms from the start of loss.
These are generated sources and the emulator recorder is silent.

Attempt 68 ended before the probe launched. The disposable emulator
could not establish a stable Wi-Fi route on either try.
Attempt 69 used the same native binaries, web 692e91d1 and no early
preparation. The controller had a decision at 213 ms, the presenters
restarted at 598 ms and the longest quiet was 579 ms. Android confirmed
the new route at 1,485 ms. The guest stayed connected with no new
packets for 1,124 ms and received HTTP 403 on renewal. Each incoming
sound stream and both slides advanced across all 39 intervals of the
later publisher test. Neither attempt establishes a speed advantage.
The Android room access step alone took 564 ms in attempt 67 and 7 ms
in attempt 69, before relay preparation could begin. These samples
do not establish physical GrapheneOS capacity or audible continuity.

Attempt 70 repeated early preparation on Android 0ec5b22b with web
db00cbbe. The keeper processed its own sealed invitation and decision
locally. Other devices received their encrypted messages over the node.
The presenters restarted at 665 ms, with up to 643 ms of measured
quiet. Android overlapped 51 ms of grant exchange and confirmed the
relay at 1,098 ms. The removed guest could not renew and its counters
were flat for 1,125 ms. On all three measured pages Android decoded
both generated 1280-pixel-wide slides with at least 95.9% chart overlap.
The test used picture requests during recovery. It later omitted 51 of
257 outgoing microphone packets and the camera paused after 2,052 ms.
Both viewers saw fresh camera pictures at full settings by 39,664 ms
from the start of loss. No personal device was involved.

### Private node with native TURN/TCP

[Attempts 73 and 74](evidence/forwarded-rtp-private-tcp-20261224.json)
used Android d2a18f01 and web 8c133b2f on one Mac. Follow the paired
mixed trial with continuing Android, relay preparation and upload
feedback. Set `RTP_NATIVE_TCP=1` and `RTP_FORWARDER_GRANT=1` as well.
The keeper reserves a TURN-only forwarder with no room read or write
permission. Standalone STUN must be declined. The debug emulator maps
only the test node's specific signed TCP route to the host. The normal
app does not use that mapping. No public service is needed.

The optional lease selection can only narrow a verified room record
and a complete current login. Renewal cannot silently switch to another
route. Withdrawal ends the lease, including cached allocations. Existing
calls without a selection retain the ordered fallback routes. The native
probe checks the local relay protocol on a succeeded relay pair before
allowing media and again after replacing the group. The controller also
checks that both stream and UDP byte counters rise on every page.

Attempt 73 had no stable Wi-Fi route before launch. In 74 the selected
protocol was TCP in both generations. The fourth guest remained connected
with no incoming packets for 1,174 ms. Its queued renewal returned 403.
The two presenters had up to 1,003 ms of quiet. The replacement group
was confirmed at 1,762 ms. Each of the three pages showed both generated
720p screens with at least 95.8% chart overlap and 28 pointer positions
on Android. The hidden camera received no frames on the middle page.

During a separate upload test the forwarder omitted 53 of 265 microphone
packets. The Android camera paused after 2,143 ms and sent zero packets in
13 complete pause intervals after draining. Across 37 intervals every
incoming audio track advanced by at least 50 frames and each slide by
at least 11 pictures per interval. Both viewers saw the recovered camera
by 38,157 ms from the start of loss. Android subsequently lost permission
and its renewal also returned 403. Both disposable API 35 emulators were
removed. This is generated media with a silent native recorder. Physical
GrapheneOS, human speech and ordinary product rooms remain unqualified.

### Microphone packet duration on a forwarded call

An authenticated answer may request 40 or 60 ms microphone packets in
the matching audio section. Native codec statistics can omit this
media-level attribute. In the forwarded path, the uploader now uses
the local microphone section as a fallback when the codec gives no
duration. At 40 ms, a healthy microphone sends about 25 packets per
second. At 60 ms it sends about 17. Expecting 50 would incorrectly
pause the camera and reduce the presentation frame rate.

The default remains 20 ms. The approved layout binds the duration to
the sending microphone. Share sound, other senders, an offer alone,
duplicate durations and a minimum duration cannot set it. A relay
restart must preserve the media attributes used by this check.
Discontinuous transmission still suppresses the packet-rate test.
Slow sending and fresh reports of loss still protect speech.

The layout, restart and upload tests use synthetic descriptions and
counters. The longer durations have no physical GrapheneOS or
conversational speech result. The earlier emulator measurements did
not exercise this change.

### Independent room update timing

[Attempt 75](evidence/forwarded-rtp-presence-20261224.json) repeated
the private TCP removal and upload test on the M1 with one disposable
API 35 emulator, a packaged Electron presenter and Chromium. Set
`RTP_LOCAL_PRESENCE=1` as well. Each test client advances its first
periodic presence message by an independently chosen zero to eight
seconds. Android confirms the configured window during the handshake.
This leaves the initial join, subsequent 20-second interval, credential
checks and lapse times unchanged. Ordinary rooms keep zero advance.
The JVM tests check exact deadlines, invalid advances and cancellation.

The fourth guest's queued renewal returned 403. Its incoming counters
stayed flat for 1,153 ms. Android verified TCP on the private relay
before and after removal. Presenter silence reached 1,160 ms and the
replacement group was confirmed at 2,163 ms. All three pages displayed
both 720p charts on Android with at least 95.7% overlap and 31 pointer
positions. The hidden camera had zero decoded frames on the middle
page. A later upload test omitted 51 of 259 microphone packets. The
camera paused at 2,076 ms and the test observed recovery at 38,591 ms.
Each measured interval still had at least 45 frames on each incoming
sound stream and 11 pictures per presentation.

Both debug probe packages built and 97 focused JVM tests passed.
The emulator was removed. This is a compatibility check using generated
media. It does not measure 32 devices, real speech or physical GrapheneOS.

### Forwarder withdrawal and independent guest access

[Attempt 76](evidence/forwarded-rtp-withdrawal-20261224.json)
used the same probe packages and options as attempt 75, adding
`RTP_EARLY_WITHDRAWAL=1`. After the node confirmed guest removal
at 113 ms, the controller ordered the forwarding service to stop
the old group alongside delivery of the signed membership change.
All 48 directions were cleared by 171 ms. The web clients retired
the previous group by 182 ms. A delayed withdrawal of that group
was rejected once the replacement connected. The guest's renewal
returned 403 and its counters remained unchanged for 1,163 ms.

Android on the disposable API 35 emulator confirmed private TURN/TCP
before and after removal. The longest monitored presenter gap was
1,379 ms and the controller confirmed replacement at 2,518 ms.
All three Android pages displayed both 720p charts with at least
95.7% overlap and 30 pointer positions. The hidden camera decoded
zero frames on page two. During a separate upload check 62 of
311 microphone packets were omitted. The camera paused at 3,086 ms
and recovery was observed at 40,442 ms. Each interval retained at
least 48 incoming frames on each sound stream and 11 pictures per
presentation. The emulator was removed. This single mixed run uses
generated media and does not measure physical handset capacity.

The separate opt-in `NodeRealBackendTest` runs on the JVM. Against
one local supervisor, Spry and Shelter, the same guest asked the
same keeper for a second room. Both approvals used the same private
TURN addresses and distinct room device keys. The second login's
access deadline matched the timed room's end. Removal and rekeying
in the first room caused its pending access to return 403 on TURN
renewal. The timed room retained its local grant and renewed after
removal and again after the first room's signed purge receipt.
Closing it separately produced a second receipt and left zero rooms
and devices. The test covers admission, signalling and credentials.
It does not allocate WebRTC media in the two rooms.

A separate `NodeDeviceAccessTest` uses a controlled clock with both
grants in the same guest store. A failed poll one second before
the signed meeting end kept only the remaining second of access.
At the deadline Android blocked use locally, required no further
poll and cleared just that meeting. The ongoing room continued
to refresh. All 90 focused JVM checks ran without skips.

Run the web workspace's compiled `test/kithmoot-node-native-fixture`
with local Spry and Shelter binaries and an absolute path inside a
private temporary directory. Set `E2E_NODE_NATIVE_CONFIG` to that path
for `:app:testDebugUnitTest --tests dev.forgesworn.kithmoot.node.NodeRealBackendTest --rerun`.
Check that the test ran with zero skips. Stop the fixture afterwards
and verify it removed its single-use pairing file.

### Confirmed Android grant delivery

[Mixed attempt 77 and three native sessions](evidence/forwarded-rtp-grant-delivery-20261224.json)
used Android cce65803 and the web fixture at 50eb0d09. The Android room
session sends one sealed event to each other approved device. It
checks the node, room, transport generation and live approval before
sending. At 32 members each device has at most three sends in flight.
The per-event deadline is four seconds and the whole batch has
twelve seconds. A refusal, cancellation or failed room check stops
queued work. A busy room lock can also cause a refusal. The caller
needs a receipt for every outgoing event and must separately accept
the expected incoming grants before making an offer. A relay receipt
alone cannot prove another participant received a grant.

Both debug packages built. All 112 focused JVM cases ran, including
a batch with 31 synthetic recipients and checks for cancellation,
refusal and a final outstanding receipt. These checks establish the
sending behaviour. The ordinary room guard remains in place.

For the mixed run use the attempt 76 options with
`RTP_PUBLISH_ON_APPROVAL=1` and `RTP_EARLY_WITHDRAWAL=1`. The keeper
withdrew the fourth participant. The previous 48 forwarding directions
cleared within 150 ms. Renewal returned HTTP 403. The guest transport
still reported connected, but none of its ten incoming counters
advanced in the 1,134 ms observation. Android verified private
TURN/TCP on both sides of the change. The two other presenters
started at 1,609 ms. No microphone packets moved to or from Android
during the pending interval. The longest measured presenter silence
was 1,413 ms. Android confirmed the replacement at 2,629 ms and all
checks completed at 2,634 ms.

Both generated 1280 by 720 charts advanced on all three pages with
at least 96.1% overlap and 29 pointer positions. Omitting 51 of 259
microphone packets on the upload caused the camera to pause at
2,066 ms. The receiver observed at least 50 sound frames per stream
and 11 frames per presentation per interval. Recovery was confirmed
37,901 ms from the start of the fault.

For the second run set `RTP_ANDROID_MIXED=0 RTP_WIFI_ONLY=1 RTP_ANDROID_PRESENTER_UPLOAD=1`
with `scripts/check-rtp-emulator.py` and the web checkout. Three
native sessions shared one disposable API 35 emulator. They used
local Spry TURN and fixture signalling. All three verified relay
pairs. The five phases covered camera hiding and restoration,
microphone mute and unmute. Two native presenters sent charts.
Omitting 62 of 310 packets on one presenter's microphone upload
paused that camera at 3,124 ms. Across 12 settled pause intervals
the camera had zero input, copies, accepted frames and decoded
frames. Both charts continued at both viewers in all 38 intervals.
After loss stopped at 6,201 ms, full camera recovery took another
33,016 ms. All 30 forwarding directions cleared at retirement.

Both emulator runs used generated media and disposed of the AVD.
Neither establishes physical GrapheneOS capacity, independent
network performance or human readability.
