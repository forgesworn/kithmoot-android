package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.BuildConfig
import dev.forgesworn.kithmoot.account.SignerException
import dev.forgesworn.kithmoot.media.IncomingAudioWindow
import dev.forgesworn.kithmoot.node.NodeRequestException
import dev.forgesworn.kithmoot.session.MissingGroupInvitationException
import dev.forgesworn.kithmoot.session.PendingChatState
import dev.forgesworn.kithmoot.session.TickState
import java.util.Locale
import kotlin.math.roundToInt

internal enum class DiagnosticSymptom(val words: String) {
    ROOMS("I can’t see my rooms"),
    ROOM("I can’t open a room"),
    MESSAGES("Messages aren’t getting through"),
    DEVICES("My mic, camera or sound isn’t working"),
    CALL("The call won’t connect"),
}

internal enum class DiagnosticStage(val words: String) {
    ACCOUNT("Account connection"), ROOM_LIST("Room list"), INVITATION("Invitation"), ACCESS("Device access"), NODE("Room node"),
    ROOM("Room access"), ROUTE("Message route"), ACCEPTANCE("Relay acceptance"), RECEIPT("Receipt on another device"),
    MICROPHONE("Microphone"), CAMERA("Camera"), SOUND("Sound"), SIGNALLING("Call signalling"), TURN("Call relay"), MEDIA("Call media"),
    INCOMING_AUDIO("Incoming audio"),
}

internal enum class DiagnosticOutcome(val words: String) {
    PASS("Confirmed"), PROBLEM("Needs attention"), UNKNOWN("Couldn’t verify"), READY("Ready to check"),
}

internal enum class DiagnosticAction(val words: String) {
    RECONNECT("Reconnect account"), RETRY_SAVED_ACCOUNT("Reconnect account"), RETRY_ROOM("Retry room access"),
    RETRY_ROOM_LIST("Retry room sync"), RETRY_LOCAL_ROOMS("Retry saved rooms"), ACCOUNT_NETWORK("Open Account network"), PERMISSIONS("Open app settings"),
    SOUND_SETTINGS("Open sound settings"), RELAY_SETTINGS("Open relay server settings"),
    CONFIRM_CALL("We could hear and see each other"),
}

internal enum class DiagnosticCode {
    CHECK_UNAVAILABLE, ROOM_REQUIRED, ROOM_OPEN, ROOM_OPEN_FAILED, ROOM_CHANGED, SIGNER_UNAVAILABLE,
    ROOM_LIST_LOADED, ROOM_LIST_SIGN_IN_REQUIRED, ROOM_LIST_LOADING, ROOM_STORAGE_UNAVAILABLE,
    ROOM_BOOKMARK_CACHE_UNAVAILABLE, ROOM_BOOKMARK_SYNC_PAUSED, ROOM_BOOKMARK_ENCRYPTION_UNAVAILABLE,
    ROOM_BOOKMARK_SYNC_IN_PROGRESS, ROOM_BOOKMARK_DECRYPT_FAILED, ROOM_BOOKMARK_LOOKUP_FAILED, ROOM_BOOKMARKS_NOT_FOUND,
    INVITATION_MISSING, INVITATION_INCOMPLETE, INVITATION_EXPIRED, DEVICE_CLOCK_BEHIND, INVITATION_NOT_FOUND,
    DEVICE_ACCESS_PENDING, DEVICE_ACCESS_DECLINED, DEVICE_ACCESS_EXPIRED, ROOM_NODE_UNREACHABLE,
    ROUTE_READY, ROUTE_OFFLINE, RELAY_ACCEPTED, RELAY_REFUSED, RELAY_NOT_KEPT,
    RELAY_ACCEPTANCE_UNVERIFIED, RECEIPT_CONFIRMED, RECEIPT_UNVERIFIED, MESSAGE_NOT_PREPARED,
    DEVICE_NOT_CHECKED, DEVICE_PERMISSION_BLOCKED, DEVICE_BUSY, DEVICE_UNAVAILABLE,
    MIC_DETECTED, MIC_NO_SIGNAL, CAMERA_PREVIEW, CAMERA_CONFIRMED, SOUND_PLAYED, SOUND_HEARD, SOUND_NOT_HEARD,
    CALL_NO_ROUTE, CALL_RELAY_UNVERIFIED, CALL_RELAY_REQUIRED, CALL_RELAY_NOT_CONFIGURED, CALL_RELAY_CONFIG_UNREADABLE, CALL_RELAY_ALLOCATION_CONFIRMED,
    CALL_RELAY_NO_ALLOCATION, CALL_MEDIA_UNCONFIRMED, CALL_NEEDS_ANOTHER_PERSON, CALL_MEDIA_CONFIRMED,
    CALL_AUDIO_CLEAN, CALL_AUDIO_PATCHY,
}

