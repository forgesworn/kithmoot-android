package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private fun seal(node: NodeRoomRecord, body: JsonObject, authority: ByteArray, device: String, now: Long, ends: Long?): NostrEvent {
    val ephemeral = Entropy.bytes(32)
    return try {
        wrapSignalPayload(node.room, body, authority, device, ephemeral, now,
            Entropy.bytes(32), Entropy.bytes(32), Entropy.bytes(32), ends).wrap
    } finally { ephemeral.fill(0) }
}

/** One invitation per current join, by device. It names no other recipient
 * and carries no secret. A role is a ceiling on that device's own choice. */
fun sealRtpChallenges(
    node: NodeRoomRecord, presence: RtpPresence, operator: String, serial: Long, nonce: String,
    allowed: Map<String, Set<String>>, authority: ByteArray, now: Long = System.currentTimeMillis() / 1000,
): Map<String, NostrEvent> {
    val record = requireNotNull(NodeRooms.read(node.wire, now, node.authority))
    require(record.event.id == node.event.id && record.room == presence.room && Schnorr.publicKeyHex(authority) == node.authority &&
        NodeWire.operation.matches(presence.call) && presence.epoch in 0..Int.MAX_VALUE.toLong() &&
        NodeWire.key.matches(operator) && operator != node.authority &&
        NodeWire.integer(serial) && serial > 0 && NodeWire.operation.matches(nonce) && allowed.size in 2..32)
    return allowed.mapValues { (device, roles) ->
        val member = presence.devices.getValue(device)
        require(operator != device && operator != member.participant && roles.isNotEmpty() &&
            RtpAdmission.order.containsAll(roles) && ("screen-audio" !in roles || "screen" in roles))
        seal(node, buildJsonObject {
            put("type", "fleetwing-challenge-v1"); put("roomId", node.room); put("nodeId", node.event.id)
            put("call", presence.call); put("epoch", presence.epoch); put("operator", operator)
            put("serial", serial); put("nonce", nonce)
            put("participant", member.participant); put("sid", member.sid); put("join", member.join)
            putJsonArray("roles") { RtpAdmission.order.filter { it in roles }.forEach { add(it) } }
        }, authority, device, now, node.endsAt)
    }
}

/** The keeper wraps its approval for each approved join. The relay sees the
 * recipient, and no roster, call or signing key. */
fun sealRtpDecisions(
    node: NodeRoomRecord, plan: RtpPlan, permit: RtpPermit, authority: ByteArray, now: Long = System.currentTimeMillis() / 1000,
): Map<String, NostrEvent> {
    require(Schnorr.publicKeyHex(authority) == node.authority)
    RtpAdmission.verify(node, plan, permit, now)
    val body = buildJsonObject {
        put("type", "fleetwing-permit-v1"); put("roomId", node.room)
        putJsonObject("plan") {
            put("room", plan.room); put("call", plan.call); put("epoch", plan.epoch); put("serial", plan.serial)
            put("operator", plan.operator)
            putJsonArray("members") {
                for (m in plan.members) add(buildJsonObject {
                    put("device", m.device); put("participant", m.participant); put("sid", m.sid); put("join", m.join)
                    put("profile", m.profile)
                    putJsonObject("tracks") { for ((role, id) in m.tracks) put(role, id) }
                })
            }
            put("nonce", plan.nonce)
        }
        putJsonObject("permit") { put("issued", permit.issued); put("expires", permit.expires); put("signature", permit.signature) }
    }
    return plan.members.associate { it.device to seal(node, body, authority, it.device, now, permit.expires) }
}
