package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.verifyMlsMove
import java.io.File
import java.io.FileOutputStream

/** Device-wide, including while signed out. A partial receipt must hold the old composer. */
internal class MlsChatMoves(private val base: File) {
    private fun marker(room: String) = File(base, "chat-move-v1-" + Digests.sha256(room.toByteArray()).toHex())
    fun held(room: String) = runCatching { marker(room).exists() }.getOrDefault(true)
    fun destination(room: String, authority: String): String? = runCatching {
        val file = marker(room)
        if (file.length() != 198L) return null
        verifyMlsMove(room, authority, file.readText())
    }.getOrNull()

    @Synchronized fun apply(room: String, authority: String, code: String, target: String): Boolean {
        if (verifyMlsMove(room, authority, code) != target) return false
        val file = marker(room)
        if (file.createNewFile()) {
            FileOutputStream(file).use { it.write(code.toByteArray()); it.fd.sync() }
        }
        return destination(room, authority) == target
    }
}
