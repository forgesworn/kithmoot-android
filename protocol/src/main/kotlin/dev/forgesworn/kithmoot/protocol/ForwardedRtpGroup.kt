package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One already-approved native RTP generation. Create no live capture until
 * ready. The room owner must close this group on admission or policy change,
 * before authorising any replacement. The operator never gets a grant. */
class ForwardedRtpGroup(
    private val audience: ForwardedAudience,
    approved: Map<String, Map<String, String>>,
    private val install: Installer,
) : AutoCloseable {
    /** Initialise a native slot synchronously. For sending the pinned bridge
     * replaces the last 32 bytes with the public verification key. Never keep
     * the record. A failed install must retire its own partially created slot. */
    fun interface Installer {
        fun open(
            publication: String, send: Boolean, video: Boolean, epoch: Int, record: ByteArray, metadata: ByteArray,
        ): AutoCloseable
    }

    private val plan = approved.mapValues { it.value.toMap() }
    private val grants = ForwardedGrants(audience)
    private val slots = mutableListOf<AutoCloseable>()
    private val installed = mutableSetOf<String>()
    /** What the others were given, for one of them who asks again. Never the
     * signing seeds, which only the native senders hold. */
    private var given: JsonObject? = null
    private var closed = false

    init {
        require(audience.profile == ForwardedAudience.Profile.RTP && audience.epoch <= Int.MAX_VALUE)
        require(audience.matches(plan.keys))
        val ids = mutableSetOf<String>()
        for ((device, tracks) in plan) {
            require(tracks.size in 1..4)
            for ((role, publication) in tracks) {
                require(ids.add(publication))
                audience.binding(device, publication, role)
            }
        }
        require(plan.values.count { "screen" in it || "screen-audio" in it } <= 2)
    }

    private fun open(device: String, role: String, publication: String, material: ByteArray): String {
        val send = device == audience.local
        val record = audience.binding(device, publication, role) + publication.hexToBytes() + material
        val metadata = "kithmoot/forwarded/rtp/v1/$role/".encodeToByteArray()
        try {
            val video = role == "camera" || role == "screen"
            slots += install.open(publication, send, video, audience.epoch.toInt(), record, metadata)
            check(!closed)
            if (!send) return ""
            // A no-op or failed bridge must never put a seed on the wire.
            check((80 until 112).any { record[it] != material[it - 48] }) { "Missing verification key" }
            return publication + record.toHex().let { it.take(64) + it.drop(96) }
        } finally { record.fill(0) }
    }

    /** Returns only recipient-encrypted events. There is one set of keys in a
     * generation. [publishAgain] seals the same ones once more. */
    @Synchronized
    fun publish(
        deviceSecret: ByteArray,
        createdAt: Long = System.currentTimeMillis() / 1000,
        roomEnds: Long? = null,
    ): Map<String, NostrEvent> {
        check(!closed && audience.local !in installed)
        try {
            require(Schnorr.publicKeyHex(deviceSecret) == audience.local)
            require(roomEnds == null || roomEnds > createdAt)
            val payload = buildJsonObject {
                put("type", "fleetwing-grants-v1")
                put("roomId", audience.room)
                put("grants", buildJsonObject {
                    for ((role, publication) in plan.getValue(audience.local)) {
                        val material = Entropy.bytes(64)
                        try { put(role, open(audience.local, role, publication, material)) }
                        finally { material.fill(0) }
                    }
                })
            }
            val events = (plan.keys - audience.local).associateWith { wrap(payload, deviceSecret, it, createdAt, roomEnds) }
            installed.add(audience.local)
            given = payload
            return events
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    /** The same keys for one member who could not use them when they came. A
     * client drops an event that it has already seen, and refuses one that
     * has grown old, so the first event cannot be sent again. */
    @Synchronized
    fun publishAgain(
        deviceSecret: ByteArray,
        recipient: String,
        createdAt: Long = System.currentTimeMillis() / 1000,
        roomEnds: Long? = null,
    ): NostrEvent {
        val payload = checkNotNull(given)
        require(recipient in plan && recipient != audience.local && Schnorr.publicKeyHex(deviceSecret) == audience.local)
        require(roomEnds == null || roomEnds > createdAt)
        return wrap(payload, deviceSecret, recipient, createdAt, roomEnds)
    }

    private fun wrap(payload: JsonObject, deviceSecret: ByteArray, recipient: String, createdAt: Long, roomEnds: Long?): NostrEvent {
        val ephemeral = Entropy.bytes(32)
        try {
            return wrapSignalPayload(audience.room, payload, deviceSecret, recipient, ephemeral,
                createdAt, Entropy.bytes(32), Entropy.bytes(32), Entropy.bytes(32), roomEnds).wrap
        } finally { ephemeral.fill(0) }
    }

    @Synchronized
    fun receive(
        event: NostrEvent,
        deviceSecret: ByteArray,
        publisher: String,
        now: Long = System.currentTimeMillis() / 1000,
    ): Boolean {
        val tracks = plan[publisher] ?: return false
        if (closed || !grants.accept(event, deviceSecret, publisher, tracks, now)) return false
        return installReceived(publisher, tracks)
    }

    /** Resolve an unknown sender in one authenticated envelope read. No
     * publisher hint or trial decryption for each other member is needed. */
    @Synchronized
    fun receiveFrom(
        event: NostrEvent,
        deviceSecret: ByteArray,
        now: Long = System.currentTimeMillis() / 1000,
    ): String? {
        if (closed) return null
        val publisher = grants.acceptFrom(event, deviceSecret, plan, now) ?: return null
        return publisher.takeIf { installReceived(it, plan.getValue(it)) }
    }

    private fun installReceived(publisher: String, tracks: Map<String, String>): Boolean {
        try {
            for (role in tracks.keys) {
                check(grants.consume(publisher, role) { pub, keys -> open(publisher, role, pub, keys) })
            }
            return installed.add(publisher)
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    @Synchronized
    fun ready(): Boolean = !closed && installed == plan.keys

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        installed.clear()
        given = null
        grants.close()
        var failed: Throwable? = null
        for (slot in slots) {
            try { slot.close() } catch (failure: Throwable) { if (failed == null) failed = failure }
        }
        slots.clear()
        failed?.let { throw it }
    }
}
