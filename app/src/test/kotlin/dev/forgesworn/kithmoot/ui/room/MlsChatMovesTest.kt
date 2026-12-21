package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MlsChatMovesTest {
    @get:Rule val folder = TemporaryFolder()
    private val room = "ab".repeat(32)
    private val target = "cd".repeat(32)
    private val sk = ByteArray(32) { 23 }
    private val authority = Schnorr.publicKeyHex(sk)
    private fun code(destination: String): String {
        val message = Digests.sha256("kithmoot/v1/move-chat:$room:$destination".toByteArray())
        return "KMM1:$destination:" + Schnorr.sign(message, sk).toHex()
    }

    @Test fun wrongKeeperRestartConflictingPinAndCorruptReceipt() {
        val first = MlsChatMoves(folder.root)
        assertFalse(first.apply(room, room, code(target), target))
        assertFalse(first.held(room))
        assertTrue(first.apply(room, authority, code(target), target))
        val next = MlsChatMoves(folder.root)
        assertTrue(next.held(room))
        assertFalse(next.held(target))
        assertEquals(target, next.destination(room, authority))
        assertTrue(next.apply(room, authority, code(target), target))
        assertFalse(next.apply(room, authority, code(room), room))
        assertEquals(target, next.destination(room, authority))
        folder.root.listFiles()!!.single().writeText("")
        assertTrue(next.held(room))
        assertNull(next.destination(room, authority))
        assertFalse(next.apply(room, authority, code(target), target))
    }
}
