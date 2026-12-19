# The VMLS engine bundle (vmls-ffi)

KithMoot ships vennel's VMLS/1 engine and its restore-witness coordinator
(`vmls-ffi`, P3-03b) the same way as the ForgeSworn Link bridge
(`docs/link-android-bridge.md`). The bundle is:
- a stripped `libvmls_ffi.so` for arm64-v8a and x86_64;
- the UniFFI Kotlin binding;
- a manifest naming the vennel source commit and every file's SHA-256.

vennel's `VMLS Android bundle` workflow builds it. vennel is private, so a
reviewed build is republished, byte for byte, as a prerelease of this
repository.

**Every build carries it.** The engine shipped after vennel's D1 review (an
automated model review; see vennel `docs/gate/2026-10-07-d1-review.md`).
The `main` source set compiles the binding and packages `libvmls_ffi.so`,
and debug and release builds both require the bundle. Release is arm64
only, as for Link. CI fails if the release APK lacks
`lib/arm64-v8a/libvmls_ffi.so` or carries any x86_64 library, and the
production release script fetches the standard bundle.

## Standard profile

```sh
scripts/fetch-vmls-ffi.sh build/vmls-ffi-android.zip
scripts/prepare-vmls-ffi.py build/vmls-ffi-android.zip
```

`prepare-vmls-ffi.py` checks four things before unpacking into
`app/build/vmls-ffi`:
- the archive's SHA-256;
- the manifest's source commit and minimum SDK;
- the exact file set;
- every file's hash.

The download URL is only a transport. `preBuild` refuses to run until the
bundle is prepared. Nothing generated is committed.

To move to a new engine build, review the vennel change, publish its CI
bundle, and update the tag in `fetch-vmls-ffi.sh` and the archive hash and
commit in `prepare-vmls-ffi.py`, in one commit.

## Standard VMLS 0.1.2 hand-off

The current pin is Vennel `feea45fc4ca172b05ea671579df51e936c5804b6`, the
merged VMLS 0.1.2 revision on `main`, built with Rust 1.94.1 and min SDK 26.
The archive SHA-256 is
`0de096b79e7ef3a7d98c97dac74ea0582d5b1856d8bdb8d646d911b82aceaa26`.
The protocol fixture is byte-identical to standalone `1c0adec` and has exactly
43 cases, including six valid framed cases and five unframed cases.

Capability opening and introduction completion pass the current `VmlsPlatform`.
Invitation inspection passes the vault's current revoked credential ids. The
existing `EngineSessions` constructor still uses the empty-revocation-list
constructor, and no production caller writes `revokeCredential`, so both the
inspection list and native capability revocation enforcement lack production
coverage. Emulator evidence is not physical GrapheneOS acceptance. The
`vmls-ffi-android-feea45f` prerelease is published from hosted CI and required
for hosted CI; local qualification uses the verified archive directly.

## Private groups candidate

The standard build selects `disabled` and JNA 5.14.0. Its VMLS rooms and
restore witness switch cannot select another engine. A private groups
candidate needs an explicit Admin2 build. Within that build the device
switch is under Settings → Relays → Private groups (MLS). It starts off
even on an installation that enabled the old preview. Turning it off keeps
membership and [encrypted local messages](vmls-local-history.md) on the
device. Neither setting converts existing rooms.

Use the inner `vmls-ffi-android.zip` from Vennel Android bundle run
`50285251683`, source `8b247ec0e03f66b154f98104cfd2f61b3bb1a83d`,
SHA-256 `078c9592031afed7980140cb7d998abc1882a8ffcc481c30f5dbbceb69927435`.
Set `ADMIN2_ARCHIVE` to that file. The standard fetch script only obtains
the standard engine. Prepare the other pinned native dependencies as usual.

```sh
python3 -B scripts/prepare-vmls-ffi.py --admin2 "$ADMIN2_ARCHIVE"
python3 -B scripts/check-vmls-prepared.py --admin2 "$ADMIN2_ARCHIVE"
./gradlew --max-workers=1 \
  -Pkithmoot.invitationProfile=admin2 \
  -Pkithmoot.accountNetworkDefault=private-invitations \
  :app:verifyVmlsFfiPrepared :app:testReleaseUnitTest --tests 'dev.forgesworn.kithmoot.mls.*'
```

Both debug and release variants of this selection use the Kotlin and
native files in `app/build/vmls-admin2-ffi` and JNA 5.19.1. A missing
or mismatched bundle stops the build. Profile matrix checks need the
standard and Admin2 archives prepared separately, plus the development
bundle for its own test. The trial, lab and separate tester paths remain
debug-only. Keep them out of release builds.

The [account network default](admin2-product-profile.md) must be explicit
for Admin2. Use `nostr` to keep ordinary account networking available on
a fresh installation or `private-invitations` to start with it paused.
Saved network choices take precedence. An upgrade still needs a higher version
code, release approval, signing and checks on the actual installed package.
