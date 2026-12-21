# ForgeSworn Link Android bridge

KithMoot consumes ForgeSworn Link as a reviewed binary hand-off. It does not
rebuild Link, copy JNI libraries into the repository, or accept an unpinned
release name.

The current hand-off is Link commit `9076195e7a6e3173a58efd8c76b05705bccfdeb7`,
published as the permanent prerelease `android-ffi-9076195`, with archive SHA-256
`277e9e9ff10a52bfa40e16be77488d1478d4c0d575bacadc6434b1920fa6d738`.
Its manifest pins the two shipped ABIs and the generated UniFFI Kotlin binding
individually.

This hand-off enables bounded, paired Blossom requests (forgesworn-link #72).
Android keeps the existing paired-only configuration with direct paths disabled.
The previous `android-ffi-eaec394` hand-off added the pinned-peer `/drops`
path beside `/events` and static
HTTP timeout phase labels (forgesworn-link #71). It also includes current
main’s closed-session replacement fix. The app remains responsible for
original-room consent and subscription routing; the SDK does not merge these
endpoints or prove product delivery. The prior `android-ffi-4cdc7de` hand-off
moved rustls to 0.23.45 for RUSTSEC-2026-0285 (forgesworn-link #66).
The earlier hand-off, `android-ffi-2cdf5a9`, gave a
filled VMLS slot's status answer the fetch page's 2 MiB bound
(forgesworn-link #64), so a commit in the 1 MiB bucket can be read back
(P3-03b-3a). Before that, `android-ffi-e3f80d4` added Link's VMLS
route table (P3-04) and the witness refusal flag: a Link HTTP response's
`witnessRefused` is true only for a 403 on a Bothy restore-witness route
carrying `vmls-witness: refused`, and the app carries it as
`LinkJsonResponse.witnessRefused`. Cadence requests keep their existing rules.

To prepare any local or hosted build, download and verify the source-pinned
public release asset:

```sh
scripts/fetch-link-bridge.sh build/link-ffi-android.zip
scripts/prepare-link-bridge.py build/link-ffi-android.zip
```

The fetch script retains the previous archive after a failed download. The
preparation script rejects a changed archive, source commit, file list, ABI,
minimum SDK, file size or file digest before replacing the generated directory.
Every app build also refuses to start unless the verified bridge files are
present, so CI cannot certify an APK that silently lacks paired Link transport.

The generated directory is an input to Android packaging: Kotlin sources come
from `kotlin/`, while `jniLibs/` contributes exactly `arm64-v8a` and `x86_64`.
The relay and cadence transports both depend on this preparation step before
they load `dev.forgesworn.link.ffi`.

## Device access for a private relay

The pinned package above lacks the new UniFFI constructor. Saving a grant
requires a reviewed package exposing
`LinkEngine.startAdmitted(config, approvedRelay, grant)`. Verify both ABI
libraries and the Kotlin binding before updating the archive and checksums.

In a compatible build, open **Settings → Relays → Private groups → Private
Link relay**. Use the operator’s WSS address and an individual device grant.
The phone seals both in a dedicated Android Keystore-backed store. The route
and witness engines use the same device setting. Existing connections need
an app restart. Other homes may become unreachable.

With a saved grant, an unreadable record, missing constructor or rejected
connection must stop that attempt. Restoring ordinary relay selection
requires explicitly removing the grant. Revoke the old grant at the relay
as well. Check the mailbox and restore witness on a disposable deployment
before enrolling a personal device.
