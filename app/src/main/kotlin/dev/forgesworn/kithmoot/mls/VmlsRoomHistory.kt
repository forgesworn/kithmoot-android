package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.storage.RoomStorage
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Local display data only. The engine and its witnessed session remain authoritative.
 * One writer under VmlsRuntime's round lock. Disk operations never take the UI monitor. */
internal class VmlsRoomHistory(
    private val persona: String,
    private val session: String,
    private val storage: (() -> RoomStorage)?,
) {
    data class Snapshot(val messages: List<VmlsMessageView>, val mode: VmlsHistoryMode)

    private val backing by lazy { storage?.invoke() }
    private var readable = true
    @Volatile var snapshot: Snapshot = open()
        private set

    private fun open(): Snapshot {
        if (storage == null) return Snapshot(emptyList(), VmlsHistoryMode.MEMORY)
        return try {
            val bytes = checkNotNull(backing).read()
            val messages = if (bytes == null) emptyList() else try { decode(bytes) } finally { bytes.fill(0) }
            Snapshot(messages, VmlsHistoryMode.LOCAL)
        } catch (_: Exception) {
            // Never replace unreadable ciphertext with an empty transcript.
            readable = false
            Snapshot(emptyList(), VmlsHistoryMode.UNAVAILABLE)
        }
    }

    fun append(new: List<VmlsMessageView>) {
        if (new.isEmpty()) return
        val all = snapshot.messages + new
        if (storage == null) {
            snapshot = Snapshot(all.takeLast(200), VmlsHistoryMode.MEMORY)
            return
        }
        val kept = ArrayDeque<VmlsMessageView>()
        var bytes = 0
        for (message in all.asReversed()) {
            if (kept.size == MAX_MESSAGES) break
            val size = message.body.encodeToByteArray().let { body -> body.size.also { body.fill(0) } }
            // A single entry that cannot fit must not erase earlier messages.
            if (size > MAX_BODY_BYTES) continue
            if (size > MAX_BODY_BYTES - bytes) break
            bytes += size
            kept.addFirst(message)
        }
        // A local write error after an accepted send must never prompt a second send.
        // A later successful write includes the pending in-memory window.
        val mode = if (!readable) VmlsHistoryMode.UNAVAILABLE else try {
            val encoded = encode(kept, bytes)
            try { checkNotNull(backing).write(encoded) } finally { encoded.fill(0) }
            VmlsHistoryMode.LOCAL
        } catch (_: Exception) {
            VmlsHistoryMode.UNAVAILABLE
        }
        snapshot = Snapshot(kept.toList(), mode)
    }

    // Version, account, session and count. Fixed-size entry metadata is outside
    // the UTF-8 body budget. Validate lengths before decoding or allocating.
    private fun encode(messages: List<VmlsMessageView>, bytes: Int): ByteArray {
        val out = ByteBuffer.allocate(HEADER + ENTRY * messages.size + bytes)
        out.putInt(1).put(persona.hexToBytes()).put(session.hexToBytes()).putInt(messages.size)
        for (m in messages) {
            require(ROOM_HEX64.matches(m.sender) && (!m.mine || m.sender == persona) && m.at >= 0)
            out.put(if (m.mine) 1.toByte() else 0.toByte()).put(m.sender.hexToBytes()).putLong(m.at)
            val body = m.body.encodeToByteArray()
            try { out.putInt(body.size).put(body) } finally { body.fill(0) }
        }
        check(!out.hasRemaining())
        return out.array()
    }

    private fun decode(bytes: ByteArray): List<VmlsMessageView> {
        require(bytes.size in HEADER..MAX_ENCODING)
        val input = ByteBuffer.wrap(bytes)
        fun id() = ByteArray(32).also { input.get(it) }.toHex()
        require(input.int == 1 && id() == persona && id() == session)
        val count = input.int
        require(count in 0..MAX_MESSAGES && bytes.size - HEADER - count * ENTRY in 0..MAX_BODY_BYTES)
        val messages = List(count) {
            val mine = when (input.get().toInt()) { 0 -> false; 1 -> true; else -> error("Invalid direction") }
            val sender = id()
            val at = input.long
            val length = input.int
            require((!mine || sender == persona) && at >= 0 && length in 0..input.remaining())
            val end = input.position() + length
            val text = bytes.decodeToString(input.position(), end, throwOnInvalidSequence = true)
            input.position(end)
            VmlsMessageView(mine, sender, text, at)
        }
        require(!input.hasRemaining())
        return messages
    }

    companion object {
        fun forRoom(room: VmlsRoom, open: ((String, String) -> RoomStorage)?): VmlsRoomHistory {
            val storage = if (room.admin2 && open != null) ({ open(room.persona, room.session) }) else null
            return VmlsRoomHistory(room.persona, room.session, storage)
        }

        const val MAX_MESSAGES = 512
        const val MAX_BODY_BYTES = 1024 * 1024
        private const val HEADER = 4 + 32 + 32 + 4
        private const val ENTRY = 1 + 32 + 8 + 4
        const val MAX_ENCODING = HEADER + MAX_MESSAGES * ENTRY + MAX_BODY_BYTES

        fun alias(persona: String, session: String): String {
            require(ROOM_HEX64.matches(persona) && ROOM_HEX64.matches(session))
            val id = MessageDigest.getInstance("SHA-256").digest(persona.hexToBytes() + session.hexToBytes())
            return "kithmoot.vmls-history.v1.${id.toHex()}"
        }
    }
}
