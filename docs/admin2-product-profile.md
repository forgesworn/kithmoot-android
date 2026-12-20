# Android private-group product candidate

This is an explicit, default-off candidate selection. It does not publish a native asset, build or sign an APK, install it, enroll accounts, pair nodes, or create groups. Qualification and owner approval remain separate.

Select both properties explicitly. The first command keeps Nostr available
to ordinary rooms on a fresh installation. The second starts a fresh
installation with ordinary account networking paused.

```sh
./gradlew -Pkithmoot.invitationProfile=admin2 -Pkithmoot.accountNetworkDefault=nostr :app:testReleaseUnitTest
./gradlew -Pkithmoot.invitationProfile=admin2 -Pkithmoot.accountNetworkDefault=private-invitations :app:testReleaseUnitTest
```

`kithmoot.invitationProfile` accepts only `disabled` (default) or `admin2`.
Prepare the [pinned Admin2 bundle](vmls-ffi-android.md#private-groups-candidate)
before testing the selected profile. The product selection rejects both
`kithmoot.experimentalInvitationMls=true` and `kithmoot.adminInvitationBundle=true`.
Its two experimental BuildConfig fields stay false. Admin2 lab and trial
builds require `private-invitations`. All development bundles, observers
and separate testers remain excluded from release tasks.

An existing saved network choice takes precedence. The private groups
switch starts off even if this device used the older preview. In Settings
→ Relays, turn on **Private groups (MLS)**. Enrol the vault at the owner's
restore witness and provision the account's rendezvous child through the
existing account flow. Pair the owner's Bothy home over Link.

**New private group** in the rooms list and the private invitation screen
both select Admin2. The private group runtime declines public invitation
links, public keeper requests and public inbox checks in either account
network. Older preview links are not served in this profile. Keepers can
still retire one. Private keeper delivery requires an authorised Bothy
route. Ordinary rooms remain separate, and switching on private groups
changes neither the account network nor an existing room's format.

**Private invitations** is a manual authenticated private ceremony. Pairing does not grant storage rights. The group and each member must use the same paired home. An independently authorized node keeper handles minimal package registration and returns its exact node-signed receipt. A designated exact device leaf controls group invitations, Add/Remove and admin roles; node keeper authority is separate. Consent retains the exact profile, policy, intended identities, device, credential, installation, admin-set commitment and deadline. This is not an automatic invitation UX.

Trusted local restart uses the existing sealed snapshot, generation and witness checks and the Admin2-specific native opener. Lost or untrusted state requires a fresh invitation and rejoin; no migration or fallback is implemented. Historical Invitation1 snapshots are refused in the selected product. A default build refuses both invitation profiles at restore and at public invitation operation boundaries; historical FullVmls1 remains separate.

The normal preparer verifies the archive SHA-256 and source commit. At every Android build boundary, `--verify-prepared` pins both manifest bytes to that reviewed ZIP, checks the exact file set, and validates each native library and generated binding against those immutable manifest hashes. Rewriting a generated payload and its manifest together cannot satisfy this check.

Deferred qualification commands (run after concurrent Gradle qualification is finished):

```sh
python3 scripts/check-invitation-build-profile.py
python3 scripts/check-vmls-prepared.py --admin2 "$ADMIN2_ARCHIVE"
./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease
./gradlew -Pkithmoot.invitationProfile=admin2 -Pkithmoot.accountNetworkDefault=private-invitations :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease :app:assembleRelease
```

The build-property matrix runs the real Gradle BuildConfig generation tasks, reads their generated Java values, and checks specific refusal reasons and development release refusal without building an APK. Runtime tests exercise shared pairing cancellation, keeper request decoding/registration routing and legacy refusal. Restore tests use the same authorized snapshot dispatcher as the native opener. These checks do not establish physical-device acceptance, stack deployment, or independent review.

## Comparing safety words in the Android candidate

Use two test devices with **Private groups (MLS)** on, current signers
and the same paired home. Keep both invitation screens open. Exchange
codes in person or through an authenticated private channel. Never send
them to a room. A successful scan alone cannot identify a person.

1. On the joining device open **Private invitations** and choose **Make
   join code** for the paired home. Show the code to the inviter or
   share the whole line privately. The device keeps a random value in
   memory and puts a commitment to it in the code.
2. The designated admin scans or pastes the join code. Check the account,
   device, rendezvous key and home with the intended person. Choose
   **Issue private invitation** and transfer the invitation by QR or text.
3. The joining device selects the inviter's persona from an independent
   trusted source. Review the signed context, accept and choose **Export
   original response / retry**. Share the private reply by QR or text.
   It includes the reveal. The inviter imports the reply with the
   original invitation still selected.
4. Each person reads their own three words aloud, types the words heard
   from the other person and chooses **Check and confirm**. The transfer
   fields stay read-only during comparison. If the words disagree, stop
   the exchange. Rejection ends that attempt. Start again with a new code.
5. The inviter may now request registration from an authorised keeper
   and authorise Add with the exact receipt. The joining device must
   confirm its own words before fetching a Welcome. Test that neither
   side can skip confirmation by restarting or switching accounts.

The encrypted room record retains hashes, direction, expiry and decision.
The words and reveal stay out of this record. A retry needs the original
reply and the same reveal. If the screen closes and loses the reveal,
start a new exchange. Expiry continues while waiting. Older pending joins
without a decision remain on hold.

This candidate accepts a single PG1 join code and a combined private
reply. The earlier five-line code and a bare sealed response are
incompatible. The JVM comparison covers transfer data and rendered
symbols. Real cameras, signers and native admission need device tests.

### Source and test data

The Kotlin port and dictionary come from spoken-token revision
`9695df97297cae017f553ab75d2946fae174aef8` under `ports/kotlin/src/main`.
The only Kotlin source addition is the file-level opt-in for Kotlin 2.0.21
and its comment. Both notices are in `app/src/main/assets/spoken-token`.
Check that the final APK also contains `dev/forgesworn/spoken/en-v1.txt`.
The test resource is the public KithMoot web fixture
`vectors/private-group-safety-words.json` at `798438da`.
`InvitationWordsTest` compares the two fixtures plus 128 generated inputs
against the digest of the ordered web results. A change of port, dictionary,
transcript or word order requires recomputing the comparison on both clients.
