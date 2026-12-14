package dev.forgesworn.kithmoot.vmls

import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent

/** The expected identity and id come from an independently verified person
 * credential. An inbox permission, seal or Remove is never this authority. */
object CredentialTombstone {
    private val hex = Regex("[0-9a-f]{64}")

    private val signature = Regex("[0-9a-f]{128}")

    fun verifies(event: NostrEvent, expected: PersonCredential, now: Long): Boolean =
        now in 0..9_007_199_254_740_991L && hex.matches(expected.identity) && hex.matches(expected.id) &&
            hex.matches(event.id) && signature.matches(event.sig) &&
            event.kind == 5 && event.pubkey == expected.identity && event.createdAt in 0..minOf(now + 600, 9_007_199_254_740_991L) &&
            event.tags == listOf(listOf("e", expected.id)) &&
            (event.content.isEmpty() || event.content == "device revoked") && Events.verify(event)
}
