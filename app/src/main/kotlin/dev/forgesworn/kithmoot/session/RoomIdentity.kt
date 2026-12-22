package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.CredentialCheck
import dev.forgesworn.kithmoot.protocol.KIND_DEVICE_CREDENTIAL
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.PqSealDecryptKey
import dev.forgesworn.kithmoot.protocol.PqSealKey
import dev.forgesworn.kithmoot.protocol.credentialPqSeal
import dev.forgesworn.kithmoot.protocol.credentialSeal
import dev.forgesworn.kithmoot.protocol.createDeviceCredential
import dev.forgesworn.kithmoot.protocol.generatePqSealKey
import dev.forgesworn.kithmoot.protocol.generateSealKey
import dev.forgesworn.kithmoot.protocol.pqSealFromSeed
import dev.forgesworn.kithmoot.protocol.verifyDeviceCredential

/**
 * Who this device is in one room.
 *
 * A participant is a person; a device is one of the things they are sitting in
 * front of. Every device signs for itself with its own key and carries a
 * credential, signed by the participant key, saying it may speak for that
 * person in that room.
 */
sealed interface RoomIdentity {
    /** The key this device signs its own events with. */
    val deviceSecretKey: ByteArray
    val devicePubkey: String

    /** The person. Everyone's devices group under this. */
    val participant: String

    /** The participant's signed statement that this device speaks for them here. */
    val credential: NostrEvent

    val sealKeys: List<ByteArray> get() = emptyList()
    val pqSealKeys: List<PqSealDecryptKey> get() = emptyList()
    val activePqSealEk: String? get() = null
}

private const val MAX_STORED_SEAL_KEYS = 128

/**
 * The device that can speak for the participant key: it holds the key, or it
 * holds the way to the signer that does. It is the only one that can enrol
 * another device, because enrolling means signing a credential.
 */
