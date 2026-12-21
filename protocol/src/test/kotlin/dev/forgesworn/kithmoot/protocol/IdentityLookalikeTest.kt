package dev.forgesworn.kithmoot.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityLookalikeTest {
    private val ada = "a".repeat(64)
    private val bob = "b".repeat(64)
    private val cai = "c".repeat(64)
    private val dan = "d".repeat(64)

    @Test fun cyrillicConfusableDescribesExactCodePoint() {
        val contacts = listOf(KnownIdentityContact(ada, name = "Alice", source = ContactSource.VERIFIED, checked = true, checkedAt = 1_700_000_000L))
        val result = IdentityLookalike.assess(contacts, LookalikeCandidate(pubkey = bob, name = "\u0410lice"))
        assertEquals(LookalikeStatus.WARNING, result.status)
        assertEquals(1, result.matches.size)
        assertTrue(result.matches[0].difference.contains("U+0410"))
        assertTrue(result.matches[0].difference.contains("Alice"))
        assertTrue(result.verifyHint!!.contains("verify", ignoreCase = true))
    }

    @Test fun invisibleAndBidiCodePointsAreNamed() {
        val contacts = listOf(KnownIdentityContact(ada, name = "Ada", source = ContactSource.VERIFIED, checked = true, checkedAt = 1_700_000_000L))
        val result = IdentityLookalike.assess(contacts, LookalikeCandidate(pubkey = bob, name = "A\u200bda\u202e"))
        assertEquals(LookalikeStatus.WARNING, result.status)
        assertEquals(LookalikeReason.INVISIBLE_MARKS, result.matches[0].reason)
        assertTrue(result.matches[0].difference.contains("U+200B"))
        assertTrue(result.matches[0].difference.contains("U+202E"))
    }

    @Test fun unsignedRequestStatesNoVerifiedKey() {
        val contacts = listOf(KnownIdentityContact(ada, name = "Ada", source = ContactSource.VERIFIED, checked = true, checkedAt = 1_700_000_000L))
        val result = IdentityLookalike.assess(contacts, LookalikeCandidate(name = "Ada"))
        assertEquals(LookalikeStatus.WARNING, result.status)
        assertTrue(result.matches[0].difference.contains("no verified account key"))
    }

    @Test fun genuineNamesakesRemainDistinctAndUnwarned() {
        val contacts = listOf(
            KnownIdentityContact(ada, name = "Sam", source = ContactSource.VERIFIED, checked = true, checkedAt = 1_700_000_000L),
            KnownIdentityContact(bob, name = "Sam", source = ContactSource.CARD, checked = false, checkedAt = 1_700_000_100L),
        )
        val first = IdentityLookalike.assess(contacts, LookalikeCandidate(pubkey = ada, name = "Sam"))
        val second = IdentityLookalike.assess(contacts, LookalikeCandidate(pubkey = bob, name = "Sam"))
        assertEquals(LookalikeStatus.KNOWN, first.status)
        assertEquals(ada, first.knownContact?.pubkey)
        assertTrue(first.matches.isEmpty())
        assertEquals(LookalikeStatus.KNOWN, second.status)
        assertEquals(bob, second.knownContact?.pubkey)
        assertTrue(second.matches.isEmpty())
    }

    @Test fun knownKeyRenamedIsReportedCalmly() {
        val contacts = listOf(KnownIdentityContact(ada, name = "Ada", source = ContactSource.VERIFIED, checked = true, checkedAt = 1_700_000_000L))
        val result = IdentityLookalike.assess(contacts, LookalikeCandidate(pubkey = ada, name = "Ada Lovelace"))
        assertEquals(LookalikeStatus.KNOWN_RENAMED, result.status)
        assertEquals("Ada", result.previousName)
        assertTrue(result.summary!!.contains("Ada Lovelace"))
        assertTrue(result.matches.isEmpty())
    }

    @Test fun authorisedContactsFilterDropsRevokedSignetAndBlockedKeys() {
        val contacts = IdentityLookalike.authorisedContacts(
            selfPubkey = dan,
            blocked = setOf(bob),
            verified = listOf(
                KnownIdentityContact(ada, name = "Ada", source = ContactSource.VERIFIED, checked = true, checkedAt = 1_700_000_000L),
                KnownIdentityContact(bob, name = "Blocked Bob", source = ContactSource.VERIFIED, checked = true, checkedAt = 1_700_000_050L),
            ),
            signetStatus = "revoked",
            signetContacts = listOf(KnownIdentityContact(cai, name = "Revoked Signet Cai", source = ContactSource.SIGNET, checked = true)),
            cards = listOf(KnownIdentityContact(cai, name = "Card Cai", source = ContactSource.CARD, checked = false, checkedAt = 1_700_000_010L)),
            follows = listOf(KnownIdentityContact(bob, name = "Followed Blocked Bob", source = ContactSource.FOLLOW, checked = false)),
        )
        assertEquals(listOf(ada to ContactSource.VERIFIED, cai to ContactSource.CARD), contacts.map { it.pubkey to it.source })
        assertFalse(contacts.any { it.pubkey == bob })
    }

    @Test fun staleSignetKeepsNamesWithoutCheckedAuthority() {
        val contacts = IdentityLookalike.authorisedContacts(
            selfPubkey = dan,
            blocked = emptySet(),
            signetStatus = "stale",
            signetContacts = listOf(KnownIdentityContact(cai, name = "Stale Signet Cai", source = ContactSource.SIGNET, checked = true, checkedAt = 1_700_000_200L)),
        )
        assertEquals(1, contacts.size)
        assertEquals(cai, contacts[0].pubkey)
        assertFalse(contacts[0].checked)
        assertEquals(null, contacts[0].checkedAt)
    }
}
