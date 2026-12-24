package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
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

/** One invitation per current join, by device, for those in [to]. It names no
 * other recipient and carries no secret. A role is a ceiling on that device's
 * own choice. */
fun sealRtpChallenges(
    node: NodeRoomRecord, presence: RtpPresence, operator: String, serial: Long, nonce: String,
    allowed: Map<String, Set<String>>, authority: ByteArray, now: Long = System.currentTimeMillis() / 1000,
    to: Set<String> = allowed.keys,
): Map<String, NostrEvent> {
    val record = requireNotNull(NodeRooms.read(node.wire, now, node.authority))
    require(record.event.id == node.event.id && record.room == presence.room && Schnorr.publicKeyHex(authority) == node.authority &&
        NodeWire.operation.matches(presence.call) && presence.epoch in 0..Int.MAX_VALUE.toLong() &&
        NodeWire.key.matches(operator) && operator != node.authority &&
        NodeWire.integer(serial) && serial > 0 && NodeWire.operation.matches(nonce) && allowed.size in 2..32)
    return allowed.filterKeys { it in to }.mapValues { (device, roles) ->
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

/** The keeper wraps its approval for each approved join, or for the one it is
 * sent to again. The relay sees the recipient, and no roster, call or signing
 * key. */
fun sealRtpDecisions(
    node: NodeRoomRecord, plan: RtpPlan, permit: RtpPermit, authority: ByteArray, now: Long = System.currentTimeMillis() / 1000,
    to: String? = null,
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
    return plan.members.filter { to == null || it.device == to }.associate { it.device to seal(node, body, authority, it.device, now, permit.expires) }
}

private fun once(inner: NostrEvent) = inner.tags.count { it.firstOrNull() == "p" } == 1 && inner.tags.count { it.firstOrNull() == "call-id" } == 1

/** One device's answer to an invitation, or the same said again because the
 * approval never came. Nothing in it is a right to anything: the keeper
 * compares it with the round, the room's roster and what it permits. */
class RtpRequest internal constructor(val call: String, val epoch: Long, val operator: String, val serial: Long, val nonce: String,
    val endpoint: RtpEndpoint) {
    override fun toString() = "RtpRequest(redacted)"
}

fun readRtpRequest(node: NodeRoomRecord, event: NostrEvent, authority: ByteArray, now: Long = System.currentTimeMillis() / 1000): RtpRequest? =
    readSignalPayload(event, authority, node.room, now, SIGNAL_MAX_AGE_SECONDS) { inner, body ->
        require(once(inner) && body.keys == setOf("type", "roomId", "nodeId", "call", "epoch", "operator", "serial", "nonce", "endpoint"))
        require(NodeWire.string(body["type"]) == "fleetwing-ready-v1" && NodeWire.string(body["roomId"]) == node.room && NodeWire.string(body["nodeId"]) == node.event.id)
        val row = body.getValue("endpoint").jsonObject
        require(row.keys == setOf("device", "participant", "sid", "join", "profile", "tracks") && NodeWire.string(row["device"]) == inner.pubkey)
        val operator = NodeWire.string(body["operator"])
        val endpoint = RtpEndpoint(NodeWire.string(row["device"]), NodeWire.string(row["participant"]), NodeWire.string(row["sid"]), NodeWire.string(row["join"]), NodeWire.string(row["profile"]),
            row.getValue("tracks").jsonObject.mapValues { NodeWire.string(it.value) })
        RtpAdmission.checkEndpoint(endpoint, operator, mutableSetOf())
        RtpRequest(NodeWire.string(body["call"]), NodeWire.number(body["epoch"]), operator, NodeWire.number(body["serial"]), NodeWire.string(body["nonce"]), endpoint)
    }

/** From one of the owner's devices to the others, all of which hold the
 * room's key: this one keeps the call, or has just stopped. */
data class RtpKeeping(val device: String, val since: Long, val done: Boolean = false)

fun sealRtpKeeping(node: NodeRoomRecord, call: String, keeping: RtpKeeping, authority: ByteArray, now: Long = System.currentTimeMillis() / 1000): NostrEvent {
    require(NodeWire.operation.matches(call) && NodeWire.key.matches(keeping.device) && NodeWire.integer(keeping.since))
    return seal(node, buildJsonObject {
        put("type", "fleetwing-keeper-v1"); put("roomId", node.room); put("nodeId", node.event.id); put("call", call)
        put("device", keeping.device); put("since", keeping.since); put("done", keeping.done)
    }, authority, node.authority, now, node.endsAt)
}

/** Only somebody who holds the room's key may say so. */
fun readRtpKeeping(node: NodeRoomRecord, call: String, event: NostrEvent, authority: ByteArray, now: Long = System.currentTimeMillis() / 1000): RtpKeeping? =
    readSignalPayload(event, authority, node.room, now, SIGNAL_MAX_AGE_SECONDS) { inner, body ->
        require(inner.pubkey == node.authority && once(inner) && body.keys == setOf("type", "roomId", "nodeId", "call", "device", "since", "done"))
        require(NodeWire.string(body["type"]) == "fleetwing-keeper-v1" && NodeWire.string(body["roomId"]) == node.room && NodeWire.string(body["nodeId"]) == node.event.id && NodeWire.string(body["call"]) == call)
        RtpKeeping(NodeWire.string(body["device"]), NodeWire.number(body["since"]), NodeWire.boolean(body["done"])).also { require(NodeWire.key.matches(it.device)) }
    }

/** What the node is told of an approval. The order is that of the private
 * signed decision. A routing label conveys no right to connect, and the
 * forwarder gets the routes without the devices. */
class RtpRoutes internal constructor(val digest: String, val expires: Long, val devices: List<String>, val sources: JsonArray) {
    override fun toString() = "RtpRoutes(redacted)"
}

fun projectRtpRoutes(node: NodeRoomRecord, plan: RtpPlan, permit: RtpPermit, now: Long = System.currentTimeMillis() / 1000): RtpRoutes {
    val digest = RtpAdmission.verify(node, plan, permit, now)
    return RtpRoutes(digest, permit.expires, plan.members.map { it.device }, buildJsonArray {
        for (member in plan.members) add(buildJsonArray {
            val sender = RtpAdmission.routingLabel(digest, member.device, member.join)
            fun source(role: String, audio: String?, video: String?) {
                if (audio == null && video == null) return
                add(buildJsonObject {
                    put("sender", sender); put("role", role)
                    audio?.let { putJsonObject("audio") { put("sender", sender); put("id", it) } }
                    video?.let { putJsonObject("video") { put("sender", sender); put("id", it) } }
                })
            }
            source("camera", member.tracks["mic"], member.tracks["camera"])
            source("screen", member.tracks["screen-audio"], member.tracks["screen"])
        })
    })
}
