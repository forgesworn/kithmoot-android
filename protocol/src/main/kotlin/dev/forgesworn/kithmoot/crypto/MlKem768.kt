package dev.forgesworn.kithmoot.crypto

import java.security.MessageDigest

/**
 * Zero-dependency FIPS 203 ML-KEM-768 implementation in pure Kotlin, with automatic
 * acceleration via `NativeMlKem768` (`libforgesworn_ml_kem.so`) when loaded.
 */
object MlKem768 {
    const val K = 3
    const val N = 256
    const val Q = 3329
    const val ETA1 = 2
    const val ETA2 = 2
    const val DU = 10
    const val DV = 4
    const val EK_BYTES = 1184
    const val DK_BYTES = 2400
    const val CT_BYTES = 1088
    const val SS_BYTES = 32
    const val SEED_BYTES = 64

    enum class Backend {
        AUTO,
        NATIVE_ONLY,
        PURE_ONLY,
    }

    @Volatile
    var backendOverride: Backend = Backend.AUTO

    fun activeBackend(): String = when (backendOverride) {
        Backend.PURE_ONLY -> "pure-kotlin"
        Backend.NATIVE_ONLY -> {
            check(NativeMlKem768.ensureLoaded()) { "Native forgesworn_ml_kem library not loaded" }
            "jni"
        }
        Backend.AUTO -> if (NativeMlKem768.ensureLoaded()) "jni" else "pure-kotlin"
    }

    data class Keypair(val ek: ByteArray, val dk: ByteArray)
    data class Encapsulation(val ct: ByteArray, val ss: ByteArray)

    fun checkEk(ek: ByteArray): Boolean {
        if (ek.size != EK_BYTES) return false
        return when (backendOverride) {
            Backend.PURE_ONLY -> pureCheckEk(ek)
            Backend.NATIVE_ONLY -> {
                check(NativeMlKem768.ensureLoaded()) { "Native forgesworn_ml_kem library not loaded" }
                NativeMlKem768.nativeCheckEk(ek) == 0
            }
            Backend.AUTO -> if (NativeMlKem768.ensureLoaded()) NativeMlKem768.nativeCheckEk(ek) == 0 else pureCheckEk(ek)
        }
    }

    fun keygen(d: ByteArray = Entropy.bytes(32), z: ByteArray = Entropy.bytes(32)): Keypair {
        require(d.size == 32 && z.size == 32) { "ML-KEM-768 keygen seeds must each be 32 bytes" }
        val useNative = when (backendOverride) {
            Backend.PURE_ONLY -> false
            Backend.NATIVE_ONLY -> {
                check(NativeMlKem768.ensureLoaded()) { "Native forgesworn_ml_kem library not loaded" }
                true
            }
            Backend.AUTO -> NativeMlKem768.ensureLoaded()
        }
        if (useNative) {
            val ek = ByteArray(EK_BYTES)
            val dk = ByteArray(DK_BYTES)
            val rc = NativeMlKem768.nativeKeygen(d, z, ek, dk)
            check(rc == 0) { "Native ML-KEM-768 keygen failed: $rc" }
            return Keypair(ek, dk)
        }
        return pureKeygenFromSeed(d, z)
    }

    fun encaps(ek: ByteArray, m: ByteArray = Entropy.bytes(32)): Encapsulation {
        require(ek.size == EK_BYTES) { "invalid ML-KEM-768 encapsulation key length" }
        require(m.size == 32) { "ML-KEM-768 encaps seed m must be 32 bytes" }
        val useNative = when (backendOverride) {
            Backend.PURE_ONLY -> false
            Backend.NATIVE_ONLY -> {
                check(NativeMlKem768.ensureLoaded()) { "Native forgesworn_ml_kem library not loaded" }
                true
            }
            Backend.AUTO -> NativeMlKem768.ensureLoaded()
        }
        if (useNative) {
            val ct = ByteArray(CT_BYTES)
            val ss = ByteArray(SS_BYTES)
            val rc = NativeMlKem768.nativeEncaps(ek, m, ct, ss)
            require(rc == 0) { "invalid ML-KEM-768 encapsulation key" }
            return Encapsulation(ct, ss)
        }
        return pureEncaps(ek, m)
    }

