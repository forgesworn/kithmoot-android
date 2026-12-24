package dev.forgesworn.kithmoot.protocol

/**
 * Pre-crypto flood guard for public-relay chat event ingestion.
 *
 * Mirrors [SignalGuard]'s fixed-window budgeting: bounds Schnorr verification
 * and NIP-44 decryption work per outer pubkey, per relay, and globally before
 * `decodeChatEvent` runs, while keeping known room devices and normal EOSE
 * history bursts uninterrupted.
 */
const val CHAT_FLOOD_WINDOW_SECONDS: Long = 20
const val MAX_INVALID_CHAT_PER_PUBKEY: Int = 8
const val MAX_INVALID_CHAT_PER_RELAY: Int = 64
const val MAX_INVALID_CHAT_GLOBAL: Int = 128
const val MAX_CHAT_DECODES_PER_WINDOW: Int = 2048
const val MAX_TRACKED_CHAT_PUBKEYS: Int = 4096
const val MAX_TRACKED_CHAT_RELAYS: Int = 256
const val MAX_KNOWN_CHAT_DEVICES: Int = 2048
const val MAX_REJECTED_CHAT_EVENTS: Int = 2048

class ChatIngestGuard {
    private var windowStart: Long? = null
    private var totalDecodes: Int = 0
    private var invalidGlobal: Int = 0

    private val invalidByPubkey = object : LinkedHashMap<String, Int>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>): Boolean =
            size > MAX_TRACKED_CHAT_PUBKEYS
    }

    private val invalidByRelay = object : LinkedHashMap<String, Int>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>): Boolean =
            size > MAX_TRACKED_CHAT_RELAYS
    }

    private val knownDevices = object : LinkedHashMap<String, Boolean>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>): Boolean =
            size > MAX_KNOWN_CHAT_DEVICES
    }

    @Synchronized
    fun markKnownDevice(pubkey: String) {
        val key = pubkey.lowercase()
        knownDevices.putIfAbsent(key, true)
    }

    private fun ensureWindow(now: Long) {
        val start = windowStart
        if (start == null || now < start || now - start >= CHAT_FLOOD_WINDOW_SECONDS) {
            windowStart = now
            totalDecodes = 0
            invalidGlobal = 0
            invalidByPubkey.clear()
            invalidByRelay.clear()
        }
    }

    @Synchronized
    fun admit(pubkey: String, via: String?, now: Long, externalKnown: Boolean = false): Boolean {
        ensureWindow(now)
        if (totalDecodes >= MAX_CHAT_DECODES_PER_WINDOW) return false
        val key = pubkey.lowercase()
        val known = externalKnown || key in knownDevices
        if ((invalidByPubkey[key] ?: 0) >= MAX_INVALID_CHAT_PER_PUBKEY) return false
        if (!known) {
            if (via != null && (invalidByRelay[via] ?: 0) >= MAX_INVALID_CHAT_PER_RELAY) return false
            if (invalidGlobal >= MAX_INVALID_CHAT_GLOBAL) return false
        }
        totalDecodes++
        return true
    }

    @Synchronized
    fun recordValid(pubkey: String) {
        markKnownDevice(pubkey)
    }

    @Synchronized
    fun recordInvalid(pubkey: String, via: String?, now: Long) {
        ensureWindow(now)
        val key = pubkey.lowercase()
        invalidByPubkey[key] = (invalidByPubkey[key] ?: 0) + 1
        invalidGlobal++
        if (via != null) {
            invalidByRelay[via] = (invalidByRelay[via] ?: 0) + 1
        }
    }

    companion object {
        const val REJECTED_EVENT_CAP: Int = MAX_REJECTED_CHAT_EVENTS
    }
}
