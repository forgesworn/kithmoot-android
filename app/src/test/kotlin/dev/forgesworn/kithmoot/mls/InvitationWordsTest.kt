package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.storage.MemoryStorage
import dev.forgesworn.kithmoot.storage.RoomStorageException
import java.security.SecureRandom
import kotlinx.serialization.json.*
import kotlin.test.*

class InvitationWordsTest {
    private val host = "11".repeat(32)
    private val guest = "22".repeat(32)
    private val inviterRoom = "33".repeat(32)
    private val joiningRoom = "44".repeat(32)
    private val invite = "55".repeat(32)
    private val reply = "66".repeat(32)
    private val home = "77".repeat(32)
    private val device = "88".repeat(32)
    private val rendezvous = "99".repeat(32)
    private val details = VmlsInvitationDetails(guest, device, rendezvous, home, "route")
    private val hostStore = MemoryStorage()
    private val guestStore = MemoryStorage()
    private val first = VmlsRoom(host, inviterRoom, "Kitchen", home, VmlsRole.GUEST, joined = true)
    private val next = VmlsRoom(guest, joiningRoom, "Kitchen", home, VmlsRole.GUEST, joined = false)
    private var clock = 100L

    private fun reopen(storage: MemoryStorage) = InvitationWordGate(VmlsRoomStore(storage)) { clock }
    private val issuer = reopen(hostStore)
    private val recipient = reopen(guestStore)

    @Test fun sharedWebFixtures() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/mls/private-group-safety-words.json")).use { it.readBytes() }
        assertEquals("4609a5df32a5ec8187e48add38a68d838937955da358e98b06bffffd000fcc13", InvitationWords.hash(bytes))
        val suites = Json.parseToJsonElement(bytes.decodeToString()).jsonObject.getValue("suites").jsonArray
        val comparison = StringBuilder()
        fun include(pair: InvitationWords.Pair) {
            comparison.append(pair.binding).append('\t').append(pair.inviter).append('\t').append(pair.invitee).append('\n')
        }
        assertEquals(listOf("two-people", "own-second-device"), suites.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        for (suite in suites.map { it.jsonObject }) {
            val t = suite.getValue("kithmoot").jsonObject.getValue("transcript").jsonObject
            fun field(name: String) = t.getValue(name).jsonPrimitive.content
            val pair = InvitationWords.derive(field("inviterPersona"), field("inviteePersona"), field("joinCodeHash"),
                field("invitationHash"), field("commitment"), field("nonce"))
            for (case in suite.getValue("cases").jsonArray) {
                val expected = case.jsonObject.getValue("expected").jsonObject
                assertEquals(expected.getValue("inviter").jsonPrimitive.content, pair.inviter)
                assertEquals(expected.getValue("invitee").jsonPrimitive.content, pair.invitee)
            }
            assertNotEquals(pair.inviter, pair.invitee)
            include(pair)
            assertFailsWith<IllegalArgumentException> {
                InvitationWords.derive(field("inviterPersona"), field("inviteePersona"), field("joinCodeHash"),
                    field("invitationHash"), field("commitment"), "00".repeat(32))
            }
        }
        // Same ordered inputs as Vennel scripts/test-mls-safety-words.mjs, computed by web 798438da.
        repeat(128) { i ->
            fun field(label: String) = InvitationWords.hash("KithMoot synthetic E4 $label $i".encodeToByteArray())
            val sender = field("sender")
            val receiver = if (i % 2 == 0) sender else field("recipient")
            val nonce = field("nonce")
            include(InvitationWords.derive(sender, receiver, field("join"), field("invitation"),
                InvitationWords.commitment(receiver, nonce), nonce))
        }
        assertEquals("dbf6eaabcfbb3eb08911d2f858b2e02ee1d08e47174bcdb4a5f42f1eec16d6b6",
            InvitationWords.hash(comparison.toString().encodeToByteArray()))
    }

    private fun begin(): ManualJoinCode {
        VmlsRoomStore(hostStore).put(first)
        val text = recipient.begin(details, SecureRandom())
        val parsed = ManualJoinCode.parse(text)
        assertEquals(ExperimentalInvitationTarget(guest, device, rendezvous, home, 200, text), parsed.target(200))
        issuer.remember(host, inviterRoom, invite, parsed, false, 200)
        val bound = recipient.bind(invite, guest, device, rendezvous, home)
        assertEquals(parsed.hash, bound.hash)
        recipient.rememberJoin(next, invite, bound, 200)
        return parsed
    }

