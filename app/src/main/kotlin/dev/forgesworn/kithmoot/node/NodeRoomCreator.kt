package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import dev.forgesworn.kithmoot.storage.SavedRoom
import java.net.URI
import kotlinx.serialization.json.*

internal data class NodeCreatedRoom(val custody: NodeCustody, val identity: PrimaryIdentity) {
    override fun toString() = "NodeCreatedRoom(redacted)"
    fun saved(base: String, name: String, now: Long): SavedRoom {
        val node = custody.node; val secret = custody.roomSecret
        try {
            return SavedRoom.create(secret, identity, NodeRooms.encodeLink(base, node.wire, now), listOf(node.relay), name, node.event.createdAt,
                null, node.authority, ends = node.endsAt, roomRelays = listOf(node.relay), roomRelaysSigned = true,
                destruct = node.existing?.destruct ?: true, nodeRoom = node, accountOwned = true)
                .withPendingModeration(custody.pendingModerationAt, custody.pendingLiveAudio).opened(now)
        } finally { secret.fill(0) }
    }
}

/** Persists authority, secret and device before first node I/O. Unknown enrol
 * or grant acknowledgements resume the same descriptor and signed grant. */
internal class NodeRoomCreator(
    private val store: NodeStore,
    private val identities: NodeJoinIdentityStore,
    private val client: NodeClient,
    private val allowed: () -> Boolean,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val veilController: NodeVeilController? = null,
) {
    /** [forwardCalls]: have the node forward this room's calls, if it offers to
     * and the room can have it. That is settled for good before it exists. */
    suspend fun prepare(pair: NodePair, owner: ParticipantSigner, endsAt: Long? = null, membersPolicy: JsonObject? = null,
        pendingModerationAt: Long? = null, pendingLiveAudio: Boolean = false,
        veilMembers: List<String>? = null, forwardCalls: Boolean = false): NodeCustody {
        check(allowed()); require(pair.owner == owner.pubkey)
        require(!pendingLiveAudio || pendingModerationAt != null)
        val at = now()
        val veil = veilMembers?.let {
            require(membersPolicy == null && veilController != null)
            NodeVeilPolicy.create(at, endsAt, it)
        }
        val secret = Entropy.bytes(32); val key = Entropy.bytes(32)
        try {
            val derived = deriveRoom(secret)
            val record = try { NodeRooms.sign(key, derived.roomId, pair.origin, pair.serviceKey, at, endsAt,
                turnPorts = pair.turnPorts, existing = membersPolicy?.let { NodeExistingRoomPolicy(false, it) }) }
            finally { derived.roomKey.fill(0) }
            val node = requireNotNull(NodeRooms.read(record.toJson(), now()))
            val forwarder = if (forwardCalls && endsAt != null && membersPolicy == null && veil == null && client.forwardsCalls(node)) {
                val device = nodeCallIdentity(client, node, owner).relayDevice
                buildGrant(key, node.room, device, URI(node.origin).host, listOf("turn"), null, Entropy.bytes(16).toHex(), at, endsAt)
            } else null
            val identity = identities.identity(node, owner, now, allowed)
            check(allowed())
            val idSeals = identity.sealKeys; val idPqs = identity.pqSealKeys
            val custody = try {
                NodeCustody.read(buildJsonObject { put("v", 1); put("node", node.wire); put("participant", owner.pubkey)
                    put("deviceKey", identity.deviceSecretKey.toHex()); put("credential", identity.credential.toJson()); put("secret", secret.toHex()); put("rootKey", key.toHex()); put("phase", "creating")
                    putNodeSealKeys(idSeals, idPqs)
                    pendingModerationAt?.let { put("pendingModerationAt", it) }
                    if (pendingLiveAudio) put("pendingLiveAudio", true)
                    veil?.let { put("veil", it.toJson()) }
                    forwarder?.let { put("callForwarding", true); put("forwarderGrant", it.toJson()) }
                })
            } finally {
                zeroSealKeys(idSeals, idPqs)
            }
            store.save(custody); return custody
        } finally { secret.fill(0); key.fill(0) }
    }
    suspend fun complete(room: String, owner: ParticipantSigner): NodeCreatedRoom {
        check(allowed())
        var saved = requireNotNull(store.custody(owner.pubkey, room))
        require(saved.wire["rootKey"] != null && saved.pendingClose == null)
        val key = saved.deviceKey
        var released = false
        try {
            val credential = saved.credential
            val savedSeals = saved.sealKeys
            val savedPqs = saved.pqSealKeys
            val identity = try {
                if (verifyDeviceCredential(credential, room, now()) is CredentialCheck.Valid &&
                    credential.tags.single { it.firstOrNull() == "expiration" }[1].toLong() > now() + 60 &&
                    hasCredentialSealKeys(credential, savedSeals, savedPqs)) PrimaryIdentity(owner, key, credential, savedSeals, savedPqs)
                else PrimaryIdentity.createWith(owner, room, minOf(now() + 86400, saved.node.endsAt ?: Long.MAX_VALUE), now(), key, savedSeals, savedPqs)
            } finally {
                zeroSealKeys(savedSeals, savedPqs)
            }
            check(allowed())
            val idSeals = identity.sealKeys; val idPqs = identity.pqSealKeys
            try {
                saved = store.update(owner.pubkey, room) { current ->
                    val curSeals = current.sealKeys; val curPqs = current.pqSealKeys
                    try {
                        current.changed {
                            put("credential", identity.credential.toJson())
                            putNodeSealKeys(idSeals, idPqs, curSeals, curPqs)
                        }
                    } finally {
                        zeroSealKeys(curSeals, curPqs)
                    }
                }
            } finally {
                zeroSealKeys(idSeals, idPqs)
            }
            if (saved.phase == "creating") {
                val pair = NodePair(saved.node.origin, saved.node.serviceKey, owner.pubkey, saved.node.turnPorts)
                val veil = saved.veil
                val proof = veil?.let { requireNotNull(veilController) }
                // The same reservation and grant each time, or a retry would be refused.
                val forwarder = saved.forwarderGrant
                check(forwarder != null || !saved.callForwarding)
                client.enrol(pair, saved.node, owner, veil, forwarder?.device)
                check(allowed())
                if (forwarder != null) {
                    val authority = requireNotNull(saved.rootKey)
                    try { client.postGrant(saved.node, forwarder.event, LocalSigner(authority)) } finally { authority.fill(0) }
                    check(allowed())
                }
                if (proof != null) proof.authoriseRoomDevice(saved.node, identity, client, allowed, now, veil)
                check(allowed())
                val keeper = NodeKeeperAdmissions(saved.node, owner.pubkey, store, { event, authority -> client.postGrant(saved.node, event, authority) }, allowed, now)
                val admitted = requireNotNull(keeper.admit(identity.credential.toJson(), manuallyApproved = true))
                check(allowed())
                saved = store.update(owner.pubkey, room) { current -> current.changed { put("phase", "admitted"); put("grant", admitted.grant.event.toJson()) }.without("forwarderGrant") }
            }
            released = true; return NodeCreatedRoom(saved, identity)
        } finally { if (!released) key.fill(0) }
    }
}
