// spoken-token 9695df97. The hex helpers require opt-in with Kotlin 2.0.
@file:OptIn(kotlin.ExperimentalStdlibApi::class)

package dev.forgesworn.spoken

import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

sealed class Encoding {
    data class Words(val count: Int) : Encoding() { init { require(count in 1..16) } }
    data class Pin(val digits: Int) : Encoding() { init { require(digits in 1..10) } }
    data class Hex(val length: Int) : Encoding() { init { require(length in 1..64) } }
}

/** Stateless v2 derivation. Key provisioning and replay policy belong to the application. */
class Profile private constructor(
    private val context: String,
    private val opposite: String?,
    private val encoding: Encoding,
) {
    companion object {
        private const val MAX_COUNTER = 0xffffffffL
        private val whitespace = Regex("[\\s\\p{Z}\\uFEFF]+")
        private val words by lazy {
            val data = Profile::class.java.getResourceAsStream("/dev/forgesworn/spoken/en-v1.txt")
                ?.use { it.readBytes() } ?: error("Missing en-v1")
            check(MessageDigest.getInstance("SHA-256").digest(data).toHexString() ==
                "0334930ebdfbc76e81ec914515d7567ca85738a6bf3069249d97df951d44661c")
            data.decodeToString().split('\n')
        }

        private fun validate(label: String) {
            require(!whitespace.matches(label) && label.isNotEmpty() && '\u0000' !in label)
        }

        /** An identity selects only its own token, with no group fallback. */
        fun token(context: String, identity: String? = null, encoding: Encoding = Encoding.Words(1)): Profile {
            validate(context)
            identity?.let(::validate)
            val label = if (identity == null) context else "$context\u0000$identity"
            return Profile(label, null, encoding)
        }

        /** Reverse the speaker and listener to check the reply. */
        fun directional(namespace: String, speaker: String, listener: String, encoding: Encoding = Encoding.Words(1)): Profile {
            listOf(namespace, speaker, listener).forEach(::validate)
            require(speaker != listener)
            fun label(role: String) = "pair\u0000$namespace\u0000$role"
            return Profile(label(speaker), label(listener), encoding)
        }
    }

    private fun token(key: ByteArray, label: String, counter: Long): String {
        require(key.size >= 16 && counter in 0..MAX_COUNTER)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        mac.update(label.encodeToByteArray())
        val bytes = mac.doFinal(ByteBuffer.allocate(4).putInt(counter.toInt()).array())
        return when (encoding) {
            is Encoding.Words -> {
                val input = ByteBuffer.wrap(bytes)
                (0 until encoding.count).joinToString(" ") { words[input.short.toInt() and 2047] }
            }
            is Encoding.Pin -> {
                val n = intArrayOf(0,2,2,3,3,3,4,4,5,5,6)[encoding.digits]
                var value = 0L
                for (i in 0 until n) value = value * 256 + (bytes[i].toInt() and 255)
                value.toString().takeLast(encoding.digits).padStart(encoding.digits, '0')
            }
            is Encoding.Hex -> bytes.toHexString().take(encoding.length)
        }
    }

    fun derive(key: ByteArray, counter: Long): String = token(key, context, counter)

    /** Tolerance admits up to 2t + 1 intervals. Limit attempts and prevent replay separately. */
    fun verify(key: ByteArray, counter: Long, input: String, tolerance: Int = 0): Boolean {
        require(tolerance in 0..10 && key.size >= 16 && counter in 0..MAX_COUNTER)
        if (input.length > 512) return false
        val heard = input.lowercase().replace(whitespace, " ").trim(' ').encodeToByteArray()
        var expected = false
        var ambiguous = false
        for (c in maxOf(0L, counter - tolerance)..minOf(MAX_COUNTER, counter + tolerance)) {
            if (MessageDigest.isEqual(heard, derive(key, c).encodeToByteArray())) expected = true
            if (opposite != null && MessageDigest.isEqual(heard, token(key, opposite, c).encodeToByteArray())) {
                ambiguous = true
            }
        }
        return expected && !ambiguous
    }
}