    fun decaps(dk: ByteArray, ct: ByteArray): ByteArray {
        require(dk.size == DK_BYTES) { "invalid ML-KEM-768 decapsulation key length" }
        require(ct.size == CT_BYTES) { "invalid ML-KEM-768 ciphertext length" }
        val useNative = when (backendOverride) {
            Backend.PURE_ONLY -> false
            Backend.NATIVE_ONLY -> {
                check(NativeMlKem768.ensureLoaded()) { "Native forgesworn_ml_kem library not loaded" }
                true
            }
            Backend.AUTO -> NativeMlKem768.ensureLoaded()
        }
        if (useNative) {
            val ss = ByteArray(SS_BYTES)
            val rc = NativeMlKem768.nativeDecaps(dk, ct, ss)
            require(rc == 0) { "ML-KEM-768 decaps failed: $rc" }
            return ss
        }
        return pureDecaps(dk, ct)
    }

    fun decapsFromSeed(seed64: ByteArray, ct: ByteArray): ByteArray {
        require(seed64.size == SEED_BYTES) { "ML-KEM-768 seed must be 64 bytes" }
        require(ct.size == CT_BYTES) { "invalid ML-KEM-768 ciphertext length" }
        val d = seed64.copyOfRange(0, 32)
        val z = seed64.copyOfRange(32, 64)
        try {
            val useNative = when (backendOverride) {
                Backend.PURE_ONLY -> false
                Backend.NATIVE_ONLY -> {
                    check(NativeMlKem768.ensureLoaded()) { "Native forgesworn_ml_kem library not loaded" }
                    true
                }
                Backend.AUTO -> NativeMlKem768.ensureLoaded()
            }
            if (useNative) {
                val ss = ByteArray(SS_BYTES)
                val rc = NativeMlKem768.nativeDecapsFromSeed(d, z, ct, ss)
                require(rc == 0) { "ML-KEM-768 decapsFromSeed failed: $rc" }
                return ss
            }
            val kp = pureKeygenFromSeed(d, z)
            return try {
                pureDecaps(kp.dk, ct)
            } finally {
                kp.dk.fill(0)
            }
        } finally {
            d.fill(0)
            z.fill(0)
        }
    }

    // -------------------------------------------------------------------------
    // Pure Kotlin Keccak-f[1600] (FIPS 202: SHA3-256, SHA3-512, SHAKE128/256)
    // -------------------------------------------------------------------------

    private val RC = longArrayOf(
        0x0000_0000_0000_0001UL.toLong(), 0x0000_0000_0000_8082UL.toLong(),
        0x8000_0000_0000_808aUL.toLong(), 0x8000_0000_8000_8000UL.toLong(),
        0x0000_0000_0000_808bUL.toLong(), 0x0000_0000_8000_0001UL.toLong(),
        0x8000_0000_8000_8081UL.toLong(), 0x8000_0000_0000_8009UL.toLong(),
        0x0000_0000_0000_008aUL.toLong(), 0x0000_0000_0000_0088UL.toLong(),
        0x0000_0000_8000_8009UL.toLong(), 0x0000_0000_8000_000aUL.toLong(),
        0x0000_0000_8000_808bUL.toLong(), 0x8000_0000_0000_008bUL.toLong(),
        0x8000_0000_0000_8089UL.toLong(), 0x8000_0000_0000_8003UL.toLong(),
        0x8000_0000_0000_8002UL.toLong(), 0x8000_0000_0000_0080UL.toLong(),
        0x0000_0000_0000_800aUL.toLong(), 0x8000_0000_8000_000aUL.toLong(),
        0x8000_0000_8000_8081UL.toLong(), 0x8000_0000_0000_8080UL.toLong(),
        0x0000_0000_8000_0001UL.toLong(), 0x8000_0000_8000_8008UL.toLong(),
    )

    private val RHO = intArrayOf(
        0, 1, 62, 28, 27, 36, 44, 6, 55, 20, 3, 10, 43, 25, 39, 41, 45, 15, 21, 8, 18, 2, 61, 56, 14,
    )

