package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import org.junit.Assert.*
import org.junit.Test

class ForwardedRtpGroupTest {
    private val keys = (1..4).map { n -> ByteArray(32) { n.toByte() } }
    private val devices = keys.map { Schnorr.publicKeyHex(it) }
    private val room = "ce".repeat(32)
    private val roles = listOf("mic", "camera", "screen", "screen-audio")
    private val roster = devices.take(3).mapIndexed { i, device ->
        ForwardedAudience.Member(device, (11 + i).toString().repeat(16))
    }
    private val plan = devices.take(3).mapIndexed { i, device ->
        device to roles.take(if (i == 2) 2 else 4).mapIndexed { j, role ->
            role to (10 + i * 4 + j).toString().repeat(16)
        }.toMap()
    }.toMap()

    private fun audience(i: Int, members: List<ForwardedAudience.Member> = roster,
        generation: String = "21".repeat(16), epoch: Long = 7) =
        ForwardedAudience(room, "12".repeat(16), epoch, generation, members, devices[i], ForwardedAudience.Profile.RTP)

    // The native library's exact byte format is checked by the Rust vectors.
    // Here an installer double validates ownership and clearing at the boundary.
    private class Slots(val failAt: Int = -1, val noop: Boolean = false) : ForwardedRtpGroup.Installer {
        val installed = mutableMapOf<String, String>()
        val temporary = mutableListOf<ByteArray>()
        val retired = mutableListOf<String>()
        override fun open(publication: String, send: Boolean, video: Boolean, epoch: Int,
            record: ByteArray, metadata: ByteArray): AutoCloseable {
            temporary.add(record)
            check(temporary.size != failAt)
            assertEquals(7, epoch)
            assertEquals(112, record.size)
            assertEquals(publication, record.copyOfRange(32, 48).toHex())
            val role = metadata.decodeToString().removePrefix("kithmoot/forwarded/rtp/v1/").removeSuffix("/")
            assertTrue(role in setOf("mic", "camera", "screen", "screen-audio"))
            assertEquals(role == "camera" || role == "screen", video)
            if (send && !noop) record.fill(42, 80, 112)
            check(installed.put(publication, record.toHex()) == null)
            return AutoCloseable { retired.add(publication) }
        }
        fun checkClosed() {
            assertEquals(installed.keys, retired.toSet())
            assertEquals(installed.size, retired.size)
            for (record in temporary) assertArrayEquals(ByteArray(112), record)
        }
    }

    @Test fun everyPublicationIsInstalledOnceWithItsOwnRoleAndOnlyForTheApprovedAudience() {
        val owners = (0..2).map { Slots() }
        val groups = owners.mapIndexed { i, slots -> ForwardedRtpGroup(audience(i), plan, slots) }
        val events = groups.mapIndexed { i, group -> group.publish(keys[i], 1000, 1020) }
        for ((i, group) in groups.withIndex()) {
            assertFalse(group.ready())
            assertEquals(plan.keys - devices[i], events[i].keys)
            assertThrows(IllegalStateException::class.java) { group.publish(keys[i]) }
            for (j in groups.indices.filter { it != i }) {
                val event = events[j].getValue(devices[i])
                assertEquals("1020", event.tags.single { it.first() == "expiration" }[1])
                assertNull(unwrapSignal(event, keys[i], room, 1000))
                assertFalse(group.receive(event, keys[3], devices[j], 1000))
                assertTrue(group.receive(event, keys[i], devices[j], 1000))
                assertFalse(group.receive(event, keys[i], devices[j], 1000))
            }
            assertTrue(group.ready())
            assertEquals(10, owners[i].installed.size)
            assertEquals(owners[0].installed, owners[i].installed)
            group.close()
            group.close()
            assertFalse(group.ready())
            owners[i].checkClosed()
        }
    }

    @Test fun theSameKeysCanBeSealedAfreshUntilTheGenerationCloses() {
        val slots = Slots()
        val group = ForwardedRtpGroup(audience(0), plan, slots)
        assertThrows(IllegalStateException::class.java) { group.publishAgain(keys[0], devices[1], 1000) }
        val first = group.publish(keys[0], 1000).getValue(devices[1])
        val again = group.publishAgain(keys[0], devices[1], 1030, 1040)
        assertNotEquals(first.id, again.id)
        assertEquals("1040", again.tags.single { it.first() == "expiration" }[1])
        assertEquals(4, slots.installed.size)
        fun installed(event: NostrEvent) = Slots().also { theirs ->
            ForwardedRtpGroup(audience(1), plan, theirs).use { assertEquals(devices[0], it.receiveFrom(event, keys[1], event.createdAt)) }
        }.installed
        assertEquals(installed(first), installed(again))
        // The first is too old by now.
        ForwardedRtpGroup(audience(1), plan, Slots()).use { assertNull(it.receiveFrom(first, keys[1], 1030)) }
        for ((key, device) in listOf(keys[0] to devices[0], keys[0] to devices[3], keys[1] to devices[1]))
            assertThrows(IllegalArgumentException::class.java) { group.publishAgain(key, device, 1000) }
        group.close()
        assertThrows(IllegalStateException::class.java) { group.publishAgain(keys[0], devices[1], 1000) }
    }