    private fun guestWords() = recipient.afterReply(guest, joiningRoom, invite, host, reply, true, null)
    private fun inviterWords(view: InvitationWordPrompt) = issuer.afterReply(host, inviterRoom, invite, guest, reply, false, view.reveal)

    @Test fun onlyTheAlreadyConfirmedReplyCanBeResentWithoutALiveReveal() {
        val code = begin()
        assertTrue(recipient.requiresComparison(false, guest, joiningRoom))
        assertTrue(issuer.requiresComparison(false, host, inviterRoom))
        assertFalse(recipient.confirmedRetry(guest, joiningRoom, invite, reply, true))
        val a = guestWords()
        val b = inviterWords(a)
        recipient.decide(guest, joiningRoom, a, b.say)
        issuer.decide(host, inviterRoom, b, a.say)
        val restarted = reopen(guestStore)
        restarted.rememberJoin(next, invite, code, 200)
        assertTrue(restarted.confirmedRetry(guest, joiningRoom, invite, reply, true))
        assertTrue(reopen(hostStore).confirmedRetry(host, inviterRoom, invite, reply, false))
        assertNull(restarted.prompt(guest, joiningRoom))
        assertFails { restarted.confirmedRetry(guest, joiningRoom, invite, host, true) }
        assertFails { restarted.confirmedRetry(guest, joiningRoom, invite, reply, false) }
        assertFails { restarted.rememberJoin(next, host, code, 200) }
        assertTrue(restarted.allowsWelcome(guest, joiningRoom))
    }

    @Test fun earlierPendingRoomsStayHeldAndNewChecksRespectCapacity() {
        VmlsRoomStore(guestStore).put(next)
        assertTrue(recipient.requiresComparison(true, guest, joiningRoom))
        assertFalse(recipient.requiresComparison(false, guest, joiningRoom))
        assertFalse(recipient.allowsWelcome(guest, joiningRoom))
        val code = ManualJoinCode.from(details, reply)
        assertFails { recipient.rememberJoin(next, invite, code, 200) }
        VmlsRoomStore(hostStore).put(first)
        repeat(64) { i ->
            issuer.checkCapacity(host, inviterRoom)
            issuer.remember(host, inviterRoom, i.toString(16).padStart(64, '0'), code, false, 200)
        }
        assertFails { issuer.checkCapacity(host, inviterRoom) }
        clock = 200
        issuer.checkCapacity(host, inviterRoom)
        issuer.remember(host, inviterRoom, invite, code, false, 300)
        assertEquals(setOf(invite), VmlsRoomStore(hostStore).room(host, inviterRoom)!!.wordChecks.keys)
    }

    @Test fun bothDecisionsSurviveRestartWithoutPhrasesOrNonce() {
        begin()
        assertFalse(recipient.allowsWelcome(guest, joiningRoom))
        assertFails { issuer.requireConfirmed(host, inviterRoom, invite, reply) }
        val a = guestWords()
        val b = inviterWords(a)
        assertNull(b.reveal)
        assertEquals(a.confirmation, b.confirmation)
        assertFails { issuer.decide(host, inviterRoom, b, b.say) }
        assertFails { issuer.requireConfirmed(host, inviterRoom, invite, reply) }
        issuer.decide(host, inviterRoom, b, "  " + a.say.uppercase().replace(" ", "   ") + " ")
        issuer.requireConfirmed(host, inviterRoom, invite, reply)
        assertFalse(recipient.allowsWelcome(guest, joiningRoom))
        recipient.decide(guest, joiningRoom, a, b.say)
        VmlsRoomStore(hostStore).saveDriven(first)
        VmlsRoomStore(guestStore).saveDriven(next)
        val reopened = reopen(hostStore)
        reopened.requireConfirmed(host, inviterRoom, invite, reply)
        assertTrue(reopen(guestStore).allowsWelcome(guest, joiningRoom))
        assertFails { reopened.requireConfirmed(host, inviterRoom, host, reply) }
        assertFails { reopened.requireConfirmed(host, inviterRoom, invite, guest) }
        assertFails { reopened.requireConfirmed(guest, inviterRoom, invite, reply) }
        assertFails { reopened.requireConfirmed(host, joiningRoom, invite, reply) }
        for (memory in listOf(guestStore, hostStore)) {
            val stored = memory.value!!.decodeToString()
            for (secret in listOf(a.say, b.say, a.reveal!!)) assertFalse(secret in stored)
        }
        clock = 200
        assertFalse(recipient.allowsWelcome(guest, joiningRoom))
        assertFails { reopened.requireConfirmed(host, inviterRoom, invite, reply) }
    }

