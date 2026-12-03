package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.session.Roles

/**
 * Which of a person's singular call roles a press moves to this device.
 *
 * The microphone and the sound move together (owner's decision, 3 December
 * 2026, reversing the 11 November rule that moved them one at a time): with
 * the microphone on one device and the sound on another, the far end hears
 * itself back, because no echo canceller has the sound as its reference.
 * Splitting them stays possible, but only as a deliberate second choice, for
 * somebody listening on headphones.
 */
enum class CallRoleChoice(val label: String) {
    /** The primary choice: the microphone and the sound together. */
    MIC_AND_SOUND("Use mic and sound here"),
    /** Secondary: the microphone here, the sound left where it is. */
    MIC_ONLY("Mic only"),
    /** Secondary: the sound here, the microphone left where it is. */
    SOUND_ONLY("Sound only"),
}

/**
 * What one press does: the roles claimed, in one announcement, and whether a
 * microphone starts here, and muted.
 */
data class CallRoleHandover(val claims: Set<String>, val startMic: Boolean, val startMuted: Boolean = false)

/**
 * The handover a [choice] makes. [micOnHere] is a microphone already running
 * on this device; [micLiveElsewhere] is a live microphone on another of this
 * person's devices, the one the room hears, and [micMutedElsewhere] whether it
 * is muted at the source.
 *
 * Mic and sound together moves the microphone as it is: a live one starts
 * here, muted if it was muted there, and one that was off stays off, with the
 * role here for when the person turns it on. Mic only starts one here
 * whatever stood elsewhere, since asking for it is asking to be heard here.
 * Sound only never touches the microphone.
 */
fun callRoleHandover(choice: CallRoleChoice, micOnHere: Boolean, micLiveElsewhere: Boolean, micMutedElsewhere: Boolean): CallRoleHandover =
    when (choice) {
        CallRoleChoice.MIC_AND_SOUND -> CallRoleHandover(setOf(Roles.MIC, Roles.MONITOR),
            startMic = !micOnHere && micLiveElsewhere, startMuted = micLiveElsewhere && micMutedElsewhere)
        CallRoleChoice.MIC_ONLY -> CallRoleHandover(setOf(Roles.MIC), startMic = !micOnHere)
        CallRoleChoice.SOUND_ONLY -> CallRoleHandover(setOf(Roles.MONITOR), startMic = false)
    }

/** Whether [choice] would start a microphone here, so the press needs the microphone permission first. */
fun callRoleNeedsMicrophone(choice: CallRoleChoice, micOnHere: Boolean, micLiveElsewhere: Boolean): Boolean =
    callRoleHandover(choice, micOnHere, micLiveElsewhere, micMutedElsewhere = false).startMic

/**
 * The roles turning the microphone on with the mic button claims: the sound
 * comes with it, so this device's microphone never runs while another of the
 * person's devices plays the call.
 */
val MIC_BUTTON_CLAIMS: Set<String> = setOf(Roles.MIC, Roles.MONITOR)

/**
 * The claims joining a call makes. Beside another of the person's devices
 * already on it, none outright and the sound only weakly, so the join is
 * quiet and nothing moves until the person moves it ([weak]). Otherwise the
 * sound, and the microphone with it when the join turns the microphone on.
 */
data class JoinClaims(val claims: Set<String>, val weak: Set<String>)

fun joinClaims(besideOwnDevice: Boolean, micOn: Boolean): JoinClaims = when {
    besideOwnDevice -> JoinClaims(emptySet(), setOf(Roles.MONITOR))
    micOn -> JoinClaims(setOf(Roles.MIC, Roles.MONITOR), emptySet())
    else -> JoinClaims(setOf(Roles.MONITOR), emptySet())
}

/**
 * The call-audio notice's line, when this device lacks the sound, the
 * person's live microphone, or both; null when there is nothing to say.
 */
fun callAudioElsewhereLine(listeningHere: Boolean, micElsewhere: Boolean): String? = when {
    !listeningHere && micElsewhere -> "Your mic and call sound are on another of your devices"
    !listeningHere -> "Call audio is on another of your devices"
    micElsewhere -> "Your mic is on another of your devices"
    else -> null
}
