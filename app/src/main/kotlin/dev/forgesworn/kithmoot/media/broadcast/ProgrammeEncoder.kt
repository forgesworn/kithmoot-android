package dev.forgesworn.kithmoot.media.broadcast

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.FragmentedMp4Muxer
import dev.forgesworn.kithmoot.media.recording.AvRecordingFile
import dev.forgesworn.kithmoot.media.recording.PcmFileOutput
import dev.forgesworn.kithmoot.media.recording.RecordingCodecs
import dev.forgesworn.kithmoot.media.recording.RecordingVideoScene
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.WritableByteChannel
import java.util.PriorityQueue
import org.webrtc.EglBase

/** The capture worker owns both encoders and one sample clock. Only authorised,
 * composed frames and mixed PCM enter the muxer. Nothing is written to disk. */
@UnstableApi
internal class ProgrammeEncoder(
    private val context: EglBase.Context,
    private val scene: RecordingVideoScene,
    private val permitted: () -> Boolean,
    private val emit: (ByteArray) -> Unit,
) : PcmFileOutput {
    private enum class Track { AUDIO, VIDEO }
    private data class Sample(val track: Track, val time: Long, val flags: Int, val bytes: ByteArray)

    private val output = FragmentOutput()
    private val muxer = FragmentedMp4Muxer.Builder(output).setFragmentDurationMs(1_000).build()
    private val info = MediaCodec.BufferInfo()
    private val queued = PriorityQueue(compareBy<Sample> { it.time }.thenBy { it.track.ordinal })
    private val formats = mutableMapOf<Track, MediaFormat>()
    private val tracks = mutableMapOf<Track, Int>()
    private val newest = mutableMapOf<Track, Long>()
    private var pendingBytes = 0
    private var audio: MediaCodec? = null
    private var video: MediaCodec? = null
    private var videoSurface: Surface? = null
    private var egl: EglBase? = null
    private var inputSamples = 0L
    private var aacSamples = 0L
    private var nextVideo = 0L
    private var closed = false

    override val requiresPreparation: Boolean get() = true

    override fun bindTimeline(clock: () -> Long?) = scene.bindTimeline(clock)
    override fun pauseInputs(paused: Boolean) = scene.pause(paused)
    override fun detachInputs() = scene.detachInputs()

    override fun prepare() {
        ensureAllowed()
        check(audio == null && video == null)
        try {
            val aac = MediaCodec.createByCodecName(checkNotNull(RecordingCodecs.audioEncoder))
            audio = aac
            aac.configure(RecordingCodecs.audioFormat(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            aac.start()
            val h264 = MediaCodec.createByCodecName(checkNotNull(RecordingCodecs.videoEncoder))
            video = h264
            h264.configure(RecordingCodecs.videoFormat(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            videoSurface = h264.createInputSurface()
            h264.start()
            val renderer = EglBase.create(context, EglBase.CONFIG_RECORDABLE)
            egl = renderer
            renderer.createSurface(checkNotNull(videoSurface))
            renderer.makeCurrent()
            scene.draw(0, AvRecordingFile.WIDTH, AvRecordingFile.HEIGHT)
        } catch (error: Throwable) {
            discard()
            throw error
        }
    }

    override fun write(samples: ShortArray) {
        if (samples.isEmpty()) return
        ensureAllowed()
        val aac = checkNotNull(audio)
        val h264 = checkNotNull(video)
        val renderer = checkNotNull(egl)
        var offset = 0
        while (offset < samples.size) {
            val deadline = System.nanoTime() + 400_000_000
            var index: Int
            do {
                ensureAllowed()
                index = aac.dequeueInputBuffer(10_000)
                if (index < 0) drain(aac, Track.AUDIO)
                check(System.nanoTime() < deadline) { "The programme audio encoder stopped accepting samples." }
            } while (index < 0)
            val pcm = checkNotNull(aac.getInputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN)
            pcm.clear()
            val count = minOf(samples.size - offset, pcm.remaining() / 2)
            check(count > 0)
            repeat(count) { pcm.putShort(samples[offset + it]) }
            aac.queueInputBuffer(index, 0, count * 2, inputSamples * 1_000_000 / SAMPLE_RATE, 0)
            inputSamples += count
            offset += count
            drain(aac, Track.AUDIO)

            val dueVideo = (inputSamples - 1) / SAMPLES_PER_FRAME * SAMPLES_PER_FRAME
            if (dueVideo >= nextVideo) {
                val frame = if (nextVideo == 0L) 0L else dueVideo
                drain(h264, Track.VIDEO)
                renderer.makeCurrent()
                scene.draw(frame, AvRecordingFile.WIDTH, AvRecordingFile.HEIGHT)
                renderer.swapBuffers(frame * 1_000_000_000 / SAMPLE_RATE)
                nextVideo = frame + SAMPLES_PER_FRAME
            }
            drain(h264, Track.VIDEO)
            writeAvailable()
        }
    }

    private fun drain(codec: MediaCodec, track: Track) {
        while (true) {
            ensureAllowed()
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(formats.put(track, codec.outputFormat) == null) { "The programme encoder format changed." }
                }
                index >= 0 -> try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val pts = if (track == Track.VIDEO) info.presentationTimeUs else {
                            (aacSamples * 1_000_000 / SAMPLE_RATE).also { aacSamples += 1024 }
                        }
                        check(pts >= (newest[track] ?: 0L))
                        check(pendingBytes + info.size <= MAX_WAITING_BYTES &&
                            queued.size < MAX_WAITING_SAMPLES) { "The programme encoders could not stay in sync." }
                        val buffer = checkNotNull(codec.getOutputBuffer(index))
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size).also { buffer.get(it) }
                        val flags = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                        queued.add(Sample(track, pts, flags, bytes))
                        newest[track] = pts
                        pendingBytes += bytes.size
                    }
                } finally { codec.releaseOutputBuffer(index, false) }
            }
        }
    }

    private fun writeAvailable() {
        if (formats.size != Track.entries.size || newest.size != Track.entries.size) return
        if (tracks.isEmpty()) for (track in Track.entries) {
            tracks[track] = muxer.addTrack(MediaFormatUtil.createFormatFromMediaFormat(formats.getValue(track)))
        }
        val readyThrough = newest.values.min()
        while (true) {
            val next = queued.peek()?.takeIf { it.time <= readyThrough } ?: break
            ensureAllowed()
            queued.remove()
            pendingBytes -= next.bytes.size
            muxer.writeSampleData(tracks.getValue(next.track), ByteBuffer.wrap(next.bytes),
                BufferInfo(next.time, next.bytes.size, next.flags))
        }
        output.emitFragment()
    }

    private fun ensureAllowed() = check(!closed && permitted()) { "Broadcast permission ended." }

    override fun close() = discard()

    override fun discard() {
        if (closed) return
        closed = true
        try {
            output.close()
            runCatching { muxer.close() }
            queued.clear()
            if (egl != null) runCatching { egl?.makeCurrent(); scene.releaseGl() }
            runCatching { egl?.release() }
            runCatching { videoSurface?.release() }
            for (codec in listOfNotNull(audio, video)) {
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }
        } finally {
            scene.dispose()
        }
    }

    private inner class FragmentOutput : WritableByteChannel {
        private val data = ByteArrayOutputStream()
        private val buffer = ByteArray(16 * 1024)
        private var open = true

        override fun isOpen(): Boolean = open

        override fun write(source: ByteBuffer): Int {
            ensureAllowed()
            check(open)
            val size = source.remaining()
            check(data.size() + size <= MAX_WAITING_BYTES) { "The programme fragment is too large." }
            while (source.hasRemaining()) {
                val count = minOf(buffer.size, source.remaining())
                source.get(buffer, 0, count)
                data.write(buffer, 0, count)
            }
            return size
        }

        fun emitFragment() {
            if (data.size() == 0) return
            ensureAllowed()
            val fragment = data.toByteArray()
            data.reset()
            emit(fragment)
        }

        override fun close() {
            open = false
            data.reset()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 48_000L
        private const val SAMPLES_PER_FRAME = SAMPLE_RATE / AvRecordingFile.FRAME_RATE
        private const val MAX_WAITING_BYTES = 1024 * 1024
        private const val MAX_WAITING_SAMPLES = 192
    }
}