internal data class DiagnosticFinding(
    val stage: DiagnosticStage, val outcome: DiagnosticOutcome, val code: DiagnosticCode,
    val happened: String, val next: String? = null, val action: DiagnosticAction? = null,
    val audio: IncomingAudioWindow? = null,
)

internal data class DiagnosticTarget(
    val room: String? = null,
    val label: String? = null,
    val message: String? = null,
    val entry: DiagnosticEntry? = null,
    val draftFailed: Boolean = false,
)

internal class DiagnosticEntry(val label: String, val room: String? = null, val retry: (() -> Unit)? = null) {
    @Volatile var failure: DiagnosticFinding? = null
    @Volatile var opened = false
    @Volatile var next: DiagnosticEntry? = null
    fun latest(): DiagnosticEntry = next?.latest() ?: this
}

internal fun diagnosticsSummary(findings: List<DiagnosticFinding>): String = buildString {
    appendLine("KithMoot support summary")
    appendLine("App version: ${BuildConfig.VERSION_NAME}")
    append("Platform: Android")
    findings.filter { it.outcome in setOf(DiagnosticOutcome.PROBLEM, DiagnosticOutcome.UNKNOWN) }.forEach {
        append("\n${it.stage.words}: ${it.outcome.words} (${it.code.name})")
        it.audio?.let { audio ->
            append(String.format(Locale.ROOT, " · %.1f%% filled in · %d concealment events", audio.filled * 100, audio.events))
            audio.loss?.let { loss -> append(String.format(Locale.ROOT, " · %.1f%% packet loss", loss * 100)) }
            audio.jitterBufferMs?.let { delay -> append(" · ${delay.roundToInt()} ms jitter buffer") }
        }
    }
}

internal fun incomingAudioFinding(sources: List<Pair<String?, IncomingAudioWindow>>): DiagnosticFinding? {
    if (sources.isEmpty()) return null
    fun names(list: List<Pair<String?, IncomingAudioWindow>>) =
        list.map { it.first ?: "an unnamed participant’s device" }.distinct().joinToString(", ")

    val affected = sources.filter { it.second.patchy }
    if (affected.isEmpty()) return DiagnosticFinding(DiagnosticStage.INCOMING_AUDIO, DiagnosticOutcome.PASS,
        DiagnosticCode.CALL_AUDIO_CLEAN, "Recent audio from ${names(sources)} arrived cleanly.")

    val worst = affected.maxBy { it.second.filled }.second
    val reciprocal = (1 / worst.filled).roundToInt().coerceAtLeast(2)
    val share = when {
        worst.filled >= 0.5 -> "at least half"
        reciprocal <= 10 -> "about 1 in $reciprocal"
        else -> "about 1 in ${(reciprocal / 5.0).roundToInt() * 5}"
    }
    return DiagnosticFinding(DiagnosticStage.INCOMING_AUDIO, DiagnosticOutcome.PROBLEM,
        DiagnosticCode.CALL_AUDIO_PATCHY,
        "Audio from ${names(affected)} sounds patchy. KithMoot filled in $share of the recent audio.",
        if (affected.size == sources.size && sources.size > 1)
            "Check this device’s connection and any call relay. Compare your results with someone else in the call."
        else "Run this check on both devices while sound is breaking up. Compare results and check both connections and any call relay.",
        audio = worst)
}

internal val signerDiagnostic = DiagnosticFinding(DiagnosticStage.ACCOUNT, DiagnosticOutcome.PROBLEM,
    DiagnosticCode.SIGNER_UNAVAILABLE, "Your signer didn’t complete the account request.",
    "Open your signer, reconnect the same account and approve the request there.", DiagnosticAction.RECONNECT)

internal val waitingDiagnostic = DiagnosticFinding(DiagnosticStage.ACCESS, DiagnosticOutcome.PROBLEM,
    DiagnosticCode.DEVICE_ACCESS_PENDING, "This device is waiting for permission to join.",
    "Ask the room owner to open the room in KithMoot and approve this device’s request. Then check again.")

