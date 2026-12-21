package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.account.LocalIdentityCheck
import dev.forgesworn.kithmoot.account.SignetContact
import dev.forgesworn.kithmoot.account.SignetDirectoryView
import dev.forgesworn.kithmoot.protocol.LookalikeReason
import dev.forgesworn.kithmoot.protocol.LookalikeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreDecisionContextTest {
    private val selfKey = "1".repeat(64)
    private val ada = "a".repeat(64)
    private val bob = "b".repeat(64)
    private val cai = "c".repeat(64)
    private val dev = "d".repeat(64)
    private val now = 1_700_000_500L

    private fun readySignet() = SignetDirectoryView(
        status = "ready",
        contacts = listOf(SignetContact(ada, "Ada", tier = "Kin", checked = true)),
        blocked = emptySet(),
    )

    @Test fun separatesChosenNameProvedKeyAndSignetCheck() {
        val ctx = buildPreDecisionContext(
            PreDecisionInput(
                kind = PreDecisionKind.INVITATION_KNOCK,
                chosenName = "Ada",
                deviceKey = dev,
                verifiedParticipant = ada,
                selfPubkey = selfKey,
                blocked = emptySet(),
                signet = readySignet(),
                verifiedLocal = emptyList(),
                priorInteraction = PriorInteractionInfo(hasPrivateChat = true, messageCount = 5),
                mutualRooms = listOf(MutualRoomInfo("r1", "Design"), MutualRoomInfo("r2", "Ops")),
                introduction = VerifiedIntroductionInfo(sponsor = cai, sponsorName = "Cai", bot = false, expiresAt = now + 600),
                now = now,
                expiresAt = now + 120,
            ),
        )
        assertEquals(KeyProofKind.SIGNED_REQUEST, ctx.keyProofKind)
        assertEquals(ada, ctx.provedPubkey)
        assertEquals("Ada", ctx.authorisedContactName)
        assertEquals(PreviousCheckStatus.SIGNET_CHECKED, ctx.previousCheckStatus)
        assertTrue(ctx.previousCheckLine.contains("Signet"))
        assertTrue(ctx.priorInteractionLine!!.contains("Private chat"))
        assertEquals("Mutual rooms: Design, Ops", ctx.mutualRoomsLine)
        assertTrue(ctx.introductionLine!!.contains("Cai"))
        assertEquals(LookalikeStatus.KNOWN, ctx.lookalike.status)
        assertFalse(ctx.requiresConfirmation)
        assertTrue(ctx.canMarkCheckedLocally)
    }

    @Test fun hidesChecksPriorInteractionsMutualRoomsAndIntroductionsForUnverifiedClaim() {
        val ctx = buildPreDecisionContext(
            PreDecisionInput(
                kind = PreDecisionKind.INVITATION_KNOCK,
                chosenName = "Ada",
                deviceKey = dev,
                claimedParticipant = ada,
                selfPubkey = selfKey,
                blocked = emptySet(),
                signet = readySignet(),
                verifiedLocal = listOf(LocalIdentityCheck(ada, "Ada", 1_700_000_000L)),
                priorInteraction = PriorInteractionInfo(hasPrivateChat = true, messageCount = 42),
                mutualRooms = listOf(MutualRoomInfo("r1", "Secret")),
                introduction = VerifiedIntroductionInfo(sponsor = cai, sponsorName = "Cai", bot = false, expiresAt = now + 600),
                now = now,
                expiresAt = now + 120,
            ),
        )
        assertEquals(KeyProofKind.CLAIMED_UNVERIFIED, ctx.keyProofKind)
        assertNull(ctx.provedPubkey)
        assertNull(ctx.authorisedContactName)
        assertEquals(PreviousCheckStatus.NOT_CHECKED, ctx.previousCheckStatus)
        assertTrue(ctx.previousCheckLine.contains("no proved key"))
        assertNull(ctx.priorInteractionLine)
        assertTrue(ctx.mutualRooms.isEmpty())
        assertNull(ctx.mutualRoomsLine)
        assertNull(ctx.introductionLine)
        assertFalse(ctx.canMarkCheckedLocally)
        assertEquals(LookalikeStatus.WARNING, ctx.lookalike.status)
        assertTrue(ctx.requiresConfirmation)
    }

    @Test fun warnsOnUnsignedConfusableGuest() {
        val ctx = buildPreDecisionContext(
            PreDecisionInput(
                kind = PreDecisionKind.INVITATION_KNOCK,
                chosenName = "\u0410lice",
                deviceKey = dev,
                selfPubkey = selfKey,
                blocked = emptySet(),
                verifiedLocal = listOf(LocalIdentityCheck(ada, "Alice", 1_700_000_000L)),
                now = now,
            ),
        )
        assertEquals(KeyProofKind.UNSIGNED, ctx.keyProofKind)
        assertEquals(LookalikeStatus.WARNING, ctx.lookalike.status)
        assertEquals(LookalikeReason.CONFUSABLE_CHARACTERS, ctx.lookalike.matches[0].reason)
        assertTrue(ctx.lookalike.matches[0].difference.contains("U+0410"))
        assertTrue(ctx.requiresConfirmation)
    }

    @Test fun dropsRevokedSignetWhileKeepingLocalChecks() {
        val revoked = SignetDirectoryView(
            status = "revoked",
            contacts = listOf(SignetContact(ada, "Ada", checked = true)),
        )
        val localCtx = buildPreDecisionContext(
            PreDecisionInput(
                kind = PreDecisionKind.NODE_KNOCK,
                chosenName = "Ada",
                deviceKey = dev,
                verifiedParticipant = ada,
                selfPubkey = selfKey,
                blocked = emptySet(),
                signet = revoked,
                verifiedLocal = listOf(LocalIdentityCheck(ada, "Ada", 1_700_000_000L)),
                now = now,
            ),
        )
        assertEquals(PreviousCheckStatus.LOCAL_CHECKED, localCtx.previousCheckStatus)
        assertTrue(localCtx.previousCheckLine.contains("Checked on this device"))

        val unknownCtx = buildPreDecisionContext(
            PreDecisionInput(
                kind = PreDecisionKind.NODE_KNOCK,
                chosenName = "Ada",
                deviceKey = dev,
                verifiedParticipant = bob,
                selfPubkey = selfKey,
                blocked = emptySet(),
                signet = revoked,
                verifiedLocal = emptyList(),
                now = now,
            ),
        )
        assertEquals(PreviousCheckStatus.NOT_CHECKED, unknownCtx.previousCheckStatus)
        assertTrue(unknownCtx.previousCheckLine.contains("revoked"))
        assertEquals(LookalikeStatus.NONE, unknownCtx.lookalike.status)
    }

    @Test fun recheckRefusesExpiredBlockedRevokedAndLostAuthority() {
        assertEquals(
            DecisionRefusalReason.EXPIRED,
            recheckDecisionAuthority(now = now, expiresAt = now, blocked = false, hasAuthority = true).reason,
        )
        assertEquals(
            DecisionRefusalReason.BLOCKED,
            recheckDecisionAuthority(now = now, expiresAt = now + 60, blocked = true, hasAuthority = true).reason,
        )
        assertEquals(
            DecisionRefusalReason.CONTACT_ACCESS_UNAVAILABLE,
            recheckDecisionAuthority(now = now, expiresAt = now + 60, blocked = false, signetStatus = "unavailable", hasAuthority = true).reason,
        )
        assertEquals(
            DecisionRefusalReason.CONTACT_ACCESS_REVOKED,
            recheckDecisionAuthority(now = now, expiresAt = now + 60, blocked = false, signetStatus = "revoked", reliedOnSignetCheck = true, hasAuthority = true).reason,
        )
        assertEquals(
            DecisionRefusalReason.AUTHORITY_LOST,
            recheckDecisionAuthority(now = now, expiresAt = now + 60, blocked = false, hasAuthority = false).reason,
        )
        assertTrue(recheckDecisionAuthority(now = now, expiresAt = now + 60, blocked = false, hasAuthority = true).ok)
    }
}
