package dev.forgesworn.kithmoot.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class KnockNoticesTest {
    @Test fun lockScreenPublicCopyNeverLeaksRoomGuestOrIdentityDetails() {
        val copy = knockNoticeCopy(
            roomLabel = "Secret Ops",
            who = "Ada (Signet checked · Mutual: Design · Lookalike U+0410)",
            waiting = 1,
        )
        assertEquals("KithMoot", copy.publicTitle)
        assertEquals("Somebody wants to join a room", copy.publicBody)
        assertFalse(copy.publicBody.contains("Secret Ops"))
        assertFalse(copy.publicBody.contains("Ada"))
        assertFalse(copy.publicBody.contains("Signet"))
        assertFalse(copy.publicBody.contains("Mutual"))
        assertFalse(copy.publicBody.contains("Lookalike"))

        // Even unlocked notification strips control/bidi characters and keeps zero identity context.
        assertFalse(copy.privateTitle.contains("Signet"))
        assertFalse(copy.privateBody.contains("Signet"))
        assertFalse(copy.privateBody.contains("Mutual"))
    }
}
