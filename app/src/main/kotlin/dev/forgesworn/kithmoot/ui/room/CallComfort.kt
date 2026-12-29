package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.ui.RoomState

/** Hiding the app pauses camera and gallery recording and retires a live broadcast.
 * An audio call by itself should respect the user's normal display timeout. */
internal fun keepCallScreenAwake(state: RoomState, showingVideo: Boolean): Boolean =
    state.mediaRunning && (state.cameraOn || state.screenOn || showingVideo ||
        state.onCall && (state.nativeRecording || state.nativeRecordingPreparing ||
            state.broadcastOutput != null || state.broadcastProducerNotice != null ||
            state.broadcastNotice != null || state.sharing?.enabled == true))

/** A phone that keeps a room stops keeping it when its screen goes off, which
 * takes the request away and leaves the person asking unanswered. */
internal fun keepAwakeToLetIn(state: RoomState): Boolean = state.nativeHosting != null && state.letInAsks.isNotEmpty()

/** Whether this device is publishing local media. */
fun isOnCall(micOn: Boolean, cameraOn: Boolean, screenOn: Boolean): Boolean =
    micOn || cameraOn || screenOn

/**
 * Whether this device is in a call for the ongoing notification.
 * Display timeout is decided independently by [keepCallScreenAwake].
 *
 * "Membership, or live local media." Not the media engine running, which is
 * true from the moment any room opens - a person reading a quiet room for
 * half an hour was holding their screen awake and showing an in-call
 * notification because the engine existed. Not membership alone either: a
 * device sending a camera has a call going on whatever it has declared, and
 * the declaration follows a moment later anyway.
 *
 * @param onCall this device has declared call membership on the roster.
 * @param mediaRunning the media stack is engaged here at all.
 * @param connected some peer connection is actually carrying something.
 */
fun inACall(
    onCall: Boolean,
    mediaRunning: Boolean,
    micOn: Boolean,
    cameraOn: Boolean,
    screenOn: Boolean,
    connected: Boolean = false,
): Boolean = onCall || (mediaRunning && (isOnCall(micOn, cameraOn, screenOn) || connected))
