package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.account.*
import dev.forgesworn.kithmoot.crypto.*
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.LinkRelayAddress
import dev.forgesworn.kithmoot.vmls.CredentialTombstone
import dev.forgesworn.kithmoot.vmls.PersonCredential
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Only for a selected private keeper. The signed kind 5 travels inside the
 * seal. The original person credential and label never travel with it. */
internal object VmlsCredentialSync {
    suspend fun seal(signer: ParticipantSigner, keeper: String, known: PersonCredential,
        event: NostrEvent, now: Long, current: () -> Boolean): NostrEvent {
        require(current() && signer.pubkey == known.identity && keeper.matches(Regex("[0-9a-f]{64}")))
        val frozen = event.copy(tags = event.tags.map { it.toList() })
        require(CredentialTombstone.verifies(frozen, known, now))
        val encrypted = signer.nip44Encrypt(keeper, frozen.toCompactJson())
        check(current() && encrypted.toByteArray().size <= 24000)
        val random = SecureRandom()
        fun stamp() = (now - random.nextInt(172801)).coerceAtLeast(0)
        val at = stamp()
        val seal = checkedSignedEvent(signer.sign(13, at, emptyList(), encrypted), known.identity, 13, at, emptyList(), encrypted)
        check(current())
        val secret = Entropy.bytes(32)
        try {
            val cipher = Nip44.encrypt(seal.toCompactJson(), Nip44.conversationKey(secret, keeper.hexToBytes()))
            require(cipher.toByteArray().size <= 40000)
            return Events.sign(secret, 1059, stamp(), listOf(listOf("p", keeper)), cipher)
        } finally { secret.fill(0) }
    }

    suspend fun open(wrap: NostrEvent, signer: ParticipantSigner, known: PersonCredential,
        now: Long, current: () -> Boolean): NostrEvent? = try {
        require(current() && wrap.kind == 1059 && wrap.tags == listOf(listOf("p", signer.pubkey)) &&
            wrap.content.toByteArray().size <= 40000 && Events.verify(wrap))
        val plain = signer.nip44Decrypt(wrap.pubkey, wrap.content)
        require(current() && plain.toByteArray().size <= 32768)
        val seal = NostrEvent.fromJson(Json.parseToJsonElement(plain))
        require(seal.kind == 13 && seal.pubkey == known.identity && seal.tags.isEmpty() &&
            seal.content.toByteArray().size <= 24000 && Events.verify(seal))
        val inner = signer.nip44Decrypt(seal.pubkey, seal.content)
        require(current() && inner.toByteArray().size <= 1024)
        val json = Json.parseToJsonElement(inner).jsonObject
        val event = NostrEvent.fromJson(json)
        event.takeIf { it.toJson() == json && CredentialTombstone.verifies(it, known, now) }
    } catch (e: CancellationException) { throw e }
      catch (_: Exception) { null }

    /** Retry with the same retained wrap and destination. Only a concrete
     * private EVENT acknowledgement means deposited. */
    suspend fun deposit(ctx: VaultContext, vault: MlsVault, destination: VmlsPrivateRequestDestination,
        permission: NostrEvent, prompt: KeeperInboxConsentPrompt, wrap: NostrEvent,
        publisher: VmlsPrivateInboxPublisher, current: () -> Boolean): Boolean {
        require(destination.eventUrl == LinkRelayAddress.canonicalForNode(destination.node))
        val live = { current() && vault.isCurrent(ctx) && publisher.routeCurrent(destination) }
        if (!live()) return false
        val receipt = publisher.publish(ctx, vault, destination, permission, prompt, wrap, live) ?: return false
        return live() && publisher.accepts(destination, wrap, receipt)
    }
}
