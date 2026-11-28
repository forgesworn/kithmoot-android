package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.protocol.NodeExistingRoomPolicy
import dev.forgesworn.kithmoot.protocol.NodeRooms
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.session.dmPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NostrDirectMessagesTest {
    private val sender = LocalSigner(ByteArray(32) { 1 })
    private val recipient = LocalSigner(ByteArray(32) { 2 })
    private val now = 1_790_000_000L

    @Test fun missingInboxesExplainWhoseSetupIsNeededWithoutSigningOrPublishing() = runTest {
        for ((own, theirs) in listOf(false to false, false to true, true to false)) {
            var signed = 0
            var saved = 0
            val actor = object : ParticipantSigner by sender {
                override suspend fun sealInboxText(peer: String, plaintext: String, current: () -> Boolean): String {
                    signed++
                    return sender.sealInboxText(peer, plaintext, current)
                }
            }
            val vault = object : ProjectStorage {
                override suspend fun acquire() = Unit
                override suspend fun load(): String? = null
                override suspend fun save(value: String) { saved++ }
                override suspend fun release() = Unit
            }
            val inbox = NostrPeopleInbox(actor, vault, { true }, { false }, { now })
            val relay = listOf("wss://inbox.example/")
            inbox.open()
            try {
                inbox.send(recipient.pubkey, "Keep this draft", null, {
                    mapOf(sender.pubkey to if (own) relay else emptyList(), recipient.pubkey to if (theirs) relay else emptyList())
                }) { _, _, _ -> error("A missing inbox must not publish") }
                val status = inbox.state.value.sendStatus
                assertEquals(nostrInboxRelayProblem(if (own) relay else emptyList(), if (theirs) relay else emptyList()), status)
                assertEquals(recipient.pubkey, inbox.state.value.notSentTo)
                assertEquals(0, signed)
                assertEquals(0, saved)
                assertTrue(!inbox.state.value.pending)
                val published = mutableListOf<NostrEvent>()
                inbox.send(recipient.pubkey, "Keep this draft", null, { authors -> authors.associateWith { relay } }) { event, _, _ -> published += event; relay }
                assertEquals(2, published.size)
                assertEquals("Keep this draft", inbox.state.value.threads.single().messages.single().text)
            } finally { inbox.close() }
        }
    }

    @Test fun aMissingInboxDuringRetryPreservesTheExactRemainingCopy() = runTest {
        val vault = object : ProjectStorage {
            private var value: String? = null
            override suspend fun acquire() = Unit
            override suspend fun load() = value
            override suspend fun save(value: String) { this.value = value }
            override suspend fun release() = Unit
        }
        val inbox = NostrPeopleInbox(sender, vault, { true }, { false }, { now })
        val relay = listOf("wss://inbox.example/")
        val attempted = mutableListOf<NostrEvent>()
        inbox.open()
        try {
            inbox.send(recipient.pubkey, "Partly accepted message", null, { authors -> authors.associateWith { relay } }) { event, _, _ ->
                attempted += event
                if (attempted.size == 2) error("Sender copy relay unavailable")
                relay
            }
            assertTrue(inbox.state.value.pending)
            inbox.send("", "", null, { mapOf(recipient.pubkey to relay) }) { _, _, _ -> error("Must not publish without our inbox") }
            assertEquals(nostrInboxRelayProblem(emptyList(), relay), inbox.state.value.sendStatus)
            assertTrue(inbox.state.value.pending)
            val retried = mutableListOf<NostrEvent>()
            inbox.send("", "", null, { authors -> authors.associateWith { relay } }) { event, _, _ -> retried += event; relay }
            assertEquals(listOf(attempted.last()), retried)
            assertTrue(!inbox.state.value.pending)
        } finally { inbox.close() }
    }

    @Test fun opensDistinctCopiesAsTheSameConversationMessage() = runTest {
        val (message, copies) = NostrDirectMessages.prepare(sender, recipient.pubkey, "Hello <b>there</b>", null, now) { true }
        val (theirs, ours) = copies
        assertNotEquals(theirs.pubkey, ours.pubkey)
        assertNotEquals(theirs.id, ours.id)
        assertEquals(message, NostrDirectMessages.open(ours, sender.pubkey, now, { true }, { false }, sender::nip44Decrypt))
        assertEquals(message.copy(peer = sender.pubkey),
            NostrDirectMessages.open(theirs, recipient.pubkey, now, { true }, { false }, recipient::nip44Decrypt))
        assertNull(NostrDirectMessages.open(theirs, sender.pubkey, now, { true }, { false }, sender::nip44Decrypt))
        assertNull(NostrDirectMessages.open(theirs, recipient.pubkey, now, { true }, { it == sender.pubkey }, recipient::nip44Decrypt))
        assertNull(NostrDirectMessages.open(theirs.copy(sig = "0".repeat(128)), recipient.pubkey, now, { true }, { false }, recipient::nip44Decrypt))
    }

    @Test fun handsOffOnlyAValidNodeInvitationFromAnOpenedNostrMessage() = runTest {
        val room = "42".repeat(32)
        val relay = LocalSigner(ByteArray(32) { 4 })
        val policy = dmPolicy(sender.pubkey, recipient.pubkey).toJson()
        val record = NodeRooms.sign(ByteArray(32) { 3 }, room, "https://node.example", relay.pubkey, now,
            existing = NodeExistingRoomPolicy(false, policy))
        val link = NodeRooms.encodeLink("https://kithmoot.example/j/", record.toJson(), now)
        val rumor = ContactInvitations.rumor(sender.pubkey, recipient.pubkey, room, link, now)
        val copy = ContactInvitations.wrap(rumor, sender, recipient.pubkey, now) { true }
        var kept: JsonObject? = null
        val text = NostrDirectMessages.open(copy, recipient.pubkey, now, { true }, { false }, recipient::nip44Decrypt) { kept = it }
        assertNull(text)
        assertEquals(rumor, kept)
        assertTrue(ContactInvitations.read(requireNotNull(kept), recipient.pubkey, now)?.node == true)
        assertEquals(listOf(listOf("p", recipient.pubkey)), copy.tags)
        assertFailsWith<IllegalArgumentException> {
            ContactInvitations.rumor(sender.pubkey, relay.pubkey, room, link, now)
        }
    }

    @Test fun anApprovedSendSurvivesTheSignerScreenWhileIncomingReadsPause() = runTest {
        val signerOpened = CompletableDeferred<Unit>()
        val signerApproved = CompletableDeferred<Unit>()
        val actor = object : ParticipantSigner by sender {
            override suspend fun sealInboxText(peer: String, plaintext: String, current: () -> Boolean): String {
                signerOpened.complete(Unit)
                signerApproved.await()
                return sender.sealInboxText(peer, plaintext, current)
            }
        }
        val vault = object : ProjectStorage {
            private var text: String? = null
            override suspend fun acquire() = Unit
            override suspend fun load() = text
            override suspend fun save(value: String) { text = value }
            override suspend fun release() = Unit
        }
        val inbox = NostrPeopleInbox(actor, vault, { true }, { false }, { now })
        val relays = listOf("wss://public.example/")
        val published = mutableListOf<NostrEvent>()
        val incoming = NostrDirectMessages.prepare(recipient, sender.pubkey, "While the signer is open", null, now) { true }.second.first()
        var foreground = true
        inbox.open()
        try {
            val sending = async {
                inbox.send(recipient.pubkey, "Reply from People", null, { authors -> authors.associateWith { relays } }) { event, to, allowed ->
                    assertTrue(allowed())
                    published += event
                    to
                }
            }
            signerOpened.await()
            foreground = false
            inbox.receive(incoming) { foreground }
            assertEquals(0, inbox.state.value.unread)
            signerApproved.complete(Unit)
            sending.await()
            assertEquals(2, published.size)
            assertEquals("Reply from People", inbox.state.value.threads.single().messages.single().text)
            foreground = true
            inbox.receive(incoming) { foreground }
            assertEquals(1, inbox.state.value.unread)
        } finally { inbox.close() }
    }

    @Test fun aSignerRefusalPausesFurtherIncomingDecryptions() = runTest {
        var attempts = 0
        val actor = object : ParticipantSigner by recipient {
            override suspend fun openInboxCiphertext(peer: String, ciphertext: String, current: () -> Boolean): String? {
                attempts++
                return null
            }
        }
        val vault = object : ProjectStorage {
            override suspend fun acquire() = Unit
            override suspend fun load(): String? = null
            override suspend fun save(value: String) = Unit
            override suspend fun release() = Unit
        }
        val inbox = NostrPeopleInbox(actor, vault, { true }, { false }, { now })
        inbox.open()
        try {
            for (text in listOf("First incoming message", "Second incoming message")) {
                val copy = NostrDirectMessages.prepare(sender, recipient.pubkey, text, null, now) { true }.second.first()
                inbox.receive(copy) { true }
            }
            assertEquals(1, attempts)
            assertEquals(0, inbox.state.value.unread)
            assertTrue(inbox.state.value.status.contains("then try again"))
        } finally { inbox.close() }
    }

    @Test fun unreadThreadsComeFirstThenThePeopleIMessageMost() = runTest {
        val newest = LocalSigner(ByteArray(32) { 5 })
        val request = LocalSigner(ByteArray(32) { 6 })
        val vault = object : ProjectStorage {
            override suspend fun acquire() = Unit
            override suspend fun load(): String? = null
            override suspend fun save(value: String) = Unit
            override suspend fun release() = Unit
        }
        val inbox = NostrPeopleInbox(sender, vault, { true }, { false }, { now })
        inbox.open()
        try {
            suspend fun sentTo(peer: String, time: Long) {
                val copy = NostrDirectMessages.prepare(sender, peer, "Outgoing message", null, time) { true }.second.last()
                inbox.receive(copy) { true }
            }
            sentTo(recipient.pubkey, now - 60)
            sentTo(recipient.pubkey, now - 50)
            sentTo(newest.pubkey, now - 30)
            val unread = NostrDirectMessages.prepare(request, sender.pubkey, "Unread message", null, now - 40) { true }.second.first()
            inbox.receive(unread) { true }
            assertEquals(listOf(request.pubkey, recipient.pubkey, newest.pubkey), inbox.state.value.threads.map { it.peer })
            val message = inbox.state.value.threads.first().messages.single()
            inbox.markRead(setOf(message.id))
            assertEquals(listOf(recipient.pubkey, newest.pubkey, request.pubkey), inbox.state.value.threads.map { it.peer })
        } finally { inbox.close() }
    }

    private fun memoryVault() = object : ProjectStorage {
        private var text: String? = null
        override suspend fun acquire() = Unit
        override suspend fun load() = text
        override suspend fun save(value: String) { text = value }
        override suspend fun release() = Unit
    }

    private fun routes(theirs: List<String>, mine: List<String> = listOf("wss://mine.example/")): suspend (List<String>) -> Map<String, List<String>> =
        { authors -> authors.associateWith { if (it == recipient.pubkey) theirs else mine }.filterValues { it.isNotEmpty() } }

    @Test fun aReconnectAfterTheSignerScreenDoesNotHideTheSendResult() = runTest {
        val inbox = NostrPeopleInbox(sender, memoryVault(), { true }, { false }, { now })
        inbox.open()
        try {
            // An inbox relay that wants NIP-42 refused; the other accepted.
            inbox.send(recipient.pubkey, "Hello", null, routes(listOf("wss://auth.example/", "wss://open.example/"))) { _, to, _ ->
                to - "wss://auth.example/"
            }
            val result = "${NostrPeopleInbox.SENT}. auth.example did not accept it."
            assertEquals(result, inbox.state.value.sendStatus)
            assertNotEquals(0, inbox.state.value.sent)
            inbox.connectionStatus("Connecting to your Nostr inbox…")
            inbox.connectionStatus("Some inbox relays did not confirm their history. Check the relay or signer and refresh.")
            assertEquals(result, inbox.state.value.sendStatus)
            assertEquals("Hello", inbox.state.value.threads.single().messages.single().text)
        } finally { inbox.close() }
    }

    @Test fun saysWhichAccountHasNoPublishedInbox() = runTest {
        val inbox = NostrPeopleInbox(sender, memoryVault(), { true }, { false }, { now })
        inbox.open()
        try {
            inbox.send(recipient.pubkey, "Hello", null, routes(emptyList())) { _, to, _ -> to }
            assertEquals(nostrInboxRelayProblem(listOf("wss://mine.example/"), emptyList()), inbox.state.value.sendStatus)
            inbox.send(recipient.pubkey, "Hello", null, routes(listOf("wss://theirs.example/"), mine = emptyList())) { _, to, _ -> to }
            assertEquals(nostrInboxRelayProblem(emptyList(), listOf("wss://theirs.example/")), inbox.state.value.sendStatus)
            assertEquals(0, inbox.state.value.sent)
            assertNotEquals(0, inbox.state.value.sends)
            assertFalse(inbox.state.value.pending)
        } finally { inbox.close() }
    }

    @Test fun aCopyNoRelayTookWaitsAndSaysWhose() = runTest {
        val inbox = NostrPeopleInbox(sender, memoryVault(), { true }, { false }, { now })
        inbox.open()
        try {
            var refuse = recipient.pubkey
            val publish: suspend (NostrEvent, List<String>, () -> Boolean) -> List<String> = { event, to, _ ->
                check(event.tags.single()[1] != refuse) { "No inbox relay accepted the message." }
                to
            }
            inbox.send(recipient.pubkey, "Hello", null, routes(listOf("wss://theirs.example/")), publish)
            assertTrue(inbox.state.value.pending)
            assertTrue(inbox.state.value.sendStatus.startsWith("None of their inbox relays accepted it"))
            refuse = sender.pubkey
            inbox.send("", "", null, routes(listOf("wss://theirs.example/")), publish)
            assertTrue(inbox.state.value.pending)
            assertTrue(inbox.state.value.sendStatus.startsWith("Your copy didn't sync"))
            refuse = ""
            inbox.send("", "", null, routes(listOf("wss://theirs.example/")), publish)
            assertFalse(inbox.state.value.pending)
            assertEquals(NostrPeopleInbox.SENT, inbox.state.value.sendStatus)
        } finally { inbox.close() }
    }

    @Test fun theWaitingMessageSitsInItsThreadWithAnOutcomeThatSaysWhatIsLeft() = runTest {
        val inbox = NostrPeopleInbox(sender, memoryVault(), { true }, { false }, { now })
        inbox.open()
        try {
            var refuse = recipient.pubkey
            val publish: suspend (NostrEvent, List<String>, () -> Boolean) -> List<String> = { event, to, _ ->
                check(event.tags.single()[1] != refuse) { "No inbox relay accepted the message." }
                to
            }
            inbox.send(recipient.pubkey, "Hello", null, routes(listOf("wss://theirs.example/")), publish)
            assertEquals(listOf(SendOutcome.UNCONFIRMED), inbox.state.value.threads.single().messages.map { it.outcome })
            refuse = sender.pubkey
            inbox.send("", "", null, routes(listOf("wss://theirs.example/")), publish)
            assertEquals(listOf(SendOutcome.COPY_WAITING), inbox.state.value.threads.single().messages.map { it.outcome })
            refuse = ""
            inbox.send("", "", null, routes(listOf("wss://theirs.example/")), publish)
            assertEquals(listOf(SendOutcome.SENT), inbox.state.value.threads.single().messages.map { it.outcome })
            assertNull(inbox.state.value.notSentTo)
        } finally { inbox.close() }
    }

    @Test fun aJournalWrittenBeforeOutcomesReadsWithoutOne() = runTest {
        val vault = memoryVault()
        val first = NostrPeopleInbox(sender, vault, { true }, { false }, { now })
        first.open()
        first.send(recipient.pubkey, "Hello", null, routes(listOf("wss://theirs.example/"))) { _, to, _ -> to }
        first.close()
        val saved = vault.load()!!
        assertTrue(saved.contains("\"outcome\":\"SENT\""))
        val old = saved.replace(Regex(",\"outcome\":\"[A-Z_]+\""), "")
        assertFalse(old.contains("outcome"))
        vault.save(old)
        val again = NostrPeopleInbox(sender, vault, { true }, { false }, { now })
        again.open()
        try {
            val message = again.state.value.threads.single().messages.single()
            assertEquals("Hello", message.text)
            assertNull(message.outcome)
        } finally { again.close() }
    }

    @Test fun aSendThatCouldNotStartIsNotSentAndNeverSaved() = runTest {
        val inbox = NostrPeopleInbox(sender, memoryVault(), { true }, { false }, { now })
        inbox.open()
        try {
            inbox.send(recipient.pubkey, "Hello", null, routes(emptyList())) { _, to, _ -> to }
            assertEquals(recipient.pubkey, inbox.state.value.notSentTo)
            assertTrue(inbox.state.value.threads.isEmpty())
            inbox.send(recipient.pubkey, "Hello", null, routes(listOf("wss://theirs.example/"))) { _, to, _ -> to }
            assertNull(inbox.state.value.notSentTo)
        } finally { inbox.close() }
    }

    @Test fun inboxRelayAuthenticationUsesAFreshKeyNotTheAccount() = runTest {
        val first = EphemeralInboxAuthenticator { now }
        val second = EphemeralInboxAuthenticator { now }
        val event = first.sign("wss://auth.example/", "challenge-1")
        assertTrue(dev.forgesworn.kithmoot.protocol.Events.verify(event))
        assertEquals(22242, event.kind)
        assertEquals(first.pubkey, event.pubkey)
        assertEquals(listOf(listOf("relay", "wss://auth.example/"), listOf("challenge", "challenge-1")), event.tags)
        assertNotEquals(sender.pubkey, first.pubkey)
        assertNotEquals(first.pubkey, second.pubkey)
        first.close(); second.close()
    }
}