    private val PI = intArrayOf(
        0, 10, 20, 5, 15, 16, 1, 11, 21, 6, 7, 17, 2, 12, 22, 23, 8, 18, 3, 13, 14, 24, 9, 19, 4,
    )

    private fun keccakPermute(state: LongArray) {
        var c0: Long
        var c1: Long
        var c2: Long
        var c3: Long
        var c4: Long
        for (rc in RC) {
            c0 = state[0] xor state[5] xor state[10] xor state[15] xor state[20]
            c1 = state[1] xor state[6] xor state[11] xor state[16] xor state[21]
            c2 = state[2] xor state[7] xor state[12] xor state[17] xor state[22]
            c3 = state[3] xor state[8] xor state[13] xor state[18] xor state[23]
            c4 = state[4] xor state[9] xor state[14] xor state[19] xor state[24]
            val d0 = c4 xor java.lang.Long.rotateLeft(c1, 1)
            val d1 = c0 xor java.lang.Long.rotateLeft(c2, 1)
            val d2 = c1 xor java.lang.Long.rotateLeft(c3, 1)
            val d3 = c2 xor java.lang.Long.rotateLeft(c4, 1)
            val d4 = c3 xor java.lang.Long.rotateLeft(c0, 1)
            state[0] = state[0] xor d0; state[5] = state[5] xor d0; state[10] = state[10] xor d0; state[15] = state[15] xor d0; state[20] = state[20] xor d0
            state[1] = state[1] xor d1; state[6] = state[6] xor d1; state[11] = state[11] xor d1; state[16] = state[16] xor d1; state[21] = state[21] xor d1
            state[2] = state[2] xor d2; state[7] = state[7] xor d2; state[12] = state[12] xor d2; state[17] = state[17] xor d2; state[22] = state[22] xor d2
            state[3] = state[3] xor d3; state[8] = state[8] xor d3; state[13] = state[13] xor d3; state[18] = state[18] xor d3; state[23] = state[23] xor d3
            state[4] = state[4] xor d4; state[9] = state[9] xor d4; state[14] = state[14] xor d4; state[19] = state[19] xor d4; state[24] = state[24] xor d4

            val b = LongArray(25)
            for (i in 0 until 25) b[PI[i]] = java.lang.Long.rotateLeft(state[i], RHO[i])
            for (row in 0 until 25 step 5) {
                state[row + 0] = b[row + 0] xor (b[row + 1].inv() and b[row + 2])
                state[row + 1] = b[row + 1] xor (b[row + 2].inv() and b[row + 3])
                state[row + 2] = b[row + 2] xor (b[row + 3].inv() and b[row + 4])
                state[row + 3] = b[row + 3] xor (b[row + 4].inv() and b[row + 0])
                state[row + 4] = b[row + 4] xor (b[row + 0].inv() and b[row + 1])
            }
            state[0] = state[0] xor rc
        }
    }

    private class KeccakSponge(private val rate: Int) {
        private val state = LongArray(25)
        private val buf = ByteArray(rate)
        private var pos = 0

        fun absorb(input: ByteArray) {
            var offset = 0
            while (offset < input.size) {
                val take = minOf(rate - pos, input.size - offset)
                System.arraycopy(input, offset, buf, pos, take)
                pos += take
                offset += take
                if (pos == rate) {
                    xorBlock()
                    keccakPermute(state)
                    pos = 0
                }
            }
        }

        fun finalizeDomain(domain: Byte) {
            buf.fill(0, pos, rate)
            buf[pos] = (buf[pos].toInt() xor (domain.toInt() and 0xff)).toByte()
            buf[rate - 1] = (buf[rate - 1].toInt() xor 0x80).toByte()
            xorBlock()
            keccakPermute(state)
            pos = 0
        }

        fun squeeze(out: ByteArray) {
            var offset = 0
            while (offset < out.size) {
                if (pos == rate) {
                    keccakPermute(state)
                    pos = 0
                }
                val wordIdx = pos ushr 3
                val byteShift = (pos and 7) shl 3
                out[offset++] = (state[wordIdx] ushr byteShift).toByte()
                pos++
            }
        }

