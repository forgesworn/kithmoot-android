package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.protocol.CallMembership
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RosterEntry
import dev.forgesworn.kithmoot.protocol.RtpPresence
import dev.forgesworn.kithmoot.protocol.TrackRef
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.session.groupByParticipant
import kotlin.test.*

class ForwardedRtpAudioTest {
    private val credential = NostrEvent(1, 1L, emptyList(), "", "", "", "")
    private val devices = listOf("self-phone", "self-computer", "guest-phone", "guest-computer")
    private val current = RtpPresence("room", 1L, "call", devices.associateWith {
        RtpPresence.Join(it.substringBefore('-'), "session-$it", "join-$it")
    })
    private val approved = devices.associateWith {
        if (it.endsWith("computer")) mapOf(Roles.MIC to it, Roles.SCREEN to "$it-video", Roles.SCREEN_AUDIO to "$it-sound")
        else mapOf(Roles.MIC to it)
    }
    private fun roster() = current.devices.map { (device, member) ->
        val role = if (device.endsWith("phone")) Roles.MIC else Roles.MONITOR
        RosterEntry(member.participant, device, credential, updatedAt = 1L,
            tracks = listOf(TrackRef("voice", Roles.MIC), TrackRef("slides", Roles.SCREEN), TrackRef("music", Roles.SCREEN_AUDIO)),
            claims = mapOf(role to 1L), call = CallMembership("call", 1L), sid = member.sid, callJoin = member.join)
    }.toMutableList()

    private fun read(rows: List<RosterEntry>, local: String = "self-computer") =
        forwardedRtpAudio(local, current, approved, groupByParticipant(rows))

    @Test fun roomTracksFollowActualCaptureAndKeepOnlyTheMutedMicrophoneOnStop() {
        val refs = mapOf(Roles.MIC to "voice", Roles.CAMERA to "face", Roles.SCREEN to "slides", Roles.SCREEN_AUDIO to "music")
        assertEquals(refs.map { (role, id) -> TrackRef(id, role) }, forwardedRtpAdverts(refs, refs.keys))
        val muted = TrackRef("voice", Roles.MIC, true)
        assertEquals(listOf(muted, TrackRef("face", Roles.CAMERA)), forwardedRtpAdverts(refs, setOf(Roles.CAMERA)))
        assertEquals(listOf(muted), forwardedRtpAdverts(refs, emptySet()))
        assertEquals(listOf(muted, TrackRef("slides", Roles.SCREEN)), forwardedRtpAdverts(refs, setOf(Roles.SCREEN)))
        assertFails { forwardedRtpAdverts(refs, setOf(Roles.SCREEN_AUDIO)) }
        assertFails { forwardedRtpAdverts(emptyMap(), setOf(Roles.MIC)) }
    }

    @Test fun removalWaitsForNewReferencesOnEachDeviceWithoutChangingTheRoster() {
        val rows = roster()
        val blocked = mapOf("guest-phone" to setOf("voice"), "guest-computer" to setOf("slides", "music"))
        fun selected() = forwardedRtpAudio("self-computer", current, approved, groupByParticipant(rows), blocked)
        assertTrue(selected().audible.isEmpty())
        assertTrue(selected().presentations.isEmpty())
        assertEquals(2, read(rows).audible.size)
        rows[3] = rows[3].copy(tracks = listOf(TrackRef("next", Roles.SCREEN), TrackRef("music", Roles.SCREEN_AUDIO)))
        assertEquals(mapOf("guest-computer-video" to "next"), selected().presentations)
        assertTrue(selected().audible.isEmpty())
        rows[2] = rows[2].copy(tracks = listOf(TrackRef("next", Roles.MIC)))
        rows[3] = rows[3].copy(tracks = listOf(TrackRef("next", Roles.SCREEN), TrackRef("new", Roles.SCREEN_AUDIO)))
        assertEquals(setOf("guest-phone", "guest-computer-sound"), selected().audible)
        assertEquals(2, selected().presentations.size)
        val otherDevice = mapOf("self-phone" to setOf("next", "new"))
        assertEquals(2, forwardedRtpAudio("self-computer", current, approved, groupByParticipant(rows), otherDevice).audible.size)
    }

