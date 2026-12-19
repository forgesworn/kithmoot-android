# Local VMLS message history on Android

The Admin2 candidate keeps recent private group messages on this phone
in both debug and release variants. The runtime checks the opened engine
session's profile. The standard build and older VMLS rooms keep messages
in memory. The private groups switch starts off independently of the old
preview setting. Switching off leaves the saved messages in place.

## What remains on this phone

Each account and room session has its own encrypted file in
`noBackupFilesDir`. The Android Keystore key and authenticated context
are unique to that file. The app excludes this data from cloud backup
and device transfer. Pairing another phone gives it no transcript.

The window covers up to 512 sent and received messages and 1 MiB of
UTF-8 message bodies. The oldest whole messages go first. The stored
fields are direction, sender identity, local timestamp and text. A
locally staged send can still be waiting for confirmation. History
doesn't prove delivery or supply membership or engine state.

- Signing out clears the view. The file remains available to that account
  after it returns to the same session on the same phone. The runtime
  checks the vault and reopens the engine session before displaying
  saved messages.
- When the room is forgotten, the runtime deletes its file and key
  before removing the room entry. A failed deletion leaves the room
  pending so another round can retry it. The existing rules for leaving,
  closing and forgetting rooms still apply.
- An unreadable file is left intact. A warning tells the user that
  local history may be incomplete. A failed write keeps the current
  display window in memory. A later append can save that window.
- A process failure between an engine operation and writing the cache
  can lose recent display entries. The cache has no independent witness
  against rollback. Recovery of a lost phone's transcript is outside
  this policy.

## Candidate checks

Prepare the [Admin2 bundle](vmls-ffi-android.md#private-groups-candidate)
and the other pinned dependencies from the project instructions. For the
build without the metadata observer, run the following.

```sh
./gradlew --max-workers=1 \
  -Pkithmoot.invitationProfile=admin2 \
  -Pkithmoot.accountNetworkDefault=private-invitations \
  :app:testDebugUnitTest --tests 'dev.forgesworn.kithmoot.mls.*' \
  :app:assembleDebug :app:assembleDebugAndroidTest
```

On a disposable API 35 emulator, install the matching app and test
APKs and run `VmlsRoomHistoryDeviceTest` and `EncryptedRoomStorageTest`.
The 14 December candidate passed all 224 MLS JVM tests and all eight
selected emulator tests. Coverage includes count and byte limits, a
failed write, corrupt input, separate accounts, sign-out, a failed
deletion and successful retry, and file and key removal.

For the mixed-client check the Vennel lab enables the metadata observer.
The same two synthetic accounts exchanged messages in ordinary and
private rooms. After Android restarted, both earlier remote messages
were visible. A second run with the same APKs checked earlier message
visibility and new delivery in both rooms after restart. Both passed.
This qualifies the debug candidate on an emulator.
Physical GrapheneOS use, signer acceptance, release artefact checks
and independent review remain open.
