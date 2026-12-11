package dev.forgesworn.kithmoot.media

import android.media.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

enum class VoiceMaskPreset(val label: String, semitones: Int, internal val formants: Double) {
    OFF("Off", 0, 1.0),
    LOWER("Lower", -4, .88),
    HIGHER("Higher", 4, 1.14),
    NEUTRAL("Neutral", -2, 1.06),
    DEEP("Deep", -8, .78),
    BRIGHT("Bright", 8, 1.3);

    internal val pitch = 2.0.pow(semitones / 12.0)
}

private const val FRAME = 1024
private const val HALF = FRAME / 2
private const val HOP = FRAME / 4
private const val LATENCY = FRAME - HOP
private const val LIFTER = 32
private const val EPSILON = 1e-10
private const val ADVANCE = 2 * PI * HOP / FRAME

/** Android port of KithMoot's browser phase vocoder. Share the frame, hop,
 * lifter and presets with src/voice-effects.ts. All frame state is allocated
 * ahead of capture. The real and imaginary parts use a precomputed FFT plan.
 */
private class VoiceMasker {
    private val window = VoiceFft.window
    private val input = DoubleArray(FRAME)
    private val output = DoubleArray(HOP)
    private val overlap = DoubleArray(FRAME)
    private val re = DoubleArray(FRAME)
    private val im = DoubleArray(FRAME)
    private val priorPhase = DoubleArray(HALF + 1)
    private val outputPhase = DoubleArray(HALF + 1)
    private val magnitude = DoubleArray(HALF + 1)
    private val frequency = DoubleArray(HALF + 1)
    private val shiftedMagnitude = DoubleArray(HALF + 1)
    private val shiftedFrequency = DoubleArray(HALF + 1)
    private val envelope = DoubleArray(HALF + 1)
    private var position = LATENCY
    private var gain = 1.0

    fun reset() {
        input.fill(0.0)
        output.fill(0.0)
        overlap.fill(0.0)
        priorPhase.fill(0.0)
        outputPhase.fill(0.0)
        position = LATENCY
        gain = 1.0
    }

    fun sample(value: Double, preset: VoiceMaskPreset): Double {
        input[position] = value
        val result = output[position - LATENCY]
        position++
        if (position == FRAME) {
            position = LATENCY
            processFrame(preset)
        }
        return result
    }

    private fun processFrame(preset: VoiceMaskPreset) {
        for (index in input.indices) re[index] = input[index] * window[index]
        im.fill(0.0)
        VoiceFft.transform(re, im, inverse = false)
        for (bin in 0..HALF) {
            magnitude[bin] = 2 * hypot(re[bin], im[bin])
            val phase = atan2(im[bin], re[bin])
            val difference = phase - priorPhase[bin] - bin * ADVANCE
            priorPhase[bin] = phase
            val unwrapped = difference - PI * floor(difference / PI + .5)
            frequency[bin] = bin + unwrapped / ADVANCE
        }

        // Separate the spectral envelope from the excitation before shifting either.
        for (bin in re.indices) re[bin] = ln(maxOf(EPSILON, magnitude[minOf(bin, FRAME - bin)]))
        im.fill(0.0)
        VoiceFft.transform(re, im, inverse = false)
        re.fill(0.0, LIFTER + 1, FRAME - LIFTER)
        im.fill(0.0, LIFTER + 1, FRAME - LIFTER)
        VoiceFft.transform(re, im, inverse = true)
        for (bin in 0..HALF) envelope[bin] = exp(re[bin])

        shiftedMagnitude.fill(0.0)
        shiftedFrequency.fill(0.0)
        for (bin in 0..HALF) {
            val target = (bin * preset.pitch).roundToInt()
            if (target <= HALF) {
                shiftedMagnitude[target] += magnitude[bin] / maxOf(EPSILON, envelope[bin])
                shiftedFrequency[target] = frequency[bin] * preset.pitch
            }
        }

        for (bin in 0..HALF) {
            val source = minOf(HALF.toDouble(), bin / preset.formants)
            val lower = source.toInt()
            val fraction = source - lower
            val resonance = envelope[lower] * (1 - fraction) + envelope[minOf(HALF, lower + 1)] * fraction
            val strength = shiftedMagnitude[bin] * resonance
            outputPhase[bin] += shiftedFrequency[bin] * ADVANCE
            re[bin] = strength * cos(outputPhase[bin])
            im[bin] = strength * sin(outputPhase[bin])
        }
        for (bin in HALF + 1 until FRAME) {
            re[bin] = re[FRAME - bin]
            im[bin] = -im[FRAME - bin]
        }
        VoiceFft.transform(re, im, inverse = true)

        var inputEnergy = 0.0
        var outputEnergy = 0.0
        for (index in input.indices) {
            // Hann-squared overlap at four hops, with the mirrored spectrum.
            overlap[index] += window[index] * re[index] / 3
            inputEnergy += input[index] * input[index]
        }
        for (index in output.indices) outputEnergy += overlap[index] * overlap[index]
        val inputRms = sqrt(inputEnergy / FRAME)
        val outputRms = sqrt(outputEnergy / HOP)
        if (inputRms > 1e-5 && outputRms > 1e-5) {
            val target = (inputRms / outputRms).coerceIn(.25, 4.0)
            gain += (target - gain) * .1
        }
        for (index in output.indices) {
            val value = overlap[index] * gain
            output[index] = when {
                value > .95 -> .95 + .05 * tanh((value - .95) / .05)
                value < -.95 -> -.95 + .05 * tanh((value + .95) / .05)
                else -> value
            }
        }
        overlap.copyInto(overlap, startIndex = HOP)
        overlap.fill(0.0, LATENCY)
        input.copyInto(input, startIndex = HOP)
    }
}

