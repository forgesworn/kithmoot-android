package dev.forgesworn.kithmoot.ui

import android.Manifest
import android.view.WindowManager
import android.view.WindowInsets
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun GuestAdmissionDialog(
    view: GuestAdmissionView,
    openingBusy: Boolean,
    devicesAvailable: Boolean,
    onName: (String) -> Unit,
    onRequest: () -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    devicePreview: GuestDevicePreview? = null,
    permissionAsker: PermissionAsker? = null,
    projectBrand: dev.forgesworn.kithmoot.account.ProjectRoomBrand? = null,
    personas: List<AccountView> = emptyList(),
    onPersona: (String) -> Unit = {},
    switchingPersona: Boolean = false,
    onDiagnostics: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val metrics = remember(context, configuration) { context.getSystemService(WindowManager::class.java).currentWindowMetrics }
    val systemInsets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
    val usableHeight = with(LocalDensity.current) { (metrics.bounds.height() - systemInsets.top - systemInsets.bottom).toDp() }
    val usableWidth = with(LocalDensity.current) { (metrics.bounds.width() - systemInsets.left - systemInsets.right).toDp() }
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    // A decision changes the screen's next action. Keep its explanation in
    // view instead of retaining the device-check button's old scroll position.
    LaunchedEffect(view.id, view.phase) { scroll.scrollTo(0) }
    val checks = remember(view.id, devicePreview) { devicePreview ?: GuestDeviceChecks(context.applicationContext) }
    val previewView = remember(view.id) { PreviewView(context) }
    var permissionGeneration by remember(view.id) { mutableIntStateOf(0) }
    var cameraOn by remember(view.id) { mutableStateOf(false) }
    var microphoneOn by remember(view.id) { mutableStateOf(false) }
    var level by remember(view.id) { mutableFloatStateOf(0f) }
    var mediaNote by remember(view.id) { mutableStateOf<String?>(null) }
    val reviewing = view.phase == GuestAdmissionPhase.PREVIEW
    val persistent = view.opensDirectly
    val persona = personas.firstOrNull { it.pubkey == view.persona }
    val lastPersona = personas.firstOrNull { it.pubkey == view.savedPersona }
    val otherPersonas = personas.filter { it.pubkey != view.persona }
    val canRequest = reviewing && !openingBusy && !switchingPersona && (view.savedPersona == null || view.savedPersona == view.persona)
    var personaMenu by remember(view.id) { mutableStateOf(false) }
    fun personaLabel(account: AccountView) = if (personas.count { it.personaName == account.personaName } > 1)
        "${account.personaName} (${account.short})" else account.personaName
    val currentReviewing by rememberUpdatedState(reviewing)
    val currentId by rememberUpdatedState(view.id)
    val normalPermission = rememberPermissionAsker { mediaNote = it }
    val permission = permissionAsker ?: normalPermission

    fun stopChecks() {
        permissionGeneration++
        checks.stop()
        cameraOn = false; microphoneOn = false; level = 0f
    }

    fun request() {
        if (!canRequest) return
        stopChecks()
        onRequest()
    }

    DisposableEffect(checks, owner, view.id) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                stopChecks()
                mediaNote = "Device checks stopped while KithMoot was away. Press a check again when you are ready."
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { permissionGeneration++; owner.lifecycle.removeObserver(observer); checks.close() }
    }
    LaunchedEffect(view.phase) { if (!reviewing) stopChecks() }

    val terminal = view.phase in setOf(GuestAdmissionPhase.DECLINED, GuestAdmissionPhase.EXPIRED,
        GuestAdmissionPhase.UNAVAILABLE, GuestAdmissionPhase.REVOKED, GuestAdmissionPhase.ROOM_ENDED, GuestAdmissionPhase.CANCELLED)
    val title = when (view.phase) {
        GuestAdmissionPhase.PREVIEW -> if (persistent) "Review this invitation" else InvitationWords.askToJoin(view.roomName)
        GuestAdmissionPhase.DECLINED -> "Your request was declined"
        GuestAdmissionPhase.EXPIRED -> "Your request expired"
        GuestAdmissionPhase.UNAVAILABLE -> "This invitation is unavailable"
        GuestAdmissionPhase.REVOKED -> InvitationWords.LINK_NO_LONGER_VALID_TITLE
        GuestAdmissionPhase.ROOM_ENDED -> "This room has ended"
        GuestAdmissionPhase.CANCELLED -> if (persistent) "Opening was cancelled" else "Your request was cancelled"
        GuestAdmissionPhase.WAITING -> "Waiting to be admitted"
        GuestAdmissionPhase.ADMITTED -> if (persistent) "Opening your room" else "You have been admitted"
        GuestAdmissionPhase.OPENING -> "Opening your room"
        else -> if (persistent) "Request to join" else InvitationWords.askToJoin(view.roomName)
    }
    // An ask-first title already names the room, as on the web's door; say it once.
    val titleNamesRoom = !persistent && view.roomName.isNotBlank() && title == InvitationWords.askToJoin(view.roomName)
    val explanation = view.detail ?: when (view.phase) {
        GuestAdmissionPhase.PREVIEW -> when {
            view.projectInvitation != null -> "Your joined project lists this room. Opening checks access; the logo is only a label."
            persistent -> "Review the room and persona before opening it."
            view.hostApproves -> "Ask to join if this invitation came from the host you trust. The host approves each device. Your access stays on this phone until you forget the room."
            else -> InvitationWords.ASK_LEAD
        }
        GuestAdmissionPhase.OPENING -> "Checking the invitation and your room identity. You can cancel while it opens."
        GuestAdmissionPhase.SIGNING -> "Confirm your account in your signer. You can cancel while it is open."
        GuestAdmissionPhase.SENDING -> "Sending your request… Waiting for relay confirmation."
        GuestAdmissionPhase.WAITING -> if (view.hostApproves) "Your request reached a relay. Waiting for the host to approve this device."
            else "Your request reached a relay. ${InvitationWords.WAITING_FOR_MEMBER}"
        GuestAdmissionPhase.RECONNECTING -> "Your request is not confirmed. Checking the connection and retrying the same request."
        GuestAdmissionPhase.ADMITTED -> when {
            persistent -> "The invitation was checked. Opening the room…"
            view.hostApproves -> "The host approved this device. Opening the room…"
            else -> "An authorised member admitted you. Opening the room…"
        }
        GuestAdmissionPhase.CANCELLED -> if (persistent) "Opening stopped on this device. Review the invitation before trying again."
            else "The request has stopped on this device. A request already sent may still be visible to the host until it expires."
        else -> "Review your details before trying again."
    }

    Dialog(onDismissRequest = { stopChecks(); onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)) {
        Surface(Modifier.sizeIn(maxWidth = usableWidth, maxHeight = usableHeight).fillMaxSize()
            .imePadding().padding(12.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                if (view.roomName.isNotBlank() && !titleNamesRoom) Text(view.roomName, style = MaterialTheme.typography.titleMedium)
                if (reviewing && persona != null) {
                    if (otherPersonas.isNotEmpty() && view.projectInvitation == null && view.savedPersona == null) Box {
                        OutlinedButton(onClick = { personaMenu = true }, enabled = !openingBusy && !switchingPersona,
                            modifier = Modifier.heightIn(min = 48.dp)) { Text("Join as ${personaLabel(persona)}") }
                        DropdownMenu(expanded = personaMenu, onDismissRequest = { personaMenu = false }) {
                            for (choice in otherPersonas) DropdownMenuItem(text = { Text(personaLabel(choice)) }, onClick = {
                                personaMenu = false
                                stopChecks()
                                onPersona(choice.pubkey)
                            })
                        }
                    } else Text("Join as ${personaLabel(persona)}")
                    if (lastPersona != null && lastPersona.pubkey != persona.pubkey && view.projectInvitation == null) {
                        TextButton(enabled = !openingBusy && !switchingPersona,
                            modifier = Modifier.heightIn(min = 48.dp), onClick = { stopChecks(); onPersona(lastPersona.pubkey) }) {
                            Text("Use ${personaLabel(lastPersona)} again")
                        }
                    } else if (view.savedPersona != null && view.savedPersona != persona.pubkey) {
                        Text("Reconnect the persona this room was saved with before opening it.")
                    }
                    if (switchingPersona) Text("Connecting to signer…", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                projectBrand?.let { brand ->
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        dev.forgesworn.kithmoot.ui.room.PrivateLogo(brand.image, brand.projectName, Modifier.size(40.dp))
                        Column(Modifier.weight(1f)) {
                            Text(brand.projectName, style = MaterialTheme.typography.titleSmall)
                            if (brand.roomName != view.roomName) Text(brand.roomName, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (!persistent) Text("This project comes from your joined project list. Its logo is a label, not proof of access.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Text(explanation, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (!persistent && view.phase == GuestAdmissionPhase.WAITING) {
                    Text(InvitationWords.ASK_FOLLOW_UP, style = MaterialTheme.typography.bodySmall)
                }
                if (!persistent || view.projectInvitation != null) OutlinedTextField(value = view.name, onValueChange = onName,
                    enabled = reviewing && !switchingPersona, readOnly = persistent,
                    label = { Text(if (persistent) "Joining as" else InvitationWords.NAME_LABEL) },
                    placeholder = if (persistent) null else ({ Text(InvitationWords.NAME_PLACEHOLDER) }),
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { request() }))
                view.projectInvitation?.let { review -> androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(review.npub, style = MaterialTheme.typography.bodySmall)
                } }
                if (reviewing) {
                    if (!persistent) Text(InvitationWords.CHECKS_HEADING, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp).semantics { heading() })
                    Text(if (persistent) "Device checks are optional and stay on this phone. They stop before the room opens."
                        else InvitationWords.CHECKS_NOTE, style = MaterialTheme.typography.bodySmall)
                    if (!devicesAvailable) Text("Leave your active call before checking devices here.", style = MaterialTheme.typography.bodySmall)
                    mediaNote?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = devicesAvailable, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                            if (cameraOn) { checks.stopCamera(); cameraOn = false }
                            else {
                                val generation = permissionGeneration
                                permission.ask(PermissionAsk(Manifest.permission.CAMERA, "Preview your camera",
                                    "Show your camera on this phone only. This does not join a call or send video to the room.",
                                    "Camera permission was not granted. You can still request to join.", onGranted = {
                                        if (currentReviewing && currentId == view.id && generation == permissionGeneration) {
                                            cameraOn = true; mediaNote = "Starting the local camera…"
                                            checks.startCamera(owner, previewView,
                                                onReady = { mediaNote = "Camera preview stays on this phone." },
                                                onFailure = { cameraOn = false; mediaNote = "The camera could not start. You can still request to join." })
                                        }
                                    }))
                            }
                        }) { Text(if (cameraOn) "Stop camera" else InvitationWords.PREVIEW_CAMERA) }
                        OutlinedButton(enabled = devicesAvailable, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                            if (microphoneOn) { checks.stopMicrophone(); microphoneOn = false; level = 0f }
                            else {
                                val generation = permissionGeneration
                                permission.ask(PermissionAsk(Manifest.permission.RECORD_AUDIO, "Check your microphone",
                                    "Measure the microphone level on this phone only. No sound is sent or saved.",
                                    "Microphone permission was not granted. You can still request to join.", onGranted = {
                                        if (currentReviewing && currentId == view.id && generation == permissionGeneration) {
                                            microphoneOn = true; mediaNote = "Microphone sound is not sent or saved."
                                            checks.startMicrophone(scope, onLevel = { level = it },
                                                onFailure = { microphoneOn = false; level = 0f; mediaNote = "The microphone could not start. You can still request to join." })
                                        }
                                    }))
                            }
                        }) { Text(if (microphoneOn) "Stop microphone" else InvitationWords.TEST_MICROPHONE) }
                    }
                    if (cameraOn) AndroidView(factory = { previewView }, modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).aspectRatio(4f / 3f))
                    if (microphoneOn) {
                        Text("Microphone level", style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth())
                    }
                    if (!persistent) {
                        Button(onClick = { request() }, enabled = canRequest, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(InvitationWords.REQUEST) }
                        TextButton(onClick = { stopChecks(); onClose() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(InvitationWords.CLOSE_INVITATION) }
                    }
                }
                if (!reviewing) onDiagnostics?.let { run ->
                    TextButton({ stopChecks(); run() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Run diagnostics") }
                }
                if (terminal) {
                    if (view.phase !in setOf(GuestAdmissionPhase.REVOKED, GuestAdmissionPhase.ROOM_ENDED)) Button(onClick = onRetry, enabled = !openingBusy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Review and retry") }
                    OutlinedButton(onClick = { stopChecks(); onClose() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Back to rooms") }
                }
            }
            if (persistent && reviewing) Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { request() }, enabled = canRequest, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Open room") }
                OutlinedButton(onClick = { stopChecks(); onClose() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Close invitation") }
            } else if (!reviewing && !terminal) Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = { stopChecks(); onCancel() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (persistent) "Cancel opening" else "Cancel request")
                }
            }
            }
        }
    }
}
