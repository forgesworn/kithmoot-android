package dev.forgesworn.kithmoot.ui

import android.Manifest
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class DiagnosticJourney(val target: DiagnosticTarget, val firstSymptom: DiagnosticSymptom?) {
    var symptom by mutableStateOf(firstSymptom)
    var findings by mutableStateOf<List<DiagnosticFinding>>(emptyList())
    var step by mutableStateOf<DiagnosticStage?>(null)
    var check by mutableIntStateOf(0)
    var suspended by mutableStateOf(false)
    var confirmedCall by mutableStateOf<CallSummary?>(null)
    var testedSoundOutput: DiagnosticSoundOutput? = null

    fun resetSoundCheck() {
        testedSoundOutput = null
        findings = findings.map { if (it.stage == DiagnosticStage.SOUND) readyDevice(it.stage) else it }
    }

    fun soundOutputChanged(output: DiagnosticSoundOutput) {
        if (testedSoundOutput != null && testedSoundOutput != output) resetSoundCheck()
    }
}

internal enum class DiagnosticSoundOutput {
    MEDIA, CALL_SPEAKER, CALL_OTHER;

    val inCall: Boolean get() = this != MEDIA
}

private val deviceStages = listOf(DiagnosticStage.MICROPHONE, DiagnosticStage.CAMERA, DiagnosticStage.SOUND)

private fun readyDevice(stage: DiagnosticStage) = DiagnosticFinding(stage, DiagnosticOutcome.READY, DiagnosticCode.DEVICE_NOT_CHECKED,
    when (stage) {
        DiagnosticStage.MICROPHONE -> "Speak to see if this phone detects sound from the selected microphone."
        DiagnosticStage.CAMERA -> "Start a local preview to see what the selected camera shows."
        else -> "Play a short sound and say whether you heard it."
    })

private fun DiagnosticJourney.updateDevice(finding: DiagnosticFinding) {
    if (step == finding.stage) findings = findings.map { if (it.stage == finding.stage) finding else it }
}