private object VoiceFft {
    val window = DoubleArray(FRAME) { .5 * (1 - cos(2 * PI * it / FRAME)) }
    private val bitOrder = IntArray(FRAME) { Integer.reverse(it) ushr Integer.numberOfLeadingZeros(FRAME - 1) }
    private val cosine = DoubleArray(HALF) { cos(2 * PI * it / FRAME) }
    private val sine = DoubleArray(HALF) { sin(2 * PI * it / FRAME) }

    fun transform(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        for (index in re.indices) {
            val other = bitOrder[index]
            if (index >= other) continue
            val real = re[index]
            val imag = im[index]
            re[index] = re[other]
            im[index] = im[other]
            re[other] = real
            im[other] = imag
        }

        var width = 2
        val direction = if (inverse) 1 else -1
        while (width <= FRAME) {
            val halfWidth = width / 2
            val step = FRAME / width
            for (start in 0 until FRAME step width) {
                for (offset in 0 until halfWidth) {
                    val left = start + offset
                    val right = left + halfWidth
                    val weight = offset * step
                    val realWeight = cosine[weight]
                    val imagWeight = sine[weight] * direction
                    val real = re[right] * realWeight - im[right] * imagWeight
                    val imag = re[right] * imagWeight + im[right] * realWeight
                    re[right] = re[left] - real
                    im[right] = im[left] - imag
                    re[left] += real
                    im[left] += imag
                }
            }
            width *= 2
        }
        if (inverse) {
            for (index in re.indices) {
                re[index] /= FRAME.toDouble()
                im[index] /= FRAME.toDouble()
            }
        }
    }
}

/** Capture-thread processor. A selected mask can only emit processed PCM or
 * silence. Callers apply it before adding playback audio or tapping recording.
 */
internal class PcmVoiceMask {
    private val left = VoiceMasker()
    private val right = VoiceMasker()
    private var lastChannels = 0
    private var lastRate = 0

    fun apply(buffer: ByteBuffer, format: Int, channels: Int, rate: Int, bytes: Int, preset: VoiceMaskPreset) {
        if (preset == VoiceMaskPreset.OFF) {
            reset()
            return
        }
        val count = bytes.coerceIn(0, buffer.limit())
        val pcm = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        if (format != AudioFormat.ENCODING_PCM_16BIT || channels !in 1..2 || rate <= 0 ||
            bytes != count || count % (2 * channels) != 0
        ) {
            silence(pcm, count)
            reset()
            return
        }
        if (channels != lastChannels || rate != lastRate) {
            reset()
            lastChannels = channels
            lastRate = rate
        }

        try {
            for (offset in 0 until count step 2 * channels) {
                writeSample(pcm, offset, left, preset)
                if (channels == 2) writeSample(pcm, offset + 2, right, preset)
            }
        } catch (_: RuntimeException) {
            silence(pcm, count)
            reset()
        }
    }

    private fun writeSample(pcm: ByteBuffer, offset: Int, masker: VoiceMasker, preset: VoiceMaskPreset) {
        val output = masker.sample(pcm.getShort(offset) / 32768.0, preset)
        pcm.putShort(offset, (output * 32768).roundToInt().coerceIn(-32768, 32767).toShort())
    }

    private fun silence(pcm: ByteBuffer, count: Int) {
        for (offset in 0 until count) pcm.put(offset, 0)
    }

    private fun reset() {
        if (lastChannels == 0) return
        left.reset()
        right.reset()
        lastChannels = 0
        lastRate = 0
    }
}
