package dev.forgesworn.kithmoot.protocol

import org.junit.Assert.*
import org.junit.Test

class RoomMlsMoveTest {
    // Cross-client vector signed by the TypeScript keeper with a disposable authority.
    private val authority = "47a8ba8b917cc4a06ae8becddc542e6efe7f0a114879a3832b6e0ca09ea59579"
    private val room = "01".repeat(32)
    private val code = "KMM1:78445842df398e35ff6413384820494bb270be23d458fe008b58a8e07d159c9b:7e092bde37e7d07d4ab4268f84535330e713467e5425edc0a16670f4567d57c726619d3067b1121b5351b9335995c2315697ef73572f09f7a7b845cee81e46a4"
    @Test fun keeperMoveMatchesTheSameGroupAndHome() {
        val destination = mlsDestination("02".repeat(32), "03".repeat(32))
        assertEquals("78445842df398e35ff6413384820494bb270be23d458fe008b58a8e07d159c9b", destination)
        assertEquals(destination, verifyMlsMove(room, authority, code))
        assertNull(verifyMlsMove("05".repeat(32), authority, code))
        assertNull(verifyMlsMove(room, room, code))
        assertNull(verifyMlsMove(room, authority, code + "\n"))
        assertNull(verifyMlsMove(room, authority, code.uppercase()))
        assertNull(verifyMlsMove(room, authority, code.replace(destination, mlsDestination("02".repeat(32), room))))
    }
}
