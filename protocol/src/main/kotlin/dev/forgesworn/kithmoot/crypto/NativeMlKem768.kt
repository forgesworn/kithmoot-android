package dev.forgesworn.kithmoot.crypto

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-level JNI bridge to the zero-dependency Rust `forgesworn-ml-kem` library.
 * The class name and method descriptors are pinned in `app/proguard-rules.pro`
 * and match the C symbols in `ffi/src/lib.rs`.
 */
object NativeMlKem768 {
    private val loadAttempted = AtomicBoolean(false)
    @Volatile
    var isAvailable: Boolean = false
        private set

    fun ensureLoaded(): Boolean {
        if (loadAttempted.compareAndSet(false, true)) {
            isAvailable = try {
                System.loadLibrary("forgesworn_ml_kem")
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
        return isAvailable
    }

    @JvmStatic
    external fun nativeCheckEk(ek: ByteArray): Int

    @JvmStatic
    external fun nativeKeygen(d: ByteArray, z: ByteArray, outEk: ByteArray, outDk: ByteArray): Int

    @JvmStatic
    external fun nativeEncaps(ek: ByteArray, m: ByteArray, outCt: ByteArray, outSs: ByteArray): Int

    @JvmStatic
    external fun nativeDecaps(dk: ByteArray, ct: ByteArray, outSs: ByteArray): Int

    @JvmStatic
    external fun nativeDecapsFromSeed(d: ByteArray, z: ByteArray, ct: ByteArray, outSs: ByteArray): Int
}