        fun wipe() {
            state.fill(0L)
            buf.fill(0)
        }

        private fun xorBlock() {
            val words = rate ushr 3
            for (i in 0 until words) {
                val base = i shl 3
                val w = (buf[base].toLong() and 0xffL) or
                    ((buf[base + 1].toLong() and 0xffL) shl 8) or
                    ((buf[base + 2].toLong() and 0xffL) shl 16) or
                    ((buf[base + 3].toLong() and 0xffL) shl 24) or
                    ((buf[base + 4].toLong() and 0xffL) shl 32) or
                    ((buf[base + 5].toLong() and 0xffL) shl 40) or
                    ((buf[base + 6].toLong() and 0xffL) shl 48) or
                    ((buf[base + 7].toLong() and 0xffL) shl 56)
                state[i] = state[i] xor w
            }
        }
    }

    private fun sha3_256(vararg parts: ByteArray): ByteArray {
        val s = KeccakSponge(136)
        return try {
            for (p in parts) s.absorb(p)
            s.finalizeDomain(0x06)
            ByteArray(32).also { s.squeeze(it) }
        } finally {
            s.wipe()
        }
    }

    private fun sha3_512(vararg parts: ByteArray): ByteArray {
        val s = KeccakSponge(72)
        return try {
            for (p in parts) s.absorb(p)
            s.finalizeDomain(0x06)
            ByteArray(64).also { s.squeeze(it) }
        } finally {
            s.wipe()
        }
    }

    private fun shake256_32(vararg parts: ByteArray): ByteArray {
        val s = KeccakSponge(136)
        return try {
            for (p in parts) s.absorb(p)
            s.finalizeDomain(0x1f)
            ByteArray(32).also { s.squeeze(it) }
        } finally {
            s.wipe()
        }
    }

    // -------------------------------------------------------------------------
    // Pure Kotlin FIPS 203 Z_q arithmetic, NTT, codecs & K-PKE/ML-KEM
    // -------------------------------------------------------------------------

    private const val QINV = -3327
    private const val BARRETT_V = 20159
    private const val COMPRESS_MUL = 1_290_168L
    private const val F_INV_NTT = 1441
    private const val R2_MOD_Q = 1353

    private val ZETAS_MONT = shortArrayOf(
        -1044, -758, -359, -1517, 1493, 1422, 287, 202, -171, 622, 1577, 182, 962, -1202, -1474, 1468,
        573, -1325, 264, 383, -829, 1458, -1602, -130, -681, 1017, 732, 608, -1542, 411, -205, -1571,
        1223, 652, -552, 1015, -1293, 1491, -282, -1544, 516, -8, -320, -666, -1618, -1162, 126, 1469,
        -853, -90, -271, 830, 107, -1421, -247, -951, -398, 961, -1508, -725, 448, -1065, 677, -1275,
        -1103, 430, 555, 843, -1251, 871, 1550, 105, 422, 587, 177, -235, -291, -460, 1574, 1653, -246,
        778, 1159, -147, -777, 1483, -602, 1119, -1590, 644, -872, 349, 418, 329, -156, -75, 817, 1097,
        603, 610, 1322, -1285, -1465, 384, -1215, -136, 1218, -1335, -874, 220, -1187, -1659, -1185,
        -1530, -1278, 794, -1510, -854, -870, 478, -108, -308, 996, 991, 958, -1460, 1522, 1628,
    )

    private fun montReduce(a: Int): Int {
        val t = (a.toShort().toInt() * QINV).toShort().toInt()
        return (a - t * Q) shr 16
    }

    private fun barrettReduce(a: Int): Int {
        val t = ((BARRETT_V * a + (1 shl 25)) shr 26) * Q
        return a - t
    }

    private fun canonical(a: Int): Int {
        val r = barrettReduce(a)
        val nonneg = r + ((r shr 31) and Q)
        val sub = nonneg - Q
        return sub + ((sub shr 31) and Q)
    }

    private fun fqmul(a: Int, b: Int): Int = montReduce(a * b)

