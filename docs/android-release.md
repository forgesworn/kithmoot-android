## 0.6.290 (313) — Seamless invited calls across rooms and devices

Invited calls through a host’s standard Spry node now register present guests before publishing a room grant and reset guest retry timers when a host joins late, so new and existing rooms connect cleanly without spurious refusals.

Ordinary persistent rooms also sync and adopt root ownership across other devices signed into the same account, including already-open rooms, while keeping host relay pairings private to rooms you host.

Calls extend relay renewal grace periods during staggered group rotations and let callers in ordinary rooms choose a listed public relay without leaving a stalled call.

## 0.6.289 (312) — Paste longer messages into chat

Paste a prompt, notes or code into an ordinary room. KithMoot sends up to 32,000 UTF-8 bytes as one encrypted message without a file server. That’s about 32,000 characters of English text. Emoji, formatting and other scripts can reduce the amount that fits.

Use **Read more** to open a long message or **Copy** to copy it all. Older versions show a preview and an update notice. For bigger pastes the composer tells you when it will share an encrypted text document.

## 0.6.288 (311) — More room for the people on your call

On a video call, tap the picture to show the controls. Open **More** to find **Mixer** or, if you host the room, **Run as a meeting**. In a meeting you can still see raised hands and manage speakers.

**More → Connection details** shows whether signed media has arrived. Warnings about devices that cannot exchange media stay on the call screen. Recording notices and broadcast requests remain visible too.

When Android reports that the phone is getting warm, KithMoot reduces outgoing camera detail and frame rate sooner, including with the default background. Quality returns after 90 seconds of cooler readings. Audio and screen sharing keep their usual settings.

## 0.6.287 (310) — Calls in new and saved rooms

If you pair a standard Spry node, guests in ordinary rooms you created on this device can use it for calls. They can keep using the same invitation and chat history. Give them the room invitation and keep your pairing link private.

Each guest’s device requests a temporary login. If you’ve saved your own relay, KithMoot tries that first. If it can’t connect you to someone, the room’s relay can help with that connection. With Hide my IP address on, you choose whether to trust the named host.

If the host pairs a node while you’re waiting to connect, the call can try again without everyone leaving and rejoining.

## 0.6.286 (309) — Rooms and calls across devices

If somebody on a call requires Fleetwing, updated devices can now sign audio and video with them automatically. Your own call setting stays the same. Update both ends of the call to use this with different settings.

Calls between Android devices no longer send the same voice twice. Calls that use a relay now move onto the renewed login before the old one expires, so you can keep talking.

KithMoot now sends new rooms ahead of older saves waiting for a retry. If a room’s node doesn’t recognise you as its owner, the app explains how to recover access instead of asking you to join your own room.

When a relay reconnects, KithMoot rechecks the messages it may have missed. You can see which relays still need checking.

## 0.6.284 (307) — Joining a room over Bluetooth

If your phone keeps a room started with "Start nearby chat" or "Start nearby + Internet chat", you can now send or copy its nearby code. It's under the link when you invite people. Joining over Bluetooth needs both, and until now KithMoot never showed the code in these rooms.

To join, put the link into KithMoot, tap Join nearby with Bluetooth and enter the code. The phone that keeps the room lets you in, so it needs to have the room on screen.

Joining over Bluetooth now gives people time. KithMoot waits for the two phones to connect before it asks, then for up to three minutes while the person keeping the room decides. Before, it gave up after 20 seconds, and tapping Let in could do nothing.

Both phones keep their screens on while somebody waits to be let in. The phone that keeps the room can only answer while the room is on screen.

If joining doesn't work, KithMoot now says why: no phone was in reach, the phone keeping the room didn't answer, or nobody let you in.

A phone that keeps a room sends much less over Bluetooth. It was announcing itself every five seconds, which slowed down everything else.

A new link comes with a new nearby code. Only the phone that keeps the room can give it out. In a "Start nearby chat" room, KithMoot tells the other members that.

These rooms now say "Connected nearby" instead of a number of nearby links. The number counted connections, not people.

## 0.6.282 (305) — Links of ended nearby + Internet rooms

In a room started with "Start nearby + Internet chat", ending the room could leave its old link working on the relays: when none could be reached, or, on older versions, when somebody was nearby. That link could still open messages from before the room's key was first changed. This phone now retires the link on the relays once it's online. You don't need to open the room.

That includes rooms that ended before this update, as long as they're still in your list.

It also covers rooms you remove, and rooms that delete themselves, from now on. A room already removed from this phone can't be repaired, because its records went with it.

The phone tries every one of the room's relays, less often as time goes on, for up to a month. KithMoot has to be running, or ready for calls in the background.

This is covered by unit tests, and by emulator tests with a stand-in for the nearby link. It has not been tried between two phones. Rooms kept by a phone still use only the relays they were made on.

## 0.6.281 (304) — Retired links in nearby + Internet rooms

In a room started with "Start nearby + Internet chat", retiring or replacing the link while somebody was nearby told them but not the relays. The old link could still give somebody the room's key. The notice now goes to the relays too.

If you've retired or replaced a link in one of those rooms, open the room while you're online so this phone can tell the relays. The room says the old link may still work until a relay has been told. If somebody who shouldn't be in the room may have used the old link, use Change room key as well. That keeps new messages from them.

If the relays can't be reached, the room keeps working and this phone keeps trying while the room is open.

This is covered by unit tests and by emulator tests with a stand-in for the nearby link. It has not been tried between two phones. Rooms kept by a phone still use only the relays they were made on.

## 0.6.280 (303) — Clearer answers when you add a relay for everyone

After you add a relay for everyone in a room, KithMoot's answer now takes the place of the button. Before, it appeared below the list, off the screen, so it could look as if nothing had happened. It says everyone will hear only once a relay the room already used has confirmed. If any of those relays didn't confirm, KithMoot names them.

Inside a room, Relays now lists the relays the room uses and how each one is doing. It used to list this phone's own relays, all as not connected.

Making a room could fail when a relay that's closed to strangers connected before the others. KithMoot now offers the room to each relay as it connects.

The relay offer has now been tried on a phone, in a test build made before the last fix to making a room. Swapping a relay in the Nostr inbox list, and adding a relay to a room opened from a temporary link, have not been tried on a phone. Rooms kept by a phone still use only the relays they were made on.

## 0.6.279 (302) — Older rooms keep working when a relay stops answering

Some relays that KithMoot used to set rooms up on have stopped answering certain home connections. Rooms made on them now use today's relays as well, so people on this version can still reach each other. You don't need to do anything.

If one of a room's relays isn't answering, the person who made the room can add a working one for everyone, from the room's relay settings. If your saved relays or your Nostr inbox list include one that has stopped answering, KithMoot offers a replacement. Nothing changes until you save it.

In a call between two people, a connection that loses a little data could leave your camera blurred or paused for most of the call. KithMoot now brings the picture back when turning it down didn't help the sound. Group calls work as before.

If you run the call relay on this phone, each connection through it is now faster, with room for two cameras. Somebody whose call goes through this phone can now reconnect after switching VPN or network. To allow that, the phone may ask your router for up to 16 ports for calls. It was 8. The relay's daily limit is now 10 GB, up from 2 GB. You'll see the new limit when you next turn the relay on.

Rooms kept by a phone still use only the relays they were made on. The new relay offer has not been tried on a phone. The camera change has not been tried in a call between two phones. The relay's speed was measured on a computer, and how warm a phone gets at the higher speed has not been measured.

Calls that a room's node forwards are in the code and switched off (`FORWARDED_CALLS` is false in every release build). This build also has a change to when those calls turn cameras off on a slow connection.

## 0.6.277 (300) — Keep sending after 1,000 files

A phone that has sent about 1,000 files can carry on sending. KithMoot keeps a list of the files this phone sent, so that it can ask servers to delete them later. When that list was full, KithMoot could refuse to send another file. The list now holds about 2,900 files. When it's full, KithMoot forgets the ones that matter least, so it may no longer be able to delete the oldest from the server for you.

How long a full list takes to save has not been measured on a phone.

Calls that a room's node forwards are in the code and switched off (`FORWARDED_CALLS` is false in every release build). This build also has a change to when those calls turn cameras off on a slow connection.

## 0.6.276 (299) — Delete the files you sent

When you leave a room or remove it from this phone, you can tick a box to delete the files this phone sent there. It stays off unless you tick it. Voice notes, long messages sent as files and files on the room's board are included; other messages stay where they are. KithMoot asks the server that holds the files, which can take a few minutes and carries on next time if you close the app. If you leave while a message is still waiting to be sent, KithMoot keeps its file and tells you. One server that has gone no longer holds up deleting files from the others.

Deleting from a room's own storage (a node in group mode) is covered by unit tests and has not been tried against a live one.

Calls that a room's node forwards are in the code and switched off (`FORWARDED_CALLS` is false in every release build).

## 0.6.275 (298) — Getting ready for larger group calls

A behind-the-scenes update for larger group calls that run through a node. Those calls aren't switched on yet, so nothing looks or works differently today. In those calls, one short network problem will no longer hide most people's cameras for a while. They'll all come back together.

Calls that a room's node forwards are in the code and switched off (`FORWARDED_CALLS` is false in every release build).

## 0.6.274 (297) — Use your own forgesworn.dev server

Settings > Privacy > Where files go > My own server now takes a forgesworn.dev address, once that server has let this phone in. Before, KithMoot refused every one. A forgesworn.dev server that takes files from anybody, or doesn't say what it takes, is still refused. So is the shared storage ForgeSworn closed in October.

Calls that a room's node forwards are in the code and switched off (`FORWARDED_CALLS` is false in every release build).

## 0.6.273 (296) — Send files to your own server

Send files to your own Wildbloom Node. Enter its address in Settings > Privacy > Where files go > My own server. If the node hasn't let this phone in, KithMoot gives you a line to copy, or to send to the computer the node runs on. KithMoot asks your server whether it takes files before using it. If it doesn't, KithMoot says what's wrong.

If your server refuses a file, the message now has a Let this device in button. Before, you could only choose another server. Your node needs a public HTTPS address, and each of your devices needs its own line. A node in group mode can't be used yet.

Calls that a room's node forwards are in the code and switched off (`FORWARDED_CALLS` is false in every release build).

## 0.6.272 (295) — Choose who sees your IP address, and lighter large calls

Settings > Calls > STUN settings says what STUN does and who sees your IP address. Keep the default servers from Google and Cloudflare, enter your own, or turn STUN off. Your privacy score counts that choice: no points for a public STUN server, some for your own and all of them with STUN off. If you have no call relay it says so, instead of promising a default one.

In a call with several people, KithMoot stops receiving cameras that you can't see, which saves data. The other person needs this version too. In a call with nine or more people, each camera sends a smaller picture, to leave more room for sound. In a room on your own node, the list of people you can remove shows the names that the room shows.

Calls that a room's node forwards are in the code and switched off (`FORWARDED_CALLS` is false in every release build).

## 0.6.271 (294) — File names you can read in your own messages

In light mode you can read the words that open a file in your own messages: a document, a long message sent as a file, a photo or a recording. Before, they were the same colour as the bubble, so the message looked blank. They are easier to read in dark mode too.

## 0.6.270 (293) — Files send again, and you choose the server

New files, photos and voice notes go to blossom.ditto.pub, a public server run by Soapbox. The old default, blossom.yakihonne.com, now refuses KithMoot's encrypted files. If you had chosen it, the next file you send asks first and says why.

Choose between Ditto, data.haus and Nostria in Settings > Privacy > Where files go. Each says who runs it and how big a file it takes. Your own server and Nowhere are still there.

Changing a room to ask before letting people in is safer to retry when no relay answers, and asking to join a node room works from a phone whose clock runs a little fast.

## 0.6.269 (292) — Hardened chat, blocked contacts, resumed updates and camera recovery

Outgoing camera video now recovers in stages after speech stabilises during a call.

Public-relay chat floods are rate-limited before signature verification and decryption, and blocked contacts no longer trigger profile or attachment downloads while preserving files you already opened.

Interrupted in-app update downloads resume cleanly with full-file SHA-256 verification, relay reconnect backoff resets after network changes, and disappearing-message notices clarify offline-recipient delivery limits.

## 0.6.268 (291) — Reliable node room creation and recovery

Newly created rooms on a KithMoot node now keep their post-quantum and classical seal keys so they open immediately without waiting for background credential renewal.

Existing node rooms missing persisted seal keys heal automatically on reopen or renewal, and notification replies pass seal keys when refreshing room epochs.

Timed-out room openings now show a clear error and release the room's keeper courier cleanly instead of returning silently to Chats or blocking later removal.

## 0.6.267 (290) — Emoji shortcuts and favourite reactions

Type :brb for Back soon or start a name with a colon to find emoji, stickers and GIFs. Choosing artwork adds it to the draft for you to send.

Pin favourite emoji as quick reactions in Artwork options. A single emoji can also suggest matching artwork.

Browse Emoji 18, more Pride hearts, 12 new stickers and five new animated GIFs. Searches stay on this device.

## 0.6.266 (289) — Post-quantum protection for ordinary rooms

Ordinary rooms now use hybrid FIPS 203 ML-KEM-768 and NIP-44 encryption (`pq1:`) for key delivery, room invitations and epoch rekeys so new room secrets resist harvest-now, decrypt-later attacks while staying interoperable with legacy peers.

Android bundles the zero-dependency native Rust ML-KEM-768 JNI engine (`libforgesworn_ml_kem.so`, 16 KiB page aligned) with a pure-Kotlin fallback, supports 0-RTT post-quantum admission and kind-1466 split rekey shards within relay event limits, and displays post-quantum protection status in room details and privacy settings.

## 0.6.265 (288) — Faster call audio recovery, disappearing messages and bounded transfers

Unmuting during a call now drains the residual pre-mute playback buffer so previously queued audio does not leak across the mute boundary.

Sending plain text and editing messages stay available while attachments or voice notes transfer, with concurrent downloads and uploads bounded and redacted send-stage timings included in diagnostics.

Room owners can set disappearing-message timers (including attachments and voice notes) with local expiry purging and no disk archival of expiring chat items. Agent attachment capability checks, opt-in local-only speech helper hooks and signed delegated room storage grants match web and desktop.

## 0.6.264 (287) — Private groups and access while travelling

Turn on Private groups (MLS) in Settings → Relays. The setting starts off. Each device needs its own pairing with a home and restore witness.

For a private Link relay, save the grant issued for this device. This restricts new Link connections to that relay on any network. Other homes may stop working.

Move chat to MLS in Room details opens a verified private group for new text on this device. Check the group and the keeper code first. Earlier messages, files and calls stay in the original room. Other devices can still post there until they move.

## 0.6.263 (286) — Lookalike warnings and pre-decision identity context

Local lookalike and changed-key checks now flag exact names on new keys,
confusable characters, invisible or direction marks, and small spelling
changes on names and NIP-05 addresses using only your authorised local
contacts and encrypted on-device identity checks, while keeping genuine
namesakes distinct.

Join-request cards (in-room, away knocks, node rooms and invitation
admission) and private-chat invitations clearly separate chosen name,
proof of key control and previous identity check, with a **Check
identity** dialog before letting someone in, accepting an invitation or
messaging a new key. Sensitive identity context stays off lock screens
and notifications with zero third-party requests, and blocks, expiry,
revoked Signet access and current authority are rechecked at decision
time.

## 0.6.262 (285) — Call recovery and support reports

Repairing a silent track no longer blocks answers from other devices.
Repeated repairs have a limit. Managed relay calls use the Android
network watcher when it is available.

In Diagnostics, choose the call problem to preview and copy call
diagnostics. **Report a problem** shows a separate short report.
**Send encrypted report** sends only the preview to support in an
encrypted Nostr message from a temporary key. Keep the reference
if you want to follow up. Public Nostr access must be enabled.

## 0.6.261 (284) — Edits, retractions, read sync and per-relay recovery

Edit or cooperatively retract your own published messages directly from chat,
with clear cooperative-retraction wording matching web and desktop. Explicit
mentions now survive saving and restarting the app. Signed-in accounts sync
read positions across web, desktop and Android through your existing signer
(NIP-55, NIP-46 and Signet) without exporting raw secrets, preserving
same-second message identity so unread counts and Mentions stay in step.
Conversations now report independent per-relay catch-up status (Offline,
Catching up, Partially synchronised with targeted Retry for unfinished relays,
and Up to date only after genuine uncapped EOSE) without showing "Nothing said
yet." while checks are still incomplete.

## 0.6.260 (283) — Private groups with MLS

Turn on **Private groups (MLS)** in **Settings → Relays** to create and
join private groups over your paired Bothy home. The switch starts off and
remembers this device's choice. Ordinary rooms keep their existing format.
Exchange invitation codes by QR or private text, then compare three spoken
words before confirming membership. Each private group keeps up to 512
recent messages or 1 MiB of encrypted message text on this device, oldest
first, and turning MLS off keeps that local history. Group calls in private
groups follow in a later release.

## 0.6.259 (282) — Ending call relay sharing

When you stop sharing your Spry call relay in a room, leave the room or
forget it, KithMoot now keeps asking Spry to end access until Spry
confirms, for up to 30 days. Before, it asked once, and if Spry was
offline, people in the room could keep using your relay. Until Spry
confirms, the room says so. If your Spry is too old to confirm, KithMoot
removes every device it knows of and says that any other device may keep
access until Spry is updated. The call relay on this phone can now
confirm that sharing has ended, once it has restarted on this version.

## 0.6.258 (281) — Choose signed media for calls

