package dev.forgesworn.kithmoot.media

import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import org.webrtc.JniCommon
import org.webrtc.MediaStreamTrack
import org.webrtc.retainedAudio

/** One person's sound in a forwarded call, as the rest of the app sees it.
 *
 * The room decides who is heard and how loudly, and says so by enabling this
 * track and setting its volume. That is only a request: whether anything plays
 * is up to the call, which also checks the approval and the room's roster.
 * Holds its own native reference, so it outlives the connection's wrappers. */
internal class ForwardedSound private constructor(
    pointer: Long, private val trackId: String, private val changed: () -> Unit,
) : AudioTrack(pointer) {
    private val lifetime = NativeSinkLifetime()
    @Volatile private var wanted = false
    @Volatile private var level = 1.0

    /** The volume the room asks for, or null while it wants silence. */
    val gain: Double? get() = level.takeIf { wanted }

    override fun id(): String = trackId
    override fun kind(): String = "audio"
    override fun enabled(): Boolean = wanted
    override fun setEnabled(enable: Boolean): Boolean {
        if (wanted != enable) { wanted = enable; changed() }
        return true
    }
    override fun getVolume(): Double = level
    override fun setVolume(volume: Double) {
        val next = volume.coerceIn(0.0, CallVolume.MAX_GAIN.toDouble())
        if (level != next) { level = next; if (wanted) changed() }
    }
    override fun state(): MediaStreamTrack.State = lifetime.use(MediaStreamTrack.State.ENDED) { super.state() }
    override fun addSink(sink: AudioTrackSink) = lifetime.use(Unit) { super.addSink(sink) }
    override fun removeSink(sink: AudioTrackSink) = lifetime.use(Unit) { super.removeSink(sink) }
    override fun dispose() = lifetime.close { super.dispose() }

    companion object {
        /** The connection's wrapper must still be live while this is called. */
        fun retain(track: AudioTrack, id: String, changed: () -> Unit): ForwardedSound {
            val pointer = retainedAudio(track)
            return try { ForwardedSound(pointer, id, changed) }
            catch (failure: Throwable) { JniCommon.nativeReleaseRef(pointer); throw failure }
        }
    }
}
