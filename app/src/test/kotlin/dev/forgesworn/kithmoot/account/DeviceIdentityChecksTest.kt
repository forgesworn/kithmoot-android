package dev.forgesworn.kithmoot.account

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdentityChecksTest {
    private val owner = "1".repeat(64)
    private val otherOwner = "2".repeat(64)
    private val ada = "a".repeat(64)
    private val bob = "b".repeat(64)

    private class MemoryProjectStorage : ProjectStorage {
        var raw: String? = null
        var held = false
        override suspend fun acquire() { check(!held); held = true }
        override suspend fun load(): String? { check(held); return raw }
        override suspend fun save(value: String) { check(held); raw = value }
        override suspend fun release() { held = false }
    }

    @Test fun persistsChecksAcrossRestartAndReload() = runTest {
        val storage = MemoryProjectStorage()
        var clock = 1_700_000_000L
        val first = DeviceIdentityChecks(owner, storage, now = { clock })
        first.open()
        first.remember(ada, "Ada", nip05 = "ada@example.com")
        clock += 60
        first.remember(bob, "Bob")
        first.close()

        val reloaded = DeviceIdentityChecks(owner, storage, now = { clock })
        reloaded.open()
        assertEquals(listOf(bob, ada), reloaded.state.value.map { it.participant })
        assertEquals("Ada", reloaded.checkFor(ada)?.name)
        assertEquals("ada@example.com", reloaded.checkFor(ada)?.nip05)
        assertEquals(1_700_000_000L, reloaded.checkFor(ada)?.verifiedAt)
        reloaded.close()
    }

    @Test fun isolatesChecksByAccountAndIgnoresMalformedEntries() = runTest {
        val storage = MemoryProjectStorage()
        val first = DeviceIdentityChecks(owner, storage, now = { 1_700_000_000L })
        first.open()
        first.remember(ada, "Ada\u202eHidden")
        first.close()

        // Sanitised on write
        assertTrue(storage.raw!!.contains("Ada"))
        assertTrue(!storage.raw!!.contains("\u202e"))

        // Different account sees nothing from owner's vault
        val other = DeviceIdentityChecks(otherOwner, storage, now = { 1_700_000_000L })
        other.open()
        assertTrue(other.state.value.isEmpty())
        other.close()

        // Corrupted JSON is dropped rather than trusted
        storage.raw = "{not valid json"
        val broken = DeviceIdentityChecks(owner, storage, now = { 1_700_000_000L })
        broken.open()
        assertTrue(broken.state.value.isEmpty())
        broken.close()
    }

    @Test fun keepsTwoGenuineNamesakesSeparateAndForgetsIndividually() = runTest {
        val storage = MemoryProjectStorage()
        var clock = 1_700_000_000L
        val checks = DeviceIdentityChecks(owner, storage, now = { clock })
        checks.open()
        checks.remember(ada, "Sam")
        clock += 10
        checks.remember(bob, "Sam")
        assertEquals(2, checks.state.value.size)
        assertEquals(setOf(ada, bob), checks.state.value.map { it.participant }.toSet())

        checks.forget(ada)
        assertNull(checks.checkFor(ada))
        assertEquals("Sam", checks.checkFor(bob)?.name)
        checks.close()
    }

    @Test fun updatesExistingKeyAndPrunesOldestPastCap() = runTest {
        val storage = MemoryProjectStorage()
        var clock = 1_700_000_000L
        val checks = DeviceIdentityChecks(owner, storage, now = { clock })
        checks.open()
        checks.remember(ada, "Ada")
        clock += 5
        checks.remember(ada, "Ada Lovelace", nip05 = "ada@example.org")
        assertEquals(1, checks.state.value.size)
        assertEquals("Ada Lovelace", checks.checkFor(ada)?.name)
        assertEquals("ada@example.org", checks.checkFor(ada)?.nip05)

        for (i in 0 until MAX_LOCAL_CHECKS + 5) {
            clock += 1
            checks.remember(i.toString(16).padStart(64, '0'), "Person $i")
        }
        assertEquals(MAX_LOCAL_CHECKS, checks.state.value.size)
        checks.close()
    }
}