Turn on **Require Fleetwing for calls (experimental)** in **Settings → Calls**
on each device, then leave and reopen the room. This adds signed encryption
to audio, video and screen sharing. It starts off. Devices with different
settings can still chat, but cannot exchange call media with each other.
To switch back, turn it off on each device and reopen the room. Your relay
and IP privacy settings stay the same.

## 0.6.257 (280) — Updates install themselves when you are not using KithMoot

KithMoot now looks for a new version when it opens, whenever you come
back to it and about every 30 minutes. On Wi-Fi or another unmetered
connection it downloads the new version quietly once you have allowed it
to install apps. When you are not on a call and have nothing unsent, it
shows "Updating in 10 s" with Cancel, then installs. Android asks you to
confirm only until KithMoot has installed an update itself. A copy
installed from Zapstore is still updated through Zapstore. Turn off
Update automatically in Settings to choose when to update.

## 0.6.256 (279) — Stay connected through long calls

Node rooms renew their call access every four minutes. KithMoot now
usually keeps the existing connection when that happens, instead of
rebuilding the call each time, so video and sound drop out less often
in long calls.

## 0.6.255 (278) — Get back on the call

If you joined without microphone permission, you can now grant it and
switch the mic on in the same call. You no longer have to restart KithMoot.

If a node room loses call access while KithMoot is in the background,
**Join** can request fresh access. If the node is still unreachable,
you can try again when your connection returns.

## 0.6.254 (277) — Keep your voice clear

If your voice starts breaking up, KithMoot can pause your outgoing
camera video. Screen sharing continues. When only one connection is
struggling, everyone else can still see you.

Tap **Show camera anyway** to keep video on for the rest of the call.
You can turn off **Prioritise speech** in **Settings → Calls**.

## 0.6.253 (276) — Lower power use during calls

On audio calls, your screen can now turn off after its usual timeout.
You can keep listening without switching on your microphone. When the
app is hidden, the sound meters pause while the call continues.

Video calls reduce camera processing when effects are on, Battery Saver
is active or your phone gets warm.

## 0.6.252 (275) — Ask before letting people in

On a room's privacy dial, **Decide who can join** is now a switch:
**Ask before letting people in**. When it's on, anyone who opens the
room's invite link waits until they're let in. The person who made the
room, or its admins, can turn it on. Until everyone in a room has
updated, an older version of KithMoot may still let people in without
asking.

**Copy text** on a long message now copies all of it, not just the part
shown.

## 0.6.251 (274) — Call audio and display choices

When a call reconnects, KithMoot silences the old audio before playing
the replacement. New audio waits for your listening and volume settings.

In **Settings → Display**, choose a light, dark or high contrast theme
and try the colour vision palette. A speaking icon and two lines for
names make it easier to follow a busy call.

## 0.6.250 (273) — Recover chat sooner after a disconnect

If your connection drops while you’re sending a message, KithMoot can retry
when the relay reconnects. The message stays pending until a relay confirms
it. You can leave it in the chat without typing it again.

## 0.6.249 (272) — Post polls with the keyboard open

Tap **Poll** in a room chat and add or edit your choices. **Post poll** stays
above the keyboard while you type.

## 0.6.248 (271) — Join without audio and renew call access

Already on a call on another device nearby? Choose **Join without audio**
on your phone to watch or share your screen with the mic and sound off.
The phone stays silent if the other device leaves.

Tap **Listen here** to hear the call without switching on the mic.
The mic button works separately, so you can choose when to speak.

Signed in with a bunker? While KithMoot is open, it renews call access
for rooms where you chose **Ring me**. If the signer refuses and calls are
at risk, the reason stays on screen. Tap **Confirm with your signer** to retry.

## 0.6.247 (270) — Share selected screen areas

Choose **Combine screen areas** when sharing your screen to put two to four
marked areas in one view. Preview the layout before sharing it. Rotate or
resize the source and your share stays covered until you approve a new layout.

An older web invite can fill in a missing room title when you open it on Android.

## 0.6.246 (269) — Easier-to-read chat polls

Chat polls have a clearer question, aligned vote counts and result bars.
A checkmark shows your current vote. Tap another choice to change it, or
tap **Share results** to share the current tally.

Pasted tables keep their columns in chat and scroll sideways when needed.
Open **What’s new** in Settings to read the notes for this version offline.

## 0.6.245 (268) — Turn privacy up to 11

Tap the dial in the app navigation to see what this device has configured,
or tap the dial in a room toolbar to see that room's progress. Configured
levels turn green as you go, including levels you set up in advance. Preview
any level for the reason it matters, the settings to open, and a prompt you
can copy for help with the next step.

## 0.6.244 (267) — A clearer poll card in chat

Tap **Poll** beside the room chat composer. Add your own choices or start
with **Yes** and **No** and edit them before posting.

The poll stays in the conversation. Its results show a bar and vote count
for each choice, highlight your vote and show the total. Tap another choice
to change your vote or use **Share results** to send the current tally.

## 0.6.242 (265) — Device and room privacy scores

Tap the score in navigation for the device breakdown, or tap the score
in the room toolbar for that room. See how call servers, message relays,
storage, public account activity and room settings affect the score.
The device Privacy page links to the relevant settings and includes a
prompt you can copy for help making changes.

## 0.6.241 (264) — YouTube broadcasts from a moderated call

Open **Room mixer** in a moderated call and choose **Prepare YouTube
broadcast**. Enter your channel ID and ask participants to approve their
devices. Once someone approves, use your programme receiver address and
its single-use ticket to start.

The broadcast includes only the audio and picture of approved devices.
If an approved device withdraws, the broadcast stops and the call continues.

## 0.6.240 (263) — Screen-share redaction

In a call, open **Share** and turn on **Redact part of the picture**. The
audience sees a cover while you make a private preview and choose what to
hide. Select **Show my share** to reveal the approved picture. **Edit
redaction**, a rotation or a capture resize covers the share again until
you approve a fresh preview.

Protected shares leave device audio off. You can still use your microphone.

## 0.6.239 (262) — Board window, voice masking and invitation-room controls

- Tap the Board and choose **Open board in a window** to keep editing alongside
  chat on a device that supports split screen.
- Open **More → Effects** in a call to change the pitch of your microphone.
- Admins of an invitation room can choose **Close room for everyone** in
  **Room info** while the keeper is present. The keeper closes the room and
  retires its invitation.

## 0.6.236 (259) — More Neurodiversity emoji

Choose from 51 emoji in Neurodiversity, including I use AAC, Quiet company
and Help me get started. Each emoji has a name and a plain-language meaning.

## 0.6.234 (257) — Private Bothy files

In a room with a paired Bothy, open **Room info → Privacy and connection**
and choose **Allow Bothy files** to send and open encrypted chat attachments,
long messages shared as documents, and board files. If the room has signed
group storage, its own storage policy still determines where uploads go.

**Manage private uploads** shows files this account uploaded on this route,
including uploads that may have reached Bothy before their replies were lost.
Choose an upload to remove this account's copy from the paired Bothy.

## 0.6.233 (256) — End an ordinary room for everyone

- A host can end an ordinary room created with Android's native room authority.
  Open the room settings and choose **End room for everyone**. Android retires
  the invitation and publishes the signed closure through the saved room route.
- Chat attachments and long messages that need a file use the room's own
  group storage when the room is connected to Bothy and has a signed file
  destination.

## 0.6.232 (255) — Room agent invitations and board file routes

Open **More → Add an agent** in a shared room to invite or dismiss an agent
offered by a participant who is present. The host handles the request.

Rooms using Bothy keep board uploads on their signed group file servers.
If the room has no such server, the board holds the upload until its private
Bothy file route is available on Android.

## 0.6.231 (254) — Private room tools and board files

Save a Veil enrolment key and keep reusable groups for private rooms and
polls. A paired node can start a Veil-gated meeting from a saved group.

Use Room introductions to seal a signed introduction or a short-lived bot
sponsorship. A keeper can approve sponsors, review replies and check matching
requests to join.

Share and open room file attachments from the board. Weekly meetings can
also download a calendar file from the browser.

## 0.6.230 (253) — Room polls and weekly meetings

In a room you keep on your KithMoot node, open **More → Veil polls** to open a
poll, share ballots and publish the verified result. Ballots and results open
in the browser.

Schedule a weekly meeting from a standing room and add its recurrence to your
calendar. Private joining links are optional in your calendar.

Use **Assign** on a board card to start an agent task draft. If someone’s
incoming audio breaks up, their connection details can show it.

## 0.6.229 (252) — Pride emoji and face skin tones

Choose from Pride, Neurodiversity and Availability in the emoji picker.
The skin tone setting now includes 46 faces. Send one emoji on its own
to show it at a larger size with its name.

## 0.6.228 (251) — Call declines and Away status

An explicit decline gives the caller feedback, including when you decline a
call from another room. Switching apps marks you as Away. An enabled microphone
uses an Android foreground service during an internet call.

## 0.6.227 (250) — Recover stalled call connections

If a call connection stalls after both devices answer, Android can try
the next relay address advertised by your node. It keeps using an address
that is carrying another peer’s call media.

## 0.6.226 (249) — Connect calls through your paired Spry node

Android sends Spry requests in the format the node expects. This restores
the HTTPS exchange that obtains the relay credentials needed to join a call.

## 0.6.224 (247) — Clearer calls and quicker microphone setup

Two-person calls give you a larger self-view. Gallery pages give sustained
speakers priority, and portrait cameras fit closer to their tile edges.

Open **Mic setup** beside the call controls. Stay quiet for automatic
calibration, set the threshold yourself or reset it. The setting follows you
between rooms on this phone.

Choose **Moderated call** in **New room** to give guests a listening role and
a way to ask to speak.

## 0.6.223 (246) — New donkey GIFs and emoji collections

Chat adds Donkey Side-eye and Belly Laugh alongside the three original GIFs.
The Rabbit hole and Room Signals emoji collections work in chat and reactions.
Room Signals includes 39 manually chosen icons for availability, access needs
and self-expression. Its artwork is by TheCryptoDonkey, under the MIT licence.

## 0.6.195 (218) — Saved conversations

Persistent ordinary rooms keep up to 2,000 conversation records within 4 MiB in a device-encrypted, no-backup file scoped to the room, participant and device. This starts when this version receives verified messages. Edits and retractions apply in search and in the timeline. Forgetting the room removes its saved history. Quiet, anonymous, time-limited and self-destructing rooms do not keep this archive.

An offline reader checks the saved identity, credential and local epoch before showing the last exchange. A node room also checks the retained device grant. Opening live still goes through the usual admission path. Search shows its local date range and can explicitly compare with a verified Bothy for the current epoch over its supported 30-day query window.

Persistent room drafts keep text and the message being answered together under Android Keystore protection. Temporary room composers hold drafts in memory for the visit.

## 0.6.194 (217) — Faster saved-room startup

The home screen reads the encrypted room list once when updating unread counts, even with many saved rooms.

## 0.6.193 (216) — Recover room notifications on a locked phone

Android reconnects room notifications when a locked phone switches networks, so messages can alert you while the screen stays off.

## 0.6.192 (215) — Give slower peers time to answer a node call

When joining or reconnecting a call on a KithMoot node, Android gives the
other device time to answer the offer before replacing the connection. This
fixes a cycle where a new offer could overtake each answer on a slow link.
Android still retries an unanswered offer and repairs a dropped connection.

## 0.6.191 (214): Press and hold someone in People

Press and hold someone in **People** for **Open**, **Contact info** and
**Block**; TalkBack offers the same choices as actions. When the phone has no
network, People says **Offline. New messages arrive when you reconnect.**

A message that was not sent offers **Edit** beside **Retry**. A thread's
**More** menu now runs Contact info, Open private chat, Copy public key, then
Block.

TalkBack reads each message with its time, and an older sent message says it
was sent to their inbox relay.

## 0.6.190 (213): Each person in People opens as a chat

Tap someone in **People** to open their page: your Nostr messages with them as
a chat, with the days marked, and a box to reply in. The card at the top shows
their picture, name and short key, and what relays can see. **Contact info**
and **Invite to KithMoot**, or **Open private chat**, are on the page too.

A message that was not sent says why, keeps your words and offers **Retry**.
When the gap is inbox relays, it offers **Set up** for yours or **Invite** for
theirs.

Someone new arrives as a message request, named by their short key, with no
picture, and nothing is looked up about them until you reply. A new private
chat invitation sends a one-line note first; if the note fails, the invitation
still goes. You can send while a room is open.

**Boards** has left the bottom bar: open a room's board, or the boards across
your rooms, from **Room info**.

Searching emoji for vegetarian, mushroom or olive finds pizza (ForgeMoji
0.2.2).

## 0.6.189 (212): Persona keys show both ends

When two personas share a name, the persona menu and the join confirmation
show both ends of each key: the start you recognise and the end that tells
them apart. Before, they showed only the last eight characters.

## 0.6.188 (211): Chats stay listed while you're signed out

Signed out with saved profiles, **Chats** lists every chat on this phone. A
chat you joined with an account says which account, and to sign in with it to
open it. Nothing was deleted before; the list was hiding those chats.

A chat that is still connecting says **Messages show once the room connects**
instead of **Nothing said yet**.

KithMoot now waits up to 20 seconds for a signer answering in the background,
so a slow Heartwood's answer is used rather than thrown away. A signer that
never answers can no longer keep **Waiting for your signer…** on screen until
the phone restarts.

## 0.6.187 (210) — Keep room access while your signer is away

Reopen saved chats and send messages while this phone's existing permission
is valid, even when your signer is out of reach.

**Room info** shows when access on this phone expires. Choose **Renew access**
to use your signer before you travel.

## 0.6.186 (209) — The keyboard stays away on the board

Put the keyboard away over the room board and it stays away. Before, it came
back by itself about every 20 seconds and hid the chat.

**Back** now ends an edit the way tapping elsewhere does, so a card title or
description you were editing is saved.

## 0.6.185 (208) — Resize board chat and save exports

Drag the divider between the board and chat to resize them. **Hide chat** and
**Show chat** remember your layout.

**Export board** opens Android's file picker so you can save the JSON to
a location you choose.

## 0.6.184 (207) — Chat and collaborate on the room board

Add and move cards while everyone else sees the changes on their open board.
Use the chat panel below the board, with controls to resize or hide it.
Back to chat returns to the conversation.

Back to board stays visible in a card. The checklist sits below the description,
and finishing a description edit creates one entry in the card's activity.

## 0.6.183 (206) — Recover a shared key in the same room

Use **Invite people** to replace a leaked shared key. The conversation keeps
its room and earlier history. Share the new invitation privately and approve
each returning device before it receives the new key.

## 0.6.182 (205) — Open the board from the chat

Tap **Board** in a supported private or group chat to open that room's
shared board. **Back to chat** and the Android back gesture return to the
same conversation.

## 0.6.181 (204) — Camera resumes when you return to a call

The camera pauses when KithMoot is hidden. When you return to the same call,
an enabled camera resumes on its existing connection. A camera you turned
off stays off.

## 0.6.180 (203) — Recover pending messages and drafts

Retry can send a pending message once the relay is ready again. Android
reuses the signed message so the relay can keep a single copy.

Unsent text drafts reopen in the same room and persona after a restart.
Drafts are kept encrypted on this device.

## 0.6.179 (202) — Clearer waiting screens

After asking to join, you can see who can let you in and who to contact if
you need help. For a node room, the waiting screen shows the host address
from your invitation.

Cancel request stays visible while you scroll, including at large text sizes.

## 0.6.178 (201) — Call recovery and readable connection messages

After switching networks, Android can reconnect to the room relay without
waiting through the old network’s retry delay. It still honours any wait
requested by the relay.

The camera connection message stays clear of the floating preview and the
participant’s name in a one-to-one call, including at large text sizes.

## 0.6.177 (200) — Clearer admission and call notices

Call notices stack and wrap so their text and buttons stay readable. Requests
to join a node room stay visible to the keeper while the call controls hide,
including in landscape.

The join screen explains who can admit you and scrolls when there is more
text than will fit on the screen.

## 0.6.176 (199) — Reopen node rooms and recover calls

Reopen a node room from its invitation on the device and persona that already
hold its admission. The app checks access with the node using the saved device.
The admission screen shows a wait only when the request has reached the relay.

During a network change, the app reconnects to the room relay and obtains fresh
relay credentials for the new route. A silent authentication attempt can retry.
Calls hosted on the node continue to require relay-only media.

## 0.6.175 (198) — Keep video and inbox controls available

Incoming video continues after the browser renegotiates an active call.

You can scroll the Nostr message and inbox relay sheet when the keyboard is
open or text is enlarged. Returning from Inbox relays keeps your draft.

## 0.6.174 (197) — Easier room entry and private invitation alerts

Review or switch your persona on an invitation before opening the room. A room
you have joined on this phone suggests the persona you last used there.

If an older room link has been exposed, use Invite link to create a protected
room with a fresh key. Share its new invitation privately and approve each
person who asks to join.

To hear about new private conversation invitations while the app is closed,
enable Private invitation alerts under Notifications for a My Signet persona.
The signer needs permission to decrypt invitations in the background. Lock
screen alerts contain generic text. Tapping opens that request for review.

## 0.6.173 (196) — Personas and room controls

Tap your avatar to see the current persona and switch to another approved
persona. Choose Add from My Signet when a compatible signer is installed.
From an open room, use More → Account. Switching from a room asks before
leaving and keeps the unsent draft with the persona that wrote it.

On phones, Search in room is in the More menu. Back from Settings returns to
the page that opened it.

