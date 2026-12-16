package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/*
 * A keeper room that asks before letting people in (kithmoot `src/ask-first.ts` and the
 * `ask-first`, `ask-first-state`, `link`, `approval-request` and `approval` ops of
 * `src/control.ts`). The keeper's word on its door rides the control channel, which every
 * member can write to, so it is signed by the room's authority, the inviter pinned in every
 * link, over the room id and a version: a member's app checks a copy against its pinned
 * authority, ignores one that fails, and takes only the highest version.
 */

/** Whether the room asks first ([on]), whether its keeper can ask at all ([can]), and the
 *  version: unix seconds of the last switch, 0 for a room that has never asked. */
data class AskFirstState(val on: Boolean, val can: Boolean, val version: Long)

class SignedAskFirstState(val state: AskFirstState, val sig: String)

/**
 * The keeper's word that the room's link is now the version 8 link with [bearer] (64 hex).
 * [rotatedAt] is the room's own, the one every grant on that link carries, so a member that
 * keeps the rotation from this op agrees with a grant it is handed later.
 */
class SignedRoomLink(val bearer: String, val version: Long, val rotatedAt: Long, val sig: String)

private val HEX_64 = Regex("^[0-9a-f]{64}$")
private val HEX_128 = Regex("^[0-9a-fA-F]{128}$")
private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

private fun askFirstStateMessage(roomId: String, state: AskFirstState): ByteArray {
    val room = roomId.lowercase().also { require(HEX_64.matches(it)) { "room id must be 64 hex characters" } }
    require(state.version in 0..MAX_SAFE_INTEGER) { "version must be a non-negative integer" }
    return Digests.sha256("kithmoot/v1/ask-first-state:$room:${state.version}:${if (state.on) 1 else 0}:${if (state.can) 1 else 0}"
        .toByteArray(Charsets.UTF_8))
}

private fun roomLinkMessage(roomId: String, version: Long, rotatedAt: Long, bearer: String): ByteArray {
    val room = roomId.lowercase().also { require(HEX_64.matches(it)) { "room id must be 64 hex characters" } }
    val key = bearer.lowercase().also { require(HEX_64.matches(it)) { "a link bearer is 64 hex characters" } }
    require(version in 0..MAX_SAFE_INTEGER) { "version must be a non-negative integer" }
    require(rotatedAt in 1..MAX_SAFE_INTEGER) { "rotatedAt must be a positive integer" }
    return Digests.sha256("kithmoot/v1/room-link:$room:$version:$rotatedAt:$key".toByteArray(Charsets.UTF_8))
}

private fun verifyWith(message: () -> ByteArray, sig: String, authority: String): Boolean = runCatching {
    HEX_128.matches(sig) && HEX_64.matches(authority.lowercase()) &&
        Schnorr.verify(sig.lowercase().hexToBytes(), message(), authority.lowercase().hexToBytes())
}.getOrDefault(false)

fun signAskFirstState(roomId: String, state: AskFirstState, authoritySecretKey: ByteArray, auxRand: ByteArray = Entropy.bytes(32)): String =
    Schnorr.sign(askFirstStateMessage(roomId, state), authoritySecretKey, auxRand).toHex()

fun verifyAskFirstState(roomId: String, state: AskFirstState, sig: String, authority: String): Boolean =
    verifyWith({ askFirstStateMessage(roomId, state) }, sig, authority)

fun signRoomLink(roomId: String, version: Long, rotatedAt: Long, bearer: String, authoritySecretKey: ByteArray, auxRand: ByteArray = Entropy.bytes(32)): String =
    Schnorr.sign(roomLinkMessage(roomId, version, rotatedAt, bearer), authoritySecretKey, auxRand).toHex()

fun verifyRoomLink(roomId: String, version: Long, rotatedAt: Long, bearer: String, sig: String, authority: String): Boolean =
    verifyWith({ roomLinkMessage(roomId, version, rotatedAt, bearer) }, sig, authority)

private fun controlObject(body: String): JsonObject? = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()

