package dev.forgesworn.kithmoot.media.broadcast

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import dev.forgesworn.kithmoot.media.recording.PcmFileOutput
import dev.forgesworn.kithmoot.media.recording.PcmRecordingMixer

internal fun AudioManager.spaceAudioDevices(): List<AudioDeviceInfo> =
    getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter {
        it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
    }

private val mediaAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
private val callAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()

internal fun AudioManager.requireSeparateSpaceOutput(selected: AudioDeviceInfo) {
    fun isInterface(other: AudioDeviceInfo) = other.id == selected.id ||
        (selected.address.isNotEmpty() && selected.address == other.address)
    val communication = communicationDevice
    val call = getAudioDevicesForAttributes(callAttributes)
    val media = getAudioDevicesForAttributes(mediaAttributes)
    check(communication != null && !isInterface(communication) && call.isNotEmpty() && media.isNotEmpty() &&
        call.none(::isInterface) && media.none(::isInterface)) {
        "Use separate outputs for the call and Android media before sending to the USB interface."
    }
}

/** The programme worker owns this stream, including its teardown. A shared
 * stream may be rerouted by the system, so only accept a started, exclusive
 * stream on the selected device. Never reopen it when the device disappears. */
internal class SpaceAudioOutput(
    private val device: Int,
    private val deviceAvailable: () -> Boolean,
    private val permitted: () -> Boolean,
    private val loadAudio: () -> SpaceAAudio = ::loadAAudio,
) : PcmFileOutput {
    override val requiresPreparation = true
    private lateinit var audio: SpaceAAudio
    private var output: Pointer? = null
    private var buffer: Memory? = null

    override fun prepare() {
        ensurePermitted()
        check(device > 0 && deviceAvailable()) { DEVICE_UNAVAILABLE }
        audio = loadAudio()
        val builderRef = PointerByReference()
        check(audio.AAudio_createStreamBuilder(builderRef) == 0) { DEVICE_UNAVAILABLE }
        val builder = checkNotNull(builderRef.value)
        try {
            audio.AAudioStreamBuilder_setDeviceId(builder, device)
            audio.AAudioStreamBuilder_setSharingMode(builder, EXCLUSIVE)
            audio.AAudioStreamBuilder_setPerformanceMode(builder, LOW_LATENCY)
            audio.AAudioStreamBuilder_setFormat(builder, PCM_I16)
            audio.AAudioStreamBuilder_setChannelCount(builder, CHANNELS)
            audio.AAudioStreamBuilder_setSampleRate(builder, PcmRecordingMixer.SAMPLE_RATE)
            audio.AAudioStreamBuilder_setBufferCapacityInFrames(builder, CHUNK_FRAMES * 2)
            audio.AAudioStreamBuilder_setAllowedCapturePolicy(builder, ALLOW_CAPTURE_BY_NONE)
            val stream = PointerByReference()
            check(audio.AAudioStreamBuilder_openStream(builder, stream) == 0) { ROUTE_UNAVAILABLE }
            output = checkNotNull(stream.value)
        } finally {
            audio.AAudioStreamBuilder_delete(builder)
        }
        try {
            val stream = checkNotNull(output)
            verifyRoute(stream)
            check(audio.AAudioStream_getFormat(stream) == PCM_I16 &&
                audio.AAudioStream_getChannelCount(stream) == CHANNELS &&
                audio.AAudioStream_getSampleRate(stream) == PcmRecordingMixer.SAMPLE_RATE) { ROUTE_UNAVAILABLE }
            val frames = audio.AAudioStream_setBufferSizeInFrames(stream, CHUNK_FRAMES * 2)
            check(frames in 1..CHUNK_FRAMES * 2) { ROUTE_UNAVAILABLE }
            ensurePermitted()
            check(audio.AAudioStream_requestStart(stream) == 0) { ROUTE_UNAVAILABLE }
            val deadline = System.nanoTime() + 500_000_000
            var state = audio.AAudioStream_getState(stream)
            while (state != STARTED) {
                ensurePermitted()
                verifyRoute(stream)
                val timeout = deadline - System.nanoTime()
                check((state == OPEN || state == STARTING) && timeout > 0) { ROUTE_UNAVAILABLE }
                val next = IntByReference()
                val result = audio.AAudioStream_waitForStateChange(stream, state, next, minOf(timeout, 20_000_000))
                check(result == 0 || result == TIMEOUT) { ROUTE_UNAVAILABLE }
                state = audio.AAudioStream_getState(stream)
            }
            verifyRoute(stream)
            buffer = Memory((CHUNK_FRAMES * BYTES_PER_FRAME).toLong())
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    override fun write(samples: ShortArray) {
        val stream = checkNotNull(output)
        val pcm = checkNotNull(buffer)
        var offset = 0
        while (offset < samples.size) {
            ensurePermitted()
            verifyRoute(stream)
            check(audio.AAudioStream_getState(stream) == STARTED) { DEVICE_UNAVAILABLE }
            val count = minOf(samples.size - offset, CHUNK_FRAMES)
            for (index in 0 until count) {
                val sample = samples[offset + index]
                val start = (index * BYTES_PER_FRAME).toLong()
                pcm.setShort(start, sample)
                pcm.setShort(start + 2, sample)
            }
            try {
                ensurePermitted()
                check(deviceAvailable()) { DEVICE_UNAVAILABLE }
                verifyRoute(stream)
                val written = audio.AAudioStream_write(stream, pcm, count, 20_000_000)
                check(written in 1..count) { DEVICE_UNAVAILABLE }
                offset += written
            } finally {
                pcm.clear()
            }
        }
    }

    private fun ensurePermitted() = check(permitted()) { "Broadcast permission ended." }

    private fun verifyRoute(stream: Pointer) {
        check(audio.AAudioStream_getDeviceId(stream) == device &&
            audio.AAudioStream_getSharingMode(stream) == EXCLUSIVE) { ROUTE_UNAVAILABLE }
    }

    override fun discard() = close()

    override fun close() {
        try {
            output?.let { stream ->
                output = null
                try {
                    audio.AAudioStream_requestPause(stream)
                } finally {
                    audio.AAudioStream_close(stream)
                }
            }
        } finally {
            buffer?.close()
            buffer = null
        }
    }

    private companion object {
        const val EXCLUSIVE = 0
        const val PCM_I16 = 1
        const val LOW_LATENCY = 12
        const val ALLOW_CAPTURE_BY_NONE = 3
        const val OPEN = 2
        const val STARTING = 3
        const val STARTED = 4
        const val TIMEOUT = -885
        const val CHANNELS = 2
        const val BYTES_PER_FRAME = CHANNELS * 2
        const val CHUNK_FRAMES = 480
        const val DEVICE_UNAVAILABLE = "The selected USB broadcast audio interface is unavailable."
        const val ROUTE_UNAVAILABLE = "Android could not open an exclusive stream to that USB interface."
    }
}

private fun loadAAudio(): SpaceAAudio = try {
    Native.load("aaudio", SpaceAAudio::class.java)
} catch (error: UnsatisfiedLinkError) {
    throw IllegalStateException("This device cannot open a dedicated USB broadcast audio stream.", error)
}

internal interface SpaceAAudio : Library {
    fun AAudio_createStreamBuilder(builder: PointerByReference): Int
    fun AAudioStreamBuilder_setDeviceId(builder: Pointer, device: Int)
    fun AAudioStreamBuilder_setSharingMode(builder: Pointer, mode: Int)
    fun AAudioStreamBuilder_setPerformanceMode(builder: Pointer, mode: Int)
    fun AAudioStreamBuilder_setFormat(builder: Pointer, format: Int)
    fun AAudioStreamBuilder_setChannelCount(builder: Pointer, channels: Int)
    fun AAudioStreamBuilder_setSampleRate(builder: Pointer, rate: Int)
    fun AAudioStreamBuilder_setBufferCapacityInFrames(builder: Pointer, frames: Int)
    fun AAudioStreamBuilder_setAllowedCapturePolicy(builder: Pointer, policy: Int)
    fun AAudioStreamBuilder_openStream(builder: Pointer, stream: PointerByReference): Int
    fun AAudioStreamBuilder_delete(builder: Pointer): Int
    fun AAudioStream_getDeviceId(stream: Pointer): Int
    fun AAudioStream_getSharingMode(stream: Pointer): Int
    fun AAudioStream_getFormat(stream: Pointer): Int
    fun AAudioStream_getChannelCount(stream: Pointer): Int
    fun AAudioStream_getSampleRate(stream: Pointer): Int
    fun AAudioStream_getState(stream: Pointer): Int
    fun AAudioStream_setBufferSizeInFrames(stream: Pointer, frames: Int): Int
    fun AAudioStream_requestStart(stream: Pointer): Int
    fun AAudioStream_waitForStateChange(stream: Pointer, input: Int, next: IntByReference, timeoutNs: Long): Int
    fun AAudioStream_write(stream: Pointer, buffer: Pointer, frames: Int, timeoutNs: Long): Int
    fun AAudioStream_requestPause(stream: Pointer): Int
    fun AAudioStream_close(stream: Pointer): Int
}
