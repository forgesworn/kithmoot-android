package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.media.SIGNED_MEDIA_RECEIVED
import dev.forgesworn.kithmoot.media.SIGNED_MEDIA_WAITING
import dev.forgesworn.kithmoot.media.SpeechPause

import android.content.Context
import android.webkit.WebView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ViewKanban
import androidx.compose.material3.Badge
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.forgesworn.kithmoot.epoch.NativeHostingState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.QrCode2
import dev.forgesworn.kithmoot.session.conferenceEndedMessage
import dev.forgesworn.kithmoot.session.conferenceEndsLine
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Checkbox
import androidx.compose.material.icons.filled.CallEnd
import dev.forgesworn.kithmoot.media.effects.SeaScene
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.ui.CallJoinAudio
import dev.forgesworn.kithmoot.ui.RoomState
import dev.forgesworn.kithmoot.ui.settings.SettingsSwitchRow
import org.webrtc.EglBase
import org.webrtc.VideoTrack
import kotlin.math.roundToInt
import dev.forgesworn.kithmoot.ui.settings.CallPrivacy
import dev.forgesworn.kithmoot.ui.settings.PrivacyScoreButton
import dev.forgesworn.kithmoot.ui.settings.privacyLevel
import dev.forgesworn.kithmoot.ui.settings.roomPrivacyJourney

@Composable
private fun BoardChatDivider(heightPercent: Int, onResize: (Dp) -> Boolean, onResizeFinished: () -> Unit) {
    val density = LocalDensity.current
    val focus = remember { MutableInteractionSource() }
    val focused by focus.collectIsFocusedAsState()
    val drag = rememberDraggableState { delta ->
        onResize(with(density) { (-delta).toDp() })
    }
    fun step(amount: Dp): Boolean = onResize(amount).also { changed ->
        if (changed) onResizeFinished()
    }
    Box(
        Modifier.fillMaxWidth().height(28.dp)
            .semantics {
                contentDescription = "Resize chat"
                stateDescription = "Chat height $heightPercent percent"
                customActions = listOf(
                    CustomAccessibilityAction("Increase chat height") { step(32.dp) },
                    CustomAccessibilityAction("Decrease chat height") { step((-32).dp) },
                )
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionUp -> step(32.dp)
                    Key.DirectionDown -> step((-32).dp)
                    else -> return@onKeyEvent false
                }
                true
            }
            .focusable(interactionSource = focus)
            .draggable(drag, Orientation.Vertical, onDragStopped = { onResizeFinished() }),
        contentAlignment = Alignment.Center,
    ) {
        HorizontalDivider()
        Box(Modifier.size(32.dp, 4.dp).background(
            if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            RoundedCornerShape(2.dp),
        ))
    }
}

