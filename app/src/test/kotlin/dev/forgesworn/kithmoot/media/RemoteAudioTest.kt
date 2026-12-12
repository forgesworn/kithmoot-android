package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.protocol.CallMembership
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RosterEntry
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.session.groupByParticipant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RemoteAudioTest {
    private val credential = NostrEvent(20460, 0, emptyList(), "", "00".repeat(32), "00".repeat(32), "00".repeat(64))
    private val call = CallMembership("call", 10)
    private val laptop = RosterEntry("alice", "laptop", credential,
        claims = mapOf(Roles.MIC to 10, Roles.MONITOR to 10), updatedAt = 10, call = call)
    private val phone = RosterEntry("alice", "phone", credential, claims = mapOf(Roles.MIC to 20), updatedAt = 20, call = call)
    private val alice = groupByParticipant(listOf(laptop, phone)).single()
    private val mine = setOf("my-tablet", "my-phone")

    @Test
    fun `moving only the mic silences the old mic while shared sound stays on the laptop`() {
        val before = groupByParticipant(listOf(laptop)).single()
        assertTrue(shouldPlayRemoteAudio("laptop", mine, true, before, Roles.MIC, call.id))
        assertEquals("laptop", alice.monitorDevice)
        assertFalse(shouldPlayRemoteAudio("laptop", mine, true, alice, Roles.MIC, call.id))
        assertTrue(shouldPlayRemoteAudio("phone", mine, true, alice, Roles.MIC, call.id))
        assertTrue(shouldPlayRemoteAudio("laptop", mine, true, alice, Roles.SCREEN_AUDIO, call.id))
    }

    @Test
    fun `a claim outside the call cannot silence the caller`() {
        val offCall = groupByParticipant(listOf(laptop, phone.copy(call = null))).single()
        assertTrue(shouldPlayRemoteAudio("laptop", mine, true, offCall, Roles.MIC, call.id))
        assertTrue(shouldPlayRemoteAudio("laptop", mine, true, alice, Roles.MIC, "another-call"))
    }

    @Test
    fun `incomplete presence and an unresolved audio role preserve playback`() {
        assertTrue(shouldPlayRemoteAudio("laptop", mine, true, alice, null, call.id))
        assertTrue(shouldPlayRemoteAudio("laptop", mine, true, alice.copy(micDevice = null), Roles.MIC, call.id))
        assertTrue(shouldPlayRemoteAudio("desktop", mine, true, null, Roles.MIC, call.id))
    }

    @Test
    fun `own devices and a companion without the monitor stay silent for either role`() {
        for (role in listOf(Roles.MIC, Roles.SCREEN_AUDIO)) {
            assertFalse(shouldPlayRemoteAudio("my-tablet", mine, true, null, role, call.id))
            assertFalse(shouldPlayRemoteAudio("phone", mine, false, alice, role, call.id))
        }
    }
}
