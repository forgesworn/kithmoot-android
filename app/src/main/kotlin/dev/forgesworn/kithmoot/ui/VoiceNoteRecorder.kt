package dev.forgesworn.kithmoot.ui

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import java.io.File
import java.io.RandomAccessFile

/** The MP4 muxer needs a seekable descriptor. Unlink the empty cache entry before opening the mic. */
internal class VoiceNoteRecorder(private val context: Context) : VoiceNoteCapture {
    private var output: RandomAccessFile? = null
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null

    override fun start(onLimit: () -> Unit, onError: () -> Unit) {
        val path = File.createTempFile("voice-", ".m4a", context.cacheDir)
        try {
            output = RandomAccessFile(path, "rw")
        } finally { check(path.delete()) }
        val current = MediaRecorder(context)
        recorder = current
        current.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioChannels(1)
            setAudioSamplingRate(44_100)
            setAudioEncodingBitRate(64_000)
            setMaxDuration(VOICE_NOTE_MAX_MS)
            setMaxFileSize(VOICE_NOTE_MAX_BYTES.toLong())
            setOutputFile(checkNotNull(output).fd)
            setOnErrorListener { source, _, _ -> if (recorder === source) onError() }
            setOnInfoListener { source, what, _ ->
                if (recorder === source && (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                        what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED)) onLimit()
            }
            prepare()
            start()
        }
    }

    override fun stop(): Long {
        val current = checkNotNull(recorder)
        recorder = null
        try { current.stop() } finally { current.release() }
        return checkNotNull(output).length()
    }

    override fun listen(onError: () -> Unit) {
        player?.release()
        val preview = MediaPlayer()
        player = preview
        preview.setDataSource(checkNotNull(output).fd)
        preview.setOnErrorListener { source, _, _ ->
            if (player === source) onError()
            true
        }
        preview.setOnPreparedListener { source ->
            if (player === source) {
                try { source.start() } catch (_: IllegalStateException) { onError() }
            }
        }
        preview.prepareAsync()
    }

    override fun read(): ByteArray {
        val file = checkNotNull(output)
        val size = file.length()
        require(size in 1L..VOICE_NOTE_MAX_BYTES.toLong())
        file.seek(0)
        return ByteArray(size.toInt()).also { file.readFully(it) }
    }

    override fun close() {
        val current = recorder
        recorder = null
        runCatching { current?.release() }
        runCatching { player?.release() }
        player = null
        runCatching { output?.close() }
        output = null
    }
}
