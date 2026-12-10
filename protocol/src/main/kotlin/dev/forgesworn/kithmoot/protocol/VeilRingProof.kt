package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import fr.acinq.secp256k1.Secp256k1
import java.math.BigInteger
import java.nio.ByteBuffer

/** Veil's LSAG v1 transcript. Secret scalar operations stay in libsecp256k1. */
internal class VeilRingProof(members: List<String>, election: String) {
    data class Signature(val keyImage: String, val c0: String, val responses: List<String>)

    private val secp = Secp256k1.get()
    private val order = BigInteger("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141", 16)
    private val scalarHex = Regex("[0-9a-f]{64}")
    private val ringBytes = members.joinToString("").hexToBytes()
    private val compressed = members.map { ("02" + it).hexToBytes() }
    private val points = compressed.map(secp::pubkeyParse)
    private val electionPoints = compressed.map { hashPoint(it + election.encodeToByteArray()) }

    fun verify(image: String, c0: String, responses: List<String>, message: String) {
        val keyImage = secp.pubkeyParse(image.hexToBytes())
        val initial = scalar(c0)
        var challenge = initial
        val messageBytes = message.encodeToByteArray()
        for (index in points.indices) {
            val response = scalar(responses[index])
            val left = combine(generator(response), multiply(points[index], challenge))
            val right = combine(multiply(electionPoints[index], response), multiply(keyImage, challenge))
            challenge = challenge(messageBytes, left, right)
        }
        require(challenge == initial)
    }

    fun sign(member: Int, secret: ByteArray, message: String): Signature {
        val pub = secp.pubKeyCompress(secp.pubkeyCreate(secret))
        require(pub.copyOfRange(1, 33).contentEquals(compressed[member].copyOfRange(1, 33)))
        val key = if (pub[0] == 3.toByte()) secp.privKeyNegate(secret) else secret.copyOf()
        val nonce = newSecret()
        try {
            val keyImage = secp.pubKeyTweakMul(electionPoints[member], key)
            val image = secp.pubKeyCompress(keyImage).toHex()
            val messageBytes = message.encodeToByteArray()
            val size = points.size
            val responses = MutableList(size) { "" }
            val challenges = MutableList(size) { BigInteger.ZERO }
            val next = (member + 1) % size
            challenges[next] = challenge(messageBytes, secp.pubKeyCompress(secp.pubkeyCreate(nonce)),
                secp.pubKeyCompress(secp.pubKeyTweakMul(electionPoints[member], nonce)))
            for (offset in 1 until size) {
                val index = (member + offset) % size
                val dummy = newSecret()
                try {
                    val left = combine(secp.pubkeyCreate(dummy), multiply(points[index], challenges[index]))
                    val right = combine(secp.pubKeyTweakMul(electionPoints[index], dummy), multiply(keyImage, challenges[index]))
                    responses[index] = dummy.toHex()
                    challenges[(index + 1) % size] = challenge(messageBytes, left, right)
                } finally { dummy.fill(0) }
            }
            val ownResponse = if (challenges[member] == BigInteger.ZERO) nonce.copyOf() else {
                val product = secp.privKeyTweakMul(key, bytes(challenges[member]))
                try {
                    val subtract = secp.privKeyNegate(product)
                    try { secp.privKeyTweakAdd(nonce, subtract) } finally { subtract.fill(0) }
                } finally { product.fill(0) }
            }
            try { responses[member] = ownResponse.toHex() } finally { ownResponse.fill(0) }
            return Signature(image, bytes(challenges[0]).toHex(), responses)
        } finally {
            key.fill(0)
            nonce.fill(0)
        }
    }

    private fun challenge(message: ByteArray, left: ByteArray, right: ByteArray): BigInteger =
        BigInteger(1, Digests.sha256(frame("lsag-v1".encodeToByteArray(), message, ringBytes, left, right))).mod(order)

    private fun scalar(hex: String): BigInteger {
        require(scalarHex.matches(hex))
        return BigInteger(hex, 16).also { require(it < order) }
    }

    private fun bytes(value: BigInteger) = value.toString(16).padStart(64, '0').hexToBytes()

    private fun generator(scalar: BigInteger): ByteArray? =
        if (scalar == BigInteger.ZERO) null else secp.pubkeyCreate(bytes(scalar))

    private fun multiply(point: ByteArray, scalar: BigInteger): ByteArray? =
        if (scalar == BigInteger.ZERO) null else secp.pubKeyTweakMul(point, bytes(scalar))

    private fun combine(first: ByteArray?, second: ByteArray?): ByteArray {
        val terms = listOfNotNull(first, second)
        require(terms.isNotEmpty())
        return secp.pubKeyCompress(if (terms.size == 1) terms.single() else secp.pubKeyCombine(terms.toTypedArray()))
    }

    private fun hashPoint(input: ByteArray): ByteArray {
        val prefix = "secp256k1-hash-to-point-v1".encodeToByteArray() + input
        for (counter in 0..255) {
            val point = byteArrayOf(2) + Digests.sha256(prefix + counter.toByte())
            try { return secp.pubkeyParse(point) } catch (_: Exception) { /* Try the next compressed point. */ }
        }
        throw IllegalArgumentException("Invalid Veil proof point")
    }

    private fun frame(vararg fields: ByteArray): ByteArray = ByteBuffer.allocate(fields.sumOf { 4 + it.size }).apply {
        for (field in fields) { putInt(field.size); put(field) }
    }.array()

    companion object {
        fun newSecret(): ByteArray {
            val secp = Secp256k1.get()
            while (true) {
                val candidate = Entropy.bytes(32)
                if (secp.secKeyVerify(candidate)) return candidate
                candidate.fill(0)
            }
        }
    }
}