class PrimaryIdentity(
    /** Whoever signs as the person: a key held here, a signer app, a bunker. */
    val signer: ParticipantSigner,
    override val deviceSecretKey: ByteArray,
    credential: NostrEvent,
    initialSealKeys: List<ByteArray> = emptyList(),
    initialPqSealKeys: List<PqSealDecryptKey> = emptyList(),
) : RoomIdentity {

    override val devicePubkey: String = Schnorr.publicKeyHex(deviceSecretKey)
    override val participant: String = signer.pubkey

    private val sealLock = Any()
    private val heldSealKeys = ArrayDeque<ByteArray>()
    private val heldPqKeys = ArrayDeque<PqSealDecryptKey>()
    private val cachedPqEks = HashMap<String, String>()

    init {
        initialSealKeys.take(MAX_STORED_SEAL_KEYS).forEach { heldSealKeys.addLast(it.copyOf()) }
        initialPqSealKeys.take(MAX_STORED_SEAL_KEYS).forEach { entry ->
            val ek = entry.pqEk ?: pqSealFromSeed(entry.pqSeed).ek
            heldPqKeys.addLast(PqSealDecryptKey(entry.pqSeed, entry.sealSk, ek))
        }
    }

    override val sealKeys: List<ByteArray>
        get() = synchronized(sealLock) { heldSealKeys.map { it.copyOf() } }

    override val pqSealKeys: List<PqSealDecryptKey>
        get() = synchronized(sealLock) { heldPqKeys.map { PqSealDecryptKey(it.pqSeed, it.sealSk, it.pqEk) } }

    override val activePqSealEk: String?
        get() = synchronized(sealLock) {
            val commitment = credentialPqSeal(credential) ?: return@synchronized null
            cachedPqEks[commitment] ?: run {
                val found = heldPqKeys.firstNotNullOfOrNull { entry ->
                    val pq = pqSealFromSeed(entry.pqSeed)
                    if (pq.commitment.equals(commitment, ignoreCase = true)) {
                        cachedPqEks[pq.commitment] = pq.ekBase64
                        pq.ekBase64
                    } else null
                }
                found
            }
        }

    internal fun adoptSealPair(sealSk: ByteArray? = null, pqKey: PqSealKey? = null) = synchronized(sealLock) {
        if (sealSk != null && sealSk.size == 32) {
            heldSealKeys.removeAll { it.contentEquals(sealSk) }
            heldSealKeys.addFirst(sealSk.copyOf())
            while (heldSealKeys.size > MAX_STORED_SEAL_KEYS) heldSealKeys.removeLast().fill(0)
        }
        if (pqKey != null) {
            heldPqKeys.removeAll { it.pqSeed.contentEquals(pqKey.seed) }
            heldPqKeys.addFirst(PqSealDecryptKey(pqKey.seed, sealSk, pqKey.ek))
            cachedPqEks[pqKey.commitment] = pqKey.ekBase64
            while (heldPqKeys.size > MAX_STORED_SEAL_KEYS) heldPqKeys.removeLast().pqSeed.fill(0)
        }
    }

    internal fun adoptDecryptKeys(seals: List<ByteArray>, pqs: List<PqSealDecryptKey>) = synchronized(sealLock) {
        for (sk in seals.asReversed()) {
            if (sk.size != 32) continue
            heldSealKeys.removeAll { it.contentEquals(sk) }
            heldSealKeys.addFirst(sk.copyOf())
            while (heldSealKeys.size > MAX_STORED_SEAL_KEYS) heldSealKeys.removeLast().fill(0)
        }
        for (pq in pqs.asReversed()) {
            heldPqKeys.removeAll { it.pqSeed.contentEquals(pq.pqSeed) }
            heldPqKeys.addFirst(PqSealDecryptKey(pq.pqSeed, pq.sealSk, pq.pqEk))
            while (heldPqKeys.size > MAX_STORED_SEAL_KEYS) heldPqKeys.removeLast().pqSeed.fill(0)
        }
    }

    /**
     * The credential this device signs under now. It changes only when an open
     * room renews it ([adoptRenewed]), and everything that signs reads it at
     * the moment it signs, so roster entries, messages and call signals all
     * carry the new one from then on.
     */
    @Volatile override var credential: NostrEvent = credential
        private set

    /**
     * Takes up [renewed] in place of the current credential, after checking it
     * authorises this same device for this same person in [roomId] at [at],
     * and lasts longer than the one it replaces.
     */
    internal fun adoptRenewed(renewed: NostrEvent, roomId: String, at: Long) {
        val check = verifyDeviceCredential(renewed, roomId, at)
        require(check is CredentialCheck.Valid && check.device == devicePubkey && check.participant == participant) {
            "The signer did not produce a usable credential"
        }
        synchronized(this) {
            val current = credential
            val expires = renewed.tagValue("expiration")?.toLongOrNull() ?: 0L
            if (expires > (current.tagValue("expiration")?.toLongOrNull() ?: 0L)) credential = renewed
        }
    }

    /** The participant key, when this device holds one; a signed-in account keeps its key elsewhere. */
    internal fun participantKeyForStorage(): ByteArray? = (signer as? LocalSigner)?.secretKeyForStorage()

    /**
     * Mints a credential for another of this person's devices, so it can join
     * the room as them without ever being handed the participant key. With a
     * remote signer this is a round trip the person may have to approve.
     */
    suspend fun enrol(
        devicePubkey: String,
        roomId: String,
        expiresAt: Long,
        createdAt: Long,
        seal: String? = null,
        pqSeal: String? = null,
    ): NostrEvent {
        val tags = buildList {
            add(listOf("d", roomId))
            add(listOf("device", devicePubkey))
            add(listOf("expiration", expiresAt.toString()))
            seal?.let { add(listOf("seal", it)) }
            pqSeal?.let { add(listOf("pqseal", it)) }
        }
        return signer.sign(
            kind = KIND_DEVICE_CREDENTIAL,
            createdAt = createdAt,
            tags = tags,
            content = "",
        )
    }

    /** Renew this device's own credential with a fresh classical + PQ seal keypair. */
    suspend fun enrolSelf(
        roomId: String,
        expiresAt: Long,
        createdAt: Long,
    ): NostrEvent {
        val seal = generateSealKey()
        val pq = generatePqSealKey()
        return try {
            val minted = enrol(devicePubkey, roomId, expiresAt, createdAt, seal = seal.pubkey, pqSeal = pq.commitment)
            adoptSealPair(seal.secretKey, pq)
            minted
        } finally {
            seal.secretKey.fill(0)
            pq.seed.fill(0)
        }
    }

    companion object {
        /** Creates a participant key here and their first device in one go. */
        fun create(
            roomId: String,
            expiresAt: Long,
            createdAt: Long,
            participantSecretKey: ByteArray = Entropy.bytes(32),
            deviceSecretKey: ByteArray = Entropy.bytes(32),
            initialSealKeys: List<ByteArray> = emptyList(),
            initialPqSealKeys: List<PqSealDecryptKey> = emptyList(),
        ): PrimaryIdentity {
            val seal = generateSealKey()
            val pq = generatePqSealKey()
            return try {
                val id = PrimaryIdentity(
                    signer = LocalSigner(participantSecretKey),
                    deviceSecretKey = deviceSecretKey,
                    credential = createDeviceCredential(
                        participantSecretKey = participantSecretKey,
                        devicePubkey = Schnorr.publicKeyHex(deviceSecretKey),
                        roomId = roomId,
                        expiresAt = expiresAt,
                        createdAt = createdAt,
                        seal = seal.pubkey,
                        pqSeal = pq.commitment,
                    ),
                    initialSealKeys = initialSealKeys,
                    initialPqSealKeys = initialPqSealKeys,
                )
                id.adoptSealPair(seal.secretKey, pq)
                id
            } finally {
                seal.secretKey.fill(0)
                pq.seed.fill(0)
            }
        }

        /** A first device for a person whose key is with a signer: one signature, on the device credential. */
        suspend fun createWith(
            signer: ParticipantSigner,
            roomId: String,
            expiresAt: Long,
            createdAt: Long,
            deviceSecretKey: ByteArray = Entropy.bytes(32),
            initialSealKeys: List<ByteArray> = emptyList(),
            initialPqSealKeys: List<PqSealDecryptKey> = emptyList(),
        ): PrimaryIdentity {
            val devicePubkey = Schnorr.publicKeyHex(deviceSecretKey)
            val seal = generateSealKey()
            val pq = generatePqSealKey()
            return try {
                val credential = signer.sign(
                    kind = KIND_DEVICE_CREDENTIAL,
                    createdAt = createdAt,
                    tags = listOf(
                        listOf("d", roomId),
                        listOf("device", devicePubkey),
                        listOf("expiration", expiresAt.toString()),
                        listOf("seal", seal.pubkey),
                        listOf("pqseal", pq.commitment),
                    ),
                    content = "",
                )
                val check = verifyDeviceCredential(credential, roomId, createdAt)
                require(check is CredentialCheck.Valid && check.device == devicePubkey && check.participant == signer.pubkey) {
                    "The signer did not produce a usable credential"
                }
                val id = PrimaryIdentity(signer, deviceSecretKey, credential, initialSealKeys, initialPqSealKeys)
                id.adoptSealPair(seal.secretKey, pq)
                id
            } finally {
                seal.secretKey.fill(0)
                pq.seed.fill(0)
            }
        }
    }
}