    @Test fun somebodyWhoIsNotInTheAudienceYetIsNotPlayed() {
        val early = approved - "guest-computer"
        val roles = forwardedRtpAudio("self-computer", current, early, groupByParticipant(roster()))
        assertEquals(setOf("guest-phone"), roles.audible)
        assertTrue(roles.presentations.isEmpty())
        assertFails { forwardedRtpAudio("self-computer", current.copy(devices = current.devices - "guest-phone"), approved, groupByParticipant(roster())) }
    }

    @Test fun separateOwnershipAndRemoteHandover() {
        val rows = roster()
        val phone = read(rows, "self-phone")
        assertTrue(phone.microphoneOwner)
        assertFalse(phone.monitorOwner)
        assertTrue(phone.audible.isEmpty())
        val computer = read(rows)
        assertFalse(computer.microphoneOwner)
        assertTrue(computer.monitorOwner)
        assertEquals(setOf("guest-phone", "guest-computer-sound"), computer.audible)
        rows[2] = rows[2].copy(tracks = listOf(TrackRef("voice", Roles.MIC, muted = true)))
        assertEquals(setOf("guest-computer-sound"), read(rows).audible)
        rows[3] = rows[3].copy(claims = mapOf(Roles.MIC to 2L))
        assertEquals(setOf("guest-computer", "guest-computer-sound"), read(rows).audible)
        rows[3] = rows[3].copy(tracks = rows[3].tracks.filterNot { it.role == Roles.SCREEN })
        assertEquals(setOf("guest-computer"), read(rows).audible)
        rows[0] = rows[0].copy(claims = mapOf(Roles.MIC to 1L, Roles.MONITOR to 2L))
        assertTrue(read(rows).audible.isEmpty())
        assertEquals(setOf("guest-computer"), read(rows, "self-phone").audible)
    }

    @Test fun pictureSurvivesMonitorChangesAndSoundFollowsThePresentation() {
        val rows = roster()
        val phone = read(rows, "self-phone")
        assertEquals(mapOf("self-computer-video" to "slides", "guest-computer-video" to "slides"), phone.presentations)
        assertTrue(phone.audible.isEmpty())
        val guest = setOf("guest-computer-video", "guest-computer-sound")
        assertEquals(guest.associateWith { "slides" }, read(rows).presentations)
        rows[3] = rows[3].copy(tracks = rows[3].tracks.filterNot { it.role == Roles.SCREEN } + TrackRef("new", Roles.SCREEN))
        assertEquals(guest.associateWith { "new" }, read(rows).presentations)
        rows[3] = rows[3].copy(tracks = rows[3].tracks.filterNot { it.role == Roles.SCREEN_AUDIO })
        assertEquals(mapOf("guest-computer-video" to "new"), read(rows).presentations)
    }

    @Test fun ambiguousMutedOrEmptyScreenWithdrawsBothRoles() {
        for (advert in listOf(listOf(TrackRef("", Roles.SCREEN)), listOf(TrackRef("one", Roles.SCREEN, true)),
                listOf(TrackRef("one", Roles.SCREEN), TrackRef("two", Roles.SCREEN, true)), emptyList())) {
            val rows = roster()
            rows[3] = rows[3].copy(tracks = rows[3].tracks.filterNot { it.role == Roles.SCREEN } + advert)
            assertTrue(read(rows).presentations.isEmpty())
            assertEquals(setOf("guest-phone"), read(rows).audible)
        }
    }

    @Test fun noPlaybackFromAmbiguousOrReplacedDevice() {
        val rows = roster()
        rows[2] = rows[2].copy(tracks = rows[2].tracks + TrackRef("other", Roles.MIC, muted = true))
        assertEquals(setOf("guest-computer-sound"), read(rows).audible)
        rows[2] = rows[2].copy(callJoin = "replacement")
        assertFails { read(rows) }
        assertFails { read(rows, "self-phone") }
        assertFails { read(roster().dropLast(1)) }
    }
}
