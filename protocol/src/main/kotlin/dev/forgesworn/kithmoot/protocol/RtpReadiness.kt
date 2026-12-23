package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Request slots from the room keeper on the pinned room socket. No
 * capture or negotiation is authorised by sending this declaration. */
fun requestRtpSlots(
    node: NodeRoomRecord, presence: RtpPresence, operator: String, serial: Long, nonce: String,
    tracks: Map<String, String>, deviceSecret: ByteArray, now: Long = System.currentTimeMillis() / 1000,
): NostrEvent {
    val record = requireNotNull(NodeRooms.read(node.wire, now, node.authority))
    require(record.event.id == node.event.id && record.room == node.room && record.room == presence.room &&
        record.authority == node.authority && NodeWire.operation.matches(presence.call) &&
        presence.epoch in 0..Int.MAX_VALUE.toLong() && NodeWire.key.matches(operator) && operator != record.authority &&
        NodeWire.integer(serial) && serial > 0 && NodeWire.operation.matches(nonce))
    val me = Schnorr.publicKeyHex(deviceSecret)
    val mine = requireNotNull(presence.devices[me])
    val endpoint = RtpEndpoint(me, mine.participant, mine.sid, mine.join, "signed-rtp-v1", tracks.toMap())
    RtpAdmission.checkEndpoint(endpoint, operator, mutableSetOf())
    val payload = buildJsonObject {
        put("type", "fleetwing-ready-v1")
        put("roomId", record.room)
        put("nodeId", record.event.id)
        put("call", presence.call)
        put("epoch", presence.epoch)
        put("operator", operator)
        put("serial", serial)
        put("nonce", nonce)
        put("endpoint", buildJsonObject {
            put("device", me)
            put("participant", endpoint.participant)
            put("sid", endpoint.sid)
            put("join", endpoint.join)
            put("profile", endpoint.profile)
            put("tracks", buildJsonObject {
                for ((role, id) in endpoint.tracks) put(role, id)
            })
        })
    }
    val ephemeral = Entropy.bytes(32)
    return try {
        wrapSignalPayload(record.room, payload, deviceSecret, record.authority, ephemeral, now,
            Entropy.bytes(32), Entropy.bytes(32), Entropy.bytes(32), record.endsAt).wrap
    } finally { ephemeral.fill(0) }
}

/** An invitation to declare tracks, never an instruction to start them.
 * The operator and requested roles come from local policy and controls. */
data class RtpChallenge(val serial: Long, val nonce: String) {
    override fun toString() = "RtpChallenge(redacted)"
}

fun readRtpChallenge(
    node: NodeRoomRecord, presence: RtpPresence, operator: String, previous: Long, roles: Set<String>,
    event: NostrEvent, deviceSecret: ByteArray, now: Long = System.currentTimeMillis() / 1000,
): RtpChallenge? = readSignalPayload(event, deviceSecret, node.room, now, SIGNAL_MAX_AGE_SECONDS) { inner, body ->
    require(inner.pubkey == node.authority && inner.tags.count { it.firstOrNull() == "p" } == 1 &&
        inner.tags.count { it.firstOrNull() == "call-id" } == 1)
    val record = requireNotNull(NodeRooms.read(node.wire, now, node.authority))
    val me = Schnorr.publicKeyHex(deviceSecret)
    val mine = presence.devices.getValue(me)
    fun text(name: String) = body.getValue(name).jsonPrimitive.also { require(it.isString) }.content
    fun number(name: String) = body.getValue(name).jsonPrimitive.let {
        require(!it.isString)
        it.long.also { n -> require(n.toString() == it.content && NodeWire.integer(n)) }
    }
    require(body.size == 12 && text("type") == "fleetwing-challenge-v1" &&
        record.authority == node.authority && record.event.id == node.event.id && text("nodeId") == record.event.id &&
        record.room == node.room && text("roomId") == record.room && presence.room == record.room &&
        text("call") == presence.call && number("epoch") == presence.epoch &&
        text("operator") == operator && NodeWire.key.matches(operator) && operator !in setOf(node.authority, me, mine.participant) &&
        text("participant") == mine.participant && text("sid") == mine.sid && text("join") == mine.join)
    val allowed = body.getValue("roles").jsonArray.map { it.jsonPrimitive.also { r -> require(r.isString) }.content }
    require(allowed.size in 1..4 && allowed.distinct() == allowed && allowed.all { it in RtpAdmission.order } &&
        ("screen-audio" !in allowed || "screen" in allowed) && roles.isNotEmpty() && allowed.containsAll(roles))
    val serial = number("serial")
    val nonce = text("nonce")
    require(previous >= 0 && serial > previous && NodeWire.operation.matches(nonce))
    RtpChallenge(serial, nonce)
}