    private fun compress(x: Int, d: Int): Int {
        val num = (x.toLong() shl d) + 1664L
        return ((num * COMPRESS_MUL) ushr 32).toInt() and ((1 shl d) - 1)
    }

    private fun decompress(y: Int, d: Int): Int =
        ((y * Q + (1 shl (d - 1))) ushr d)

    private fun ntt(p: IntArray) {
        var k = 1
        var len = 128
        while (len >= 2) {
            var start = 0
            while (start < N) {
                val zeta = ZETAS_MONT[k++].toInt()
                for (j in start until start + len) {
                    val t = fqmul(zeta, p[j + len])
                    p[j + len] = p[j] - t
                    p[j] = p[j] + t
                }
                start += 2 * len
            }
            len = len ushr 1
        }
        for (i in 0 until N) p[i] = barrettReduce(p[i])
    }

    private fun invNttToMont(p: IntArray) {
        var k = 127
        var len = 2
        while (len <= 128) {
            var start = 0
            while (start < N) {
                val zeta = ZETAS_MONT[k--].toInt()
                for (j in start until start + len) {
                    val t = p[j]
                    p[j] = barrettReduce(t + p[j + len])
                    p[j + len] = fqmul(zeta, p[j + len] - t)
                }
                start += 2 * len
            }
            len = len shl 1
        }
        for (i in 0 until N) p[i] = fqmul(p[i], F_INV_NTT)
    }

    private fun basemulAddInto(dst: IntArray, a: IntArray, b: IntArray) {
        for (i in 0 until 64) {
            val z = ZETAS_MONT[64 + i].toInt()
            val i0 = 4 * i
            dst[i0] += fqmul(fqmul(a[i0 + 1], b[i0 + 1]), z) + fqmul(a[i0], b[i0])
            dst[i0 + 1] += fqmul(a[i0], b[i0 + 1]) + fqmul(a[i0 + 1], b[i0])
            val i1 = i0 + 2
            dst[i1] += fqmul(fqmul(a[i1 + 1], b[i1 + 1]), -z) + fqmul(a[i1], b[i1])
            dst[i1 + 1] += fqmul(a[i1], b[i1 + 1]) + fqmul(a[i1 + 1], b[i1])
        }
    }

    private fun basemulAcc(a: Array<IntArray>, b: Array<IntArray>): IntArray {
        val r = IntArray(N)
        for (p in 0 until K) basemulAddInto(r, a[p], b[p])
        for (i in 0 until N) r[i] = barrettReduce(r[i])
        return r
    }

    private fun sampleNtt(rho: ByteArray, idx1: Int, idx2: Int): IntArray {
        val s = KeccakSponge(168)
        val poly = IntArray(N)
        try {
            s.absorb(rho)
            s.absorb(byteArrayOf(idx1.toByte(), idx2.toByte()))
            s.finalizeDomain(0x1f)
            val block = ByteArray(168)
            var ctr = 0
            while (ctr < N) {
                s.squeeze(block)
                var pos = 0
                while (pos + 3 <= block.size && ctr < N) {
                    val b0 = block[pos].toInt() and 0xff
                    val b1 = block[pos + 1].toInt() and 0xff
                    val b2 = block[pos + 2].toInt() and 0xff
                    pos += 3
                    val d1 = b0 or ((b1 and 0x0f) shl 8)
                    val d2 = (b1 ushr 4) or (b2 shl 4)
                    if (d1 < Q) poly[ctr++] = d1
                    if (d2 < Q && ctr < N) poly[ctr++] = d2
                }
            }
            return poly
        } finally {
            s.wipe()
        }
    }

    private fun sampleCbd2(sigma: ByteArray, nonce: Int): IntArray {
        val s = KeccakSponge(136)
        val poly = IntArray(N)
        val buf = ByteArray(128)
        try {
            s.absorb(sigma)
            s.absorb(byteArrayOf(nonce.toByte()))
            s.finalizeDomain(0x1f)
            s.squeeze(buf)
            for (i in 0 until 32) {
                val t = (buf[4 * i].toInt() and 0xff) or
                    ((buf[4 * i + 1].toInt() and 0xff) shl 8) or
                    ((buf[4 * i + 2].toInt() and 0xff) shl 16) or
                    ((buf[4 * i + 3].toInt() and 0xff) shl 24)
                var d = t and 0x5555_5555
                d += (t ushr 1) and 0x5555_5555
                for (j in 0 until 8) {
                    val a = (d ushr (4 * j)) and 0x3
                    val b = (d ushr (4 * j + 2)) and 0x3
                    poly[8 * i + j] = a - b
                }
            }
            return poly
        } finally {
            buf.fill(0)
            s.wipe()
        }
    }