internal val nodeUnavailableDiagnostic = DiagnosticFinding(DiagnosticStage.NODE, DiagnosticOutcome.PROBLEM,
    DiagnosticCode.ROOM_NODE_UNREACHABLE, "This phone didn’t get a response from the room node.",
    "Check your connection. If it still fails, ask the owner to check that their node is running and reachable.", DiagnosticAction.RETRY_ROOM)

internal val incompleteDiagnosticInvitation = DiagnosticFinding(
    DiagnosticStage.INVITATION, DiagnosticOutcome.PROBLEM, DiagnosticCode.INVITATION_INCOMPLETE,
    "This room invitation is incomplete.", "Ask the room owner for the whole invitation, including the part after #.")

internal fun entryDiagnostic(error: Throwable): DiagnosticFinding {
    val causes = generateSequence(error) { it.cause }.take(5).toList()
    return when {
        causes.any { it is SignerException } -> signerDiagnostic
        causes.any { it is NodeRequestException && it.status == 0 } -> nodeUnavailableDiagnostic
        causes.any { it is MissingGroupInvitationException } -> DiagnosticFinding(
            DiagnosticStage.INVITATION, DiagnosticOutcome.UNKNOWN, DiagnosticCode.INVITATION_NOT_FOUND,
            "The room’s invitation could not be found through this route.",
            "Retry with the whole link. If it still fails, ask the owner to send a current invitation.", DiagnosticAction.RETRY_ROOM)
        else -> DiagnosticFinding(DiagnosticStage.ROOM, DiagnosticOutcome.UNKNOWN, DiagnosticCode.ROOM_OPEN_FAILED,
            "This device didn’t open the room.", "Retry the same room to check access again.", DiagnosticAction.RETRY_ROOM)
    }
}

internal fun messageDiagnostics(state: RoomState, target: DiagnosticTarget): List<DiagnosticFinding> {
    val id = target.message
    val pending = state.pendingChats.find { it.messageId == id }
    val tick = state.deliveryTicks[id]
    val received = state.delivered[id]?.view?.people.orEmpty().isNotEmpty()
    val accepted = tick == TickState.SENT || tick == TickState.NOT_KEPT || received
    val carrier = if (state.quiet || state.cadence != null) "The room’s storage" else "A relay"
    val acceptance = when {
        tick == TickState.NOT_KEPT -> DiagnosticFinding(DiagnosticStage.ACCEPTANCE, DiagnosticOutcome.PROBLEM,
            DiagnosticCode.RELAY_NOT_KEPT, "$carrier accepted the message, but KithMoot could not find a retained copy.",
            "Use Retry on the original message to ask the room to keep it again.")
        accepted -> DiagnosticFinding(DiagnosticStage.ACCEPTANCE, DiagnosticOutcome.PASS, DiagnosticCode.RELAY_ACCEPTED,
            "$carrier accepted this message.")
        pending?.state == PendingChatState.REFUSED -> DiagnosticFinding(DiagnosticStage.ACCEPTANCE, DiagnosticOutcome.PROBLEM,
            DiagnosticCode.RELAY_REFUSED, "The room’s route refused this message.", "Use Retry on the original message when the route is ready.")
        target.draftFailed && id == null -> DiagnosticFinding(DiagnosticStage.ACCEPTANCE, DiagnosticOutcome.UNKNOWN,
            DiagnosticCode.MESSAGE_NOT_PREPARED, "There is no acceptance record for this send.",
            "Return to the draft and follow the message shown there.")
        else -> DiagnosticFinding(DiagnosticStage.ACCEPTANCE, DiagnosticOutcome.UNKNOWN,
            DiagnosticCode.RELAY_ACCEPTANCE_UNVERIFIED, "There is no confirmed acceptance for the selected message.",
            "Check again after the original send finishes.")
    }
    val receipt = if (received) DiagnosticFinding(DiagnosticStage.RECEIPT, DiagnosticOutcome.PASS,
        DiagnosticCode.RECEIPT_CONFIRMED, "Another person’s device confirmed receipt.")
    else DiagnosticFinding(DiagnosticStage.RECEIPT, DiagnosticOutcome.UNKNOWN, DiagnosticCode.RECEIPT_UNVERIFIED,
        "No receipt is available from another person’s device.",
        "Ask whether they can see the original message. Their device may be offline or have delivery receipts off.")
    return listOf(acceptance, receipt)
}
