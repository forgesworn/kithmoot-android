package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Schnorr
import kotlinx.serialization.json.*

/** A keeper decision for this exact room and device. A successful read
 * still requires the current roster and serial checks in SignedRtpCall. */
class RtpDecision internal constructor(val plan: RtpPlan, val permit: RtpPermit, val digest: String) {
    override fun toString() = "RtpDecision(redacted)"
}

private fun JsonElement.text() = jsonPrimitive.also { require(it.isString) }.content
private fun JsonObject.text(field: String) = getValue(field).text()
private fun JsonObject.number(field: String) = getValue(field).jsonPrimitive.let {
    require(!it.isString)
    it.long.also { n -> require(n.toString() == it.content) }
}

fun readRtpDecision(
    node: NodeRoomRecord, wrap: NostrEvent, recipient: ByteArray,
    now: Long = System.currentTimeMillis() / 1000,
): RtpDecision? = readSignalPayload(wrap, recipient, node.room, now, SIGNAL_MAX_AGE_SECONDS) { inner, body ->
    require(inner.pubkey == node.authority)
    require(inner.tags.count { it.firstOrNull() == "p" } == 1)
    require(inner.tags.count { it.firstOrNull() == "call-id" } == 1)
    require(body.keys == setOf("type", "roomId", "plan", "permit"))
    require(body.text("type") == "fleetwing-permit-v1" && body.text("roomId") == node.room)
    val plan = body.getValue("plan").jsonObject.let { obj ->
        require(obj.keys == setOf("room", "call", "epoch", "serial", "operator", "members", "nonce"))
        val members = obj.getValue("members").jsonArray
        require(members.size in 2..32)
        RtpPlan(obj.text("room"), obj.text("call"), obj.number("epoch"), obj.text("operator"),
            obj.number("serial"), obj.text("nonce"), members.map { item ->
                val row = item.jsonObject
                require(row.keys == setOf("device", "participant", "sid", "join", "profile", "tracks"))
                RtpEndpoint(row.text("device"), row.text("participant"), row.text("sid"), row.text("join"),
                    row.text("profile"), row.getValue("tracks").jsonObject.mapValues { it.value.text() })
            })
    }
    val permit = body.getValue("permit").jsonObject.let { obj ->
        require(obj.keys == setOf("issued", "expires", "signature"))
        RtpPermit(obj.number("issued"), obj.number("expires"), obj.text("signature"))
    }
    val device = Schnorr.publicKeyHex(recipient)
    require(plan.members.any { it.device == device })
    RtpDecision(plan, permit, RtpAdmission.verify(node, plan, permit, now))
}
