package dev.forgesworn.kithmoot.ui.start

import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.account.NostrPeopleInbox
import dev.forgesworn.kithmoot.ui.StartState

/**
 * The words of People's Nostr thread, byte for byte the web's (design-people-nostr
 * section 9 and the owner's corrections). They live together so the parity test can
 * compare them with the list the web ships.
 */
internal object PeopleWords {
    /** Sent on its own, as an ordinary message, before a new private-chat invitation. */
    const val INVITE_NOTE = "I've invited you to a private chat on KithMoot."

    // The composer's unavailable bars.
    const val NETWORK_OFF = "Nostr networking is off. Turn it on in Settings › Account."
    const val OPEN_SETTINGS = "Open Settings"
    const val CANNOT_ENCRYPT = "Your signer can’t encrypt messages, so it can’t send them from here."
    const val INBOX_OFF = "Your Nostr inbox is off on this device."
    const val TURN_ON_INBOX = "Turn on inbox"
    const val SET_UP_BEFORE_SENDING = "Set up your Nostr inbox before you send, so replies can reach you."
    const val SET_UP = "Set up"
    const val SENDING_WAITS = "Sending waits while a room opens."
    const val RETRY_WAITING = "Retry the waiting message first."

    // The inbox line over the list.
    const val INBOX_CONNECTING = "Connecting to your Nostr inbox…"
    const val INBOX_SET_UP = "Set up your Nostr inbox to get messages."
    const val INBOX_ALLOW_DECRYPT = "Allow KithMoot to decrypt Nostr messages in your signer, then try again."
    const val TRY_AGAIN = "Try again"
    const val OFFLINE = "Offline. New messages arrive when you reconnect."

    // The thread.
    const val SUBLINE = "Nostr messages"
    const val REQUEST = "Message request"
    const val INTRO = "Encrypted Nostr messages. Relays can see who a message is for and when it arrives, not what it says."
    const val INTRO_OLDER = "Older messages may not show on this device."
    const val INTRO_REQUEST = "You don’t follow this person. Their name and picture stay hidden unless you reply."
    const val OPEN_PRIVATE_CHAT = "Open private chat"
    const val INVITE = "Invite to KithMoot"
    const val CONTACT_INFO = "Contact info"
    /** The row menu's first item; a tap on the row does the same. */
    const val OPEN = "Open"
    fun callsLine(name: String) = "Calls ring only if $name uses KithMoot."
    fun requestBar(short: String) = "$short isn’t in your contacts or follows. Replying lets them know this account reads messages."
    const val BLOCK = "Block"

    // What happened to a message.
    const val OUTCOME_SENT = "Sent to their inbox relay"
    const val OUTCOME_SENT_DETAIL = "Sent to their inbox relay. Delivery to their device is unconfirmed."
    const val OUTCOME_COPY_WAITING = "Sent to their inbox relay · Your copy didn't sync"
    const val OUTCOME_UNCONFIRMED = "Not confirmed by their inbox relay"
    const val OUTCOME_SENDING = "Sending…"
    const val OUTCOME_NOT_KEPT = "Send status not kept on this device"
    const val RETRY_SYNC = "Retry sync"
    const val RETRY = "Retry"
    const val EDIT = "Edit"
    fun notSent(reason: String) = "Not sent. $reason"
    /** What TalkBack reads for a bubble: who, the words and the time, then what its tick means when no line under it says so. */
    fun bubble(who: String, text: String, time: String, tick: String? = null) = "$who: $text, $time" + (tick?.let { ", $it" } ?: "")

    // The composer and header.
    fun bytesLeft(n: Int) = if (n < 0) "Too long by ${-n} bytes" else "$n bytes left"
    const val SEND = "Send"
    const val LANE = "Nostr"
    fun placeholder(name: String) = "Message $name"
    fun fieldName(name: String) = "Message $name on Nostr"
    const val BACK = "Back to people"
    const val VOICE_CALL = "Voice call"
    const val VIDEO_CALL = "Video call"
    const val MORE = "More"
    const val COPY_KEY = "Copy public key"
    fun block(name: String) = "Block $name"
    /** The list's status line once someone is blocked from a row or their thread. */
    fun blockedHere(name: String) = "$name is blocked on this device. Settings › Privacy lists who you have blocked."
    const val PICK_SOMEONE = "Pick someone to message or call."

    // The invite menu.
    fun inviteHeading(name: String) = "Invite $name to KithMoot"
    const val INVITE_CHAT = "A private chat"
    const val INVITE_CHAT_EXISTS = "You already have one. Open it."
    fun inviteChatStarts(name: String) = "Starts a KithMoot chat with $name"
    const val INVITE_SET_UP = "Set up inbox relays first"
    const val INVITE_ROOM = "A room…"
    const val INVITE_ROOM_SUB = "Choose one of your rooms"
    fun inviteNote(name: String) = "$name gets it as a Nostr message with a link to join."
    const val INVITE_NEEDS_NODE = "Pair your KithMoot node in Settings › Calls to invite someone you don’t follow."
    const val INVITE_ROOM_KNOWN_ONLY = "Only your contacts and the people you follow can be invited to a room."
    const val INVITE_NEEDS_ENCRYPT = "Your signer can’t encrypt, so it can’t start a private chat."
    const val INVITE_BLOCKED = "Blocked on this device. Settings › Privacy lists who you have blocked."