/**
 * Conversation is the default room surface. Opening the call view reveals
 * media controls without changing capture or agent-listening permissions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomScreen(
    state: RoomState,
    videos: Map<String, VideoTrack>,
    eglBase: EglBase?,
    onToggleMic: () -> Unit,
    onToggleAgentsMayHear: () -> Unit,
    onToggleCamera: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleScreenShare: () -> Unit,
    onAddDevice: () -> Unit,
    onRotateInvitation: () -> Unit,
    onLeave: () -> Unit,
    /** The Leave dialog's confirmation: as [onLeave], and it may queue a request to stop sharing a Spry relay here. Back never does. */
    onLeaveRoom: () -> Unit = onLeave,
    /** Offers, in the Leave dialog, to delete the files this phone sent here. */
    sentFiles: dev.forgesworn.kithmoot.ui.SentFileActions? = null,
    /** The header's back arrow. Leaves, unless a call should be kept. */
    onBack: () -> Unit = onLeave,
    /** The back arrow; off where the list is already beside the room (a tablet's two panes). */
    showBack: Boolean = true,
    modifier: Modifier = Modifier,
    onExpandScreen: (SharedScreen) -> Unit = {},
    /** Choose what is drawn behind this device's camera, or nothing. Defaulted
     *  so the positional call sites in the instrumented tests keep working. */
    onChooseBackground: (SeaScene?, Boolean) -> Unit = { _, _ -> },
    onOpenCards: () -> Unit = {},
    /** The account-wide Boards page; null where there is no account or the room is Tor-only. */
    onOpenBoards: (() -> Unit)? = null,
    onSetVolume: (String, Float) -> Unit = { _, _ -> },
    onReadCallConnections: suspend () -> dev.forgesworn.kithmoot.media.CallConnectionsSnapshot = { dev.forgesworn.kithmoot.media.CallConnectionsSnapshot() },
    work: @Composable () -> Unit = {},
    chat: @Composable () -> Unit,
    onStartPrivateConversation: (String) -> Unit = {},
    onRefreshCadence: () -> Unit = {},
    onCompareRoomHistory: () -> Unit = {},
    onFetchRoomHistory: () -> Unit = {},
    onOfferRoomHistory: () -> Unit = {},
    onStartCadence: () -> Unit = {},
    onStopCadence: () -> Unit = {},
    onRenewCadence: () -> Unit = {},
    onRetryRoomUpdate: () -> Unit = {},
    onDismissEpochTrouble: () -> Unit = {},
    onAnswerLetIn: (String, Boolean) -> Unit = { _, _ -> },
    /** An admin's answer to a keeper's knock card: its id, and Let in or Not now. */
    onAnswerKnock: (String, Boolean) -> Unit = { _, _ -> },
    /** An admin turned a keeper room's "Ask before letting people in". */
    onAskFirst: (Boolean) -> Unit = {},
    onAnswerInvitationAdmission: (String, Boolean) -> Unit = { _, _ -> },
    onDismissInvitationAdmission: (String) -> Unit = {},
    /** Rename the room for everybody in it. */
    onRenameRoom: (String) -> Unit = {},
    onEditRoomLogo: () -> RoomLogoEditScope? = { null },
    accountMenu: (@Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit)? = null,
    onSearch: () -> Unit = {},
    onProfilesEnabled: (Boolean) -> Unit = {},
    onMirrorSelf: (Boolean) -> Unit = {},
    onLoudspeaker: (Boolean) -> Unit = {},
    /** Moves the person's microphone and sound here, together or (a deliberate second choice) one alone. */
    onUseHere: (CallRoleChoice) -> Unit = {},
    onShowCameraAnyway: () -> Unit = {},
    onOffPageCameras: (Set<String>) -> Unit = {},
    onCallDiagnostics: (() -> Unit)? = null,
    onLeaveCall: () -> Unit = {},
    onJoinCall: () -> Unit = {},
    /** The activity is in system picture-in-picture: only the call's picture. */
    inPictureInPicture: Boolean = false,
    /** Opens system picture-in-picture, where the device has it. */
    onPopOut: (() -> Unit)? = null,
    /** A call answered on a phone that is still locked: the call view alone,
     *  with no header, tabs, chat or other rooms until it is unlocked. */
    lockedCallOnly: Boolean = false,
    /** Asks Android to unlock, from anything the locked call view leaves out. */
    onUnlock: () -> Unit = {},
    /** Raise or lower this person's hand in meeting mode. */
    onRaiseHand: (Boolean) -> Unit = {},
    /** The answer to "This call is being recorded": join, or not now. */
    onAnswerRecordingConsent: (Boolean) -> Unit = {},
    /** The answer to "Use NAME's relay?": use that member's relay, or not now. */
    onAnswerMemberRelay: (Boolean) -> Unit = {},
    onStartAudioRecording: () -> Unit = {},
    onStartVideoRecording: (dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout,
        dev.forgesworn.kithmoot.media.recording.RecordingEndpointKey?) -> Unit = { _, _ -> },
    onStopRecording: () -> Unit = {},
    onToggleRecordingPause: () -> Unit = {},
    onRetryRecordingStop: () -> Unit = {},
    /** The host turns meeting mode on or off. */
    onSetMeetingMode: (Boolean, Boolean) -> Unit = { _, _ -> },
    onAnswerBroadcast: (String, Boolean) -> Unit = { _, _ -> },
    broadcastOutput: BroadcastOutputActions = BroadcastOutputActions(),
    /** The host puts somebody on the meeting's stage, or takes them off it. */
    onSetSpeaker: (String, Boolean) -> Unit = { _, _ -> },
    onEditRoomMix: (dev.forgesworn.kithmoot.protocol.CallStudioMixScope, String, dev.forgesworn.kithmoot.protocol.CallStudioControl, Int) -> Unit = { _, _, _, _ -> },
    onSelectSharingParticipant: (String, Boolean) -> Unit = { _, _ -> },
    onStartRoomSharing: () -> Unit = {},
    onStopRoomSharing: () -> Unit = {},
    workspaceTarget: dev.forgesworn.kithmoot.session.WorkspaceOrigin? = null,
    onChangeNativeRoomKey: ((NativeHostingState) -> Unit)? = null,
    onRemoveNativeRoomMember: ((NativeHostingState, String) -> Unit)? = null,
    onAnswerNodeAdmission: (String, Boolean) -> Unit = { _, _ -> },
    onRemoveNodeMember: (String) -> Unit = {},
    onCloseNodeRoom: () -> Unit = {},
    onCloseInvitationRoom: ((String, String) -> Unit)? = null,
    onReadVeilRoster: suspend (String) -> String? = { null },
    onOpenVeilPolls: (() -> Unit)? = null,
    onOpenIntroductions: (() -> Unit)? = null,
    onOpenModeratorEndorsements: (() -> Unit)? = null,
    onRefreshAgentOffers: (suspend (String) -> Unit)? = null,
    onRequestAgent: (suspend (String, dev.forgesworn.kithmoot.session.RoomAgentOffer) -> Unit)? = null,
    introductionHints: Map<String, Boolean> = emptyMap(),
    onMoveRoomToNode: () -> Unit = {},
    onRetireNativeInvitation: ((NativeHostingState) -> Unit)? = null,
    onEndNativeRoom: ((NativeHostingState) -> Unit)? = null,
    onResendNativeRetirement: ((NativeHostingState, String) -> Unit)? = null,
    onRecoverNativePending: ((NativeHostingState) -> Unit)? = null,
    onCanShareInvitation: (NativeHostingState?) -> Boolean = { it == null },
    onScheduleWeeklyMeeting: (() -> Unit)? = null,
    onReplaceNativeInvitation: ((NativeHostingState) -> Unit)? = null,
    onChooseFacePrivacy: (dev.forgesworn.kithmoot.media.effects.FacePrivacyMode) -> Unit = {},
    /** Whether this room is pinned in Chats; null when it is not saved on this phone, so cannot be. */
    pinned: Boolean? = null,
    onPin: (Boolean) -> Unit = {},
    /** Add to project…; null where the room cannot be added to one. */
    onAddToProject: (() -> Unit)? = null,
    /** ⋮ › Notifications; null where it cannot be offered. */
    notify: RoomNotifyActions? = null,
    /** Room info › Privacy and connection: where files sent here go (kithmoot #527); null says nothing. */
    filesLine: String? = null,
    bothyFiles: (@Composable () -> Unit)? = null,
    /** Room info › Privacy and connection › Share my call relay here, shown where [RoomState.spryShare] is set. */
    onSpryShare: (Boolean) -> Unit = {},
    /** Invite › Make a link from this phone, for a member that cannot answer for the room's link. */
    onMintOwnInvitation: () -> Unit = {},
    audioActivity: kotlinx.coroutines.flow.StateFlow<dev.forgesworn.kithmoot.media.CallAudioActivity>? = null,
    microphoneGate: dev.forgesworn.kithmoot.media.MicrophoneGateSettings? = null,
    privateMicTestAvailable: Boolean = !state.callJoinPending && !state.callChanging,
    onRecoverExposedLink: () -> Unit = {},
    onRenewRoomAccess: () -> Unit = {},
    /** The room's own board, shown in place of the chat from the ⋮ menu, or null where the room has none here.
     *  Given the way back to the chat and the room's invitation. */
    roomBoard: (@Composable (onBack: () -> Unit, onInvite: () -> Unit) -> Unit)? = null,
    onOpenBoardWindow: (() -> Boolean)? = null,
    shareRedactionShowing: Boolean? = null,
    onEditShareRedaction: (() -> Unit)? = null,
    callPrivacy: CallPrivacy = CallPrivacy(),
    privateFileRoute: Boolean = false,
    sendDeliveryReceipts: Boolean = true,
    onSendDeliveryReceipts: ((Boolean) -> Unit)? = null,
    onJoinWithoutAudio: (() -> Unit)? = null,
    /** Opens a page of the app's Settings with the room left running, for the privacy dial's fixes. */
    onOpenSettings: ((dev.forgesworn.kithmoot.ui.settings.SettingsPage) -> Unit)? = null,
    onContextForInvitationAdmission: ((dev.forgesworn.kithmoot.session.PendingInvitationAdmission) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    onContextForNodeKnock: ((dev.forgesworn.kithmoot.protocol.NodeJoinRequest) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    onContextForKeeperKnock: ((dev.forgesworn.kithmoot.protocol.KeeperKnock) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    onContextForLetIn: ((dev.forgesworn.kithmoot.ui.LetInAsk) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    onMarkIdentityChecked: ((pubkey: String, name: String) -> Unit)? = null,
    onForgetIdentityCheck: ((pubkey: String) -> Unit)? = null,
) {
    RoomScreenContent(state, callPrivacy, privateFileRoute, sendDeliveryReceipts, videos, eglBase, audioActivity, microphoneGate, privateMicTestAvailable, modifier, RoomScreenActions(
        onToggleMic = onToggleMic,
        onToggleAgentsMayHear = onToggleAgentsMayHear,
        onToggleCamera = onToggleCamera,
        onSwitchCamera = onSwitchCamera,
        onToggleScreenShare = onToggleScreenShare,
        onAddDevice = onAddDevice,
        onRenewRoomAccess = onRenewRoomAccess,
        onRotateInvitation = onRotateInvitation,
        onRecoverExposedLink = onRecoverExposedLink,
        onMintOwnInvitation = onMintOwnInvitation,
        onSendDeliveryReceipts = onSendDeliveryReceipts,
        onLeave = onLeave,
        onLeaveRoom = onLeaveRoom,
        sentFiles = sentFiles,
        onBack = onBack,
        showBack = showBack,
        onExpandScreen = onExpandScreen,
        onChooseBackground = onChooseBackground,
        onOpenCards = onOpenCards,
        onOpenBoards = onOpenBoards,
        onSetVolume = onSetVolume,
        onReadCallConnections = onReadCallConnections,
        work = work,
        chat = chat,
        onStartPrivateConversation = onStartPrivateConversation,
        onRefreshCadence = onRefreshCadence,
        onCompareRoomHistory = onCompareRoomHistory,
        onFetchRoomHistory = onFetchRoomHistory,
        onOfferRoomHistory = onOfferRoomHistory,
        onStartCadence = onStartCadence,
        onStopCadence = onStopCadence,
        onRenewCadence = onRenewCadence,
        onRetryRoomUpdate = onRetryRoomUpdate,
        onDismissEpochTrouble = onDismissEpochTrouble,
        onAnswerLetIn = onAnswerLetIn,
        onAnswerKnock = onAnswerKnock,
        onAskFirst = onAskFirst,
        onAnswerInvitationAdmission = onAnswerInvitationAdmission,
        onDismissInvitationAdmission = onDismissInvitationAdmission,
        onRenameRoom = onRenameRoom,
        onEditRoomLogo = onEditRoomLogo,
        accountMenu = accountMenu,
        onSearch = onSearch,
        onProfilesEnabled = onProfilesEnabled,
        onMirrorSelf = onMirrorSelf,
        onLoudspeaker = onLoudspeaker,
        onUseHere = onUseHere,
        onShowCameraAnyway = onShowCameraAnyway,
        onOffPageCameras = onOffPageCameras,
        onCallDiagnostics = onCallDiagnostics,
        onOpenSettings = onOpenSettings,
        onLeaveCall = onLeaveCall,
        onJoinCall = onJoinCall,
        onJoinWithoutAudio = onJoinWithoutAudio,
        inPictureInPicture = inPictureInPicture,
        onPopOut = onPopOut,
        lockedCallOnly = lockedCallOnly,
        onUnlock = onUnlock,
        onRaiseHand = onRaiseHand,
        onAnswerRecordingConsent = onAnswerRecordingConsent,
        onAnswerMemberRelay = onAnswerMemberRelay,
        onStartAudioRecording = onStartAudioRecording,
        onStartVideoRecording = onStartVideoRecording,
        onStopRecording = onStopRecording,
        onToggleRecordingPause = onToggleRecordingPause,
        onRetryRecordingStop = onRetryRecordingStop,
        onSetMeetingMode = onSetMeetingMode,
        onAnswerBroadcast = onAnswerBroadcast,
        broadcastOutput = broadcastOutput,
        onSetSpeaker = onSetSpeaker,
        onEditRoomMix = onEditRoomMix,
        onSelectSharingParticipant = onSelectSharingParticipant,
        onStartRoomSharing = onStartRoomSharing,
        onStopRoomSharing = onStopRoomSharing,
        workspaceTarget = workspaceTarget,
        onChangeNativeRoomKey = onChangeNativeRoomKey,
        onRemoveNativeRoomMember = onRemoveNativeRoomMember,
        onAnswerNodeAdmission = onAnswerNodeAdmission,
        onRemoveNodeMember = onRemoveNodeMember,
        onCloseNodeRoom = onCloseNodeRoom,
        onCloseInvitationRoom = onCloseInvitationRoom,
        onReadVeilRoster = onReadVeilRoster,
        onOpenVeilPolls = onOpenVeilPolls,
        onOpenIntroductions = onOpenIntroductions,
        onOpenModeratorEndorsements = onOpenModeratorEndorsements,
        onRefreshAgentOffers = onRefreshAgentOffers,
        onRequestAgent = onRequestAgent,
        introductionHints = introductionHints,
        onMoveRoomToNode = onMoveRoomToNode,
        onRetireNativeInvitation = onRetireNativeInvitation,
        onEndNativeRoom = onEndNativeRoom,
        onResendNativeRetirement = onResendNativeRetirement,
        onRecoverNativePending = onRecoverNativePending,
        onCanShareInvitation = onCanShareInvitation,
        onScheduleWeeklyMeeting = onScheduleWeeklyMeeting,
        onReplaceNativeInvitation = onReplaceNativeInvitation,
        onChooseFacePrivacy = onChooseFacePrivacy,
        pinned = pinned,
        onPin = onPin,
        onAddToProject = onAddToProject,
        notify = notify,
        filesLine = filesLine,
        bothyFiles = bothyFiles,
        onSpryShare = onSpryShare,
        roomBoard = roomBoard,
        onOpenBoardWindow = onOpenBoardWindow,
        shareRedactionShowing = shareRedactionShowing,
        onEditShareRedaction = onEditShareRedaction,
        onContextForInvitationAdmission = onContextForInvitationAdmission,
        onContextForNodeKnock = onContextForNodeKnock,
        onContextForKeeperKnock = onContextForKeeperKnock,
        onContextForLetIn = onContextForLetIn,
        onMarkIdentityChecked = onMarkIdentityChecked,
        onForgetIdentityCheck = onForgetIdentityCheck,
    ))
}

private class RoomScreenActions(
    val onToggleMic: () -> Unit,
    val onToggleAgentsMayHear: () -> Unit,
    val onToggleCamera: () -> Unit,
    val onSwitchCamera: () -> Unit,
    val onToggleScreenShare: () -> Unit,
    val onAddDevice: () -> Unit,
    val onRenewRoomAccess: () -> Unit,
    val onRotateInvitation: () -> Unit,
    val onRecoverExposedLink: () -> Unit,
    val onLeave: () -> Unit,
    val onLeaveRoom: () -> Unit,
    val sentFiles: dev.forgesworn.kithmoot.ui.SentFileActions?,
    val onBack: () -> Unit,
    val showBack: Boolean,
    val onExpandScreen: (SharedScreen) -> Unit,
    val onChooseBackground: (SeaScene?, Boolean) -> Unit,
    val onOpenCards: () -> Unit,
    val onOpenBoards: (() -> Unit)?,
    val onSetVolume: (String, Float) -> Unit,
    val onReadCallConnections: suspend () -> dev.forgesworn.kithmoot.media.CallConnectionsSnapshot = { dev.forgesworn.kithmoot.media.CallConnectionsSnapshot() },
    val work: @Composable () -> Unit,
    val chat: @Composable () -> Unit,
    val onStartPrivateConversation: (String) -> Unit,
    val onRefreshCadence: () -> Unit,
    val onCompareRoomHistory: () -> Unit,
    val onFetchRoomHistory: () -> Unit,
    val onOfferRoomHistory: () -> Unit,
    val onStartCadence: () -> Unit,
    val onStopCadence: () -> Unit,
    val onRenewCadence: () -> Unit,
    val onRetryRoomUpdate: () -> Unit,
    val onDismissEpochTrouble: () -> Unit,
    val onAnswerLetIn: (String, Boolean) -> Unit,
    val onAnswerKnock: (String, Boolean) -> Unit,
    val onAskFirst: (Boolean) -> Unit,
    val onAnswerInvitationAdmission: (String, Boolean) -> Unit,
    val onDismissInvitationAdmission: (String) -> Unit,
    val onRenameRoom: (String) -> Unit,
    val onEditRoomLogo: () -> RoomLogoEditScope?,
    val accountMenu: (@Composable (Boolean, () -> Unit) -> Unit)?,
    val onSearch: () -> Unit,
    val onProfilesEnabled: (Boolean) -> Unit,
    val onMirrorSelf: (Boolean) -> Unit,
    val onLoudspeaker: (Boolean) -> Unit,
    val onUseHere: (CallRoleChoice) -> Unit,
    val onShowCameraAnyway: () -> Unit,
    val onOffPageCameras: (Set<String>) -> Unit,
    val onCallDiagnostics: (() -> Unit)?,
    val onOpenSettings: ((dev.forgesworn.kithmoot.ui.settings.SettingsPage) -> Unit)?,
    val onLeaveCall: () -> Unit,
    val onJoinCall: () -> Unit,
    val onJoinWithoutAudio: (() -> Unit)?,
    val inPictureInPicture: Boolean,
    val onPopOut: (() -> Unit)?,
    val lockedCallOnly: Boolean,
    val onUnlock: () -> Unit,
    val onRaiseHand: (Boolean) -> Unit,
    val onAnswerRecordingConsent: (Boolean) -> Unit,
    val onStartAudioRecording: () -> Unit,
    val onStartVideoRecording: (dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout,
        dev.forgesworn.kithmoot.media.recording.RecordingEndpointKey?) -> Unit,
    val onStopRecording: () -> Unit,
    val onToggleRecordingPause: () -> Unit,
    val onRetryRecordingStop: () -> Unit,
    val onSetMeetingMode: (Boolean, Boolean) -> Unit,
    val onAnswerBroadcast: (String, Boolean) -> Unit,
    val broadcastOutput: BroadcastOutputActions,
    val onSetSpeaker: (String, Boolean) -> Unit,
    val onEditRoomMix: (dev.forgesworn.kithmoot.protocol.CallStudioMixScope, String, dev.forgesworn.kithmoot.protocol.CallStudioControl, Int) -> Unit,
    val onSelectSharingParticipant: (String, Boolean) -> Unit,
    val onStartRoomSharing: () -> Unit,
    val onStopRoomSharing: () -> Unit,
    val workspaceTarget: dev.forgesworn.kithmoot.session.WorkspaceOrigin?,
    val onChangeNativeRoomKey: ((NativeHostingState) -> Unit)?,
    val onRemoveNativeRoomMember: ((NativeHostingState, String) -> Unit)?,
    val onAnswerNodeAdmission: (String, Boolean) -> Unit,
    val onRemoveNodeMember: (String) -> Unit,
    val onCloseNodeRoom: () -> Unit,
    val onCloseInvitationRoom: ((String, String) -> Unit)?,
    val onReadVeilRoster: suspend (String) -> String?,
    val onOpenVeilPolls: (() -> Unit)?,
    val onOpenIntroductions: (() -> Unit)?,
    val onOpenModeratorEndorsements: (() -> Unit)?,
    val onRefreshAgentOffers: (suspend (String) -> Unit)?,
    val onRequestAgent: (suspend (String, dev.forgesworn.kithmoot.session.RoomAgentOffer) -> Unit)?,
    val introductionHints: Map<String, Boolean>,
    val onMoveRoomToNode: () -> Unit,
    val onRetireNativeInvitation: ((NativeHostingState) -> Unit)?,
    val onEndNativeRoom: ((NativeHostingState) -> Unit)?,
    val onResendNativeRetirement: ((NativeHostingState, String) -> Unit)?,
    val onRecoverNativePending: ((NativeHostingState) -> Unit)?,
    val onCanShareInvitation: (NativeHostingState?) -> Boolean,
    val onScheduleWeeklyMeeting: (() -> Unit)?,
    val onReplaceNativeInvitation: ((NativeHostingState) -> Unit)?,
    val onChooseFacePrivacy: (dev.forgesworn.kithmoot.media.effects.FacePrivacyMode) -> Unit,
    val pinned: Boolean?,
    val onPin: (Boolean) -> Unit,
    val onAddToProject: (() -> Unit)?,
    val notify: RoomNotifyActions?,
    val filesLine: String? = null,
    val bothyFiles: (@Composable () -> Unit)? = null,
    val onMintOwnInvitation: () -> Unit = {},
    val onSendDeliveryReceipts: ((Boolean) -> Unit)? = null,
    val onSpryShare: (Boolean) -> Unit = {},
    val onAnswerMemberRelay: (Boolean) -> Unit = {},
    val roomBoard: (@Composable (onBack: () -> Unit, onInvite: () -> Unit) -> Unit)? = null,
    val onOpenBoardWindow: (() -> Boolean)? = null,
    val shareRedactionShowing: Boolean?,
    val onEditShareRedaction: (() -> Unit)?,
    val onContextForInvitationAdmission: ((dev.forgesworn.kithmoot.session.PendingInvitationAdmission) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    val onContextForNodeKnock: ((dev.forgesworn.kithmoot.protocol.NodeJoinRequest) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    val onContextForKeeperKnock: ((dev.forgesworn.kithmoot.protocol.KeeperKnock) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    val onContextForLetIn: ((dev.forgesworn.kithmoot.ui.LetInAsk) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    val onMarkIdentityChecked: ((pubkey: String, name: String) -> Unit)? = null,
    val onForgetIdentityCheck: ((pubkey: String) -> Unit)? = null,
)

/** True while the room screen shows its empty-room block over the chat, so
 *  the chat leaves out its own "Nothing said yet." (design-calm-shell 5.2). */
internal val LocalEmptyRoomShown = androidx.compose.runtime.staticCompositionLocalOf { false }
internal val LocalBoardChatShown = androidx.compose.runtime.staticCompositionLocalOf { false }

/** The room's avatar and name, which open Room info: tests find it by this. */
const val ROOM_TITLE_TAG = "roomTitle"


/** Keep the public callback API out of the large Compose-generated method. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RoomScreenContent(
    state: RoomState,
    callPrivacy: CallPrivacy,
    privateFileRoute: Boolean,
    sendDeliveryReceipts: Boolean,
    videos: Map<String, VideoTrack>,
    eglBase: EglBase?,
    audioActivity: kotlinx.coroutines.flow.StateFlow<dev.forgesworn.kithmoot.media.CallAudioActivity>?,
    microphoneGate: dev.forgesworn.kithmoot.media.MicrophoneGateSettings?,
    privateMicTestAvailable: Boolean,
    modifier: Modifier,
    actions: RoomScreenActions,
) {
    val routes = roomPrivacyRoutes(state, callPrivacy, actions.filesLine, privateFileRoute)
    val milestones = roomPrivacyJourney(
        state.asksBeforeLettingIn || state.membersOnly || state.privateConversation,
        state.quiet, sendDeliveryReceipts, routes.relays, routes.files, routes.call, roomPrivacyPowers(state, privateFileRoute),
    )
    if (state.recordingConsent != null) RecordingConsentDialog(actions.onAnswerRecordingConsent, recordingCaptureDescription(state))
    state.memberRelayHost?.let { name -> MemberRelayDialog(name, actions.onAnswerMemberRelay) }
    var confirmRecording by rememberSaveable(state.roomId) { mutableStateOf(false) }
    RecordingStartDialog(
        state = state,
        open = confirmRecording,
        onDismiss = { confirmRecording = false },
        onStartAudioRecording = actions.onStartAudioRecording,
        onStartVideoRecording = actions.onStartVideoRecording,
    )
    var callOpen by rememberSaveable(state.roomId, state.selfParticipant) { mutableStateOf(false) }
    var moreOpen by rememberSaveable(state.roomId, state.selfParticipant) { mutableStateOf(false) }
    var connectionsOpen by rememberSaveable(state.roomId, state.selfParticipant) { mutableStateOf(false) }
    var callLayout by rememberSaveable(state.roomId) { mutableStateOf(CallLayoutChoice.AUTOMATIC) }
    var swapped by rememberSaveable(state.roomId) { mutableStateOf(false) }
    var selfHidden by rememberSaveable(state.roomId) { mutableStateOf(false) }
    var workOpen by rememberSaveable(state.roomId, state.selfParticipant) { mutableStateOf(false) }
    var boardOpen by rememberSaveable(state.roomId, state.selfParticipant) { mutableStateOf(false) }
    val boardLayout = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val boardPreferences = remember(boardLayout) { boardLayout.getSharedPreferences("kithmoot.display", Context.MODE_PRIVATE) }
    var boardChatVisible by remember(boardPreferences) { mutableStateOf(boardPreferences.getBoolean("boardChatVisible", true)) }
    var boardChatFraction by remember(boardPreferences) { mutableFloatStateOf(boardPreferences.getFloat("boardChatFraction", 0.38f)) }
    androidx.compose.runtime.LaunchedEffect(actions.workspaceTarget) {
        if (actions.workspaceTarget != null) { callOpen = false; boardOpen = false; workOpen = actions.workspaceTarget.assignment != null }
    }
    androidx.compose.runtime.LaunchedEffect(state.notificationChatRequest) {
        if (state.notificationChatRequest > 0) { callOpen = false; workOpen = false; boardOpen = false }
    }
    androidx.compose.runtime.LaunchedEffect(state.callViewRequest, actions.lockedCallOnly) {
        if (state.callViewRequest > 0 || actions.lockedCallOnly) { callOpen = true; workOpen = false }
        if (actions.lockedCallOnly) { moreOpen = false; connectionsOpen = false }
    }
    // Read through these, never the raw flags: while locked nothing but the
    // call shows, not even for the frame before the effect above runs.
    // The call shows only while this device is on it or on its way on or off,
    // as on the web: with no Call tab, a call view nobody joined would have no
    // way back to the chat.
    val showCall = (callOpen && (state.onCall || state.callJoinPending || state.mediaStarting || state.callChanging)) || actions.lockedCallOnly
    val showWork = workOpen && !actions.lockedCallOnly
    val boardAvailable = actions.roomBoard != null && !actions.lockedCallOnly
    val showBoard = boardOpen && boardAvailable && !showCall && !showWork
    androidx.compose.runtime.LaunchedEffect(boardAvailable, workOpen, callOpen) {
        if (!boardAvailable || workOpen || callOpen) boardOpen = false
    }
    // A native invitation sheet belongs to this verified foreground owner.
    // Never restore its open flag into another visit or process.
    val inviteState = if (state.nativeHosting == null)
        rememberSaveable(state.roomId, state.selfParticipant) { mutableStateOf(false) }
    else remember(state.roomId, state.selfParticipant, state.nativeHosting.ownerGeneration) { mutableStateOf(false) }
    var inviteOpen by inviteState
    // Room info is for this visit: the activity keeps it through a rotation
    // itself, and a room opened again starts on the room, not on Room info.
    var detailsOpen by remember(state.roomId) { mutableStateOf(false) }
    var infoPage by remember(state.roomId) { mutableStateOf(RoomInfoPage.MAIN) }
    var logoEdit by remember(state.roomId, state.selfParticipant, state.selfDevice) { mutableStateOf<RoomLogoEditScope?>(null) }
    if (!actions.lockedCallOnly && !actions.inPictureInPicture) logoEdit?.let { edit -> RoomLogoEditor(edit) { logoEdit = null } }
    var sharingOpen by rememberSaveable(state.roomId, state.selfParticipant) { mutableStateOf(false) }
    if (sharingOpen && !actions.lockedCallOnly) state.sharing?.let {
        RoomSharingSheet(it, actions.onSelectSharingParticipant, actions.onStartRoomSharing, actions.onStopRoomSharing, { sharingOpen = false })
    }
    var backgroundOpen by rememberSaveable(state.roomId, state.selfParticipant) { mutableStateOf(false) }
    var meetingOpen by rememberSaveable(state.roomId, state.selfParticipant, state.canManageMeetingStage) { mutableStateOf(false) }
    if (meetingOpen && state.canManageMeetingStage && !actions.lockedCallOnly && !actions.inPictureInPicture) {
        MeetingSheet(state, { meetingOpen = false }, actions.onSetMeetingMode, actions.onSetSpeaker)
    }
    val mix = state.roomMix.takeIf { state.onCall && !actions.lockedCallOnly && !actions.inPictureInPicture }
    var mixerOpen by remember(state.roomId, state.selfParticipant, mix?.scope?.call) { mutableStateOf(false) }
    if (mix != null && mixerOpen) {
        RoomMixerSheet(state, mix, { mixerOpen = false }, actions.onEditRoomMix, actions.broadcastOutput, actions.onAnswerBroadcast)
    }
    val chatState = rememberSaveableStateHolder()
    val chatVisit = remember(state.roomId, state.selfParticipant, state.selfDevice) { ChatVisitState() }
    // Anything waiting in this room's composer is lost if an update replaces the app:
    // text of this visit or a saved draft, staged files, artwork, recordings, a send in flight.
    val updateIdle = dev.forgesworn.kithmoot.update.LocalUpdateIdle.current
    val composerToken = remember { Any() }
    val typed by remember(chatVisit, state.composerDraft) {
        androidx.compose.runtime.derivedStateOf {
            chatVisit.draft.value.text.isNotBlank() || state.composerDraft?.value?.text?.isNotBlank() == true
        }
    }
    val composing = dev.forgesworn.kithmoot.update.roomHasUnfinishedWork(state, typed)
    DisposableEffect(updateIdle, composing) {
        updateIdle?.report(composerToken, if (composing) setOf(dev.forgesworn.kithmoot.update.Busy.COMPOSER) else emptySet())
        onDispose { updateIdle?.report(composerToken, emptySet()) }
    }
    // Every member can share the room's link; a two-person conversation's
    // went to the other person sealed, and an ended room's no longer works.
    val canInvite = state.canShareInvitation
    fun shareAllowed() = canInvite && actions.onCanShareInvitation(state.nativeHosting)
    val nearbyCode = remember(state.joinUrl, state.roomId, state.route, state.nativeHosting, canInvite) { nearbyCodeFor(state) }
    androidx.compose.runtime.LaunchedEffect(canInvite) { if (!canInvite) inviteOpen = false }

    // Audio keeps its notification and foreground service, but the display
    // can time out. Keep foreground-only capture and playback in view.
    val view = LocalView.current
    val callShowing = showCall && !state.route.nearby && !state.anonymous && !state.chatOnly && state.mediaRunning && state.movedOn == null && !state.conferenceEnded
    var showLiveAudioGallery by rememberSaveable(state.roomId, state.onCall, state.liveAudio) { mutableStateOf(false) }
    val audioStage = state.liveAudio && !showLiveAudioGallery && !actions.lockedCallOnly
    val showingVideo = ((callShowing && !audioStage) || actions.inPictureInPicture) && videoShowing(state, videos)
    val stayAwake = keepCallScreenAwake(state, showingVideo) || keepAwakeToLetIn(state)
    DisposableEffect(view, stayAwake) {
        view.keepScreenOn = stayAwake
        onDispose { view.keepScreenOn = false }
    }
    if (actions.inPictureInPicture && (state.onCall || callOpen) && state.mediaRunning && !state.chatOnly) {
        PipCall(state, videos, eglBase, modifier)
        return
    }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val landscapeCall = callShowing && configuration.screenWidthDp > configuration.screenHeightDp && configuration.screenHeightDp <= 540
    val chrome = rememberCallChrome(
        mayHide = callShowing && controlsMayAutoHide(
            videoShowing = showingVideo && !landscapeCall,
            // A sheet or dialog takes the window's focus: the controls
            // stay put under it and are there when it closes.
            windowFocused = LocalWindowInfo.current.isWindowFocused,
            accessibilityOn = rememberAccessibilityOn(),
        ),
    )
    val chromeVisible = !callShowing || chrome.visible
    val canShowCallSheets = callShowing && !actions.lockedCallOnly
    if (connectionsOpen && canShowCallSheets) {
        CallConnectionsSheet(actions.onReadCallConnections, state.fleetwingNotice.takeIf { state.onCall }) { connectionsOpen = false }
    }
    if (moreOpen && canShowCallSheets) {
        val others = state.tiles.count { !it.isSelf }
        MoreCallSheet(
            state = state,
            layoutToggle = others >= 2,
            layout = callLayout,
            selfHidden = selfHidden,
            canHideSelf = others > 0,
            onDismiss = { moreOpen = false },
            onOpenEffects = { backgroundOpen = true },
            onOpenConnections = { connectionsOpen = true },
            onToggleScreenShare = actions.onToggleScreenShare,
            onSetLayout = { callLayout = it },
            onToggleSelfHidden = { selfHidden = !selfHidden; swapped = false },
            onToggleAgentsMayHear = actions.onToggleAgentsMayHear,
            onMirrorSelf = actions.onMirrorSelf,
            onLoudspeaker = actions.onLoudspeaker,
            onPopOut = actions.onPopOut,
            onRecord = if (state.onCall && state.recordingAllowed && !state.nativeRecording && !state.nativeRecordingPreparing &&
                !state.nativeRecordingBusy && !state.recordingStopPending) ({ confirmRecording = true }) else null,
            onOpenMeeting = if (state.canManageMeetingStage) ({ meetingOpen = true }) else null,
            onOpenMixer = if (mix != null) ({ mixerOpen = true }) else null,
            onInvite = if (canInvite && !state.privateConversation) ({ if (shareAllowed()) inviteOpen = true }) else null,
        )
    }
    if (backgroundOpen) {
        ModalBottomSheet(
            onDismissRequest = { backgroundOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            BackgroundSheet(
                cameraOn = state.cameraOn,
                onSwitchCamera = actions.onSwitchCamera,
                choice = state.background,
                onChoose = actions.onChooseBackground,
                onDone = { backgroundOpen = false },
                onChooseFace = actions.onChooseFacePrivacy,
                faceStatus = state.facePrivacyStatus,
                microphoneSettings = microphoneGate,
            )
        }
    }
    if (inviteOpen && shareAllowed()) {
        // What the link is and what keeps it working is said here, to the
        // person inviting, not over their own picture on the call. The QR is
        // for somebody across the table: one tap from the details or the
        // call's More sheet.
        ModalBottomSheet(
            onDismissRequest = { inviteOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            InviteSheet(
                joinUrl = state.joinUrl,
                nearbyCode = nearbyCode,
                endsAt = state.endsAt,
                canRotateInvitation = state.canRotateInvitation,
                onRotateInvitation = actions.onRotateInvitation,
                onDone = { inviteOpen = false },
                canShare = ::shareAllowed,
                note = inviteSheetNote(state),
                onMintOwnLink = if (state.canMintOwnLink) actions.onMintOwnInvitation else null,
                onRecoverExposedLink = actions.onRecoverExposedLink.takeIf { state.canRecoverExposedLink },
                onScheduleWeeklyMeeting = actions.onScheduleWeeklyMeeting?.let { open ->
                    { inviteOpen = false; open() }
                },
            )
        }
    }
    // What the call control is for, computed the way the web client computes it
    // - from what OTHER devices say, never from the roster's count of calls -
    // so "Start call" and "Join call" mean the same thing on both.
    val stance = callStance(
        mineOn = state.onCall,
        otherDevicesOn = state.callOtherDevices,
        leaving = state.callChanging,
    )
    val callable = !state.route.nearby && !state.anonymous && !state.chatOnly && !state.conferenceEnded && state.movedOn == null
    var micSetupOpen by remember(state.roomId, actions.lockedCallOnly) { mutableStateOf(false) }
    val openMicSetup: (() -> Unit)? = microphoneGate?.takeIf { callable && !actions.lockedCallOnly }?.let {
        { micSetupOpen = true }
    }
    if (micSetupOpen && openMicSetup != null) {
        MicrophoneSetupDialog(state, microphoneGate, audioActivity, privateMicTestAvailable) { micSetupOpen = false }
    }
    // Joining opens the call: there is no Call tab to go to afterwards.
    fun startOrJoin(join: () -> Unit = actions.onJoinCall) { callOpen = true; workOpen = false; join() }
    var chooseAfterLeave by remember(state.roomId) { mutableStateOf(false) }
    val chooseRelay = actions.onOpenSettings?.takeIf {
        callable && !actions.lockedCallOnly && !actions.inPictureInPicture && !state.quiet && state.nodeHosted == null &&
            state.canChoosePublicRelay && state.memberRelayHost == null && !state.callHasRelay && !state.callRelayPending
    }?.let { open -> { open(dev.forgesworn.kithmoot.ui.settings.SettingsPage.PUBLIC_RELAYS) } }
    androidx.compose.runtime.LaunchedEffect(chooseAfterLeave, state.onCall, state.callChanging) {
        if (chooseAfterLeave && !state.onCall && !state.callChanging) {
            chooseAfterLeave = false
            chooseRelay?.invoke()
        }
    }
    val chooseRelayAction: (() -> Unit)? = chooseRelay?.let { open ->
        if (state.canRecoverPublicRelayInCall) { { open() } }
        else {
            {
                chooseAfterLeave = true
                actions.onLeaveCall()
                callOpen = false
                workOpen = false
            }
        }
    }
    val chooseRelayLabel = if (state.canRecoverPublicRelayInCall) "Choose a public relay for this call" else "Leave call and choose a public relay"
    val joinWithoutAudio = actions.onJoinWithoutAudio
        ?.takeIf { stance == CallStance.JOIN && !state.callChanging && !state.callJoinPending }
        ?.let { join -> { startOrJoin(join) } }
    val workAvailable = state.route.internet && !state.anonymous
    val agentRoom = state.roomId?.takeIf {
        workAvailable && !state.chatOnly && !state.privateConversation && state.nodeHosted == null &&
            state.movedOn == null && !state.conferenceEnded && !actions.lockedCallOnly && !actions.inPictureInPicture &&
            actions.onRefreshAgentOffers != null && actions.onRequestAgent != null
    }
    var agentInvitesOpen by remember(agentRoom) { mutableStateOf(false) }
    val refreshAgents = actions.onRefreshAgentOffers
    val requestAgent = actions.onRequestAgent
    if (agentInvitesOpen && agentRoom != null && refreshAgents != null && requestAgent != null) {
        val present = state.tiles.mapTo(mutableSetOf()) { it.participant }
        RoomAgentInvitesDialog(
            offers = state.agentOffers.filter { it.host in present },
            refresh = { refreshAgents(agentRoom) },
            request = { requestAgent(agentRoom, it) },
            onUseRoomLink = if (shareAllowed()) ({ agentInvitesOpen = false; inviteOpen = true }) else null,
            onDismiss = { agentInvitesOpen = false },
        )
    }
    val boardShown = workAvailable && (state.work.assignments.isNotEmpty() || workOpen)
    val narrowHeader = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 600
    val menuGroups = roomMenuGroups(
        privateChat = state.privateConversation,
        canInvite = canInvite,
        narrow = narrowHeader,
        board = workAvailable,
        pinned = actions.pinned,
        canAddToProject = actions.onAddToProject != null,
        notifications = actions.notify != null,
        account = actions.accountMenu != null,
        veilPolls = actions.onOpenVeilPolls != null,
        introductions = actions.onOpenIntroductions != null,
        moderatorEndorsements = actions.onOpenModeratorEndorsements != null,
        agents = agentRoom != null,
    )
    var accountOpen by remember(state.roomId) { mutableStateOf(false) }
    var notifyOpen by rememberSaveable(state.roomId) { mutableStateOf(false) }
    if (notifyOpen && !actions.lockedCallOnly) actions.notify?.let { notify ->
        RoomNotificationsSheet(state.roomId, state.mute, notify) { notifyOpen = false }
    }
    var leaveAsked by rememberSaveable(state.roomId) { mutableStateOf(false) }
    var leaveDeletesFiles by rememberSaveable(state.roomId, leaveAsked) { mutableStateOf(false) }
    if (leaveAsked && !actions.lockedCallOnly) AlertDialog(
        onDismissRequest = { leaveAsked = false },
        title = { Text(if (state.privateConversation) "Leave this private chat?" else "Leave ${roomTitle(state)}?") },
        text = { dev.forgesworn.kithmoot.ui.WithSentFiles(state.roomId, actions.sentFiles, leaveDeletesFiles, { leaveDeletesFiles = it },
            "You stop getting its messages. You can come back with the link.") },
        confirmButton = { TextButton(onClick = {
            val files = actions.sentFiles?.takeIf { leaveDeletesFiles }
            leaveAsked = false
            if (files != null) files.leave() else actions.onLeaveRoom()
        }) { Text("Leave", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { leaveAsked = false }) { Text("Cancel") } },
    )
    // Nobody else here and nobody else has said anything: the log's one block
    // says how to get somebody in (design-calm-shell 5.2).
    // Only over an empty log with the keyboard down: centred in the pane, it
    // otherwise sat on top of this person's own messages and the composer.
    val keyboardUp = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    val typingOnBoard = showBoard && keyboardUp && LocalView.current.rootView.findFocus() is WebView
    val emptyRoom = !state.privateConversation && canInvite && state.tiles.isNotEmpty() && state.tiles.all { it.isSelf } &&
        state.chat.isEmpty() && !keyboardUp
    // Asked once a call, in memory only (design-calm-shell 11): the first
    // unmute with an agent here says agents cannot hear unless allowed.
    var agentsAsked by remember(state.roomId) { mutableStateOf(false) }
    var agentsAsking by remember(state.roomId) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(state.onCall) { if (!state.onCall) { agentsAsked = false; agentsAsking = false } }
    androidx.compose.runtime.LaunchedEffect(state.agentsMayHear) { if (state.agentsMayHear) agentsAsking = false }
    val toggleMic: () -> Unit = {
        val unmuting = !state.micOn
        actions.onToggleMic()
        if (unmuting && state.agentCount > 0 && !state.agentsMayHear && !agentsAsked) { agentsAsked = true; agentsAsking = true }
    }
    val agentsLine = agentsConsentLine(state.tiles.filter { it.participant in state.agentParticipants }.map { callPersonName(state, it.participant) }, state.agentCount)
    @Composable fun AgentsAsk(modifier: Modifier = Modifier) {
        if (agentsAsking && state.onCall) AgentsConsent(agentsLine, onNotNow = { agentsAsking = false },
            onLet = { agentsAsking = false; if (!state.agentsMayHear) actions.onToggleAgentsMayHear() }, modifier = modifier)
    }
    // Room info: a full screen in place of the room, its rows opening
    // subpages there; back goes to its first page, then to the room.
    if (detailsOpen && !actions.lockedCallOnly) {
        androidx.activity.compose.BackHandler { if (infoPage != RoomInfoPage.MAIN) infoPage = RoomInfoPage.MAIN else detailsOpen = false }
        val canRename = !state.anonymous && state.movedOn == null && !state.conferenceEnded
        RoomInfo(
            state = state,
            privacyChecks = roomPrivacyChecks(state, routes),
            milestones = milestones,
            deliveryReceipts = sendDeliveryReceipts,
            onDeliveryReceipts = actions.onSendDeliveryReceipts,
            onOpenSettings = actions.onOpenSettings,
            onAskFirst = actions.onAskFirst,
            // An invitation retired while its page is open takes the page with it.
            page = if (infoPage == RoomInfoPage.INVITE && !(canInvite && shareAllowed())) RoomInfoPage.MAIN else infoPage,
            onPage = { infoPage = it },
            onClose = { detailsOpen = false; infoPage = RoomInfoPage.MAIN },
            callLabel = if (callable) (if (stance == CallStance.LEAVE) callStanceLabel(stance) else "Call") else null,
            onCall = { detailsOpen = false; if (state.onCall) { actions.onLeaveCall(); callOpen = false } else startOrJoin() },
            onInvite = if (canInvite && !state.privateConversation) ({ infoPage = RoomInfoPage.INVITE }) else null,
            onSearch = { detailsOpen = false; callOpen = false; workOpen = false; actions.onSearch() },
            onBoard = if (state.work.assignments.isNotEmpty() && workAvailable) ({ detailsOpen = false; callOpen = false; workOpen = true }) else null,
            boardNeedsYou = state.work.assignments.count { it.creator == state.selfParticipant && it.needsDecision },
            canRename = canRename,
            onMessagePrivately = { peer -> detailsOpen = false; actions.onStartPrivateConversation(peer) },
            onAddDevice = if (state.canAddDevice && !state.privateConversationBusy) ({ detailsOpen = false; actions.onAddDevice() }) else null,
            onRenewRoomAccess = actions.onRenewRoomAccess.takeIf { state.route.internet },
            onOpenCards = if (!state.anonymous) ({ detailsOpen = false; actions.onOpenCards() }) else null,
            onAllBoards = actions.onOpenBoards?.let { open -> { detailsOpen = false; open() } },
            onLeave = { leaveAsked = true },
            invite = {
                if (shareAllowed()) InviteSheet(
                    joinUrl = state.joinUrl,
                    nearbyCode = nearbyCode,
                    endsAt = state.endsAt,
                    canRotateInvitation = state.canRotateInvitation,
                    onRotateInvitation = actions.onRotateInvitation,
                    onDone = { infoPage = RoomInfoPage.MAIN },
                    canShare = ::shareAllowed,
                    note = inviteSheetNote(state),
                    onMintOwnLink = if (state.canMintOwnLink) actions.onMintOwnInvitation else null,
                    onRecoverExposedLink = actions.onRecoverExposedLink.takeIf { state.canRecoverExposedLink },
                )
            },
            privacy = {
                Text(relayLine(state), style = MaterialTheme.typography.bodyLarge)
                if(state.canMoveRoomToNode) {
                    TextButton(onClick=actions.onMoveRoomToNode,enabled=!state.movingRoomToNode) {
                        Text(if(state.movingRoomToNode)"Preparing your node…" else "Move room to your node")
                    }
                    Text("Keep this room and its history; move messages and calls.",style=MaterialTheme.typography.bodySmall)
                }
                actions.filesLine?.takeIf { !state.anonymous }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                actions.bothyFiles?.invoke()
                // Only on a device paired with its own Spry, in a room it did not
                // make. Rooms it made share Spry automatically.
                state.spryShare?.takeIf { !state.anonymous }?.let { on ->
                    SettingsSwitchRow("Share my call relay here",
                        if (on) "Everyone in this room can make calls through your call relay."
                        else "Rooms you make use your call relay automatically. Turn this on to let everyone here use it too.",
                        checked = on, onCheckedChange = actions.onSpryShare)
                    // A pending withdrawal takes precedence over the saved relay explanation.
                    state.spryShareNote?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
                state.sharing?.let { sharing ->
                    Text(if (sharing.enabled) "Connection sharing is on" else "Connection sharing is off")
                    TextButton(onClick = { detailsOpen = false; sharingOpen = true }) { Text("Share connection") }
                }
                // Said once, and here: what self-destruct does, and what it cannot.
                if (state.destruct) Text(dev.forgesworn.kithmoot.session.destructDetails(state.endsAt), style = MaterialTheme.typography.bodyMedium)
                if (state.anonymous) Text("Anonymous carrier: this room uses only Orbot and v3 onion relays. Accounts, Bothy, profiles, agents and audio/video are unavailable here. " +
                    "Your account and your other rooms stay connected outside Tor. Account changes wait until a few minutes after you leave, or until you next use your account.")
                if (state.movedOn == null && (state.cadence != null || state.nip77 != null)) {
                    HorizontalDivider()
                    state.cadence?.let { CadencePanel(it, actions.onRefreshCadence, actions.onStartCadence, actions.onStopCadence, actions.onRenewCadence) }
                    state.nip77?.let { Nip77Panel(it, actions.onCompareRoomHistory, actions.onFetchRoomHistory, actions.onOfferRoomHistory) }
                }
            },
            name = {
                if (!state.privateConversation && !state.quiet) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PrivateLogo(state.logo, state.name, Modifier.size(48.dp))
                    TextButton(onClick = { actions.onEditRoomLogo()?.let { logoEdit = it; detailsOpen = false } }) {
                        Text(if (state.logo == null) "Choose room logo" else "Change room logo")
                    }
                }
                val currentLabel = if (state.privateConversation) state.chatLabel.orEmpty()
                    else if (dev.forgesworn.kithmoot.ui.start.hasOwnName(state.name, state.roomId)) state.name else ""
                var newName by rememberSaveable(state.roomId, currentLabel) { mutableStateOf(currentLabel) }
                Text(if (state.privateConversation) "Only you see this name. It syncs privately with your signed-in account."
                    else "Rename this room for everyone in it.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(newName, { if (it.codePointCount(0, it.length) <= dev.forgesworn.kithmoot.protocol.DisplayName.MAX_LENGTH) newName = it }, Modifier.fillMaxWidth(),
                    label = { Text(if (state.privateConversation) "Your chat name" else "Room name") }, singleLine = true)
                val clean = dev.forgesworn.kithmoot.protocol.DisplayName.sanitise(newName)
                TextButton(onClick = { actions.onRenameRoom(newName) }, enabled = clean != null && clean != currentLabel) {
                    Text(if (state.privateConversation) "Save name for me" else "Rename for everyone")
                }
                if (state.privateConversation && state.chatLabel != null) TextButton(onClick = { actions.onRenameRoom("") }) { Text("Use their name") }
            },
            authority = {
                val room = state.roomId
                val keeper = state.invitationCloseKeeper
                val close = actions.onCloseInvitationRoom
                if (keeper != null && close != null && state.movedOn == null && !state.conferenceEnded) {
                    InvitationCloseRow(room, keeper, keeper in state.agentParticipants, state.invitationCloseBusy, close)
                }
                state.nodeHosted?.let { node ->
                    NodeRoomPanel(node.copy(members = removable(state, node.members)), actions.onRemoveNodeMember, actions.onCloseNodeRoom) {
                        state.roomId?.let { actions.onReadVeilRoster(it) }
                    }
                }
                state.nativeHosting?.let { NativeHostingPanel(it, state.nativeHostingBusy,
                    actions.onChangeNativeRoomKey, actions.onRemoveNativeRoomMember, actions.onRetireNativeInvitation, actions.onResendNativeRetirement,
                    actions.onRecoverNativePending, actions.onReplaceNativeInvitation, actions.onEndNativeRoom) }
            },
            modifier = modifier,
        )
        return
    }
    val countdownEnds = state.endsAt?.takeIf { !state.conferenceEnded && state.movedOn == null }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .then(if (landscapeCall) Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)) else Modifier)
            .then(if (countdownEnds != null) Modifier.windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout)) else Modifier)
            // Any touch on the call, handled or not, starts the controls'
            // timer again. Observed on the way down, never consumed.
            .pointerInput(callShowing) {
                if (!callShowing) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        chrome.touched()
                    }
                }
            },
    ) {
        // The countdown to a room's end, under its name: green, amber, red
        // for one that self-destructs, grey for one that keeps a copy.
        if (countdownEnds != null) RoomCountdownLine(countdownEnds, state.startsAt, state.destruct)
      AnimatedVisibility(chromeVisible && !landscapeCall, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
       Column {
        if (!actions.lockedCallOnly) Header(state, actions.onBack.takeIf { actions.showBack && !showBoard }, { infoPage = RoomInfoPage.MAIN; detailsOpen = true }) {
            // Start call, Search and ⋮, as the web's room bar has them (design-calm-shell 5.2).
            // On the call view the call bar carries Leave.
            if (!state.onCall && !showCall && openMicSetup != null) TextButton(onClick = openMicSetup, enabled = privateMicTestAvailable) {
                Text("Mic setup", maxLines = 1)
            }
            if (callable && !showCall) IconButton(
                onClick = { if (state.onCall) { actions.onLeaveCall(); callOpen = false; workOpen = false } else startOrJoin() },
                enabled = !state.callChanging && !state.callJoinPending,
            ) { Icon(if (stance == CallStance.LEAVE) Icons.Filled.CallEnd else Icons.Outlined.Call, callStanceLabel(stance)) }
            if (boardAvailable && !showBoard) IconButton(
                onClick = { callOpen = false; workOpen = false; boardOpen = true },
            ) { Icon(Icons.Outlined.ViewKanban, "Room board") }
            if (!narrowHeader) IconButton(onClick = { callOpen = false; workOpen = false; boardOpen = false; actions.onSearch() }) {
                Icon(Icons.Filled.Search, "Search in room")
            }
            PrivacyScoreButton(privacyLevel(milestones)) {
                infoPage = RoomInfoPage.PRIVACY
                detailsOpen = true
            }
            Box {
                RoomMoreMenu(menuGroups, muted = state.mute != null) { item ->
                    when (item) {
                        RoomMenuItem.ROOM_INFO -> { infoPage = RoomInfoPage.MAIN; detailsOpen = true }
                        RoomMenuItem.ACCOUNT -> accountOpen = true
                        RoomMenuItem.NOTIFICATIONS -> notifyOpen = true
                        RoomMenuItem.SEARCH -> { callOpen = false; workOpen = false; boardOpen = false; actions.onSearch() }
                        RoomMenuItem.INVITE -> if (shareAllowed()) inviteOpen = true
                        RoomMenuItem.AGENTS -> agentInvitesOpen = true
                        RoomMenuItem.VEIL_POLLS -> actions.onOpenVeilPolls?.invoke()
                        RoomMenuItem.INTRODUCTIONS -> actions.onOpenIntroductions?.invoke()
                        RoomMenuItem.MODERATOR_ENDORSEMENTS -> actions.onOpenModeratorEndorsements?.invoke()
                        RoomMenuItem.NEW_TASK -> { callOpen = false; workOpen = true }
                        RoomMenuItem.PIN -> actions.onPin(true)
                        RoomMenuItem.UNPIN -> actions.onPin(false)
                        RoomMenuItem.ADD_TO_PROJECT -> actions.onAddToProject?.invoke()
                        RoomMenuItem.LEAVE_ROOM, RoomMenuItem.LEAVE_PRIVATE -> leaveAsked = true
                    }
                }
                actions.accountMenu?.invoke(accountOpen) { accountOpen = false }
            }
        }
        // Chat and Tasks once the room has tasks or one is being started. No
        // Call tab, since a call has its banner and its own full view (Q7).
        if (!actions.lockedCallOnly && !showCall && !showBoard && boardShown) TabRow(selectedTabIndex = if (workOpen) 1 else 0) {
            Tab(selected = !workOpen, onClick = { workOpen = false }, text = { Text("Chat") })
            Tab(selected = workOpen, onClick = { callOpen = false; workOpen = true }, text = {
                val decisions = state.work.assignments.count { it.creator == state.selfParticipant && it.needsDecision }
                val label = if (actions.roomBoard != null) "Tasks" else "Board"
                Row(Modifier.then(if (decisions > 0) Modifier.clearAndSetSemantics { contentDescription = "$label, $decisions need you" } else Modifier),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(label)
                    if (decisions > 0) Badge { Text("$decisions") }
                }
            })
        }
        if (callable && !showCall) {
            when {
                state.onCall || state.callChanging -> {
                    val now = rememberNow()
                    val room = roomTitle(state)
                    val elapsed = state.currentCall?.let { " · ${callElapsed(it.since, now)}" }.orEmpty()
                    val sound = if (state.callSoundOff) " · Sound off here" else ""
                    OnCallBar(
                        text = if (state.callChanging) "Leaving call…" else "On a call in $room$elapsed$sound",
                        mic = microphoneAction(state.micOn, state.micMuted),
                        leaving = state.callChanging,
                        onMic = toggleMic,
                        onMicSetup = openMicSetup,
                        onReturn = { callOpen = true; workOpen = false },
                        onLeave = { actions.onLeaveCall(); callOpen = false; workOpen = false },
                    )
                    AgentsAsk(Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    if (state.onCall) AudioActivityPanel(audioActivity, state, microphoneGate)
                }
                state.callJoinPending || (state.mediaStarting && joinWithoutAudio == null) -> Text(if (state.callJoinPending) JOIN_PENDING_LABEL else "Audio and video are starting…",
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium)
                state.callOtherDevices > 0 -> CallBanner(
                    text = callOnText(state),
                    joinEnabled = !state.callChanging && !state.callJoinPending,
                    onJoin = { startOrJoin() },
                    onJoinWithoutAudio = joinWithoutAudio,
                )
            }
        }
        if (state.onCall && !actions.inPictureInPicture) state.callDeclineNotice?.let { decline ->
            Text(decline, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        }
        // On the call view the control bar carries Leave, so this row is only
        // for joining from it, and for saying what is happening while it changes.
        val barLeaves = callShowing && state.onCall && !state.callChanging
        if (showCall && !barLeaves && callable) {
            if (joinWithoutAudio != null) CallBanner(
                text = if (state.mediaStarting) "Audio and video are starting…" else callStanceTitle(stance),
                joinEnabled = true,
                onJoin = { startOrJoin() },
                onJoinWithoutAudio = joinWithoutAudio,
                joinLabel = callStanceLabel(stance),
            ) else Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        state.callChanging -> "Leaving call…"
                        state.callJoinPending -> JOIN_PENDING_LABEL
                        state.mediaStarting -> "Audio and video are starting…"
                        else -> callStanceTitle(stance)
                    },
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(
                    onClick = { if (state.onCall) { actions.onLeaveCall(); callOpen = false; workOpen = false } else actions.onJoinCall() },
                    enabled = !state.callChanging && !state.callJoinPending,
                    colors = if (state.onCall) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    if (state.onCall) { Icon(Icons.Filled.CallEnd, null); Spacer(Modifier.width(8.dp)) }
                    Text(callStanceLabel(stance))
                }
            }
        }
        if (state.movedOn != null || state.conferenceEnded) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                RoomUpdatePanel(if (state.conferenceEnded) "ended" else state.roomUpdate, state.notice, actions.onRetryRoomUpdate)
            }
        } else if (state.epochTrouble.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                EpochTroublePanel(state.epochTrouble, actions.onDismissEpochTrouble)
            }
        }
        state.nodeFollow?.let { NodeFollowPanel(it) }
        if (!actions.lockedCallOnly && !actions.inPictureInPicture && state.invitationAdmissions.isNotEmpty()) {
            Text("Waiting to join (${state.invitationAdmissions.size})",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.titleSmall)
            Column(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                for (request in state.invitationAdmissions) androidx.compose.runtime.key(request.requestId) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                        InvitationAdmissionPanel(
                            request,
                            onDismiss = actions.onDismissInvitationAdmission,
                            onAnswer = actions.onAnswerInvitationAdmission,
                            context = actions.onContextForInvitationAdmission?.invoke(request),
                            onMarkChecked = actions.onMarkIdentityChecked,
                            onForgetCheck = actions.onForgetIdentityCheck,
                        )
                    }
                }
            }
        }
        if (!actions.lockedCallOnly && !actions.inPictureInPicture) for (ask in state.letInAsks) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                LetInPanel(
                    ask,
                    actions.onAnswerLetIn,
                    context = actions.onContextForLetIn?.invoke(ask),
                    onMarkChecked = actions.onMarkIdentityChecked,
                    onForgetCheck = actions.onForgetIdentityCheck,
                )
            }
        }
        if (!actions.lockedCallOnly && !actions.inPictureInPicture) for (knock in state.knockCards) androidx.compose.runtime.key(knock.id) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                KnockCard(
                    knock,
                    actions.onAnswerKnock,
                    context = actions.onContextForKeeperKnock?.invoke(knock),
                    onMarkChecked = actions.onMarkIdentityChecked,
                    onForgetCheck = actions.onForgetIdentityCheck,
                )
            }
        }
       }
      }
        if (!actions.lockedCallOnly && !actions.inPictureInPicture) state.nodeHosted?.let {
            val insets = if (chromeVisible || landscapeCall) Modifier
                else Modifier.windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
            NodeAdmissionPanel(
                it,
                modifier = insets,
                maxHeight = if (landscapeCall) 144.dp else 260.dp,
                onAnswer = actions.onAnswerNodeAdmission,
                introductionHints = actions.introductionHints,
                contextFor = actions.onContextForNodeKnock,
                onMarkChecked = actions.onMarkIdentityChecked,
                onForgetCheck = actions.onForgetIdentityCheck,
            )
        }
        // The final minute of a room that self-destructs, across the chat or the call.
        if (state.destruct && !state.conferenceEnded && state.movedOn == null) state.endsAt?.let { FinalMinuteBanner(it) }
        if (!actions.inPictureInPicture) {
            val shareInsets = if (showCall && !chromeVisible && !landscapeCall)
                Modifier.windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout)) else Modifier
            CallSharingStatus(state, actions.onToggleScreenShare.takeUnless { actions.lockedCallOnly },
                shareInsets, includeRemote = !showCall || audioStage,
                redactionShowing = actions.shareRedactionShowing, onEditRedaction = actions.onEditShareRedaction)
        }
        // Outside the controls that hide on a call: a recording, and why a
        // microphone is locked, are said for as long as they are true.
        if (callShowing && state.liveAudio && !actions.lockedCallOnly) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Live audio", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { showLiveAudioGallery = !showLiveAudioGallery }) {
                    Text(if (showLiveAudioGallery) "Show audio stage" else "Show video")
                }
            }
        }
        // Skip the whole container, including its padding, when there's no notice to show.
        val controlsAllowed = !actions.lockedCallOnly && !actions.inPictureInPicture
        val showRecording = state.recording != dev.forgesworn.kithmoot.protocol.RecordingView.Off || state.recordingWarnings.isNotEmpty()
        val showRecordControls = controlsAllowed && state.onCall && state.recordingAllowed &&
            (state.nativeRecording || state.nativeRecordingPreparing || state.nativeRecordingBusy || state.recordingStopPending)
        val showStopRetry = controlsAllowed && state.recordingStopPending
        val showBroadcast = controlsAllowed && state.onCall && state.broadcastNotice != null
        // On the call itself Moderation and Mixer wait in More, and Moderation
        // joins the meeting's own line. Over the chat there is no More.
        val openMeeting: (() -> Unit)? = if (controlsAllowed && (state.meetingOn || !callShowing)) ({ meetingOpen = true }) else null
        // Keep stop and failure recovery a single tap away for the producer.
        val showMixer = !callShowing || state.mixError != null || state.broadcastOutput != null ||
            state.broadcastError != null || (state.canProduceBroadcast && state.broadcastProducerNotice != null)
        val openMixer: (() -> Unit)? = if (mix != null && showMixer) ({ mixerOpen = true }) else null
        val showMeeting = meetingNoticeShows(state, moderation = openMeeting != null, mixer = openMixer != null)
        if (showRecording || showRecordControls || showStopRetry || showMeeting || showBroadcast) {
            // With the header hidden on a call, nothing else keeps these
            // clear of the status bar and the camera cutout.
            val insets = if (chromeVisible && !actions.lockedCallOnly) Modifier else Modifier.windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
            Column(Modifier.fillMaxWidth().then(insets).padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // The notice and this device's record controls share one row,
                // so recording a call does not push the picture down.
                if (showRecording || showRecordControls) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (state.recordingWarnings.isEmpty()) {
                            RecordingBanner(state.recording, description = recordingCaptureDescription(state), paused = state.nativeRecordingPaused)
                        } else state.recordingWarnings.forEach { warning ->
                            RecordingBanner(warning.view, description = recordingCaptureDescription(state.copy(recordingCapture = warning.capture)),
                                inRoom = warning.call != null, paused = state.nativeRecordingPaused)
                        }
                    }
                    // Starting one is More › Record call…; this is for the recording under way.
                    if (showRecordControls) RecordControls(
                        recording = state.nativeRecording,
                        paused = state.nativeRecordingPaused,
                        preparing = state.nativeRecordingPreparing,
                        busy = state.nativeRecordingBusy,
                        stopPending = state.recordingStopPending,
                        onRecord = { confirmRecording = true },
                        onStop = actions.onStopRecording,
                        onTogglePause = actions.onToggleRecordingPause,
                    )
                }
                if (showStopRetry) {
                    Text("Capture stopped on this device. The room's stop notice needs confirmation.")
                    TextButton(onClick = actions.onRetryRecordingStop, enabled = !state.recordingStopRetrying) {
                        Text(if (state.recordingStopRetrying) "Confirming stop…" else "Retry stop notice")
                    }
                }
                MeetingNotice(state, actions.onRaiseHand, onOpenMeeting = openMeeting, onOpenMixer = openMixer)
                if (showBroadcast) BroadcastNotice(state.broadcastNotice, actions.onAnswerBroadcast)
            }
        }

        if (state.route.internet && !state.anonymous && showWork) {
            Box(Modifier.weight(1f).navigationBarsPadding()) {
                chatState.SaveableStateProvider("work:${state.selfParticipant}:${state.roomId}") { actions.work() }
            }
        } else if (!state.route.internet || state.anonymous || state.chatOnly || !showCall) {
            if (callOpen && callable) state.mediaFault?.let { fault ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    FaultPanel(fault, actions.onCallDiagnostics)
                    if (fault == dev.forgesworn.kithmoot.ui.HIDE_IP_NO_RELAY && chooseRelay != null) {
                        TextButton(chooseRelay) { Text("Choose a public call relay") }
                    }
                }
            }
            if (state.privateConversationBusy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            val context = androidx.compose.ui.platform.LocalContext.current
            val minimumChatHeight = (132.dp * LocalDensity.current.fontScale).coerceAtLeast(180.dp)
            BoxWithConstraints(Modifier.weight(1f).navigationBarsPadding().then(if (showBoard) Modifier.imePadding() else Modifier)) {
                val splitHeight = maxHeight
                val chatMax = (splitHeight * 0.55f).coerceAtMost(420.dp)
                val chatMin = maxOf(splitHeight * 0.27f, minimumChatHeight.coerceAtMost(splitHeight * 0.4f)).coerceAtMost(chatMax)
                val chatHeight = (splitHeight * boardChatFraction).coerceIn(chatMin, chatMax)
                fun resizeChat(delta: Dp): Boolean {
                    val current = (splitHeight * boardChatFraction).coerceIn(chatMin, chatMax)
                    val next = (current + delta).coerceIn(chatMin, chatMax)
                    if (current == next || splitHeight <= 0.dp) return false
                    boardChatFraction = next / splitHeight
                    return true
                }
                Column(Modifier.fillMaxSize()) {
                    if (showBoard) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { boardOpen = false }, modifier = Modifier.testTag("roomBoardBack"),
                                contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Back to chat")
                            }
                            Spacer(Modifier.weight(1f))
                            if (!typingOnBoard) TextButton(onClick = {
                                boardChatVisible = !boardChatVisible
                                boardPreferences.edit().putBoolean("boardChatVisible", boardChatVisible).apply()
                            }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text(if (boardChatVisible) "Hide chat" else "Show chat")
                            }
                            actions.onOpenBoardWindow?.let { open ->
                                IconButton(onClick = { if (open()) boardOpen = false }) {
                                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = "Open board in a window")
                                }
                            }
                        }
                        HorizontalDivider()
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            actions.roomBoard?.invoke({ boardOpen = false }, { if (shareAllowed()) inviteOpen = true })
                        }
                    }
                    // Give the board editor the space above its keyboard.
                    // Restore the chat and its draft when the keyboard closes.
                    if (!showBoard || (boardChatVisible && !typingOnBoard)) {
                        if (showBoard) BoardChatDivider(
                            heightPercent = if (splitHeight > 0.dp) (100 * (chatHeight / splitHeight)).roundToInt() else 0,
                            onResize = ::resizeChat,
                            onResizeFinished = { boardPreferences.edit().putFloat("boardChatFraction", boardChatFraction).apply() },
                        )
                        val chatSpace = if (showBoard) Modifier.height(chatHeight) else Modifier.weight(1f)
                        Box(chatSpace.fillMaxWidth()) {
                            androidx.compose.runtime.CompositionLocalProvider(
                                LocalEmptyRoomShown provides emptyRoom,
                                LocalBoardChatShown provides showBoard,
                                LocalChatVisit provides chatVisit,
                            ) {
                                chatState.SaveableStateProvider("${state.selfParticipant}:${state.roomId}") { actions.chat() }
                            }
                            if (emptyRoom && !showBoard) EmptyRoom(
                                onShare = { if (shareAllowed()) dev.forgesworn.kithmoot.ui.share(context, state.joinUrl) },
                                onShowQr = { if (shareAllowed()) inviteOpen = true },
                                modifier = Modifier.align(Alignment.Center),
                                note = emptyRoomNote(state),
                                onShareNearbyCode = nearbyCode?.let { code -> { if (shareAllowed()) shareNearbyCode(context, code) } },
                            )
                        }
                    }
                }
            }
        } else {

            @Composable fun Controls() {
                CallControlsBar(
                    state = state,
                    onToggleMic = toggleMic,
                    onMicSetup = openMicSetup,
                    onToggleCamera = {
                        if (state.liveAudio && !state.cameraOn) showLiveAudioGallery = true
                        actions.onToggleCamera()
                    },
                    onOpenChat = { if (actions.lockedCallOnly) actions.onUnlock() else callOpen = false },
                    onMore = { if (actions.lockedCallOnly) actions.onUnlock() else moreOpen = true },
                    onLeaveCall = { actions.onLeaveCall(); callOpen = false; workOpen = false },
                    vertical = landscapeCall,
                )
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                Box(Modifier.weight(1f).fillMaxHeight().testTag("call-video-stage")) {
                    if (!state.mediaRunning) {
                        val hint = when {
                            state.pendingCallAudio == CallJoinAudio.WITHOUT_AUDIO -> "Joining with mic and sound off…"
                            joinWithoutAudio != null -> "Using another device for sound? Join without audio to keep the mic and sound off here."
                            else -> "Join the call to see and hear everyone."
                        }
                        Text(hint, Modifier.align(Alignment.Center).padding(24.dp),
                            style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        Column(
                            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) { CallStatusNotices(state, actions.onUseHere, actions.onCallDiagnostics, chooseRelayAction, chooseRelayLabel, actions.onShowCameraAnyway) }
                    } else CallView(
                        state = state,
                        videos = videos,
                        eglBase = eglBase,
                        chrome = chrome,
                        layout = callLayout,
                        swapped = swapped,
                        onSwap = { swapped = !swapped },
                        onOffPageCameras = actions.onOffPageCameras,
                        hideSelf = selfHidden,
                        onExpandScreen = actions.onExpandScreen,
                        onSetVolume = actions.onSetVolume,
                        alone = { AloneLine(state, ::shareAllowed) },
                        audioActivity = audioActivity,
                        audioStage = audioStage,
                        microphoneGate = microphoneGate.takeIf { state.onCall },
                        notices = { CallStatusNotices(state, actions.onUseHere, actions.onCallDiagnostics, chooseRelayAction, chooseRelayLabel, actions.onShowCameraAnyway) },
                    )
                    AgentsAsk(Modifier.align(Alignment.BottomCenter).padding(12.dp))

                }

                if (landscapeCall) Controls()
            }
            if (!landscapeCall) {
                AnimatedVisibility(chromeVisible && state.movedOn == null && state.mediaRunning, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                    Controls()
                }
            }
        }
    }
}

@Composable
private fun Nip77Panel(
    state: dev.forgesworn.kithmoot.ui.Nip77ViewState,
    onCompare: () -> Unit,
    onFetch: () -> Unit,
    onOffer: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Private history check", style = MaterialTheme.typography.titleSmall)
        Text(state.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = onCompare, enabled = state.available && !state.busy) {
            Text(if (state.busy) "Comparing IDs…" else "Compare with Bothy")
        }
        if (state.fetchAvailable) {
            TextButton(onClick = onFetch, enabled = !state.busy) {
                Text("Fetch Bothy-only events")
            }
        }
        if (state.offerAvailable) {
            TextButton(onClick = onOffer, enabled = !state.busy) {
                Text("Offer phone-only events to Bothy")
            }
        }
    }
}

@Composable
private fun CadencePanel(
    cadence: dev.forgesworn.kithmoot.ui.CadenceViewState,
    onRefresh: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRenew: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Quiet schedule · ${cadence.state}", style = MaterialTheme.typography.titleSmall)
                Text(cadence.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (cadence.startEpoch != null && cadence.endEpoch != null) {
                    Text(
                        "${cadenceTime(cadence.startEpoch)} to ${cadenceTime(cadence.endEpoch)} · ${cadence.queueCount} queued · ${cadence.sentCount} sent · ${cadence.failedCount} failed",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                cadence.renewedUntilEpoch?.let {
                    Text(
                        "Renewed to ${cadenceTime(it)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            when (cadence.state) {
                "off" -> TextButton(onClick = onStart, enabled = cadence.eligible && !cadence.busy) { Text("Schedule") }
                "staged", "active" -> Row {
                    if (cadence.renewable) TextButton(onClick = onRenew, enabled = !cadence.busy) { Text("Renew") }
                    TextButton(onClick = onStop, enabled = !cadence.busy) { Text("Stop") }
                }
                else -> TextButton(onClick = onRefresh, enabled = cadence.eligible && !cadence.busy) { Text("Retry") }
            }
        }
        if (cadence.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

private fun cadenceTime(epoch: Long): String = java.text.DateFormat.getDateTimeInstance(
    java.text.DateFormat.SHORT,
    java.text.DateFormat.SHORT,
).format(java.util.Date(Math.multiplyExact(epoch, 3_600_000L)))

@Composable
private fun Header(
    state: RoomState,
    onBack: (() -> Unit)?,
    onDetails: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to chats") }
            else Spacer(Modifier.width(16.dp))
            // The avatar and the name together open Room info, as on the web.
            Row(Modifier.weight(1f).testTag(ROOM_TITLE_TAG).clickable(onClickLabel = "Room info", onClick = onDetails).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!state.privateConversation && !state.quiet && !state.anonymous) {
                    val logo = if (state.endsAt != null && dev.forgesworn.kithmoot.protocol.conferenceEnded(state.endsAt, rememberNow())) null else state.logo ?: state.projectBrand?.image
                    PrivateLogo(logo, roomTitle(state), Modifier.size(36.dp))
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(roomTitle(state), Modifier.semantics { heading() }, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    val line = roomSubline(state)
                    if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (state.relaysUp == 0 && !state.route.nearby) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    state.mute?.let { MutedLine(it) }
                    state.projectBrand?.takeUnless { state.anonymous || state.quiet || state.privateConversation || state.conferenceEnded }?.let { Text(it.projectName, style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    state.nativeHosting?.let { hosting ->
                        Text(nativeHostingLine(hosting), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            actions()
        }
    }
}

/** The line under the room's name: how it is connected while that is the
 *  news, else what kind of chat it is, else who is here. */
private fun roomSubline(state: RoomState): String = when {
    state.route.nearby -> nearbyLine(state)
    state.relaysUp == 0 -> "Connecting…"
    state.privateConversation -> if (state.quiet) "Quiet chat" else "Private chat"
    else -> presenceLine(state.tiles.map { it.participant }, state.agentParticipants)
}

/**
 * How the room stands on Bluetooth. The radio reports connections, and each
 * direction counts, so two phones side by side made "3 nearby links". It has
 * no trustworthy count of phones, so no number is shown.
 */
internal fun nearbyLine(state: RoomState): String {
    val nearby = state.nearby
    val bluetooth = when {
        // First: the radio keeps its last error after it has connected again.
        (nearby?.writablePeers ?: 0) > 0 -> "Connected nearby · delivery unconfirmed"
        nearby?.error != null -> "Bluetooth unavailable: ${nearby.error}"
        nearby?.phase == dev.forgesworn.kithmoot.relay.RoomBlePhase.CLOSED -> "Bluetooth paused"
        else -> "Looking for nearby room members"
    }
    val connection = if (state.route.internet) "$bluetooth · ${state.relaysUp} relays up" else bluetooth
    return if (state.sharing?.enabled == true) "$connection · sharing on" else connection
}

private fun relayLine(state: RoomState): String = when {
    state.nodeHosted!=null -> "Messages and calls through ${state.nodeHosted.host}"
    state.route.nearby -> nearbyLine(state)
    state.relaysTotal == 0 -> "No relays configured"
    state.relaysUp == 0 -> "No relay reachable. Nobody can see you yet"
    else -> "${state.relaysUp} of ${state.relaysTotal} relays up"
}

/**
 * Whether a signed-media notice is routine: media is verified, or still
 * starting. Those wait in More › Connection details. Only the engine's two
 * exact lines count: anything else, such as devices that cannot exchange
 * media or a call that is not getting through, stays over the call.
 */
internal fun routineSignedMediaStatus(notice: String): Boolean =
    notice == SIGNED_MEDIA_RECEIVED || notice == SIGNED_MEDIA_WAITING

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CallStatusNotices(state: RoomState, onUseHere: (CallRoleChoice) -> Unit, onDiagnostics: (() -> Unit)?,
    onLeaveToChooseRelay: (() -> Unit)? = null, chooseRelayLabel: String = "Leave call and choose a public relay",
    onShowCameraAnyway: () -> Unit = {}) {
    if (state.mediaRunning && state.onCall) state.fleetwingNotice?.takeUnless(::routineSignedMediaStatus)?.let {
        // On a surface of its own: behind it are the call's dark stage and tiles.
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
    if (state.mediaRunning && state.onCall && state.cameraOn && state.micOn && !state.micMuted) state.speechPause?.let { reason ->
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val recipients = namesLine(state.speechPauseRecipients.map { participant ->
                    when (participant) {
                        null -> "another device"
                        state.selfParticipant -> "your other device"
                        else -> callPersonName(state, participant)
                    }
                }).ifEmpty { "another device" }
                val why = if (reason == SpeechPause.UPLINK) "the upload was congested" else "audio packets were lost"
                val message = if (reason == SpeechPause.DEVICE) "This phone is busy. Your camera will resume when it catches up."
                    else "Camera paused for $recipients because $why. Retrying at low quality after at least 10 seconds of clear audio."
                Text(message, Modifier.align(Alignment.CenterVertically).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onShowCameraAnyway) { Text("Show camera anyway") }
            }
        }
    }
    state.mediaFault?.let { FaultPanel(it, onDiagnostics) }
    val audioElsewhere = callAudioElsewhereLine(state.listeningHere, state.onCall && state.micElsewhere)
    if (state.mediaRunning && state.onCall && state.callSoundOff) Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        FlowRow(Modifier.padding(start = 16.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            Text(if (state.micOn) "Sound off here" else "Mic and sound off here",
                Modifier.align(Alignment.CenterVertically).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { onUseHere(CallRoleChoice.SOUND_ONLY) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Listen here")
            }
        }
    } else if (state.mediaRunning && !state.callSoundOff && audioElsewhere != null) Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(audioElsewhere, Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.bodySmall)
            // The microphone and the sound move together; one alone is the
            // second choice, for somebody on headphones. Off the stage in
            // meeting mode there is no microphone to move, only the sound.
            if (state.micOn || state.meetingSpeaker) {
                TextButton({ onUseHere(CallRoleChoice.MIC_AND_SOUND) }) { Text(CallRoleChoice.MIC_AND_SOUND.label) }
                if (!state.listeningHere && !state.micOn) {
                    TextButton({ onUseHere(CallRoleChoice.MIC_ONLY) }) {
                        Text(CallRoleChoice.MIC_ONLY.label, style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton({ onUseHere(CallRoleChoice.SOUND_ONLY) }) {
                        Text(CallRoleChoice.SOUND_ONLY.label, style = MaterialTheme.typography.labelSmall)
                    }
                }
            } else if (!state.listeningHere) TextButton({ onUseHere(CallRoleChoice.SOUND_ONLY) }) { Text("Listen here") }
        }
    }
    relayMissingNote(state.onCall, state.callHasRelay || state.callRelayPending, state.mediaConnections, state.mediaStuck)?.let { note ->
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(note, style = MaterialTheme.typography.bodySmall)
                onLeaveToChooseRelay?.let { leave -> TextButton(leave) { Text(chooseRelayLabel) } }
            }
        }
    }
    if (state.mediaFault == null && state.onCall && callConnectionNeedsHelp(state.mediaConnections, state.mediaStuck)) onDiagnostics?.let { run ->
        TextButton(run) { Text("Run diagnostics") }
    }
    if (state.onCall && state.agentsMayHear && state.agentCount > 0) AgentsHearChip()
}

/**
 * Nobody else on the call yet: one line over your own picture, the way a
 * phone says "Ringing…", and nothing more. A two-person conversation has
 * nobody to invite, so it offers no link at all; its invitation already went
 * to the other person sealed. Any other room gets one way to send its link;
 * copying it, a new link and what a link is all live under Invite people in
 * the room's details.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AloneLine(state: RoomState, canShare: () -> Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val offerLink = state.canShareInvitation
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
    ) {
        FlowRow(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        ) {
            Text(
                text = when {
                    state.privateConversation -> "Waiting for them to join…"
                    // Your second device is not company. Saying so here is the
                    // same claim the tile makes, at the moment it would
                    // otherwise look like the room miscounted.
                    state.deviceCount > 1 -> "Only your own devices are here"
                    else -> "Nobody else is here yet"
                },
                modifier = Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (offerLink) {
                TextButton(onClick = { if (canShare()) dev.forgesworn.kithmoot.ui.share(context, state.joinUrl) }) { Text("Send link") }
            }
        }
    }
}

@Composable
private fun FaultPanel(message: String, onDiagnostics: (() -> Unit)?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(20.dp),
    ) {
        Text(
            text = "No audio or video here",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "$message Presence and chat still work.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        onDiagnostics?.let { TextButton(it) { Text("Run diagnostics") } }
    }
}

/** A visible, retryable or terminal state while ordinary room traffic is blocked. */
/** A gap or conflict in the room's epochs: it does not stop the room, so it says so once and can be put away. */
@Composable
private fun EpochTroublePanel(lines: List<String>, onDismiss: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        for (line in lines.distinct()) {
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(vertical = 2.dp),
            )
        }
        TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Got it") }
    }
}

/** Somebody the room does not know asking to come in, after a removal (kithmoot#207). */
@Composable
private fun LetInPanel(
    ask: dev.forgesworn.kithmoot.ui.LetInAsk,
    onAnswer: (String, Boolean) -> Unit,
    context: dev.forgesworn.kithmoot.ui.PreDecisionContext? = null,
    onMarkChecked: ((pubkey: String, name: String) -> Unit)? = null,
    onForgetCheck: ((pubkey: String) -> Unit)? = null,
) {
    var inspecting by remember { mutableStateOf<Boolean?>(null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "${ask.label} wants to join.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        if (context != null) {
            dev.forgesworn.kithmoot.ui.PreDecisionSummaryLines(context)
        }
        Row(modifier = Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (context != null) TextButton(onClick = { inspecting = false }) { Text("Check identity") }
            TextButton(onClick = { onAnswer(ask.participant, false) }) { Text("Decline") }
            Button(onClick = {
                if (context?.requiresConfirmation == true) inspecting = true
                else onAnswer(ask.participant, true)
            }) { Text("Let in") }
        }
    }
    inspecting?.let { confirming ->
        if (context != null) {
            dev.forgesworn.kithmoot.ui.IdentityInspectDialog(
                context = context,
                title = "Check identity before letting in",
                onDismiss = { inspecting = null },
                onMarkChecked = onMarkChecked,
                onForgetCheck = onForgetCheck,
                proceedLabel = if (confirming) "Let in anyway" else null,
                onProceed = if (confirming) ({ onAnswer(ask.participant, true) }) else null,
            )
        } else inspecting = null
    }
}

/** What a keeper's knock card says: who wants to join, as they named themselves. */
internal fun knockCardText(knock: dev.forgesworn.kithmoot.protocol.KeeperKnock): String = "${knock.name ?: "Somebody"} wants to join"

/** Somebody knocking on a keeper room's link, put to this room's admins by its keeper. */
@Composable
internal fun KnockCard(
    knock: dev.forgesworn.kithmoot.protocol.KeeperKnock,
    onAnswer: (String, Boolean) -> Unit,
    context: dev.forgesworn.kithmoot.ui.PreDecisionContext? = null,
    onMarkChecked: ((pubkey: String, name: String) -> Unit)? = null,
    onForgetCheck: ((pubkey: String) -> Unit)? = null,
) {
    var inspecting by remember { mutableStateOf<Boolean?>(null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = knockCardText(knock),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        Text(
            // A name is only what they typed; an account is what they proved.
            text = knock.participant?.let { "Signed in as ${dev.forgesworn.kithmoot.account.shortNpub(it)}" } ?: "Name not checked",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        if (context != null) {
            dev.forgesworn.kithmoot.ui.PreDecisionSummaryLines(context, showKeyProof = false)
        }
        Row(modifier = Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (context != null) TextButton(onClick = { inspecting = false }) { Text("Check identity") }
            TextButton(onClick = { onAnswer(knock.id, false) }) { Text("Not now") }
            Button(onClick = {
                if (context?.requiresConfirmation == true) inspecting = true
                else onAnswer(knock.id, true)
            }) { Text("Let in") }
        }
    }
    inspecting?.let { confirming ->
        if (context != null) {
            dev.forgesworn.kithmoot.ui.IdentityInspectDialog(
                context = context,
                title = "Check identity before letting in",
                onDismiss = { inspecting = null },
                onMarkChecked = onMarkChecked,
                onForgetCheck = onForgetCheck,
                proceedLabel = if (confirming) "Let in anyway" else null,
                onProceed = if (confirming) ({ onAnswer(knock.id, true) }) else null,
            )
        } else inspecting = null
    }
}

/** Why this device has not followed its room's move to a node yet. It stays while that is so. */
@Composable
private fun NodeFollowPanel(words: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Text(words, Modifier.padding(horizontal = 14.dp, vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium)
    }
}

internal const val LET_IN_ASKING = "Waiting for somebody in this room to let you in. You join as soon as they do."
internal const val LET_IN_WAITED = "Nobody has let you in yet. Ask again once somebody in this room is there to let you in."

@Composable
private fun RoomUpdatePanel(state: String?, detail: String?, onRetry: () -> Unit) {
    val title = when (state) {
        "removed" -> "You were removed from this room"
        "closed" -> "This room was closed"
        "ended" -> "This conference room has ended"
        "updating" -> "Updating this secure room"
        "recovery" -> "Room update needs attention"
        "letin", "letin-waited" -> "Waiting to be let in"
        else -> "This room has moved on"
    }
    val message = detail ?: when (state) {
        "removed" -> "This device was not given the successor key and cannot rejoin or publish."
        "closed" -> "The authority ended this room. This device will not rejoin or publish."
        "ended" -> "Nothing more can be sent, and relays delete what was said."
        "updating" -> "Nothing will be sent under the previous room key while Bothy retires its old schedule."
        "recovery" -> "Nothing will be sent under the previous room key. Retry when the authority and Bothy are reachable."
        "letin" -> LET_IN_ASKING
        "letin-waited" -> LET_IN_WAITED
        else -> "The room changed its key and this device cannot safely continue."
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(20.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        if (state == "updating" || state == "recovery") {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onRetry) { Text("Retry secure update") }
        }
        if (state == "letin-waited") {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onRetry) { Text("Ask again") }
        }
    }
}

/** Keep dialog composition separate from the room's many callbacks and states. */
@Composable
private fun RecordingStartDialog(
    state: RoomState,
    open: Boolean,
    onDismiss: () -> Unit,
    onStartAudioRecording: () -> Unit,
    onStartVideoRecording: (dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout,
        dev.forgesworn.kithmoot.media.recording.RecordingEndpointKey?) -> Unit,
) {
    var recordingMode by rememberSaveable(state.roomId) { mutableStateOf("audio") }
    var recordingDevice by rememberSaveable(state.roomId) { mutableStateOf<String?>(null) }
    val recordingLayout = dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout.entries.firstOrNull { it.wire == recordingMode }
    val selectedRecordingDevice = state.recordingVideoDevices.firstOrNull { "${it.key.participant}/${it.key.device}" == recordingDevice }
    if (!open) return
    AlertDialog(
        onDismissRequest = { onDismiss() },
        title = { Text("Record this call?") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Everyone in the room receives a recording notice. Audio you hear and share on this device will be included. Recording stays on this device until you choose Save or Discard; nothing is uploaded automatically. Unsaved recordings follow the original room's self-destruct settings.")
            val modes = listOf("audio" to "Audio only") + dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout.entries.map { it.wire to it.label }
            modes.forEach { (wire, label) -> Row(Modifier.fillMaxWidth().selectable(selected = recordingMode == wire,
                enabled = wire == "audio" || state.recordingVideoSupported, role = androidx.compose.ui.semantics.Role.RadioButton,
                onClick = { recordingMode = wire }), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(selected = recordingMode == wire, enabled = wire == "audio" || state.recordingVideoSupported, onClick = null)
                Text(label)
            } }
            if (!state.recordingVideoSupported) Text("Video recording is unavailable on this device. Audio only is available.")
            if (recordingLayout != null) Text("Video from compatible clients is included. Unavailable cameras and legacy clients have named placeholders; the export is independent of the tiles on your screen.")
            if (recordingLayout == dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout.SPEAKER)
                Text("The recording follows the active speaker. A new speaker takes the picture after speaking for 1.5 seconds while the current speaker is quiet.")
            if (recordingLayout == dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout.SCREEN_CAMERA) {
                Text("Choose the screen sharer's device")
                state.recordingVideoDevices.filter { it.allowed && it.recordingProfile in listOf(2, 3, 4) }.forEach { endpoint ->
                    val key = "${endpoint.key.participant}/${endpoint.key.device}"
                    Row(Modifier.fillMaxWidth().selectable(selected = recordingDevice == key, role = androidx.compose.ui.semantics.Role.RadioButton,
                        onClick = { recordingDevice = key }), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(selected = recordingDevice == key, onClick = null)
                        Column { Text(endpoint.name); Text("${shortId(endpoint.key.participant)} · device ${shortId(endpoint.key.device)}", style = MaterialTheme.typography.bodySmall) }
                    }
                }
                Text("The selected device stays pinned. If its camera or share ends, its name remains in the recording.")
            }
        } },
        confirmButton = { TextButton(enabled = (recordingLayout == null || state.recordingVideoSupported) &&
            (recordingLayout != dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout.SCREEN_CAMERA ||
            selectedRecordingDevice?.let { it.allowed && it.recordingProfile in listOf(2, 3, 4) } == true), onClick = {
            // Read the selected state at the action, rather than capturing a
            // previous composition's derived mode during rapid/accessible taps.
            val confirmedLayout = dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout.entries.firstOrNull { it.wire == recordingMode }
            val confirmedDevice = state.recordingVideoDevices.firstOrNull { "${it.key.participant}/${it.key.device}" == recordingDevice }
            onDismiss()
            if (confirmedLayout == null) onStartAudioRecording() else onStartVideoRecording(confirmedLayout, confirmedDevice?.key)
        }) { Text("Start recording") } },
        dismissButton = { TextButton(onClick = { onDismiss() }) { Text("Cancel") } },
    )
}