    @Test fun repeatedWitnessedReplyShowsSameWordsAndOnlyCurrentPromptCanDecide() {
        begin()
        val guestPrompt = guestWords()
        val firstPrompt = inviterWords(guestPrompt)
        assertFalse(issuer.confirmedRetry(host, inviterRoom, invite, reply, false))
        val current = inviterWords(guestPrompt)
        assertEquals(firstPrompt.say, current.say)
        assertFails { issuer.decide(host, inviterRoom, firstPrompt, guestPrompt.say) }
        assertFails { issuer.requireConfirmed(host, inviterRoom, invite, reply) }
        issuer.decide(host, inviterRoom, current, guestPrompt.say)
        issuer.requireConfirmed(host, inviterRoom, invite, reply)
    }

    @Test fun rejectionIsFinalForThatInvitation() {
        val code = begin()
        val a = guestWords()
        val b = inviterWords(a)
        recipient.decide(guest, joiningRoom, a, null)
        issuer.decide(host, inviterRoom, b, null)
        assertFalse(reopen(guestStore).allowsWelcome(guest, joiningRoom))
        val restarted = reopen(hostStore)
        assertFails { restarted.requireConfirmed(host, inviterRoom, invite, reply) }
        assertFails { restarted.confirmedRetry(host, inviterRoom, invite, reply, false) }
        assertFails { reopen(guestStore).confirmedRetry(guest, joiningRoom, invite, reply, true) }
        assertFails { restarted.remember(host, inviterRoom, invite, code, false, 200) }
        assertFails { restarted.afterReply(host, inviterRoom, invite, guest, reply, false, a.reveal) }
        assertFails { issuer.decide(host, inviterRoom, b, a.say) }
    }

    @Test fun staleComparisonsAndRestartsDoNotGrantMembership() {
        begin()
        val view = guestWords()
        val old = inviterWords(view)
        assertFails { issuer.afterReply(host, inviterRoom, invite, guest, reply, false, "00".repeat(32)) }
        assertFails { issuer.decide(host, inviterRoom, old, view.say) }
        val active = inviterWords(view)
        assertFails { issuer.decide(guest, inviterRoom, active, view.say) }
        assertFails { issuer.decide(host, joiningRoom, active, view.say) }
        assertFails { issuer.decide(host, inviterRoom, old, view.say) }
        issuer.clear()
        assertFails { issuer.decide(host, inviterRoom, active, view.say) }
        assertFails { reopen(guestStore).afterReply(guest, joiningRoom, invite, host, reply, true, null) }
        assertFalse(reopen(guestStore).allowsWelcome(guest, joiningRoom))
        assertFails { reopen(hostStore).requireConfirmed(host, inviterRoom, invite, reply) }
    }

    @Test fun bindIsSingleUseAndTiedToTheExactDevice() {
        val code = begin()
        assertFails { recipient.bind(invite, host, device, rendezvous, home) }
        assertFails { recipient.bind(invite, guest, host, rendezvous, home) }
        assertFails { recipient.bind(invite, guest, device, host, home) }
        assertFails { recipient.bind(invite, guest, device, rendezvous, host) }
        assertFails { recipient.bind(reply, guest, device, rendezvous, home) }
        assertFails { ManualJoinCode.parse(code.text + "\nextra") }
        assertFails { ManualJoinCode.parse(code.text.replace("join-code", "home-pass")) }
        assertFails { ManualJoinCode.parse(code.text.replace(guest, "not a key")) }
        recipient.clear()
        assertFails { guestWords() }
    }

    @Test fun roomErasureAndMalformedDecisionsHoldAdmission() {
        begin()
        val view = guestWords()
        val other = inviterWords(view)
        recipient.decide(guest, joiningRoom, view, other.say)
        assertTrue(recipient.allowsWelcome(guest, joiningRoom))
        val memory = guestStore.value!!.decodeToString()
        guestStore.write(memory.replace("confirmed:", "unknown:").encodeToByteArray())
        assertFailsWith<RoomStorageException> { recipient.allowsWelcome(guest, joiningRoom) }
        guestStore.write(memory.encodeToByteArray())
        VmlsRoomStore(guestStore).forget(guest, joiningRoom)
        assertFalse(recipient.allowsWelcome(guest, joiningRoom))
        VmlsRoomStore(hostStore).forget(host, inviterRoom)
        assertFails { issuer.decide(host, inviterRoom, other, view.say) }
    }
}