    @Test fun aChangedJoinGenerationOrRosterRefusesEarlierEnvelopes() {
        val events = ForwardedRtpGroup(audience(0), plan, Slots()).use { it.publish(keys[0], 1000) }
        val event = events.getValue(devices[1])
        val rejoined = roster.dropLast(1) + ForwardedAudience.Member(devices[2], "80".repeat(16))
        for (new in listOf(audience(1, rejoined), audience(1, generation = "33".repeat(16)), audience(1, epoch = 8))) {
            ForwardedRtpGroup(new, plan, Slots()).use { assertFalse(it.receive(event, keys[1], devices[0], 1000)) }
        }
        val replacement = roster.dropLast(1) + ForwardedAudience.Member(devices[3], "90".repeat(16))
        val updated = plan - devices[2] + (devices[3] to plan.getValue(devices[2]))
        ForwardedRtpGroup(audience(1, replacement), updated, Slots()).use {
            assertFalse(it.receive(event, keys[1], devices[0], 1000))
        }
        ForwardedRtpGroup(audience(0, replacement), updated, Slots()).use {
            assertEquals(setOf(devices[1], devices[3]), it.publish(keys[0], 1000).keys)
        }
    }

    @Test fun partialOrNoOpInstallationRetiresTheWholeGroup() {
        for (slots in listOf(Slots(failAt = 3), Slots(noop = true))) {
            val group = ForwardedRtpGroup(audience(0), plan, slots)
            assertThrows(IllegalStateException::class.java) { group.publish(keys[0]) }
            assertFalse(group.ready())
            slots.checkClosed()
        }
        val slots = Slots(failAt = 4)
        val group = ForwardedRtpGroup(audience(2), plan, slots)
        group.publish(keys[2], 1000)
        val event = ForwardedRtpGroup(audience(0), plan, Slots()).use { it.publish(keys[0], 1000) }.getValue(devices[2])
        assertThrows(IllegalStateException::class.java) { group.receive(event, keys[2], devices[0], 1000) }
        assertFalse(group.ready())
        assertFalse(group.receive(event, keys[2], devices[0], 1000))
        slots.checkClosed()
    }

    @Test fun validationPrecedesAnyInstallation() {
        val slots = Slots()
        for (wrong in listOf(plan - devices[0], plan + (devices[2] to plan.getValue(devices[0])),
            plan + (devices[2] to mapOf("screen" to "99".repeat(16))))) {
            assertThrows(IllegalArgumentException::class.java) { ForwardedRtpGroup(audience(0), wrong, slots) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ForwardedRtpGroup(audience(0, epoch = Int.MAX_VALUE.toLong() + 1), plan, slots)
        }
        assertTrue(slots.temporary.isEmpty())
    }

    @Test fun authenticatesTheInnerSenderOnceAgainstTheImmutablePlanInAnyDeliveryOrder() {
        val arrivals = (1..2).map { i ->
            ForwardedRtpGroup(audience(i), plan, Slots()).use {
                it.publish(keys[i], 1000).getValue(devices[0])
            }
        }
        val installer = Slots()
        val mutable = plan.toMutableMap()
        ForwardedRtpGroup(audience(0), mutable, installer).use { group ->
            mutable.clear()
            group.publish(keys[0], 1000)
            val count = installer.installed.size
            assertNull(group.receiveFrom(arrivals.last(), keys[3], 1000))
            assertNull(group.receiveFrom(arrivals.last(), keys[0], 1100))
            assertNull(group.receiveFrom(arrivals.first().copy(content = ""), keys[0], 1000))
            assertFalse(group.receive(arrivals.first(), keys[0], devices[2], 1000))
            assertEquals(count, installer.installed.size)
            for (i in arrivals.indices.reversed()) {
                val event = arrivals[i]
                assertEquals(devices[i + 1], group.receiveFrom(event, keys[0], 1000))
                assertNull(group.receiveFrom(event, keys[0], 1000))
                assertFalse(group.receive(event, keys[0], devices[i + 1], 1000))
            }
            assertTrue(group.ready())
            assertEquals(10, installer.installed.size)
        }
        installer.checkClosed()
    }

    @Test fun refusesEarlierOrUnapprovedSendersWithoutConsumingAPlace() {
        val sent = ForwardedRtpGroup(audience(1), plan, Slots()).use {
            it.publish(keys[1], 1000).getValue(devices[0])
        }
        val changed = roster.filterNot { it.device == devices[1] } +
            ForwardedAudience.Member(devices[3], "82".repeat(16))
        val updated = plan - devices[1] + (devices[3] to plan.getValue(devices[1]))
        val installer = Slots()
        ForwardedRtpGroup(audience(0, changed), updated, installer).use {
            assertNull(it.receiveFrom(sent, keys[0], 1000))
        }
        ForwardedRtpGroup(audience(0, generation = "42".repeat(16)), plan, installer).use {
            assertNull(it.receiveFrom(sent, keys[0], 1000))
        }
        assertTrue(installer.installed.isEmpty())
        installer.checkClosed()
    }
}