## 0.6.172 (195) — Public profiles in People

Turn public profiles on or off directly in People, beside the follow list.
The switch changes the same saved preference as Privacy settings, without
leaving the tab. Profiles remain on by default; an existing off choice stays
off. Public relays and picture hosts are named beside the control.

Physical-phone acceptance remains separate from Compose and source checks.

## 0.6.171 (194) — Public inbox defaults

Nostr inbox setup starts with Primal, nos.lol and Ditto when no published inbox
was found. Existing custom lists stay in place. Messages, invitations and
account settings share the same default draft; publishing remains an explicit
account action. Suggested addresses are not used as a recipient's inbox.

The defaults passed a synthetic encrypted gift-wrap publish and readback check
on 19 November 2026; each test event had an expiry and its deletion was accepted.
Relay availability and retention can change. Physical-phone and actual-recipient
acceptance remain separate from source tests and publication checks.

## 0.6.170 (193) — Set up your Nostr inbox where you message

- Open Inbox relays beside a Nostr message without losing its draft or recipient.
- Private chat invitations offer inbox setup when your published list is empty.
- Missing-inbox errors distinguish your account, the recipient, or both; waiting encrypted copies remain available for exact retry.
- Settings calls this list Nostr inbox relays and explains that publishing lets other Nostr apps find you for encrypted messages and invitations.
- Includes the 0.6.169 inbox authentication and People alphabet-index changes.

Publication remains explicit. A relay acknowledgement records acceptance, not receipt or reading by the person. Local and hosted tests, production signing, publication and physical-device acceptance have separate evidence.

## 0.6.167 (190) — Find people you chat with

- Search People by name to find your contacts, follows and existing conversations.
- Choose Search Nostr for public profiles, then open a message to the selected public key.

## 0.6.166 (189) — A clearer People inbox

- Unread Nostr conversations appear first. The rest are ordered by how many messages you sent, with recent conversations first when tied.
- People reuses profile pictures from the Android cache and marks new senders as message requests.

## 0.6.165 (188) — Nostr messages in People

People shows unread encrypted Nostr messages and requests from new senders.
In Nostr mode, the inbox starts with your published inbox relay list while the
app is open. Use Inbox relays to set up a list. The Nostr messages screen lets
you turn off the inbox for this account on this device.

Reply on Nostr or send an invitation to continue in a private chat on your
paired KithMoot node. People can show cached signed names for senders and
accounts you follow when public profile lookups are enabled.

## 0.6.164 (187)

Each caller has a labelled microphone waveform, including You. Open chat to see
the same caller activity. Screen-share sound is labelled separately. A camera
tile keeps its picture briefly when the track changes during a call.

The API 35 emulator exercised track replacement, call controls, shared screen
fit and audio activity. Live calls on physical GrapheneOS remain to be checked.

## 0.6.163 (186): clearer call audio and remembered contact profiles

Microphone activity now sits with each person's video tile, including your own
microphone when alone. Call controls wrap at larger text sizes without moving
participant tiles as people speak. Solo microphone monitoring hands capture to
native calls before a peer starts.

Loudspeaker reports Android's observed output. When a live Telecom call requests
speaker but Android remains on the earpiece, the app requests the same device
without taking audio mode or focus from Telecom. Held and stale calls cannot
apply that fallback, and leaving releases it.

People gradually refreshes signed kind-0 names and picture URLs from the existing
public-profile relays and keeps a bounded, account-specific encrypted cache.
Account/network choices still gate lookup; signing out removes the cache.

The wide initial room-state constructor is kept outside the room-opening suspend
method so the minified APK remains valid when Android verifies its bytecode.

Local regressions and emulator checks cover the changes. Exact-version hosted
qualification, production signing and publication have separate receipts. The
reported Pixel routing mismatch was inspected read-only; the repaired APK still
needs physical-phone acceptance. The separate ringing/cross-device joining
incident and reported Android-to-desktop video flashes remain open.

## 0.6.162 (185): see the call connection

More → Connection details shows each connected device’s observed direct or TURN media route, relay hostname where available, and the room node separately. Statistics are read locally while the sheet is open. Missing observations stay unknown; configured relay servers do not establish the actual media path.

Route attribution and privacy cases pass local unit tests; debug lint and assembly pass. Exact-version hosted qualification, production signing and publication have separate receipts. Physical GrapheneOS, TalkBack and the reported Android-to-desktop video flashes still need live-call acceptance.

## 0.6.161 (184): rooms on your own Wok relay

Connect an account-owned two-person conversation to a standalone Wok relay
from the saved-room menu. Activation checks the canonical WSS URL and a
keeper-signed, room-scoped grant before pinning ordinary text and presence to
that relay. Disconnect withdraws the grant and restores the previous relays.
Calls, new invitations, rekeys and protected MLS are outside this initial route.

Guest-device discovery keeps listening after an empty stored replay, allowing a
keeper to grant devices that arrive shortly afterwards. Signature, credential,
room, participant, freshness and latest-leave checks remain enforced.

The complete local protocol, app unit, lint and debug/release build gate passed.
A real public-relay test and a physical GrapheneOS browser-keeper/Android-guest
run exchanged messages in both directions using the side-by-side test app.
Exact production signing, installation and publication have separate receipts.

## 0.6.160 (183): landscape calls give the picture the height

Short landscape calls use a narrow side rail with labelled Mute, Camera,
Chat, More and Leave controls. The room header gives way to the video;
compact audio meters sit over it. Rotating back restores the portrait layout.
The rail stays available, and audio state changes do not resize the picture.

Live waveforms now use bounded signed PCM peaks instead of a filled history
of loudness. A white baseline and cyan trace show the sound's detail. Samples
are reduced to at most 128 min/max pairs per input and replaced every poll;
they are never stored or sent. Written states and reduced-motion bars remain.

Local, hosted and publication receipts are recorded separately from physical
GrapheneOS, TalkBack and simultaneous web/desktop/Android call acceptance.

## 0.6.159 (182): draw directly over the app you share

Presenters can see incoming marks and draw over a whole-screen or one-app
share. Allow the optional display-over-apps permission, open the shared app,
then choose Screen or App and Draw. App attachment also asks you to enable
the window-geometry accessibility service; it reads bounds, not app contents.
Ordinary touches pass through while drawing is off. Closing the share removes
the overlay and releases drawing input.

API 35 instrumentation covers real MediaProjection consent for both modes,
received marks, touch pass-through, local strokes and cleanup against a
separate-UID app. Physical GrapheneOS and the product permission-consent flow
remain separate from emulator, build and publication evidence.

## 0.6.158 (181): steady video and clearer audio activity

Audio meters reserve a constant height when switching between waiting, quiet
and sound, keeping the neighbouring video surface from moving on narrow phones.
Quiet traces are white and sound uses the theme accent, with a dark plot backing
for both themes. Written states and reduced-motion bars remain available.

App unit tests passed (3,571 passed, one skipped); the narrow-phone Compose
regression compiles. Physical GrapheneOS and simultaneous web/desktop/Android
call acceptance remain separate from build and publication evidence.

## 0.6.157 (180): clean hidden file tags before sharing

Photos, video, audio and supported documents are cleaned on this device before
attachment encryption, storage or room announcement. Picker uploads, own/group
storage and shared local call recordings use the same boundary. Failed,
unsupported, damaged or oversized files stay unsent; the original stays local.
Files up to 64 MiB are supported, subject to a storage server's smaller limit.
Visible content and file names are not anonymised.

The app bundles the exact web cleaner from e0878ede, with source and third-party
notices. A fresh offline renderer receives only the chosen private file and a
bounded result channel. Network loads, provider/file access, navigation and
storage are blocked; it receives no room identity or account key. Temporary
plaintext and partial results are removed on success, cancellation or failure.
See `docs/third-party/attachment-cleaner.md` for reproduction and limitations.

Qualification and signed publication receipts remain separate from physical
GrapheneOS, real personal documents and owner acceptance.

## 0.6.156 (179): your own names for private chats

One-to-one chats show the other person's profile or room name ahead of an old
shared label. In Room info → Name and picture, Save name for me changes only
what you see. Your label syncs privately with your account's devices, using the
same encrypted bookmark field as web and desktop 0.1.161. Use their name resets
it. Group names remain shared, even in a group with only two people.

The new `room.chatLabel` field is optional. Older clients may discard it when
rewriting a bookmark, so update all devices for reliable personal labels.
No personal rename or rename announcement is sent to the room. Qualification
and publication receipts are recorded separately from physical-phone acceptance.

## 0.6.155 (178): visible microphone and incoming audio activity

Calls show measured level traces labelled Your mic and Incoming audio, including
camera-off calls, conversation and the call dock. The text distinguishes sound,
quiet, mute, off and unavailable samples. Disabling Android animations uses a
current-level bar. The display does not announce over callers.

Incoming activity reads decoded WebRTC samples before playback volume, so it
remains useful with the speaker muted. The microphone reuses its existing
meter. Only bounded numeric levels reach the display; it retains no audio.
Peer teardown detaches the incoming sinks before disposing their tracks.

Qualification covers native build/unit/lint checks, Compose accessibility and
layout checks, and an actual browser-to-native tone with playback at zero.
Physical GrapheneOS, TalkBack and headset/speaker-route acceptance remain
separate from emulator and release evidence.

## 0.6.154 (177): your own phone lets itself into a room your computer just made

Opening the link to a node room that another of your devices had just
made could leave the phone asking to join, with nobody to let it in. The
phone now keeps checking your room list for a minute and lets itself in
as soon as the room shows up as yours.

## 0.6.153 (176): QR codes without Google, and a way out of a stuck join

The QR scanner no longer uses Google Play services. It reads codes with
code built into the app, so scanning works on phones without Google and
sends nothing to Google.

Joining a room on your node from another of your own phones could sit on
"waiting to be admitted" with no way out. The phone now says why it could
not let itself in and that it is asking your other devices instead, and
Stop asking ends the wait.

Short room links from the link page open and scan. A node room no longer
shows public-relay labels, and its "Nobody else is here yet" card no
longer covers the messages. A room on your node no longer stops sending
after the node asks a slow reader to reconnect.

## 0.6.152 (175): a new call connection gets time to connect

A new connection in a call was judged dead on its first health check, so
the phone restarted it at once and rebuilt it eight seconds later if sound
and video had not yet arrived. Phones replace every call connection when
they renew their call credentials, a few minutes apart, so a call between
two phones could lose sound and video every few minutes. A new connection
now waits out its grace period first.

A restart also no longer replaces an offer that is still waiting for its
answer. Replacing it dropped that answer, and the two phones could then
disagree on how to encrypt the call and refuse the next answer.

## 0.6.151 (174): short room links open, and an ended room says so

This phone now reads the shorter form of a node-room invite link, about a
quarter of the length of today's, so it can open one once other devices
start sending them. Nothing sends the short form yet. A link to a node room
that has ended now says "This room has ended", with the time it ended,
instead of "The room could not be opened. Try again". A link made ahead of
this phone's clock says the clock is behind. Opening a short link stores the
long form, so your other devices can read the room in your bookmarks.

When two of your devices both answered someone asking to join one of your
node rooms, the node took the first answer and the other device kept
resending its own. People that device let in afterwards were not confirmed,
and its list of people asking to join showed a fault. It now drops the
refused answer.

A room your account made on your node could stop opening on this phone if
the node took the phone's own admission but the reply went missing: the
phone tried again with a new admission, which the node refused. It now
resends the same one, so the room opens.

## 0.6.150 (173): knocks on your node rooms reach you wherever you are

Somebody asking to join one of your node rooms while this phone showed
another screen, or the room was closed here, waited ten minutes with nobody
told. Their request now shows as a card over whatever is on screen, naming
the room, with Let in, Decline and Open room, and as a notification while
KithMoot is out of sight (through your message notification setting; none
for a room set to Nothing). Let in on a room that is closed here opens it
and lets them in there, because a newcomer's phone gets the room's current
key only from an open copy of the room. A room already open beside a call
lets them in from where you are. Matches desktop 0.1.148 and the web.

## 0.6.149 (172): your node rooms keep their names on every device

A room made on the account's node carries no name in its link, so when this
phone was let into one the account made on another device, it showed
"Untitled room" inside and could not tell guests the name. It now takes the
name from the account's room list, shows it, and posts it for everybody if
it holds the room's owner key. The device keeping such a room posts its name
a few seconds after opening rather than a minute in, so a room whose maker
closed soon after making it is still named. Rooms moved onto a node are
unchanged. Matches desktop 0.1.147 and the web.

## 0.6.148 (171): your phone lets itself into your own node rooms

A room the signed-in account made on its node opens on this phone even when
none of the account's other devices is running: the room's secret now rides
in the account's encrypted room bookmark beside its owner key, and the phone
admits its own device the way the room's maker did. Node rooms the account
keeps are kept in its bookmarks here too, and this phone never shares the
owner key of a room it made itself. Rooms moved onto the node, or that
someone was removed from, still ask the device that keeps them. Matches
desktop 0.1.144 and the web.

## 0.6.147 (170): closed rooms confirm delivery

