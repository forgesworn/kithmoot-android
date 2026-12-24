package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.protocol.RtpEndpoint
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.webrtc.AudioTrack
import org.webrtc.VideoTrack
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ForwardedCallHostTest {
    private val sound = AudioTrack(1)
    private val camera = VideoTrack(2)
    private val screen = VideoTrack(3)
    private fun mic(muted: Boolean = false) = LocalTrack(sound, Roles.MIC, muted, microphoneOn = true, microphoneMuted = muted)
    private fun mixed(on: Boolean, muted: Boolean) = LocalTrack(sound, Roles.SCREEN_AUDIO, false, microphoneOn = on, microphoneMuted = muted)

    @Test fun `it shows as muted what is not being sent yet`() {
        val adverts = ForwardedAdverts()
        val captures = listOf(mic(), LocalTrack(camera, Roles.CAMERA))
        val before = adverts.next(0, captures, emptySet()).associateBy { it.role }
        assertEquals(setOf(Roles.MIC, Roles.CAMERA), before.keys)
        assertTrue(before.values.all { it.muted == true })
        val after = adverts.next(0, captures, setOf(Roles.MIC)).associateBy { it.role }
        assertNull(after.getValue(Roles.MIC).muted)
        assertEquals(true, after.getValue(Roles.CAMERA).muted)
        assertEquals(before.mapValues { it.value.trackId }, after.mapValues { it.value.trackId })
        // Never the capture's own name.
        assertTrue(after.values.all { it.trackId.length == 32 })
    }

    @Test fun `references last until the room's key or the screen changes`() {
        val adverts = ForwardedAdverts()
        val all = setOf(Roles.MIC, Roles.SCREEN)
        fun at(epoch: Int, track: VideoTrack) = adverts.next(epoch, listOf(mic(), LocalTrack(track, Roles.SCREEN)), all).associate { it.role to it.trackId }
        val first = at(0, screen)
        assertEquals(first, at(0, screen))
        val other = at(0, camera)
        assertEquals(first[Roles.MIC], other[Roles.MIC])
        assertNotEquals(first[Roles.SCREEN], other[Roles.SCREEN])
        val moved = at(1, camera)
        assertTrue(moved.all { (role, id) -> other[role] != id })
        adverts.next(1, listOf(LocalTrack(camera, Roles.SCREEN)), all)
        assertNotEquals(moved[Roles.MIC], at(1, camera)[Roles.MIC])
    }

    @Test fun `speech stays speech while a screen's sound shares its path`() {
        val shared = LocalTrack(screen, Roles.SCREEN)
        assertEquals(listOf(Roles.SCREEN, Roles.MIC), forwardedCaptures(listOf(shared, mixed(on = true, muted = false))).map { it.role })
        for (quiet in listOf(mixed(on = true, muted = true), mixed(on = false, muted = false)))
            assertEquals(listOf(Roles.SCREEN_AUDIO to false), forwardedCaptures(listOf(quiet)).map { it.role to it.microphoneOn })
        val shown = ForwardedAdverts().next(0, listOf(shared, mixed(on = true, muted = false)), setOf(Roles.MIC, Roles.SCREEN)).associateBy { it.role }
        assertNull(shown.getValue(Roles.MIC).muted)
        assertEquals(true, shown.getValue(Roles.SCREEN_AUDIO).muted)
        val muted = ForwardedAdverts().next(0, listOf(shared, mixed(on = true, muted = true)), setOf(Roles.SCREEN_AUDIO, Roles.SCREEN)).associateBy { it.role }
        assertEquals(true, muted.getValue(Roles.MIC).muted)
        assertNull(muted.getValue(Roles.SCREEN_AUDIO).muted)
    }

    @Test fun `each device's sound comes before the picture it belongs to`() {
        val tracks = mapOf(Roles.SCREEN to "s", Roles.CAMERA to "c", Roles.SCREEN_AUDIO to "a", Roles.MIC to "m")
        fun member(name: String, own: Map<String, String>) = RtpEndpoint(name, name, "", "", "signed-rtp-v1", own.mapValues { "$name-${it.value}" })
        assertEquals(listOf("b-m", "b-c", "b-a", "b-s", "a-m", "a-c"),
            forwardedRtpOrder(listOf(member("b", tracks), member("a", tracks.filterKeys { it == Roles.MIC || it == Roles.CAMERA }))))
    }

    @Test fun `a camera that is off never takes a picture's place`() {
        val cameras = (1..12).map { ForwardedRtpLine("c$it", "$it", "d$it", Roles.CAMERA, false) }
        val on = (3..12).map { "d$it" }.toSet()
        assertEquals((3..11).map { "c$it" }, forwardedCameras(cameras, emptySet(), on))
        assertEquals(listOf("c12", "c1", "c2"), forwardedCameras(cameras, (3..11).map { "d$it" }.toSet(), on))
    }

    @Test fun `the first address that works is used, with a head start for the better one`() = runTest {
        assertEquals(listOf("turn:a?transport=udp", "turns:a:443?transport=tcp", "turns:a:5349?transport=tcp", "turn:a?transport=tcp"),
            forwardedRouteOrder(listOf("turn:a?transport=tcp", "turns:a:5349?transport=tcp", "turns:a:443?transport=tcp", "turn:a?transport=udp")))
        assertEquals("a", firstRoute(listOf("a", "b")) { delay(if (it == "a") 600 else 1); true })
        assertEquals(600, currentTime)
        // Blocked without a word, then refused at once.
        assertEquals("b", firstRoute(listOf("a", "b")) { if (it == "a") awaitCancellation() else { delay(100); true } })
        assertEquals(1400, currentTime)
        assertEquals("b", firstRoute(listOf("a", "b")) { delay(10); it == "b" })
        assertEquals(1420, currentTime)
        assertFailsWith<IllegalStateException> { firstRoute(listOf("a", "b")) { false } }
        assertFailsWith<TimeoutCancellationException> { firstRoute(listOf("a")) { awaitCancellation() } }
        assertEquals(9420, currentTime)
    }

    @Test fun `it says what is wrong and nothing while all is well`() {
        fun at(phase: ForwardedCallState.Phase, unheard: Int = 0, trouble: ForwardedCallState.Trouble? = null, left: Long? = 200_000, others: Boolean = true) =
            forwardedNotice(ForwardedCallState(phase, setOf("a"), (0 until unheard).map { "$it" }.toSet(), trouble), others, left)
        assertNull(at(ForwardedCallState.Phase.CONNECTED))
        assertNull(at(ForwardedCallState.Phase.WAITING, others = false))
        assertTrue(at(ForwardedCallState.Phase.WAITING)!!.startsWith("Waiting for the call to open"))
        assertEquals("Waiting for one person to connect.", at(ForwardedCallState.Phase.CONNECTED, 1))
        assertEquals("Waiting for 3 people to connect.", at(ForwardedCallState.Phase.CONNECTED, 3))
        assertTrue(at(ForwardedCallState.Phase.CONNECTED, left = 60_000)!!.contains("about 60 seconds"))
        assertTrue(at(ForwardedCallState.Phase.WAITING, trouble = ForwardedCallState.Trouble.ROUTE)!!.contains("network"))
        assertEquals("Connecting to the call…", forwardedNotice(null, true, null))
    }
}
