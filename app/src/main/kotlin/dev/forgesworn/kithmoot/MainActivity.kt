package dev.forgesworn.kithmoot

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.forgesworn.kithmoot.ui.theme.LocalTextSizeSetting
import dev.forgesworn.kithmoot.ui.theme.Appearance
import dev.forgesworn.kithmoot.ui.theme.AppearanceSetting
import dev.forgesworn.kithmoot.ui.theme.LocalAppearanceSetting
import dev.forgesworn.kithmoot.ui.theme.Palette
import dev.forgesworn.kithmoot.ui.theme.TextSize
import dev.forgesworn.kithmoot.ui.theme.TextSizeSetting
import dev.forgesworn.kithmoot.ui.room.NodeJoinDialog
import dev.forgesworn.kithmoot.ui.room.NodeVeilDialog
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.compose.runtime.saveable.rememberSaveable
import dev.forgesworn.kithmoot.ui.Stage
import dev.forgesworn.kithmoot.ui.KithMootApp
import dev.forgesworn.kithmoot.ui.RoomViewModel
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.activity.result.contract.ActivityResultContracts
import dev.forgesworn.kithmoot.account.Nip55Bridge
import dev.forgesworn.kithmoot.account.SignetSignIn
import dev.forgesworn.kithmoot.protocol.WeeklyMeeting
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The only activity.
 *
 * It is `singleTask` in the manifest, so a join link tapped while a room is
 * already open arrives at [onNewIntent] on the running instance rather than
 * standing up a second copy of the application on top of a live session.
 */
class MainActivity : ComponentActivity() {

