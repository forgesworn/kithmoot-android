# Android notifications, 16 September 2026
## When the phone changes network

The background listener reconnects saved rooms when Android reports that its
new default network is usable, or that the app can use the current network
again. A phone that moves from Wi-Fi to mobile data while locked can then
collect messages retained during the handover. Rooms sharing relays reconnect
their shared pool once. Existing room filters, relay choices, refusal holds
and private lock-screen previews still apply. The private invitation inbox
also resumes its existing subscription.

On a disposable API 35 AOSP emulator without Google Play,
`LockedRoomHandoverTest` stores a signed message on a local relay, turns off
Wi-Fi while the screen is locked and waits for validated mobile data. The
previous build missed the alert for the entire 20-second check. With the fix
the alert arrives before unlock, its public text reads “New message”, and a
replay leaves the unread count unchanged.

A message must reach a relay that retains it until the phone can reconnect.
While Android blocks the app's network access, a room cannot deliver over
that connection. Timely delivery during prolonged idle and battery use still
need a physical GrapheneOS check.

## Through a rekey, 5 October 2026

The background service read a room only under the epoch the journal held, and nothing outside an open room followed a rekey (kind 1462). So the first rekey of a room nobody had opened silenced it: no message notifications, no call rings, until somebody opened the room. Weekly scheduled rekeys (KithMoot phase 2a) would have made that every room nobody opens in a week.

- **Followed in the background.** Each watched room, ringing or receiving, also subscribes to its authority's rekeys. The service opens this device's own copy with the saved device key (Android holds no seal keys), commits the new epoch to the epoch journal as an open room does, and rebuilds the room's subscriptions under it. The epoch just left is still read for thirty days, so a message that lands late on it is not lost (`service/BackgroundRekey.kt`).
- **Only what an open room would follow by itself.** A rekey that gives this device no copy is left as it was: a removed device finds none and the service stays at the epoch it holds until the room is opened and says so, as before. Likewise a close, a gap the authority would have to fill, a room open in the app, and a quiet room or one with a Bothy lease, whose old schedule only the open room can retire.
- **No race with an open room.** The commit is one step under the journal's lock and does nothing unless the journal is exactly one epoch short; an open room committing the same rekey afterwards finds it done.

Not checked on a phone: a ring and a notification arriving for a room after a rekey with KithMoot closed throughout.

## Messages as they are sent, 1 October 2026

Message notifications now work like a phone's own messages:

