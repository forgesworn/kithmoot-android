package dev.forgesworn.kithmoot.ui.room

import androidx.compose.runtime.Composable
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.forgesworn.kithmoot.media.AudioReading
import dev.forgesworn.kithmoot.media.CallAudioActivity

internal data class TileMicrophoneReading(val reading: AudioReading = AudioReading(null), val status: String? = null)

/** A tile follows its mic owner, never the loudest device or last speaker. */
internal fun tileMicrophoneReading(tile: ParticipantTile, levels: CallAudioActivity, roomId: String,
    selfDevice: String, micOn: Boolean, micMuted: Boolean): TileMicrophoneReading {
    val local = tile.isSelf && (tile.micDevice == null || tile.micDevice == selfDevice)
    val status = when {
        local && !micOn -> "Off"
        if (local) micMuted else tile.micMuted -> "Muted"
        !local && !tile.hasMic -> "Off"
        tile.isSilencedForYou -> "Silenced for you"
        else -> null
    }
    if (status != null) return TileMicrophoneReading(status = status)
    if (levels.roomId != null && levels.roomId != roomId) return TileMicrophoneReading()
    // While somebody else's sound plays and you are not speaking, what this
    // phone's microphone hears is them, back from the loudspeaker: show quiet.
    val reading = if (local && levels.microphoneHearsOthers) AudioReading(levels.microphone?.let { 0.0 })
        else if (local) AudioReading(levels.microphone, levels.microphoneWaveform)
        else levels.microphones[tile.micDevice] ?: AudioReading(null)
    return TileMicrophoneReading(reading)
}

/** Collect only inside this strip: audio samples cannot rebuild the video surface. */
@Composable
internal fun TileMicrophone(
    tile: ParticipantTile,
    context: CallTileContext,
    inlineMeter: Boolean = false,
    textColor: Color = if (tile.participant in context.speaking) MaterialTheme.colorScheme.onPrimary else Color.White,
    compactStatus: Boolean = false,
) {
    val levels = context.audioActivity?.collectAsStateWithLifecycle()?.value ?: CallAudioActivity()
    val signal = tileMicrophoneReading(tile, levels, context.roomId, context.selfDevice, context.micOn, context.micMuted)
    AudioSignal("${context.nameOf(tile)} microphone", signal.reading.level,
        signal.status, waveform = signal.reading.waveform, showLabel = false, inlineMeter = inlineMeter,
        describeLocalMic = tile.isSelf && (tile.micDevice == null || tile.micDevice == context.selfDevice),
        textColor = textColor, compactStatus = compactStatus, away = tile.callAway,
        tileSpeaking = tile.participant in context.speaking)
}
