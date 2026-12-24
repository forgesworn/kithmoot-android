package org.webrtc

/** Here because only this package may read an audio track's native reference. */
internal fun retainedAudio(track: AudioTrack): Long = track.nativeAudioTrack.also(JniCommon::nativeAddRef)