    private fun byteEncode12(poly: IntArray, out: ByteArray, outOff: Int) {
        for (i in 0 until N / 2) {
            val t0 = canonical(poly[2 * i])
            val t1 = canonical(poly[2 * i + 1])
            out[outOff + 3 * i] = t0.toByte()
            out[outOff + 3 * i + 1] = ((t0 ushr 8) or (t1 shl 4)).toByte()
            out[outOff + 3 * i + 2] = (t1 ushr 4).toByte()
        }
    }

    private fun byteDecode12Checked(bytes: ByteArray, off: Int, out: IntArray?): Boolean {
        var bad = 0
        for (i in 0 until N / 2) {
            val b0 = bytes[off + 3 * i].toInt() and 0xff
            val b1 = bytes[off + 3 * i + 1].toInt() and 0xff
            val b2 = bytes[off + 3 * i + 2].toInt() and 0xff
            val d0 = b0 or ((b1 and 0x0f) shl 8)
            val d1 = (b1 ushr 4) or (b2 shl 4)
            bad = bad or (((Q - 1 - d0) shr 31) or ((Q - 1 - d1) shr 31))
            if (out != null) {
                out[2 * i] = d0
                out[2 * i + 1] = d1
            }
        }
        return bad == 0
    }

    private fun byteDecode12Unchecked(bytes: ByteArray, off: Int, out: IntArray) {
        for (i in 0 until N / 2) {
            val b0 = bytes[off + 3 * i].toInt() and 0xff
            val b1 = bytes[off + 3 * i + 1].toInt() and 0xff
            val b2 = bytes[off + 3 * i + 2].toInt() and 0xff
            out[2 * i] = b0 or ((b1 and 0x0f) shl 8)
            out[2 * i + 1] = (b1 ushr 4) or (b2 shl 4)
        }
    }

    private fun polyFromMsg(msg: ByteArray): IntArray {
        val r = IntArray(N)
        for (i in 0 until 32) {
            val b = msg[i].toInt() and 0xff
            for (j in 0 until 8) {
                val mask = -((b ushr j) and 1)
                r[8 * i + j] = mask and 1665
            }
        }
        return r
    }

    private fun polyToMsg(poly: IntArray): ByteArray {
        val msg = ByteArray(32)
        for (i in 0 until 32) {
            var byteVal = 0
            for (j in 0 until 8) {
                val bit = compress(canonical(poly[8 * i + j]), 1)
                byteVal = byteVal or (bit shl j)
            }
            msg[i] = byteVal.toByte()
        }
        return msg
    }

    private fun compressU10(poly: IntArray, out: ByteArray, off: Int) {
        for (i in 0 until 64) {
            val t0 = compress(canonical(poly[4 * i]), 10)
            val t1 = compress(canonical(poly[4 * i + 1]), 10)
            val t2 = compress(canonical(poly[4 * i + 2]), 10)
            val t3 = compress(canonical(poly[4 * i + 3]), 10)
            out[off + 5 * i] = t0.toByte()
            out[off + 5 * i + 1] = ((t0 ushr 8) or (t1 shl 2)).toByte()
            out[off + 5 * i + 2] = ((t1 ushr 6) or (t2 shl 4)).toByte()
            out[off + 5 * i + 3] = ((t2 ushr 4) or (t3 shl 6)).toByte()
            out[off + 5 * i + 4] = (t3 ushr 2).toByte()
        }
    }

