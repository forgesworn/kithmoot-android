package dev.forgesworn.kithmoot.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LegacyTransportRecoveryTest {
    @Test fun `a transient disconnect and cold negotiation do not restart`() {
        val recovery = LegacyTransportRecovery()
        assertNull(recovery.sample("connecting", 0))
        assertNull(recovery.sample("checking", 120_000))
        assertNull(recovery.sample("disconnected", 121_000))
        assertNull(recovery.sample("disconnected", 126_999))
        assertNull(recovery.sample("connected", 127_000))
        assertNull(recovery.sample("connected", 200_000))
    }

    @Test fun `a VPN failure restarts once then rebuilds even while ICE is checking`() {
        val recovery = LegacyTransportRecovery()
        assertNull(recovery.sample("failed", 0))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 6_000))
        assertNull(recovery.sample("checking", 7_000))
        assertNull(recovery.sample("checking", 13_999))
        assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", 14_000))
        recovery.replaced()
        assertNull(recovery.sample("connecting", 14_001))
    }

    @Test fun `successful native recovery cancels the rebuild`() {
        val recovery = LegacyTransportRecovery()
        recovery.sample("disconnected", 0)
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("disconnected", 6_000))
        assertNull(recovery.sample("completed", 7_000))
        assertNull(recovery.sample("connected", 40_000))
    }

    @Test fun `replacement connections retain the rebuild limit and rest before retrying`() {
        val recovery = LegacyTransportRecovery()
        for (start in listOf(0L, 14_000L, 28_000L)) {
            assertNull(recovery.sample("failed", start))
            assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", start + 6_000))
            assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", start + 14_000))
            recovery.replaced()
        }
        assertNull(recovery.sample("failed", 42_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 48_000))
        assertNull(recovery.sample("failed", 56_000))
        assertNull(recovery.sample("failed", 115_999))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 116_000))
        assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", 124_000))
    }

    @Test fun `a late relay login ends rest without waiting out the cooldown`() {
        val recovery = LegacyTransportRecovery()
        assertFalse(recovery.endRest(0L))
        for (start in listOf(0L, 14_000L, 28_000L)) {
            assertNull(recovery.sample("failed", start))
            assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", start + 6_000))
            assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", start + 14_000))
            recovery.replaced()
        }
        assertNull(recovery.sample("failed", 42_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 48_000))
        assertNull(recovery.sample("failed", 56_000))
        assertNull(recovery.sample("failed", 58_000))
        assertTrue(recovery.isResting(58_000))

        assertTrue(recovery.endRest(60_000))
        assertFalse(recovery.isResting(60_000))
        assertFalse(recovery.endRest(60_000))
        assertNull(recovery.sample("failed", 60_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 66_000))
        assertNull(recovery.sample("checking", 74_000))
    }

    @Test fun `connecting after an early wake clears earlyWakePending`() {
        val recovery = LegacyTransportRecovery()
        for (start in listOf(0L, 14_000L, 28_000L)) {
            assertNull(recovery.sample("failed", start))
            assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", start + 6_000))
            assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", start + 14_000))
            recovery.replaced()
        }
        assertNull(recovery.sample("failed", 42_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 48_000))
        assertNull(recovery.sample("failed", 56_000))

        assertTrue(recovery.endRest(60_000))
        assertNull(recovery.sample("connected", 61_000))
        assertFalse(recovery.isResting(61_000))

        // Later failure after connecting climbs RestartIce -> Rebuild normally (not immediately resting).
        assertNull(recovery.sample("failed", 125_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 131_000))
        assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", 139_000))
    }

    @Test fun `an early wake that fails returns to the interrupted rest without bursting rebuilds`() {
        val recovery = LegacyTransportRecovery()
        for (start in listOf(0L, 14_000L, 28_000L)) {
            assertNull(recovery.sample("failed", start))
            assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", start + 6_000))
            assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", start + 14_000))
            recovery.replaced()
        }
        assertNull(recovery.sample("failed", 42_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 48_000))
        assertNull(recovery.sample("failed", 56_000)) // restingUntil = 116_000

        // Early wake at 60_000 fails without connecting: must NOT rebuild again and must sit out until 116_000.
        assertTrue(recovery.endRest(60_000))
        assertNull(recovery.sample("failed", 60_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 66_000))
        assertNull(recovery.sample("checking", 74_000))
        assertNull(recovery.sample("failed", 115_999))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 116_000))
        assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", 124_000))
    }

    @Test fun `an early wake running past the interrupted rest subtracts lateness from the next rest`() {
        val recovery = LegacyTransportRecovery()
        for (start in listOf(0L, 14_000L, 28_000L)) {
            assertNull(recovery.sample("failed", start))
            assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", start + 6_000))
            assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", start + 14_000))
            recovery.replaced()
        }
        assertNull(recovery.sample("failed", 42_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 48_000))
        assertNull(recovery.sample("failed", 56_000)) // restingUntil = 116_000

        // Early wake at 108_000 runs until 122_000 (6_000 ms past 116_000): next rest is 60_000 - 6_000 = 54_000 (until 176_000).
        assertTrue(recovery.endRest(108_000))
        assertNull(recovery.sample("failed", 108_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 114_000))
        assertNull(recovery.sample("checking", 122_000))
        assertNull(recovery.sample("failed", 175_999))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 176_000))
        assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", 184_000))
    }

    @Test fun `newRemoteSession clears old rest state while keeping the rebuild rate limit`() {
        val recovery = LegacyTransportRecovery()
        for (start in listOf(0L, 14_000L, 28_000L)) {
            assertNull(recovery.sample("failed", start))
            assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", start + 6_000))
            assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", start + 14_000))
            recovery.replaced()
        }
        assertNull(recovery.sample("failed", 42_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 48_000))
        assertNull(recovery.sample("failed", 56_000)) // restingUntil = 116_000
        assertTrue(recovery.isResting(58_000))

        // Replacing for a new remote session clears old rest state (restingUntil, resumeRestUntil, earlyWakePending),
        // so the first failure starts a fresh restart attempt instead of silently sitting out the old rest.
        recovery.newRemoteSession()
        assertFalse(recovery.isResting(58_000))
        assertNull(recovery.sample("failed", 58_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 64_000))
        // Rate limit (3 rebuilds inside 60_000 ms) is still preserved.
        assertNull(recovery.sample("checking", 72_000))
        assertTrue(recovery.isResting(72_000))
    }

    @Test fun `active call recovery caps rest at CALL_RECOVERY_REST_MS and extendTurnAttempt refreshes deadlines`() {
        val recovery = LegacyTransportRecovery(restMs = 60_000, recoveryRestMs = CALL_RECOVERY_REST_MS)
        recovery.sample("connected", 0L)
        for (start in listOf(1_000L, 16_000L, 31_000L)) {
            assertNull(recovery.sample("failed", start))
            assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", start + 6_000))
            assertEquals(LegacyTransportRecovery.Action.REBUILD, recovery.sample("checking", start + 14_000))
            recovery.replaced()
        }
        assertNull(recovery.sample("failed", 46_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 52_000))
        assertNull(recovery.sample("failed", 60_000)) // resting until 80_000 (20s), not 120_000 (60s)
        assertTrue(recovery.isResting(79_999))
        assertFalse(recovery.isResting(80_000))

        // Clearing session returns initial rest cap to 60s, and extendTurnAttempt gives a late relay full attempt grace.
        recovery.newRemoteSession()
        assertNull(recovery.sample("failed", 90_000))
        recovery.extendTurnAttempt(95_000)
        assertNull(recovery.sample("failed", 98_000))
        assertEquals(LegacyTransportRecovery.Action.RESTART_ICE, recovery.sample("failed", 101_000))
    }
}
