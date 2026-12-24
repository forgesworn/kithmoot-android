package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.normaliseHex
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Who sent these media keys to this device, and when. It says nothing about
 * whether they may be used: only the approved receiver can decide that. */
fun rtpGrantSender(
    event: NostrEvent, recipient: ByteArray, room: String, now: Long = System.currentTimeMillis() / 1000,
): Pair<String, Long>? = readSignalPayload(event, recipient, room, now, SIGNAL_MAX_AGE_SECONDS) { inner, body ->
    require(inner.tags.count { it.firstOrNull() == "p" } == 1)
    require(inner.tags.count { it.firstOrNull() == "call-id" } == 1)
    require(body.keys == setOf("type", "roomId", "grants"))
    require(body["type"] == JsonPrimitive("fleetwing-grants-v1") && body.getValue("roomId").jsonPrimitive.isString)
    val records = body.getValue("grants").jsonObject
    require(records.size in 1..4 && records.values.all {
        val record = it.jsonPrimitive
        record.isString && record.content.length == 224
    })
    inner.pubkey.normaliseHex() to inner.createdAt
}

/**
 * The room can deliver a peer's private envelope before this listener's
 * keeper decision. Retain at most one ciphertext per current remote device
 * on the serial call executor. Nothing is installed here. The approved
 * receiver must check every envelope again against the actual generation.
 */
class PendingRtpGrants(
    private val local: String,
    private val presence: () -> RtpPresence?,
) : AutoCloseable {
    private val initial = requireNotNull(presence()).let { it.copy(devices = it.devices.toMap()) }
    private val envelopes = mutableMapOf<String, Pair<Long, NostrEvent>>()
    private var closed = false
    val size get() = envelopes.size

    init { require(local in initial.devices && initial.devices.size in 2..32) }

    private fun current(): Boolean {
        if (!closed && runCatching { presence()?.shows(initial) == true }.getOrDefault(false)) return true
        close()
        return false
    }

    fun stage(
        event: NostrEvent,
        recipient: ByteArray,
        now: Long = System.currentTimeMillis() / 1000,
    ): Boolean {
        if (!current()) return false
        if (Schnorr.publicKeyHex(recipient) != local) return false
        val (device, createdAt) = rtpGrantSender(event, recipient, initial.room, now) ?: return false
        if (device == local || device !in initial.devices) return false
        val previous = envelopes[device]
        if (previous != null && previous.first >= createdAt || !current()) return false
        envelopes[device] = createdAt to event.copy(tags = event.tags.map { it.toList() })
        return true
    }

    /** One handover to an approved owner. The receiver checks expiry,
     * authenticated sender and exact publication bindings at delivery. */
    fun drain(approval: SignedRtpCall.Active, receive: (NostrEvent) -> Unit) {
        try {
            check(current() && approval.admits(local, initial))
            val events = envelopes.values.map { it.second }
            envelopes.clear()
            for (event in events) {
                check(current() && approval.current())
                receive(event)
            }
        } finally { close() }
    }

    override fun close() {
        closed = true
        envelopes.clear()
    }
}
