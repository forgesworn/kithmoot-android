package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
private const val MAX_VERSION = MAX_SAFE_INTEGER - 2_592_000L
val MESSAGE_TIMER_SECONDS: List<Long> = listOf(0L, 300L, 3_600L, 86_400L, 604_800L, 2_592_000L)
private val TIMER_SECONDS = MESSAGE_TIMER_SECONDS.toSet()
private val HEX_ID = Regex("[0-9a-fA-F]{64}")
private val SIGNATURE = Regex("[0-9a-f]{128}")

/** An authority-signed setting; [version] is its effective Unix second. */
data class RoomMessageTimer(val version: Long, val seconds: Long, val sig: String)

private fun validTimer(timer: RoomMessageTimer): Boolean =
    timer.version in 1..MAX_VERSION && timer.seconds in TIMER_SECONDS && SIGNATURE.matches(timer.sig)

/** The exact digest signed by the web authority. */
fun roomMessageTimerDigest(roomId: String, version: Long, seconds: Long): ByteArray {
    require(HEX_ID.matches(roomId) && version in 1..MAX_VERSION && seconds in TIMER_SECONDS) { "Invalid room message timer" }
    return Digests.sha256("kithmoot/v1/message-timer:${roomId.lowercase()}:$version:$seconds".toByteArray(Charsets.UTF_8))
}

fun signRoomMessageTimer(
    roomId: String,
    version: Long,
    seconds: Long,
    authoritySecretKey: ByteArray,
    auxRand: ByteArray = Entropy.bytes(32),
): RoomMessageTimer {
    val sig = Schnorr.sign(roomMessageTimerDigest(roomId, version, seconds), authoritySecretKey, auxRand).toHex()
    return RoomMessageTimer(version, seconds, sig)
}

fun verifyRoomMessageTimer(roomId: String, authority: String, timer: RoomMessageTimer): Boolean = runCatching {
    validTimer(timer) && HEX_ID.matches(authority) && Schnorr.verify(
        timer.sig.hexToBytes(), roomMessageTimerDigest(roomId, timer.version, timer.seconds), authority.hexToBytes(),
    )
}.getOrDefault(false)

/** Accept the same four-field JSON object as the web control decoder. */
fun decodeRoomMessageTimer(body: String): RoomMessageTimer? = runCatching {
    val obj = Json.parseToJsonElement(body) as? JsonObject ?: return null
    if (obj.keys != setOf("op", "version", "seconds", "sig")) return null
    val op = obj["op"] as? JsonPrimitive ?: return null
    val sig = obj["sig"] as? JsonPrimitive ?: return null
    if (!op.isString || op.content != "message-timer" || !sig.isString) return null
    fun integer(name: String): Long? {
        val value = obj[name] as? JsonPrimitive ?: return null
        if (value.isString) return null
        val number = value.content.toDoubleOrNull() ?: return null
        if (!number.isFinite() || number < -MAX_SAFE_INTEGER.toDouble() || number > MAX_SAFE_INTEGER.toDouble() || number % 1.0 != 0.0) return null
        return number.toLong()
    }
    val timer = RoomMessageTimer(integer("version") ?: return null, integer("seconds") ?: return null, sig.content)
    timer.takeIf(::validTimer)
}.getOrNull()

fun encodeRoomMessageTimer(timer: RoomMessageTimer): String {
    require(validTimer(timer)) { "Invalid room message timer" }
    return "{\"op\":\"message-timer\",\"version\":${timer.version},\"seconds\":${timer.seconds},\"sig\":\"${timer.sig}\"}"
}

/** One state per room. Restore verified signed records in chronological order before permitting send. */
class RoomMessageTimers(roomId: String, authority: String) {
    private data class Entry(val timer: RoomMessageTimer, var conflict: Boolean)

    private val room = roomId.lowercase().also { require(HEX_ID.matches(it)) { "Invalid room or authority" } }
    private val authority = authority.lowercase().also { require(HEX_ID.matches(it)) { "Invalid room or authority" } }
    private var latest: RoomMessageTimer? = null
    private var conflict = false
    private val history = mutableListOf<Entry>()

    fun apply(timer: RoomMessageTimer, now: Long): Boolean {
        if (now !in -MAX_SAFE_INTEGER..MAX_SAFE_INTEGER || timer.version > now || !verifyRoomMessageTimer(room, authority, timer)) return false
        val previous = latest
        if (previous != null && timer.version <= previous.version) {
            if (timer.version == previous.version && timer.seconds != previous.seconds) {
                conflict = true
                history.lastOrNull()?.conflict = true
            }
            return false
        }
        latest = timer
        conflict = false
        history += Entry(timer, conflict = false)
        return true
    }

    fun current(): RoomMessageTimer? = latest

    fun hasConflict(): Boolean = conflict

    fun records(): List<RoomMessageTimer> = history.map { it.timer }

    fun forSend(roomId: String, now: Long): RoomMessageTimer {
        val current = latest
        check(room == roomId.lowercase() && !conflict && now in -MAX_SAFE_INTEGER..MAX_SAFE_INTEGER && current != null && current.version <= now) {
            "Check the room message timer before sending"
        }
        return current
    }

    fun accepts(roomId: String, sentAt: Long, disappearsAt: Long?): Boolean {
        if (roomId.lowercase() != room || sentAt !in -MAX_SAFE_INTEGER..MAX_SAFE_INTEGER) return false
        for (i in history.lastIndex downTo 0) {
            val entry = history[i]
            if (entry.timer.version > sentAt) continue
            if (entry.conflict) return false
            return if (disappearsAt == null) {
                entry.timer.seconds == 0L
            } else {
                disappearsAt in (sentAt + 1)..MAX_SAFE_INTEGER &&
                    disappearsAt - sentAt <= (if (entry.timer.seconds > 0L) entry.timer.seconds else 2_592_000L)
            }
        }
        return false
    }
}