A message the background listener receives while KithMoot is closed is now
confirmed like one read in an open room, so its sender sees two ticks
without this phone opening the room. One receipt per chat stream at the end
of the burst it arrived in, signed with this device's key and a credential
that needs no signer (the one kept with the room, or one made on this phone
from a person's key held here), and never for a room open in the app, a
quiet or anonymous room, a room needing an admission proof, or with
"Confirm when messages reach this device" off. It shares the open room's
acknowledged messages, so opening the room later confirms nothing twice,
and still publishes no presence or roster entry. Matches desktop 0.1.146
and the web. 3515 app tests pass (one existing skip) and instrumented tests
compile. Physical-phone acceptance, signing and public distribution have
separate delivery receipts.

## 0.6.146 (169): ticks you can see

The ticks beside the time on this person's own messages are a third larger
than the time and drawn in the bubble's full ink instead of the faded
metadata colour, still outline only and never a highlight colour. The
newest own message carries a line of words under it: "Delivered to" a name
or a count and the latest confirmation's time; "Sent · no confirmation
from" the one other person "yet", or "Sent · no confirmation yet";
"Sending…"; or plain "Sent" in a quiet room. One tick never claims a
message has not arrived. The words match the web and desktop 0.1.145.
3490 app tests pass (one existing skip), instrumented tests compile, and
the chat pane was rendered on an emulator in both themes.
Physical-phone acceptance, signing and public distribution have separate
delivery receipts.

## 0.6.145 (168): node rooms know your own devices

A node room link for a room the signed-in account already keeps no longer
asks the owner the stranger's Ask to join question: the request goes to the
room's keeper, which lets the account's devices in while one of them is
online. A device cannot yet let itself in when no other device of the
account is online. An ask stopped because the account's signer did not
answer now says to reconnect the account rather than blaming the keeper.
The device holding a node room's owner key posts the room's name once, so
guests see it instead of "Untitled room", and an empty node room says
people ask to join. 3481 app tests and 706 protocol tests pass and
instrumented tests compile. Six recording emulator checks did not run in
CI because the runners could not reach Ubuntu's package server.
Physical-phone acceptance, signing and public distribution have separate
delivery receipts.

## 0.6.144 (167): a person's devices ring and answer as one

Once any of a person's devices is on a call, none of their others rings for
it: answering on the laptop stops this phone, with the app open or closed,
and a call started on one of their own devices does not ring the rest. A
phone with the app closed learns of it from the call bell's new `answer`
state, attributed by the device credential each bell now carries. Joining
beside another of the person's devices on the call starts no microphone and
leaves the sound where it is; opening a room no longer claims the speaker
before the roster has arrived, which had silenced a laptop already on a
call. 3472 app tests and 706 protocol tests pass and instrumented tests
compile. Physical-phone acceptance, signing and public distribution have
separate delivery receipts.

## 0.6.143 (166): every signed-in device can keep a moved room

A room's owner key now travels in the account's encrypted room bookmark,
with the people the room counts as members and those removed from it. This
phone takes up a shared key for a moved room it is a member of, so it can
let known members in like the device that made the room, and gives the
account the key of each moved room it keeps. Removals made on any of the
account's devices apply here too. A room made on this phone and kept by its
native keeper keeps its key here. 3454 app tests pass (one existing skip)
and instrumented tests compile; the web counterpart's end-to-end tests pass
locally. Physical-phone acceptance, signing and public distribution have
separate delivery receipts.

## 0.6.142 (165): members' phones follow a moved room on their own

A phone that was away when its room moved to the owner's node now follows
by itself. It asks again on a back-off while the room is open, says what it
is waiting for, and is let in by any of the owner's running devices, even
with that room closed. Chat messages written while it waits are held as
"Waiting to move" and sent from the node once it has moved. A copy that
cannot confirm the move says so instead of staying silent.

Owner devices let a room's known members in without asking: everyone a
members-only room names, and anyone seen in an open room's history, never a
removed or blocked person. Policies are compared by meaning, not JSON order.
3447 app tests pass (one existing skip) and instrumented tests compile; the
web counterpart's end-to-end move test passes locally. Physical-phone
following, signing and public distribution have separate delivery receipts.

## 0.6.141 (164): responsive chat notification refresh

Chat visibility, foreground and call-state changes request notification
refreshes on a background worker. Refreshing reuses the accepted conversation
instead of resolving the full retained history again. Bursts keep one pending
refresh; unread/read-through, edits and retractions retain their normal rules.

A 2,000-message emulator regression originally visited 42,000 records during
20 visibility changes. The repair keeps that at the original 2,000. All three
notification instrumentation tests and 49 focused JVM tests pass. The broader
functional revision passed 694 protocol and 3,413 app tests (one existing skip),
both lint variants and minified release assembly. Versioned packaging, hosted
CI, signing and public distribution have separate delivery receipts.

This removes a demonstrated blocking path. The owner's reported whole-app
freeze was not reproduced in the read-only physical-phone capture; GrapheneOS
background/resume and multi-client live-call acceptance remain outstanding.
See [the responsiveness evidence and device check](2026-11-09-notification-responsiveness.md).

## 0.6.140 (163): node invitations beside another room

Ask to join a hosted node room while another room is open. The admission
request runs independently; approval adds the room to the saved list without
replacing the current room or its call. Invitations opened beside a docked call
show their approval dialog on the displayed chat instance.

Repeated taps share one request. Cancel, another room or link, account changes
and network permission changes retire pending work. A failed request cannot
restore an old waiting state, and retry clears its previous error. Start-screen
entry retains its normal recovery cleanup and opens only if no other session
has taken its place. Existing admission signatures, grants, saved identities,
room keys and network defaults remain unchanged.

The implementation has ten focused lifecycle regressions, including a failing
reproduction of the old start-screen-only rule and a separate stale-callback
failure. Focused node/account-policy and protocol checks, versioned CI,
minified packaging, production signing and public download readbacks have
separate release receipts. The established production certificate and signing
lineage are retained. Physical GrapheneOS invitation UI, real two-person VPN
media and perceived camera quality remain distinct owner acceptance checks.

## 0.6.138 (161): existing rooms on your KithMoot node

Move an existing room to a paired node without replacing its room or device
identities. Each current device gets its own signed grant and follows the
destination independently; an active call finishes before this device changes
routes. Returning admitted devices can retrieve their own grant with the
keeper offline. Original membership, room lifetime, agent policy and file
settings remain in custody.

Ordinary-room migration reads and validates the source relay's retained chat
and control streams, copies original signed encrypted events, and checks their
return from the private node before selecting its route. It never extends
original expiration. Quiet history needs its original sealed carriers and is
not published as bare events. No claim is made that a public relay remembers
events it has already forgotten.

At this versioned candidate the full local protocol suite passes 694 tests;
the app suite passes 3,397 tests with one existing skip. Debug/release lint,
packaging, mixed desktop/Android/web migration and reconnect, production
signing and public distribution have separate running or pending checks.
Physical GrapheneOS and actual peer media acceptance remain separate. Public
TURN is still running.

## 0.6.137 (160): scoped VMLS interoperability

Updates the bundled VMLS engine to merged Vennel 0.1.2 source
`feea45fc4ca172b05ea671579df51e936c5804b6` and its reviewed hosted Android
archive. Capability opening and pending-introduction completion receive the
current platform, including retries and alternative inviters. Invitation
inspection receives the vault's current revoked credential ids.

The independent Kotlin binding suite carries exactly 43 published cases:
38 framed cases and five unframed cases. Existing production revocation
coverage remains limited: the engine-session constructor has an empty
revocation list and no production caller writes credential tombstones.
Invitation development switches retain their existing defaults.

The [VMLS handover](2026-11-07-android-vmls-interop.md) and
[PR #399](https://github.com/forgesworn/kithmoot-android/pull/399) record the
source identities, checks and runtime limits. Production signing, physical
GrapheneOS behaviour and public distribution have separate evidence.

## 0.6.136 (159): native call lifetime and trusted TURN TLS

A queued fixed-slot opening exits when its connection was closed or retired.
Native handle calls share a lifetime gate with disposal, and teardown runs
without holding that entry monitor. Track callbacks hand their snapshot work
off the WebRTC signalling thread so a callback cannot wait for the monitor
held by a thread making a blocking WebRTC call. Diagnostic statistics use the
same teardown guard as the speaking poll.

The WebRTC pin advances to 150.7871.04. The previous native library rejected
the public node's valid Let's Encrypt chain while the browser and desktop
obtained TLS-443 relay candidates. Its built-in trust anchors lacked ISRG.
The updated SDK supplies the full chain and the actual TURN hostname to
Android's platform trust manager, including when the app has domain-specific
network security configuration. Certificate and hostname checks remain enabled.
See the [upstream Android fix](https://github.com/webrtc-sdk/webrtc/commit/f828b40e749c161ef9252f3c71ec3f39289d703d).

The earlier private candidate using 144.7559.12 passed its build and all
seventeen hosted checks, but failed the three-client media gate. It also
crashed in VideoTrack.removeSink during room closure. Those failures remain
in the evidence; the updated dependency requires fresh build, media and
teardown qualification before publication.

Received video now holds an independent native track reference and sink map.
Duplicate receiver callbacks reuse that reference. Replacement, removal and
closure release it once; sink operations and disposal share a lifetime guard,
so a view detaching after receiver teardown cannot free its old sink again.
Ownership and concurrency regressions accompany a native frame-delivery check.
Local camera and screen tracks use the same guard and dispose their sinks
before their sources and factory. The native test includes local track
adoption and late view cleanup after the entire factory has been disposed.

Route fallback waits for fresh node access before changing the shared URL.
Retryable node reads discard offline gathering evidence, so the first accepted
login after an outage retries the current route. Pending peer requests coalesce
onto one advance; explicit network resets and the issuer URL subset stay enforced.

An established connection now leaves route recovery to its existing owner.
Its gathering watchdog cannot advance the route while fresh credentials or a
replacement are pending. The replacement has its own watchdog and can still
fall back when its fresh gathering or connection checks fail. A connected
pair keeps another attempted connection from advancing their shared route;
an abandoned local description cannot request recovery. Regressions
first rejected the earlier route change after an established transport failed.

The two queued-opening regressions failed against 0.6.135. The callback
concurrency test also rejects inline execution: the simulated signalling
callback times out while its caller holds the peer monitor. All 47 focused
peer and lifetime tests passed with the repair before this version stamp.
The exact candidate has separate unit, lint, packaging, production-signature,
public-media and publication checks. Two failed public 0.6.135 attempts,
including native SIGBUS and SIGSEGV traces, remain in the evidence; no crash
resolution or twelve-minute media result is inferred from the unit tests.
Physical GrapheneOS and actual Wi-Fi/mobile/VPN handoff remain separate.

## 0.6.135 (158): sequential node call routes

Hosted calls gather one authorised TURN route per peer, trying UDP first and
TLS443 next. An empty gathering round waits four seconds for relay candidates;
a one-family 701 error does not preempt the other family. Authenticated refusals
do not cycle routes. Network changes reset the preference, and the existing
managed recovery obtains fresh credentials before scoped replacement. Cached
login deadlines, admission and relay-only privacy checks remain in force.

The lease regression failed on the previous four-URL configuration. The repair
passed 3,362 app tests with one existing skip, 684 protocol tests, both lints and
debug/release assembly before this version stamp. The exact versioned source has
its own hosted CI, packaging, production-signature and publication checks.
Physical GrapheneOS, public native TLS443, independent NATs and actual
Wi-Fi/cellular/VPN handoff remain field checks. No phone is available for this
pass. See [route recovery](node-route-recovery.md).

## 0.6.134 (157): node call recovery

Temporary access and credential failures retain only an already verified,
unexpired admission and call login. Bounded retries sign each request afresh.
Explicit refusal, signed removal, closure and expiry continue to stop access.

Node renewal creates fresh native allocations. Node handover retains at
most one connected transport per peer, until one second after its replacement
connects or its original deadline, with a twenty-second maximum. Muting and
audience restrictions apply to both; removal and teardown close both. Repairing
one pair does not postpone the other pairs' original renewal deadline.

Authenticated call capabilities are published before the media engine sees a
new device. Either endpoint can initiate a replacement generation. Concurrent
terminal callbacks wait for media teardown, and factory disposal follows it.

The default-network watcher and established-peer failures request recovery.
Authenticated node sockets are reopened without changing the room, device or
relay. A bounded idle-socket read probe restores silent subscriptions. Addressed
opening collisions and legacy answer correlation follow the corrected web
behaviour.

The source and automated call evidence are being qualified in
[PR394](https://github.com/forgesworn/kithmoot-android/pull/394). Local protocol
and app tests, production packaging, signing, public distribution and physical
acceptance remain separate checks. The earlier failed call attempts are retained
in private engineering evidence. No physical phone is available for this pass;
GrapheneOS, independent networks and publicly trusted native TLS443 remain
field checks. Official Archy maintainer approval and private Shelter publication
are separate from this Android release.

## 0.6.133 (156): hosted node rooms

Pair an owner-controlled KithMoot node from its one-use link and use it when
creating a room. Guests ask through the room link; the room owner signs their
admission. Hosted rooms pin messages and relay-only calls to that node, accept
its signed TURN ports including TLS443, and keep room keys on devices. Files
are off in these rooms. Removal and closure retain durable signed operations
and show completion only after the node confirms teardown and purge.

This release combines the node foundation and port/lease core with the Android
UI from [PR392](https://github.com/forgesworn/kithmoot-android/pull/392).
The [UI evidence](kithmoot-node-ui-review.md) preserves the exact earlier
unit, native media and browser/native test revisions. The versioned release
has its own hosted checks, production signature/lineage and public-download
verification. The owner clarified that ZAT is required only for official Archy
submission; it is not an Android release gate and no maintainer approval is
claimed. Physical GrapheneOS, public Android TLS443, independent NATs and
Wi-Fi/cellular handoff remain distinct acceptance checks. No private node or
Shelter release is published by this APK release.

## 0.6.120 (143): recover messages after receive-buffer overflow

A burst of retained messages could overflow the receive buffer and still mark
dropped events as received. Those IDs then blocked relay replay. Recovery now
drains the bounded buffer, reopens the original history window under a fresh
subscription ID and preserves only successful admissions. A late socket offer
cannot poison the retry. Recovery and deduplication remain bounded; an exhausted
read does not establish complete history. Keeper request repeat rules remain
unchanged.

Three regressions cover 600-event replay, a moving background cursor and retry
budget exhaustion. Existing signature, credential, epoch and membership checks
remain in force. This version includes the already merged isolated recording
playback changes; 0.6.119 was allocated separately before this release.
Physical GrapheneOS-to-desktop field acceptance and recovery of the tester's
particular missing messages remain unverified. See
[the investigation](message-replay-loss-2026-10-27.md).

## 0.6.118 (141): safe model startup and combined relay authentication

When a background model cannot start, retain the complete synthetic backdrop
and fish until the camera/effect session resets. Do not retry failed native
graph construction on every frame: that failure path exhausted memory in an
emulator. Backgrounds remain on-device, with the reviewed SDK/model pins and
no-op reporting transport unchanged. The bundled model regression verifies
covered output across 60 frames with only one failed load attempt.

Includes the explicit room-relay account authentication from 0.6.117, previously
published as a targeted prerelease. Permission remains limited to the current
account session and foreground rooms; the person confirms the relay and npub.
No earlier refused messages are automatically resent.

The camera source passed 23 Android 15 ARM64 checks and a 45-minute synthetic
Android/browser media soak with 22 camera replacements and 22 ICE restarts.
The combined versioned APK has its own build, minified-release, upgrade,
signing and publication receipts. Emulator results do not establish live-person
cut-out quality, physical GrapheneOS performance, heat/battery, acoustic echo or
real Android/Linux relay delivery. See
[emulator qualification](emulator-camera-call-qualification.md) and
[relay authentication](reviews/2026-10-26-relay-account-authentication.md).

## 0.6.117 (140): explicit account authentication for room relays

An AUTH-only relay can allow a person's account while their KithMoot room
messages use separate device keys. Android now offers **Use signed-in account**
under Settings → Connections → Nostr relays, with confirmation of the exact
relay and public account identity. Permission applies to foreground rooms for
the current account session; sign-out, account replacement, process exit or
removing/disabling the relay clears it. Anonymous rooms never use it. The
matching relay must admit device-signed writes on an authenticated account's
connection. Earlier refused messages still need a retry; nothing is silently
resent. Verification and the remaining real-device gate are recorded in
`docs/reviews/2026-10-26-relay-account-authentication.md`.

## 0.6.116 (139): background cut-outs and animated fish without usage reporting

Restores the bundled MediaPipe Selfie Segmenter, with Google datatransport
excluded from both camera and QR dependencies. The existing local no-op
transport API remains the only logger transport. No Google Play service,
account or runtime model download is required. Model/SDK pins are verified
before release APK packaging, and both signing-lineage jobs exercise real
inference, the actual no-op logger and fish pixels in the minified APK.

The person is composited over the selected backdrop and reef animation.
Unavailable or invalid masks keep the whole backdrop covered, with fish still
moving when enabled. Old-camera results are rejected after a source change.
Avatar remains synthetic; tracked face masks are not enabled by this change.

The owner authorised an in-place Pixel update and camera check. Build/CI,
production signing, exact physical behaviour and publication retain separate
receipts; see `effects-no-telemetry.md` for the integration and review steps.

## 0.6.115 (138): isolate attachment image decoding

Authenticated PNG, JPEG, WebP and supported GIF attachments now decode in a
non-exported, permissionless isolated process. Only classified plaintext crosses
through bounded read-only shared memory; the room process receives bounded RGBA
frames. Attachment policy, GIF timing, exact-message retraction and Compose
bitmap ownership are covered by deterministic tests. Ambiguous zero-delay GIFs
fail closed, and there is no main-process decoder fallback.

PR #338 passed all 17 hosted jobs, including the minified-release native-load
and isolated-decoder gates on Android 13 and 15. Local Android 15 checks also
covered static viewing, gestures, GIF animation, retraction and close. The
versioned candidate has separate hosted CI, production signing and publication
gates. Physical GrapheneOS memory, process-death, active-call, accessibility and
external-viewer acceptance remains required; emulator evidence does not replace it.

## 0.6.114 (137): keep WebRTC native startup working in release builds

Opening a room in 0.6.113 could terminate the app while WebRTC loaded its
native library. R8 preserved `org.webrtc` but removed the JNI Zero helper
classes loaded by native code. This release preserves those helpers and adds
a native factory/source startup check to both minified-release signing-lineage
CI jobs. Release shrinking stays enabled; no dependency or camera runtime is
added.

The published 0.6.113 reproduces the failure in the new smoke test. A private
patched 0.6.113 passed the same test on the release emulator and in three fresh
processes on the physical Pixel, and the owner confirmed it worked. The
diagnosis and private handset update are recorded in
`2026-10-26-webrtc-jni-zero-release-crash.md`. The versioned 0.6.114 candidate
has separate hosted CI, signing, public-download and handset readback gates.
Other outstanding real-call, routing and transport acceptance remains separate.

## 0.6.113 (136): public call relay discovery and less repeated UI work

The owner directed consolidation into the still-unpublished 0.6.113 on
25 October 2026. The separate 0.6.114 candidate is superseded. Integrate the
audio/UI worker's committed changes and qualify the combined source before
building/signing and updating the production metadata. Earlier candidate
hashes and passing CI remain historical evidence for their exact revisions.

Settings, Connections can read signed adverts from the account's existing
Nostr read relays, with no sign-in, directory or shipped operator list.
The setting starts off. A selected relay can be checked without camera or
microphone permission, and its in-memory login reused at the next call.
Hand-entered relays and Spry take priority. Relay-only calls never go direct;
leave or lapse removes a discovered server and login from the engine.

The design, source review and regression evidence are in
`2026-10-25-public-call-relays-android.md` and
`2026-10-25-public-call-relays-review-fixes.md`. The latter retains the debug
build receipt; this versioned production candidate has separate hosted CI,
signing and publication gates. The shared-library compatibility keep rules qualified in 0.6.113 preserve
the APIs used by the existing instrumentation against the minified release.
Release minification remains enabled.

The owner authorised publication on 25 October 2026. Website privacy section
4.5 and the shared call-transport legal position must name Android 0.6.113,
its single-allocation check and its lack of a web-app identifier when shipped.
Physical no-Play GrapheneOS TLS hostname verification, real DNS refusal,
relay-only calls and dialog layout remain open. No device is touched by this
release task.

### Performance source evidence before the combined candidate

Release builds now use R8 and resource shrinking. The ARM64 APK falls from
73,889,551 to 64,748,274 bytes, a reduction of 9,141,277 bytes (12.4%). The
exact release's mapping file is retained for stack traces. Chat derivation,
reaction lookups and QR pixel updates avoid repeated work; duplicate stored
relay events are discarded by id before signature verification. Notification
refreshes skip unchanged foreground/reading state, room metadata and chat lists.

The merged performance source passed 2,640 app unit tests, 501 protocol tests,
lint and debug/release builds. QR device tests passed, and a debug-signed R8
release installed and rendered its start screen on an Android 35 emulator.
The final minified release also passed storage seeding, certificate rotation,
retained-account UI and old-signer rollback on that emulator. These are not
phone performance measurements: physical GrapheneOS acceptance, real-call
behaviour, thermal impact and other deep minified-app journeys remain open.
The versioned candidate needs its own hosted checks, production
signature/lineage verification and publication receipts before shipment.

## 0.6.111 (134): pair Spry once for conversations and groups

Open Spry on the node and approve **Pair with KithMoot**, then use the normal
Call button. The client stores its transport key in encrypted Android storage,
shares room-scoped access in the encrypted descriptor and renews independent
five-minute credentials. Private callers register signed peer cards with their
own paired node; a foreign advert cannot open another node's control relays or
probe its local addresses. Public HTTPS Spry remains supported.

The implementation merged in PR #325 after all 17 hosted jobs passed, including
the full verification suite and separate recovery, recording and signing-lineage
checks. The versioned release candidate has its own CI and signing gates.
An actual no-Play GrapheneOS audio/video call through the installed node bundle,
independent home broadband and a third participant's VPS being off remains an
explicit physical acceptance gate. This release work does not install onto a
phone or interrupt an existing call.

## 0.6.110 (133): call output routing and transport recovery

Call audio reapplies the existing headset/speaker choice when Android changes
its communication output or activates communication mode. Profile-1 calls now
restart native ICE after a sustained failed/disconnected transport, then
rebuild within a bounded retry budget if that restart does not recover.
Negotiation and wire formats remain compatible with existing clients.

The [investigation record](research/android-call-repair-20261024.md) separates
observed routing behaviour, targeted test results and the remaining gates.
These changes do not establish that severe echo or every connected-but-one-way
media case is fixed. The owner's current Pixel call is left running; physical
GrapheneOS speech, video and network-change acceptance remains open. Hosted
CI, production signing and publication require their own release receipts.

## 0.6.106 (129): Cloudflare STUN and group storage

Calls stop asking ForgeSworn's STUN (#316). `media/CallIceServers.kt` asks, in
order, the person's own STUN servers (`CallStunStore`, Keystore-encrypted and
no-backup like the call relay, plain `stun:` only, up to four), the STUN
listener of their own call relay, then the build's default from
`-Pkithmoot.defaultStun` (`stun:stun.l.google.com:19302,stun:stun.cloudflare.com:3478`; empty means none).
An unreadable saved setting stops the call with words saying where to fix it,
never falling back. Hide my IP asks no STUN. Same order as the web's
kithmoot #544. Checked on an emulator: Cloudflare returned a server-reflexive
candidate to libwebrtc.

Group storage reaches parity with the web's S5 (#315, kithmoot #522 and #532):
a room whose keeper lists storage nodes uses only those, with per-device
grants, signed-token reads and single-use delete tokens. Differences from the
web: a file waits as a chip rather than in an outbox, recordings are not
shared in a listed room yet, and https nodes only. Not tried against a real
keeper and node from a phone. No wire change.

## 0.6.105 (128): private call relay and update notice insets

Adds per-device authenticated TURN settings under Connections, using the
existing Keystore-encrypted no-backup store. Credentials are used only with
the explicitly saved addresses and never enter invitations. Relay-only calls
retain their no-direct-fallback policy. The update notice above Chats clears
the status bar and display cut-out; the header yields that inset while the
notice is visible.

The [full local validation record](evidence/private-call-relay-native-full-20261022.json)
covers both unit-test variants, protocol tests, both lint checks, both APK
builds and instrumented-test compilation before the version metadata change.
The [private relay record](evidence/private-call-relay-stall-20261022.json)
records deployed relay-only browser audio/video and authentication proof.
The 0.6.105 signed artefact, hosted CI, publication and physical GrapheneOS
acceptance have separate gates. No physical phone or real-friend call
acceptance is claimed here.

## 0.6.104 (127): files public first

Android matches the web's kithmoot #527 (#312). `session/FileDestination.kt`
ports the web's resolver and consent version 3 (`mode`, `disclosure` 3,
`origin`, `via`), with the web's tests: Nowhere, then a stored choice (a
`via: default` one only while it still names the default), then the default
behind the one-time notice. `pickChatFile` uploads to a chosen server at once,
holds an image behind `FileNoticeDialog` ("Upload to {host}"), or shows
`FilesOffLine`; a long paste going as a document follows the same rules (the
notice's button is Send). `WhereFilesGo` is both Settings › Privacy › Where
files go (`SettingsPage.FILES`) and a dialog in the room. Room info says where
files go; upload errors use the web's words (`describeUploadFailure`), with a
size check against the public server's limit. A ForgeSworn host is retired at
start-up whichever version wrote it, and refused. Recordings keep their
private-node flow. No own-server check before saving yet. No wire change.
Screens drawn by `FilesCaptureTest` on the M4 emulator. Not yet tried on a
handset or against a live server.

## 0.6.103 (126): reply quotes, no ForgeSworn call relay or file storage

Reply quotes (#309, kithmoot #506): replies sit in time order in a flat
stream with a quote of what they answer (`ReplyQuote`, `replyQuoteOf`, the
web's words: Message deleted, Original message not loaded); tapping a quote
scrolls to the original and rings it for two seconds. Reply is in a
message's dialog, the composer shows "Replying to …" with Stop replying, and
a reply carries `reply` and `thread` as the library's `chat.ts`
(`replyRefsFor`); a kept reply is never offered for editing. #310: ForgeSworn
stops running a call relay and file storage for the public (22 October 2026),
so `CallIceServers` asks `/turn` for nothing and the 40-minute renewal is gone;
a call gets STUN on ForgeSworn's host (kept by the owner), and the call screen
shows the web's `RELAY_MISSING_NOTICE` when a link fails with no relay
(`relayMissingNote`, `RoomState.callHasRelay`). `HIDE_IP_NO_RELAY` is the web's
`RELAY_ONLY_NO_RELAY` naming Android's setting. A stored ForgeSworn file server
is retired whichever version wrote it and refused when typed
(`chosenMediaStorage`, `FORGESWORN_STORAGE_CLOSED`), and a 404 or 410 on
opening a file reads "This file is no longer on {host}." (`goneFileNote`).
Also carries #307: a device keeps and sends its own chat envelope 2 messages
(writers stay off). Android still ignores a room link's own call servers (the
link's `i` field). No wire change. Unit tests, instrumented compile and lint
on the M4; reply screens drawn by `ReplyCaptureTest` on the M4 emulator. Not
yet tried on a handset.

## 0.6.102 (125): room notifications and timed mutes, chat envelope 2 reader and deletion

Calm shell stage 7 (#306, kithmoot #496): a room's own level
(`RoomNotifyMode`: Every message, Only mentions and replies, Nothing, Use my
default) and a timed mute (1 hour to 1 week) in `RoomNotificationSettings`
(prefs `kithmoot.room_notifications.v1`, keyed by room, wiped by
`RoomWipeStep.NOTIFICATION_SETTING`), with the default in
`ChatNoticeSettings.level`. One sheet from ⋮ › Notifications and a Chats
row's long press. `roomNotifyLevel` decides the open room's notices, the
background service's, the self-destruct heads-up and rings
(`IncomingCallRingCoordinator.ringingNow`: level Nothing never rings, as the
web). A muted room shows "Muted until …" in its header, a bell-off glyph and a
grey count on its row, and leaves the Chats count. Also carries #304: readers
for chat envelope 2 and one-time seal senders, and #305: a self-destruct
also finds this device's own envelope 2 messages by stream and deletes each
under its outer key (`ownEnvelope2Events`, `Nip09Deletion.deleteOwnEvents`
with `streams`). Android still writes envelope 1, so that pass finds nothing
yet. No wire change. Screens drawn by `MuteCaptureTest` on the M4 emulator.
Not yet tried on a handset or with a second device.

## 0.6.101 (124): Hide my IP address on calls, Untitled room, Somebody

The web's final stage 6 wording and its new privacy switch (#301, kithmoot
#499). `roomTitle` shows "Untitled room" for a room whose stored name is
blank or the "Room d0559f3c" fallback, and a private chat by the person or
"Private chat"; nameless people are `NAMELESS` in Room info, sender lines,
rename notes and screen titles, with an S initial (`personInitial`). Settings
› Privacy › Calls › Hide my IP address on calls (`HIDE_IP_ON_CALLS`, off):
the engine is built with `CallIceServers.resolveRelayOnly()` (TURN alone)
and `iceTransportsType = RELAY`; no relay means `HIDE_IP_NO_RELAY` and no
engine, never a direct fallback. Every engine refreshes its TURN credential
every 40 minutes (`ICE_REFRESH_MS`, as the web), keeping the last good list
on failure. No wire change. Unit tests ran on the M4; on the M4 emulator the
switch built a relay-only engine (one TURN server). A relay-only call
between two devices is not yet observed. Also carries #302 (relay.ditto.pub
replaces relay.nostr.net, dead since 21 October, among the defaults, as the
web's public-relays.json) and #300 (Signet sign-in names relay.primal.net,
then nostr.oxtr.dev).

## 0.6.100 (123): invite to a room, door words, new default relays

Calm shell stage 6 (#297): every new string is in `ui/InvitationWords.kt`.
The ask-first door (`GuestAdmissionDialog`) uses the web's ask-first words.
In-chat invitation cards say "X invited you to a room" with Accept; the
room's name is inside the sealed link, opened only on Accept, so only the
sender's own card names it. Nameless senders are "Somebody". The sender
path seals a saved room's link with `sealInvite` and sends it through
`RoomSession.sendInviteConfirmed(invite, roomInviteText())`, the web's
envelope and fallback text; from People it rides in the private chat with
the contact. Only persistent, shareable group rooms on the Internet under
the same account are offered, and blocks are checked before sealing and
before sending. New default relays (#298, the Android half of kithmoot
#498): `relay/PublicRelays.kt` mirrors the web's `data/public-relays.json`,
checked byte for byte in a test. No wire change. Unit tests ran on the M4;
GuestAdmissionUiTest and InviteCaptureTest passed on the M4 emulator. Not
yet observed on a device, and no invite yet sent between two devices.

## 0.6.99 (122): Decline and block, no suggested file server

Decline and block (#294), kept on this phone as on the web (kithmoot #488):
`DeviceBlocks` holds the account's blocks in its encrypted contact vault
(purpose "blocks"), never on the Nostr mute list, and the sender is never
told. A block drops the person's contact invitations, refuses their
requests to join a room unanswered (`TemporaryRoomAdmissionDesk.blocked`),
and refuses a new private chat; People leaves them out. Settings › Privacy
lists them under "Blocked on this phone" with Unblock. The image dialog no
longer pre-fills ForgeSworn's file server (#295, as kithmoot #489): it starts
empty, offers `PUBLIC_FILE_SERVERS`, and a version 1 consent to a ForgeSworn host
is retired with a one-off notice. No wire change. Unit tests ran on the M4;
ShellCaptureTest passed on the M4 emulator. Not yet observed on a device.

## 0.6.98 (121): ring window, same-name keys, Effects headings

Follow-ups from the web's calm shell stage 5 review. A call rings (in-app
banner, Telecom or notification) until 60 s after its start (`since`, from
the room's presence or the call bell), and a call older than that never
rings and is marked handled; a call with no known start keeps the 45 s
timeout. `ringSecondsFor` ports the web's `ringBannerSeconds`. The short key
(`shortNpub`, identical to the web's) shows only when two people in the
room claim the same name, trimmed and ignoring case; self is never keyed and
a nameless person stays "Somebody". An unresolved bell caller is "Somebody".
Effects headings follow the web. No wire change. Unit tests ran on the M4;
CallScreenUiTest, CallIdentityUiTest and ShellCaptureTest passed on the M4
emulator. Telecom ringing is not provable on the emulator; not yet observed
on a device.

## 0.6.97 (120): room bar, Room info and the call, as on the web

Stages 3 to 5 of the calm shell redesign, in step with the web and desktop
apps (#290, #291, #292). Stage 3: the room header (name, presence line,
Call, Search in room, a ⋮ menu in the web's groups), Chat and Board tabs, a
call banner with Join and an on-call bar with Mute, Return and Leave, and an
empty-room block with Share invite link and Show QR code. Stage 4: Room info
replaces the details sheet as a full-screen page with subpages, and three
Settings names follow the web. Stage 5: the call bar is Mute, Camera, Chat,
More and Leave; More holds Effects, Layout, Mirror my view, Record call and
Invite people; the ring banner and incoming-call screen name the caller and
the room; tiles never show a key ("Somebody"); the first unmute with an
agent present asks before agents may hear. Also #289: invitation times read
like the web's. No wire change. Unit tests and the stage 3 to 5 instrumented
tests ran on the M4 emulator; CI ran on each PR. ShellCaptureTest screens
were reviewed by the owner on the emulator, not yet on a device.

## 0.6.96 (119): Chats, People and Boards shell

Stage 2 of the calm shell redesign, with People, in step with the web and
desktop apps. A bottom bar (a rail on medium and expanded widths) holds
Chats, People and Boards. Chats gains filter chips, a New sheet and
received invitations at the top. People lists Signet contacts and contact
cards, then the account's own kind 3 follow list, A to Z, with Message,
Voice and Video. The follow list and its names are fetched only while
public profiles are on; the contact relay-list lookup for a private chat
asks the public profile relays only under the same switch (D9). Who may be
reached widens to a granted contact or anyone followed, with a Signet block
always winning. Signet linking offers opt-in boxes for tiers and check
status. Invite to a room is web-only for now. The room screen is unchanged
(stage 3). Unit tests ran on the M4; ShellCaptureTest screens were
reviewed by the owner on the emulator, not yet on a device.

## 0.6.95 (118): visible sending, composer clears after Send

Testers reported that a message stayed in the box after one press of Send, so
it looked unsent. The composer cleared only when its text still matched what
was sent exactly, so a keyboard commit (an autocorrection) landing as Send was
pressed left the sent text behind. It now clears once the message is kept,
unless an emoji or restored pending message was put in deliberately meanwhile.
While a message goes, Send shows a still hourglass (an endless spinner kept
Compose from idling through long uploads), the field is read-only, and after
a second a line says there is no need to press Send again. Also carries the
Keeper receiver contention fix (#287). Unit tests, lint and the emulator
suites ran in CI; not yet checked on a device.

## 0.6.94 (117): long pastes sent as encrypted documents

The composer dropped any paste over the 2,000 character chat limit without a
word, so testers could not paste long text. A long paste is now taken whole
and sent as the web client sends it: the full text uploads as an encrypted
text/plain document through the image storage server, consent and cleanup
ledger (8 MiB at most), and the message carries a 600 character preview and
the document. Without a chosen storage server, or in an anonymous room,
nothing is sent and the composer says why. The chat limit and the receive
check are unchanged. Android also opens text documents from other clients.
Unit tests, lint and the emulator suites ran in CI; the upload and viewer are
not yet checked on a device.

## 0.6.93 (116): calm chat screen, web room invitations

Stages 0 and 1 of the calm shell redesign (#277), in step with the web and
desktop apps. One token set on the logo colours, with body text at 7:1 or
better and muted text above 6:1; a `KithMootTokens` set covers my bubble,
others' bubble, the agent ink, ok and the amber countdown stage. Messages
from one sender within five minutes on one day form a run: one name, 2 dp
between bubbles, the avatar at the end and reactions below. Agents carry an
outlined "Agent" pill that TalkBack reads. The composer is one row of 48 dp
controls on one centre line. The back arrow was mislabelled "Leave room" and
is now "Back to chats". With high contrast text on, muted and outline
colours strengthen and bubbles gain a 1 dp boundary.

Room invitations sent from the web client now open (#276): an opened link
is sorted by its policy, so an ordinary persistent room joins as a room and
only the exact pair's two-member room is a private conversation.

CI passed unit tests, lint and the emulator suites, and `CalmChatCaptureTest`
rendered the chat pane in both themes at system font scale 1.0 and 2.0.
Not yet checked on a device: TalkBack order, high contrast text, and the
signer path of opening a web room invitation.

## 0.6.92 (115): WebRTC echo cancelling, quiet replies rolled back

Calls used the handset's built-in echo canceller and noise suppressor, and a
phone that reports a built-in canceller turns WebRTC's AEC3 off. On the
loudspeaker a call defaults to, listeners heard themselves back as heavy
reverb. The audio device module now declines both built-in effects, so AEC3
and WebRTC's noise suppressor run instead; the webrtc-sdk m144 factory builds
its default audio processing module when none is supplied.

A call across Android, Mac and Linux lost sound and screen shares on 18
October, the first day every client ran 0.6.90's quieter automatic replies
(#270). They are rolled back (#274) while that is investigated; this is not
a confirmed cause. Unit tests, lint and the emulator suites passed in CI; the
audible result and the call behaviour are not yet checked on a device.

## 0.6.90 (113): quieter automatic replies

Duplicate and stale call signals, epoch recovery answers and refusals, and
fresh keeper admission answers each told a watcher within milliseconds that
the phone was awake. They now wait a random interval within per-device and
global budgets, matching the web and desktop apps (#270). Unit tests, lint
and the emulator suites passed in CI; not yet checked on a device.

## 0.6.89 (112): signed-out relay choices survive a restart

Signed out, relay settings saved read and write flags that nothing read
back, so a restart made every relay read-write and dropped unticked ones.
Cold start now restores them while they still match the saved relay list
(#267). Unit tests and lint passed in CI; not yet checked on a device.

## 0.6.88 (111): join links open the app

Join links on kithmoot.forgesworn.dev and kithmoot.app are verified app
links, checked against the assetlinks.json both sites publish for the
release certificate, so on Android 12 and later a tapped invitation opens
the app instead of the browser. Android checks at install or update; if the
check fails, links fall back to the browser and its Open in app button.
Also carries the steadier call tiles and compact record control from #263.

Lint passed for debug and release, and the built manifest carries the
verified filter for both hosts. Verification on a device
(`adb shell pm get-app-links dev.forgesworn.kithmoot`) is recorded after
the site deploy.

## 0.6.87 (110): relay order and delivery evidence

Settings can move a relay up or down, as the web client does; the order
decides which relays a room link carries when it can name only some. After a
relay accepts a stored kind, the app asks for that event back once per kind
per connection; a relay that answers without it is shown as not keeping chat
and counted as needing attention. A refused or timed-out check proves nothing
and is retried. A refused read stays on show while another read on the same
relay is answered, and refused writes are described by their NIP-01 reason. A
keeper inbox relay that caps pages below 64 is now paged back to older
requests instead of restarting its scan after one page.

Unit tests cover each change. The order row was checked on an emulator at
standard and 130% text. Behaviour against real relays that silently drop
stored events has not been observed outside tests.

## 0.6.86 (109): private conversations from Signet contacts

Find an authorised Signet contact from Home or a room and choose Message to
create or reopen a two-person conversation, with existing chat, calls and
collaboration. Contact access uses a separate confirmed Signet directory grant.
Encrypted account invitations can reach a recipient who has no shared room and
opens KithMoot later, while the sender is offline. Open remains deliberate;
media stays off. Retry preserves the exact retained invitation and rechecks
account and blocks before delivery. A fresh confirmed grant replaces revoked
directory state while retaining known blocks until its new projection arrives.

Browser/native invitation fixtures and separate installed/browser journeys are
automated. Initial invitations are read while the account is open; existing
joined-room background call/message listeners are preserved. Real Signet owner
approval, physical signer acceptance and a full installed browser-to-native
room journey remain separate gates. This is invitation transport into KithMoot
rooms, not ordinary NIP-17 chat interoperability. Signed/public artefacts are
verified separately from this source release preparation.

## 0.6.84 (107): recording Save and cancellation recovery

Recording Save failures appear in the Recording ready dialog and retain the
export for another attempt. Cancelling the Android document picker also retains
the export. Local audio/video recording and Save need no storage node; encrypted
Upload to an explicitly selected private node and Send remain separate actions.

Original recording cancellation survives leaving the room. An unconfirmed
cancellation offers Retry cancellation using the retained original request;
pending and confirmed cancellations cannot submit the recording again. Neither
room reopening nor process restart automatically retries Send or Upload.

Short audio/video Downloads exports passed on the physical Pixel using an
earlier diagnostic build. The original long recording still requires Stop and
Save after owner unlock. Current hosted qualification, original-node lost-reply
recovery and the remaining physical/product checks are tracked in
[native-recording.md](native-recording.md). The guarded delegated recording Send
adapter is enabled in the candidate after actual SDK rekey/withdrawal
qualification against corrected Bothy. Final-source and physical gates remain
pending. This is release preparation; no signed
0.6.84 APK or public publication is claimed.

## 0.6.83 (106): durable native invitation recovery

Native invitation replacement retains its exact original messages, spending
and generation across interrupted writes and process death. Room entry checks
the encrypted source, receiver, courier and saved-room reference before opening
routes. Missing or damaged state refuses entry; sharing uses the verified
current invitation after replacement.

Encrypted storage transactions serialize access to the same path. Saved-room
refreshes publish only their current observation, and accepted artwork updates
retain their order when the UI displays them. The existing recording, guest
admission, artwork and native recovery assertions and deadlines are preserved.

The integrated 0.6.82 source and PR #256 each pass all sixteen CI jobs with
actual reports inspected, including the original 206 ordinary cases, 15 cold
recoveries, 55 strict storage fault rows and both full-size slow recording
transfer profiles. This version bump requires its own final-source checks,
production signature/lineage verification and publication receipts before
claiming shipment. Physical Pixel/iPhone, BLE/RF, remote participants, complete
offline cold admission and independent security review remain open.

## 0.6.81 (104): private room and project artwork, invitation review

Authorised room/project editors crop, preview, replace and remove artwork.
Artwork travels in encrypted room controls or account project companions,
without arbitrary remote-image requests. Room overrides, project inheritance
and removals retain their authority and epoch checks. Headers, saved-room rows,
project navigation and the originating-call label show the applicable artwork;
browsing another project cannot relabel an active call.

Known persistent-project invitations open a deliberate review screen using
only the current account's joined directory. Reviewing does not fetch the
invitation or create membership. Open room checks the reviewed account,
project and authenticated room before saving; cancellation, changed account,
withdrawn project access and a mismatched room prevent late entry. Unknown
links do not gain guessed project branding. Guest camera/microphone checks
stay local and stop before admission; room media remains separate.

This release also retains the relay-echo rekey recovery repair and the existing
repeat-send, activity-time and authenticated admission fixes. Android call
capture/export, independent browser/native replacement-device artwork recovery
and unfamiliar-person physical acceptance remain open.

This is release preparation. Exact-head hosted checks, the production-signed
APK, website/GitHub/Zapstore publication and physical-phone acceptance are
separate gates; this source section does not claim shipment.

## 0.6.80 (103): authenticated admission decisions

Temporary-room admission verifies a signed account proof before treating an
invited account as eligible for automatic entry. An unproved account claim
still needs a host decision. Requests show the device and distinguish available
account evidence, keeping duplicate names separate.

Decline sends an authenticated, encrypted refusal bound to the exact guest
request and current root or delegated responder. Host cards wait for relay
acknowledgement; a failed decision retains its immutable signed reply for Retry
and offers a separate local Dismiss. A cancelled or stale decision cannot write
through a delayed connection. Guests authenticate a refusal before ending their
wait; it carries no room secret or new admission authority. Older guests ignore
this new refusal envelope and retain their bounded wait.

This release retains the repeat-tap send guard and conversation activity fix.
Android guest device preview, anonymous temporary-meeting creation, complete
background admission and unfamiliar-person physical acceptance remain open.
Signing, public GitHub/website/Zapstore delivery and physical installation are
separate gates; this source section does not claim publication.

## 0.6.79 (102): conversation activity follows messages

Opening or reading a room no longer changes its activity time or moves it to
recent rooms. The list uses the latest readable message, including your own
messages, and keeps unknown history visible under Other rooms with a blank
time. Activity receipts stay encrypted and are scoped to the selected account
and this device; reading and notification cursors remain independent.

Qualified before the version bump: 401 protocol and 1,904 app unit tests,
debug/release lint and builds, and all 26 home-screen emulator cases. Hosted
recovery and both Android 13/15 signing-lineage checks passed on the exact
conversation change. This section does not claim a signed APK, publication or
physical-phone acceptance; those require the release receipts.

<!-- Room opening follow-up: rekey replay completion from every configured read relay releases the existing 1.5-second settling wait only after the ordered collector checks the replayed events. Silent/unsupported transports keep the previous timeout. Opening labels use the in-memory home summary rather than validating the vault on the UI thread. Focused RelayPoolTest, LeftEpochTest and RoomSessionTest passed after recompiling the interface-dependent fixtures. -->

## 0.6.78 (101): prevent repeated taps from submitting the same draft

Send claims the composer immediately while the draft is signed and retained.
Rapid repeat taps cannot create separate encrypted messages for that draft.
For durable rooms it becomes available again as soon as the message is safely
kept on this phone; the next draft can queue while relay confirmation waits.
A retention failure keeps the draft and releases Send. Completing an older
publication cannot release the guard belonging to a newer submission.
Intentional repeated text remains possible as a new draft.

The real view-model regression uses a disposable emulator, encrypted outbox
and loopback relay with acknowledgements withheld. Four taps retain one draft;
a different draft queues before confirmation. Empty submission and intentional
repeated text remain usable. Version 64 and 77 share the previous unguarded
retention path. Public signed APK and physical acceptance require separate
release proof; this section does not claim shipment.

## 0.6.77 (100): Inbox and work across retained rooms

Inbox and All work open from home and the room header. They show canonical
tasks, decisions and human mentions/replies from rooms deliberately opened as
the current account, with project filters and exact originating task/message
navigation. Activity readers have no signer, presence publication or writable
task journal. Changed access, authority epochs and closure drop their view;
dismissal or backgrounding cancels observation. Signed decisions remain in the
origin room. Existing drafts and the call visitor/dock are preserved by the UI.

The source and emulator journey is recorded in
[Native Inbox and Work](workspace-inbox.md). A combined signed-project/call
journey, physical-phone acceptance, fresh-device summaries, older history,
representative performance/battery and live execution remain open. This version
also retains the independently merged native keeper journal foundations; those
remain separate from foreground room creation and hosting attachment.

Signed APK, public channels and physical/store-client acceptance require
separate publication evidence. This version section does not claim shipment.

## 0.6.76 (99): named call recording warnings

The room banner, late-join warning and call dock identify the recorder and the
chosen capture: audio, gallery video, speaker video or a screen share with
camera. Signed details are bound to the room, recording id and version; details
alone never start or stop the warning. Older clients and incomplete notices keep
the broad audio/video warning. The active call device advertises notice support
independently of other idle devices belonging to the same person.

Android capture and export remain unavailable. Saved or shared recordings are
not erased when a temporary room ends. Source checks, the exact signed APK,
public channels and physical-phone acceptance are recorded separately; this
version section does not claim publication or installation.

## 0.6.75 (98): acted Donkey GIFs

The local GIF catalogue adds Donkey laugh, Donkey facepalm and Donkey Bitcoin alongside Coffee. Each acted Blender loop has a matching 512-pixel PNG for reduced motion; all 27 still images are available in Stickers. GIF search suggests Donkey, laugh, Bitcoin and coffee, and the tray reports the available animation count. The original 24 reaction shortcodes and hidden legacy GIF files remain unchanged.

The native catalogue and its exact reference digests are generated from the reviewed web catalogue. Built-in artwork continues to travel as tiny encrypted catalogue references, without uploads, remote image requests or storage consent. Unknown artwork retains readable text. Own files keep their existing encrypted attachment flow.

## 0.6.74 (97): familiar ForgeMoji and an animated character pilot

The chat composer opens a local artwork tray with Emoji, Stickers and GIFs tabs. Familiar, ForgeSworn, character, full Unicode and unlocked 600 collections browse horizontally; recent choices stay on this phone and respect the member unlock. The compact hand-colour menu preserves all six choices. Search opens the keyboard only when requested, emoji insertion keeps the tray and draft open, and close/back returns to the composer. Constrained landscape keyboard search uses a compact search row with visible results while retaining the draft. Larger media previews require Add to message, then an explicit Send. Built-in artwork is staged as a small encrypted catalogue reference, so sending it never uploads its already bundled file or asks for shared storage consent.

The default emoji picker uses ForgeMoji 0.1.2 by TheCryptoDonkey: 133 meanings with 163 original images, including yellow hands, all five human skin tones, the orange donkey and the public sacred stone. Familiar, ForgeSworn, Characters and More emoji are separate choices; the full Unicode catalogue stays searchable, with flags omitted from the picker. Selected hand colour survives reopening the picker and applies to quick reactions. Familiar choices include the black spider and Bitcoin symbol; nine known ForgeSworn brand codes live in their own section. Messages and reactions send ordinary Unicode or explicitly known brand codes, display packaged artwork where available and retain their exact original text for copying. Unsupported Unicode sequences and emoji inside web links stay intact. Existing character shortcodes and the picker-only Nostr member unlock remain supported.

The GIF picker now offers the six-second, 512-pixel Blender coffee animation, with a rendered still when system animation is disabled. The 23 earlier simple moving GIFs are removed from the picker. All 24 original stickers remain available. Search, images, previews and received built-in references use APK resources without graphics-provider requests. References name the known pack, artwork id, kind and exact file digest inside the existing room ciphertext. Unknown packs or mismatched digests stay readable without a remote fallback. Generated compatibility titles are hidden only when all referenced artwork resolves; typed captions remain. Confirmed-message edits replace their artwork. Pending artwork messages retain their exact ciphertext for retry and can be cancelled, but their text-only outbox editor is disabled to preserve the reference. Built-in artwork works offline and in quiet/Tor-only rooms; own files retain the encrypted attachment upload and explicit storage-consent flow.

ForgeMoji assets and their licence are pinned to source `c9f53357de24fff682e8a234af183406a57757a6` in the bundled manifest. Unit, build, signed publication and physical-phone evidence are recorded separately at delivery.

## 0.6.73 (96): original artwork without a third-party catalogue

The emoji picker starts with 24 original KithMoot reactions. Standard emoji remain available through search or the Standard emoji button; flags are omitted from the picker. The separate Nostr member pack still unlocks only its picker, while all recipients can see sent artwork.

The GIF/sticker picker ships 24 original transparent stickers and 24 real looping reaction GIFs with meme captions. Search and animated previews run locally using APK assets. No Wikimedia, Tenor or Giphy search, thumbnail, download or tracking requests are made. Selected artwork goes through the existing encrypted attachment flow and storage consent, without adding attribution links to the draft.

Original artwork was generated with gpt-image-2.5-sunburst. Native and web installers contain the same artwork. Automated, signed/public and physical acceptance evidence are recorded separately at delivery.

## 0.6.70 (93): richer chat media and participant details

Sender names open a profile card with copy actions for npub and self-reported NIP-05 addresses. Available peers can start a private conversation from that card. Full Unicode 16 emoji and reactions are searchable; the quick palette stays available and reaction chips sit across the bubble edge.

The composer offers own images/GIFs and an explicit Wikimedia Commons catalogue search with thumbnails and licence attribution. Files are encrypted locally into the shared FSWNENC2 format, uploaded only after storage consent, and carried in encrypted room messages. Failed/staged uploads and uploads from wiped rooms keep narrowly scoped, encrypted delete permissions until the host confirms absence. Cleanup runs while the app or enabled background listener is running. Incoming images download only after a tap; the viewer now plays animated GIF frames.

The 600 member pack uses original gpt-image-2.5-sunburst artwork. A fresh unpublished Nostr signer proof unlocks the picker after checking the public member registry. Received stickers and reactions remain visible to everyone; the gate does not hide received content or grant room access.

Validation: 46 focused native unit tests passed, and native ciphertext opened in the independent TypeScript reader. An owned Android emulator displayed both frames of a web-encrypted GIF. Final release CI, signed publication and production handset acceptance are recorded separately.

## 0.6.69 (92): private chat pictures and room lifetime controls

Private chat rows use the other member's verified kind-0 picture, including before the room is opened. The existing public-profile switch controls lookups and image loading; anonymous rooms and rooms belonging to another signed-in account are excluded. MySignet contact photos await its contact API.

Choose a duration offers days, hours and minutes, an end-time preview and the existing self-destruct/read-only choice. Zero is refused and the protocol's 30-day maximum is enforced. The KithMoot home title is an accessible start-page button.

Validation: focused peer/account-boundary and custom-deadline unit tests pass. The installed emulator's slider journey passes, including zero refusal, combined units and the maximum. Physical avatar acceptance and public publication are recorded separately.

# Android release signing and device acceptance

## 0.6.68: create projects and add existing rooms

Version code 91 makes Projects reachable even before signing in or saving a room, with a direct Sign in action. New project opens a draft while connection is pending; saving still requires the verified project history and signer to be ready, and the editor explains that requirement.

The home room menu now opens the shared-project chooser. Choose an existing project you own or create one, with the selected room preselected and existing people, agents and invitations preserved. Device-only filing is separately labelled Group on this phone. Temporary rooms and rooms opened with another identity are still excluded from sharing through the account.

Both installed-app shared-project journeys passed on a disposable API 35 emulator, including creating an empty project with a person and agent, adding a room from home, preserving membership and verifying the room was not merely assigned a local group. Physical-phone confirmation remains outstanding.

## Timed expiry and restart acceptance (8 October 2026)

`RoomDestructJourneyUiTest` exercises the installed app's real activity, view model, encrypted saved identity, WebSocket relay and expiry clock. A synthetic room sends signed chat, learns a short deadline while open, shows the final countdown, then expires without calling the destructor from the test. The journey checks that the visible success burst follows saved-room deletion, that the device requests deletion of its own chat, and that the background inbox and pending outbox are cleared.

The recovery-emulator script force-stops the app between the expiry and restart checks. A different process must find the room and message stores empty and retain the same anonymous tombstone. Screenshots record the final countdown, the actual cleanup burst and the reopened home screen. Both whole-app checks passed on a disposable API 35 emulator; the phone-sized browser and desktop layout also passed timed expiry and reopening checks against the offline relay. This adds acceptance coverage without changing the 0.6.67 application. Confirmation on a physical phone remains outstanding.

## 0.6.67: keep the countdown inside an open room

Version code 90 makes every open room follow committed changes to its saved deadline, including the separate chat instance beside a call. Previously the home list could learn an expiry while the open room kept its older state and showed no countdown. The live session adopts the earlier deadline too; a later update cannot extend it or undo self-destruction.

An installed-app regression test reproduced the missing countdown before the fix. Both opening an already-dated room and learning its deadline while it is open now pass through the real activity and view model, checking Chat, Work and Call. The five countdown and destruction-effect component tests pass too. Physical-phone confirmation remains outstanding.

## 0.6.66: room expiry and destruction visuals

Version code 89 fixes an older saved room masking the expiry in a newer account bookmark. A matching account, invitation and room secret are required before the phone learns the deadline, which cannot be extended or have self-destruction removed by a stale bookmark. Already-open rooms learn the deadline too.

The prominent countdown stays visible during calls, with a ticking clock, burning fuse and final-minute warning. A brief ring and spark burst appears only after successful local cleanup; reduced motion uses static confirmation. Relay deletion still depends on relay behaviour and cannot erase copies another person kept.

Before rebasing onto the latest inbox-auth and revocation changes, 1,538 app unit tests, five disposable-emulator UI tests, debug/release lint and debug APK builds passed. Release CI and the signed publication must be verified independently. The countdown and actual expiry on a physical phone remain to be checked.

The public website currently offers production-signed 0.6.7 (30), Android 13 or later. Signing, publication and physical acceptance are recorded separately.

## 0.6.20 home is your rooms

The start screen leads with your rooms, newest activity first, in the web client's layout: "Untitled room" for rooms nobody named, "From your other devices" on rooms that came from your account, Projects and Open an invite link beneath, and a New room button. Settings moved off the start screen into its own screen. `HomeScreenUiTest` now runs in `check-recovery-emulator.sh`. From kithmoot-android #98 and #99.

Published on 27 September 2026 from `fd39aa2`: owner-signed on the M4 with the production key and lineage, APK SHA-256 `981cc66c8f6a7b0c03928f7c0428135135940267a3e5a4864fba96fe7b689d70`, certificate `135bcabf…`, lineage `0ccf5ece…`. `app/build/kotlin` and `app/build/tmp/kotlin-classes` were cleared before signing. Passed the web repository's publication verifier, offered as GitHub pre-release `v0.6.20`, and on the website from kithmoot #183. Installed in place over 0.6.19 on the Pixel 10 Pro XL (first-install time preserved, launched on the new rooms list).

## 0.6.19 remote video after answering, Speaking line

After Android answers an offer, the browser's tracks are marked receiving once the local answer is applied, so a web or desktop peer's video no longer stays blank on the phone until they rejoin; pinned by `nativeMarksBrowserTracksReceivingAfterAnsweringOnly`. The "Speaking:" line leaves out yourself and sits at the bottom of the call above the controls instead of behind the camera. From kithmoot-android #94 and #95.

Published on 26 September 2026 from `dddd075`: owner-signed on the M4 with the production key and lineage, APK SHA-256 `1669891e5b1ae0e2df5b2f4abba550efd53227eb2d0db59f54972f28a7bd0878`, certificate `135bcabf…`, lineage `0ccf5ece…`. `app/build/kotlin` was cleared before signing. Passed the web repository's publication verifier, offered as GitHub pre-release `v0.6.19`, and on the website from kithmoot #180. Installed in place over 0.6.18 on the Pixel 10 Pro XL.

## 0.6.18 call bell on the current key

The background call bell listener derives its key through `activeEpochFor`, shared with `RoomViewModel`, so a rekeyed room keeps ringing; REMOVED, CLOSED and anonymous (Tor-only) rooms are not watched. The listener opens one subscription per relay (`RelayPool.subscribe(filters, only)`), so a relay learns only the day tags of rooms that list it, and the filter is rebuilt on every reconnect. The legacy mention reader recognises `@all` and `@everyone`. From kithmoot-android #91.

Published on 26 September 2026 from `87dccd6`: owner-signed on the M4 with the production key and lineage, APK SHA-256 `68c23f332948dd51f30fc05d5172478b84eb37038a09f6903371bd212afc327b`, certificate `135bcabf…`, lineage `0ccf5ece…`. `app/build/kotlin` was cleared before signing. Passed the web repository's publication verifier, offered as GitHub pre-release `v0.6.18`, and on the website from kithmoot #176. Installed in place over 0.6.17 on the Pixel 10 Pro XL; account and rooms intact.

## 0.6.17 answer straight in

Answer (notification, lock screen, `IncomingCallActivity` or the in-room ring banner) joins with the microphone live and the camera off, like a phone call; `joinCall(micOn = true)` carries it through a remembered join. RECORD_AUDIO is asked for as part of answering and a refusal joins muted. Manual joins keep the mic-off default. The call screen shows one plain "Speaking: A, B" line, held about a second, with no live-region semantics.

Published on 26 September 2026 from `a09ae4a`: owner-signed on the M4 with the production key and lineage, APK SHA-256 `1485d0a9940af128067de31cbd915f6684b847bddecb156b58c1091bf6651df2`, certificate `135bcabf…`, lineage `0ccf5ece…`. `app/build/kotlin` was cleared before signing. Passed the web repository's publication verifier, offered as GitHub pre-release `v0.6.17`, and on the website from kithmoot #172. Not yet installed on a handset: the Pixel was not attached to the M4 at release time.

## 0.6.16 calls ring like a phone

Incoming calls ring with a CallStyle notification (Answer, Decline, full-screen where Android allows), including while the app is closed, through `BackgroundCallListenerService`: a foreground service holding one relay pool that subscribes only to kind 1464 call bells for the saved rooms' day tags, with a 90 s background ping. On by default; the battery exemption is asked once, after the first call ends. Answering joins with microphone and camera off. The call screen is Signal-style: the other person full screen, a draggable self-view, controls that fade unless a screen reader is on.

Published on 25 September 2026 from `467f175`: owner-signed on the M4 with the production key and lineage (v3 only), APK SHA-256 `d4292226c40fe9a77dad20f162fdbdfbd795e3c57abb1775380acde89d769b19`, certificate `135bcabf…`, lineage `0ccf5ece…`. `app/build/kotlin` and `app/build/tmp/kotlin-classes` were cleared before signing. Passed the web repository's publication verifier, installed in place over 0.6.15 on the owner's Pixel 10 Pro XL (first-install time preserved, launched without a crash, the listener service running in the foreground), offered as GitHub pre-release `v0.6.16`, and on the website from kithmoot #169. Not yet checked on a handset: a ring reaching a locked phone after long Doze, and battery use over a day with the listener on.

## 0.6.15 a silent relay no longer stalls ordinary reads

Version code 38. Stored reads that do not decide anything, namely the
account relay list timestamp, room bookmarks, agent action discovery and
quiet gift-wrap backfill, now settle three seconds after the first relay
finishes instead of waiting fifteen for every relay and failing. Admission,
rosters, profile edits, shared projects and the assignment journal still
need every relay. The operator-run relay leaves the defaults; nostr.mom
takes its place, matching the web client. The per-peer media log now reports
audio's own counters (packets, loss, samples, concealment and packets sent),
where before every audio line read frames=0. No wire change.

Published on 25 September 2026 from `31c7555`: owner-signed on the M4 with the production key and lineage (v3 only), APK SHA-256 `4315aa0877ed613937aa9bfda98738d9b5d764a85d6bed16c055e7727620e94c`, certificate `135bcabf…`, lineage `0ccf5ece…`. The first signing attempt failed one unit test with an AbstractMethodError: Kotlin 2.0 incremental compilation had not rebuilt a test fake after `queryAvailable` gained a default body on `RoomTransport`. Clearing `app/build/kotlin` and `app/build/tmp/kotlin-classes` fixed it, and the release classes were checked to carry the method in every implementer. Passed the web repository's publication verifier, installed in place over 0.6.14 on the owner's Pixel 10 Pro XL (first-install time preserved, launched without a crash), offered as GitHub pre-release `v0.6.15`, and on the website from kithmoot #162 (site release 20260925T132552Z, live download hash checked).

## 0.6.14 a call survives a bad relay

Version code 37. A call on Android no longer drops when one of the room's
relays hangs. The session swept a device out of the roster once its
heartbeats stopped arriving and the engine then closed its call, even with
media flowing; on 25 September a hung relay.primal.net did exactly that to
a working three-way call. As the web client has done since 2 September, a
device whose connection reads connected is kept, and presence is timed from
arrival rather than from the sender's clock. A relay that accepts the
connection and never answers the upgrade is now abandoned after thirty
seconds and retried, where before it sat on Connecting for good. The engine
logs each link it closes and the state it was in. No wire change.

Published on 25 September 2026 from `ce54e03`: owner-signed on the M4 with the production key and lineage (v3 only), APK SHA-256 `630c1b0e7d837930f9afd3849a4c2fbb2fbd74f4f72f76c2054e2be7dca1ccca`, certificate `135bcabf…`, lineage `0ccf5ece…`. Passed the web repository's publication verifier, installed in place over 0.6.13 on the owner's Pixel 10 Pro XL (version 37 reported, first-install time preserved, launched to the rooms list with the account intact), offered as GitHub pre-release `v0.6.14`, and on the website from kithmoot #158 (site release 20260925T113450Z, live download hash checked). A call through a hung relay on a handset is the check that remains.

## 0.6.13 four things the web client already did

Version code 36. Brings Android level with the web client on four points.
Mirror my view, in Room details, turns off the mirrored self-view for this
device, including your other device's camera seen here; what the room
receives is never flipped (kithmoot `f7d30e3`). Remove from this phone is no
longer offered for a docked call's own room, which would strand the call
(kithmoot `296fd89`; the rooms list already offered it for every room). After
eight seconds of opening a room, or of waiting for the last one to close, the
rooms screen offers Stop and go back to your rooms, which cancels the entry
and closes anything half-opened without showing it (kithmoot `d7edcd9`). The
screen-share viewer gains Clear marks, sending the web's `clear` operation,
and drops sub-0.2% finger jitter from strokes as the web viewer does. No wire
change: strokes and clears were already accepted by both clients.

Not yet checked on a handset.

Published on 23 September 2026 from `931fedf`: owner-signed on the M4 with the production key and lineage (v3 only), APK SHA-256 `f28e48c8b0651b975a7b9ef283d653b8fa1c6002fdc9ff801f631f88d0321fcc`, certificate `135bcabf…`, lineage `0ccf5ece…`. Passed the web repository's publication verifier, installed in place over 0.6.12 on the owner's Pixel 10 Pro XL (version 36 reported, first-install time preserved, launched to the rooms list with the account intact), offered as GitHub pre-release `v0.6.13`, and on the website once kithmoot #157 merges. The four new controls on a handset against a web peer, a live multi-person video call and the heat measurement are the checks that remain.

## 0.6.12 a call that outlives the room on screen

Version code 35. On a call, the room's back arrow no longer leaves the call:
it shows the rooms under a dock ("On a call in X with one other", Mic, Back
to the call, Leave call). A room opened from there runs in a second,
chat-only `RoomViewModel`, so the call's session, engine and notifications
are never touched while the person reads and writes elsewhere. Leave room in
the room's details still leaves. Same behaviour as the web and desktop
clients' dock (kithmoot #148). No wire change.

Checked before release on the owner's Pixel, with a side-by-side debug copy
(`dev.forgesworn.kithmoot.docktest`, since uninstalled) against a web peer on
the live relays. The phone's microphone kept reaching the peer while
docked. A message sent from the second room arrived. Back to the call
returned with no rejoin. Mute from the dock stopped the audio, and Leave
call from the dock ended the call. The same run on an emulator held the
peer connection through 30 seconds of chatting elsewhere.

Published on 23 September 2026 from `3851ac7`: owner-signed on the M4 with the production key and lineage (v3 only), APK SHA-256 `2130dd3a9b4ea12f5b90ec74c3f37eb666c8dfd96705a5846c350757f6834724`, certificate `135bcabf…`, lineage `0ccf5ece…`. Passed the web repository's publication verifier, installed in place over 0.6.11 on the owner's Pixel 10 Pro XL (version 35 reported, first-install time preserved, launched cleanly), offered as GitHub pre-release `v0.6.12`, and on the website from kithmoot release 20260923T145145Z. A live multi-person video call on this build, and the handset heat measurement, are the checks that remain.

## 0.6.11 the secure-update crash and the camera ladder

Published on 22 September 2026 from `b397fa9`: owner-signed on the M4 with the production key and lineage (v3 only), APK SHA-256 `d02f3cf65d292ee8180b49b678cce44161eff0b38663052c1af4bc6d989e3c18`, certificate `135bcabf…`, lineage `0ccf5ece…`. Passed the web repository's publication verifier, installed in place over 0.6.10 on the owner's Pixel 10 Pro XL (version 34 reported, first-install time preserved, launched in about half a second), offered as GitHub pre-release `v0.6.11`, and on the website once kithmoot's release PR merges. A live multi-person video call on this build, and the handset heat measurement, are the checks that remain.

Version code 34 fixes a process crash and puts a ceiling on what the camera
costs in a group call. No wire change: web and desktop peers need nothing.

The crash: a local track change (a camera or microphone toggle, a share
starting or stopping, or the engine's first read of them) while the room was
between epochs, which is every link rotation, every removal and every rejoin,
called the fail-closed `announce()` and the `IllegalStateException` ("Room
publication is blocked during a secure update") ended the process. CI's
`recovery-emulator` lane hit it on `main` after 0.6.10 in
`PersistentGroupUiTest.a_create_and_join_web_group`. `RoomSession.setTracks`
is now best-effort like a heartbeat: the set is kept while the gate is shut
and goes out in the successor epoch's first announcement, which
`RoomEpochTransitionTest` pins both ways. The engine's jobs also now run
under a supervisor with a handler, so a media job that throws is a
`KithMootMedia` log line and not the end of the app.

The heat: every remote device on a call has its own peer connection and its
own encoder, and each encoded the full 1280 by 720 at 30 with no bitrate
ceiling. `VideoLadder` fits the one camera source to the number of devices
it goes to (one: 720p at 30; two or three: 540p at 24; four or more: 360p at
15) with one downscale at the source, and caps each camera sender's bitrate
(1.2 Mbps, 800 kbps, 500 kbps). Screen shares are untouched. The rung moves as
links open and close and as the audience rule changes; a sender added later is
capped as it is added, on both the add-a-track path and the profile-2 slots.
`VideoLadderTest` pins the steps. Not measured on a handset yet: the check is
a ten-minute three-way video call on the Pixel with `dumpsys thermalservice`
sampled every two minutes, and the far end's received size in
`chrome://webrtc-internals`.

## 0.6.10 the freeze on calls

Published on 22 September 2026 from `f4a1efa`: owner-signed on the M4 with the production key and lineage (v3 only), APK SHA-256 `725266089a7b32b87870e724e41afc24591c3dfe981adf80688f694aa50c3ad8`, certificate `135bcabf…`, lineage `0ccf5ece…`. Passed the web repository's publication verifier, installed in place over 0.6.9 on the owner's Pixel 10 Pro XL (version 33 reported, first-install time preserved, launched in about a second, no crash), offered as GitHub pre-release `v0.6.10`, and on the website once kithmoot's release PR merges. A live multi-person call on this build is the check that remains.

Version code 33 fixes the "KithMoot isn't responding" that 0.6.9 produced three
times in two days on the owner's Pixel 10 Pro XL, always during or around a
call. All three system traces show the same deadlock: a roster change ran the
engine's reconcile on the main thread, which closed the departed device's peer
connection while holding the engine lock; that close waits for libwebrtc's
signalling thread, and the signalling thread was delivering an ICE state
callback that took the same lock. Now nothing that runs on a WebRTC callback
takes the engine lock, a link is closed only after the lock is released, and
the engine's collectors run off the main thread. `LinkTableTest` pins the two
rules. It also carries the epoch request admission proof (PR #70), which the
web keeper deployed on 22 September now requires: without this build an
Android member who misses a removal in a keeper room cannot catch up.

Not changed here, and worth knowing while judging a hot phone: the camera is
captured at 1280 by 720 at 30 frames a second and every remote peer gets its own
encoder with no bitrate, resolution or framerate cap.

## 0.6.8 sharing and listening candidate

Version code 31 adds app playback capture during screen sharing, preserves an
existing listening device on automatic joins, makes rapid explicit handovers
win within the same clock second, and sends drawing segments while the finger
is down. Expanded screen views display both local and remote marks. Drawing
has a separate 480-per-20-second sender allowance; the ordinary negotiation
allowance remains 120. Existing web/desktop releases with the old combined
allowance can still stop receiving sustained strokes until updated.

Native WebRTC has one input stream here. While sharing sound, that stream is
advertised as screen-audio and mixes the microphone only when its independent
control is on and unmuted. Android playback capture excludes KithMoot's UID to
avoid sending room audio back to listeners. Apps can prohibit capture; protected
content and voice-communication playback are not bypassed. Android's own
MediaProjection consent and the foreground notification remain required.

Incoming encrypted PNG, JPEG, WebP and GIF attachments can be opened, fitted,
viewed at actual size, zoomed and passed explicitly to another image app.
Downloads happen only on a tap, use HTTPS without redirects, verify the complete
ciphertext hash, and authenticate all envelope records before displaying data.
The viewer allows 32 MiB encrypted files and 16 megapixels. SVG, larger files,
attachment uploads and arbitrary floating overlays on other Android apps are
not part of this update. Open in temporarily writes only the selected decrypted
image into a narrowly scoped FileProvider cache; stale exports are removed on
the next export. Closing or retracting the message closes the viewer.

Local unit, lint and build checks and emulator checks are recorded in
[the sharing evidence](sharing-and-listening-20260919.md). Production signing
still uses the owner's existing key and lineage on M4. This candidate is not
yet published or installed over the Pixel's 0.6.6; the owner is using that phone
for a call. Do not interrupt it for acceptance testing.

## 0.6.7 rejoin, call membership, rotation and no telemetry

Published on 18 September 2026 from `7d153e9`: owner-signed with the production key and lineage (v3 only), APK SHA-256 `a1f4c64b1c296d4eb66bbfdbbfc18206b0d5cc7815e1e92592d64597f4521a5a`, certificate `135bcabf…`. On the website and as GitHub pre-release `v0.6.7`. The signed build was installed on an arm64 emulator and started cleanly with no linkage errors; it has not yet run on a handset.
What it carries: entering a room is never silently dropped after a Leave, and
media starts when the room's epoch becomes active instead of on a one-shot
30 second retry; Android publishes and reads the roster's call membership, so
"on the call" means the same thing on every client and a desktop offers "Join
call" against a phone that is on one; the app turns with the phone all four
ways, honouring the system rotation lock; Google's datatransport uploader is
excluded from the app, with inert stand-ins under the same class names and a
`verifyNoDatatransportTelemetry` check wired into `check`, because MediaPipe
0.10.35 and the ML Kit barcode scanner both reported usage through it; a link
error in the segmenter fails the frame rather than the app. New `KithMootJoin`
log lines cover the join path.

Unproven until it runs on a handset: the segmenter with the stand-ins (the
arm64 emulator dies of SIGILL inside MediaPipe on main and on this build
alike, so it can prove nothing either way); QR sign-in with ML Kit's uploader
removed; the four rotations by eye. First thing to do after installing: turn
background replace on once, and scan one QR code.

## 0.6.6 one-way audio release

Published on 18 September 2026 from `639bc71`: owner-signed with the production key and lineage (v3 only), APK SHA-256 `3c894eb69f106b7987726e3b7e04980057cecf0055759d6995bcfa5ffd918fcd`, passed the web repository's publication verifier, installed in place over 0.6.5 on one Pixel 10 Pro XL, offered on the website and as GitHub pre-release `v0.6.6`.

Version code 29 fixes the cause of "I can see them but not hear them" in the native negotiator. Two ends of a profile-1 pair could complete different negotiations: one side answered before its microphone reached that connection, the offer was repeated, and the second, true answer was either thrown at the stack while it was already settled (libwebrtc refused it and the tile read "Video connection failed" for the rest of the call, though nothing was torn down) or, on the far side, dropped as a duplicate. Descriptions are now compared by what they propose, not by their bytes: candidates, the `o=` version, the media port, the `c=` line and `a=rtcp:` are ignored; directions, ICE credentials, codecs and fingerprints are not. An answer of a known shape is dropped quietly; one of an unknown shape is a disagreement and is repaired with one ordinary renegotiation, bounded per connection. A repeated offer is answered from store when local media has not changed. Profile-1 offers are now re-sent until answered, because a lost offer used to wedge the pair for good, and carry a sequence number so an answer to an abandoned offer is not applied to the current one; a far end that does not echo it is judged exactly as before. Profile 2 is untouched and still switched off. Requires the same owner-held signing key; the physical checks listed under 0.6.5 remain open, with a real call between this build, desktop 0.1.7 and the web client first among them.

## 0.6.5 call reliability release

Published on 18 September 2026 from `b759947`: signed by the owner with the production key and the preview-to-production lineage (APK Signature Scheme v3 only), APK SHA-256 `1a4f0c7226ee5fac299f6b492eaae039892edf401df208cdd4e7d65de58320cc`, checked by the web repository's publication verifier, installed in place over 0.6.4 on one Pixel 10 Pro XL, and offered on the website and as GitHub pre-release `v0.6.5`. The signer writes its APK under `umask 077`; the first upload was therefore unreadable by the web server and answered 403 for about two minutes, and the web repository's deploy script now sets the mode itself. The physical checks listed at the end of this section are still open.

Version code 28 brings Android level with the web client's call work of 17 and 18 September 2026. Remote tiles are keyed by role rather than by track id, so a far end that toggles its camera or microphone no longer loses its tile. The room's third default relay is added. The microphone button now mutes by disabling the track and keeps the microphone open, as the web client does, so unmuting is instant and the person's tile says "muted" to everybody else; the microphone is released on leaving the call. Tiles show "muted" and "silenced for you" as two distinct states. "Backdrop" replaces what is behind you with one of four sea scenes, with fish swimming past; there is no blur. The background pipeline was proven on an arm64 emulator only, and adds about 28 MiB to the APK, nearly all of it the MediaPipe runtime.

The profile-2 call scheme (reliable signalling, fixed media slots, generations and pair health) is compiled in and switched off: `CALL_PROFILE_2_ENABLED` in `session/CallProfile.kt` is false, the roster entry carries no `callProfile`, and the wire is unchanged for every pair.

Open before publication, none of it provable without a handset: the three microphone button states and their TalkBack labels, the two tile badges, the front-camera mirror of a backdrop against the real mirrored preview, frame cost and battery of a backdrop on real hardware, and a call between this build, the desktop 0.1.5 preview and the web client.

## 0.6.4 account rooms and notifications

The release adds account room bookmarks, editable public profiles and selectable read/write relays, joined-room notifications with a Zen bell, and private-room call controls. Message alerts require an active room connection; closed-app push and alerts from other rooms are not implemented. Preview text is opt-in and notification sounds are suppressed during calls.

## 0.6.3 rendezvous-provisioning candidate

Version code 26 is the first candidate above the already-installed 0.6.2
production-lineage artifact. It carries the explicit, Bunker-only rendezvous
provision ceremony and its dedicated Keystore-backed recipient vault. It must
be signed with the same owner-held production key and preview-to-production
lineage, then accepted in place on a physical Android 13-or-later device before
any public publication. A successful build is not approval to install or
publish it.

The reviewed signer script obtains its output filename from the unsigned APK's
validated version metadata (`kithmoot-0.6.6-production.apk` for this release) and
refuses a version code at or below 25. This prevents a future candidate from
silently reusing the pre-rendezvous update slot.

## 0.6.2 production-lineage candidate (historical)

Version code 25 raises the production floor to Android 13 and rotates from the
published preview certificate with APK Signature Scheme v3. The lineage trusts
installed data and signature permissions from the preview certificate, while
refusing shared-UID inheritance, rollback and authenticator privilege. Gradle
always emits an unsigned release; the release script alone applies the
owner-selected key and lineage with v1 and v2 signing disabled.

The app keeps the preview's encrypted vaults and AndroidKeyStore entries in
place. If it finds a preview local-key account, it shows the retained npub and
requires the same public identity through a NIP-55 signer app or NIP-46 bunker.
A different account is refused before the stored account is changed. Nothing is
exported and no room, device, invitation, Link credential, consent, cadence or
epoch state is made portable.

CI creates disposable old and new keys on Android 13 and 15. It updates the
same package through the reviewed lineage, proves the UID and production vault
contents survive, and proves the old signer cannot replace the rotated app.
Those disposable checks do not substitute for the exact published preview APK,
the owner-held production key or a physical phone.

## 0.5.14 successor-room recovery candidate

Version code 22 completes authority-pinned room epoch recovery. A retained
device durably follows a signed successor, requests the current epoch after a
missed update, and moves roster, chat, channels, work, descriptor, media
signalling and quiet traffic together. A removed or closed device receives no
successor secret and cannot publish. If a paired Bothy owns the old quiet
cadence, Android blocks publication until Bothy durably retires old-generation
real sends; the exact pending transition resumes after process death.

The four-repository Vennel composition covers the generated JNI call over an
ordinary paired Link route, old-message failure, retained cover, Android and
Bothy restart, and lower-generation refusal. Owner-key signing, exact-preview
upgrade evidence and the physical checks below remain release gates.

New account sign-in accepts only NIP-55 signer apps and NIP-46 signers. The
production UI has no raw `nsec` or hex-key entry, and a release build refuses a
legacy local-key account. Debug previews retain read access so an existing
install is not destroyed before the preview-data decision and migration path
are settled.

## 0.5.13 quiet cadence integration candidate

Version code 21 lets a persistent quiet room connected to Bothy schedule a
bounded cadence hand-off of up to twelve hours for this device. An exact lease
request and any unconfirmed queued inner event survive a lost reply, delegated
counters remain unavailable to the phone, and stop preserves cover through the
original end epoch. The room shows
the acknowledged schedule and Bothy's queue outcome counts. See
[the quiet cadence guide](quiet-cadence.md)
for the ownership model, test evidence and remaining live and physical-device
gates.

## 0.5.12 paired Bothy preview candidate

Version code 20 lets a signed-in participant move a private conversation onto
their paired Bothy. The app authenticates the sheltered relay with the selected
signer, asks for the minimum room-scoped grant, saves a pre-signed revocation
before publishing the grant, and changes routes only after Bothy confirms the
write. A guest proves its exact persona, room and device through a confirmed
roster write before cutover. Disconnect and explicit revocation retire the
Bothy route before the local Link route is withdrawn, including recovery after
an interrupted first attempt.

The private conversation itself is created from a participant in an ordinary
room. Its invitation is sealed to that account and requires an explicit Open
action. The reviewed ForgeSworn Link Android bundle is pinned by source commit,
archive checksum and per-file manifest in `docs/link-android-bridge.md`.

This remains a debug-signed preview using the existing preview certificate.
The composed two-emulator journey covers distinct NIP-55 personas, public-relay
introduction, paired Bothy delivery, retained chat, restart recovery and
two-phase route retirement. Physical-phone continuity, background push,
production signing and a recovery/export path for existing preview installs
remain open release gates.

## 0.5.11 shared-project preview candidate

Version code 19 connects the signed-in account's shared project directory to the
native Projects tab. Create or edit a project, choose people and agents, share
room invitations and deliberately join invitations from others. Projects and
uncertain updates survive process restart in an encrypted device vault; Retry
sends the same retained ciphertext. Opening a project room still checks normal
admission and refuses a room saved under a different identity.

This preview retains the existing signing certificate. The
[shared-project guide](shared-projects.md) describes the protocol, installed-app
checks and remaining limits. Native conflict resolution, a cross-project
decision inbox, live Oathrun pairing and physical-phone acceptance remain open.

## 0.5.8 shared-work preview

Version code 16 adds a native Work tab beside Chat and Call. It uses the same
signed assignments as the web client: create work from an advertised agent
action, answer a question, review the exact result, request changes and manage a
stopped handoff. Decisions appear before routine progress. An encrypted device
journal retains verified history and uncertain sends for explicit exact retry.

The preview retains the existing preview certificate. Native unit, lint, emulator
screen, socket/vault and actual room-entry tests cover the implementation;
[shared-work evidence](shared-agent-work.md) describes their boundaries.
Quiet-room work, paired-device signing, the first live Oathrun connection and
physical-phone acceptance remain open. Those limits do not change the existing
chat and call support. This is a debug-signed preview, not a production release.

## Create the owner-held signing lineage

Use JDK 21 and Android build tools 35.0.0. The owner must create and back up a
new KithMoot production key outside the checkout before this step. Do not reuse
an SDK debug key or another application's key, and do not let an unattended
build invent the lasting production identity.

The reviewed interactive helper fixes the alias, algorithm, lifetime and
certificate subject while leaving the path and password with the owner. It
refuses non-interactive input, an existing file and any path inside the
checkout:

```sh
bash scripts/prepare-production-key.sh /absolute/private/path/kithmoot-production.p12
```

`keytool` asks for the password directly. Make two offline byte-for-byte
backups, compare both backup checksums with the printed keystore checksum and
record the public certificate fingerprint independently before continuing.

Supply these values from the host's private credential store:

| Variable | Value |
|---|---|
| `KITHMOOT_PREVIEW_KEYSTORE` | Retained keystore that signed the published preview |
| `KITHMOOT_PREVIEW_STORE_PASSWORD` | Preview keystore password |
| `KITHMOOT_PREVIEW_KEY_ALIAS` | Preview signing-key alias |
| `KITHMOOT_PREVIEW_KEY_PASSWORD` | Preview key password |
| `KITHMOOT_PREVIEW_CERT_SHA256` | Independently recorded published-preview certificate fingerprint |
| `KITHMOOT_KEYSTORE` | Owner-held production keystore path |
| `KITHMOOT_STORE_PASSWORD` | Production keystore password |
| `KITHMOOT_KEY_ALIAS` | Production signing-key alias |
| `KITHMOOT_KEY_PASSWORD` | Production key password |
| `KITHMOOT_CERT_SHA256` | Independently recorded production certificate fingerprint |
| `KITHMOOT_LINEAGE` | New output path outside the checkout, ending in `.lineage` |
| `ANDROID_HOME` | Android SDK path |

For the recovered KithMoot preview signer, use the one-command local ceremony:

```sh
bash scripts/create-kithmoot-production-lineage.sh \
  /absolute/private/path/kithmoot-preview-debug.keystore \
  /absolute/private/path/kithmoot-production.p12 \
  /absolute/private/path/kithmoot-preview-to-production.lineage
```

It prompts for the preview and production passwords directly in the terminal,
keeps them off the command line and writes only the lineage output. It pins the
published 0.5.12 preview certificate and the fixed `androiddebugkey` and
`kithmoot-production` aliases. For a different reviewed preview signer, supply
the variables below and run the lower-level command instead:

```sh
bash scripts/create-signing-lineage.sh
```

The script verifies both certificates before creating anything, refuses to
overwrite an existing lineage, assigns the five reviewed capabilities, and
prints the lineage SHA-256. Back up the lineage with the production key and
record its checksum independently. Passwords reach `keytool` and `apksigner`
through named environment variables; the scripts disable shell tracing.

## Build with the production key and lineage

For the recovered KithMoot preview signer, use the local interactive builder:

```sh
bash scripts/build-kithmoot-production-release.sh \
  /absolute/private/path/kithmoot-production.p12 \
  /absolute/private/path/kithmoot-preview-to-production.lineage
```

To build without a terminal, put the password in a file only you can read
(mode 600) and pass its absolute path as `KITHMOOT_PASSWORD_FILE`; the script
refuses a relative path, a symlink, another owner's file or any other mode.

It downloads and verifies the pinned Link bridge, then prompts for the
production password without placing it in shell history, derives and checks
the public certificate and lineage hashes, then invokes the reviewed builder
below. For a different reviewed production signer, keep the
production variables above, add the independently recorded
`KITHMOOT_LINEAGE_SHA256`, and run the lower-level command instead:

```sh
bash scripts/build-signed-release.sh
```

The script first verifies the lineage checksum. It runs protocol/app tests,
release lint and the unsigned release build, then signs the versioned production
APK with only the production key and the lineage. It requires v3 signing,
Android 13 minimum, target SDK 35, version code greater than 25, the exact
package name and a non-debuggable manifest. It rejects v1,
v2, the Android debug certificate and any certificate mismatch, then prints
the APK checksum. It does not publish or install anything.

Ordinary Gradle builds always retain the unsigned release variant for CI. There
is no Gradle signing fallback and no production credential in repository CI.
For Play distribution, choose the upload/app-signing arrangement separately;
a locally signed APK does not create a listing or enrol it in Play App Signing.
See Android's [signing guide](https://developer.android.com/studio/publish/app-signing)
and [APK signature verification](https://developer.android.com/tools/apksigner).

## Preserve existing installations

The production certificate differs from the published preview certificate, but
the reviewed v3 lineage allows an in-place update on Android 13 and later while
preserving the package UID, app-private files and AndroidKeyStore entries. Never
uninstall the preview as a migration step. Before publication, install the
exact public preview on an isolated Android 13-or-later device or emulator,
create representative data, update it with the exact candidate, and verify the
retained account and every production vault. Also prove the old preview-signed
APK is refused after rotation. Record both APK hashes, both certificate hashes,
the lineage hash, UID, Android version and results.

## Physical acceptance for the exact candidate

Record the source commit, APK checksum, certificate fingerprint, device/model,
Android version and date alongside the results. Preserve existing app data.

Capture the exact public facts before and after the manual in-place update. The
collector is read-only: it validates the supplied APK, refuses emulators and
Android versions below 13, pulls only the installed APK and records a hash of
the device serial. It never reads app-private storage, logcat, screenshots or
signer data, and it refuses to overwrite an evidence file.

```sh
python3 scripts/capture-physical-release-state.py \
  --channel preview \
  --apk /path/to/exact-public-kithmoot-0.5.12-preview.apk \
  --out /private/evidence/physical-before.json

# Deliberately install the verified production APK with `adb install -r`, then
# complete the manual checks below without uninstalling or clearing KithMoot.

python3 scripts/capture-physical-release-state.py \
  --channel production \
  --apk app/build/outputs/apk/release/kithmoot-0.6.3-production.apk \
  --lineage /absolute/private/path/preview-to-production.lineage \
  --production-cert-sha256 "$KITHMOOT_CERT_SHA256" \
  --out /private/evidence/physical-after.json
```

The two records must name the same device-serial hash and package UID. The
before record must match the pinned public preview; the after record must match
the exact production certificate and embedded two-signer lineage. The records
establish installation identity and continuity only; record the manual vault,
background, battery, accessibility and second-device results separately.

- Create and reopen a saved group; force-stop and restart the app; verify the
  same identity, rooms and creator controls return with media initially off.
- Join a group while all other members are offline. Replace its invitation and
  confirm the old link is refused. Verify explicit errors when relay storage is
  unavailable and when the saved room has moved to a newer epoch.
- Exchange encrypted chat with the current web client, including reconnecting
  after switching Wi-Fi/mobile data. Verify the documented read-only message
  features and unsupported features remain accurately labelled.
- Schedule a quiet cadence through the reviewed Bothy deployment, rotate the
  room while the app is backgrounded, and verify the old queued message is
  marked **Conversation rekeyed**, the successor room resumes only after the
  Bothy receipt, and both states survive force-stop and restart.
- Exercise microphone, camera, screen sharing, expanded view and picture in
  picture with a second device. Confirm sharing stops when requested and Android
  foreground-service controls agree with the app.
- With TalkBack, complete entry, saved-room navigation, chat and destructive
  confirmations. Check focus order, spoken names, large text and keyboard state.

The emulator recovery script deliberately replaces saved data and refuses
physical serials. Do not relax that guard for device acceptance. Existing
screenshots and a successful emulator run do not close these checks for a new APK.


## 0.6.121: signed-in account profile recovery

Version code 144. Loads the signed-in account's own kind-0 metadata separately
from optional directory lookups, carries verified names into room/self tiles
and borrowed chat views, and retries missing profile reads within the current
account/network lifetime. Private invitations still stops public reads. This
release retains 0.6.120's receive-buffer replay recovery and the current
isolated recording playback changes. Source qualification, signed publication
and actual GrapheneOS/owner acceptance are separate gates.