/**
 * A second device, working from a credential and its own key and **nothing
 * else**.
 *
 * There is deliberately no field here that could hold the participant key, and
 * no constructor that accepts one. A phone that joins a room as your second
 * screen is a phone you can lose; what it can do when lost is bounded by the
 * one room its credential names and the expiry it was given, and the worst case
 * never includes losing the identity itself.
 */
class SecondaryIdentity private constructor(
    override val deviceSecretKey: ByteArray,
    override val credential: NostrEvent,
    override val participant: String,
) : RoomIdentity {

    override val devicePubkey: String = Schnorr.publicKeyHex(deviceSecretKey)
    override val sealKeys: List<ByteArray>
        get() = sealBundle(this)?.sealKeys?.map { it.copyOf() } ?: emptyList()
    override val pqSealKeys: List<PqSealDecryptKey>
        get() = sealBundle(this)?.pqSealKeys?.map { PqSealDecryptKey(it.pqSeed, it.sealSk, it.pqEk) } ?: emptyList()
    override val activePqSealEk: String?
        get() = sealBundle(this)?.activePqSealEk

    private class SealBundle(
        val sealKeys: List<ByteArray>,
        val pqSealKeys: List<PqSealDecryptKey>,
        val activePqSealEk: String?,
    )

    companion object {
        private val sealBundles = java.util.WeakHashMap<SecondaryIdentity, SealBundle>()

        private fun sealBundle(id: SecondaryIdentity): SealBundle? = synchronized(sealBundles) { sealBundles[id] }

        /**
         * Takes up a credential, or returns null if it does not actually
         * authorise this device in this room. The participant is read off the
         * credential's signer rather than taken on trust from the caller.
         */
        fun adopt(
            credential: NostrEvent,
            deviceSecretKey: ByteArray,
            roomId: String,
            now: Long,
            initialSealKeys: List<ByteArray> = emptyList(),
            initialPqSealKeys: List<PqSealDecryptKey> = emptyList(),
        ): SecondaryIdentity? {
            val devicePubkey = Schnorr.publicKeyHex(deviceSecretKey)
            val check = verifyDeviceCredential(credential, roomId, now)
            if (check !is CredentialCheck.Valid) return null
            if (check.device != devicePubkey) return null
            val identity = SecondaryIdentity(deviceSecretKey, credential, check.participant)
            if (initialSealKeys.isNotEmpty() || initialPqSealKeys.isNotEmpty()) {
                val seals = initialSealKeys.map { it.copyOf() }
                val pqs = initialPqSealKeys.map { PqSealDecryptKey(it.pqSeed, it.sealSk, it.pqEk) }
                val activeEk = credentialPqSeal(credential)?.let { commitment ->
                    pqs.firstNotNullOfOrNull { entry ->
                        val pq = pqSealFromSeed(entry.pqSeed)
                        if (pq.commitment.equals(commitment, ignoreCase = true)) pq.ekBase64 else null
                    }
                }
                synchronized(sealBundles) {
                    sealBundles[identity] = SealBundle(seals, pqs, activeEk)
                }
            }
            return identity
        }
    }
}