    // Contact info.
    fun backTo(name: String) = "Back to $name"
    const val PRIVATE_CHAT = "Private chat"
    const val BLOCK_SUB = "They can’t invite you or ask to join your rooms on this device. They aren’t told."

    // The list.
    const val MESSAGES = "Messages"
    const val CONTACTS = "Contacts"
    const val FOLLOWING = "Following"
    const val ON_NOSTR = "On Nostr"
    fun youPreview(text: String) = "You: $text"
    fun searchRow(query: String) = "Search Nostr for “$query”"
    const val SEARCH_SUB = "Asks relay.ditto.pub"
    const val FOLLOWING_OFF = "Turn on public profiles to see who you follow."
    const val TURN_ON_PROFILES = "Turn on public profiles"

    /** Every fixed sentence the parity test compares with the web's list. */
    val SHARED: List<String> = listOf(
        INVITE_NOTE, NETWORK_OFF, CANNOT_ENCRYPT, INBOX_OFF, SET_UP_BEFORE_SENDING, SENDING_WAITS, INBOX_CONNECTING, INBOX_SET_UP,
        INBOX_ALLOW_DECRYPT, OFFLINE, INTRO, INTRO_OLDER, INTRO_REQUEST, OUTCOME_SENT, OUTCOME_SENT_DETAIL, OUTCOME_COPY_WAITING,
        OUTCOME_UNCONFIRMED, OUTCOME_SENDING, OUTCOME_NOT_KEPT, INVITE_CHAT_EXISTS, INVITE_ROOM_SUB, INVITE_NEEDS_NODE,
        INVITE_ROOM_KNOWN_ONLY, INVITE_NEEDS_ENCRYPT, INVITE_BLOCKED, BLOCK_SUB, FOLLOWING_OFF, SEARCH_SUB,
        callsLine("{name}"), requestBar("{short}"), notSent("{status}"), inviteNote("{name}"), inviteHeading("{name}"),
        inviteChatStarts("{name}"), fieldName("{name}"), placeholder("{name}"), backTo("{name}"), block("{name}"),
        blockedHere("{name}"),
    )
}

/** What the composer needs before it can send, and the one control that fixes it. */
internal enum class BarAction { OPEN_SETTINGS, TURN_ON_INBOX, SET_UP }

internal data class ComposerBar(val words: String, val action: BarAction? = null)

/**
 * Why the composer cannot send, or null when it can. The one wait is a room opening:
 * a room or call already open in the background never blocks a thread (P7), because the
 * thread's traffic runs on account sockets, never a room's.
 */
internal fun composerBar(state: StartState): ComposerBar? {
    val account = state.account ?: return ComposerBar(PeopleWords.NETWORK_OFF, BarAction.OPEN_SETTINGS)
    return when {
        state.accountNetworkMode != AccountNetworkMode.NOSTR -> ComposerBar(PeopleWords.NETWORK_OFF, BarAction.OPEN_SETTINGS)
        account.method !in setOf("local", "nip55", "bunker") -> ComposerBar(PeopleWords.CANNOT_ENCRYPT)
        !state.nostrPeople.enabled -> ComposerBar(PeopleWords.INBOX_OFF, BarAction.TURN_ON_INBOX)
        state.dmRelays?.isEmpty() == true -> ComposerBar(PeopleWords.SET_UP_BEFORE_SENDING, BarAction.SET_UP)
        state.busy -> ComposerBar(PeopleWords.SENDING_WAITS)
        else -> null
    }
}

/** The line over the list: the inbox's own state in the web's words, or null when all is well. [online] is whether the phone has a network (the web's `navigator.onLine`). */
internal fun inboxLine(state: StartState, online: Boolean = true): Pair<String, BarAction?>? {
    if (state.account == null || state.accountNetworkMode != AccountNetworkMode.NOSTR) return null
    val inbox = state.nostrPeople
    return when {
        !inbox.enabled -> PeopleWords.INBOX_OFF to BarAction.TURN_ON_INBOX
        !online -> PeopleWords.OFFLINE to null
        state.dmRelays?.isEmpty() == true -> PeopleWords.INBOX_SET_UP to BarAction.SET_UP
        inbox.status == NostrPeopleInbox.ALLOW_DECRYPT -> PeopleWords.INBOX_ALLOW_DECRYPT to null
        inbox.status.isNotEmpty() && inbox.threads.isEmpty() -> inbox.status to null
        else -> null
    }
}

/**
 * Sends the note, then the invitation, whatever becomes of the note (P8). The note is an ordinary
 * message with its own outcome in the thread; a failure there is shown, never fatal here.
 */
internal suspend fun inviteWithNote(note: suspend () -> Unit, invite: suspend () -> Unit) {
    try { note() } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { }
    invite()
}