    private fun decompressU10(bytes: ByteArray, off: Int): IntArray {
        val r = IntArray(N)
        for (i in 0 until 64) {
            val b0 = bytes[off + 5 * i].toInt() and 0xff
            val b1 = bytes[off + 5 * i + 1].toInt() and 0xff
            val b2 = bytes[off + 5 * i + 2].toInt() and 0xff
            val b3 = bytes[off + 5 * i + 3].toInt() and 0xff
            val b4 = bytes[off + 5 * i + 4].toInt() and 0xff
            r[4 * i] = decompress((b0 or (b1 shl 8)) and 0x3ff, 10)
            r[4 * i + 1] = decompress(((b1 ushr 2) or (b2 shl 6)) and 0x3ff, 10)
            r[4 * i + 2] = decompress(((b2 ushr 4) or (b3 shl 4)) and 0x3ff, 10)
            r[4 * i + 3] = decompress(((b3 ushr 6) or (b4 shl 2)) and 0x3ff, 10)
        }
        return r
    }

    private fun compressV4(poly: IntArray, out: ByteArray, off: Int) {
        for (i in 0 until 128) {
            val c0 = compress(canonical(poly[2 * i]), 4)
            val c1 = compress(canonical(poly[2 * i + 1]), 4)
            out[off + i] = (c0 or (c1 shl 4)).toByte()
        }
    }

    private fun decompressV4(bytes: ByteArray, off: Int): IntArray {
        val r = IntArray(N)
        for (i in 0 until 128) {
            val b = bytes[off + i].toInt() and 0xff
            r[2 * i] = decompress(b and 0x0f, 4)
            r[2 * i + 1] = decompress(b ushr 4, 4)
        }
        return r
    }

    private fun pureCheckEk(ek: ByteArray): Boolean {
        if (ek.size != EK_BYTES) return false
        var ok = true
        for (i in 0 until K) ok = ok and byteDecode12Checked(ek, 384 * i, null)
        return ok
    }

    private fun kpkeEncrypt(ek: ByteArray, m: ByteArray, r: ByteArray): ByteArray {
        val tHat = Array(K) { IntArray(N) }
        for (i in 0 until K) {
            require(byteDecode12Checked(ek, 384 * i, tHat[i])) { "invalid ML-KEM-768 encapsulation key" }
        }
        val rho = ek.copyOfRange(384 * K, EK_BYTES)
        val yHat = Array(K) { IntArray(N) }
        val e1 = Array(K) { IntArray(N) }
        var nonce = 0
        for (i in 0 until K) {
            yHat[i] = sampleCbd2(r, nonce++)
            ntt(yHat[i])
        }
        for (i in 0 until K) e1[i] = sampleCbd2(r, nonce++)
        val e2 = sampleCbd2(r, nonce)

        val ct = ByteArray(CT_BYTES)
        for (i in 0 until K) {
            val col = Array(K) { j -> sampleNtt(rho, i, j) }
            val u = basemulAcc(col, yHat)
            invNttToMont(u)
            for (c in 0 until N) u[c] = barrettReduce(u[c] + e1[i][c])
            compressU10(u, ct, i * 320)
        }
        val v = basemulAcc(tHat, yHat)
        invNttToMont(v)
        val mu = polyFromMsg(m)
        for (c in 0 until N) v[c] = barrettReduce(v[c] + e2[c] + mu[c])
        compressV4(v, ct, K * 320)
        for (p in yHat) p.fill(0)
        for (p in e1) p.fill(0)
        e2.fill(0)
        mu.fill(0)
        return ct
    }

    private fun kpkeDecrypt(dkPke: ByteArray, ct: ByteArray): ByteArray {
        val uHat = Array(K) { i ->
            decompressU10(ct, i * 320).also { ntt(it) }
        }
        val v = decompressV4(ct, K * 320)
        val sHat = Array(K) { IntArray(N) }
        for (i in 0 until K) byteDecode12Unchecked(dkPke, 384 * i, sHat[i])
        val w = basemulAcc(sHat, uHat)
        invNttToMont(w)
        val diff = IntArray(N) { c -> barrettReduce(v[c] - w[c]) }
        val msg = polyToMsg(diff)
        for (p in sHat) p.fill(0)
        w.fill(0)
        diff.fill(0)
        return msg
    }