- **On by default, previews included.** Message notifications, previews and "Receive messages when KithMoot is closed" all default to on. Settings already saved on a device keep their saved value, so a phone where previews were left off still needs that one switch turned on. The lock screen still sees only "New message" unless Android is set to show private content.
- **From the background service.** A saved room watched while KithMoot is closed now shows each new message as it arrives. The service already decrypted and verified the message to count it, so a notification is now posted from that same message. Only messages the inbox counts (someone else's, new, not an edit, reaction, retraction or invitation) notify. The text goes into Android's notification when previews are on, is otherwise held in the service's memory, and is never written to storage: `BackgroundInbox` still stores none.
- **One notification per room**, in Android's conversation style: the latest six messages with their senders. A two-person conversation is titled by its sender, any other room by its name. Each room's notification is tagged with its id and its tap intent carries the id in its data, so rooms neither replace each other nor share a tap target. Opening a room clears its notification.
- **Heads-up.** Messages use a new channel, `chat_messages_v2`, at high importance, because a channel's importance cannot be raised after creation. The old `chat_zen_v1` channel is deleted, with any sound or importance a person had set on it.
- **Asked for once.** On Android 13 and later the notification permission is asked for the first time a room opens, with an explanation first, then the battery-optimisation exemption. Without the exemption Android suspends the background connection soon after the screen goes off.
- **Tapping goes to the conversation.** It opens the room on its Chat tab at the latest message. If a different room is open it is left first. If that room is on a call, the notified room opens beside the call instead.

- **Reply from the notification.** A room's notification has a Reply action, as Signal's does: type, send, and KithMoot never opens. It is Android's inline reply (`RemoteInput`, marked as a reply action, no screen of its own) and needs the phone unlocked, because a locked phone shows only "New message" and must not be able to speak in a room. Its PendingIntent is mutable, as inline reply requires, names `NoticeReplyReceiver` explicitly (not exported), and carries the room in its data, so rooms never share one.
  - **Offered only where a reply can be sent with nobody to ask** (`canReplyFromNotice` in `notifications/NoticeReply.kt`). A reply is a chat event signed by this device under an existing device credential and encrypted to the room's current epoch. A room whose key is held here mints that credential itself, a paired device uses its pairing, and an account room uses its saved credential (`SavedRoom.headlessSigning`). Tapping opens the chat for anonymous, quiet or ended rooms, rooms this device has been removed from, and rooms that require Kindred proof. The same applies to bunker accounts, rooms for a different account and credentials with less than five minutes left. Room info shows when the saved access expires and offers renewal with the signer.
  - **Sent through the room if it is open.** A room open in the app registers its send path (`OpenRoomReplies`, beside `ActiveRoomRegistry`), and a reply to it goes through that session, exactly as the composer sends. Otherwise it goes out over the background service's own connection for that room, or, when the service is not watching it, over a short-lived connection to the room's own relays and no others, closed straight after.
  - **Never lost.** As in the room, the signed message is kept, encrypted, in the room's pending-message slot before it is first published, and cleared only when a relay confirms it. A receiver has ten seconds, so a reply waits eight for a relay. Unconfirmed, it stays kept and goes when the room next opens or the background service next reconnects, and the notification says "Not sent yet. Kept on this phone: open KithMoot to retry." A reply that could not even be kept (another message is already waiting, the room ended meanwhile) shows its whole text on the notification with "Not sent. Open KithMoot to retry.", so it can be copied.
  - **Afterwards.** The notification is posted again, silently, with the reply at the end as a message from "You" (with previews off, "Reply sent" rather than the text), which also stops Android's spinner. Replying marks the room read in the background inbox, so the next message notifies on its own; in the open room the notification shows the reply until something new arrives or the room is read. The text is never logged; the log names the room by a digest and the outcome only.

Not checked on a phone: the permission and battery prompts, heads-up display, how quickly a message arrives with the screen off, and the tap from a cold start. For Reply: the action appearing and the inline field opening, the unlock prompt from the lock screen, the spinner stopping, the reply showing as "You" in both a room and a two-person conversation, delivery with KithMoot closed and the background service off (the short-lived connection), a Link relay that asks for authentication (the short-lived connection has no signer for it, so only the service's own connection can confirm there), and a slow network leaving the reply kept and then sent when the room opens.


## No second alert after the process dies, 2 October 2026

Two gaps between the open room's notifications and the background inbox, found reading the code for P4-02 (no device showed them):

- **Messages read in an open room alerted again.** The inbox was told a room was read only when it opened and when it closed. Android kills a backgrounded process without closing anything, and the background service, restarted on its own (`START_STICKY`), then counted every message since the room opened, including those already read there, and alerted each one. The open room now tells the inbox as it goes (`ChatNotifications.inbox`): when it reads, the inbox reads through that moment; when it alerts a message nobody has read, the inbox records it as seen and unread (`BackgroundInbox.recordAlerted`). After a restart the first is never counted and the second is counted once without alerting again. Writes run one at a time off the main thread, in order with the close's read-through. A chat-only room opened beside a call has no notifications of its own and still tells the inbox only at open and close.
- **Unread messages vanished after a reboot.** The inbox kept counting them, but the tray was empty and the service held no text, so nothing showed until the next message, which then appeared alone under a count of all of them. On starting to watch a room with unread messages the service now posts its notification again, silently. Lines still in the tray (after a process kill rather than a reboot) keep their text and name, matched by sender and send time; any other says "New message" under the start of the sender's key, since the inbox stores no text. This happens once per room each time the process starts, so a notification swiped away before a restart comes back if its messages are still unread.

Unchanged: closing a room still reads it, so what alerted while the room was open in the background and was never read is cleared when the room closes (a back press, or swiping KithMoot from recents). That is how P4-01 defined it, and changing it is the owner's call.

Not checked on a device: either case. The emulator cases are specified in Vennel's P4-02 ticket.

Version 0.6.3 (26). Account menu -> Notifications & sound. Device-local opt-in; Zen bell preview; message previews off by default; Android settings link. Native notification number reflects unread messages in the current joined room. Android launcher decides whether to display a dot or number.

Scope: only verified live messages in the joined room while connected. No other-room watcher, background service, or closed/suspended-app push was added. History and own messages do not alert; edits do not ring; retractions remove unread counts; reading at the end of chat clears notifications. Calls suppress sound. Lock-screen public version is generic; expanded private previews require explicit opt-in. Room IDs in notification intents only open locally saved rooms.

Validation: 394 unit tests pass, release lint passes, debug/release APKs build. Two native Android API 35 tests pass for channel sound URI/badges, privacy defaults, counts, reading, disabled alerts and silent call alerts. First emulator invocation hit a startup ANR; after boot settled the rerun passed. No physical phone or audible bell acceptance claimed.

Unsigned candidate SHA-256: ec90c9d72fddd55edce21f663a44959d67e718e94888676061b2055b9691d526. Staged on M4 at ~/kithmoot-notifications-20260916. sign.sh verifies the exact candidate and existing production certificate, and prompts locally for the keystore password. Not yet signed, installed or published. Public website remains 0.6.2 until signed update verification.

Shipment reconciliation: the above 0.6.3 candidate was superseded before signing because main already allocated code 26. The merged-source release is 0.6.4 (27), retaining rendezvous and signer setup from main; a new unsigned artifact and signing step are required.

The reconciled 0.6.4 runtime passes 402 app and 210 protocol tests, debug/release lint and all builds. Its unsigned SHA-256 is 5596fb749d1e5a83327f4691a38c30952fa4cc8519d4414bd552ca5f4b799d3e. The owner-signed production APK is 113105447 bytes, SHA-256 124759cefe9c0eb028fdefc842d0b01f71a5987d1b29bf5cd45d08f44f2ee3fa. Its v3 certificate is the existing production certificate and its ZIP payload matches the unsigned candidate byte-for-byte. Follow-up changes update recovery fixtures for Leave room, the account menu, relay editor and quiet schedule sheet; they do not change the signed runtime.

## Delivery confirmations while closed, 11 November 2026

A message the background service received for a room nobody had open left its sender on one tick, because only an open room sent delivery receipts (kind 1465). The service now confirms it (`service/BackgroundReceipts.kt`), as the delivery ticks design's Android section says.

- **When.** For somebody else's message that renders as a row, once it is decrypted and checked, whether or not the inbox counted it as unread or the room's notice level lets it alert. Never while the room is open in the app (that room confirms for itself), never in a quiet or anonymous room, and only while Settings › Privacy › Confirm when messages reach this device is on.
- **Signed by.** This device uses a saved credential (`SavedRoom.headlessSigning`) or mints one itself if it already holds the room identity key. It must name this device and person and be valid at signing. The open room confirms the backlog after access is restored. A signed-in account's credential lasts a day from signing, or seven days for a Ring me room with background ringing enabled. Receipts for account rooms follow the account selected on this phone.
- **Not in rooms that need a proof.** A closed-tier room (Ken, Kith, Kin) needs an admission proof that a closed app does not hold, so a receipt would be refused by every reader; the room sends none. A private conversation, which lists its members, is confirmed.
- **Shared with the open room.** What was acknowledged is kept in the same `DeliveryVault.acks` file the open room's writer uses, so opening the room later confirms nothing twice.
- **Pacing.** One receipt per stream, a second after the first message of a burst arrives, with no random wait and no timer to try a refused receipt again; the 30 seconds between receipts for a stream stays. A receipt that could not go is offered again when the same message is next received (after a reconnect), or confirmed when the room is opened.
- **Nothing else.** The service publishes over the room's own background connection, subscribes to no receipts and adds no filter to any subscription. Reading receipts happens only in an open room.

## Staying reachable

A Ring me room joined as an account needs a device credential, signed by the account's signer, for the phone to answer a call. `service/CredentialRenewal.kt` renews it quietly, and when it cannot and a credential is within two hours of lapsing it says so in two places (ringing itself needs no credential; answering does): a notification ("You can't answer KithMoot calls yet", channel `reachability_v1`, "Answering and ringing calls") and a banner, on the rooms list and in the room, which stays until the condition clears and has one button, "Confirm with My Signet" (or "your signer" when the signer's name is not known). The banner does not depend on the notification, which is easy to dismiss. Both use the same condition (`roomsAtRisk`). A Ring me room's credential lasts seven days and is renewed below three and a half; a room credential has no maximum lifetime on any verifier (only the person form is capped, at thirty days).

The notice is not the only route, and it is not the only thing that can go quiet. The banner follows the saved rooms and their credentials, never whether a quiet signer session could be opened; a bunker account's rooms are renewed while KithMoot is on screen instead (`renewBunker`), from the same halfway point, and a bunker that does not settle it is not asked again without a press for an hour. When a renewal fails, the banner keeps the signer's own reason until one succeeds. The notification is posted again whenever quiet renewal ends without fixing it (nobody signed in aside), including for a bunker, an account that cannot be read and a signer that has to show a screen. The foreground screen refreshes the banner without re-posting a notification the person has just dismissed. Account menu, Notifications & sound, carries the same button as a second permanent route.

### Ringing switched off

The "Listening for calls" notification's action was "Turn off": one silent tap that switched off both ringing and background message delivery, with the only way back buried in Settings. It is now **Stop ringing**, it is shown only while ringing is on, it stops ringing and leaves message delivery as the person had it (the service keeps running for messages, or stops if there is nothing else to do), and it posts a follow-up, "Calls won't ring while KithMoot is closed", with a **Turn back on** action that stays until it is used or swiped away. The old action string is kept so a notification already in the tray from an older build still works.

While ringing is off and any saved room is set to Ring me (`ringingSwitchedOff`), a banner on the rooms list and in a Ring me room says "Calls won't ring while KithMoot is closed." with one button, **Turn on**, which switches ringing on and starts the listener. The same row is at the top of Notifications & sound. The banner shows however ringing was switched off, including deliberately in Settings; set the rooms to Notify quietly or Nothing, or switch the room's ringing off, to clear it. The listener cancels the follow-up whenever it finds ringing on, so every way of turning it on clears it.


## Waiting on a signer

KithMoot never waits on a NIP-55 signer for longer than it chooses to. The silent query to the signer's content provider gets 10 seconds (`SIGNER_SILENT_TIMEOUT_MS`); past that it is treated as "ask by intent", as NIP-55 says to do with no answer, and the signer is opened (My Signet's provider can take about 15 seconds while its page is frozen, and then forwards to the intent). A request by intent gets 60 seconds from the moment the signer is opened (`SIGNER_INTENT_TIMEOUT_MS`), not counting time spent queued behind another request. Past that, the request fails with a `SignerTimeoutException` ("My Signet didn't answer. Open it, unlock it, then try again.", or "Your signer" when the name is not known), and the button or screen that asked is ready to try again. A NIP-46 bunker request waits 60 seconds and fails the same way.

The pending request lives in `account/SignerRelay.kt`, owned by the application, not in `MainActivity`: a language or font-size change recreates the activity while the signer is still up, and the result Android redelivers to the new activity completes the same request. A result that arrives after its request timed out or was cancelled is dropped (matched by the `id` the request carried, or by launch order for a signer that does not echo it; My Signet answers with an id of its own, so it is matched by launch order), and a result with nothing waiting, as after the process was killed, is dropped too. A request made while no activity is attached waits five seconds for one, then fails cleanly.