    private val roomModel: RoomViewModel by viewModels()
    // Opening another room beside a call needs its own model. Creating it at
    // every launch also restores its encrypted stores and starts its observers.
    private val visitorModel = lazy {
        val factory = viewModelFactory {
            initializer { RoomViewModel(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]!!, chatOnly = true) }
        }
        ViewModelProvider(this, factory)["chat-only", RoomViewModel::class.java]
    }
    private var traceVisiting = false

    /** A link that has arrived and not yet been acted on. */
    private val incoming = MutableStateFlow<String?>(null)
    /** The browser coming back from Signet with a sign-in. */
    private val signetReturn = MutableStateFlow<String?>(null)
    private val pictureInPicture = MutableStateFlow(false)
    /**
     * Whether the person can see this application.
     *
     * Only the camera background pipeline reads it, and it reads it to stop a
     * segmentation model running on a phone that is in somebody's pocket. See
     * RoomViewModel.setAppVisible.
     */
    private val visible = MutableStateFlow(true)
    private val notificationRoom = MutableStateFlow<String?>(null)
    private val notificationInvitation = MutableStateFlow<String?>(null)
    /** A room to open and join the call in, off an Answer press - the
     *  notification's action or [dev.forgesworn.kithmoot.ui.incoming.IncomingCallActivity]. */
    private data class CallAnswer(val roomId: String, val withoutAudio: Boolean)
    private val answerCallRoom = MutableStateFlow<CallAnswer?>(null)

    private fun Intent.callAnswer() =
        getStringExtra(dev.forgesworn.kithmoot.notifications.IncomingCallRinger.EXTRA_ROOM_ID)?.let { id ->
            CallAnswer(id, getBooleanExtra(dev.forgesworn.kithmoot.notifications.IncomingCallActionReceiver.EXTRA_WITHOUT_AUDIO, false))
        }
    /** True from Answer on the lock screen until that call is over: see [showOverLock]. */
    private val answeredOverLock = MutableStateFlow(false)
    /** An answer is opening its room and joining the call: no other prompt may cover it. */
    private val answering = MutableStateFlow(false)
    private val renewRequested = MutableStateFlow(false)

    /**
     * Signer intents. A NIP-55 signer app is another activity started for a
     * result, and only an activity can do that; the view model asks through
     * the application's [dev.forgesworn.kithmoot.account.SignerRelay], which keeps
     * the request and its timeout, so this activity being recreated while the
     * signer is up neither loses the answer nor leaves the request waiting.
     */
    private val signerRelay get() = (application as KithMootApplication).signerRelay
    private val signerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        signerRelay.deliver(result.resultCode == RESULT_OK, result.data)
    }
    private val startSigner: (Intent) -> Unit = { intent -> signerLauncher.launch(intent) }

    /**
     * RECORD_AUDIO for a call answered straight in, like Signal or WhatsApp -
     * asked for here rather than through [dev.forgesworn.kithmoot.ui.Permissions],
     * since answering runs before the room composable's own asker exists for
     * this room. A refusal joins muted rather than failing the answer.
     */
    private var micPermissionAnswer: CompletableDeferred<Boolean>? = null
    private val micPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micPermissionAnswer?.complete(granted)
        micPermissionAnswer = null
    }

    private suspend fun ensureMicForAnswer(): Boolean {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return true
        val answer = CompletableDeferred<Boolean>()
        micPermissionAnswer = answer
        return try {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            answer.await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            false
        } finally {
            if (micPermissionAnswer === answer) micPermissionAnswer = null
        }
    }
    override fun onDestroy() {
        roomModel.attachScreen(null)
        signerRelay.detach(startSigner)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StartupTiming.activityCreated()
        // A room's board opens lists and pickers over itself, which needs this screen's window.
        roomModel.attachScreen(this)
        dev.forgesworn.kithmoot.relay.OrbotTrace.enable(intent)
        signerRelay.attach(startSigner)
        enableEdgeToEdge()
        if (intent.action == dev.forgesworn.kithmoot.notifications.ChatNotifications.OPEN) notificationRoom.value = intent.getStringExtra(dev.forgesworn.kithmoot.notifications.ChatNotifications.ROOM)
        else if (routePrivateInvitation(intent)) Unit
        else if (intent.action == dev.forgesworn.kithmoot.service.CredentialRenewal.ACTION_RENEW) renewRequested.value = true
        else if (intent.action == dev.forgesworn.kithmoot.notifications.IncomingCallActionReceiver.ACTION_ANSWER) {
            answered(intent)
            answerCallRoom.value = intent.callAnswer()
        } else signetFrom(intent)?.let { signetReturn.value = it } ?: run { incoming.value = linkFrom(intent) }

        setContent {
            var textSize by remember { mutableStateOf(TextSize.load(this)) }
            val textSetting = remember(textSize) { TextSizeSetting(textSize) { chosen -> TextSize.save(this, chosen); textSize = chosen } }
            var appearance by remember { mutableStateOf(Appearance.load(this)) }
            var palette by remember { mutableStateOf(Palette.load(this)) }
            val appearanceSetting = remember(appearance, palette) {
                AppearanceSetting(appearance, palette,
                    { chosen -> Appearance.save(this, chosen); appearance = chosen },
                    { chosen -> Palette.save(this, chosen); palette = chosen })
            }
            KithMootTheme(textScale = textSize.scale, appearance = appearance, palette = palette) {
              CompositionLocalProvider(LocalTextSizeSetting provides textSetting, LocalAppearanceSetting provides appearanceSetting,
                  dev.forgesworn.kithmoot.update.LocalUpdateIdle provides (application as KithMootApplication).updates.idle) {
                val model = roomModel
                val spryPairing by model.spryPairingRequest.collectAsState()
                val spryBusy by model.spryPairingBusy.collectAsState()
                val spryAccountState by model.start.collectAsState()
                var reviewingInvitation by rememberSaveable { mutableStateOf<String?>(null) }
                LaunchedEffect(model) {
                    notificationInvitation.filterNotNull().collect { id ->
                        notificationInvitation.value = null
                        reviewingInvitation = null
                        model.awaitAccountRestored()
                        val inbox = kotlinx.coroutines.withTimeoutOrNull(20_000) {
                            model.start.first { it.contactInbox.ready || it.contactInbox.error != null }.contactInbox
                        }
                        if (inbox?.invitations?.any { it.id == id && it.recipient == model.start.value.account?.pubkey } == true) {
                            reviewingInvitation = id
                        } else model.showNotice("That private invitation is unavailable for the current persona.")
                    }
                }
                val reviewed = spryAccountState.contactInbox.invitations.firstOrNull {
                    it.id == reviewingInvitation && it.recipient == spryAccountState.account?.pubkey
                }
                if (reviewed != null && !getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) {
                    val reviewedCtx = model.preDecisionContextForPrivateInvitation(reviewed)
                    dev.forgesworn.kithmoot.ui.IdentityInspectDialog(
                        context = reviewedCtx,
                        title = "Private conversation invitation",
                        onDismiss = { reviewingInvitation = null },
                        onMarkChecked = { pk, name -> model.rememberLocalIdentityCheck(pk, name) },
                        onForgetCheck = { pk -> model.forgetLocalIdentityCheck(pk) },
                        proceedLabel = if (reviewedCtx.requiresConfirmation) "Open conversation anyway" else "Open conversation",
                        onProceed = {
                            reviewingInvitation = null
                            model.openContactInvitation(reviewed.id)
                        },
                    )
                }
                spryPairing?.let { pairing ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { model.cancelSpryPairing() },
                        title = { androidx.compose.material3.Text("Pair Spry with KithMoot?") },
                        text = { androidx.compose.material3.Text("${if (pairing.endpoint.startsWith("spry:")) "Your Spry node" else java.net.URI(pairing.endpoint).host} can help connect your calls. KithMoot shares this relay automatically in new and existing rooms you own. In other rooms, you choose under Privacy and connection. Rooms hosted on a KithMoot node use that node. Your room and media keys stay in KithMoot. ${if (spryAccountState.sprySyncAvailable) "The pairing is encrypted to your Nostr account and shared with your other signed-in devices." else "This pairing stays on this device. Sign in with Nostr before pairing to share it with your other devices."}") },
                        confirmButton = { androidx.compose.material3.TextButton(onClick = { model.confirmSpryPairing() }, enabled = !spryBusy) {
                            androidx.compose.material3.Text(if (spryBusy) "Pairing…" else "Pair Spry") } },
                        dismissButton = { androidx.compose.material3.TextButton(onClick = { model.cancelSpryPairing() }, enabled = !spryBusy) { androidx.compose.material3.Text("Cancel") } },
                    )
                }
                val nodeSettings by model.nodeSettings.collectAsState()
                val nodeHostChoice by model.nodeHostChoice.collectAsState()
                nodeHostChoice?.let { choice ->
                    dev.forgesworn.kithmoot.ui.room.NodeHostDialog(choice,
                        onChoose = model::chooseNodeRoom, onOrdinary = model::chooseRelayRoom, onCancel = model::cancelNodeHostChoice)
                }
                nodeSettings.pairingOrigin?.let { origin ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = model::cancelNodePairing,
                        title = { androidx.compose.material3.Text("Pair your KithMoot node?") },
                        text = { androidx.compose.foundation.layout.Column {
                            androidx.compose.material3.Text("${java.net.URI(origin).host} will host rooms you choose to create there. Room messages and calls go through this node, with files off. Your room keys stay in KithMoot. This pairing stays on this device.")
                            if (spryAccountState.account == null) androidx.compose.material3.Text("Sign in first, then open the node's pairing link again.")
                            nodeSettings.message?.let { androidx.compose.material3.Text(it) }
                        } },
                        confirmButton = { androidx.compose.material3.TextButton(onClick = model::confirmNodePairing, enabled = !nodeSettings.busy && spryAccountState.account != null) {
                            androidx.compose.material3.Text(if (nodeSettings.busy) "Pairing…" else "Pair node") } },
                        dismissButton = { androidx.compose.material3.TextButton(onClick = model::cancelNodePairing, enabled = !nodeSettings.busy) { androidx.compose.material3.Text("Cancel") } },
                    )
                }
                model.signerBridge = signerRelay
                // Beside a call, another room opens in a second, chat-only
                // instance, so the call's session, engine and notifications
                // carry on untouched. Nothing a person navigates to ends a call.
                val visitor by visitorModel
                var visiting by rememberSaveable { mutableStateOf(false) }
                SideEffect { traceVisiting = visiting }
                val callStage by model.stage.collectAsState()
                val callRoom by model.room.collectAsState()
                val callVideos by model.videos.collectAsState()
                val callAccount by model.start.collectAsState()
                val visitorStage = if (visiting) visitor.stage.collectAsState().value else Stage.START
                // A link opened beside a docked call belongs to the displayed chat instance.
                val nodeJoinModel = if (visiting) visitor else model
                val nodeJoin by nodeJoinModel.nodeJoin.collectAsState()
                val nodeVeil by nodeJoinModel.nodeVeil.collectAsState()
                val diagnostics by nodeJoinModel.diagnosticJourney.collectAsState()
                nodeVeil?.takeIf { diagnostics == null }?.let { proof ->
                    NodeVeilDialog(proof,
                        onSubmit = { nodeJoinModel.submitNodeVeil(proof.request, it) },
                        onRefresh = { nodeJoinModel.refreshNodeVeil(proof.request) },
                        onCancel = nodeJoinModel::cancelNodeVeil)
                }
                nodeJoin?.takeIf { diagnostics == null && nodeVeil == null }?.let { offer ->
                    NodeJoinDialog(
                        ownerRecovery = offer.ownerRecovery,
                        waiting = offer.waitingUntil != null,
                        busy = offer.busy,
                        host = java.net.URI(offer.node.origin).host,
                        message = offer.message,
                        onAsk = nodeJoinModel::askToJoinNode,
                        onCancel = nodeJoinModel::stopNodeJoin,
                        onDiagnostics = { nodeJoinModel.launchDiagnostics(dev.forgesworn.kithmoot.ui.DiagnosticSymptom.ROOM) },
                    )
                }
                // With the call gone and the visited room closed, there is only
                // one instance left worth showing.
                LaunchedEffect(visiting, callStage, visitorStage) {
                    if (visiting && callStage != Stage.ROOM && visitorStage == Stage.START) {
                        visitor.cancelNodeJoin()
                        visiting = false
                    }
                }
                val backToCall = {
                    visitor.cancelNodeJoin()
                    if (visitor.stage.value == Stage.ROOM) visitor.leave()
                    visiting = false
                }
                // Collected rather than keyed on the value: clearing the
                // request would otherwise change the key and cancel the very
                // effect that is still opening the room.
                LaunchedEffect(Unit) { notificationRoom.filterNotNull().collect { id ->
                    notificationRoom.value = null
                    // Arrived with the return, so this, not the parked room, is what opens.
                    model.forgetParkedRoom()
                    val callRoom = model.room.value
                    if (visiting && id == callRoom.roomId) { backToCall(); return@collect }
                    // A message from another room while on a call: open it
                    // beside the call, as the rooms list would, never instead of it.
                    if (!visiting && model.stage.value == Stage.ROOM && callRoom.onCall && id != callRoom.roomId) {
                        visitor.borrowAccount(model)
                        visitor.callRoomId = callRoom.roomId
                        visitor.refreshSavedRooms()
                        visiting = true
                    }
                    val target = if (visiting) visitor else model
                    target.start.first { state -> !state.loadingRooms }
                    model.awaitAccountRestored()
                    target.openNotificationRoom(id)
                } }
                // Collected for the same reason: an answer must run to the join.
                LaunchedEffect(Unit) { answerCallRoom.filterNotNull().collect { answer ->
                    val id = answer.roomId
                    answerCallRoom.value = null
                    model.forgetParkedRoom()
                    answering.value = true
                    var joining = false
                    try {
                        if (visiting) backToCall()
                        val began = android.os.SystemClock.elapsedRealtime()
                        val opened = withTimeoutOrNull(OVER_LOCK_JOIN_MS) { model.openRoomForCallAnswer(id, withoutAudio = answer.withoutAudio) } == true
                        android.util.Log.i("KithMootJoin", "answer room ${if (opened) "ready" else "unavailable"} afterMs=${android.os.SystemClock.elapsedRealtime() - began}")
                        if (!opened) {
                            model.showNotice(model.start.value.error ?: "Couldn’t open the room to answer. Open the room and try joining again.")
                            return@collect
                        }
                        model.showCallView()
                        if (!model.room.value.onCall && answer.withoutAudio) {
                            model.joinWithoutAudio(expectedRoom = id)
                        } else if (!model.room.value.onCall) {
                            // Android cannot show the mic permission prompt over the lock screen.
                            val locked = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
                            val micAllowed = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            val micOn = (micAllowed || !locked) && ensureMicForAnswer()
                            model.joinCall(micOn = micOn, expectedRoom = id)
                        }
                        joining = true
                    } finally {
                        answering.value = false
                        if (!joining && answerCallRoom.value == null) hideUnderLock()
                    }
                } }
                val overLock by answeredOverLock.collectAsState()
                val answeringNow by answering.collectAsState()
                LaunchedEffect(overLock) {
                    if (!overLock) return@LaunchedEffect
                    // Over the lock screen for the answered call only: once it
                    // ends, or the person goes anywhere but the call, the lock
                    // screen covers KithMoot again. A call that never joins
                    // gives up the lock screen too.
                    val joined = kotlinx.coroutines.withTimeoutOrNull(OVER_LOCK_JOIN_MS) {
                        kotlinx.coroutines.flow.combine(model.stage, model.room) { s, r -> s == Stage.ROOM && r.onCall }.first { it }
                    }
                    if (joined != null) kotlinx.coroutines.flow.combine(model.stage, model.room, androidx.compose.runtime.snapshotFlow { visiting }) { s, r, v ->
                        s != Stage.ROOM || !r.onCall || v
                    }.first { it }
                    hideUnderLock()
                }
                val renew by renewRequested.collectAsState()
                LaunchedEffect(renew) {
                    if (!renew) return@LaunchedEffect
                    renewRequested.value = false
                    model.renewCallCredentials()
                }
                // Coming to the front is a chance the signer is still unlocked.
                LaunchedEffect(Unit) {
                    visible.collect { shown ->
                        if (shown) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            dev.forgesworn.kithmoot.service.CredentialRenewal.renewQuietly(applicationContext)
                        }
                    }
                }
                // A bunker is asked only while KithMoot is on screen, and days before a call would need it.
                LaunchedEffect(model) {
                    visible.collectLatest { shown -> if (shown) model.keepBunkerCallCredentials() }
                }
                val link by incoming.collectAsState()
                LaunchedEffect(link) {
                    val url = link ?: return@LaunchedEffect
                    incoming.value = null
                    if (!WeeklyMeeting.isWeeklyLink(url)) model.forgetParkedRoom()
                    val target = if (visiting) visitor else model
                    target.onJoinUrlChanged(url)
                    target.joinFromUrl(url)
                }
                val signet by signetReturn.collectAsState()
                LaunchedEffect(signet) {
                    val callback = signet ?: return@LaunchedEffect
                    signetReturn.value = null
                    model.completeSignetSignIn(callback)
                }
                LaunchedEffect(model) {
                    model.browser.collect { url ->
                        try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                        catch (e: Exception) { model.cancelSignIn(); model.showNotice("No browser could open the Signet sign-in.") }
                    }
                }
                val onScreen by visible.collectAsState()
                // Update checks run only on screen; installing ends the
                // process, so never while a call is joined or joining.
                val updates = (application as KithMootApplication).updates
                LaunchedEffect(onScreen) { updates.onForeground(onScreen) }
                val callActive = answeringNow || callStage == Stage.ROOM && (callRoom.onCall || callRoom.callJoinPending || callRoom.callChanging)
                LaunchedEffect(callActive) { updates.setCallActive(callActive) }
                // Everything else an update would lose when it replaces the app: see update/UpdateIdle.kt.
                val ringingCall by dev.forgesworn.kithmoot.notifications.IncomingCallRinger.active.collectAsState()
                val boardSaveWaiting by model.boardSave.collectAsState()
                val boardOpen by model.roomBoard.collectAsState()
                val exportKept by model.recordingExport.collectAsState()
                val exportBusy by model.recordingExportBusy.collectAsState()
                val appActivity = dev.forgesworn.kithmoot.update.Activity(
                    call = callActive,
                    ringing = ringingCall != null,
                    board = boardSaveWaiting != null || boardOpen != null,
                    recording = callRoom.nativeRecording || callRoom.nativeRecordingBusy || callRoom.nativeRecordingPreparing ||
                        exportBusy || exportKept != null,
                    signIn = spryAccountState.signingIn || spryAccountState.busy,
                )
                LaunchedEffect(appActivity) { updates.idle.report(appActivity.javaClass, appActivity.busy()) }
                // Ring when KithMoot is closed is on by default (see
                // `service/BackgroundRingSettings.kt`), so most installs
                // reach the service through here rather than the Settings
                // switch or a reboot: reconciled each time the app comes to
                // the front, not once per start, so notifications allowed in
                // Android's settings meanwhile start it on the way back.
                // Watch saves too: on a fresh install the first foreground
                // check can run before there is a room to listen to.
                LaunchedEffect(onScreen) {
                    if (!onScreen) return@LaunchedEffect
                    val delivery = dev.forgesworn.kithmoot.service.BackgroundDeliverySettings(this@MainActivity)
                    // A run that ended without the service saying so (force-stop, crash)
                    // is shown as such until the restarted service reports again.
                    if (delivery.wasRunning() && !dev.forgesworn.kithmoot.service.BackgroundCallListenerService.alive) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            delivery.report(dev.forgesworn.kithmoot.service.DeliveryState.STOPPED, running = false)
                        }
                    }
                    val savedRooms = (application as KithMootApplication).savedRooms
                    var firstCheck = true
                    savedRooms.revision.collect {
                        // Once running, the service keeps its own watches current.
                        if (firstCheck || !dev.forgesworn.kithmoot.service.BackgroundCallListenerService.alive) {
                            dev.forgesworn.kithmoot.service.startBackgroundServiceIfWanted(this@MainActivity)
                        }
                        firstCheck = false
                    }
                }
                val inPip by pictureInPicture.collectAsState()
                // Still locked: the call alone, never the rest of the room.
                val keyguard = getSystemService(android.app.KeyguardManager::class.java)
                var locked by remember { mutableStateOf(keyguard.isKeyguardLocked) }
                LaunchedEffect(overLock) {
                    while (overLock) {
                        locked = keyguard.isKeyguardLocked
                        kotlinx.coroutines.delay(500)
                    }
                    locked = false
                }
                val visitedRoomId = if (visiting) visitor.room.collectAsState().value.roomId else null
                val waitingKnocks by dev.forgesworn.kithmoot.node.NodeKnocks.all.collectAsState()
                // The room on screen lists its own knocks; every other room's wait over it.
                val shownRoom = if (visiting) visitedRoomId.takeIf { visitorStage == Stage.ROOM } else callRoom.roomId.takeIf { callStage == Stage.ROOM }
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                if (visiting) {
                    KithMootApp(
                        visitor,
                        accountModel = model,
                        dock = if (callStage == Stage.ROOM) ({
                            dev.forgesworn.kithmoot.ui.room.CallDock(callRoom.copy(projectBrand =
                                dev.forgesworn.kithmoot.ui.room.currentRoomProjectBrand(callRoom, callAccount)),
                                onToggleMic = model::toggleMicrophone, onBack = backToCall, onLeave = model::leave,
                                onStopRecording = model::stopNativeRecording, onToggleRecordingPause = model::toggleNativeRecordingPause,
                                videos = callVideos, eglBase = model.eglBase, onSetVolume = model::setCallVolume,
                                audioActivity = model.audioActivity, microphoneGate = model.microphoneGate,
                                onStopSharing = model::stopScreenShare, onAnswerBroadcast = model::answerBroadcast)
                        }) else null,
                        callRoomId = callRoom.roomId.takeIf { callStage == Stage.ROOM },
                        onBackToCall = backToCall,
                        onOpenRecordingChat = { notificationRoom.value = it },
                    )
                } else KithMootApp(model, inPip, if (packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) ({
                    val opened = runCatching { enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational(16, 9)).build()) }.getOrDefault(false)
                    if (!opened) model.showNotice("Picture-in-picture could not open. You can still zoom in fullscreen.")
                }) else null, onOpenRecordingChat = { notificationRoom.value = it }, onRoomsKeepingCall = {
                    visitor.borrowAccount(model)
                    visitor.callRoomId = callRoom.roomId
                    visitor.refreshSavedRooms()
                    visiting = true
                }, onWorkspaceOriginKeepingCall = { target ->
                    visitor.borrowAccount(model)
                    visitor.callRoomId = callRoom.roomId
                    visitor.refreshSavedRooms()
                    visitor.openWorkspaceOrigin(target)
                    visiting = true
                }, onWorkspaceProjectsKeepingCall = {
                    visitor.borrowAccount(model)
                    visitor.callRoomId = callRoom.roomId
                    visitor.refreshSavedRooms()
                    visitor.requestWorkspaceProjects()
                    visiting = true
                // Answered calls retain permission to appear over keyguard
                // until leaving the call. That permission must not suppress
                // Save after unlocking. Read keyguard synchronously as well
                // as polling, so re-locking cannot expose a private prompt
                // before the next poll.
                }, lockedCallOnly = overLock && (locked || keyguard.isKeyguardLocked), callAnswering = answeringNow, onUnlock = {
                    getSystemService(android.app.KeyguardManager::class.java).requestDismissKeyguard(this@MainActivity, null)
                })
                // Never over a locked phone's call, a picture-in-picture window or an answer still opening.
                if (!inPip && !answeringNow && !(overLock && (locked || keyguard.isKeyguardLocked))) {
                    val away = waitingKnocks.filter { it.room != shownRoom }
                    val names = callAccount.savedRooms.associate { it.id to it.name }
                    dev.forgesworn.kithmoot.ui.AwayKnocks(away,
                        roomName = { id -> dev.forgesworn.kithmoot.ui.start.roomLabel(names[id], id) },
                        onLetIn = { knock ->
                            val now = System.currentTimeMillis() / 1000
                            val recheck = model.recheckAwayKnock(knock, now)
                            if (!recheck.ok) {
                                model.showNotice(recheck.message ?: "This join request is no longer available.")
                            } else if (knock.opensRoom) {
                                if (dev.forgesworn.kithmoot.node.NodeKnocks.approve(knock, now)) notificationRoom.value = knock.room
                                else model.showNotice("This request has expired.")
                            } else {
                                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { dev.forgesworn.kithmoot.node.NodeKnocks.admit(knock, now) } }
                            }
                        },
                        onDecline = { knock -> lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { dev.forgesworn.kithmoot.node.NodeKnocks.decline(knock) } } },
                        onOpen = { id -> notificationRoom.value = id },
                        contextFor = { knock -> model.preDecisionContextForNodeKnock(knock.room, knock.request) },
                        onMarkChecked = { pk, name -> model.rememberLocalIdentityCheck(pk, name) },
                        onForgetCheck = { pk -> model.forgetLocalIdentityCheck(pk) },
                        modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.TopCenter)
                            .statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp))
                    // The countdown to an automatic install, over whichever screen this is (rooms too): idle means
                    // no call and no unfinished work, wherever the person is. Below the knocks' strip when they show.
                    dev.forgesworn.kithmoot.update.UpdateCountdownOverlay(updates,
                        modifier = (if (away.isEmpty()) androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.TopCenter).statusBarsPadding()
                            else androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter).navigationBarsPadding())
                            .padding(horizontal = 12.dp, vertical = 8.dp))
                }
                }
              }
            }
        }
    }

    /**
     * Answer on the lock screen goes straight to the call, the way a phone
     * call does, rather than joining unseen behind the lock screen until the
     * person unlocks. Only for that call: see the `overLock` effect.
     */
    /** Answer, from the notification or the full-screen call: stop ringing, never ring for this call again, show over the lock screen. */
    private fun answered(intent: Intent) {
        val roomId = intent.getStringExtra(dev.forgesworn.kithmoot.notifications.IncomingCallRinger.EXTRA_ROOM_ID).orEmpty()
        val callId = intent.getStringExtra(dev.forgesworn.kithmoot.notifications.IncomingCallRinger.EXTRA_CALL_ID).orEmpty()
        dev.forgesworn.kithmoot.notifications.HandledCalls.add(roomId, callId)
        // Before the stop: a ringing Telecom call becomes the answered one rather than a missed one.
        if (roomId.isNotEmpty()) dev.forgesworn.kithmoot.telecom.CallTelecom.answeredInApp(roomId)
        if (roomId.isNotEmpty()) dev.forgesworn.kithmoot.notifications.IncomingCallRinger.stop(this, roomId)
        // The same Answer joins from the notice for this person's own call on another device.
        if (roomId.isNotEmpty()) dev.forgesworn.kithmoot.notifications.OwnCallElsewhereNotice.cancel(this, roomId)
        showOverLock()
    }

    private fun showOverLock() {
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        answeredOverLock.value = true
    }

    private fun hideUnderLock() {
        setShowWhenLocked(false)
        setTurnScreenOn(false)
        answeredOverLock.value = false
    }

    /** Any touch or key press: an update's countdown starts again, so it never finishes under a hand. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        (application as KithMootApplication).updates.onUserTouch()
    }

    override fun onStart() {
        super.onStart()
        visible.value = true
        dev.forgesworn.kithmoot.service.BackgroundCallListenerService.invitationVisibility(true)
        dev.forgesworn.kithmoot.node.NodeKnocks.appVisible = true
        roomModel.setAppVisible(true)
    }

    override fun onStop() {
        visible.value = false
        dev.forgesworn.kithmoot.service.BackgroundCallListenerService.invitationVisibility(false)
        dev.forgesworn.kithmoot.node.NodeKnocks.appVisible = false
        // Compose can stop processing state as the activity becomes hidden.
        // Revoke recording/camera inputs directly at the lifecycle boundary.
        roomModel.setAppVisible(false)
        super.onStop()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pictureInPicture.value = isInPictureInPictureMode
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (dev.forgesworn.kithmoot.relay.OrbotTrace.snapshotRequested(intent)) {
            dev.forgesworn.kithmoot.relay.OrbotTrace.beginSnapshot(intent)
            roomModel.recordTorTraceState(selected = !traceVisiting)
            if (visitorModel.isInitialized()) visitorModel.value.recordTorTraceState(selected = traceVisiting)
            dev.forgesworn.kithmoot.relay.OrbotTrace.export(applicationContext, intent)
            return
        }
        setIntent(intent)
        if (routePrivateInvitation(intent)) return
        if (intent.action == dev.forgesworn.kithmoot.notifications.ChatNotifications.OPEN) {
            notificationRoom.value = intent.getStringExtra(dev.forgesworn.kithmoot.notifications.ChatNotifications.ROOM); return
        }
        if (intent.action == dev.forgesworn.kithmoot.service.CredentialRenewal.ACTION_RENEW) { renewRequested.value = true; return }
        if (intent.action == dev.forgesworn.kithmoot.notifications.IncomingCallActionReceiver.ACTION_ANSWER) {
            answered(intent)
            answerCallRoom.value = intent.callAnswer(); return
        }
        signetFrom(intent)?.let { signetReturn.value = it; return }
        linkFrom(intent)?.let { incoming.value = it }
    }

    private fun routePrivateInvitation(intent: Intent): Boolean {
        val alerts = dev.forgesworn.kithmoot.notifications.PrivateInvitationAlerts
        if (intent.action != alerts.OPEN) return false
        notificationInvitation.value = alerts.requestFrom(intent)
        return true
    }

    /** `kithmoot://signet?…`: Signet sending the browser back here with a sign-in. */
    private fun signetFrom(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val raw = intent.dataString ?: return null
        return raw.takeIf { SignetSignIn.parse(it) != null }
    }

    /**
     * The link off an incoming VIEW intent.
     *
     * `dataString` is used rather than rebuilding from the `Uri`, because the
     * payload lives entirely in the fragment and a round trip through `Uri`
     * parts is a good way to lose it. A URL with no fragment carries no room and
     * is ignored.
     */
    private fun linkFrom(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val raw = intent.dataString ?: return null
        return raw.takeIf { it.contains('#') }
    }
}

/** How long Answer waits for the call to join before giving the lock screen back. */
private const val OVER_LOCK_JOIN_MS = 30_000L