    fun pureKeygenFromSeed(d: ByteArray, z: ByteArray): Keypair {
        require(d.size == 32 && z.size == 32) { "seeds must be 32 bytes" }
        val gOut = sha3_512(d, byteArrayOf(K.toByte()))
        val rho = gOut.copyOfRange(0, 32)
        val sigma = gOut.copyOfRange(32, 64)
        gOut.fill(0)
        val sHat = Array(K) { IntArray(N) }
        val eHat = Array(K) { IntArray(N) }
        var nonce = 0
        for (i in 0 until K) { sHat[i] = sampleCbd2(sigma, nonce++); ntt(sHat[i]) }
        for (i in 0 until K) { eHat[i] = sampleCbd2(sigma, nonce++); ntt(eHat[i]) }
        sigma.fill(0)

        val ek = ByteArray(EK_BYTES)
        val dk = ByteArray(DK_BYTES)
        for (i in 0 until K) {
            val row = Array(K) { j -> sampleNtt(rho, j, i) }
            val acc = basemulAcc(row, sHat)
            for (c in 0 until N) {
                val shifted = fqmul(acc[c], R2_MOD_Q)
                acc[c] = barrettReduce(shifted + eHat[i][c])
            }
            byteEncode12(acc, ek, 384 * i)
            byteEncode12(sHat[i], dk, 384 * i)
        }
        System.arraycopy(rho, 0, ek, 384 * K, 32)
        val hEk = sha3_256(ek)
        val dkPkeLen = 384 * K
        System.arraycopy(ek, 0, dk, dkPkeLen, EK_BYTES)
        System.arraycopy(hEk, 0, dk, dkPkeLen + EK_BYTES, 32)
        System.arraycopy(z, 0, dk, dkPkeLen + EK_BYTES + 32, 32)
        for (p in sHat) p.fill(0)
        for (p in eHat) p.fill(0)
        return Keypair(ek, dk)
    }

    fun pureEncaps(ek: ByteArray, m: ByteArray): Encapsulation {
        require(pureCheckEk(ek)) { "invalid ML-KEM-768 encapsulation key" }
        val hEk = sha3_256(ek)
        val gOut = sha3_512(m, hEk)
        val ss = gOut.copyOfRange(0, 32)
        val r = gOut.copyOfRange(32, 64)
        gOut.fill(0)
        return try {
            Encapsulation(kpkeEncrypt(ek, m, r), ss)
        } finally {
            r.fill(0)
        }
    }

    fun pureDecaps(dk: ByteArray, ct: ByteArray): ByteArray {
        require(dk.size == DK_BYTES && ct.size == CT_BYTES)
        val dkPkeLen = 384 * K
        val dkPke = dk.copyOfRange(0, dkPkeLen)
        val ekPke = dk.copyOfRange(dkPkeLen, dkPkeLen + EK_BYTES)
        val h = dk.copyOfRange(dkPkeLen + EK_BYTES, dkPkeLen + EK_BYTES + 32)
        val z = dk.copyOfRange(dkPkeLen + EK_BYTES + 32, DK_BYTES)
        require(pureCheckEk(ekPke)) { "invalid ML-KEM-768 decapsulation key" }
        require(MessageDigest.isEqual(h, sha3_256(ekPke))) { "invalid ML-KEM-768 decapsulation key hash" }
        val mPrime = kpkeDecrypt(dkPke, ct)
        dkPke.fill(0)
        val gOut = sha3_512(mPrime, h)
        val kPrime = gOut.copyOfRange(0, 32)
        val rPrime = gOut.copyOfRange(32, 64)
        gOut.fill(0)
        val kBar = shake256_32(z, ct)
        z.fill(0)
        val cPrime = kpkeEncrypt(ekPke, mPrime, rPrime)
        mPrime.fill(0)
        rPrime.fill(0)
        val same = MessageDigest.isEqual(ct, cPrime)
        val mask = if (same) 0 else -1
        val ss = ByteArray(32) { i ->
            val a = kPrime[i].toInt() and 0xff
            val b = kBar[i].toInt() and 0xff
            (a xor (mask and (a xor b))).toByte()
        }
        kPrime.fill(0)
        kBar.fill(0)
        return ss
    }
}
