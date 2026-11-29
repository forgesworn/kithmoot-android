package dev.forgesworn.kithmoot.ui.start

import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.ui.AccountView
import dev.forgesworn.kithmoot.ui.StartState
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.*

class PeopleWordsTest {
    /** The list the web ships (design-people-nostr section 9 and the decisions file), written out independently. */
    private val web = listOf(
        "I've invited you to a private chat on KithMoot.",
        "Nostr networking is off. Turn it on in Settings › Account.",
        "Your signer can’t encrypt messages, so it can’t send them from here.",
        "Your Nostr inbox is off on this device.",
        "Set up your Nostr inbox before you send, so replies can reach you.",
        "Sending waits while a room opens.",
        "Connecting to your Nostr inbox…",
        "Set up your Nostr inbox to get messages.",
        "Allow KithMoot to decrypt Nostr messages in your signer, then try again.",
        "Offline. New messages arrive when you reconnect.",
        "Encrypted Nostr messages. Relays can see who a message is for and when it arrives, not what it says.",
        "Older messages may not show on this device.",
        "You don’t follow this person. Their name and picture stay hidden unless you reply.",
        "Sent to their inbox relay",
        "Sent to their inbox relay. Delivery to their device is unconfirmed.",
        "Sent to their inbox relay · Your copy didn't sync",
        "Not confirmed by their inbox relay",
        "Sending…",
        "Send status not kept on this device",
        "You already have one. Open it.",
        "Choose one of your rooms",
        "Pair your KithMoot node in Settings › Calls to invite someone you don’t follow.",
        "Only your contacts and the people you follow can be invited to a room.",
        "Blocked on this device. Settings › Privacy lists who you have blocked.",
        "They can’t invite you or ask to join your rooms on this device. They aren’t told.",
        "Turn on public profiles to see who you follow.",
        "Asks relay.ditto.pub",
        "Calls ring only if {name} uses KithMoot.",
        "{short} isn’t in your contacts or follows. Replying lets them know this account reads messages.",
        "Not sent. {status}",
        "{name} gets it as a Nostr message with a link to join.",
        "Invite {name} to KithMoot",
        "Starts a KithMoot chat with {name}",
        "Message {name} on Nostr",
        "Message {name}",
        "Back to {name}",
        "Block {name}",
        "{name} is blocked on this device. Settings › Privacy lists who you have blocked.",
    )

    @Test fun `the thread's words are the web's words`() {
        for (line in web) assertTrue(line in PeopleWords.SHARED, "missing from Android: $line")
        assertEquals("Message Priya Natarajan on Nostr", PeopleWords.fieldName("Priya Natarajan"))
        assertEquals("Not sent. None of their inbox relays accepted it yet.", PeopleWords.notSent("None of their inbox relays accepted it yet."))
        assertEquals("Too long by 3 bytes", PeopleWords.bytesLeft(-3))
        assertEquals("12 bytes left", PeopleWords.bytesLeft(12))
    }

    @Test fun `a bubble is read as who, the words and the time, and an older sent one says what its tick means`() {
        assertEquals("Priya Natarajan: Are you around?, 21:13", PeopleWords.bubble("Priya Natarajan", "Are you around?", "21:13"))
        assertEquals("You: On my way., 21:15, Sent to their inbox relay", PeopleWords.bubble("You", "On my way.", "21:15", PeopleWords.OUTCOME_SENT))
    }

    @Test fun `the retired words appear nowhere in the app`() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "app/src/main").isDirectory }
        val offenders = File(root, "app/src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { file -> file.readText().let { "Send on Nostr" in it || "Sent to their inbox relays." in it || "Sending pauses while a room" in it } }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), offenders)
    }

    private val account = AccountView("a".repeat(64), "", "", "local")
    private val ready = StartState(account = account, accountNetworkMode = AccountNetworkMode.NOSTR,
        nostrPeople = dev.forgesworn.kithmoot.account.NostrPeopleView(enabled = true), dmRelays = listOf("wss://relay.example"))

    @Test fun `the composer is free unless the account cannot send, and a room in the background never blocks it`() {
        assertNull(composerBar(ready))
        assertEquals(PeopleWords.NETWORK_OFF, composerBar(ready.copy(accountNetworkMode = AccountNetworkMode.PRIVATE_INVITATIONS))?.words)
        assertEquals(PeopleWords.INBOX_OFF, composerBar(ready.copy(nostrPeople = ready.nostrPeople.copy(enabled = false)))?.words)
        assertEquals(PeopleWords.SET_UP_BEFORE_SENDING, composerBar(ready.copy(dmRelays = emptyList()))?.words)
        assertEquals(PeopleWords.CANNOT_ENCRYPT, composerBar(ready.copy(account = account.copy(method = "readonly")))?.words)
    }

    @Test fun `the inbox line says Offline after Off and before anything about the inbox itself`() {
        assertNull(inboxLine(ready))
        assertEquals(PeopleWords.OFFLINE to null, inboxLine(ready, online = false))
        // Offline outranks a missing relay list or a connecting inbox, which cannot be put right without a network.
        assertEquals(PeopleWords.OFFLINE to null, inboxLine(ready.copy(dmRelays = emptyList()), online = false))
        assertEquals(PeopleWords.INBOX_OFF to BarAction.TURN_ON_INBOX,
            inboxLine(ready.copy(nostrPeople = ready.nostrPeople.copy(enabled = false)), online = false))
        assertNull(inboxLine(ready.copy(account = null), online = false))
    }

    @Test fun `a new invitation goes after its note, and still goes when the note fails`() {
        val log = ArrayList<String>()
        runBlocking { inviteWithNote({ log += "note" }) { log += "invite" } }
        assertEquals(listOf("note", "invite"), log)
        log.clear()
        runBlocking { inviteWithNote({ log += "note"; error("no relay took it") }) { log += "invite" } }
        assertEquals(listOf("note", "invite"), log)
    }

    @Test fun `a thread's bytes count UTF-8, not characters`() {
        assertEquals(MAX_NOSTR_BYTES - 4, bytesLeft("😀"))
        assertTrue(bytesLeft("x".repeat(MAX_NOSTR_BYTES + 1)) < 0)
    }

    @Test fun `day dividers follow the web's dayWords`() {
        val zone = java.time.ZoneId.of("UTC"); val locale = java.util.Locale.UK
        val now = java.time.ZonedDateTime.of(2026, 11, 28, 12, 0, 0, 0, zone).toEpochSecond()
        fun at(y: Int, m: Int, d: Int, h: Int = 1) = java.time.ZonedDateTime.of(y, m, d, h, 0, 0, 0, zone).toEpochSecond()
        assertEquals("Today", dayWords(at(2026, 11, 28, 0), now, zone, locale))
        assertEquals("Yesterday", dayWords(at(2026, 11, 27), now, zone, locale))
        assertEquals("Mon", dayWords(at(2026, 11, 23), now, zone, locale))
        assertEquals("21 Nov", dayWords(at(2026, 11, 21), now, zone, locale))
        assertEquals("3 Dec 2025", dayWords(at(2025, 12, 3), now, zone, locale))
    }
}
