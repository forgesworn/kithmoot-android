package dev.forgesworn.kithmoot.update

import androidx.compose.runtime.staticCompositionLocalOf
import dev.forgesworn.kithmoot.ui.RoomState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What stops KithMoot installing an update on its own. Installing replaces
 * the running app and ends the process, so anything that would be lost or cut
 * short by that counts: the update installs without being asked only while
 * none of these holds.
 */
enum class Busy {
    /** A call is joined, joining or changing, or being answered. */
    CALL,
    /** A call is ringing. */
    RINGING,
    /** Text, staged files, artwork or a recording share are waiting in a composer, or a send is under way. */
    COMPOSER,
    /** A voice note is being recorded or waits to be uploaded. */
    VOICE_NOTE,
    /** A board is open, or an export of it waits for the person to say where it goes. */
    BOARD,
    /** A call recording is running or preparing, or an export of one is being written or kept. */
    RECORDING,
    /** A Signet, signer-app or bunker sign-in is in flight. */
    SIGN_IN,
    /** This phone's built-in call relay is running, starting, stopping or left on: it carries other people's calls. */
    RELAY,
}

/** The facts the app-level states reduce to. Each field is one state of the idle predicate. */
data class Activity(
    val call: Boolean = false,
    val ringing: Boolean = false,
    val composer: Boolean = false,
    val voiceNote: Boolean = false,
    val board: Boolean = false,
    val recording: Boolean = false,
    val signIn: Boolean = false,
    val relay: Boolean = false,
) {
    fun busy(): Set<Busy> = buildSet {
        if (call) add(Busy.CALL)
        if (ringing) add(Busy.RINGING)
        if (composer) add(Busy.COMPOSER)
        if (voiceNote) add(Busy.VOICE_NOTE)
        if (board) add(Busy.BOARD)
        if (recording) add(Busy.RECORDING)
        if (signIn) add(Busy.SIGN_IN)
        if (relay) add(Busy.RELAY)
    }
}

/**
 * Where the reasons KithMoot is busy are gathered. Each source (MainActivity
 * for the app-wide states, each chat composer, the voice note dialog, the
 * relay watcher) reports the whole set it knows under its own key; the app is
 * busy while any source reports anything.
 */
class IdleGate {
    private val lock = Any()
    private val sources = HashMap<Any, Set<Busy>>()
    private val mutableBusy = MutableStateFlow<Set<Busy>>(emptySet())
    /** Everything that currently stops an automatic install. */
    val busy: StateFlow<Set<Busy>> = mutableBusy.asStateFlow()

    val isIdle: Boolean get() = mutableBusy.value.isEmpty()

    fun report(source: Any, reasons: Set<Busy>) = synchronized(lock) {
        if (reasons.isEmpty()) sources.remove(source) else sources[source] = reasons
        mutableBusy.value = sources.values.flatMapTo(HashSet()) { it }
    }
}

/** Whether the built-in call relay's last reported state means its service is alive: anything but off, or failed without being wanted. */
internal fun relayBlocks(phase: dev.forgesworn.kithmoot.callrelay.RelayPhase?, wanted: Boolean): Boolean {
    if (phase == null) return false
    return when (phase) {
        dev.forgesworn.kithmoot.callrelay.RelayPhase.OFF, dev.forgesworn.kithmoot.callrelay.RelayPhase.FAILED -> wanted
        else -> true
    }
}

/**
 * Whether an open room holds anything an update would lose: [typed] text in the
 * composer (this visit's or a saved draft), staged files, artwork, recordings
 * waiting to be shared, or a send or upload in flight. An open room with none
 * of these is idle like any other screen: being in a room is not busy.
 */
fun roomHasUnfinishedWork(state: RoomState, typed: Boolean): Boolean =
    typed || state.voiceDraft != null || state.chatAttachments.isNotEmpty() || state.chatArtwork.isNotEmpty() || state.recordingDrafts.isNotEmpty() ||
        state.chatSending || state.mediaBusy || state.recordingUploadRunning || state.fileUploadRunning || state.waitingFiles.isNotEmpty()

/** The gate, for the composables that hold a draft. Null in previews and tests, where nothing reports. */
val LocalUpdateIdle = staticCompositionLocalOf<IdleGate?> { null }