private fun JsonObject.flag(name: String): Boolean? =
    (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.content?.let { if (it == "true") true else if (it == "false") false else null }

private fun JsonObject.version(): Long? = get("version").exactLong()?.takeIf { it >= 0 }

private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

/** `{op: "ask-first-state", on, can, version, sig}`, as `decodeControl` reads it, or null. */
fun decodeAskFirstStateOp(body: String): SignedAskFirstState? {
    val op = controlObject(body) ?: return null
    if (op.text("op") != "ask-first-state") return null
    val on = op.flag("on") ?: return null
    val can = op.flag("can") ?: return null
    val version = op.version() ?: return null
    val sig = op.text("sig")?.takeIf { HEX_128.matches(it) }?.lowercase() ?: return null
    return SignedAskFirstState(AskFirstState(on, can, version), sig)
}

fun encodeAskFirstStateOp(signed: SignedAskFirstState): String = buildJsonObject {
    put("op", "ask-first-state"); put("on", signed.state.on); put("can", signed.state.can)
    put("version", signed.state.version); put("sig", signed.sig)
}.toString()

/** `{op: "link", bearer, version, rotatedAt, sig}`, as `decodeControl` reads it, or null: without the room's rotatedAt it is dropped. */
fun decodeRoomLinkOp(body: String): SignedRoomLink? {
    val op = controlObject(body) ?: return null
    if (op.text("op") != "link") return null
    val bearer = op.text("bearer")?.lowercase()?.takeIf { HEX_64.matches(it) } ?: return null
    val version = op.version() ?: return null
    val sig = op.text("sig")?.takeIf { HEX_128.matches(it) }?.lowercase() ?: return null
    val rotatedAt = op.get("rotatedAt").exactLong()?.takeIf { it in 1..MAX_SAFE_INTEGER } ?: return null
    return SignedRoomLink(bearer, version, rotatedAt, sig)
}

fun encodeRoomLinkOp(signed: SignedRoomLink): String = buildJsonObject {
    put("op", "link"); put("bearer", signed.bearer); put("version", signed.version); put("rotatedAt", signed.rotatedAt); put("sig", signed.sig)
}.toString()

/** An admin's request to the keeper: ask before letting people in, or stop asking. */
fun encodeAskFirstOp(on: Boolean): String = buildJsonObject { put("op", "ask-first"); put("on", on) }.toString()

/** The verdicts a knock card offers, exactly as the keeper names them. */
const val KNOCK_LET_IN = "let in"
const val KNOCK_NOT_NOW = "not now"
/** A keeper's knock card's id starts so. */
const val KNOCK_ID_PREFIX = "knock-"
/** The longest name a knock carries as written, in characters, before it is sanitised. */
private const val MAX_KNOCK_NAME = 64
private const val MAX_APPROVAL_TEXT = 500

/**
 * Somebody knocking on a keeper room's link, as the keeper put it to the room's admins: an
 * `approval-request` whose id starts [KNOCK_ID_PREFIX] and that carries `knock`. [participant]
 * is the account they proved they hold, present exactly when [verified]. [name] is a claim,
 * sanitised as any display name is.
 */
data class KeeperKnock(val id: String, val name: String?, val participant: String?, val verified: Boolean, val expiresAt: Long)

/**
 * A keeper's knock card, or null for anything else: an approval request that is not a knock,
 * one missing its `knock`, expiry or either verdict, or a `knock` that is malformed (a name of
 * more than 64 characters, a bad account, or a verified knock with no account). An unverified
 * claimed account is dropped, as `readKnock` drops it. Who sent it is the caller's to check.
 */
fun decodeKeeperKnock(body: String): KeeperKnock? {
    val op = controlObject(body) ?: return null
    if (op.text("op") != "approval-request") return null
    val id = op.text("id")?.takeIf { it.length in 1..64 && it.startsWith(KNOCK_ID_PREFIX) } ?: return null
    op.text("text")?.takeIf { it.isNotEmpty() && it.length <= MAX_APPROVAL_TEXT } ?: return null
    val options = (op["options"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null } ?: return null
    if (KNOCK_LET_IN !in options || KNOCK_NOT_NOW !in options) return null
    val expiresAt = op["expiresAt"].exactLong()?.takeIf { it > 0 } ?: return null
    val knock = op["knock"] as? JsonObject ?: return null
    val verified = knock.flag("verified") ?: return null
    val rawName = knock["name"]
    val name = if (rawName == null) null else {
        val text = (rawName as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (text.codePointCount(0, text.length) > MAX_KNOCK_NAME) return null
        DisplayName.sanitise(text)
    }
    val rawParticipant = knock["participant"]
    val participant = if (rawParticipant == null) null else
        (rawParticipant as? JsonPrimitive)?.takeIf { it.isString }?.content?.lowercase()?.takeIf { HEX_64.matches(it) } ?: return null
    // An account is carried only beside the proof that it is theirs.
    if (verified && participant == null) return null
    return KeeperKnock(id, name, participant.takeIf { verified }, verified, expiresAt)
}

/** `{op: "approval", id, verdict}`: an answer to an approval request, one of its options. */
fun encodeApprovalOp(id: String, verdict: String): String = buildJsonObject {
    put("op", "approval"); put("id", id); put("verdict", verdict)
}.toString()

/** The id and verdict of an `approval` op, or null. */
fun decodeApprovalOp(body: String): Pair<String, String>? {
    val op = controlObject(body) ?: return null
    if (op.text("op") != "approval") return null
    val id = op.text("id")?.takeIf { it.length in 1..64 } ?: return null
    val verdict = op.text("verdict")?.takeIf { it.isNotEmpty() && it.length <= 64 } ?: return null
    return id to verdict
}
