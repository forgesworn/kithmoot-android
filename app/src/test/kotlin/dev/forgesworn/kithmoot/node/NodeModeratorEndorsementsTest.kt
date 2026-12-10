package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.Bech32
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.ModeratorEndorsements
import dev.forgesworn.kithmoot.protocol.NodeRooms
import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NodeModeratorEndorsementsTest {
    @Test fun grantsOnlyWithTwoDistinctApproversAndRejectsStaleRevocation() = runBlocking<Unit> {
        val now = 1_800_000_000L
        fun key(value: Int) = ByteArray(32).also { it[31] = value.toByte() }
        val authority = key(1)
        val candidate = Schnorr.publicKeyHex(key(7))
        val event = NodeRooms.sign(authority, "ad".repeat(32), "https://node.example", Schnorr.publicKeyHex(key(8)), now, now + 1800)
        val node = requireNotNull(NodeRooms.read(event.toJson(), now))
        val store = NodeModeratorEndorsements(node, object : RoomStorage {
            private var bytes: ByteArray? = null
            override fun read() = bytes?.copyOf()
            override fun write(value: ByteArray) { bytes = value.copyOf() }
            override fun reset() { bytes = null }
        })
        var active = ModeratorEndorsements.Call("aa".repeat(16), 4, 0)
        var current = true
        var roleGranted = false
        val host = NodeModeratorHost(node, store, { authority.copyOf() }, { now }, { current }, { active },
            { listOf(candidate to "Candidate") }, { if (roleGranted) listOf(candidate to "Candidate") else emptyList() },
            { observed, key, allowed ->
                assertEquals(active, observed)
                assertEquals(candidate, key)
                assertTrue(allowed())
                roleGranted = true
                active = active.copy(revision = active.revision + 1)
            },
            { observed, key, allowed ->
                assertEquals(active, observed)
                assertEquals(candidate, key)
                assertTrue(allowed())
                roleGranted = false
            },
        )
        host.save((2..3).joinToString("\n") { Bech32.encode("npub", Schnorr.publicKey(key(it))) })
        host.start(candidate)
        suspend fun proof(member: Int): String {
            val request = host.request(Schnorr.publicKeyHex(key(member)))
            val nsec = Bech32.encode("nsec", key(member))
            return host.endorse(request, host.review(request, nsec), nsec)
        }
        assertTrue(host.collect(proof(2)))
        assertFalse(host.collect(proof(2)))
        assertTrue(runCatching { host.appoint() }.isFailure)
        assertTrue(host.collect(proof(3)))
        val previous = active
        host.appoint()
        assertTrue(roleGranted)
        assertTrue(runCatching { host.revoke(previous, candidate) }.isFailure)
        assertNull(host.state().progress)
        host.revoke(active, candidate)
        assertFalse(roleGranted)
        current = false
        assertTrue(runCatching { host.start(candidate) }.isFailure)
    }
}