@Composable
internal fun DiagnosticsDialog(
    journey: DiagnosticJourney, model: RoomViewModel, room: RoomState,
    opening: Boolean, onDismiss: () -> Unit, onAction: (DiagnosticAction) -> Unit,
) {
    var checking by remember { mutableStateOf(false) }
    var showDetails by remember(journey.step) { mutableStateOf(false) }
    var summaryText by remember(journey) { mutableStateOf<String?>(null) }
    var report by remember(journey) { mutableStateOf<SupportReport?>(null) }
    var sending by remember(journey) { mutableStateOf(false) }
    var receipt by remember(journey) { mutableStateOf(false) }
    var failed by remember(journey) { mutableStateOf(false) }
    val summary = summaryText != null
    var copied by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val symptom = journey.symptom
    val forCall = symptom == DiagnosticSymptom.CALL
    val soundOutput = when {
        !room.onCall -> DiagnosticSoundOutput.MEDIA
        room.loudspeakerOn -> DiagnosticSoundOutput.CALL_SPEAKER
        else -> DiagnosticSoundOutput.CALL_OTHER
    }
    LaunchedEffect(journey, soundOutput) { journey.soundOutputChanged(soundOutput) }
    val preparingCall = symptom == DiagnosticSymptom.CALL && room.roomId == journey.target.room && room.mediaStarting
    LaunchedEffect(journey, symptom, journey.check, opening, preparingCall) {
        if (symptom == null) return@LaunchedEffect
        if (symptom == DiagnosticSymptom.DEVICES) {
            if (journey.findings.isEmpty()) journey.findings = deviceStages.map(::readyDevice)
            if (journey.step == null) journey.step = DiagnosticStage.MICROPHONE
            return@LaunchedEffect
        }
        checking = true
        if (opening || preparingCall) return@LaunchedEffect
        try {
            val previous = journey.step
            val findings = model.checkDiagnostics(symptom, journey.target, journey.confirmedCall)
            journey.findings = findings
            journey.step = findings.firstOrNull { it.outcome == DiagnosticOutcome.PROBLEM }?.stage
                ?: previous?.takeIf { stage -> findings.any { it.stage == stage } }
                ?: findings.firstOrNull { it.outcome == DiagnosticOutcome.UNKNOWN }?.stage
                ?: findings.firstOrNull()?.stage
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val stage = when (symptom) {
                DiagnosticSymptom.CALL -> DiagnosticStage.SIGNALLING
                DiagnosticSymptom.MESSAGES -> DiagnosticStage.ROUTE
                DiagnosticSymptom.ROOMS -> DiagnosticStage.ROOM_LIST
                else -> DiagnosticStage.ROOM
            }
            journey.findings = listOf(DiagnosticFinding(stage, DiagnosticOutcome.UNKNOWN, DiagnosticCode.CHECK_UNAVAILABLE,
                "This check could not finish.", "Check the connection and try again."))
            journey.step = stage
        } finally { checking = false }
    }
    val result = journey.findings.firstOrNull { it.stage == journey.step }
    val title = when {
        report != null -> "Report a problem"
        summary -> if (forCall) "Call diagnostics" else "Support summary"
        symptom == null -> "What’s going wrong?"
        result != null -> result.stage.words
        else -> "Checking the connection"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    report != null -> {
                        Text("Only the text below goes to KithMoot support in an encrypted Nostr DM from a one-use key. Relays can see your IP address, the recipient and timing.")
                        Text("Recipient · npub1mgvl…u0e7q2", style = MaterialTheme.typography.bodySmall)
                        if (!model.canSendSupportReport()) Text("Sending requires Nostr access. Your network settings have not changed.")
                        if (failed) Text("Delivery unconfirmed. You can retry with the same reference.")
                        if (receipt) Text("A relay accepted report ${report?.reference}. Keep this reference for support.",
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        SelectionContainer { Text(report?.text.orEmpty()) }
                    }
                    summary -> {
                        SelectionContainer { Text(summaryText.orEmpty()) }
                        if (copied) Text(if (forCall) "Call diagnostics copied." else "Support summary copied.", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    symptom == null -> DiagnosticSymptom.entries.forEach { choice ->
                        OutlinedButton(onClick = {
                            journey.symptom = choice
                            journey.findings = emptyList()
                            journey.step = null
                        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(choice.words) }
                    }
                    else -> {
                        if (symptom != DiagnosticSymptom.DEVICES) journey.target.label?.let { Text(it) }
                        if (checking) Text("Checking…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        if (result != null) {
                            val index = journey.findings.indexOf(result) + 1
                            Text("Check $index of ${journey.findings.size} · ${result.outcome.words}",
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelLarge)
                            Text(result.happened)
                            result.next?.let { Text(it) }
                            if (symptom == DiagnosticSymptom.DEVICES) {
                                key(result.stage, soundOutput.takeIf { result.stage == DiagnosticStage.SOUND }) {
                                    DiagnosticDevice(journey, result, model, room, soundOutput)
                                }
                            } else {
                                result.action?.let { action ->
                                    Button(enabled = !checking, onClick = {
                                        when (action) {
                                            DiagnosticAction.RETRY_ROOM -> { model.retryDiagnosticRoom(journey.target); journey.check++ }
                                            DiagnosticAction.RETRY_SAVED_ACCOUNT, DiagnosticAction.RETRY_ROOM_LIST, DiagnosticAction.RETRY_LOCAL_ROOMS -> {
                                                checking = true
                                                scope.launch {
                                                    try { withTimeoutOrNull(30_000) { model.recoverRoomList(action) } }
                                                    catch (error: CancellationException) { throw error }
                                                    catch (_: Exception) { /* Recheck the current state. */ }
                                                    finally { checking = false; journey.check++ }
                                                }
                                            }
                                            DiagnosticAction.CONFIRM_CALL -> { journey.confirmedCall = room.currentCall; journey.check++ }
                                            else -> onAction(action)
                                        }
                                    }) {
                                        Text(if (action == DiagnosticAction.RELAY_SETTINGS && room.onCall)
                                            "Leave call and open relay settings" else action.words)
                                    }
                                }
                                if (result.action == null) Button(enabled = !checking, onClick = { journey.check++ }) { Text("Check again") }
                                else TextButton(enabled = !checking, onClick = { journey.check++ }) { Text("Check again") }
                            }
                            if (journey.findings.size > 1) journey.findings.forEach { finding ->
                                TextButton(enabled = finding.stage != journey.step, onClick = { journey.step = finding.stage }) {
                                    Text("${finding.stage.words} · ${finding.outcome.words}")
                                }
                            }
                            if (result.outcome != DiagnosticOutcome.READY) {
                                TextButton({ showDetails = !showDetails }) { Text(if (showDetails) "Hide details" else "Show details") }
                                if (showDetails) Text(result.code.name)
                            }
                            if (!forCall && journey.findings.any { it.outcome in setOf(DiagnosticOutcome.PROBLEM, DiagnosticOutcome.UNKNOWN) }) {
                                TextButton({ summaryText = diagnosticsSummary(journey.findings) }) { Text("Preview support summary") }
                            }
                        }
                        TextButton({
                            failed = false
                            receipt = false
                            report = model.supportPreview(journey)
                        }) { Text("Report a problem") }
                        if (journey.firstSymptom == null) TextButton({
                            journey.symptom = null
                            journey.findings = emptyList()
                            journey.step = null
                        }) { Text("Choose another problem") }
                    }
                }
            }
        },
        confirmButton = {
            if (report != null) {
                if (!receipt) Button(enabled = !sending && model.canSendSupportReport(), onClick = {
                    val snapshot = report ?: return@Button
                    if (sending || receipt) return@Button
                    sending = true
                    failed = false
                    scope.launch {
                        try {
                            model.sendSupportReport(journey, snapshot)
                            receipt = true
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { failed = true }
                        finally { sending = false }
                    }
                }) { Text(if (sending) "Sending…" else "Send encrypted report") }
            } else if (summary) Button(onClick = {
                clipboard.setText(AnnotatedString(summaryText.orEmpty()))
                copied = true
            }) { Text(if (forCall) "Copy call diagnostics" else "Copy support summary") }
            else if (forCall) Button(onClick = {
                // Freeze exactly the preview that the person chooses to copy.
                summaryText = diagnosticsSummary(journey.findings) + "\n" + model.callDiagnostics(journey.target)
            }) { Text("Preview call diagnostics") }
        },
        dismissButton = {
            TextButton(enabled = !sending, onClick = if (report != null && !receipt) ({
                report = null
            }) else if (summary) ({
                summaryText = null
                copied = false
            }) else onDismiss) { Text(if (summary || report != null && !receipt) "Back to results" else "Close") }
        },
    )
}

@Composable
private fun DiagnosticDevice(
    journey: DiagnosticJourney, result: DiagnosticFinding, model: RoomViewModel, room: RoomState,
    soundOutput: DiagnosticSoundOutput,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val stage = result.stage
    val camera = stage == DiagnosticStage.CAMERA
    val microphone = stage == DiagnosticStage.MICROPHONE
    val permission = if (camera) Manifest.permission.CAMERA else Manifest.permission.RECORD_AUDIO
    var front by remember { mutableStateOf(model.diagnosticUsesFrontCamera()) }
    val devices = remember(context) { GuestDeviceChecks(context) {
        if (model.diagnosticUsesFrontCamera()) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
    } }
    var active by remember { mutableStateOf(false) }
    var tonePlaying by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var canConfirm by remember { mutableStateOf(false) }
    var requested by remember { mutableStateOf(false) }
    var detected by remember { mutableStateOf(false) }
    fun update(outcome: DiagnosticOutcome, code: DiagnosticCode, words: String, next: String? = null, action: DiagnosticAction? = null) {
        journey.updateDevice(DiagnosticFinding(stage, outcome, code, words, next, action))
    }
    fun unavailable() {
        active = false
        canConfirm = false
        update(DiagnosticOutcome.UNKNOWN, DiagnosticCode.DEVICE_UNAVAILABLE, "This phone couldn’t start the selected device.",
            "Check Android’s privacy controls and whether another app is using the device, then check again.")
    }
    fun blocked() {
        update(DiagnosticOutcome.PROBLEM, DiagnosticCode.DEVICE_PERMISSION_BLOCKED,
            "Android hasn’t granted KithMoot access to the ${stage.words.lowercase()}.",
            "In Permissions, allow ${stage.words.lowercase()} access while using the app, then return and check again.", DiagnosticAction.PERMISSIONS)
    }
    fun begin() {
        active = true
        canConfirm = false
        detected = false
        level = 0f
        journey.updateDevice(readyDevice(stage))
        if (microphone) devices.startMicrophone(scope, { reading ->
            level = reading
            if (!detected && reading >= 0.012f) {
                detected = true
                update(DiagnosticOutcome.PASS, DiagnosticCode.MIC_DETECTED, "This phone detected sound from the microphone.")
            }
        }, ::unavailable)
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (requested) {
            requested = false
            if (granted) begin() else blocked()
        }
    }
    DisposableEffect(owner, devices) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                requested = false
                active = false
                canConfirm = false
                tonePlaying = false
                devices.stop()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); devices.close() }
    }
    LaunchedEffect(active, microphone) {
        if (active && microphone) {
            delay(6500)
            if (!detected) update(DiagnosticOutcome.UNKNOWN, DiagnosticCode.MIC_NO_SIGNAL, "The microphone hasn’t picked up a clear sound.",
                "Speak close to the selected mic. Check the connected headset and Android’s microphone access, then check again.")
        }
    }
    LaunchedEffect(tonePlaying) {
        if (!tonePlaying) return@LaunchedEffect
        journey.testedSoundOutput = soundOutput
        val tone = runCatching { ToneGenerator(if (soundOutput.inCall) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC, 55) }.getOrNull()
        try {
            if (tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 650) == true) {
                canConfirm = true
                update(DiagnosticOutcome.READY, DiagnosticCode.SOUND_PLAYED, "Did you hear the test sound?")
                delay(750)
            } else unavailable()
        } finally { tone?.release(); tonePlaying = false }
    }

    if (camera && !room.cameraOn) {
        Text(if (front) "Front camera" else "Rear camera", style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = {
            devices.stopCamera()
            active = false
            canConfirm = false
            model.switchDiagnosticCamera()
            front = model.diagnosticUsesFrontCamera()
            journey.updateDevice(readyDevice(stage))
        }) { Text("Switch camera") }
    }
    if (stage == DiagnosticStage.SOUND) {
        if (soundOutput.inCall) {
            TextButton(onClick = {
                tonePlaying = false
                canConfirm = false
                journey.resetSoundCheck()
                model.setLoudspeakerOn(!room.loudspeakerOn)
            }) { Text(if (room.loudspeakerOn) "Use headset or earpiece" else "Use loudspeaker") }
        } else {
            Text("This checks Android’s media output. Join the call to check its audio output.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
    if (camera && active) Box(Modifier.fillMaxWidth().height(150.dp).clipToBounds()) {
        AndroidView(
            modifier = Modifier.matchParentSize(),
            factory = {
                PreviewView(it).also { view ->
                    // Clip the native video to a fixed region in the scrollable dialog.
                    view.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    view.scaleType = PreviewView.ScaleType.FIT_CENTER
                    view.outlineProvider = android.view.ViewOutlineProvider.BOUNDS
                    view.clipToOutline = true
                    devices.startCamera(owner, view, {
                        if (active) {
                            canConfirm = true
                            update(DiagnosticOutcome.READY, DiagnosticCode.CAMERA_PREVIEW, "Can you see a picture in the preview?")
                        }
                    }, ::unavailable)
                }
            }, onRelease = { devices.stopCamera() }, update = {},
        )
    }
    if (microphone && active) LinearProgressIndicator(progress = { (level * 5).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics { contentDescription = "Microphone level" })
    if (canConfirm) {
        Button(onClick = {
            devices.stop()
            active = false
            canConfirm = false
            update(DiagnosticOutcome.PASS, if (camera) DiagnosticCode.CAMERA_CONFIRMED else DiagnosticCode.SOUND_HEARD,
                when {
                    camera -> "You confirmed that the selected camera shows a picture."
                    soundOutput.inCall -> "You heard the test sound on the call output."
                    else -> "You heard the test sound on Android’s media output."
                })
        }) { Text(if (camera) "I can see the preview" else "I heard it") }
        TextButton(onClick = {
            devices.stop()
            active = false
            canConfirm = false
            if (camera) unavailable()
            else update(DiagnosticOutcome.PROBLEM, DiagnosticCode.SOUND_NOT_HEARD, "You didn’t hear the test sound.",
                "Turn up the volume and check which speaker or headset Android is using, then check again.", DiagnosticAction.SOUND_SETTINGS)
        }) { Text(if (camera) "I can’t see a picture" else "I didn’t hear it") }
    } else {
        result.action?.let { action ->
            val intent = if (action == DiagnosticAction.PERMISSIONS)
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            else Intent(Settings.ACTION_SOUND_SETTINGS)
            if (intent.resolveActivity(context.packageManager) != null) Button(onClick = { context.startActivity(intent) }) { Text(action.words) }
        }
        val label = if (result.code != DiagnosticCode.DEVICE_NOT_CHECKED) "Check again" else
            if (camera) "Start preview" else if (microphone) "Start microphone test" else "Play test sound"
        val run = {
            devices.stop()
            active = false
            when {
                microphone && room.micOn || camera && room.cameraOn -> update(DiagnosticOutcome.UNKNOWN,
                    DiagnosticCode.DEVICE_BUSY, "The current call is using the ${stage.words.lowercase()}.",
                    "Turn it off in the call controls, then return here to run a local check.")
                stage == DiagnosticStage.SOUND -> tonePlaying = true
                isGranted(context, permission) -> begin()
                else -> { requested = true; request.launch(permission) }
            }
        }
        if (!active || result.outcome != DiagnosticOutcome.READY) {
            if (result.action == null) Button(onClick = run, enabled = !tonePlaying && !requested) { Text(label) }
            else TextButton(onClick = run, enabled = !requested) { Text(label) }
        }
    }
}
