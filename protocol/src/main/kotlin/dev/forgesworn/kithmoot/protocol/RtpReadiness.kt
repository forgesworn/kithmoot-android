package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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
