package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.normaliseHex
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** An experimental receiver for one authorised snapshot. Close on every
 * membership, permission or join change. No grants go to the mesh. */
class ForwardedGrants(private val audience: ForwardedAudience) : AutoCloseable {
    private val accepted = mutableMapOf<String, Map<String, String>>()
    private val publications = mutableSetOf<String>()
    private val pending = mutableMapOf<String, ByteArray>()
    private var closed = false

    /** Expected publication IDs and publisher must come from room admission. */
    @Synchronized
    fun accept(
        event: NostrEvent,
        recipientSecretKey: ByteArray,
        publisher: String,
        expected: Map<String, String>,
        now: Long = System.currentTimeMillis() / 1000,
    ): Boolean {
        if (closed || publisher == audience.local || publisher in accepted || expected.size !in 1..4) return false
        return acceptFrom(event, recipientSecretKey, mapOf(publisher to expected), now) == publisher
    }

    /** The outer key is ephemeral. Resolve the sender only after checking
     * the addressed inner event, against the current approved snapshot. */
    @Synchronized
    internal fun acceptFrom(
        event: NostrEvent,
        recipientSecretKey: ByteArray,
        approved: Map<String, Map<String, String>>,
        now: Long,
    ): String? {
        if (closed) return null
        return readSignalPayload(event, recipientSecretKey, audience.room, now, SIGNAL_MAX_AGE_SECONDS) { inner, json ->
            require(Schnorr.publicKeyHex(recipientSecretKey) == audience.local)
            val publisher = inner.pubkey.normaliseHex()
            require(publisher != audience.local && publisher !in accepted)
            val expected = approved.getValue(publisher)
            require(expected.size in 1..4)
            require(inner.tags.count { it.firstOrNull() == "call-id" } == 1)
            require(inner.tags.count { it.firstOrNull() == "p" } == 1)
            require(json.keys == setOf("type", "roomId", "grants"))
            require(json["type"] == JsonPrimitive("fleetwing-grants-v1"))
            require(json.getValue("roomId").jsonPrimitive.isString)
            val records = json.getValue("grants").jsonObject
            require(records.keys == expected.keys && expected.values.toSet().size == expected.size)
            val staged = mutableMapOf<String, ByteArray>()
            try {
                for ((role, value) in records) {
                    val publication = expected.getValue(role)
                    require(publication !in publications)
                    val record = value.jsonPrimitive
                    require(record.isString && grant.matches(record.content))
                    val binding = audience.binding(publisher, publication, role).toHex()
                    require(record.content.startsWith(publication + binding))
                    staged[publication] = record.content.substring(96).hexToBytes()
                }
                accepted[publisher] = expected.toMap()
                publications.addAll(staged.keys)
                pending.putAll(staged)
                staged.clear()
                publisher
            } finally {
                staged.values.forEach { it.fill(0) }
            }
        }
    }

    /** Consume each key pair once. A native receiver must copy it before
     * returning. The caller retires any installed receivers on withdrawal. */
    @Synchronized
    fun consume(publisher: String, role: String, install: (String, ByteArray) -> Unit): Boolean {
        val publication = accepted[publisher]?.get(role) ?: return false
        val keys = pending.remove(publication) ?: return false
        try { install(publication, keys) } finally { keys.fill(0) }
        return true
    }

    @Synchronized
    override fun close() {
        closed = true
        pending.values.forEach { it.fill(0) }
        pending.clear()
        accepted.clear()
        publications.clear()
    }

    private companion object {
        val grant = Regex("[0-9a-f]{224}")
    }
}
