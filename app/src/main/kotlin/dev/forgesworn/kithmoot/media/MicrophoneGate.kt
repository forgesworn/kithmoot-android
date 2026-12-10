package dev.forgesworn.kithmoot.media

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

const val MICROPHONE_GATE_MIN_DB = -70
const val MICROPHONE_GATE_MAX_DB = -20
const val MICROPHONE_GATE_DEFAULT_DB = -48
internal const val MICROPHONE_GATE_CALIBRATION_MS = 3_000L
internal const val MICROPHONE_GATE_MIN_READINGS = 10

internal fun microphonePeakDb(peak: Float): Int =
    (20 * log10(peak.coerceAtLeast(.000032f))).roundToInt().coerceIn(-90, 0)

internal fun calibratedGateThreshold(peaksDb: List<Int>): Int? {
    if (peaksDb.size < MICROPHONE_GATE_MIN_READINGS) return null
    // Ignore brief bumps and leave room for the gate's 4 dB hysteresis.
    val floor = peaksDb.sorted()[(peaksDb.size * 9 - 1) / 10]
    return (floor + 6).coerceAtLeast(MICROPHONE_GATE_MIN_DB).takeIf { it <= MICROPHONE_GATE_MAX_DB }
}

/** The outgoing microphone setting belongs to this device. */
class MicrophoneGateSettings private constructor(context: Context) {
    private val preferences = context.getSharedPreferences("kithmoot.microphone", Context.MODE_PRIVATE)
    private val threshold = MutableStateFlow(preferences.getInt("gateThreshold", 0)
        .takeIf { it in MICROPHONE_GATE_MIN_DB..MICROPHONE_GATE_MAX_DB })
    val thresholdDb = threshold.asStateFlow()
    private val voice = MutableStateFlow(VoiceMaskPreset.entries.firstOrNull {
        it.name == preferences.getString("voiceMask", null)
    } ?: VoiceMaskPreset.OFF)
    val voiceMask = voice.asStateFlow()

    fun setThreshold(db: Int?) {
        if (db != null && db !in MICROPHONE_GATE_MIN_DB..MICROPHONE_GATE_MAX_DB) return
        if (threshold.value == db) return
        threshold.value = db
        preferences.edit().putInt("gateThreshold", db ?: 0).apply()
    }

    fun setVoiceMask(preset: VoiceMaskPreset) {
        if (voice.value == preset) return
        voice.value = preset
        preferences.edit().putString("voiceMask", preset.name).apply()
    }

    companion object {
        private var instance: MicrophoneGateSettings? = null

        @Synchronized
        fun forDevice(context: Context): MicrophoneGateSettings =
            instance ?: MicrophoneGateSettings(context.applicationContext).also { instance = it }
    }
}

/** One linked gate over all microphone channels. Owned by the capture thread. */
internal class PcmNoiseGate {
    private val closedGain = 10.0.pow(-24.0 / 20)
    private val closeRatio = 10.0.pow(-4.0 / 20)
    private var thresholdDb: Int? = null
    private var threshold = 0.0
    private var rate = 0
    private var attack = 0.0
    private var release = 0.0
    private var holdFrames = 0
    private var hold = 0
    private var gain = 1.0

    fun apply(buffer: ByteBuffer, channels: Int, sampleRate: Int, bytes: Int, db: Int?) {
        if (db == null) {
            thresholdDb = null
            hold = 0
            gain = 1.0
            return
        }
        if (channels < 1 || sampleRate < 1) return
        val frames = minOf(bytes, buffer.limit()) / 2 / channels
        if (frames < 1) return
        if (thresholdDb != db) {
            if (thresholdDb == null) gain = closedGain
            threshold = 32768.0 * 10.0.pow(db / 20.0)
            thresholdDb = db
        }
        if (rate != sampleRate) {
            rate = sampleRate
            attack = exp(-1 / (rate * .0015))
            release = exp(-1 / (rate * .085))
            holdFrames = (rate * .11).roundToInt()
            hold = 0
        }
        val pcm = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var peak = 0
        for (sample in 0 until frames * channels) peak = maxOf(peak, abs(pcm.getShort(sample * 2).toInt()))
        val detectorThreshold = if (hold > 0) threshold * closeRatio else threshold
        if (peak >= detectorThreshold) hold = holdFrames
        val target = if (hold > 0) 1.0 else closedGain
        val smoothing = if (hold > 0) attack else release
        for (frame in 0 until frames) {
            gain = target + (gain - target) * smoothing
            for (channel in 0 until channels) {
                val offset = (frame * channels + channel) * 2
                pcm.putShort(offset, (pcm.getShort(offset) * gain).roundToInt().toShort())
            }
        }
        hold = (hold - frames).coerceAtLeast(0)
    }
}
