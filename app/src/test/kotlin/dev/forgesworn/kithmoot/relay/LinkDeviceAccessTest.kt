package dev.forgesworn.kithmoot.relay

import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlin.test.*

class LinkDeviceAccessTest {
    private val relay = "wss://home.example/link"
    private val storage = object : RoomStorage {
        var bytes: ByteArray? = null
        override fun read() = bytes?.copyOf()
        override fun write(value: ByteArray) { bytes = value.copyOf() }
        override fun reset() { bytes = null }
    }
    private val access = LinkDeviceAccess(storage)

    @Test fun restartRestrictsConnectionsAndClearsTransientKey() {
        assertNull(access.relay())
        access.install(relay, "0a".repeat(32))
        var borrowed: ByteArray? = null
        val result = LinkDeviceAccess(storage).start({ error("fallback") }) { address, key ->
            assertContentEquals(ByteArray(32) { 10 }, key)
            borrowed = key
            address
        }
        assertEquals(relay, result)
        assertContentEquals(ByteArray(32), borrowed)
        access.remove()
        assertEquals("ordinary", access.start({ "ordinary" }) { _, _ -> error("retained") })
    }

    @Test fun invalidInputsLeaveGrantAlone() {
        val code = "de".repeat(32)
        access.install(relay, code)
        for (bad in listOf("ws://host/link", "wss://user@host/link", "$relay?x", "$relay#x", "$relay/../other", "wss://host:443/link")) {
            assertFailsWith<IllegalArgumentException> { access.install(bad, code) }
        }
        assertFailsWith<IllegalArgumentException> { access.install(relay, code.drop(1)) }
        assertEquals(relay, access.relay())
    }

    @Test fun corruptionAndRejectionNeverUseOrdinaryRouting() {
        var attempts = 0
        access.install(relay, "af".repeat(32))
        assertFailsWith<IllegalStateException> { access.start({ attempts++ }) { _, _ -> error("revoked") } }
        storage.bytes = byteArrayOf(0)
        assertFailsWith<IllegalArgumentException> { access.start({ attempts++ }) { _, _ -> attempts++ } }
        assertEquals(0, attempts)
    }
}
