package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.protocol.DisplayName
import dev.forgesworn.kithmoot.protocol.WeeklyMeeting
import dev.forgesworn.kithmoot.protocol.VeilDeviceRequest
import dev.forgesworn.kithmoot.node.NodeVeilCancelled
import dev.forgesworn.kithmoot.node.NodeVeilController
import dev.forgesworn.kithmoot.node.NodeVeilChoice
import dev.forgesworn.kithmoot.node.NodeVeilGroups
import dev.forgesworn.kithmoot.node.NodeVeilPolicy
import dev.forgesworn.kithmoot.node.NodePollHost
import dev.forgesworn.kithmoot.node.authoriseRoomDevice
import dev.forgesworn.kithmoot.session.dmPeer

import dev.forgesworn.kithmoot.protocol.verifyDeviceCredential
import dev.forgesworn.kithmoot.protocol.CredentialCheck

import dev.forgesworn.kithmoot.lab.MetadataHttp
import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.account.DmRelayLoad
import dev.forgesworn.kithmoot.account.ListLookup
import dev.forgesworn.kithmoot.account.PROFILE_NOT_CONFIRMED
import dev.forgesworn.kithmoot.account.ProfileBaseResult
import dev.forgesworn.kithmoot.account.RelayListCheck
import dev.forgesworn.kithmoot.account.RelayListOutcome
import dev.forgesworn.kithmoot.account.classifyList
import dev.forgesworn.kithmoot.account.dmRelayLoad
import dev.forgesworn.kithmoot.account.dmRelaysCanSave
import dev.forgesworn.kithmoot.account.mergedDmRelayTags
import dev.forgesworn.kithmoot.account.profilePublishRefusal
import dev.forgesworn.kithmoot.account.publishRelayList
import dev.forgesworn.kithmoot.account.publishedRelayList
import dev.forgesworn.kithmoot.account.resolveProfileBase
import dev.forgesworn.kithmoot.account.ChatGroupEdit
import dev.forgesworn.kithmoot.account.ChatGroupSync
import dev.forgesworn.kithmoot.account.ChatLayout
import dev.forgesworn.kithmoot.account.ImportChatPins
import dev.forgesworn.kithmoot.storage.AccountSettingsVault
import dev.forgesworn.kithmoot.account.AccountNetworkServices
import dev.forgesworn.kithmoot.account.NOSTR_MODE_REQUIRED
import dev.forgesworn.kithmoot.account.SignetContactDirectory
import dev.forgesworn.kithmoot.account.SignetDirectoryView
import dev.forgesworn.kithmoot.account.ContactsRelay
import dev.forgesworn.kithmoot.account.ContactInbox
import dev.forgesworn.kithmoot.account.ContactInboxView
import dev.forgesworn.kithmoot.account.ContactInvitation
import dev.forgesworn.kithmoot.storage.ContactAccountVault

import dev.forgesworn.kithmoot.protocol.canonicalRelayUrl
import dev.forgesworn.kithmoot.protocol.isSafeRoomRelayUrl
import dev.forgesworn.kithmoot.protocol.MAX_INVITATION_RELAYS
import dev.forgesworn.kithmoot.epoch.NativeKeeperCreation
import dev.forgesworn.kithmoot.epoch.NativeKeeperEntry
import dev.forgesworn.kithmoot.epoch.NativeKeeperController
import dev.forgesworn.kithmoot.epoch.NativeHostingState
import dev.forgesworn.kithmoot.epoch.NativeHostingStatus
import dev.forgesworn.kithmoot.epoch.NativeHostingLifecycle
import dev.forgesworn.kithmoot.epoch.NativeKeeperEndpoints
import dev.forgesworn.kithmoot.storage.NativeKeeperVault
import dev.forgesworn.kithmoot.storage.ConversationHistory
import dev.forgesworn.kithmoot.storage.SavedConversation
import dev.forgesworn.kithmoot.storage.keepsConversation
import dev.forgesworn.kithmoot.session.MessageRef
import dev.forgesworn.kithmoot.session.BroadcastGuestNotice
import dev.forgesworn.kithmoot.session.BroadcastProducerNotice
import dev.forgesworn.kithmoot.media.broadcast.ProgrammeReceiver
import dev.forgesworn.kithmoot.media.recording.RecordingOrigin
import dev.forgesworn.kithmoot.media.recording.RecordingVideoKey
import dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout
import dev.forgesworn.kithmoot.media.recording.RecordingVideoPlan
import dev.forgesworn.kithmoot.session.RoomBroadcastGuest
import dev.forgesworn.kithmoot.storage.NativeRoomCreation
import dev.forgesworn.kithmoot.storage.RoomRekeyVault

import android.util.Log
import dev.forgesworn.kithmoot.protocol.decodeLivePersistentDescriptor
import dev.forgesworn.kithmoot.session.withLivePersistentRoomAdmission
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.service.RoomRouteTransitions
import dev.forgesworn.kithmoot.discovery.BoxDiscovery
import dev.forgesworn.kithmoot.discovery.BoxRelayReader
import dev.forgesworn.kithmoot.session.ChatAttachment
import dev.forgesworn.kithmoot.session.ChatArtwork
import dev.forgesworn.kithmoot.session.resolveCatalogueArtwork
import dev.forgesworn.kithmoot.session.artworkFallback
import dev.forgesworn.kithmoot.session.MAX_CHAT_TEXT_LENGTH
import dev.forgesworn.kithmoot.session.GroupFileSource
import dev.forgesworn.kithmoot.session.fetchBothyAttachment
import dev.forgesworn.kithmoot.session.privateBothyLocation
import dev.forgesworn.kithmoot.session.bothyFileOrigin
import dev.forgesworn.kithmoot.session.deleteBothyAttachment
import dev.forgesworn.kithmoot.session.MAX_BOTHY_FILE_BYTES
import dev.forgesworn.kithmoot.session.uploadBothyAttachment
import dev.forgesworn.kithmoot.storage.PrivateBothyFileVault
import dev.forgesworn.kithmoot.session.SealedFile
import dev.forgesworn.kithmoot.session.SealedMedia
import dev.forgesworn.kithmoot.session.fileTransferHttp
import dev.forgesworn.kithmoot.session.sealPrivatePickedFile
import dev.forgesworn.kithmoot.session.sealCleanedFile
import dev.forgesworn.kithmoot.media.privacy.LocalAttachmentCleaner
import dev.forgesworn.kithmoot.session.uploadFileMedia
import dev.forgesworn.kithmoot.session.MEDIA_STORAGE_PREFERENCES
import dev.forgesworn.kithmoot.session.chatTextNeedsDocument
import dev.forgesworn.kithmoot.session.longChatPreviewBody
import dev.forgesworn.kithmoot.session.longChatRefusal
import dev.forgesworn.kithmoot.session.rememberedMediaStorage
import dev.forgesworn.kithmoot.session.sealLongChatDocument
import dev.forgesworn.kithmoot.session.chosenMediaStorage
import dev.forgesworn.kithmoot.session.mediaAuthorisation
import dev.forgesworn.kithmoot.session.uploadMedia
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.currentCoroutineContext
import dev.forgesworn.kithmoot.session.RoomWork
import dev.forgesworn.kithmoot.session.RoomMix
import dev.forgesworn.kithmoot.protocol.CallStudioControl
import dev.forgesworn.kithmoot.protocol.CallStudioMixScope
import dev.forgesworn.kithmoot.session.AssignmentSnapshot
import dev.forgesworn.kithmoot.session.AvailableAssignmentAction
import dev.forgesworn.kithmoot.storage.AssignmentVault

import dev.forgesworn.kithmoot.protocol.CardResult
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.KIND_DM_RELAYS
import dev.forgesworn.kithmoot.protocol.NodeRooms
import dev.forgesworn.kithmoot.protocol.RoomPolicy
import dev.forgesworn.kithmoot.protocol.canonicalRoomRelayUrl
import dev.forgesworn.kithmoot.protocol.canonicalStandaloneRoomServer
import dev.forgesworn.kithmoot.protocol.dmRelayListTags
import dev.forgesworn.kithmoot.protocol.latestDmRelayList
import dev.forgesworn.kithmoot.protocol.relaysForPrivateConversation
import dev.forgesworn.kithmoot.protocol.ContactCardBuilder
import dev.forgesworn.kithmoot.protocol.ContactCards
import dev.forgesworn.kithmoot.protocol.Lane
import dev.forgesworn.kithmoot.protocol.laneOfRelayUrl
import dev.forgesworn.kithmoot.protocol.laneOfRelays
import dev.forgesworn.kithmoot.protocol.RoomRelaysRecord
import dev.forgesworn.kithmoot.protocol.RoomNameRecord
import dev.forgesworn.kithmoot.protocol.peekRekeyEpoch
import dev.forgesworn.kithmoot.protocol.readRekeyEvidence
import dev.forgesworn.kithmoot.protocol.KIND_ROOM_REKEY
import dev.forgesworn.kithmoot.protocol.invitationRelaysFrom
import dev.forgesworn.kithmoot.storage.ContactBook
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import dev.forgesworn.kithmoot.ui.room.PublicProfile
import dev.forgesworn.kithmoot.ui.room.decodePublicProfile

import android.app.Application
import android.content.Intent
import dev.forgesworn.kithmoot.account.AccountSession
import dev.forgesworn.kithmoot.account.ProjectRoomBrand
import dev.forgesworn.kithmoot.protocol.ProjectReference
import dev.forgesworn.kithmoot.account.ProfileMetadata
import dev.forgesworn.kithmoot.account.checkedSignedEvent
import dev.forgesworn.kithmoot.relay.RelayChoice
import dev.forgesworn.kithmoot.relay.RelaySelection
import dev.forgesworn.kithmoot.relay.RelayHealth
import dev.forgesworn.kithmoot.relay.RoomRelays
import dev.forgesworn.kithmoot.relay.combinedRelayHealth
import dev.forgesworn.kithmoot.account.AccountRoom
import dev.forgesworn.kithmoot.account.AccountRoomOwner
import dev.forgesworn.kithmoot.account.RoomBookmarks
import dev.forgesworn.kithmoot.account.RoomBookmarkSnapshot
import dev.forgesworn.kithmoot.account.RoomBookmarkFailure
import dev.forgesworn.kithmoot.account.learnBookmarkLifetime
import dev.forgesworn.kithmoot.account.SyncedGroup
import dev.forgesworn.kithmoot.account.syncedGroup
import dev.forgesworn.kithmoot.storage.RoomBookmarkVault
import dev.forgesworn.kithmoot.account.ProjectLogoEditHeads
import dev.forgesworn.kithmoot.account.SharedProjects
import dev.forgesworn.kithmoot.account.ProjectAccountSnapshot
import dev.forgesworn.kithmoot.account.ProjectRoomChoice
import dev.forgesworn.kithmoot.account.selectedProjectRoom
import dev.forgesworn.kithmoot.account.checkProjectRoomAdmission
import dev.forgesworn.kithmoot.protocol.SharedProject
import dev.forgesworn.kithmoot.storage.ProjectVault
import dev.forgesworn.kithmoot.account.BunkerPointer
import dev.forgesworn.kithmoot.account.BunkerSigner
import dev.forgesworn.kithmoot.account.InstalledSigner
import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.account.AccountWriteHold
import dev.forgesworn.kithmoot.account.Nip46Client
import dev.forgesworn.kithmoot.account.Nip55Bridge
import dev.forgesworn.kithmoot.account.Nip55Signer
import dev.forgesworn.kithmoot.account.mySignetOnDevice
import dev.forgesworn.kithmoot.account.RendezvousProvisionSigner
import dev.forgesworn.kithmoot.account.withProvisionTransportKey
import dev.forgesworn.kithmoot.account.NostrAccount
import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.account.SignerException
import dev.forgesworn.kithmoot.account.npubOf
import dev.forgesworn.kithmoot.account.SignetSignIn
import dev.forgesworn.kithmoot.account.installedSigners
import dev.forgesworn.kithmoot.account.openAccount
import dev.forgesworn.kithmoot.account.requireSameRetainedAccount
import dev.forgesworn.kithmoot.account.shortNpub
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.service.DeliveryCandidate
import dev.forgesworn.kithmoot.service.credentialRefreshes
import dev.forgesworn.kithmoot.cadence.CadenceClient
import dev.forgesworn.kithmoot.cadence.CadenceLeaseVault
import dev.forgesworn.kithmoot.cadence.CadenceOwnership
import dev.forgesworn.kithmoot.cadence.CadenceRenewal
import dev.forgesworn.kithmoot.cadence.CadenceRoomTransport
import dev.forgesworn.kithmoot.cadence.CadenceSchedule
import dev.forgesworn.kithmoot.cadence.CadenceScopeKey
import dev.forgesworn.kithmoot.cadence.StoredCadenceLease
import dev.forgesworn.kithmoot.epoch.CadenceEpochCoordinate
import dev.forgesworn.kithmoot.epoch.EpochPhase
import dev.forgesworn.kithmoot.epoch.activeEpochFor
import dev.forgesworn.kithmoot.epoch.EpochVault
import dev.forgesworn.kithmoot.epoch.EpochRecoveryResponder
import dev.forgesworn.kithmoot.epoch.MemberEpochResponder
import dev.forgesworn.kithmoot.epoch.asDesk
import dev.forgesworn.kithmoot.epoch.StoredRoomEpoch
import dev.forgesworn.kithmoot.storage.RoomRecoveryException
import dev.forgesworn.kithmoot.storage.RoomStorageException
import dev.forgesworn.kithmoot.storage.SavedRoom
import dev.forgesworn.kithmoot.storage.SavedRoomSummary
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import dev.forgesworn.kithmoot.session.epochTroubleLines
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CompletableFuture
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.CircleGrantStatus
import dev.forgesworn.kithmoot.protocol.CircleGrantTerms
import dev.forgesworn.kithmoot.protocol.KIND_CIRCLE_EVENT_GRANT
import dev.forgesworn.kithmoot.protocol.KIND_ROSTER
import dev.forgesworn.kithmoot.protocol.RosterEntry
import dev.forgesworn.kithmoot.protocol.encodeRosterEvent
import dev.forgesworn.kithmoot.media.CallVolume
import dev.forgesworn.kithmoot.media.effects.BackgroundChoice
import dev.forgesworn.kithmoot.media.effects.BackgroundPreference
import dev.forgesworn.kithmoot.media.effects.FacePrivacyMode
import dev.forgesworn.kithmoot.media.effects.SeaScene
import dev.forgesworn.kithmoot.media.effects.SharedPreferencesBackgroundStore
import dev.forgesworn.kithmoot.media.LocalMedia
import dev.forgesworn.kithmoot.media.ScreenShareRedaction
import dev.forgesworn.kithmoot.media.LocalTrack
import dev.forgesworn.kithmoot.media.SharedPreferencesVolumeStore
import dev.forgesworn.kithmoot.media.WebRtcEngine
import dev.forgesworn.kithmoot.media.diagnosticId
import dev.forgesworn.kithmoot.media.resolveRemoteByRole
import dev.forgesworn.kithmoot.media.roleKey
import dev.forgesworn.kithmoot.media.remoteAudioPlayback
import dev.forgesworn.kithmoot.media.shouldPlayRemoteAudio
import dev.forgesworn.kithmoot.protocol.JoinUrlException
import dev.forgesworn.kithmoot.protocol.InvitationPayload
import dev.forgesworn.kithmoot.protocol.encodePersistentInvitation
import dev.forgesworn.kithmoot.session.requestPersistentAdmission
import dev.forgesworn.kithmoot.session.RetiredInvitationException
import dev.forgesworn.kithmoot.session.GroupInvitationException
import dev.forgesworn.kithmoot.session.INVITATION_NOT_FOUND
import dev.forgesworn.kithmoot.session.MissingGroupInvitationException
import dev.forgesworn.kithmoot.session.isMissingInvitation
import dev.forgesworn.kithmoot.session.linkOnlyRelays
import dev.forgesworn.kithmoot.session.widerInvitationRelays
import dev.forgesworn.kithmoot.protocol.KindredTier
import dev.forgesworn.kithmoot.protocol.KIND_INVITATION_GRANT
import dev.forgesworn.kithmoot.protocol.KIND_INVITATION_REQUEST
import dev.forgesworn.kithmoot.protocol.KIND_INVITATION_RETIREMENT
import dev.forgesworn.kithmoot.protocol.RoomAdmission
import dev.forgesworn.kithmoot.protocol.CallMembership
import dev.forgesworn.kithmoot.protocol.Room
import dev.forgesworn.kithmoot.protocol.EpochKeys
import dev.forgesworn.kithmoot.protocol.RekeyNotice
import dev.forgesworn.kithmoot.protocol.RoomEpoch
import dev.forgesworn.kithmoot.protocol.RoomInvitationHost
import dev.forgesworn.kithmoot.protocol.OwnerApprovedRoomEpoch
import dev.forgesworn.kithmoot.protocol.createRoomInvitation
import dev.forgesworn.kithmoot.protocol.decodeRoomAdmissionGrant
import dev.forgesworn.kithmoot.protocol.decodeInvitationRequest
import dev.forgesworn.kithmoot.protocol.decodeInvitationRetirement
import dev.forgesworn.kithmoot.protocol.decodeInvitationUrl
import dev.forgesworn.kithmoot.protocol.decodeJoinUrl
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.protocol.deriveEpoch
import dev.forgesworn.kithmoot.protocol.deriveInvitationId
import dev.forgesworn.kithmoot.protocol.encodeInvitationGrant
import dev.forgesworn.kithmoot.protocol.encodeInvitationRequest
import dev.forgesworn.kithmoot.protocol.encodeInvitationRetirement
import dev.forgesworn.kithmoot.protocol.encodeInvitationUrl
import dev.forgesworn.kithmoot.protocol.encodeJoinUrl
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.OkHttpRelaySockets
import dev.forgesworn.kithmoot.relay.RelayPool
import dev.forgesworn.kithmoot.relay.LinkConsent
import dev.forgesworn.kithmoot.relay.LinkConsentState
import dev.forgesworn.kithmoot.relay.CircleGrantPlan
import dev.forgesworn.kithmoot.relay.LinkRelayAddress
import dev.forgesworn.kithmoot.relay.Nip77Reconciliation
import dev.forgesworn.kithmoot.relay.Nip77OfferArchive
import dev.forgesworn.kithmoot.relay.HybridRelaySockets
import dev.forgesworn.kithmoot.relay.ActiveLinkRoute
import dev.forgesworn.kithmoot.relay.RelayAuthenticator
import dev.forgesworn.kithmoot.relay.RelayAuthenticatorProvider
import dev.forgesworn.kithmoot.relay.RelaySocketFactory
import dev.forgesworn.kithmoot.relay.OrbotTorRelaySockets
import dev.forgesworn.kithmoot.relay.RelayPolicy
import dev.forgesworn.kithmoot.relay.TorCarrierTimings
import dev.forgesworn.kithmoot.relay.TorOnlyRelayUrls
import dev.forgesworn.kithmoot.protocol.BothyPairing
import dev.forgesworn.kithmoot.service.CallMicrophoneService
import dev.forgesworn.kithmoot.service.ScreenShareService
import dev.forgesworn.kithmoot.session.ChatMessage
import dev.forgesworn.kithmoot.session.KIND_CHAT
import dev.forgesworn.kithmoot.session.deriveChatChannel
import dev.forgesworn.kithmoot.session.ChatPoll
import dev.forgesworn.kithmoot.session.ChatReaction
import dev.forgesworn.kithmoot.session.OpenedInvitation
import dev.forgesworn.kithmoot.session.classifyOpenedInvite
import dev.forgesworn.kithmoot.session.refusedInvitationReason
import dev.forgesworn.kithmoot.session.dmPolicy
import dev.forgesworn.kithmoot.session.invitePeer
import dev.forgesworn.kithmoot.session.isDmPolicy
import dev.forgesworn.kithmoot.session.openInvite
import dev.forgesworn.kithmoot.session.sealInvite
import dev.forgesworn.kithmoot.session.roomInviteText
import dev.forgesworn.kithmoot.session.WebAppAddress
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import dev.forgesworn.kithmoot.session.RoomIdentity
import dev.forgesworn.kithmoot.session.RoomSession
import dev.forgesworn.kithmoot.session.RoomChatForwarder
import dev.forgesworn.kithmoot.session.RoomForwardingBinding
import dev.forgesworn.kithmoot.storage.RoomSharingVault
import dev.forgesworn.kithmoot.session.EpochGateResult
import dev.forgesworn.kithmoot.session.observeCircleGuestDevices
import dev.forgesworn.kithmoot.session.QuietTransport
import dev.forgesworn.kithmoot.session.ConferenceLength
import dev.forgesworn.kithmoot.session.NewRoomCallMode
import dev.forgesworn.kithmoot.session.conferenceEndedMessage
import dev.forgesworn.kithmoot.protocol.conferenceEnded
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.BoxCadence
import dev.forgesworn.kithmoot.protocol.CadenceLeaseOptions
import dev.forgesworn.kithmoot.protocol.CadenceScope
import dev.forgesworn.kithmoot.protocol.DeadDrop
import dev.forgesworn.kithmoot.protocol.QuietKeys
import dev.forgesworn.kithmoot.protocol.RENDEZVOUS_PROVISION_MAX_SECONDS
import dev.forgesworn.kithmoot.protocol.RendezvousProvisionExpect
import dev.forgesworn.kithmoot.account.RendezvousVaultResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import dev.forgesworn.kithmoot.session.mediaAudience
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.session.callsOf
import dev.forgesworn.kithmoot.session.starter
import dev.forgesworn.kithmoot.session.SecondaryIdentity
import dev.forgesworn.kithmoot.session.decodeInvitationPairingLink
import dev.forgesworn.kithmoot.session.decodePairingLink
import dev.forgesworn.kithmoot.session.encodeInvitationPairingLink
import dev.forgesworn.kithmoot.session.encodePairingLink
import dev.forgesworn.kithmoot.ui.room.ParticipantTile
import dev.forgesworn.kithmoot.ui.room.MicrophoneAction
import dev.forgesworn.kithmoot.ui.room.buildTiles
import dev.forgesworn.kithmoot.ui.room.microphoneAction
import dev.forgesworn.kithmoot.ui.room.JoinDecision
import dev.forgesworn.kithmoot.ui.room.SingleBuild
import dev.forgesworn.kithmoot.ui.room.joinDecision
import dev.forgesworn.kithmoot.ui.room.callToDeclare
import dev.forgesworn.kithmoot.epoch.pastEpochsFor
import dev.forgesworn.kithmoot.ui.room.mediaMissingNote
import dev.forgesworn.kithmoot.ui.room.relayMissingNote
import dev.forgesworn.kithmoot.ui.room.LiveMark
import dev.forgesworn.kithmoot.ui.room.MarkAuthor
import dev.forgesworn.kithmoot.ui.room.ShareMarks
import dev.forgesworn.kithmoot.ui.room.shortId
import dev.forgesworn.kithmoot.ui.room.roomLane
import dev.forgesworn.kithmoot.ui.start.hasOwnName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import dev.forgesworn.kithmoot.protocol.MeetingPolicy
import dev.forgesworn.kithmoot.protocol.RecordingView
import dev.forgesworn.kithmoot.protocol.RecordingCaptureNotice
import dev.forgesworn.kithmoot.protocol.meetingAllows
import dev.forgesworn.kithmoot.protocol.meetingGated
import dev.forgesworn.kithmoot.session.MeetingNews
import dev.forgesworn.kithmoot.session.MeetingSnapshot
import org.webrtc.AudioTrack
import org.webrtc.EglBase
import org.webrtc.PeerConnection
import org.webrtc.VideoTrack

/** Which screen the app is on. Two screens; a navigation library would be scaffolding. */
enum class Stage { START, ROOM }

/** Recheck after entry exclusion: the sign-out request must still target this session. */
internal fun signOutStillTargets(requested: Any?, current: Any?, stage: Stage, roomOpen: Boolean): Boolean =
    stage == Stage.START && !roomOpen && requested === current

/** The signed-in Nostr account as the start screen shows it. */
data class AccountView(
    val pubkey: String,
    val npub: String,
    val short: String,
    /** `nip55`, `bunker` or `local`. */
    val method: String,
    /** The signer app's name, for a NIP-55 account. */
    val signerLabel: String? = null,
    val profile: PublicProfile? = null,
    val name: String? = null,
    val personaLabel: String? = null,
) {
    val shownName: String get() = profile?.name ?: name ?: short
    val personaName: String get() = personaLabel ?: shownName
}

internal fun StartState.invitationAlertAccount(): String? = account?.pubkey?.takeIf {
    account?.method == "nip55" && accountNetworkMode == AccountNetworkMode.NOSTR && !anonymousMode
}

/** Public state only; the child scalar is never part of Compose state. */
data class RendezvousView(
    val activeIndex: Long? = null,
    val busy: Boolean = false,
    val message: String? = null,
)

data class OfflineRoomView(val room: String, val name: String, val participant: String, val account: String?, val epoch: Int,
    val expires: Long, val history: SavedConversation)

data class StartState(
    val offlineRoom: OfflineRoomView? = null,
    val signetContacts: SignetDirectoryView = SignetDirectoryView(),
    val contactInbox: ContactInboxView = ContactInboxView(),
    val nostrPeople: dev.forgesworn.kithmoot.account.NostrPeopleView = dev.forgesworn.kithmoot.account.NostrPeopleView(),
    /** Who this account blocked on this phone, newest first (account/DeviceBlocks.kt). */
    val blockedHere: List<dev.forgesworn.kithmoot.account.DeviceBlock> = emptyList(),
    val contactPairingUri: String? = null,
    val contactPairingCode: String? = null,
    val contactsBusy: Boolean = false,
    val contactsError: String? = null,
    val unfinishedNativeRoom: SavedRoomSummary? = null,
    val roomBookmarks: RoomBookmarkSnapshot = RoomBookmarkSnapshot(),
    val chatLayout: ChatLayout = ChatLayout(),
    val roomSyncBusy: Boolean = false,
    val roomSyncError: String? = null,
    val sprySyncStatus: String = "",
    val sprySyncAvailable: Boolean = false,
    val projects: ProjectAccountSnapshot = ProjectAccountSnapshot(),
    val projectsBusy: Boolean = false,
    val projectError: String? = null,
    val webAppAddress: String = WebAppAddress.DEFAULT_ORIGIN,
    val joinUrl: String = "",
    val relays: String = DEFAULT_RELAYS.joinToString("\n"),
    val relayChoices: List<RelayChoice> = emptyList(),
    val relayHealth: Map<String, RelayHealth> = emptyMap(),
    /** Explicit foreground room AUTH grants; never persisted or put in links. */
    val roomRelayAuthentication: Set<String> = emptySet(),
    val relayAuthenticationEpoch: Long = 0,
    val profileMetadata: JsonObject? = null,
    val profileBaseId: String? = null,
    val profileBaseAt: Long = 0,
    val profileBusy: Boolean = false,
    val profileMessage: String? = null,
    /** The account's own DM relay list (NIP-17, kind 10050) as last looked up
     *  or saved; null until looked up. */
    val dmRelays: List<String>? = null,
    /** The found inbox list's tags that are not `relay` tags, and its time: kept when it is replaced. */
    val dmRelayOtherTags: List<List<String>> = emptyList(),
    val dmRelayBaseAt: Long = 0,
    /** Set when the inbox relay list could not be looked up: the page says so and keeps Save off. */
    val dmRelaysFailed: Boolean = false,
    /** The kind 0 tags of the profile an edit starts from, carried into the edit. */
    val profileBaseTags: List<List<String>> = emptyList(),
    /** Where the check of the published kind 10002 stands before Publish is offered. */
    val relayListCheck: dev.forgesworn.kithmoot.account.RelayListCheck = dev.forgesworn.kithmoot.account.RelayListCheck.Idle,
    /** A constrained room profile: new local identity, onion relays and Orbot only. */
    val anonymousMode: Boolean = false,
    val busy: Boolean = false,
    /** A room has been opening for [STOP_OPENING_AFTER_MS]: offer the way out. */
    val canStopOpening: Boolean = false,
    /** "Opening Wednesday standup…" while a tapped room opens, so a slow
     *  relay never looks like a tap that did nothing. */
    val opening: String? = null,
    val error: String? = null,
    val notice: String? = null,
    /** Rooms that self-destructed on this device, newest first: one greyed row
     *  each, naming none, until dismissed or seven days pass. */
    val destructTombstones: List<dev.forgesworn.kithmoot.storage.DestructTombstone> = emptyList(),
    val roomName: String = "",
    val persistentGroup: Boolean = true,
    /** How long a new room runs: Never, or a conference room that ends and is wiped from relays. */
    val conferenceLength: ConferenceLength = ConferenceLength.NEVER,
    val roomDurationSeconds: Int = 7200,
    /** When a room with an end ends: self-destruct (owner decision D1, the
     *  default) or keep a read-only copy. Offered only for a room with an end:
     *  this phone cannot end a room early, so it never makes a room with no end
     *  that could only be destroyed from another device. */
    val roomDestruct: Boolean = true,
    val loadingRooms: Boolean = true,
    val storageError: Boolean = false,
    val savedRooms: List<SavedRoomSummary> = emptyList(),
    /** Locally retained authenticated message times, scoped to the selected account. */
    val latestMessageTimes: Map<String, Long> = emptyMap(),
    /** Messages from other people each saved room holds unread, from the same
     *  local inbox the notifications count; rooms with none are absent. */
    val unreadCounts: Map<String, Int> = emptyMap(),
    /** Saved rooms with an unread message that mentions this person. */
    val mentionedRooms: Set<String> = emptySet(),
    /** Rooms muted on this phone, for a timed mute or because they are set to
     *  Nothing: a bell-off glyph and a grey count, and out of the Chats count. */
    val mutedRooms: Map<String, dev.forgesworn.kithmoot.notifications.RoomMute> = emptyMap(),
    /** The signed-in account's public follow list (kind 3, newest wins), memory
     *  only: null until People has looked it up, and never looked up while
     *  public profiles are switched off. */
    val follows: List<String>? = null,
    val followsLoading: Boolean = false,
    /** The follow list could not be looked up (no relay answered); People offers Try again. */
    val followsError: String? = null,
    /** Public profiles of the people People shows, restored locally and refreshed a screenful at a time. */
    val followProfiles: Map<String, PublicProfile> = emptyMap(),
    /** The contact book (cards kept on this phone), for People; the same rows a room's cards sheet shows. */
    val contactCards: List<ContactRow> = emptyList(),
    /** The last word on a card added or made from People. */
    val contactCardStatus: String? = null,
    /** The signed-in account's own card as a link, made from People. */
    val myAccountCard: String? = null,
    val linkConnectedRooms: Set<String> = emptySet(),
    val standaloneWokConnectedRooms: Set<String> = emptySet(),
    /** Rooms where this account issued live guest grants and may revoke them without leaving Bothy. */
    val linkGrantOwnerRooms: Set<String> = emptySet(),
    /** Signed in as this person; every room from here is joined as them. */
    val account: AccountView? = null,
    val personas: List<AccountView> = emptyList(),
    /** Present only for a NIP-46 account whose device-held recipient key may receive a Vennel child. */
    val rendezvous: RendezvousView? = null,
    /** A release build retained this debug-preview identity and needs the same account from an external signer. */
    val retainedAccount: AccountView? = null,
    val savedSignerUnavailable: Boolean = false,
    /** A sign-in is under way: the signer app is up, the bunker is being reached, or Signet has the browser. */
    val signingIn: Boolean = false,
    val signInError: String? = null,
    /** Signer apps found on this phone, by name. */
    val signers: List<InstalledSigner> = emptyList(),
    /** A contact card opened as a link: offered, and kept only on a press. */
    val cardOffer: CardOffer? = null,
    /** Relays marked by hand as boxes of the person's circle, one per line:
     *  a box's drop tier fronted as wss:// and named to them by its keeper.
     *  Saved on the phone; a contact card's boxes join them without being saved. */
    val circleBoxes: String = "",
    /** Whether public Nostr profiles (names, pictures) are looked up and shown. Device-wide; Settings reads it with no room open. */
    val accountNetworkMode: AccountNetworkMode = AccountNetworkMode.NOSTR,
    val accountNetworkError: String? = null,
    val publicProfiles: Boolean = true,
    /** Verified kind-0 decoration for private conversation peers, memory only. */
    val privateChatProfiles: Map<String, PublicProfile> = emptyMap(),
    /** Whether the person's own camera is shown mirrored. Device-wide, like [publicProfiles]. */
    val mirrorSelf: Boolean = true,
    /** Settings › Privacy › Hide my IP address on calls: calls go through the relay only. Device-wide, off by default. */
    val hideIpOnCalls: Boolean = false,
    val requireFleetwing: Boolean = false,
    val prioritiseSpeech: Boolean = true,
    /** Settings › Privacy › Confirm when messages reach this device: delivery receipts. Device-wide, on by default. */
    val sendDeliveryReceipts: Boolean = true,
    /** Settings › Privacy › Where files go: this device's choice, and where a file picked now would go. */
    val files: FileChoice = FileChoice(),
)

/** How often ForgeSworn's default relay login is renewed: well inside its hour, as the web's ICE_REFRESH_MS. */
internal const val DEFAULT_TURN_REFRESH_MS = 40 * 60 * 1000L

private const val REQUIRE_FLEETWING = "requireFleetwingV1"
private const val FLEETWING_REOPEN = "Leave and reopen the room to use the new Fleetwing setting. An open call keeps its current setting."
/** The display preference behind [StartState.hideIpOnCalls]. */
internal const val HIDE_IP_ON_CALLS = "hideIpOnCalls"
private const val PRIORITISE_SPEECH = "prioritiseSpeech"

/** The display preference behind [StartState.sendDeliveryReceipts]: the web's `kithmoot.delivery-receipts.v1`. */
internal const val SEND_DELIVERY_RECEIPTS = "sendDeliveryReceipts"

/**
 * Why calls cannot start in a room while Hide my IP address on calls is on: the room has no relay. The web's
 * `RELAY_ONLY_NO_RELAY`, naming Android's own setting and where it is. Not its "ask the room owner for a
 * relay-enabled link": Android cannot read a room's own call servers from its link yet.
 */
internal const val HIDE_IP_NO_RELAY = "This room has no usable TURN relay. Set up a relay in Settings › Calls › Relay server, or ask the room owner to check theirs. You can keep “Hide my IP address on calls” on."

internal fun privateChatProfileScope(state: StartState): Pair<String?, List<String>> {
    val offline = state.savedRooms.filter { !it.route.internet }.map { it.id }.toSet()
    return state.account?.pubkey to if (!state.publicProfiles) emptyList() else
        dev.forgesworn.kithmoot.ui.start.mergeRooms(state.savedRooms, state.roomBookmarks.rooms,
            state.account != null, state.account?.pubkey).filterNot { it.id in offline }
            .mapNotNull { it.privatePeer }.distinct().sorted().take(500)
}

/** A contact card met at the door, before anything is kept. */
data class CardOffer(
    val link: String,
    val name: String?,
    val boxes: Int,
    /** Set once the card has been added; the offer then reads as done. */
    val added: Boolean = false,
)

/** One contact, as the cards sheet lists it. */
data class ContactBoxRow(val p: String, val revision: String, val description: String, val checking: Boolean)

data class ContactRow(
    val p: String,
    val npub: String,
    val name: String?,
    /** One line per box: its relays and whether it is dialled on the card's endorsement or a refreshed address. */
    val boxes: List<ContactBoxRow>,
    val expires: Long,
)

/** "<who> renamed the room to “<name>”", at the time the rename was sent. */
/** What joining a recorded call was asked for, carried out on a yes. */
enum class RecordingConsent { JOIN, JOIN_WITH_MIC, JOIN_WITHOUT_AUDIO, MICROPHONE, CAMERA }

/** A declined mic permission still allows listening. Only an explicit quiet join silences both. */
enum class CallJoinAudio(val consent: RecordingConsent) {
    WITH_MIC(RecordingConsent.JOIN_WITH_MIC),
    LISTEN(RecordingConsent.JOIN),
    WITHOUT_AUDIO(RecordingConsent.JOIN_WITHOUT_AUDIO),
}

/** Said wherever a control is locked, the same way every time. */
const val MEETING_LOCKED = "This call is in meeting mode: only speakers can use a microphone, camera or screen share. Raise your hand to ask to speak."

data class RoomNote(val id: String, val participant: String, val name: String, val sentAt: Long)

/** The chat's line for a rename read for the first time: once per rename,
 *  never for a carried copy, and only in the room it was read in. */
internal fun RoomState.withRenameRead(roomId: String, rename: RoomNameRecord): RoomState {
    val by = rename.by ?: return this
    if (privateConversation || this.roomId != roomId || roomNotes.any { it.id == rename.id }) return this
    return copy(roomNotes = (roomNotes + RoomNote(rename.id, by, rename.name, rename.sentAt)).takeLast(50))
}

/** The open room's title follows its shared name. */
internal fun RoomState.withSharedName(roomId: String, shared: RoomNameRecord): RoomState =
    if (privateConversation || this.roomId != roomId || name == shared.name) this else copy(name = shared.name)

/**
 * The room as a secure update moves it: [state] is [RoomEpochState.Active] or
 * [RoomEpochState.Updating]; any other leaves it as it is.
 *
 * A scheduled turn of the key removed nobody, so it is not announced: the room moves on with
 * no line either side of it, as the web client's does. Without a Bothy schedule the move is a
 * local write and over at once, so there is nothing to show. With one it waits on Bothy and can
 * stall, and the update panel is what holds the retry, so even a scheduled turn shows it then.
 */
internal fun RoomState.withEpochProgress(state: dev.forgesworn.kithmoot.session.RoomEpochState): RoomState = when (state) {
    is dev.forgesworn.kithmoot.session.RoomEpochState.Active ->
        // A scheduled turn that did show the panel, waiting on Bothy, says it is done too.
        copy(movedOn = null, roomUpdate = null, notice = if (state.epoch > 0 && (!state.scheduled || roomUpdate == "updating")) "Secure room update complete." else notice)
    is dev.forgesworn.kithmoot.session.RoomEpochState.Updating ->
        if (state.scheduled && cadence == null) this
        else copy(movedOn = state.epoch, roomUpdate = "updating", notice = if (cadence != null) "Secure room update is waiting for Bothy to retire the old schedule." else "Secure room update in progress.")
    else -> this
}

/** Somebody asking to be let into the room: their participant key, and how to name them. */
data class LetInAsk(val participant: String, val label: String)

enum class BroadcastOutputState { PREPARING, CONNECTING, SENDING }

data class RoomState(
    val nodeHosted: dev.forgesworn.kithmoot.node.NodeHostedRoomView? = null,
    /** This room is muted on this phone: its header says until when. */
    val mute: dev.forgesworn.kithmoot.notifications.RoomMute? = null,
    val notificationChatRequest: Int = 0,
    /** Bumped to bring the room to its call view: an answered call opens there. */
    val callViewRequest: Int = 0,
    val roomId: String = "",
    val name: String = "",
    /** The current room permission for this signed-in account on this phone. */
    val roomAccessExpiresAt: Long? = null,
    val renewingRoomAccess: Boolean = false,
    val logo: dev.forgesworn.kithmoot.protocol.LogoImage? = null,
    /** Display context only; never room admission or task authority. */
    val projectContext: ProjectReference? = null,
    val callProjectContext: ProjectReference? = null,
    val callProjectContextCaptured: Boolean = false,
    /** Derived by the visible account surface, never persisted as room metadata. */
    val projectBrand: ProjectRoomBrand? = null,
    val joinUrl: String = "",
    /** This room stays on its constrained Orbot/onion carrier. */
    val anonymous: Boolean = false,
    val route: RoomRoute = RoomRoute.INTERNET,
    val nearby: RoomBleState? = null,
    val sharing: RoomSharingState? = null,
    /** "Share my call relay here": null where it is not offered (no Spry
     *  pairing, or a room this device made), else whether it is on. */
    val spryShare: Boolean? = null,
    /** Under that switch: a request to stop sharing here waits for Spry (S5) or was withheld (S6). */
    val spryShareNote: String? = null,
    /** Public source observation; never a root key or permission to sign. */
    val nativeHosting: NativeHostingState? = null,
    val nativeHostingBusy: Boolean = false,
    val relaysUp: Int = 0,
    val relaysTotal: Int = 0,
    val historyCatchUp: dev.forgesworn.kithmoot.relay.HistoryCatchUpView? = null,
    val roomRelayUrls: List<String> = emptyList(),
    val callRelayOnly: Boolean? = null,
    /** The lane the next message will take, from the room's relays. */
    val lane: Lane? = null,
    /** A quiet room: chat rides the gift-wrap stream as dead drops. See session/QuietTransport.kt. */
    val quiet: Boolean = false,
    /** Whether this device may post in the quiet room: two devices per person can, others read. */
    val quietCanSend: Boolean = true,
    val cadence: CadenceViewState? = null,
    /** A deliberate, IDs-only comparison with the currently connected circle box. */
    val nip77: Nip77ViewState? = null,
    val tiles: List<ParticipantTile> = emptyList(),
    /** Participants whose microphone is carrying speech right now, this one
     *  included while its microphone is live and unmuted. From audio levels:
     *  see media/Speaking.kt. */
    val speaking: Set<String> = emptySet(),
    /** Fading screen-share drawing, keyed by the advertised share track id
     *  (`TileTrack.trackId`). See ui/room/ShareMarks.kt. */
    val shareMarks: Map<String, List<LiveMark>> = emptyMap(),
    val chat: List<ChatMessage> = emptyList(),
    val savedConversation: SavedConversation? = null,
    val composerDraft: dev.forgesworn.kithmoot.ui.room.ChatComposerDraft? = null,
    val composerDraftSaveFailed: Boolean = false,
    val chatAttachments: List<ChatAttachment> = emptyList(),
    val recordingDrafts: List<dev.forgesworn.kithmoot.media.recording.RecordingShareDraft> = emptyList(),
    val recordingHandoffStates: Map<String, dev.forgesworn.kithmoot.cadence.RecordingNodeHandoffState> = emptyMap(),
    val recordingStorageChoice: dev.forgesworn.kithmoot.media.recording.RecordingStorageChoice? = null,
    val recordingUploadRunning: Boolean = false,
    val chatArtwork: List<ChatArtwork> = emptyList(),
    val mediaBusy: Boolean = false,
    /** A chat file is being sealed or uploaded, and Stop upload can end it. */
    val fileUploadRunning: Boolean = false,
    /** Lines the chat shows that nobody typed: who renamed the room, once
     *  per rename read this visit. */
    val roomNotes: List<RoomNote> = emptyList(),
    /** A two-member room whose invitation must travel sealed through another room. */
    val privateConversation: Boolean = false,
    /** The room's access policy, for Room info. */
    val membersOnly: Boolean = false,
    val ownerApprovedAccess: Boolean = false,
    val privatePeer: String? = null,
    val chatLabel: String? = null,
    /** Current people who can be chosen for a new signer-sealed private conversation. */
    val privateConversationPeers: List<String> = emptyList(),
    val privateConversationBusy: Boolean = false,
    /** People here who may be invited to another of this phone's rooms: the
     *  account's signer seals it, so only on the Internet and never an agent. */
    val roomInvitePeers: List<String> = emptyList(),
    val profilesEnabled: Boolean = false,
    /** Whether this device shows its own camera as a mirror. Only the preview:
     *  what the room receives is never flipped. See [RoomViewModel.setMirrorSelf]. */
    val mirrorSelf: Boolean = true,
    val profiles: Map<String, PublicProfile> = emptyMap(),
    val selfParticipant: String = "",
    val selfDevice: String = "",
    val mediaConnections: Map<String, String> = emptyMap(),
    /** Links that have been trying for a while without connecting; see [dev.forgesworn.kithmoot.ui.room.stuckLinks]. */
    val mediaStuck: Set<String> = emptySet(),
    /** Whether this room's call engine has a relay (TURN). None is known today, so a call that cannot connect directly says so. */
    val callHasRelay: Boolean = false,
    /** Relay-only: a chosen public relay's login is being fetched at join, so "no relay" is not said yet. */
    val callRelayPending: Boolean = false,
    /** The one-time notice naming the default file server, waiting on the person's press. */
    val fileNotice: FileNotice? = null,
    /** Why a picked file was held: uploads are off on this device. */
    val filesOff: dev.forgesworn.kithmoot.session.FileDestination.Off? = null,
    /** Room info's and the composer's line for a room that names its own storage (S5); null when it names none. */
    val roomFilesLine: String? = null,
    val roomStorageNodes: List<String>? = null,
    /** Files waiting for the group's storage: sealed here, sent once a node takes them. */
    val waitingFiles: List<dev.forgesworn.kithmoot.session.WaitingFile> = emptyList(),
    val loudspeakerOn: Boolean = true,
    val listeningHere: Boolean = true,
    /** Another of this person's devices has the live microphone the room hears. */
    val micElsewhere: Boolean = false,
    /** That microphone is muted at the source. */
    val micMutedElsewhere: Boolean = false,
    /**
     * This device's media stack is engaged: peers connected, local capture
     * possible, remote audio routed here.
     *
     * NOT membership of the call - see [onCall], and never read as that. It
     * is true from the moment a room opens, because opening a room is how you
     * hear the people already in it, and a person who only listens has
     * declared nothing to anybody.
     */
    val mediaRunning: Boolean = true,
    /**
     * This device has declared on the roster that it is on the room's call.
     *
     * The mirror of `RoomSession.currentCall() != null`, and the only thing
     * that may be read as "on the call" - exactly as the web client reads
     * `session.call`. Having the engine running is not being on a call: a
     * person who opens a room and listens is not on one until they press
     * Start or Join, or switch a microphone, camera or screen on.
     */
    val onCall: Boolean = false,
    /** Opened beside another call, or on a standalone text-only relay: chat and work only, no call. */
    val chatOnly: Boolean = false,
    val callChanging: Boolean = false,
    /**
     * Audio and video do not exist yet on this device and are still expected.
     *
     * True while the room is waiting for its epoch to become active, and
     * while the engine is being built. It is what the call control shows
     * instead of a button that does nothing, and what makes a Join pressed
     * now worth remembering rather than refusing.
     */
    val mediaStarting: Boolean = false,
    /**
     * Join was pressed before there was anything to join with, and is
     * remembered. Carried out the moment the engine exists, cleared by Leave
     * and by giving up on the epoch.
     */
    val pendingCallAudio: CallJoinAudio? = null,
    /** Stays off across monitor changes, hold and media rebuilds until Listen here. */
    val callSoundOff: Boolean = false,
    /**
     * Devices on the room's current call that are not this one.
     *
     * Own other devices count: a call taken on the laptop is one this phone
     * may join, and the control says so. Read off the roster's call
     * memberships, never from who happens to have a track, so somebody
     * listening in from a train with everything switched off still counts as
     * being on the call. See `ui/room/CallStance.kt`.
     */
    val callOtherDevices: Int = 0,
    /** The room's current call, for its banner: who started it, how many
     *  people are on it, and since when (unix seconds). Null when none. */
    val currentCall: CallSummary? = null,
    val micOn: Boolean = false,
    /**
     * This device's microphone is running but silenced at the source.
     *
     * Different from [micOn] being false, which means there is no microphone
     * here at all: a muted device is still in the conversation, and the room is
     * told so on the roster rather than left to guess from an absent track.
     */
    val micMuted: Boolean = false,
    val cameraOn: Boolean = false,
    val speechPause: dev.forgesworn.kithmoot.media.SpeechPause? = null,
    val screenOn: Boolean = false,
    /** The room's authority has the call in meeting mode: only its speakers
     *  can talk or show video. See protocol/Meeting.kt. */
    val meetingOn: Boolean = false,
    val broadcastNotice: BroadcastGuestNotice? = null,
    val canProduceBroadcast: Boolean = false,
    val broadcastProducerNotice: BroadcastProducerNotice? = null,
    val broadcastOutput: BroadcastOutputState? = null,
    val broadcastError: String? = null,
    val callDeclineNotice: String? = null,
    /** This person may use a microphone, camera or screen share: always,
     *  outside meeting mode. */
    val meetingSpeaker: Boolean = true,
    /** This person's hand is up, asking to speak. */
    val handUp: Boolean = false,
    /** Hands raised by people not on the stage. */
    val handsRaised: Int = 0,
    /** This device holds the room's authority key, so it may turn meeting
     *  mode on and off and choose the speakers. */
    val meetingModerator: Boolean = false,
    val delegatedStageRole: Boolean = false,
    val studioOwner: String? = null,
    val roomMix: RoomMix? = null,
    val mixSaving: Boolean = false,
    val mixError: String? = null,
    val liveAudio: Boolean = false,
    /** The speakers the room's meeting policy names, on or off. */
    val meetingSpeakers: List<String> = emptyList(),
    /** Raised hands: participant -> unix seconds raised. */
    val raisedHands: Map<String, Long> = emptyMap(),
    /** What the room's recording notice says right now. */
    val recording: RecordingView = RecordingView.Off,
    val recordingCapture: RecordingCaptureNotice? = null,
    val recordingWarnings: List<dev.forgesworn.kithmoot.session.RecordingWarning> = emptyList(),
    val recordingCaptures: List<RecordingCaptureNotice> = emptyList(),
    val recordingAllowed: Boolean = false,
    val nativeRecording: Boolean = false,
    val nativeRecordingPaused: Boolean = false,
    val nativeRecordingBusy: Boolean = false,
    val nativeRecordingPreparing: Boolean = false,
    val recordingVideoDevices: List<dev.forgesworn.kithmoot.media.recording.RecordingVideoEndpoint> = emptyList(),
    val recordingVideoSupported: Boolean = false,
    val recordingStopPending: Boolean = false,
    val recordingStopRetrying: Boolean = false,
    /** Something was pressed that would put this device on a recorded call,
     *  and the person is being asked first. Null when nothing is asked. */
    val recordingConsent: RecordingConsent? = null,
    /** Hide my IP address is on, this room has no other relay, and one
     *  member offers their own relay: that member's name, while the person
     *  is asked once whether to use it (see [MemberRelayWords]). */
    val memberRelayHost: String? = null,
    /**
     * What is drawn behind this device's camera picture, if anything.
     *
     * Off by default and remembered on this device between calls: somebody who
     * has a reason to hide their room has that reason on Tuesday as well.
     * See media/effects/BackgroundChoice.kt.
     */
    val background: BackgroundChoice = BackgroundPreference.DEFAULT,
    val facePrivacyStatus: String = "",
    /** True when this device took up a pairing link rather than opening the room. */
    val secondary: Boolean = false,
    val canAddDevice: Boolean = false,
    /** What the invite sheet says about who can come in with the link and who lets them in. */
    val inviteNote: String = dev.forgesworn.kithmoot.ui.room.INVITE_NOTE_ASK,
    /** This phone cannot answer for the room's link, but as a member it can make one it does answer. */
    val canMintOwnLink: Boolean = false,
    /** "Use another device here too" is waiting for the signer to sign the new device's credential. */
    val pairingWaiting: Boolean = false,
    val canRotateInvitation: Boolean = false,
    val invitationCloseKeeper: String? = null,
    /** This room's keeper, from its signed admin list: a keeper room, whoever this person is. */
    val roomKeeper: String? = null,
    /** A keeper room's "Ask before letting people in", as this app knows it; null outside keeper rooms. */
    val askFirst: dev.forgesworn.kithmoot.ui.settings.KeeperAskFirst? = null,
    /** A room made in a browser that can ask before letting people in: its switch's facts. */
    val browserAskFirst: dev.forgesworn.kithmoot.ui.settings.BrowserAskFirst? = null,
    /** Somebody knocking on the keeper's link, shown to this room's admins: the keeper's own cards. */
    val knockCards: List<dev.forgesworn.kithmoot.protocol.KeeperKnock> = emptyList(),
    /** Who answers this room's link, as this phone saw it when the room opened: for the privacy dial. */
    val linkDoor: dev.forgesworn.kithmoot.ui.settings.RoomDoor = dev.forgesworn.kithmoot.ui.settings.RoomDoor.THIS_DEVICE,
    val invitationCloseBusy: Boolean = false,
    val canRecoverExposedLink: Boolean = false,
    val canMoveRoomToNode: Boolean = false,
    /** This phone holds the room's own authority: it could move the room once a node is paired. */
    val roomMaker: Boolean = false,
    val movingRoomToNode: Boolean = false,
    /** Why this device has not followed its room's move to a node yet, shown until it has: see node/NodeFollow.kt. */
    val nodeFollow: String? = null,
    /** A move is known and this device has not followed it: kept messages wait for the node. */
    val pendingHeldForMove: Boolean = false,
    val pairingLink: String? = null,
    /**
     * Whether anything in this room that says it is an agent is sent this
     * device's camera and microphone.
     *
     * Off by default, and it is a switch on the SENDER: off means the tracks
     * are never handed to the connection to an agent, so the media does not
     * leave this device for them. A request not to listen would be a request;
     * not sending is a fact.
     */
    val agentsMayHear: Boolean = false,
    /** How many members of this room say they are agents. The switch is
     *  hidden when there are none, because it would mean nothing. */
    val agentCount: Int = 0,
    /** The participants in this room who say they are agents, so the log can label what they say. */
    val agentParticipants: Set<String> = emptySet(),
    /** The observed successor epoch while recovery is pending or terminal. */
    val movedOn: Int? = null,
    val roomUpdate: String? = null,
    /** What went wrong with the room's epochs this visit (`epochTroubleLines`), kept until dismissed. */
    val epochTrouble: List<String> = emptyList(),
    /** People the room does not know asking to come in, after a removal (kithmoot#207). */
    val letInAsks: List<LetInAsk> = emptyList(),
    val invitationAdmissions: List<dev.forgesworn.kithmoot.session.PendingInvitationAdmission> = emptyList(),
    val work: AssignmentSnapshot = AssignmentSnapshot(),
    val workActions: List<AvailableAssignmentAction> = emptyList(),
    val agentOffers: List<dev.forgesworn.kithmoot.session.RoomAgentOffer> = emptyList(),
    val workBusy: Boolean = false,
    val workError: String? = null,
    val workCompleted: Long = 0,
    val chatSending: Boolean = false,
    /** The message being sent has waited a few seconds for the signer to renew this device's access. */
    val chatWaitingForSigner: Boolean = false,
    val chatSendError: String? = null,
    val chatPending: Boolean = false,
    /** Automatic retries of the kept messages have stopped; they wait for Retry. See [PendingChatRetry]. */
    val pendingRetriesStopped: Boolean = false,
    /** Retry was pressed while an attempt was running: it is kept and runs next. See [PendingRetryRunner]. */
    val pendingRetryWaiting: Boolean = false,
    /** Messages kept on this phone and not yet in the room's log, oldest first; shown at the end of the chat. */
    val pendingChats: List<dev.forgesworn.kithmoot.session.PendingChat> = emptyList(),
    /** The tick on each of this device's own messages, by message id; no entry means no tick. */
    val deliveryTicks: Map<String, dev.forgesworn.kithmoot.session.TickState> = emptyMap(),
    /** Two ticks on each of this person's own messages somebody's device confirmed, by message id. */
    val delivered: Map<String, dev.forgesworn.kithmoot.session.DeliveredTick> = emptyMap(),
    /** Whether the room has a fixed member list, so the two ticks may say "of N" and who has not confirmed. */
    val deliveredMembersFixed: Boolean = false,
    /** The one other person known in the room, lower-cased, when exactly one: named in the line under this person's newest message. */
    val soleOtherPerson: String? = null,

    /** Set when the media stack could not be brought up. The room still works without it. */
    val mediaFault: String? = null,
    val fleetwingNotice: String? = null,
    val callRelayConfigUnreadable: Boolean = false,
    val notice: String? = null,
    /** The contact book, as the cards sheet shows it. See storage/ContactBook.kt. */
    val contacts: List<ContactRow> = emptyList(),
    /** The last word on a card pasted in: added, or the step it failed. */
    val cardStatus: String? = null,
    /** This person's own card as a link, once made. Only the device holding the identity can make one. */
    val myCard: String? = null,
    val canShowCard: Boolean = false,
    /** A conference room's end, unix seconds; null for a room that does not end. */
    val endsAt: Long? = null,
    /** This conference room has reached its end: nothing more is sent, and the link no longer opens it. */
    val conferenceEnded: Boolean = false,
    /** The room self-destructs when it ends (`SavedRoom.destruct`). */
    val destruct: Boolean = false,
    /** When this device first knew the room, for scaling its countdown. */
    val startsAt: Long? = null,
) {
    val callJoinPending: Boolean get() = pendingCallAudio != null

    // An open room can already be receiving media before joining a call.
    internal val joinBusy get() = onCall || callChanging || callJoinPending

    internal fun nodeMediaFailed() = copy(mediaStarting = false, pendingCallAudio = null,
        mediaFault = dev.forgesworn.kithmoot.ui.room.NODE_CALL_UNREACHABLE)

    internal fun retryNodeMedia(join: CallJoinAudio?) = copy(mediaFault = null, mediaStarting = true,
        pendingCallAudio = join ?: pendingCallAudio)

    internal fun withCallMedia(): RoomState {
        val quiet = pendingCallAudio?.let { it == CallJoinAudio.WITHOUT_AUDIO } ?: callSoundOff
        return copy(mediaStarting = false, mediaRunning = mediaRunning || callJoinPending,
            pendingCallAudio = null, callSoundOff = quiet, listeningHere = !quiet && listeningHere)
    }

    /** Joining needs somebody's say: a node, a link that knocks, or a keeper whose signed word says it asks. */
    val asksBeforeLettingIn: Boolean get() = nodeHosted != null ||
        (browserAskFirst?.let { it.knocks && (it.on ?: true) } ?: askFirst?.state?.on ?: ownerApprovedAccess)
    val canShareInvitation: Boolean get() = !privateConversation && movedOn == null && !conferenceEnded &&
        joinUrl.isNotBlank() && !privateConversationBusy &&
        (nativeHosting == null || nativeHosting.canShareInvitation && !nativeHostingBusy)
    internal fun withNativeUnknownApprovals(asks: List<LetInAsk>): RoomState =
        copy(letInAsks = if (nativeHosting?.canShareInvitation == true) asks else emptyList())
    val self: ParticipantTile? get() = tiles.firstOrNull { it.isSelf }
    val deviceCount: Int get() = self?.deviceCount ?: 1
}

data class CadenceViewState(
    val eligible: Boolean = false,
    val busy: Boolean = false,
    val state: String = "off",
    val detail: String = "This quiet room is not connected to a cadence-ready Bothy.",
    val startEpoch: Long? = null,
    val endEpoch: Long? = null,
    val queueCount: Int = 0,
    val sentCount: Int = 0,
    val failedCount: Int = 0,
    /** Offered while the running lease can still be followed by a contiguous one. */
    val renewable: Boolean = false,
    /** End of a staged renewal that follows the shown lease. */
    val renewedUntilEpoch: Long? = null,
)

data class Nip77ViewState(
    val available: Boolean = false,
    val busy: Boolean = false,
    /** A fetch is offered only after this session's explicit comparison. */
    val fetchAvailable: Boolean = false,
    /** An offer is available only for exact phone-only IDs retained in the encrypted local archive. */
    val offerAvailable: Boolean = false,
    val detail: String = "Connect this account-owned room to its verified Bothy before comparing history.",
)

private data class Nip77ReconciliationPlan(
    val account: String,
    val roomId: String,
    val relayUrl: String,
    val address: String,
    val since: Long,
    val until: Long,
    val fetchIds: Set<String>,
    val offerIds: Set<String>,
)

/** Relays used when a room is opened here, or when a join URL names none. */
// A publish succeeds when any writable relay acknowledges it (see
// NostrRelayPool), so a third default relay only adds redundancy - it is not
// a single point either client depends on. Matches the web client's default
// list (`src/public-relays.ts` `DEFAULT_PUBLIC_RELAYS`).
val DEFAULT_RELAYS: List<String> = DEFAULT_PUBLIC_RELAYS.map { it.url }

/**
 * Where a kind-0 profile is looked for, beyond the room's own relays.
 *
 * A room on somebody's own box holds the room's events and nothing else; a
 * member's profile lives wherever they published it, which for almost
 * everybody is the public relays. Asked only on the room's relays, a person
 * who signed in with a real Nostr account still showed as a short code.
 * Read from only, and only while the profiles switch is on.
 */
val PROFILE_RELAYS: List<String> = listOf("wss://purplepag.es", "wss://relay.primal.net")

internal fun accountProfileLookupRelays(configured: List<String>, enabled: Boolean): List<String> =
    if (enabled) (configured + PROFILE_RELAYS).distinct() else emptyList()

/** The most profiles one People lookup asks for: a screenful, never the whole follow list. */
private const val PEOPLE_PROFILE_BATCH = 25

/** The most People profiles kept in memory: a whole follow list and some; the oldest asked go first. */
private const val MAX_PEOPLE_PROFILES = dev.forgesworn.kithmoot.account.MAX_FOLLOWS + 1_000

/** Keys per profile lookup when naming the whole follow list. */
private const val FOLLOW_NAME_BATCH = 100

/** How often, while KithMoot is on screen, a bunker account's rooms are looked at for one that is due. */
private const val BUNKER_RENEW_CHECK_MS = 5L * 60 * 1000
/** How long a bunker that was asked without a press is left before it is asked so again. */
private const val BUNKER_RENEW_RETRY_MS = 60L * 60 * 1000
/** How often self-destructing rooms are looked at: whether one is due, and its heads-up. */
private const val DESTRUCT_CHECK_MS = 15_000L

/** How long a device credential is good for. A day outlives any meeting. */
private const val CREDENTIAL_TTL_SECONDS = 24L * 60 * 60
/** How long a send waits on the signer to renew this device's access before saying what it waits for. */
private const val SIGNER_SLOW_MS = 4_000L
/** How long a reply from a notification waits for a relay: a receiver has ten seconds in all. */
private const val NOTICE_REPLY_CONFIRM_MS = 8_000L
/** One at a time, in order, so an open room's inbox writes never land after its close's read-through. */
private val backgroundInboxWrites = Dispatchers.IO.limitedParallelism(1)
/** One IO thread for recording a room's own messages for NIP-77, however many arrive at once. */
private val nip77Writes = Dispatchers.IO.limitedParallelism(1)
/** How long starting a private conversation waits for the two DM relay lists. */
private const val DM_RELAY_LOOKUP_MS = 2_500L
/** Looking at the account's own profile, relay or inbox list: how long, and how long relays get to open. */
private const val OWN_LIST_LOOKUP_MS = 12_000L
private const val OWN_LIST_CONNECT_MS = 6_000L
/** The second, longer look when the first did not settle, and the look before anything is signed. */
private const val OWN_LIST_PATIENT_MS = 25_000L
private const val OWN_LIST_PATIENT_CONNECT_MS = 15_000L
private const val DM_RELAYS_NOT_LOADED = "Couldn't load your Nostr inbox relay list, so it can't be changed yet. Check your connection and retry."
internal const val RELAY_LIST_NOT_CHECKED = "Couldn't check your published relay list, so nothing was changed. Check your connection and retry."
/** Said when the person pressed Stop upload, however the work in progress ended. */
private const val UPLOAD_STOPPED = "Upload stopped. Nothing was sent to the conversation."
/** How long a contact card this phone hands out is good for. */
private const val CARD_TTL_SECONDS = 7L * 24 * 60 * 60
private const val INVITATION_TIMEOUT_MS = 90_000L
/** How long an admin's switch waits for the keeper's signed word before it says so. */
private const val ASK_FIRST_ANSWER_MS = 45_000L
private const val ASK_FIRST_REPOST_SECONDS = 20L * 24 * 60 * 60
private const val ASK_FIRST_RETRY_MS = 30_000L
private const val ONLY_MAKER_CAN_CHANGE = "Only the person who made this room can change this."
private const val ASK_FIRST_RELAYS_REFUSED = "The room’s relays did not take the change. Check your connection, then try again."
private const val ASK_FIRST_NOT_SAVED = "This phone could not save the change. Try again."
private const val ASK_FIRST_NOT_TOLD = "Could not tell the room. Check your connection, then try again."
private const val ASK_FIRST_NOT_REACHED = "Could not reach the room’s relays yet. Keep the room open here; this phone keeps trying."
private const val BROWSER_ROOM_ASKS_FIRST = "This room asks before letting people in now, and its link has changed. The old link no longer lets anybody new in."
private const val GROUP_INVITATION_REFRESH_MS = 6L * 60 * 60 * 1000
/** How long the one background read of a group invitation, for the room's relays, may take. */
private const val ROOM_RELAYS_READ_MS = 20_000L
private const val CIRCLE_GRANT_LIFETIME_SECONDS = 30L * 24 * 60 * 60
private const val CIRCLE_ROSTER_FRESH_SECONDS = 75L

/**
 * Everything about getting into a room and onto its call, in one logcat tag.
 *
 * `adb logcat -s KithMootJoin` is the whole of the diagnosis for "it took a
 * couple of goes". Pubkeys are cut to eight hex characters, as the media
 * lines already are, and no room secret, room key or invitation ever goes
 * near it.
 */
internal const val JOIN_LOG = "KithMootJoin"
/** How long a node link waits on the account's room list before it is offered as a stranger's. */
private const val OWN_ROOM_LOOKUP_MS = 60_000L

/** How long a room tap waits for the last room to finish closing. */
private const val ENTRY_GATE_WAIT_MS = 30_000L

/**
 * How long a deliberate Bothy action waits for grant recovery, which runs on
 * every sign-in restore and room refresh, before saying it is still busy.
 */
private const val CIRCLE_GRANT_WAIT_MS = 15_000L

/** Shown on the start screen while a tap is waiting behind a teardown. */
/** How long a room may take to open before the way out is offered. */
internal const val STOP_OPENING_AFTER_MS = 8_000L

/** The display preference behind [RoomViewModel.setMirrorSelf]. */
private const val MIRROR_SELF = "mirrorSelf"
private const val FINISHING_LAST_ROOM = "Finishing leaving the last room…"

/**
 * How long a room may sit at a non-active epoch before audio and video are
 * declared a failure. Generous: a secure room update has a relay round trip
 * and an authority in it.
 */
private const val EPOCH_ACTIVATION_TIMEOUT_MS = 60_000L


internal fun roomEntryFailureMessage(error: Exception): String = when (error) {
    is SignerException,
    is RoomRecoveryException,
    is GroupInvitationException -> error.message ?: "The room could not be opened. Try again."
    else -> "The room could not be opened. Try again."
}

/**
 * The name a device keeping a room on a KithMoot node gives everybody in it.
 * A node link carries the node's signed record, which names the node and not
 * the room, so the name lived only on the device that made it and everybody
 * else saw "Untitled room" (11 November 2026). Null unless this device
 * [keeps] the room and gave it a name of its own, never the stored "Room
 * d0559f3c". Stamped at the room's start, so any real rename outranks it;
 * `RoomWork` posts it as a carried copy, which names nobody, and only while
 * the room holds no name at all.
 */
internal fun nodeRoomFirstName(name: String, roomId: String, keeps: Boolean, startsAt: Long,
    id: String = Entropy.bytes(16).toHex()): RoomNameRecord? {
    if (!keeps || startsAt <= 0 || !dev.forgesworn.kithmoot.ui.start.hasOwnName(name, roomId)) return null
    val op = runCatching { dev.forgesworn.kithmoot.protocol.renameRoomOp(name, startsAt * 1000, id) }.getOrNull() ?: return null
    return RoomNameRecord(op.name, op.id, op.at, by = null, sentAt = startsAt)
}

/** Bounded code locations only. Exception messages can contain private data. */
internal fun roomEntryFailureDiagnostic(error: Exception): String =
    dev.forgesworn.kithmoot.session.codeLocationDiagnostic(error)

/**
 * Everything the two screens need, and the only thing that owns a session.
 *
 * The screens are deliberately inert - they read state and call methods here.
 * That keeps the join, leave and re-join paths in one place, which matters
 * because the interesting failure in this application is a half-torn-down room:
 * a relay pool still publishing after the user has left, or a second session
 * opened over the top of a live one.
 */
class RoomViewModel @JvmOverloads constructor(
    application: Application,
    /**
     * A second instance, beside a call running in the first: a room opened
     * here is for reading and writing only. It never starts media, never
     * touches the chat notification or screen-share service the call's
     * instance owns, and borrows that instance's account rather than opening
     * another. See MainActivity, which decides which instance is on screen.
     */
    val chatOnly: Boolean = false,
    private val nearbyLinkFactory: (Application) -> NativeRoomMeshLink = ::createAndroidRoomMeshLink,
    /** Optional constructor dependency for private TLS qualification. Normal
     * activities leave this null and use the strict production client. */
    private val recordingUploadClient: okhttp3.OkHttpClient? = null,
    /** Explicit instrumentation opt-in for the real paired-node recording
     * journey. Normal activities do not enable this unqualified capability. */
    private val recordingNodeQualification: Boolean = false,
    /** Debug qualification may drop a real SDK withdrawal reply. Normal
     * activities always use the application client. */
    private val recordingWithdrawalClient: CadenceClient? = null,
) : AndroidViewModel(application) {

    init {
        require(recordingWithdrawalClient == null || recordingNodeQualification) {
            "Recording withdrawal qualification requires explicit node qualification"
        }
        require(!recordingNodeQualification ||
            application.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            "Recording node qualification requires a debug application"
        }
    }

    private val networkPolicy = (application as KithMootApplication).accountNetwork
    private fun ordinaryRelaySockets(): RelaySocketFactory = networkPolicy.ordinarySockets(OkHttpRelaySockets())
    private fun launchAccountNetwork(token: dev.forgesworn.kithmoot.account.AccountNetworkPolicy.Snapshot,
        block: suspend CoroutineScope.() -> Unit): Job {
        val job = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            if (networkPolicy.current(token)) block()
        }
        networkPolicy.guardJob(token, job)
        job.start()
        return job
    }
    private fun nostrActionAllowed(): Boolean {
        if (networkPolicy.allowsNostr) return true
        _start.update { it.copy(error = NOSTR_MODE_REQUIRED, contactsError = NOSTR_MODE_REQUIRED,
            roomSyncError = NOSTR_MODE_REQUIRED, projectError = NOSTR_MODE_REQUIRED, profileMessage = NOSTR_MODE_REQUIRED) }
        note(NOSTR_MODE_REQUIRED)
        return false
    }

    /** The room the call is in, which this chat-only instance must never
     *  open a second session on. */
    @Volatile var callRoomId: String? = null

    private val _stage = MutableStateFlow(Stage.START)
    val stage: StateFlow<Stage> = _stage.asStateFlow()

    /** The Chats list is on screen beside an open room (a tablet's two
     *  panes), so its times, counts and pictures are kept up as they are on
     *  the home screen. Never set for a Tor-only room; see KithMootApp. */
    private val homeListVisible = MutableStateFlow(false)
    fun setHomeListVisible(visible: Boolean) { homeListVisible.value = visible }
    /** Whether the Chats list is on screen: home, or beside an ordinary open room. */
    private fun listShown(stage: Stage, besideRoom: Boolean): Boolean = stage == Stage.START || besideRoom && !anonymousRoom
    @Volatile internal var lastRoomEntryDiagnostic: String? = null
        private set
    @Volatile private var diagnosticEntry: DiagnosticEntry? = null
    private val _diagnosticJourney = MutableStateFlow<DiagnosticJourney?>(null)
    internal val diagnosticJourney = _diagnosticJourney.asStateFlow()

    internal fun launchDiagnostics(symptom: DiagnosticSymptom? = null, message: String? = null,
        target: DiagnosticTarget = diagnosticTarget(symptom == DiagnosticSymptom.ROOM, message,
            draftFailed = symptom == DiagnosticSymptom.MESSAGES && message == null)) {
        _diagnosticJourney.value = DiagnosticJourney(target, symptom)
    }

    internal fun callDiagnostics(target: DiagnosticTarget): String {
        val live = session ?: return "Room unavailable"
        val state = _room.value
        if (state.roomId.isEmpty() || target.room != state.roomId || live.room.roomId != state.roomId) return "Room changed"
        val media = engine
        return buildString {
            appendLine("Call diagnostics · ${java.time.Instant.now()}")
            appendLine("Room ${diagnosticId(state.roomId)} · call ${diagnosticId(live.currentCall()?.id)} · device ${diagnosticId(live.identity.devicePubkey)}")
            appendLine("onCall=${state.onCall} node=${live.nodeRoom != null} signallingReachable=${live.relaysReachable()}")
            appendLine("micOn=${state.micOn} muted=${state.micMuted} micElsewhere=${state.micElsewhere} listeningHere=${state.listeningHere} soundOff=${state.callSoundOff} cameraOn=${state.cameraOn}")
            media?.nodeRotationCounts()?.let { (kept, replaced) ->
                appendLine("Relay rotations in place=$kept replacements=$replaced")
            }
            val peers = media?.callDiagnostics().orEmpty()
            append("Connections=${peers.size}")
            for (peer in peers) append("\n${peer.describe()}")
        }
    }

    internal fun supportPreview(journey: DiagnosticJourney): SupportReport {
        val symptom = requireNotNull(journey.symptom)
        val state = _room.value
        val live = session
        if (symptom != DiagnosticSymptom.CALL || live == null || state.roomId.isEmpty() ||
            journey.target.room != state.roomId || live.room.roomId != state.roomId) {
            return SupportReport.create(symptom, journey.findings)
        }
        return SupportReport.create(symptom, journey.findings, live.relaysReachable(),
            state.micElsewhere, state.listeningHere, engine?.callDiagnostics().orEmpty())
    }

    internal fun canSendSupportReport() = networkPolicy.allowsNostr && !AccountWriteHold.process.isHeld

    internal suspend fun sendSupportReport(journey: DiagnosticJourney, report: SupportReport) = withContext(Dispatchers.IO) {
        val token = networkPolicy.token()
        fun current() = networkPolicy.current(token) && canSendSupportReport() && _diagnosticJourney.value === journey
        check(current())
        val event = report.envelope(epochSeconds(), ::current)
        check(current())
        val accepted = dev.forgesworn.kithmoot.account.deliverToInboxRelays(event, supportRelays,
            ordinaryRelaySockets(), ::epochSeconds, ::current)
        check(accepted.isNotEmpty())
    }

    internal fun closeDiagnostics() { _diagnosticJourney.value = null }

    private var diagnosticCameraFront = true
    private var diagnosticRetryFrom: DiagnosticEntry? = null

    internal fun diagnosticTarget(entry: Boolean = false, message: String? = null, draftFailed: Boolean = false): DiagnosticTarget {
        val live = _room.value
        if (entry) {
            val guest = guestAdmission.value
            val node = nodeJoin.value
            val attempt = diagnosticEntry
            val target = attempt ?: node?.let {
                DiagnosticEntry("Room invitation", it.node.room, ::askToJoinNode)
            }
            return DiagnosticTarget(node?.node?.room ?: target?.room, guest?.roomName?.takeIf { it.isNotBlank() }
                ?: target?.label, entry = target)
        }
        val id = message ?: if (draftFailed) null else live.pendingChats.lastOrNull()?.messageId
            ?: live.chat.lastOrNull { it.participant == live.selfParticipant }?.id
        return DiagnosticTarget(live.roomId.takeIf { it.isNotEmpty() }, live.name.takeIf { it.isNotEmpty() }, id,
            draftFailed = draftFailed)
    }

    internal fun diagnosticUsesFrontCamera(): Boolean = engine?.localMedia?.usesFrontCamera() ?: diagnosticCameraFront

    internal fun switchDiagnosticCamera() {
        diagnosticCameraFront = !diagnosticUsesFrontCamera()
        engine?.localMedia?.switchCamera()
    }

    internal fun retryDiagnosticRoom(target: DiagnosticTarget) {
        val node = nodeJoin.value
        val attempt = target.entry?.latest()
        if (start.value.busy) return
        diagnosticRetryFrom = attempt
        try {
            when {
                node != null && node.node.room == target.room && !node.busy -> askToJoinNode()
                attempt != null && diagnosticEntry === attempt -> attempt.retry?.invoke()
            }
        } finally { diagnosticRetryFrom = null }
    }

    internal fun diagnosticCallUsesCustomRelay(): Boolean = room.value.roomId.isNotEmpty() &&
        session?.nodeRoom == null && iceSelector?.source == dev.forgesworn.kithmoot.media.CallRelaySource.HAND_ENTERED

    internal suspend fun checkDiagnostics(symptom: DiagnosticSymptom, target: DiagnosticTarget,
        confirmedCall: CallSummary?): List<DiagnosticFinding> {
        if (symptom == DiagnosticSymptom.ROOMS) return listOf(checkRoomList())
        val state = _room.value
        val live = session
        val sameRoom = live != null && target.room != null && state.roomId == target.room
        if (symptom == DiagnosticSymptom.ROOM) {
            val attempt = target.entry?.latest()
            if (sameRoom || attempt != null && diagnosticEntry === attempt && attempt.opened && live != null) return listOf(DiagnosticFinding(DiagnosticStage.ROOM,
                DiagnosticOutcome.PASS, DiagnosticCode.ROOM_OPEN, "This device opened the room."))
            val node = nodeJoin.value?.takeIf { it.node.room == target.room }
            val guest = guestAdmission.value?.takeIf { attempt === diagnosticEntry && attempt != null }
            if (node?.waitingUntil != null || guest?.phase in setOf(GuestAdmissionPhase.WAITING, GuestAdmissionPhase.RECONNECTING))
                return listOf(waitingDiagnostic)
            if (guest?.phase in setOf(GuestAdmissionPhase.EXPIRED, GuestAdmissionPhase.ROOM_ENDED))
                return listOf(DiagnosticFinding(DiagnosticStage.INVITATION, DiagnosticOutcome.PROBLEM, DiagnosticCode.INVITATION_EXPIRED,
                    "This invitation can no longer open the room.", "Ask the room owner for a current invitation."))
            if (guest?.phase in setOf(GuestAdmissionPhase.DECLINED, GuestAdmissionPhase.REVOKED))
                return listOf(DiagnosticFinding(DiagnosticStage.ACCESS, DiagnosticOutcome.PROBLEM, DiagnosticCode.DEVICE_ACCESS_DECLINED,
                    "This request is no longer approved.", "Ask the room owner whether this device can join and for a new invitation."))
            val failed = diagnosticEntry?.takeIf { it === attempt || it.room != null && it.room == target.room }?.failure
            if (failed != null) return listOf(failed.copy(action = failed.action.takeUnless {
                it == DiagnosticAction.RETRY_ROOM && target.entry?.retry == null && node == null }))
            if (target.entry == null && node == null && target.room == null) {
                if ((start.value.retainedAccount != null || start.value.savedSignerUnavailable) && start.value.account == null) return listOf(signerDiagnostic)
                return listOf(DiagnosticFinding(DiagnosticStage.INVITATION, DiagnosticOutcome.PROBLEM, DiagnosticCode.INVITATION_MISSING,
                    "No room invitation is open.", "Open the full invitation the room owner sent you."))
            }
            return listOf(DiagnosticFinding(DiagnosticStage.ROOM, DiagnosticOutcome.UNKNOWN, DiagnosticCode.ROOM_OPEN_FAILED,
                "The room has not opened on this device.", "Retry access to the same room when you are ready.",
                DiagnosticAction.RETRY_ROOM.takeIf { node != null && !node.busy || target.entry?.retry != null && !start.value.busy }))
        }

        val calling = symptom == DiagnosticSymptom.CALL
        val routeStage = if (calling) DiagnosticStage.SIGNALLING else DiagnosticStage.ROUTE
        if (!sameRoom) return listOf(DiagnosticFinding(routeStage, DiagnosticOutcome.UNKNOWN,
            DiagnosticCode.ROOM_REQUIRED, "Open the affected room to check the route it uses."))
        val route = when {
            live.nodeRoom != null -> "the room node’s relay"
            state.route.nearby && !state.route.internet -> "the room’s nearby route"
            state.route.nearby -> "the room’s nearby or internet route"
            else -> "the room’s message route"
        }
        val routeResult = if (live.relaysReachable()) DiagnosticFinding(routeStage, DiagnosticOutcome.PASS,
            DiagnosticCode.ROUTE_READY, "This device is connected to $route.")
        else DiagnosticFinding(routeStage, DiagnosticOutcome.PROBLEM, DiagnosticCode.ROUTE_OFFLINE,
            "This device has no active connection to $route.", "Check your network and give the room a moment to reconnect.")
        if (!calling) return listOf(routeResult) + messageDiagnostics(state, target)

        if (!state.route.internet) return listOf(DiagnosticFinding(DiagnosticStage.TURN, DiagnosticOutcome.PROBLEM,
            DiagnosticCode.CALL_NO_ROUTE, "This room is using a nearby-only route.", "Use an internet room for calls."))
        val servers = engine?.diagnosticIceServers().orEmpty()
        val relay = if (state.callRelayConfigUnreadable) {
            DiagnosticFinding(DiagnosticStage.TURN, DiagnosticOutcome.PROBLEM, DiagnosticCode.CALL_RELAY_CONFIG_UNREADABLE,
                "KithMoot couldn’t read the relay settings saved on this phone.",
                "Save the relay address and login again, or remove the saved relay if you no longer use it.", DiagnosticAction.RELAY_SETTINGS)
        } else if (dev.forgesworn.kithmoot.media.CallIceServers.hasRelay(servers)) {
            val allocated = try { dev.forgesworn.kithmoot.media.PublicRelayCheck.diagnose(getApplication(), servers) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            when (allocated) {
                true -> DiagnosticFinding(DiagnosticStage.TURN, DiagnosticOutcome.PASS, DiagnosticCode.CALL_RELAY_ALLOCATION_CONFIRMED,
                    "The configured call relay allocated a connection on this network.")
                false -> DiagnosticFinding(DiagnosticStage.TURN, DiagnosticOutcome.PROBLEM, DiagnosticCode.CALL_RELAY_NO_ALLOCATION,
                    "This phone couldn’t get a connection from the configured call relay.",
                    if (diagnosticCallUsesCustomRelay()) "Check the saved relay address and login, then reopen the room."
                    else "Ask the room owner to check the call relay’s address, login and reachability.",
                    DiagnosticAction.RELAY_SETTINGS.takeIf { diagnosticCallUsesCustomRelay() })
                null -> DiagnosticFinding(DiagnosticStage.TURN, DiagnosticOutcome.UNKNOWN, DiagnosticCode.CALL_RELAY_UNVERIFIED,
                    "The check couldn’t finish testing the relay.", "Check again on this network.")
            }
        } else if (state.callRelayPending || state.mediaStarting) {
            DiagnosticFinding(DiagnosticStage.TURN, DiagnosticOutcome.UNKNOWN, DiagnosticCode.CALL_RELAY_UNVERIFIED,
                "The room is still preparing its call route. Check again in a moment.")
        } else if (relayMissingFor === live || live.nodeRoom != null && engine == null) {
            DiagnosticFinding(DiagnosticStage.TURN, DiagnosticOutcome.PROBLEM, DiagnosticCode.CALL_RELAY_REQUIRED,
                "This room needs a call relay, and its relay login is unavailable.",
                if (live.nodeRoom != null) "Ask the room owner to check their node’s call relay, then reopen the room."
                else "Check the call relay setup, then reopen the room. Your privacy settings can stay on.",
                DiagnosticAction.RELAY_SETTINGS.takeIf { live.nodeRoom == null })
        } else if (live.nodeRoom == null && relayMissingNote(state.onCall, state.callHasRelay, state.mediaConnections, state.mediaStuck) != null) {
            DiagnosticFinding(DiagnosticStage.TURN, DiagnosticOutcome.PROBLEM, DiagnosticCode.CALL_RELAY_NOT_CONFIGURED,
                "The direct connection is having trouble and no call relay is set up for this room.",
                "Set up a call relay, then reopen the room and try the call again.", DiagnosticAction.RELAY_SETTINGS)
        } else {
            DiagnosticFinding(DiagnosticStage.TURN, DiagnosticOutcome.UNKNOWN, DiagnosticCode.CALL_RELAY_UNVERIFIED,
                "There is no call relay login available to test.", "Join the call with another person to check the media connection.")
        }
        if (session !== live) return listOf(DiagnosticFinding(DiagnosticStage.ROOM, DiagnosticOutcome.UNKNOWN,
            DiagnosticCode.ROOM_CHANGED, "The room changed during the check.", "Run diagnostics from the affected room."))
        val current = _room.value
        val call = current.currentCall
        val connected = current.mediaConnections.values.any { it.equals("connected", ignoreCase = true) }
        val others = call?.participants?.any { it != current.selfParticipant } == true
        val media = when {
            connected && others && confirmedCall != null && call?.since == confirmedCall.since && call.starter == confirmedCall.starter ->
                DiagnosticFinding(DiagnosticStage.MEDIA, DiagnosticOutcome.PASS, DiagnosticCode.CALL_MEDIA_CONFIRMED,
                    "You confirmed two-way audio and video.")
            connected && others -> DiagnosticFinding(DiagnosticStage.MEDIA, DiagnosticOutcome.UNKNOWN, DiagnosticCode.CALL_MEDIA_UNCONFIRMED,
                "A call connection is open.", "Check that both of you can hear and see each other.", DiagnosticAction.CONFIRM_CALL)
            others -> DiagnosticFinding(DiagnosticStage.MEDIA, DiagnosticOutcome.UNKNOWN, DiagnosticCode.CALL_MEDIA_UNCONFIRMED,
                "Another person is in the call, but a media connection hasn’t been confirmed.",
                "Join the same call and check audio and video in both directions.")
            else -> DiagnosticFinding(DiagnosticStage.MEDIA, DiagnosticOutcome.UNKNOWN, DiagnosticCode.CALL_NEEDS_ANOTHER_PERSON,
                "Two-way audio and video need another person.", "Join the same call and check audio and video in both directions.")
        }
        val incomingAudio = engine?.incomingAudioWindows().orEmpty().map { (device, window) ->
            val person = live.participants.value.firstOrNull { p -> p.devices.any { it.device == device } }
            val tile = current.tiles.firstOrNull { it.participant == person?.participant }
            val name = if (tile?.isSelf == true) "your other device" else tile?.cardName?.takeIf { it.isNotBlank() }
                ?: tile?.name?.takeIf { it.isNotBlank() }
            name to window
        }
        return listOfNotNull(routeResult, relay, media, incomingAudioFinding(incomingAudio))
    }

    private fun checkRoomList(): DiagnosticFinding {
        val state = start.value
        val account = state.account
        val sync = roomBookmarks?.takeIf { it.identity == account?.pubkey }?.state?.value ?: state.roomBookmarks
        val stage = DiagnosticStage.ROOM_LIST
        val problem = DiagnosticOutcome.PROBLEM
        val unknown = DiagnosticOutcome.UNKNOWN
        val retry = DiagnosticAction.RETRY_ROOM_LIST
        return when {
            state.storageError -> DiagnosticFinding(stage, problem, DiagnosticCode.ROOM_STORAGE_UNAVAILABLE,
                "KithMoot could not open the rooms saved on this phone.", "Retry opening your saved rooms. Your data is kept.", DiagnosticAction.RETRY_LOCAL_ROOMS)
            state.savedSignerUnavailable && account == null -> signerDiagnostic.copy(action = DiagnosticAction.RETRY_SAVED_ACCOUNT)
            state.retainedAccount != null && account == null -> signerDiagnostic
            state.loadingRooms -> DiagnosticFinding(stage, unknown, DiagnosticCode.ROOM_LIST_LOADING,
                "KithMoot is still opening the rooms saved on this phone.", "Give it a moment, then check again.")
            account == null && restoring?.isActive == true -> DiagnosticFinding(DiagnosticStage.ACCOUNT, unknown,
                DiagnosticCode.ROOM_LIST_LOADING, "KithMoot is still opening your saved account.", "Give your signer a moment, then check again.")
            sync.failure == RoomBookmarkFailure.CACHE -> DiagnosticFinding(stage, problem, DiagnosticCode.ROOM_BOOKMARK_CACHE_UNAVAILABLE,
                "KithMoot could not open the account’s saved room bookmarks.", "Retry room sync. Your saved data is kept.", retry)
            sync.failure == RoomBookmarkFailure.DECRYPTION -> DiagnosticFinding(stage, problem, DiagnosticCode.ROOM_BOOKMARK_DECRYPT_FAILED,
                "Your signer could not decrypt a room bookmark.", "Allow KithMoot to decrypt private data (NIP-44) in your signer, then retry room sync.", retry)
            sync.rooms.isNotEmpty() || state.savedRooms.any { it.account == account?.pubkey || account == null } ->
                DiagnosticFinding(stage, DiagnosticOutcome.PASS, DiagnosticCode.ROOM_LIST_LOADED, "Your room list has loaded.",
                    "Return to Chats. If a room is still missing, check that you’re using the same account as on the device where it appears.")
            account == null -> DiagnosticFinding(DiagnosticStage.ACCOUNT, problem, DiagnosticCode.ROOM_LIST_SIGN_IN_REQUIRED,
                "There are no rooms saved on this phone and no account is connected.",
                "Connect the same account you used to join the rooms. Rooms joined without an account stay on the device where you joined.", DiagnosticAction.RECONNECT)
            !networkPolicy.allowsNostr -> DiagnosticFinding(stage, problem, DiagnosticCode.ROOM_BOOKMARK_SYNC_PAUSED,
                "Account room sync is paused in Private invitations mode.",
                "Look on a device where you already joined, or review Account network to fetch encrypted bookmarks.", DiagnosticAction.ACCOUNT_NETWORK)
            accountSigner?.canEncrypt != true -> DiagnosticFinding(DiagnosticStage.ACCOUNT, problem, DiagnosticCode.ROOM_BOOKMARK_ENCRYPTION_UNAVAILABLE,
                "This signer cannot read encrypted room bookmarks.", "Connect a signer for the same account that supports NIP-44 encryption.")
            sync.syncing -> DiagnosticFinding(stage, unknown, DiagnosticCode.ROOM_BOOKMARK_SYNC_IN_PROGRESS,
                "KithMoot is still looking for your room bookmarks.", "Approve any request in your signer, then check again.")
            sync.failure == RoomBookmarkFailure.LOOKUP || sync.error != null -> DiagnosticFinding(stage, unknown, DiagnosticCode.ROOM_BOOKMARK_LOOKUP_FAILED,
                "KithMoot couldn’t finish looking for your room bookmarks.", "Check your connection and retry room sync.", retry)
            else -> DiagnosticFinding(stage, unknown, DiagnosticCode.ROOM_BOOKMARKS_NOT_FOUND,
                "KithMoot couldn’t verify any rooms on the configured relays.",
                "Retry room sync. If a room appears on another device, check that both devices use the same account and a common relay.", retry)
        }
    }

    internal suspend fun recoverRoomList(action: DiagnosticAction) {
        when (action) {
            DiagnosticAction.RETRY_SAVED_ACCOUNT -> {
                if (accountSession != null) return
                if (restoring?.isActive != true) restoreAccount()
                awaitAccountRestored()
                start.first { it.account == null || !it.roomBookmarks.syncing }
            }
            DiagnosticAction.RETRY_LOCAL_ROOMS -> {
                refreshSavedRooms()
                start.first { !it.loadingRooms }
            }
            DiagnosticAction.RETRY_ROOM_LIST -> {
                val bookmarks = roomBookmarks
                if (bookmarks != null && start.value.roomBookmarks.failure != RoomBookmarkFailure.CACHE) {
                    viewModelScope.async(Dispatchers.IO) { bookmarks.refresh() }.await()
                } else {
                    restartRoomBookmarks()?.state?.first { it.ready || it.error != null }
                }
            }
            else -> Unit
        }
    }

    internal fun nativeHostState() = nativeKeeperController?.state?.value
    internal fun nativeHostFailureDiagnostic() = nativeKeeperController?.let {
        "keeper=${it.failureDiagnostic} receiver=${it.receiverFailureDiagnostic()}"
    }

    private val _start = MutableStateFlow(
        application.getSharedPreferences("kithmoot.display", android.content.Context.MODE_PRIVATE).let { preferences ->
            val (relays, relayChoices) = coldStartRelays { preferences.getString(it, null) }
            StartState(
                relays = relays,
                relayChoices = relayChoices,
                circleBoxes = preferences.getString("circleBoxes", "") ?: "",
                webAppAddress = preferences.getString("webAppAddress", null) ?: WebAppAddress.DEFAULT_ORIGIN,
                accountNetworkMode = networkPolicy.state.value.mode,
                accountNetworkError = networkPolicy.state.value.persistenceError,
                publicProfiles = networkPolicy.allowsNostr && preferences.getBoolean("publicProfiles", true),
                mirrorSelf = preferences.getBoolean(MIRROR_SELF, true),
                requireFleetwing = preferences.getBoolean(REQUIRE_FLEETWING, false),
                hideIpOnCalls = preferences.getBoolean(HIDE_IP_ON_CALLS, false),
                prioritiseSpeech = preferences.getBoolean(PRIORITISE_SPEECH, true),
                sendDeliveryReceipts = preferences.getBoolean(SEND_DELIVERY_RECEIPTS, true),
                // A stored choice of ForgeSworn's storage is removed once, here, and the notice says why.
                files = application.getSharedPreferences(MEDIA_STORAGE_PREFERENCES, android.content.Context.MODE_PRIVATE)
                    .let { files -> fileChoiceOf(files, retired = dev.forgesworn.kithmoot.session.retireForgeSwornStorage(files)) },
            )
        },
    )
    val start: StateFlow<StartState> = _start.asStateFlow()
    private val savedRoomObservation = SavedRoomObservation()
    private val guestAdmissionGate = GuestAdmissionGate()
    private var projectPreviewAccount: AccountSession? = null
    val guestAdmission: StateFlow<GuestAdmissionView?> = guestAdmissionGate.view

    /** The remembered background, read before [_room] because the room's first
     *  value carries it: a device that has chosen a sea must never come up on
     *  its owner's room, not even for the frame it takes to load a preference. */
    private val backgrounds = BackgroundPreference(
        SharedPreferencesBackgroundStore(
            application.getSharedPreferences("kithmoot.display", android.content.Context.MODE_PRIVATE),
        ),
    )
    private val _room = MutableStateFlow(RoomState(background = backgrounds.load()))
    private val roomLogos = (application as KithMootApplication).roomLogos
    val room: StateFlow<RoomState> = _room.asStateFlow()
    val notifications = dev.forgesworn.kithmoot.notifications.ChatNotifications(application)
    private val noticeRefresh = dev.forgesworn.kithmoot.notifications.ChatNoticeRefresh(viewModelScope,
        onFailure = { Log.w("KithMootNotice", "Open-room notification refresh unavailable") },
        refresh = notifications::refresh)
    fun notificationReading(reading: Boolean) { if (chatOnly || notifications.reading == reading) return; notifications.reading = reading; noticeRefresh.request() }
    fun notificationForeground(foreground: Boolean) { if (chatOnly || notifications.foreground == foreground) return; notifications.foreground = foreground; noticeRefresh.request() }

    /** See notifications/IncomingCallRingCoordinator.kt. One per open room,
     *  same as [notifications] above. */
    private val callRinger = dev.forgesworn.kithmoot.notifications.IncomingCallRingCoordinator(
        application, source = "room",
        onDecline = { roomId, callId, _ ->
            session?.takeIf { it.room.roomId == roomId }?.let { runCatching { it.declineCall(callId) } }
        },
    )
    // Declared before init, whose collectors run at once on Main.immediate.
    /** Held by Telecom: a phone call answered over this one. Remote sound is
     *  silenced (see the remote audio collector in startMedia) and a live
     *  microphone muted, so neither leaks into or over the phone call. */
    private val callHeld = MutableStateFlow(false)
    private val recordingHoldRevision = java.util.concurrent.atomic.AtomicLong()
    private val recordingVisibilityRevision = java.util.concurrent.atomic.AtomicLong()
    /** Whether [holdCall] muted the microphone, so [resumeCall] unmutes only that. */
    @Volatile private var micMutedForHold = false

    val callRingBanner: StateFlow<dev.forgesworn.kithmoot.notifications.IncomingCall?> get() = callRinger.banner
    fun dismissCallRingBanner() {
        val ringing = callRinger.banner.value
        callRinger.dismissBanner()
        ringing?.let { runCatching { session?.declineCall(it.id) } }
    }
    fun answerCallRingBanner() = callRinger.dismissBanner(answered = true)
    fun setCallRingForeground(foreground: Boolean) { callRinger.foreground = foreground }
    fun callRingMode(roomId: String) = callRinger.modeFor(roomId)
    fun setCallRingMode(roomId: String, mode: dev.forgesworn.kithmoot.notifications.CallRingMode) = callRinger.setMode(roomId, mode)

    private val roomNotifications = dev.forgesworn.kithmoot.notifications.RoomNotificationSettings(application)
    private var muteEnds: Job? = null

    /** A room's own notification choice (⋮ › Notifications, or a row's menu). */
    fun roomNotifyMode(roomId: String) = roomNotifications.mode(roomId)

    fun setRoomNotifyMode(roomId: String, mode: dev.forgesworn.kithmoot.notifications.RoomNotifyMode) {
        roomNotifications.setMode(roomId, mode)
        refreshMutes()
        if (mode == dev.forgesworn.kithmoot.notifications.RoomNotifyMode.NOTHING) quietRoom(roomId)
    }

    /** Mutes a room for one of the four lengths, and says until when. */
    fun muteRoom(roomId: String, length: dev.forgesworn.kithmoot.notifications.MuteLength) {
        val now = epochSeconds()
        val until = now + length.seconds
        roomNotifications.mute(roomId, until)
        refreshMutes()
        quietRoom(roomId)
        val zone = java.time.ZoneId.systemDefault()
        val is24Hour = android.text.format.DateFormat.is24HourFormat(getApplication())
        roomNotice("${dev.forgesworn.kithmoot.notifications.mutedUntilText(
            dev.forgesworn.kithmoot.notifications.RoomMute.Until(until), now, zone, java.util.Locale.getDefault(), is24Hour)}.")
    }

    fun unmuteRoom(roomId: String) {
        roomNotifications.unmute(roomId)
        refreshMutes()
        roomNotice("Unmuted.")
    }

    /** A muted room's message notice leaves the tray with its count, as the web's badges drop it. */
    private fun quietRoom(roomId: String) {
        dev.forgesworn.kithmoot.notifications.MessageNotices.cancel(getApplication(), roomId)
    }

    private fun roomNotice(text: String) {
        if (_stage.value == Stage.ROOM) note(text) else _start.update { it.copy(notice = text) }
    }

    /**
     * Reads every mute again, drops the ones that have ended, and looks again
     * the moment the next one ends, so an ended mute clears itself.
     */
    fun refreshMutes() {
        val now = epochSeconds()
        roomNotifications.prune(now)
        val mutes = roomNotifications.mutes(now)
        _start.update { if (it.mutedRooms == mutes) it else it.copy(mutedRooms = mutes) }
        _room.update { if (it.mute == mutes[it.roomId]) it else it.copy(mute = mutes[it.roomId]) }
        muteEnds?.cancel()
        muteEnds = roomNotifications.nextEnd(now)?.let { end ->
            viewModelScope.launch { delay((end - now) * 1000 + 250); refreshMutes() }
        }
    }

    init { refreshMutes() }
    fun openNotificationRoom(id: String) {
        if (!Regex("[a-f0-9]{64}").matches(id)) return
        if (_room.value.roomId == id && _stage.value == Stage.ROOM) {
            _room.update { it.copy(notificationChatRequest = it.notificationChatRequest + 1) }
        } else if (_start.value.savedRooms.none { it.id == id }) {
            return
        } else if (_stage.value == Stage.START) {
            reopenRoom(id)
        } else if (_stage.value == Stage.ROOM) {
            // Another room is open. A call there is kept by MainActivity,
            // which opens this one beside it instead, so this one has no call:
            // leave it and open the room the notice was for.
            leave()
            if (_stage.value != Stage.START) return
            viewModelScope.launch {
                _start.first { !it.busy }
                if (_stage.value == Stage.START) reopenRoom(id)
            }
        }
    }

    /** The room list and archived messages are not needed to answer a live call. */
    internal suspend fun openRoomForCallAnswer(id: String, withoutAudio: Boolean = false): Boolean {
        if (!Regex("[a-f0-9]{64}").matches(id)) return false
        if (isOpenRoom(id)) return true

        // Check the encrypted record before leaving the current room.
        val target = try {
            withContext(Dispatchers.IO) { savedRooms.get(id) }
        } catch (_: RoomStorageException) {
            storageFailed()
            return false
        } ?: return false
        // Restore can advance the account network generation and cancel an
        // entry in flight, even for a room joined under a local identity.
        awaitAccountRestored()
        if (isOpenRoom(id)) return true
        if (_stage.value == Stage.ROOM) {
            leave()
            if (_stage.value != Stage.START) return false
            start.first { !it.busy }
        }
        val answerContext = currentCoroutineContext()
        val attempt = DiagnosticEntry(target.name, id) { reopenRoom(id) }
        enter(label = target.name, opening = openingLine(target.name, "the room"),
            waitForRoomList = false, diagnostic = attempt) {
            answerContext.ensureActive()
            // A private route may need to finish its saved activation or withdrawal
            // before the room can open. Wait for that recovery and reread the record.
            if (linkConsents.all().any { it.roomId == id } || standaloneWokConsents.all().any { it.roomId == id }) {
                start.first { !it.loadingRooms }
            }
            val saved = savedRooms.get(id) ?: throw RoomRecoveryException("This room is no longer saved on this device.")
            openSaved(saved, deferCallMedia = withoutAudio)
        }
        return try {
            combine(stage, room, start) { _, _, _ ->
                when {
                    isOpenRoom(id) -> true
                    !_start.value.busy -> false
                    else -> null
                }
            }.mapNotNull { it }.first()
        } finally {
            if (!answerContext.isActive && diagnosticEntry === attempt && queuedEnter.waiting == null) stopOpening()
        }
    }

    private fun isOpenRoom(id: String) = _stage.value == Stage.ROOM && _room.value.roomId == id


    /**
     * Every renderable video track, keyed `device|role`.
     *
     * Kept apart from [RoomState] on purpose. Tracks arrive and vanish on
     * WebRTC's own threads at a rate that has nothing to do with the roster, and
     * folding them into the room state would rebuild every tile each time a
     * keyframe-worth of plumbing changed.
     *
     * Role, not the WebRTC track id, because a receiver's track id never
     * matches the sender's once a slot is swapped with `replaceTrack`, and a
     * renegotiation mints a fresh one regardless (H5, call reliability spec).
     */
    private val _videos = MutableStateFlow<Map<String, VideoTrack>>(emptyMap())
    val videos: StateFlow<Map<String, VideoTrack>> = _videos.asStateFlow()
    private val _audioActivity = MutableStateFlow(dev.forgesworn.kithmoot.media.CallAudioActivity())
    val audioActivity = _audioActivity.asStateFlow()
    val microphoneGate = dev.forgesworn.kithmoot.media.MicrophoneGateSettings.forDevice(application)

    private var sessionScope: CoroutineScope? = null
    private var closingChatComposer: Job? = null
    @Volatile private var ordinaryRoomNetwork: dev.forgesworn.kithmoot.account.AccountNetworkPolicy.Snapshot? = null
    private var pool: RelayPool? = null
    private var roomTrace: RelaySessionTrace? = null

    /** Debug exporter samples state outside retryable updates; values are not atomic. */
    fun recordTorTraceState(selected: Boolean) {
        val observer = roomTrace ?: return
        observer.record(RelayTraceEvent.CONSUMER_SNAPSHOT,
            _room.value.relaysUp.toLong(), (if (appVisible) 1L else 0L) +
                (if (session != null) 2L else 0L) + (if (selected) 4L else 0L))
        pool?.traceSnapshot()
    }
    private var nearbyOwner: RoomNearbyOwner? = null
    @Volatile private var freshNearbyOpening = false
    @Volatile private var freshNearbyRoomId: String? = null
    private class FreshNearbyEntry(val owner: RoomNearbyOwner, val mesh: RoomMeshTransport,
        val transport: RoomTransport, val route: RoomRoute, val relay: RelayPool?, val scope: CoroutineScope,
        val join: suspend (RoomSession) -> Unit)
    private var nearbyTransport: RoomMeshTransport? = null
    private var closingNearby: RoomNearbyOwner? = null
    /** The pool profiles are read from: the room's relays and the public
     *  profile relays. Separate from the room's own, which must never be
     *  widened to public relays by a lookup. */
    private var profilePool: RelayPool? = null
    /** The quiet wrapper over the pool when the room is a quiet one; chat rides through it in drops. */
    private var quietTransport: QuietTransport? = null
    private val nodeStore by lazy { dev.forgesworn.kithmoot.node.NodeStore.android(getApplication()) }
    private val nodeJoinIdentities by lazy { dev.forgesworn.kithmoot.node.NodeJoinIdentityStore.android(getApplication()) }
    private var nodeLiveRoom: dev.forgesworn.kithmoot.node.NodeLiveRoom? = null
    private var nodeMigrationJob: Job? = null
    private var pendingNodeMigration: Pair<RoomSession,SavedRoom>? = null

    private fun refreshNodeMigrationAvailability() {
        val saved=savedRoom
        val host=saved?.host(epochSeconds())
        val actor=accountSigner
        val maker=saved!=null&&saved.nodeRoom==null&&saved.route==RoomRoute.INTERNET&&!saved.anonymous&&
            host!=null&&host.delegation.isEmpty()&&Schnorr.publicKeyHex(host.inviterSecretKey)==saved.authority&&
            actor?.pubkey==saved.participant
        val available=maker&&saved!=null&&nodeStore.pair(saved.participant)!=null
        _room.update {it.copy(canMoveRoomToNode=available,roomMaker=maker)}
    }

    internal fun moveCurrentRoomToNode() {
        val live=session ?: return
        val source=savedRoom ?: return
        val owner=accountSigner ?: return
        val pair=nodeStore.pair(owner.pubkey) ?: return
        val work=roomWork ?: return
        if(source.nodeRoom!=null||nodeMigrationJob?.isActive==true)return
        if(_room.value.onCall||_room.value.callChanging) {showNotice("End this device’s call before moving the room. Other devices can finish their calls before following.");return}
        val root=source.host(epochSeconds())?.takeIf {it.delegation.isEmpty()&&Schnorr.publicKeyHex(it.inviterSecretKey)==source.authority}
            ?.inviterSecretKey?.copyOf() ?: return
        val epoch=live.epochKeys().epoch
        fun current()=session===live&&accountSigner===owner&&live.epochKeys().epoch==epoch&&savedRoom?.id==source.id
        _room.update {it.copy(movingRoomToNode=true,notice="Preparing your node for this room…")}
        nodeMigrationJob=viewModelScope.launch(Dispatchers.IO) {
            try {
                val devices=live.nodeMigrationDevices()
                val people=(roomMembers.knownParticipants(source.id)+source.policy?.members.orEmpty()+devices.map { credential ->
                    (verifyDeviceCredential(credential,source.id,epochSeconds()) as CredentialCheck.Valid).participant }).distinct()
                val client=dev.forgesworn.kithmoot.node.NodeClient(now=::epochSeconds,allowed=::current)
                val prepared=dev.forgesworn.kithmoot.node.prepareExistingNodeRoom(source,live.identity,root,epoch,devices,people,
                    live.removedParticipants().toList(),pair,owner,nodeStore,client,::current,::epochSeconds)
                check(current())
                backfillExistingNodeHistory(live, prepared.custody.node, ::current)
                work.announceNodeDestination(prepared.custody.node,::current)
                check(current())
                val latest=requireNotNull(savedRooms.get(source.id))
                val destination=dev.forgesworn.kithmoot.node.acceptExistingNodeDestination(latest,live.identity,prepared.custody.node,
                    requireNotNull(prepared.custody.grant),epoch,nodeStore,epochSeconds())
                checkNotNull(savedRooms.update(source.id) {it.withExistingNodeDestination(prepared.custody.node,epochSeconds())})
                resendHeldAfterMove += source.id
                if(!current())return@launch
                pendingNodeMigration=live to destination
                withContext(Dispatchers.Main.immediate) {followPendingNodeMigration()}
            } catch(cancelled:CancellationException) {throw cancelled}
            catch(error:Exception) {if(session===live)_room.update {it.copy(notice="This device has not moved yet. ${error.message?:"Reopen and retry."}")}}
            finally {root.fill(0);_room.update {if(it.roomId==source.id)it.copy(movingRoomToNode=false)else it}}
        }
        // A move that announced its destination and then failed here follows it like any other device.
        nodeMigrationJob?.invokeOnCompletion { viewModelScope.launch(Dispatchers.Main.immediate) {
            followCurrentDestination?.takeIf { it.first===live&&session===live }?.second?.invoke()
        } }
    }

    private suspend fun backfillExistingNodeHistory(live: RoomSession, node: dev.forgesworn.kithmoot.protocol.NodeRoomRecord,
        current: () -> Boolean) {
        if (savedRoom?.policy?.quiet == true) return
        val originals = live.nodeMigrationHistory()
        check(current())
        val target = dev.forgesworn.kithmoot.node.NodeRoomTransport.create(node,
            dev.forgesworn.kithmoot.account.LocalSigner(live.identity.deviceSecretKey),
            dev.forgesworn.kithmoot.node.NodeDoor.ROOM, ordinaryRelaySockets(), viewModelScope, ::epochSeconds, current)
        try {
            target.start()
            check(target.awaitReady()) { "The node has not authorised the history connection" }
            dev.forgesworn.kithmoot.node.copyExistingNodeHistory(originals, target, current, ::epochSeconds)
        } finally { target.close() }
    }

    private fun followPendingNodeMigration() {
        val pending = pendingNodeMigration ?: return
        if(session !== pending.first) { pendingNodeMigration=null; return }
        if(_room.value.onCall || _room.value.callChanging || leavingCall) {
            // Let in, and only waiting for the call: nothing is held while it lasts.
            if (pending.first.chatHeldForMove) {
                pending.first.releaseChatHold()
                _room.update { if (session === pending.first) it.copy(pendingHeldForMove = false, nodeFollow = null) else it }
                retryPendingChat()
            }
            return
        }
        pendingNodeMigration=null
        reopenRoom(pending.second.id)
    }

    /** Waiting for the delay before this device asks again to follow its room's move. */
    private var nodeFollowRetry: Job? = null
    /** Rooms this device has just moved or followed: their first session on the node sends what
     * waited for the move, signing afresh any message past its automatic offers. */
    private val resendHeldAfterMove: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** The open room's own follower, so a move this device began and could not finish follows the
     * destination it announced rather than staying held. */
    private var followCurrentDestination: Pair<RoomSession,()->Unit>? = null

    private fun followExistingNodeDestination(source:SavedRoom,live:RoomSession,raw:JsonObject,
        grants:()->Collection<JsonObject>,backoff:dev.forgesworn.kithmoot.node.NodeFollowBackoff) {
        if(session !== live || source.nodeRoom!=null || _room.value.movingRoomToNode || nodeMigrationJob?.isActive==true)return
        // Already let in and only waiting for a call to end.
        if(pendingNodeMigration?.first===live)return
        val node=dev.forgesworn.kithmoot.protocol.NodeRooms.read(raw,epochSeconds(),source.authority) ?: return
        if(!dev.forgesworn.kithmoot.node.existingNodeMatches(source,node))return
        nodeFollowRetry?.cancel(); nodeFollowRetry=null
        val host=java.net.URI(node.origin).host
        val actor=accountSigner
        val sourceEpoch=live.epochKeys().epoch
        fun current()=session===live&&accountSigner===actor&&savedRoom?.id==source.id&&live.epochKeys().epoch==sourceEpoch
        // Never a one-off notice that goes: the room says so for as long as it waits.
        _room.update { if(session===live)it.copy(nodeFollow=dev.forgesworn.kithmoot.node.NodeFollowWords.waiting(host),pendingHeldForMove=true)else it }
        nodeMigrationJob=viewModelScope.launch(Dispatchers.IO) {
            try {
                val carried=grants().firstOrNull { dev.forgesworn.kithmoot.protocol.NodeRooms.verifyGrant(it,node,live.identity.devicePubkey,epochSeconds()) }
                val issued=if(carried!=null)null else try {
                    val client=dev.forgesworn.kithmoot.node.NodeClient(now=::epochSeconds,allowed=::current)
                    val access=client.access(node,null,dev.forgesworn.kithmoot.account.LocalSigner(live.identity.deviceSecretKey))
                    require(access is dev.forgesworn.kithmoot.node.NodeAccess.Active)
                    access.grant.event.toJson()
                } catch(failure:dev.forgesworn.kithmoot.node.NodeRequestException) {
                    if(failure.status !in listOf(400,403))throw failure
                    null
                }
                val grant=carried ?: issued ?: run {
                    val client = dev.forgesworn.kithmoot.node.NodeClient(now = ::epochSeconds, allowed = ::current)
                    nodeVeilController.authoriseRoomDevice(node, live.identity, client, ::current, ::epochSeconds)
                    dev.forgesworn.kithmoot.node.joinNodeAsGuest(node,live.identity,nodeStore,ordinaryRelaySockets(),::current,::epochSeconds,source.name).grant
                }
                    ?: error("This device needs a node grant")
                check(current())
                val latest=requireNotNull(savedRooms.get(source.id))
                val epoch=live.epochKeys().epoch
                backfillExistingNodeHistory(live, node, ::current)
                check(current())
                val destination=dev.forgesworn.kithmoot.node.acceptExistingNodeDestination(latest,live.identity,node,grant,epoch,nodeStore,epochSeconds())
                check(current())
                checkNotNull(savedRooms.update(source.id) { it.withExistingNodeDestination(node,epochSeconds()) })
                resendHeldAfterMove += source.id
                backoff.reset()
                if(!current())return@launch
                pendingNodeMigration=live to destination
                if(_room.value.onCall || _room.value.callChanging || leavingCall) {
                    _room.update { it.copy(notice="This room is moving to $host. This device will follow after its call ends.") }
                }
                // On a call this only lifts the hold; otherwise it moves now.
                withContext(Dispatchers.Main.immediate) { followPendingNodeMigration() }
            } catch(timeout:TimeoutCancellationException) {
                // No keeper answered in time, or the node did not connect: wait and ask again.
                scheduleNodeFollow(source,live,raw,grants,backoff)
            } catch(cancelled:NodeVeilCancelled) {
                if (current()) _room.update { it.copy(nodeFollow = "Open the room's Node invitation to finish Veil membership.") }
                throw cancelled
            } catch(cancelled:CancellationException) { throw cancelled }
            catch(_:Exception) { scheduleNodeFollow(source,live,raw,grants,backoff) }
        }
    }

    /** Asks again after the next backoff step while this room stays open here. */
    private fun scheduleNodeFollow(source:SavedRoom,live:RoomSession,raw:JsonObject,
        grants:()->Collection<JsonObject>,backoff:dev.forgesworn.kithmoot.node.NodeFollowBackoff) {
        if(session!==live||savedRoom?.id!=source.id)return
        val wait=backoff.next()
        nodeFollowRetry?.cancel()
        nodeFollowRetry=viewModelScope.launch(Dispatchers.Main.immediate) {
            delay(wait)
            if(session===live) followExistingNodeDestination(source,live,raw,grants,backoff)
        }
    }

    /** A reconnect asks again at once rather than after the rest of the wait. */
    private fun followNodeAfterReconnect(follow:()->Unit) {
        val waiting=nodeFollowRetry ?: return
        if(!waiting.isActive)return
        waiting.cancel(); nodeFollowRetry=null
        follow()
    }

    /** A destination this copy confirms: hold what this person sends, keep it, and follow it. */
    private fun noteAnnouncedNode(record:SavedRoom,live:RoomSession,node:dev.forgesworn.kithmoot.protocol.NodeRoomRecord) {
        if(pendingNodeMigration?.first===live)return
        live.holdChatForMove()
        val host=java.net.URI(node.origin).host
        _room.update { if(session===live)it.copy(nodeFollow=dev.forgesworn.kithmoot.node.NodeFollowWords.waiting(host),pendingHeldForMove=true)else it }
        viewModelScope.launch(Dispatchers.IO) {
            val kept=runCatching { savedRooms.update(record.id) { it.withAnnouncedNode(node) } }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main.immediate) { if(session===live&&savedRoom?.id==kept.id&&savedRoom?.nodeRoom==null)savedRoom=kept }
        }
    }

    /** A destination this copy cannot confirm or check: say so, never follow it, never hold a message for it. */
    private fun noteUnconfirmedNode(live:RoomSession,words:String) {
        _room.update { if(session===live&&!it.pendingHeldForMove)it.copy(nodeFollow=words)else it }
    }

    private var nodeManagedCall: dev.forgesworn.kithmoot.node.NodeManagedCall? = null
    /**
     * This opening's mark in [dev.forgesworn.kithmoot.notifications.ActiveRoomRegistry].
     * A node room marks itself open before its session starts and again once
     * it is live; both are the one lease, and [closeSession] releases it once.
     */
    private val openMarks = dev.forgesworn.kithmoot.notifications.RoomOpenMarks()

    private fun markOpen(roomId: String) = openMarks.open(roomId)
    private var nodeColdSweep: Job? = null
    private var nodeColdCheckAt = Long.MIN_VALUE
    private val nodeActionBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private fun usesPairedNode(participant: String, node: dev.forgesworn.kithmoot.protocol.NodeRoomRecord): Boolean = runCatching {
        nodeStore.pair(participant)?.let { it.origin == node.origin && it.serviceKey == node.serviceKey } == true
    }.getOrDefault(false)

    private fun updateNodeHosted(runtime: dev.forgesworn.kithmoot.node.NodeLiveRoom) {
        if (nodeLiveRoom !== runtime || _room.value.roomId != runtime.node.room) return
        val held = nodeStore.custody(_room.value.selfParticipant, runtime.node.room)
        val state = held?.keeper?.let { dev.forgesworn.kithmoot.node.NodeKeeperState.read(it, runtime.node) }
        _room.update { current -> if (nodeLiveRoom !== runtime) current else current.copy(nodeHosted =
            dev.forgesworn.kithmoot.node.NodeHostedRoomView(java.net.URI(runtime.node.origin).host, runtime.keeper != null,
                busy = nodeActionBusy.get(), pendingClose = held?.pendingClose != null,
                message = if (runtime.inbox?.trouble?.value == true) "The node has not confirmed this action. Retry while the keeper is online." else null,
                members = state?.members.orEmpty().filter { it != current.selfParticipant }.map { it to letInLabel(it) },
                requests = runtime.inbox?.requests?.value.orEmpty(), existingRoom=runtime.node.existing!=null, destruct=runtime.node.existing?.destruct?:true,
                hasVeilRoster = runtime.keeper != null && held?.wire?.containsKey("veil") == true,
                pairedNode = usesPairedNode(current.selfParticipant, runtime.node))) }
    }
    internal fun answerNodeAdmission(id: String, admit: Boolean) = runNodeAction { runtime, _ ->
        if (admit) runtime.inbox?.admit(id) else runtime.inbox?.decline(id)
    }
    internal fun removeNodeMember(person: String) = runNodeAction { runtime, live ->
        requireNotNull(runtime.rekeys).remove(person, live)
        // The account's other devices keep this room too: they hear of the removal at once.
        changeRoomBookmarks { shareOwners(it) }
    }
    internal suspend fun privateNodeVeilRoster(room: String): String? {
        val runtime = nodeLiveRoom ?: return null
        val live = session ?: return null
        val actor = accountSigner ?: return null
        fun current() = runtime.node.room == room && nodeLiveRoom === runtime && session === live &&
            accountSigner === actor && runtime.keeper != null && runtime.permitted() &&
            _room.value.nodeHosted?.pendingClose == false &&
            (runtime.node.endsAt ?: Long.MIN_VALUE) > epochSeconds()
        if (!current()) return null
        val roster = withContext(Dispatchers.IO) {
            val held = nodeStore.custody(live.identity.participant, room)
            held?.takeIf { it.pendingClose == null && it.node.event.id == runtime.node.event.id }?.veil?.roster(runtime.node)
        }
        return roster?.takeIf { current() }?.toString()
    }
    internal fun openNodePollHost(): NodePollHost? {
        val runtime = nodeLiveRoom ?: return null
        val live = session ?: return null
        val actor = accountSigner
        val participant = live.identity.participant
        fun current(): Boolean = nodeLiveRoom === runtime && session === live && accountSigner === actor && runtime.permitted() &&
            _room.value.nodeHosted?.pendingClose == false && (runtime.node.endsAt?.let { it > epochSeconds() } ?: true)
        if (runtime.keeper == null || !current()) return null
        return NodePollHost(runtime.node, selectedWebApp.joinBase, ::epochSeconds, ::current, loadGroups = {
            nodeStore.pair(participant)?.takeIf { it.origin == runtime.node.origin && it.serviceKey == runtime.node.serviceKey }
                ?.let { dev.forgesworn.kithmoot.node.NodeVeilGroups.android(getApplication<Application>(), it).read() }.orEmpty()
        }) {
            nodeStore.custody(participant, runtime.node.room)?.takeIf {
                it.node.event.id == runtime.node.event.id && it.pendingClose == null && it.pendingRekey == null
            }?.rootKey
        }
    }
    internal fun openNodeIntroductions(): dev.forgesworn.kithmoot.node.NodeIntroductionHost? {
        val runtime = nodeLiveRoom ?: return null
        val live = session ?: return null
        val actor = accountSigner?.takeIf { it.pubkey == live.identity.participant } ?: return null
        fun current(): Boolean = nodeLiveRoom === runtime && session === live && accountSigner === actor && runtime.permitted() &&
            _room.value.nodeHosted?.pendingClose == false && (runtime.node.endsAt?.let { it > epochSeconds() } ?: true)
        if (!current()) return null
        val node = runtime.node
        val pair = nodeStore.pair(actor.pubkey)?.takeIf { it.origin == node.origin && it.serviceKey == node.serviceKey }
        val keeper = runtime.keeper != null
        val groups = pair?.let { dev.forgesworn.kithmoot.node.NodeVeilGroups.android(getApplication<Application>(), it, sponsorship = true) }
        val store = if (keeper) dev.forgesworn.kithmoot.node.NodeIntroductions.android(getApplication<Application>(), actor.pubkey, node, { id ->
            dev.forgesworn.kithmoot.node.NodeVeilGroups.members(groups?.read().orEmpty(), id)
        }) else null
        return dev.forgesworn.kithmoot.node.NodeIntroductionHost(node, actor, store, pair, groups, ::epochSeconds, ::current,
            root = {
                if (!keeper) null else nodeStore.custody(actor.pubkey, node.room)?.takeIf {
                    it.node.event.id == node.event.id && it.pendingClose == null && it.pendingRekey == null
                }?.rootKey
            }, blocked = { key ->
                deviceBlocks?.contains(key) == true || signetContacts?.state?.value?.blocked?.contains(key) == true
            })
    }
    internal fun openNodeModeratorEndorsements(): dev.forgesworn.kithmoot.node.NodeModeratorHost? {
        val runtime = nodeLiveRoom ?: return null
        val live = session ?: return null
        val work = roomWork ?: return null
        val actor = accountSigner
        val participant = live.identity.participant
        val node = runtime.node
        fun current() = nodeLiveRoom === runtime && session === live && roomWork === work && accountSigner === actor &&
            runtime.permitted() && _room.value.nodeHosted?.pendingClose == false &&
            (node.endsAt?.let { it > epochSeconds() } ?: true)
        if (!current()) return null
        val store = if (runtime.keeper != null && work.moderator) {
            dev.forgesworn.kithmoot.node.NodeModeratorEndorsements.android(getApplication<Application>(), participant, node)
        } else null
        return dev.forgesworn.kithmoot.node.NodeModeratorHost(node, store, {
            nodeStore.custody(participant, node.room)?.takeIf {
                it.node.event.id == node.event.id && it.pendingClose == null && it.pendingRekey == null
            }?.rootKey?.copyOf()
        }, ::epochSeconds, ::current, work::moderatorEndorsementCall, {
            work.moderatorCandidates().map { it to letInLabel(it) }
        }, {
            work.appointedModerators().map { it to letInLabel(it) }
        }, work::appointEndorsedModerator, work::revokeModerator)
    }
    internal fun closeNodeRoom() = runNodeAction { runtime, live ->
        val actor = accountSigner
        fun current() = nodeLiveRoom === runtime && session === live && accountSigner === actor
        val client = dev.forgesworn.kithmoot.node.NodeClient(now = ::epochSeconds, allowed = ::current)
        val closer = dev.forgesworn.kithmoot.node.NodeRoomCloser(runtime.node, live.identity.participant, nodeStore,
            client::close, { selfDestruct(runtime.node.room, force = true) }, ::current, ::epochSeconds)
        closer.stage(live::epochKeys); runtime.pause(); updateNodeHosted(runtime); closer.retry()
        refreshNodeSettings()
    }
    private fun runNodeAction(action: suspend (dev.forgesworn.kithmoot.node.NodeLiveRoom, RoomSession) -> Unit) {
        val runtime = nodeLiveRoom ?: return
        val live = session ?: return
        if (runtime.keeper == null || !nodeActionBusy.compareAndSet(false, true)) return
        updateNodeHosted(runtime)
        viewModelScope.launch(Dispatchers.IO) {
            try { check(nodeLiveRoom === runtime && session === live); action(runtime, live) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (nodeLiveRoom === runtime) showNotice("The node action is unfinished. Reopen the room to resume its saved state.") }
            finally { nodeActionBusy.set(false); updateNodeHosted(runtime) }
        }
    }
    private val nodeSettingsController by lazy { dev.forgesworn.kithmoot.node.NodeSettingsController(nodeStore,
        { accountSigner?.takeIf { _start.value.account?.pubkey == it.pubkey } }) }
    internal val nodeSettings get() = nodeSettingsController.state
    private val nodeJoinController = dev.forgesworn.kithmoot.node.NodeJoinController(viewModelScope)
    internal val nodeJoin get() = nodeJoinController.view
    private val nodeVeilController = NodeVeilController()
    internal val nodeVeil get() = nodeVeilController.view
    internal fun submitNodeVeil(request: VeilDeviceRequest, text: String) = nodeVeilController.submit(request, text)
    internal fun refreshNodeVeil(request: VeilDeviceRequest) = nodeVeilController.refresh(request)
    internal fun cancelNodeVeil() {
        if (nodeJoin.value?.busy == true) stopNodeJoin() else nodeVeilController.cancel()
    }
    private val _nodeHostChoice = MutableStateFlow<dev.forgesworn.kithmoot.node.NodeHostChoice?>(null)
    internal val nodeHostChoice = _nodeHostChoice.asStateFlow()
    internal fun cancelNodeHostChoice() { _nodeHostChoice.value = null }
    internal fun chooseRelayRoom() {
        val choice = _nodeHostChoice.value ?: return
        _nodeHostChoice.value = null
        startRelayRoom(choice.mode)
    }
    /** Deciding whether a node link names the account's own room, before it is offered. */
    private var nodeOfferCheck: Job? = null
    internal fun cancelNodeJoin() {
        nodeOfferCheck?.cancel(); nodeOfferCheck = null
        nodeJoinController.cancel(); nodeVeilController.cancel()
    }
    /** Rooms whose ask the person stopped: offered again, they wait for the
     *  Ask button instead of asking straight away, so tapping the room in
     *  Chats never drops the person back into the same wait. Memory only. */
    private val nodeAsksStopped = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    /** The room whose offer is the account's own, so asks without a tap. */
    @Volatile private var ownNodeOffer: String? = null
    /** The person closed the ask dialog: stop asking, and do not ask again unprompted.
     *  Closing a stranger's dialog records nothing, so the room still asks
     *  straight away once it shows up as the account's own. */
    internal fun stopNodeJoin() {
        nodeJoin.value?.node?.room?.takeIf { it == ownNodeOffer }?.let(nodeAsksStopped::add)
        cancelNodeJoin()
    }

    /**
     * Offer a node room's link. When the signed-in account already keeps the
     * room, its ask goes to the keeper at once, without the stranger's
     * confirmation; the keeper lets the account's devices in. Waits for the
     * saved account first, so a link that started the app is not taken for a
     * stranger's.
     */
    private fun offerNodeRoom(offer: dev.forgesworn.kithmoot.node.NodeJoinView) {
        nodeOfferCheck = viewModelScope.launch {
            awaitAccountRestored()
            val actor = accountSigner
            val account = actor?.pubkey
            if (offer.contactAccount != null && offer.contactAccount != account) return@launch
            suspend fun keeps(listed: Collection<String>) = account != null && withContext(Dispatchers.IO) { runCatching {
                dev.forgesworn.kithmoot.node.accountKeepsNodeRoom(offer.node, account, listed, savedRooms.get(offer.node.room)?.participant,
                    nodeStore.custody(account, offer.node.room) != null)
            }.getOrDefault(false) }
            val listed = _start.value.roomBookmarks.rooms.map { it.roomId }.takeIf { roomBookmarks?.identity == account }.orEmpty()
            val own = keeps(listed)
            Log.i(JOIN_LOG, "node link offered: own=$own signedIn=${account != null} listed=${offer.node.room in listed} existing=${offer.node.existing != null}")
            val stopped = own && offer.node.room in nodeAsksStopped
            ownNodeOffer = offer.node.room.takeIf { own }
            nodeJoinController.offer(if (stopped) offer.copy(message = dev.forgesworn.kithmoot.node.OWN_ASK_STOPPED) else offer)
            if (own && !stopped && accountSigner === actor) askToJoinNode()
            if (own || account == null) return@launch
            // Offered as a stranger's: the room may yet turn up in the account's list.
            if (!awaitAccountRoom(account, offer.node.room)) return@launch
            val held = nodeJoin.value
            if (held?.node?.room != offer.node.room || accountSigner !== actor || offer.node.room in nodeAsksStopped) return@launch
            Log.i(JOIN_LOG, "node link is the account's own after all: busy=${held.busy}")
            ownNodeOffer = offer.node.room
            nodeJoinController.offer(offer)
            askToJoinNode()
        }
    }

    /**
     * Whether [roomId] turns up in the signed-in account's room list soon
     * after its link was offered as a stranger's. A room another of the
     * person's devices has just made reaches this phone as a bookmark the
     * list may not hold yet: the lookup after a cold start can take as long
     * as its slowest relay, and a live subscription can have stopped. Missing
     * it left the person's own phone asking a keeper for a room it could let
     * itself into. Runs one fresh lookup, then watches the list.
     */
    private suspend fun awaitAccountRoom(account: String, roomId: String): Boolean {
        val bookmarks = roomBookmarks?.takeIf { it.identity == account } ?: return false
        val scope = roomBookmarkScope ?: return false
        return withTimeoutOrNull(OWN_ROOM_LOOKUP_MS) {
            bookmarks.state.first { it.ready || it.error != null }
            if (bookmarks.state.value.rooms.none { it.roomId == roomId }) {
                // Not tied to this wait: a lookup stopped halfway would leave room sync stuck.
                scope.launch {
                    try { bookmarks.refresh() }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* The offer stays a stranger's. */ }
                }
            }
            bookmarks.state.first { snapshot -> snapshot.rooms.any { it.roomId == roomId } }
            true
        } ?: false
    }
    internal fun askToJoinNode() {
        val actor = accountSigner
        val networkToken = networkPolicy.token()
        val offer = nodeJoin.value
        nodeJoinController.request(_stage.value == Stage.START,
            allowed = { accountSigner === actor && networkPolicy.current(networkToken) &&
                (offer?.contactAccount == null || offer.contactAccount == actor?.pubkey &&
                    offer.contactPeer?.let { peer -> signetContacts?.let { !blockedFor(it, peer) } } == true) },
            enter = { request -> enter(opening = "Asking to join…", nodeAdmission = true,
                diagnostic = DiagnosticEntry("Room invitation", offer?.node?.room, ::askToJoinNode)) {
                try { request() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { throw RoomRecoveryException(dev.forgesworn.kithmoot.node.nodeAskStoppedHere(error)
                    ?: "The node room could not be opened. Your saved admission can be retried.").also { it.initCause(error) } }
            } },
            guard = { networkPolicy.guardJob(networkToken, it) },
            ask = ask@{ offer, current, waiting ->
                val original = savedRooms.get(offer.node.room)
                // Never replaces a saved copy that cannot confirm this destination; removing it first makes a fresh guest.
                if (original != null && original.nodeRoom?.event?.id != offer.node.event.id &&
                    !dev.forgesworn.kithmoot.node.existingNodeMatches(original, offer.node))
                    throw dev.forgesworn.kithmoot.node.NodeJoinRefusal(dev.forgesworn.kithmoot.node.NodeFollowWords.UNCONFIRMED_LINK)
                val heldAdmission = dev.forgesworn.kithmoot.node.savedNodeAdmission(
                    offer.node, original, actor?.pubkey, epochSeconds(), nodeStore::custody)
                if (heldAdmission != null) {
                    check(current())
                    if (original != null) return@ask original
                    val keeper = requireNotNull(actor)
                    if (roomBookmarks?.takeIf { it.identity == keeper.pubkey }?.forgotten(offer.node.room) == true)
                        throw RoomRecoveryException("This room was removed from your account's room list.")
                    val creator = dev.forgesworn.kithmoot.node.NodeRoomCreator(nodeStore, nodeJoinIdentities,
                        dev.forgesworn.kithmoot.node.NodeClient(now = ::epochSeconds, allowed = current), current, ::epochSeconds, nodeVeilController)
                    val created = creator.complete(offer.node.room, keeper)
                    require(created.custody.node.event.id == offer.node.event.id && created.custody.device == heldAdmission.device)
                    val restored = created.saved(selectedWebApp.joinBase, accountListedName(offer.node.room, keeper.pubkey).orEmpty(), epochSeconds())
                    check(current())
                    savedRooms.saveNew(restored)
                    check(current())
                    return@ask restored
                }
                val who = original?.identity(epochSeconds(), actor)
                    ?: nodeJoinIdentities.identity(offer.node, actor, ::epochSeconds, current)
                val client = dev.forgesworn.kithmoot.node.NodeClient(now = ::epochSeconds, allowed = current)
                nodeVeilController.authoriseRoomDevice(offer.node, who, client, current, ::epochSeconds)
                var ownFailure: String? = null
                val held = (if (original == null) ownNodeAdmission(offer.node, who, actor, current) { ownFailure = it } else null)
                    ?: dev.forgesworn.kithmoot.node.joinNodeAsGuest(offer.node, who, nodeStore, ordinaryRelaySockets(),
                    current, ::epochSeconds, onWaiting = { deadline ->
                        waiting(deadline)
                        ownFailure?.let { nodeJoinController.explain(dev.forgesworn.kithmoot.node.ownAskWaitingWords(it)) }
                    })
                check(current())
                val secret = held.roomSecret
                val saved = try { dev.forgesworn.kithmoot.node.savedNodeGuestAdmission(original, who, offer.node, secret,
                    held.epochHint, offer.url, offer.node.event.createdAt, actor != null,
                    listedName = if (offer.node.existing == null) accountListedName(offer.node.room, actor?.pubkey) else null) } finally { secret.fill(0) }
                require(savedRooms.get(offer.node.room)?.json == original?.json) { "The saved room changed while asking to join" }
                check(current()); savedRooms.save(saved); check(current())
                saved
            },
            admitted = { saved, openAfterAdmission ->
                nodeAsksStopped.remove(saved.id)
                if (openAfterAdmission && _stage.value == Stage.START && session == null) openSaved(saved)
                else {
                    refreshSavedRooms()
                    if (_stage.value == Stage.ROOM) note("Room added to your rooms. Open it when you are ready.")
                    else _start.update { it.copy(notice = "Room added to your rooms. Open it when you are ready.") }
                }
            })
    }
    /** What the signed-in [account]'s room list calls [roomId]: the name another of the account's
     *  devices gave a room on a node, whose link carries none. Null for another account's list. */
    private fun accountListedName(roomId: String, account: String?): String? =
        if (account == null || roomBookmarks?.identity != account) null
        else _start.value.roomBookmarks.rooms.firstOrNull { it.roomId == roomId }?.name

    /** With the owner key and secret the account's bookmark carries for a room it made on a node,
     *  this phone lets itself in as the device that made the room did, so none of the account's
     *  other devices need be online. Null leaves the ask to the room's keeper. */
    private suspend fun ownNodeAdmission(node: dev.forgesworn.kithmoot.protocol.NodeRoomRecord, who: dev.forgesworn.kithmoot.session.RoomIdentity,
        actor: ParticipantSigner?, current: () -> Boolean, failed: (String) -> Unit = {}): dev.forgesworn.kithmoot.node.NodeCustody? {
        fun skip(why: String): dev.forgesworn.kithmoot.node.NodeCustody? { Log.i(JOIN_LOG, "own node admission skipped: $why"); return null }
        if (actor == null) return skip("signed out")
        if (who.participant != actor.pubkey) return skip("saved identity is another participant")
        if (roomBookmarks?.identity != actor.pubkey) return skip("account room list not loaded")
        if (node.existing != null) return skip("room was moved onto the node")
        val bookmark = _start.value.roomBookmarks.rooms.firstOrNull { it.roomId == node.room } ?: return skip("room not in the account room list")
        // The account made this room: from here on the person is told why the phone could not let itself in.
        val owner = bookmark.owner ?: run { failed("your account's room list does not hold this room's keys"); return skip("no owner key") }
        val secret = bookmark.admission ?: run { failed("your account's room list does not hold this room's keys"); return skip("no admission secret") }
        if (owner.removed.isNotEmpty()) { failed("someone was removed from the room, so only a keeper can let devices in"); return skip("someone was removed") }
        return try {
            withContext(Dispatchers.IO) {
                val client = dev.forgesworn.kithmoot.node.NodeClient(now = ::epochSeconds, allowed = current)
                val attempt = suspend { dev.forgesworn.kithmoot.node.admitOwnNodeDevice(node, who, owner, secret, nodeStore,
                    { event, authority -> client.postGrant(node, event, authority) }, current, ::epochSeconds, nodeJoinIdentities) }
                // A lost reply is met once straight away by sending the same grant again.
                try { attempt() } catch (lost: java.io.IOException) {
                    if (lost is dev.forgesworn.kithmoot.node.NodeRequestException && !lost.retryable) throw lost
                    attempt()
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
            Log.w(JOIN_LOG, "own node admission failed: ${error.javaClass.simpleName} ${(error as? dev.forgesworn.kithmoot.node.NodeRequestException)?.let { "${it.status} ${it.code}" } ?: ""}")
            failed(dev.forgesworn.kithmoot.node.ownAdmissionFailure(error)); null
        }
    }
    internal fun chooseNodeRoom(groupId: String? = null) {
        val choice = _nodeHostChoice.value ?: return
        val actor = accountSigner ?: return
        val group = groupId?.let { id -> choice.groups.firstOrNull { it.id == id } ?: return }
        val networkToken = networkPolicy.token()
        _nodeHostChoice.value = null
        val name = _start.value.roomName
        val length = _start.value.conferenceLength
        val duration = _start.value.roomDurationSeconds
        if (choice.pendingRoom == null && length == ConferenceLength.CUSTOM && duration < 60) { _start.update { it.copy(error = "Choose at least one minute for the room lifetime.") }; return }
        enter(opening = if (choice.pendingRoom == null) "Starting a room on your node…" else "Resuming your node room…") {
            val pair = requireNotNull(nodeStore.pair(actor.pubkey))
            fun current() = accountSigner === actor && networkPolicy.current(networkToken)
            check(current() && pair.origin == choice.origin)
            if (group != null) {
                val groups = NodeVeilGroups.android(getApplication<Application>(), pair).read()
                val currentGroup = groups.firstOrNull { it.id == group.id }
                if (currentGroup?.name != group.name || NodeVeilGroups.members(groups, group.id) != group.members) {
                    throw RoomRecoveryException("The saved Veil group changed. Open New room and choose the group again.")
                }
            }
            val creator = dev.forgesworn.kithmoot.node.NodeRoomCreator(nodeStore, nodeJoinIdentities,
                dev.forgesworn.kithmoot.node.NodeClient(now = ::epochSeconds, allowed = ::current), ::current, ::epochSeconds, nodeVeilController)
            val at = epochSeconds()
            val ends = length.endsFrom(at, duration) ?: (at + 3600).takeIf { group != null }
            val room = choice.pendingRoom ?: creator.prepare(pair, actor, ends,
                pendingModerationAt = System.currentTimeMillis().takeIf { choice.mode.moderated },
                pendingLiveAudio = choice.mode == NewRoomCallMode.LIVE_AUDIO, veilMembers = group?.members).node.room
            val created = creator.complete(room, actor)
            check(current())
            val saved = created.saved(selectedWebApp.joinBase, name, epochSeconds())
            savedRooms.save(saved); openSaved(saved)
        }
    }
    internal fun refreshNodeSettings() { viewModelScope.launch(Dispatchers.IO) { nodeSettingsController.refreshLocal(); refreshNodeMigrationAvailability() } }
    internal fun refreshNodeStatus() { viewModelScope.launch(Dispatchers.IO) { nodeSettingsController.refreshStatus() } }
    internal fun confirmNodePairing() { viewModelScope.launch(Dispatchers.IO) { nodeSettingsController.confirmPairing(); nodeSettingsController.refreshLocal(); refreshNodeMigrationAvailability() } }
    internal fun cancelNodePairing() = nodeSettingsController.cancelPairing()
    internal fun unpairKithmootNode() { viewModelScope.launch(Dispatchers.IO) {
        try { nodeSettingsController.unpair() } catch (_: Exception) { showNotice("The saved node pairing could not be removed. Try again.") }
    } }
    internal fun checkNodeOperation(reference: dev.forgesworn.kithmoot.node.NodeOperationRef) {
        viewModelScope.launch(Dispatchers.IO) { nodeSettingsController.checkOperation(reference) }
    }
    internal fun forgetNodeOperation(reference: dev.forgesworn.kithmoot.node.NodeOperationRef) {
        viewModelScope.launch(Dispatchers.IO) {
            try { nodeSettingsController.forgetOperation(reference) } catch (_: Exception) { showNotice("The closure reference could not be removed. Try again.") }
        }
    }
    private val _spryPairingRequest = MutableStateFlow<dev.forgesworn.kithmoot.media.SpryPairLink?>(null)
    internal val spryPairingRequest = _spryPairingRequest.asStateFlow()
    private val _spryPairingBusy = MutableStateFlow(false)
    internal val spryPairingBusy = _spryPairingBusy.asStateFlow()
    internal fun cancelSpryPairing() { if (!_spryPairingBusy.value) _spryPairingRequest.value = null }
    internal fun confirmSpryPairing() {
        val link = _spryPairingRequest.value ?: return
        if (_spryPairingBusy.value) return
        val account = _start.value.account?.pubkey
        _spryPairingBusy.value = true
        viewModelScope.launch {
            try {
                val pair = dev.forgesworn.kithmoot.media.SpryClient.pair(link, account)
                if (_start.value.account?.pubkey != account) {
                    dev.forgesworn.kithmoot.media.SpryClient.revoke(pair)
                    showNotice("The account changed. Open Spry and pair again.")
                } else {
                    val previous = try { withContext(Dispatchers.IO) {
                        val store = dev.forgesworn.kithmoot.media.SpryPairingStore(getApplication())
                        runCatching { store.readId() }.getOrNull().also { store.save(pair) }
                    } }
                    catch (error: Exception) { runCatching { dev.forgesworn.kithmoot.media.SpryClient.revoke(pair) }; throw error }
                    // The open room rebuilds its access on the new pairing first; only then do the old one's
                    // expired records stop gating, so the old access never runs ungated.
                    val live = session
                    session = null
                    session = live
                    if (previous != pair.id) withContext(Dispatchers.IO) {
                        if (previous != null) runCatching { spryWithdrawals.forgetPairing(previous, expiredOnly = true) }
                        // The current pairing changed: damaged entries go with the old one's expired records.
                        runCatching { spryWithdrawals.forgetDamaged() }
                    }
                    showNotice("Spry paired on this device. Your calls use it, and it is shared automatically in rooms you make.")
                    if (account != null) {
                        val sync = spryAccountSync
                        roomBookmarkScope?.launch {
                            if (sync != null && _start.value.account?.pubkey == account) {
                                val synced = sync.save(pair)
                                if (_start.value.account?.pubkey == account) showNotice(if (synced)
                                    "Spry paired for your Nostr account. Your other signed-in devices can load it."
                                else "Spry paired on this device. Account sync needs your signer and relays; tap Sync Spry to retry.")
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { showNotice("Spry could not be paired. Open Spry on your node and pair again.") }
            finally { _spryPairingRequest.value = null; _spryPairingBusy.value = false }
        }
    }
    private var spryAccess: dev.forgesworn.kithmoot.media.SpryRoomAccess? = null
    /** The open engine's ICE servers: the only caller of `updateIceServers`. */
    @Volatile private var iceSelector: dev.forgesworn.kithmoot.media.CallIceSelector? = null
    /** The open engine's use of a discovered public call relay at each join. */
    @Volatile private var publicRoute: dev.forgesworn.kithmoot.media.PublicRelayCallRoute? = null
    /** The engine was built with no servers, waiting for a discovered relay at join (relay-only). */
    @Volatile private var discoveredAtBuild = false
    /** This engine was built able to use ForgeSworn's default relay, so its login is kept fresh. */
    @Volatile private var defaultTurnAtBuild = false
    private val publicCallRelays get() = dev.forgesworn.kithmoot.media.PublicCallRelaysProcess.relays(getApplication())

    /** Never in anonymous mode or an anonymous room: TURN cannot run over Tor, and these requests would go out in the clear. */
    private fun publicRelaysRefusedHere(): Boolean = _start.value.anonymousMode || anonymousRoom

    /** Whether a discovered relay could be logged in to at join: on, chosen, and nothing outranks it. */
    private suspend fun publicRelaysMayRun(): Boolean {
        if (publicRelaysRefusedHere()) return false
        val paired = try { spryAccess?.paired() == true } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { true }
        if (paired) return false
        val relays = publicCallRelays
        return try { relays.load() == dev.forgesworn.kithmoot.media.PublicCallRelayMode.ON && relays.callCandidates().isNotEmpty() }
        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
    }

    /**
     * The one discovery query: this account's own read relays, over a pool of
     * its own with plain OkHttp sockets (no Link routes) and no NIP-42
     * sign-in, so no relay learns which key searched. Stopped straight after.
     */
    internal suspend fun searchPublicRelays(now: Long): List<dev.forgesworn.kithmoot.protocol.NostrEvent> {
        networkPolicy.requireNostr()
        check(!publicRelaysRefusedHere()) { "Not in anonymous mode." }
        val urls = dev.forgesworn.kithmoot.media.PublicRelayDiscovery.queryRelays(accountRelayChoices(), _start.value.relayHealth)
        check(urls.isNotEmpty()) { "No relay to ask." }
        val job = SupervisorJob()
        val pool = RelayPool(urls, ordinaryRelaySockets(), CoroutineScope(Dispatchers.IO + job), writeRelays = emptySet())
        return try {
            pool.start()
            pool.queryAvailable(listOf(dev.forgesworn.kithmoot.media.PublicRelayDiscovery.filter(now)), dev.forgesworn.kithmoot.media.PublicRelayDiscovery.QUERY_TIMEOUT_MS)
        } finally {
            pool.stop()
            job.cancel()
        }
    }

    /** Settings, Calls, Public call relays. */
    internal val publicCallRelaysPanel: dev.forgesworn.kithmoot.ui.settings.PublicCallRelaysPanel by lazy {
        dev.forgesworn.kithmoot.ui.settings.PublicCallRelaysPanel(
            publicCallRelays, viewModelScope, ::searchPublicRelays,
            outranked = {
                withContext(Dispatchers.IO) {
                    dev.forgesworn.kithmoot.media.CallRelayStore(getApplication()).read() != null ||
                        dev.forgesworn.kithmoot.media.SpryPairingStore(getApplication()).read(_start.value.account?.pubkey) != null ||
                        builtInRelay.pairingFor(_start.value.account?.pubkey) != null
                }
            },
            anonymous = { publicRelaysRefusedHere() },
            // Any room's call on this device: no query or check mid-call.
            inCall = { _room.value.onCall || callRoomId != null },
            check = { login ->
                val pinned = withContext(Dispatchers.IO) { dev.forgesworn.kithmoot.media.PublicRelayPinning.pin(login) }
                pinned != null && dev.forgesworn.kithmoot.media.PublicRelayCheck.run(getApplication(), pinned)
            },
        )
    }

    /** The route that logs in to a chosen public relay at each join of this engine's calls. */
    private fun publicRelayRoute(live: RoomSession, selector: dev.forgesworn.kithmoot.media.CallIceSelector, scope: CoroutineScope, builtForDiscovered: Boolean) =
        dev.forgesworn.kithmoot.media.PublicRelayCallRoute(
            selector, publicCallRelays, scope, ::searchPublicRelays,
            mayRun = ::publicRelaysMayRun,
            pin = { login -> withContext(Dispatchers.IO) { dev.forgesworn.kithmoot.media.PublicRelayPinning.pin(login) } },
            live = { session === live && iceSelector === selector },
            onCall = { _room.value.onCall },
            notice = { said -> if (session === live) note(said.text) },
            refuse = {
                if (session === live && _room.value.onCall) {
                    Log.i(JOIN_LOG, "call refused reason=public-relay-unavailable relayOnly=true")
                    leaveCall()
                }
            },
            builtForDiscovered = builtForDiscovered,
            pending = { waiting -> _room.update { if (session === live) it.copy(callRelayPending = waiting) else it } },
        )

    /** The engine is going: nothing more reaches it, and any discovered login is dropped. */
    private fun dropCallRelays() {
        val selector = iceSelector
        iceSelector = null
        discoveredAtBuild = false
        defaultTurnAtBuild = false
        selector?.detach()
        val route = publicRoute
        publicRoute = null
        route?.close()
        _room.update { it.copy(callRelayPending = false) }
    }
    private var spryAccountSync: dev.forgesworn.kithmoot.account.SpryAccountSync? = null
    private var spryAccountAction: Job? = null
    private var readPositionSync: dev.forgesworn.kithmoot.account.ReadPositionSync? = null

    fun syncSpryAccount() {
        if (!nostrActionAllowed()) return
        if (spryAccountAction?.isActive == true) return
        AccountWriteHold.process.personActed()
        spryAccountAction = viewModelScope.launch(Dispatchers.IO) {
            val account = accountSession ?: return@launch
            val sync = spryAccountSync ?: return@launch
            try {
                val pair = dev.forgesworn.kithmoot.media.SpryPairingStore(getApplication()).read(account.signer.pubkey)
                if (accountSession !== account || spryAccountSync !== sync) return@launch
                if (pair != null) sync.save(pair) else sync.refresh()
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { _start.update { it.copy(sprySyncStatus = "Spry could not sync. Check your signer and relays, then try again.") } }
        }
    }
    private val spryWithdrawals get() = getApplication<KithMootApplication>().spryWithdrawals

    fun unpairSpryAccount() {
        if (!nostrActionAllowed()) return
        if (spryAccountAction?.isActive == true) return
        AccountWriteHold.process.personActed()
        spryAccountAction = viewModelScope.launch(Dispatchers.IO) {
            val account = accountSession ?: return@launch
            val sync = spryAccountSync ?: return@launch
            try {
                val store = dev.forgesworn.kithmoot.media.SpryPairingStore(getApplication())
                val pair = store.read(account.signer.pubkey) ?: return@launch
                // In the worker's scope: once the node confirms, the pairing goes here even if this screen does not wait.
                val withdrawals = spryWithdrawals
                // Not cancellable from the revoke on: a cancel while waiting for a confirmed revoke must not skip the steps after it.
                withContext(NonCancellable) {
                    val revoked = withdrawals.run {
                        dev.forgesworn.kithmoot.media.SpryClient.revoke(pair).also { if (store.readId() == pair.id) store.remove() }
                    }.await()
                    // The node confirmed: nothing after this may say S11.
                    // The open room drops the pairing before its records go.
                    runCatching { withContext(Dispatchers.Main.immediate) { refreshSpryAccess() } }
                    runCatching { withdrawals.forgetPairing(pair.id) }
                    runCatching { withdrawals.forgetDamaged() }
                    if (accountSession !== account || spryAccountSync !== sync) return@withContext
                    // A failed clear stays queued in the sync (its removal time is kept) and is sent again by Sync Spry.
                    val told = try { sync.save(null) } catch (_: Exception) { false }
                    if (accountSession === account) showNotice(when {
                        !told -> dev.forgesworn.kithmoot.media.SpryWithdrawalWords.UNPAIRED_UNSYNCED
                        revoked == dev.forgesworn.kithmoot.media.SpryRevoke.REMOVED -> dev.forgesworn.kithmoot.media.SpryWithdrawalWords.S9
                        else -> dev.forgesworn.kithmoot.media.SpryWithdrawalWords.S10
                    })
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { if (accountSession === account) showNotice(dev.forgesworn.kithmoot.media.SpryWithdrawalWords.S11) }
        }
    }

    /**
     * Forget the Spry pairing without telling the node (S13): on this phone,
     * or, with [allDevices], on every device that loads it from the account,
     * after checking the Nostr gate and clearing the account's copy first.
     * Its requests to stop sharing go with it. [done] runs on the main thread
     * with what to say, or null.
     */
    internal fun forgetSpry(allDevices: Boolean, done: (String?) -> Unit) {
        if (allDevices && !nostrActionAllowed() || spryAccountAction?.isActive == true) { done(null); return }
        if (allDevices) AccountWriteHold.process.personActed()
        val pubkey = _start.value.account?.pubkey
        spryAccountAction = viewModelScope.launch(Dispatchers.IO) {
            val said = try {
                if (allDevices) {
                    val account = accountSession ?: error("No account.")
                    val sync = spryAccountSync ?: error("No account sync.")
                    if (account.signer.pubkey != pubkey) error("The account changed.")
                    if (!sync.save(null)) error("Not synced.")
                }
                val store = dev.forgesworn.kithmoot.media.SpryPairingStore(getApplication())
                val id = runCatching { store.readId() }.getOrNull()
                val removed = try { store.remove(); true } catch (error: CancellationException) { throw error } catch (_: Exception) { false }
                if (!removed) {
                    // Said apart from a sync failure: here the account's copy may already be gone.
                    if (allDevices) dev.forgesworn.kithmoot.media.SpryWithdrawalWords.FORGET_LOCAL_FAILED else "This phone could not remove its Spry pairing. Try again."
                } else {
                    // Removed: what follows cannot make that untrue. The open room drops the pairing first: the node
                    // was not told, so a grant with it would still succeed.
                    runCatching { withContext(Dispatchers.Main.immediate) { refreshSpryAccess() } }
                    id?.let { runCatching { spryWithdrawals.forgetPairing(it) } }
                    runCatching { spryWithdrawals.forgetDamaged() }
                    null
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { dev.forgesworn.kithmoot.media.SpryWithdrawalWords.FORGET_UNSYNCED }
            withContext(Dispatchers.Main.immediate) { refreshSpryAccess(); done(said) }
        }
    }
    private var session: RoomSession? = null
        set(value) {
            if (field === value) return
            field = value
            refreshSpryAccess()
        }
    /** Reload account pairing independently of the room and media engine.
     * An already-open room must adopt a pairing that arrives from another
     * device; normal credential renewal updates its ICE configuration. */
    private fun refreshSpryAccess() {
        spryAccess?.close()
        spryShareWatch?.cancel(); spryShareWatch = null
        _room.update { it.copy(spryShare = null, spryShareNote = null) }
        spryAccess = session?.takeIf { it.nodeRoom == null }?.let { live ->
            // Rooms this device made (it holds their root inviter key, with no
            // delegation) share its call relay without asking; in others,
            // sharing is the person's one-tap choice. Decided once per session,
            // as the web decides it when the room's session starts.
            val madeHere = spryMadeHere?.takeIf { it.first === live }?.second
                ?: roomAuthorityHere(savedRoom?.takeIf { it.id == live.room.roomId }).also { spryMadeHere = live to it }
            // Read live, so a member's relay is never redeemed while Hide my IP
            // address is on, even before this room's call engine exists.
            dev.forgesworn.kithmoot.media.SpryRoomAccess(getApplication(), live, viewModelScope, _start.value.account?.pubkey, madeHere,
                relayOnly = { display.getBoolean(HIDE_IP_ON_CALLS, false) },
                builtIn = { account -> builtInRelay.pairingFor(account) }) { relay ->
                // The selector decides: a hand-entered relay still wins, and relay-only is never given an empty list.
                if (session === live) iceSelector?.updateSpry(relay)
            }.also { access ->
                spryShareWatch = viewModelScope.launch {
                    // Hidden while a hand-entered call relay outranks Spry (an unreadable one
                    // stops calls altogether), looked at again whenever it is saved or removed.
                    kotlinx.coroutines.flow.combine(access.shareChoice, access.withdrawal, dev.forgesworn.kithmoot.media.CallRelayStore.saves) { on, waiting, _ -> on to waiting }.collectLatest { (on, waiting) ->
                        val handEntered = on != null && withContext(Dispatchers.IO) {
                            runCatching { dev.forgesworn.kithmoot.media.CallRelayStore(getApplication<android.app.Application>()).read() != null }.getOrDefault(true)
                        }
                        val row = dev.forgesworn.kithmoot.media.spryShareRow(on, handEntered)
                        val note = row?.let { dev.forgesworn.kithmoot.media.SpryWithdrawalWords.shareNote(waiting) }
                        if (session === live && spryAccess === access) _room.update { it.copy(spryShare = row, spryShareNote = note) }
                    }
                }
            }
        }
    }
    private var spryShareWatch: Job? = null
    /** Whether this device made the room of the session it names (see [refreshSpryAccess]). */
    private var spryMadeHere: Pair<RoomSession, Boolean>? = null

    /**
     * This device's own built-in call relay (built-in relay design, 4.1): while
     * it runs, its pairing is this device's own Spry pairing, unless one was
     * claimed by hand. Kept in memory only, never saved or synced. An open
     * room adopts it, or drops it, as the relay starts and stops.
     */
    private val builtInRelay by lazy { dev.forgesworn.kithmoot.callrelay.BuiltInRelay.get(getApplication()) }
    init {
        viewModelScope.launch { builtInRelay.ownPairing.collect { if (session != null) refreshSpryAccess() } }
    }

    private val builtInRefusal = MutableStateFlow<dev.forgesworn.kithmoot.callrelay.RelayRefusal?>(null)
    /** Debug builds only: the state the Developer page pinned the call relay screens to. */
    private val relayPreview = MutableStateFlow<String?>(null)

    /** This phone's own call relay for Settings: its Calls row, its page, and (debug builds) the Developer page's previews. */
    internal fun callRelayPanel(): dev.forgesworn.kithmoot.ui.settings.CallRelayPanel {
        val debug = dev.forgesworn.kithmoot.BuildConfig.DEBUG
        return dev.forgesworn.kithmoot.ui.settings.CallRelayPanel(
            state = builtInRelay.state,
            lastUsedAt = builtInRelay.lastUsedAt,
            refusal = builtInRefusal,
            readHandPaired = { account -> account != null && withContext(Dispatchers.IO) {
                runCatching { dev.forgesworn.kithmoot.media.SpryPairingStore(getApplication()).read(account) != null }.getOrDefault(true)
            } },
            turnOn = ::turnOnBuiltInRelay,
            stop = ::stopBuiltInRelay,
            removeKeys = ::removeBuiltInRelay,
            preview = if (debug) relayPreview else null,
            setPreview = if (debug) { id -> relayPreview.value = id } else null,
        )
    }

    /** The person's Turn on, after the question was answered: the relay for the signed-in account, on its read and write relays. */
    private fun turnOnBuiltInRelay() {
        builtInRefusal.value = null
        val account = _start.value.account?.pubkey ?: run { builtInRefusal.value = dev.forgesworn.kithmoot.callrelay.RelayRefusal.NO_ACCOUNT; return }
        val relays = accountRelayChoices().filter { it.read && it.write }.map { it.url }
        viewModelScope.launch { builtInRefusal.value = builtInRelay.start(account, relays) }
    }

    /** The person's own Stop. */
    private fun stopBuiltInRelay() {
        builtInRefusal.value = null
        builtInRelay.stop()
    }

    /** Stop the relay and forget its keys and grants: a later Turn on makes a new one. */
    private fun removeBuiltInRelay() {
        viewModelScope.launch {
            // Its node state goes with it, so its requests to stop sharing have nothing left to ask.
            val running = builtInRelay.pairingFor(_start.value.account?.pubkey)?.pairing?.id
            val secret = withContext(Dispatchers.IO) { runCatching { dev.forgesworn.kithmoot.callrelay.RelayIdentityStore(getApplication<android.app.Application>()).read()?.pairingSecret }.getOrNull() }
            val failed = builtInRelay.remove()
            // The open room drops the removed relay's pairing before its records stop gating.
            if (failed == null) refreshSpryAccess()
            if (failed == null) withContext(Dispatchers.IO) {
                runCatching { spryWithdrawals.store.all().filter { it.pairing == running || secret != null && it.secret == secret }.map { it.pairing }.toSet() }
                    .getOrDefault(emptySet()).let { ids -> if (running != null) ids + running else ids }
                    .forEach { id -> runCatching { spryWithdrawals.forgetPairing(id) } }
                // The built-in relay was the current pairing unless a hand pairing outranks it.
                val hand = runCatching { dev.forgesworn.kithmoot.media.SpryPairingStore(getApplication()).read(_start.value.account?.pubkey) }.getOrNull()
                if (hand == null) runCatching { spryWithdrawals.forgetDamaged() }
            }
            builtInRefusal.value = null
            showNotice(failed ?: "The call relay on this phone was removed.")
        }
    }

    /** This device holds the room's root inviter key itself, with no
     *  delegation: the web's `isRoomAuthority()`. */
    private fun roomAuthorityHere(room: SavedRoom?): Boolean =
        room?.host(epochSeconds())?.let { it.delegation.isEmpty() && room.authority == Schnorr.publicKeyHex(it.inviterSecretKey) } == true

    /**
     * Room info › Privacy and connection › "Share my call relay here": only on
     * a device paired with its own Spry, in a room it did not make. Kept on
     * this device. Turning it off asks Spry to drop the shared grant.
     */
    fun setSpryShare(on: Boolean) {
        val live = session ?: return
        val access = spryAccess ?: return
        if (access.shareChoice.value == null || _room.value.spryShare == null) return
        viewModelScope.launch {
            // The access saves the choice itself, after the record when stopping.
            val change = access.setShare(on)
            val kind = access.pairingKind()
            if (session !== live) return@launch
            val words = dev.forgesworn.kithmoot.media.SpryWithdrawalWords
            when (change) {
                is dev.forgesworn.kithmoot.media.SpryShareChange.Off -> showNotice(words.afterStop(change.outcome, kind))
                dev.forgesworn.kithmoot.media.SpryShareChange.Full -> showNotice(words.s7(kind))
                dev.forgesworn.kithmoot.media.SpryShareChange.Unsaved -> showNotice(words.UNSAVED)
                else -> Unit
            }
        }
    }

    /**
     * A room this device is leaving or forgetting while closed: where it
     * shared its relay there, queue a `leave` record and save the choice off.
     * Built from the stores alone: no registrar or roster, so no keys.
     */
    private suspend fun queueClosedRoomWithdrawal(saved: SavedRoom) {
        val app = getApplication<android.app.Application>()
        // The pairing is this device's for the signed-in account, as an open room's Spry access reads it.
        val account = _start.value.account?.pubkey
        val pair = runCatching { dev.forgesworn.kithmoot.media.SpryPairingStore(app).read(account) }.getOrNull()
            ?: builtInRelay.pairingFor(account)?.pairing ?: return
        val shares = dev.forgesworn.kithmoot.media.SpryShareStore(app)
        val sharedHere = roomAuthorityHere(saved) || shares.read(saved.participant, saved.id)
        val withdrawals = spryWithdrawals
        val existing = runCatching { withdrawals.store.forRoom(saved.participant, saved.id) }.getOrDefault(emptyList())
        // A leave is the room's choice: no record here, whatever its pairing, re-shares once settled.
        dev.forgesworn.kithmoot.media.spryStopMarks(existing).forEach { other -> runCatching { withdrawals.change(other.id) { it.copy(share = false) } } }
        if (existing.any { it.pairing == pair.id && it.live }) { runCatching { shares.save(saved.participant, saved.id, false) }; return }
        val entry = runCatching { dev.forgesworn.kithmoot.media.SpryOfferStore(app).readEntry(saved.participant, saved.id) }.getOrNull()
        val record = dev.forgesworn.kithmoot.media.spryLeaveRecord(saved.participant, saved.id, pair.endpoint, pair.id, pair.secretKey, sharedHere,
            own = null, saved = entry?.offer, savedPairing = entry?.pairing, keys = emptyList(), revision = 0, now = System.currentTimeMillis()) ?: return
        val kind = if (builtInRelay.pairingFor(account)?.pairing?.id == pair.id) dev.forgesworn.kithmoot.media.SpryPairingKind.BUILT_IN
            else dev.forgesworn.kithmoot.media.SpryPairingKind.HAND
        try { withdrawals.add(record) }
        catch (_: Exception) { showNotice(dev.forgesworn.kithmoot.media.SpryWithdrawalWords.s8(kind)); return }
        runCatching { shares.save(saved.participant, saved.id, false) }
        withdrawals.wake()
        reportLeave(dev.forgesworn.kithmoot.media.SpryWithdraw.Recorded(record.id), kind)
    }

    /**
     * Settings' Unpair for a pairing kept on this device only, in the
     * worker's scope so leaving the page does not cut it short. [done] gets
     * S9, S10 or S11 on the main thread.
     */
    internal fun unpairSpryHere(done: (String) -> Unit) {
        val account = _start.value.account?.pubkey
        viewModelScope.launch {
            val said = try {
                val withdrawals = spryWithdrawals
                val store = dev.forgesworn.kithmoot.media.SpryPairingStore(getApplication())
                val (id, words) = withdrawals.run {
                    // An unreadable pairing cannot be revoked: it goes here only, and the words say the node was not told.
                    val pair = try { store.read(account) } catch (_: Exception) {
                        store.remove(); runCatching { withdrawals.forgetDamaged() }
                        return@run null to dev.forgesworn.kithmoot.media.SpryWithdrawalWords.UNREADABLE_REMOVED
                    }
                        // Nothing kept for this account: nothing was asked of Spry, and nothing is claimed.
                        ?: return@run null to dev.forgesworn.kithmoot.media.SpryWithdrawalWords.NOT_PAIRED_HERE
                    val answer = dev.forgesworn.kithmoot.media.SpryClient.revoke(pair)
                    if (runCatching { store.readId() }.getOrNull() == pair.id) store.remove()
                    pair.id to if (answer == dev.forgesworn.kithmoot.media.SpryRevoke.REMOVED) dev.forgesworn.kithmoot.media.SpryWithdrawalWords.S9 else dev.forgesworn.kithmoot.media.SpryWithdrawalWords.S10
                }.await()
                refreshSpryAccess()
                if (id != null) withContext(Dispatchers.IO) { withdrawals.forgetPairing(id); runCatching { withdrawals.forgetDamaged() } }
                words
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { dev.forgesworn.kithmoot.media.SpryWithdrawalWords.S11 }
            done(said)
        }
    }

    /** After a leave was recorded: what its first settle pass says, when there is anything to say. */
    private fun reportLeave(result: dev.forgesworn.kithmoot.media.SpryWithdraw, kind: dev.forgesworn.kithmoot.media.SpryPairingKind) {
        val words = dev.forgesworn.kithmoot.media.SpryWithdrawalWords
        when (result) {
            is dev.forgesworn.kithmoot.media.SpryWithdraw.Recorded -> viewModelScope.launch {
                // The pass runs in the worker's scope; only the notice waits on it here.
                val withdrawals = spryWithdrawals
                val outcome = try { withdrawals.run { withdrawals.settle(result.id) }.await() }
                    catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
                if (outcome !is dev.forgesworn.kithmoot.media.SpryWithdrawalOutcome.Settled) showNotice(words.afterStop(outcome, kind))
            }
            dev.forgesworn.kithmoot.media.SpryWithdraw.Full, dev.forgesworn.kithmoot.media.SpryWithdraw.Unsaved -> showNotice(words.s8(kind))
            dev.forgesworn.kithmoot.media.SpryWithdraw.NotShared -> Unit
        }
    }
    private val sharingLock = Any()
    private val sharingPreparation = Mutex()
    @Volatile private var sharingGeneration = 0L
    private var sharingOwner: RoomChatForwarder? = null
    private var sharingWatch: Job? = null
    private var roomWork: RoomWork? = null
    @Volatile private var broadcastGuest: RoomBroadcastGuest? = null
    private var broadcastOutputJob: Job? = null
    /** The open room's own board, kept while the room is open, shown or not (board/RoomBoard.kt). */
    private val _roomBoard = MutableStateFlow<dev.forgesworn.kithmoot.board.RoomBoard?>(null)
    val roomBoard: StateFlow<dev.forgesworn.kithmoot.board.RoomBoard?> = _roomBoard.asStateFlow()
    private var visibleBoardWindow: dev.forgesworn.kithmoot.board.RoomBoard? = null

    internal fun setBoardWindowVisible(board: dev.forgesworn.kithmoot.board.RoomBoard, visible: Boolean) {
        if (visible && _roomBoard.value === board) visibleBoardWindow = board
        else if (!visible && visibleBoardWindow === board) visibleBoardWindow = null
    }
    private val _boardDiscuss = MutableStateFlow<String?>(null)
    /** A card's title on its way into the chat composer, from the board's Discuss in chat. */
    val boardDiscuss: StateFlow<String?> = _boardDiscuss.asStateFlow()
    fun takeBoardDiscuss() { _boardDiscuss.value = null }
    @Volatile private var screen: java.lang.ref.WeakReference<android.content.Context>? = null
    /** The screen this model's rooms are shown on: a board's page is made on it, so that what it opens over itself
     *  (a list to choose from, a date picker) has a window. This model is that screen's own, and the screen keeps
     *  itself across configuration changes, so the two end together. */
    fun attachScreen(activity: android.content.Context?) { screen = activity?.let { java.lang.ref.WeakReference(it) } }
    private val _boardInvite = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** The board's Invite people: the room's own invitation. */
    val boardInvite: kotlinx.coroutines.flow.SharedFlow<Unit> = _boardInvite
    private val _boardAssignment = MutableSharedFlow<dev.forgesworn.kithmoot.board.RoomBoardCard>(extraBufferCapacity = 1)
    internal val boardAssignment = _boardAssignment.asSharedFlow()
    private val _boardFileConsent = MutableStateFlow<dev.forgesworn.kithmoot.board.RoomBoardFileConsent?>(null)
    internal val boardFileConsent = _boardFileConsent.asStateFlow()
    private val _boardFile = MutableStateFlow<dev.forgesworn.kithmoot.board.RoomBoardAttachment?>(null)
    internal val boardFile = _boardFile.asStateFlow()
    /** Export board's file on its way to wherever the person keeps it: the board's page has no downloads, so the
     *  screen asks with the system's save screen (board/RoomBoardSaves.kt). */
    private val boardSaves = dev.forgesworn.kithmoot.board.RoomBoardSaves<android.net.Uri>(viewModelScope,
        write = { place, bytes -> withContext(Dispatchers.IO) {
            runCatching { getApplication<Application>().contentResolver.openOutputStream(place, "wt")!!.use { it.write(bytes) } }.isSuccess
        } },
        discard = { place -> withContext(Dispatchers.IO) {
            runCatching { android.provider.DocumentsContract.deleteDocument(getApplication<Application>().contentResolver, place) }
        } })
    /** An export waiting for the person to say where it goes. */
    val boardSave: StateFlow<dev.forgesworn.kithmoot.board.BoardSave?> get() = boardSaves.pending
    /** Where the person chose to keep the waiting export, or null for nowhere. */
    fun boardSaveChosen(place: android.net.Uri?) = boardSaves.chosen(place)
    /** This phone has no save screen to ask with. */
    fun boardSaveUnavailable() = boardSaves.unavailable()
    /** The open room's use of its group's own storage (S5b), once its grants are loaded. */
    @Volatile private var groupFiles: dev.forgesworn.kithmoot.session.GroupRoomFiles? = null
    /** Grant ops read before [groupFiles] was ready, for the room they were read in. Also the lock for [groupFiles] and [groupGeneration]. */
    private val earlyStorageGrants = ArrayList<Pair<String, kotlinx.serialization.json.JsonElement>>()
    /** Moves on every stop, so grants still loading for a room that has closed are never attached. */
    private var groupGeneration = 0
    /** Sealed files waiting for the group's storage, by envelope hash: encrypted envelopes in private cache, removed when the room closes. */
    private val heldGroupFiles = LinkedHashMap<String, SealedFile>()
    /** The open room's meeting policy, recording notice and raised hands, as
     *  its [roomWork] reads them. Empty while no room is open, and in a room
     *  with no shared work (an anonymous one), which has no meeting mode. */
    private val meetingState = MutableStateFlow(MeetingSnapshot())
    /** The recording this person agreed to be on the call for, by id, so the
     *  question is asked once per recording and per call, not per button. */
    @Volatile private var consentedRecording: String? = null
    @Volatile private var askedRecordingConsent: String? = null
    /** This room's send path for a reply typed on its notification, as registered with [dev.forgesworn.kithmoot.notifications.OpenRoomReplies]. */
    private var noticeReplier: Pair<String, suspend (String) -> dev.forgesworn.kithmoot.notifications.ReplyOutcome>? = null
    /** The open room's latest messages, so closing it can tell the background inbox what it showed. */
    @Volatile private var shownChat: List<dev.forgesworn.kithmoot.session.ChatMessage> = emptyList()
    private var engine: WebRtcEngine? = null
    private val nativeRecordingLock = Any()
    @Volatile private var nativeRecordingGeneration = 0L
    private var nativeRecordingStartJob: Job? = null
    private var nativeRecordingStarting = false
    private data class NativeRecordingOwner(val id: String, val media: WebRtcEngine, val work: RoomWork, val file: java.io.File,
        val capture: dev.forgesworn.kithmoot.media.recording.CallAudioCapture,
        val origin: dev.forgesworn.kithmoot.media.recording.RecordingOrigin,
        val layout: dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout?,
        val selected: dev.forgesworn.kithmoot.media.recording.RecordingEndpointKey?, val selectedName: String,
        val speaker: dev.forgesworn.kithmoot.media.recording.RecordingSpeaker?)
    private var nativeRecordingOwner: NativeRecordingOwner? = null
    private val recordingApplication get() = getApplication<dev.forgesworn.kithmoot.KithMootApplication>()
    val recordingExport get() = recordingApplication.recordings.export
    val recordingExportFailed get() = recordingApplication.recordings.exportFailed
    fun dismissRecordingExportFailure() = recordingApplication.recordings.dismissExportFailure()
    fun recordingExportDetails(file: java.io.File) = recordingApplication.recordings.details(file)
    private val _recordingExportBusy = MutableStateFlow(false)
    val recordingExportBusy = _recordingExportBusy.asStateFlow()
    private val _recordingExportError = MutableStateFlow<String?>(null)
    val recordingExportError = _recordingExportError.asStateFlow()
    data class RecordingAdded(val sourceName: String, val room: String, val request: Long)
    private val _recordingAdded = MutableStateFlow<RecordingAdded?>(null)
    val recordingAdded = _recordingAdded.asStateFlow()
    private var recordingAddedRequest = 0L
    private var recordingUploadJob: Job? = null
    fun cancelRecordingUpload() { recordingUploadJob?.cancel() }
    fun acknowledgeRecordingAdded(request: Long) {
        _recordingAdded.update { if (it?.request == request) null else it }
    }
    /** Screen-share drawing, received over signalling. See session/RoomSession.kt
     *  `annotations` and ui/room/ShareMarks.kt. Reset with the session in [closeSession]. */
    private val _screenRedaction = MutableStateFlow<ScreenShareRedaction?>(null)
    internal val screenRedaction = _screenRedaction.asStateFlow()
    private var screenShareStart: Job? = null
    private val shareDrawingOverlay by lazy { dev.forgesworn.kithmoot.drawing.ShareDrawingOverlay(getApplication()) }
    private var shareMarks = ShareMarks()
    private var marksTicker: Job? = null
    private var identity: RoomIdentity? = null
    private var roomSecret: ByteArray? = null
    private var roomInvitation: InvitationPayload? = null
    private var roomInvitationHost: RoomInvitationHost? = null
    private var invitationHostJob: Job? = null
    private var invitationAdmissionDesk: dev.forgesworn.kithmoot.session.TemporaryRoomAdmissionDesk? = null
    @Volatile private var nativeKeeperEntry: NativeKeeperEntry? = null
    @Volatile private var nativeKeeperController: NativeKeeperController? = null
    private var closingKeeper: Job? = null
    private var relayUrls: List<String> = emptyList()
    private var anonymousRoom: Boolean = false
    // This instance's share of AccountWriteHold: one for a Tor-only room being
    // entered (admission, publishing its group), one for its open session.
    private val torOnlyHoldLock = Any()
    private var torOnlyEntryHeld = false
    private var torOnlySessionHeld = false

    private fun holdForTorOnlyEntry() = synchronized(torOnlyHoldLock) {
        if (!torOnlyEntryHeld) { torOnlyEntryHeld = true; AccountWriteHold.process.torOnlyRoomOpened() }
    }

    private fun releaseTorOnlyEntry() = synchronized(torOnlyHoldLock) {
        if (torOnlyEntryHeld) { torOnlyEntryHeld = false; AccountWriteHold.process.torOnlyRoomClosed() }
    }
    private var opening: Job? = null
    /** One WebRTC engine per session, however many callers ask for one. */
    private val mediaBuild = SingleBuild<WebRtcEngine> { disposeRoomMedia(it) }

    /**
     * Serialises opening and closing a room.
     *
     * Leaving and joining are both several steps long and both tear down the
     * same fields. Without this, a quick leave-then-join interleaves the two and
     * the new session's relay pool is stopped by the old session's teardown.
     */
    private val gate = Mutex()
    private val circleGrantGate = Mutex()
    private val cadenceGate = Mutex()
    private val entering = EntryGate()
    /** A Leave has been pressed and has not settled. Blocks the call self-heal. */
    @Volatile private var leavingCall = false
    /** The call this device last said it was on in this room, until Leave.
     *  What a rebuilt session rejoins while it cannot see the call yet - see
     *  [callToDeclare]. */
    @Volatile private var lastCallId: String? = null
    /** The room tap waiting behind a teardown, if any: always the latest one. */
    private val queuedEnter = LatestRequest<QueuedEnter>()
    /** The entry under way, a tap waiting for the last room to close, and the
     *  timer that offers a way out of either. See [stopOpening]. */
    private var entryJob: Job? = null
    private var entryWait: Job? = null
    private var stopOpeningTimer: Job? = null
    private val savedRooms = (application as KithMootApplication).savedRooms
    private val workspaceLock = Any()
    private var workspaceJob: Job? = null
    private var workspaceGeneration = 0L
    private val workspaceReaders = linkedMapOf<String, dev.forgesworn.kithmoot.session.WorkspaceActivityReader>()
    private val _workspace = MutableStateFlow(dev.forgesworn.kithmoot.session.WorkspaceSnapshot())
    val workspace = _workspace.asStateFlow()
    private val _workspaceOrigin = MutableStateFlow<dev.forgesworn.kithmoot.session.WorkspaceOrigin?>(null)
    val workspaceOrigin = _workspaceOrigin.asStateFlow()
    private val _workspaceProjectsRequest = MutableStateFlow(0)
    val workspaceProjectsRequest = _workspaceProjectsRequest.asStateFlow()
    fun requestWorkspaceProjects() { _workspaceProjectsRequest.update { it + 1 } }

    /** The foreground panel owns its readers. No room session or signer is
     * constructed; the canonical origin journals remain the only task store. */
    fun openWorkspaceActivity() {
        if (!nostrActionAllowed()) return
        closeWorkspaceActivity()
        val account = _start.value.account?.pubkey ?: return
        val generation = synchronized(workspaceLock) { workspaceGeneration }
        _workspace.value = dev.forgesworn.kithmoot.session.WorkspaceSnapshot(account)
        fun publish(room: String? = null, activity: dev.forgesworn.kithmoot.session.WorkspaceActivitySnapshot? = null) = synchronized(workspaceLock) {
            if (workspaceGeneration == generation && _start.value.account?.pubkey == account) {
                if (room != null && activity != null) _workspace.update { snapshot -> snapshot.copy(rooms = snapshot.rooms.map {
                    if (it.room == room) it.copy(activity = activity) else it
                }) }
            }
        }
        workspaceJob = viewModelScope.launch(Dispatchers.IO) {
            launch { _start.map { it.account?.pubkey }.distinctUntilChanged().collect { next ->
                synchronized(workspaceLock) { if (next != account && workspaceGeneration == generation) closeWorkspaceActivity() }
            } }
            try {
                while (isActive) {
                    if (_start.value.account?.pubkey != account) break
                    val records = savedRoomSummaries().filter { it.account == account && it.openedAt > 0 &&
                        !it.anonymous && !it.ended && it.endsAt == null && !it.destruct }
                    val ids = records.map { it.id }.toSet()
                    synchronized(workspaceLock) {
                        if (workspaceGeneration != generation) return@launch
                        workspaceReaders.keys.filter { it !in ids }.forEach { workspaceReaders.remove(it)?.close() }
                        workspaceReaders.values.forEach { it.validate() }
                    }
                    val projects = _start.value.projects.projects.filter { it.joined && !it.archived && !it.conflicted && !it.withdrawn }
                    val rows = records.map { summary ->
                        val project = projects.firstOrNull { p -> p.definition?.get("rooms")?.jsonArray?.any {
                            it.jsonObject["room"]?.jsonPrimitive?.content == summary.id
                        } == true }
                        val record = savedRooms.get(summary.id)
                        val inbox = record?.let { dev.forgesworn.kithmoot.storage.BackgroundInboxVault(getApplication(), it.id,
                            it.participant, it.devicePubkey).inbox.state() }
                        val previous = _workspace.value.rooms.firstOrNull { it.room == summary.id }
                        dev.forgesworn.kithmoot.session.WorkspaceRoomActivity(summary.id, summary.name,
                            project?.key ?: summary.project, project?.name ?: summary.project,
                            previous?.activity ?: dev.forgesworn.kithmoot.session.WorkspaceActivitySnapshot(),
                            inbox ?: dev.forgesworn.kithmoot.session.BackgroundInbox.State(0, 0, emptyList(), emptyList()),
                            project?.definition?.get("members")?.jsonArray.orEmpty().map { member ->
                                val value = member.jsonObject
                                dev.forgesworn.kithmoot.session.Named(value.getValue("pubkey").jsonPrimitive.content,
                                    value["name"]?.jsonPrimitive?.content, value["kind"] == JsonPrimitive("agent"))
                            })
                    }
                    synchronized(workspaceLock) {
                        if (workspaceGeneration != generation) return@launch
                        _workspace.value = dev.forgesworn.kithmoot.session.WorkspaceSnapshot(account, rows)
                    }
                    for (summary in records) {
                        if (synchronized(workspaceLock) { summary.id in workspaceReaders }) continue
                        val record = savedRooms.get(summary.id) ?: continue
                        val stored = roomEpochs.get(record.id)
                        val eligible = record.workspaceAdmission(account, epochSeconds()) &&
                            !keepsOwnRelays(record) && (record.authority == null || stored != null) &&
                            (stored == null || stored.phase == EpochPhase.ACTIVE && stored.removed.none { it == account } &&
                                stored.currentEpoch >= (record.epochHint ?: 0))
                        if (!eligible) {
                            publish(record.id, dev.forgesworn.kithmoot.session.WorkspaceActivitySnapshot(error = "Open this room to check its current activity."))
                            continue
                        }
                        val epoch = stored?.currentEpoch ?: 0
                        val stable = deriveRoom(record.secret)
                        val root = deriveEpoch(RoomEpoch(epoch, stored?.currentSecret ?: record.secret))
                        val childScope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
                        val pool = RelayPool(record.relays, ordinaryRelaySockets(), childScope, writeRelays = emptySet())
                        val vault = AssignmentVault(getApplication(), record.id, account)
                        val reader = dev.forgesworn.kithmoot.session.WorkspaceActivityReader(record.id, stable.roomKey, account, pool,
                            dev.forgesworn.kithmoot.session.AssignmentSource { vault.load() }, childScope, record.policy,
                            initialTrafficRoomId = root.id, initialTrafficRoomKey = root.key, epoch = epoch, authority = record.authority,
                            valid = {
                                val current = savedRooms.get(record.id)
                                val latest = roomEpochs.get(record.id)
                                _start.value.account?.pubkey == account && current?.workspaceAdmission(account, epochSeconds()) == true &&
                                    current.devicePubkey == record.devicePubkey && current.authority == record.authority &&
                                    current.policy == record.policy && current.relays == record.relays && (current.epochHint ?: 0) <= epoch &&
                                    !keepsOwnRelays(current) && (latest == null && stored == null || latest?.phase == EpochPhase.ACTIVE &&
                                        latest.currentEpoch == epoch && latest.removed.none { it == account })
                            }, onClosed = { event, destruct ->
                                viewModelScope.launch(Dispatchers.IO) {
                                    val current = savedRooms.get(record.id) ?: return@launch
                                    if (_start.value.account?.pubkey != account || current.participant != account) return@launch
                                    val latest = roomEpochs.get(record.id) ?: return@launch
                                    val previous = deriveEpoch(RoomEpoch(latest.currentEpoch, latest.currentSecret))
                                    val deviceKey = current.deviceSecretKey()
                                    val notice = try { dev.forgesworn.kithmoot.protocol.decodeRekeyEvent(event, current.id, current.authority ?: return@launch, previous, deviceKey) }
                                        finally { deviceKey.fill(0) }
                                    if (notice?.closed != true) return@launch
                                    roomEpochs.terminal(current.id, latest.currentEpoch, notice, event.id, epochSeconds())
                                    if (destruct) { savedRooms.update(current.id) { it.withDestruct() }; selfDestruct(current.id, force = true) }
                                }
                            }, release = { pool.stop(); childScope.cancel() })
                        stable.roomKey.fill(0); root.key.fill(0); stored?.currentSecret?.fill(0)
                        synchronized(workspaceLock) {
                            if (workspaceGeneration != generation) { reader.close(); return@launch }
                            workspaceReaders[record.id] = reader
                        }
                        launch { reader.state.collect { publish(record.id, it) } }
                        pool.start()
                        launch { reader.open() }
                    }
                    delay(5_000)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { synchronized(workspaceLock) {
                if (workspaceGeneration == generation) _workspace.value = dev.forgesworn.kithmoot.session.WorkspaceSnapshot(account,
                    error = "Saved activity could not be verified. Your existing data has been kept.")
                if (workspaceGeneration == generation) { workspaceReaders.values.forEach { it.close() }; workspaceReaders.clear() }
            }; coroutineContext.cancelChildren() }
        }
    }

    fun closeWorkspaceActivity() = synchronized(workspaceLock) {
        workspaceGeneration++; workspaceJob?.cancel(); workspaceJob = null
        workspaceReaders.values.forEach { it.close() }; workspaceReaders.clear()
        _workspace.value = dev.forgesworn.kithmoot.session.WorkspaceSnapshot()
    }

    /** All actions still pass the normal saved-room entry and credential gates. */
    fun openWorkspaceOrigin(target: dev.forgesworn.kithmoot.session.WorkspaceOrigin) {
        viewModelScope.launch(Dispatchers.IO) {
            val record = savedRooms.get(target.room)
            val owner = borrowedAccountOwner
            if (_start.value.account?.pubkey != target.account || record?.viaAccount != true || record.participant != target.account ||
                owner != null && (owner._start.value.account?.pubkey != target.account || owner.accountSession !== accountSession)) {
                showNotice("That room is no longer available to this account."); return@launch
            }
            _workspaceOrigin.update { previous -> target.copy(request = (previous?.request ?: 0) + 1) }
            if (_stage.value != Stage.ROOM || _room.value.roomId != target.room) reopenRoom(target.room)
        }
    }
    fun clearWorkspaceOrigin() { _workspaceOrigin.value = null }
    private var savedRoom: SavedRoom? = null
    /** Kept only in memory, discarded on room/account/session changes. */
    private var nip77Plan: Nip77ReconciliationPlan? = null

    // --- the Nostr account ---------------------------------------------------

    private val accounts = (application as KithMootApplication).accounts
    private val rendezvous = (application as KithMootApplication).rendezvous
    private val contacts = (application as KithMootApplication).contacts
    private val linkConsents = (application as KithMootApplication).linkConsents
    private val bothyFiles = (application as KithMootApplication).bothyFileVault
    private val bothyFileTransfer = Mutex()
    private val standaloneWokConsents = (application as KithMootApplication).standaloneWokConsents
    private val nip77Events = (application as KithMootApplication).nip77Events
    private val nip77Offers: Nip77OfferArchive = (application as KithMootApplication).nip77Offers
    private val linkEngine = (application as KithMootApplication).linkEngine
    private val cadenceClient: CadenceClient = (application as KithMootApplication).cadenceClient
    private val cadenceLeases: CadenceLeaseVault = (application as KithMootApplication).cadenceLeases
    private val roomEpochs: EpochVault = (application as KithMootApplication).roomEpochs
    private val roomMembers: dev.forgesworn.kithmoot.epoch.RoomMembers = (application as KithMootApplication).roomMembers
    private val display = application.getSharedPreferences("kithmoot.display", android.content.Context.MODE_PRIVATE)
    private val callVolume = CallVolume(SharedPreferencesVolumeStore(display))
    private val personalVolumeChanged = MutableStateFlow(0L)
    private val selectedWebApp: WebAppAddress get() = WebAppAddress.parse(_start.value.webAppAddress)

    /** Save only a valid explicit site choice; signing in holds its own snapshot. */
    fun onWebAppAddressChanged(value: String): Boolean {
        if (_start.value.signingIn || _start.value.busy) return false
        val address = runCatching { WebAppAddress.parse(value) }.getOrNull() ?: return false
        if (!runCatching { display.edit().putString("webAppAddress", address.origin).commit() }.getOrDefault(false)) return false
        _start.update { it.copy(webAppAddress = address.origin) }
        return true
    }

    private val boxPreferencesGate = Any()
    private val boxRelayRevision = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var discoveryRelays = display.getString("boxReadRelays", null) ?: DEFAULT_RELAYS.joinToString("\n")
    private val boxDiscovery by lazy {
        BoxDiscovery(contacts, { unavailable ->
            BoxRelayReader(parseRelays(discoveryRelays), ordinaryRelaySockets(), CoroutineScope(viewModelScope.coroutineContext + Dispatchers.IO), unavailable)
        }, ::refreshContacts, networkAllowed = { networkPolicy.allowsNostr })
    }


    /** The circle's relays as the lane check needs them: the contact book's
     *  boxes and the relays marked by hand, both normalised as the lane check
     *  normalises. Asked each time, so a mark or a card moves the lane at once. */
    private fun circleRelaySet(): Set<String> =
        boxDiscovery.circleRelays() + circleMarks(_start.value.circleBoxes) + standaloneWokConsents.all()
            .filter { it.state in setOf(StandaloneWokState.ACTIVE, StandaloneWokState.WITHDRAWING) }
            .map { it.canonicalUrl }

    fun onCircleBoxesChanged(value: String) {
        _start.update { it.copy(circleBoxes = value) }
        display.edit().putString("circleBoxes", value).apply()
        refreshContacts()
    }
    private val roomRelayAccountConsent = dev.forgesworn.kithmoot.relay.RoomRelayAccountConsent()
    private var accountSession: AccountSession? = null
        set(value) {
            if (field === value) return
            field = value
            roomRelayAccountConsent.accountChanged(value)
            _start.update { it.copy(roomRelayAuthentication = emptySet(), relayAuthenticationEpoch = roomRelayAccountConsent.epoch) }
        }
    @Volatile private var retainedLegacyAccount: NostrAccount? = null
    private var sharedProjects: SharedProjects? = null
    /** A chat-only visitor reads the call instance's directory, without
     * opening another writer or taking ownership of its lifecycle. */
    private var borrowedAccountOwner: RoomViewModel? = null
    private var borrowedAccountProfile: Job? = null
    private var projectsScope: CoroutineScope? = null
    private var projectsLifecycle: Job? = null
    private var pendingProfile: NostrEvent? = null
    private var pendingRelayList: NostrEvent? = null
    private val relayHealthGate = Any()
    private val relayHealthSources = mutableMapOf<String, Map<String, RelayHealth>>()
    private fun reportRelayHealth(source: String, health: Map<String, RelayHealth>) = synchronized(relayHealthGate) {
        relayHealthSources[source] = health
        _start.update { it.copy(relayHealth = combinedRelayHealth(relayHealthSources.values)) }
    }
    private var roomBookmarks: RoomBookmarks? = null
    private var signetContacts: SignetContactDirectory? = null
    /** This account's blocks on this phone; open with the contacts. */
    @Volatile private var deviceBlocks: dev.forgesworn.kithmoot.account.DeviceBlocks? = null
    private var contactInbox: ContactInbox? = null
    @Volatile private var peopleNostrAccount: AccountSession? = null
    @Volatile private var peopleNostrInbox: dev.forgesworn.kithmoot.account.NostrPeopleInbox? = null
    private val peopleNostrForeground = MutableStateFlow(false)
    /** A thread's read that came before [peopleNostrForeground] was raised. Main thread only. */
    private var pendingPeopleRead: Set<String>? = null
    private var peopleNostrJob: Job? = null
    private var contactsScope: CoroutineScope? = null
    private var contactsLifecycle: Job? = null
    private var contactPairingJob: Job? = null
    private var contactConfirmation: kotlinx.coroutines.CompletableDeferred<Boolean>? = null
    private var roomBookmarkScope: CoroutineScope? = null
    private var roomBookmarkLifecycle: Job? = null
    private var chatGroupSync: ChatGroupSync? = null
    private var chatGroupJob: Job? = null
    private val roomBookmarkEditing = Mutex()
    private val projectEditing = AtomicBoolean(false)
    private var accountScope: CoroutineScope? = null
    private val accountGate = networkPolicy.accountGate
    private val networkServices = AccountNetworkServices<AccountSession>(networkPolicy,
        listOf(::stopSignetContacts, ::stopRoomBookmarks, ::stopSharedProjects),
        listOf(::startSharedProjects, ::startRoomBookmarks, ::startSignetContacts,
            { account -> lookUpAccountProfile(account.signer.pubkey) }))
    /** Serialises startup restore with replacement of a retained preview account. */
    private val accountStoreGate = Mutex()
    /** The Signet pairing under way: waiting on a relay for Signet to take up the invitation. */
    private var signetPairing: Job? = null
    private var personaChange: Job? = null

    /** Set by the activity: the only way a signer intent can be started and answered. */
    var signerBridge: Nip55Bridge? = null

    private val _browser = MutableSharedFlow<String>(extraBufferCapacity = 1)
    /** URLs the activity should open in the browser: the Signet sign-in. */
    val browser: SharedFlow<String> = _browser.asSharedFlow()

    /** The person's signer, when signed in. What every new room is joined as. */
    private val accountSigner: ParticipantSigner? get() = accountSession?.signer

    /** The signed-in account's signer, for the VMLS boxes page's grants (P3-03b-3). */
    private var packGrant: Pair<ParticipantSigner, Long>? = null
    fun memberPackAvailable(): Boolean = packGrant?.let { it.first === accountSigner && it.second > System.currentTimeMillis() } == true
    suspend fun unlockMemberPacks(): Boolean {
        check(_room.value.route.internet) { "Choose an Internet connection to unlock member packs." }
        val actor = accountSigner ?: throw IllegalStateException("Connect your Nostr signer to unlock member packs.")
        val granted = dev.forgesworn.kithmoot.account.unlockCultPack(actor, registry = {
            withContext(Dispatchers.IO) {
                val client = MetadataHttp.builder().followRedirects(false).followSslRedirects(false).callTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build()
                client.newCall(okhttp3.Request.Builder().url(dev.forgesworn.kithmoot.account.CULT_REGISTRY).build()).execute().use { response ->
                    check(response.isSuccessful) { "The pack membership registry could not be reached. Try again." }
                    val body = checkNotNull(response.body)
                    require(body.contentLength() <= 128_000)
                    val bytes = body.byteStream().use { it.readNBytes(128_001) }
                    require(bytes.size <= 128_000)
                    bytes.toString(Charsets.UTF_8)
                }
            }
        })
        check(accountSigner === actor) { "The account changed. Try again." }
        packGrant = if (granted) actor to (System.currentTimeMillis() + 600_000) else null
        return granted
    }

    fun vmlsSigner(): ParticipantSigner? = accountSigner

    /** Where a VMLS room's link points, as today's invitation links do. */
    fun vmlsJoinBase(): String = selectedWebApp.joinBase

    /** Started only by the trailing init, after every model property exists.
     * IO collectors may execute immediately; dispatching them from an earlier
     * constructor init exposes later fields before their JVM initialization. */
    private fun startModelObservers() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val drafts = recordingApplication.recordingShareDrafts
                val journal = recordingApplication.recordingNodeHandoffs
                combine(room.map { it.roomId to it.selfParticipant }.distinctUntilChanged(), drafts.revision,
                    journal.revision) { selected, _, _ -> selected }
                    .collect { (roomId, participant) ->
                        val retained = drafts.list(roomId)
                        val states = journal.states(participant, roomId)
                        _room.update { if (it.roomId == roomId && it.selfParticipant == participant)
                            it.copy(recordingDrafts = retained, recordingHandoffStates = states) else it }
                    }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { note("Private recording drafts could not be opened: ${failure.message ?: "storage unavailable"}") }
        }
        if (!chatOnly) viewModelScope.launch {
            // Only fields a notice reads trigger a refresh. Posting and an
            // in-flight history acceptance must never hold the UI thread.
            room.map { value ->
                Triple(
                    dev.forgesworn.kithmoot.ui.room.inACall(
                        onCall = value.onCall,
                        mediaRunning = value.mediaRunning,
                        micOn = value.micOn,
                        cameraOn = value.cameraOn,
                        screenOn = value.screenOn,
                    ),
                    value.mute,
                    value.name,
                )
            }.distinctUntilChanged().collect { (inCall, _, _) ->
                notifications.onCall = inCall
                noticeRefresh.request()
            }
        }
        // The call as a self-managed Telecom call (see telecom/CallTelecom.kt),
        // following onCall so every way in and out of a call is covered:
        // Join, Answer, a remembered join, Leave, leaving the room.
        if (!chatOnly) viewModelScope.launch {
            room.map { it.onCall }.distinctUntilChanged().collect { onCall ->
                if (onCall) {
                    dev.forgesworn.kithmoot.telecom.CallTelecom.callJoined(getApplication(), dev.forgesworn.kithmoot.ui.start.roomLabel(_room.value.name, _room.value.roomId))
                } else {
                    if (callHeld.value) recordingHoldRevision.incrementAndGet()
                    callHeld.value = false
                    micMutedForHold = false
                    dev.forgesworn.kithmoot.telecom.CallTelecom.callLeft()
                }
            }
        }
        if (!chatOnly) viewModelScope.launch {
            dev.forgesworn.kithmoot.telecom.CallTelecom.events.collect { event ->
                when (event) {
                    dev.forgesworn.kithmoot.telecom.CallTelecomEvent.HANG_UP -> leaveCall()
                    dev.forgesworn.kithmoot.telecom.CallTelecomEvent.HOLD -> holdCall()
                    dev.forgesworn.kithmoot.telecom.CallTelecomEvent.RESUME -> resumeCall()
                }
            }
        }
        refreshSavedRooms()
        // Home observes encrypted message receipts; opening/read timestamps
        // and relay subscription cursors are never conversation activity.
        viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.flow.combine(start, stage, dev.forgesworn.kithmoot.storage.BackgroundInboxVault.revision, homeListVisible) { state, currentStage, revision, besideRoom ->
                Triple(state.account?.pubkey, if (listShown(currentStage, besideRoom)) state.savedRooms.filter {
                    !it.anonymous && (it.account == null || it.account == state.account?.pubkey)
                } else emptyList(), revision)
            }.distinctUntilChanged().collectLatest { selection ->
                // One read of each room's inbox gives its newest message time
                // and what it holds unread: no second reader, nothing fetched.
                val visible = selection.second.mapTo(mutableSetOf()) { it.id }
                val addresses = try { savedRooms.inboxAddresses(visible, selection.first) }
                    catch (_: RoomStorageException) { emptyList() }
                val inboxes = addresses.mapNotNull { address ->
                    runCatching {
                        address.room to dev.forgesworn.kithmoot.storage.BackgroundInboxVault(getApplication(),
                            address.room, address.participant, address.device).inbox.state()
                    }.getOrNull()
                }
                val times = inboxes.mapNotNull { (id, inbox) -> (id to inbox.latestMessageAt).takeIf { inbox.latestMessageAt > 0 } }.toMap()
                val unread = inboxes.mapNotNull { (id, inbox) -> (id to inbox.unread.size).takeIf { inbox.unread.isNotEmpty() } }.toMap()
                val mentioned = inboxes.filter { (_, inbox) -> inbox.unread.any { it.mentioned } }.map { it.first }.toSet()
                _start.update { state ->
                    val eligible = if (listShown(stage.value, homeListVisible.value)) state.savedRooms.filter {
                        !it.anonymous && (it.account == null || it.account == state.account?.pubkey)
                    } else emptyList()
                    val current = state.account?.pubkey == selection.first && eligible == selection.second
                    state.copy(latestMessageTimes = if (current) times else emptyMap(), unreadCounts = if (current) unread else emptyMap(),
                        mentionedRooms = if (current) mentioned else emptySet())
                }
            }
        }
        // People's follow list and its profiles belong to one account and to
        // the public-profile switch: either changing forgets them.
        viewModelScope.launch {
            var seen: Pair<String?, Boolean>? = null
            start.map { it.account?.pubkey to it.publicProfiles }.distinctUntilChanged().collect { next ->
                if (seen != null) forgetFollows()
                seen = next
            }
        }
        // The list needs pictures before a conversation is opened. Keep the
        // same public-profile switch and account boundary as the room itself.
        viewModelScope.launch(Dispatchers.IO) {
            // Profiles stay across the list being hidden, for the same account,
            // so showing it again asks only for peers with none yet. Peers that
            // relays answered for without one are not asked again for this
            // account and switch.
            var keptFor: String? = null
            var givenUpFor: Pair<String?, Boolean>? = null
            val givenUp = mutableSetOf<String>()
            kotlinx.coroutines.flow.combine(start, stage, homeListVisible) { state, currentStage, besideRoom ->
                if (listShown(currentStage, besideRoom)) privateChatProfileScope(state) else state.account?.pubkey to emptyList()
            }.distinctUntilChanged().collectLatest { selection ->
                val account = selection.first
                val sameAccount = account == keptFor
                keptFor = account
                _start.update { state -> state.copy(privateChatProfiles =
                    keptPrivateChatProfiles(state.privateChatProfiles, sameAccount, privateChatProfileScope(state))) }
                val owner = account to _start.value.publicProfiles
                if (owner != givenUpFor) { givenUp.clear(); givenUpFor = owner }
                if (selection.second.isEmpty()) return@collectLatest
                val authors = profileAuthorsToAsk(selection.second, _start.value.privateChatProfiles.keys, givenUp)
                if (authors.isEmpty()) return@collectLatest
                kotlinx.coroutines.coroutineScope {
                    RoomRouteTransitions.stable {
                    // Re-read persisted routes after waiting for a mode change.
                    val selected = _start.value.copy(savedRooms = savedRoomSummaries())
                    if (privateChatProfileScope(selected) != selection || !listShown(stage.value, homeListVisible.value)) return@stable
                    val scope = CoroutineScope(kotlin.coroutines.coroutineContext)
                    val transport = RelayPool(PROFILE_RELAYS, ordinaryRelaySockets(), scope, writeRelays = emptySet())
                    val answered = java.util.concurrent.atomic.AtomicBoolean(false)
                    try {
                        transport.start()
                        kotlinx.coroutines.withTimeoutOrNull(10_000) {
                            transport.subscribe({ listOf(Filter(kinds = listOf(0), authors = authors, limit = authors.size)) },
                                onEose = { answered.set(true) }).collect { event ->
                                val profile = decodePublicProfile(event, authors.toSet(), epochSeconds()) ?: return@collect
                                _start.update { state ->
                                    if (!listShown(stage.value, homeListVisible.value) || privateChatProfileScope(state) != selection) state else {
                                        val old = state.privateChatProfiles[event.pubkey]
                                        if (old != null && (old.createdAt > profile.createdAt ||
                                            old.createdAt == profile.createdAt && old.eventId >= profile.eventId)) state
                                        else state.copy(privateChatProfiles = state.privateChatProfiles + (event.pubkey to profile))
                                    }
                                }
                            }
                        }
                        // A relay answered and had nothing: not asked again. No answer at all is a
                        // network problem, and the next showing tries again.
                        if (answered.get()) givenUp += authors.filter { it !in _start.value.privateChatProfiles }
                    } finally { transport.stop() }
                    }
                }
            }
        }
        // Account sync and the other chat/call instance can learn a deadline
        // after this instance opened the room. Follow committed local lifetime
        // changes in every instance, even when a bookmark needs no further write.
        viewModelScope.launch(Dispatchers.IO) {
            combine(savedRooms.revision,roomLogos.revision) { _, _ -> Unit }.collect {
                try {
                    reconcileOpenRoomLifetime()
                    val rooms = savedRoomSummaries()
                    _start.update { it.copy(savedRooms = rooms) }
                }
                catch (e: CancellationException) { throw e }
                catch (_: RoomStorageException) { storageFailed() }
            }
        }
        // Self-destructing rooms: those whose end came while this phone was
        // off go now, the rest when theirs comes; the heads-up at red; and the
        // tombstone rows, which age out by themselves.
        if (!chatOnly) viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                runCatching { runDueDestructs() }
                val nodeAt = android.os.SystemClock.elapsedRealtime()
                if (nodeColdSweep?.isActive != true && (nodeColdCheckAt == Long.MIN_VALUE || nodeAt - nodeColdCheckAt >= 60_000)) {
                    nodeColdCheckAt = nodeAt
                    nodeColdSweep = launch {
                        // Known members get into this device's node rooms whenever the app runs, not only while one is
                        // open here, and newcomers' knocks reach the owner. First: the sweep waits on every room's node.
                        runCatching { getApplication<KithMootApplication>().nodeClosedKeepers.refresh() }
                        runCatching { dev.forgesworn.kithmoot.node.NodeColdRooms.sweep(getApplication()) }
                        runCatching { savedRoomSummaries() }.getOrNull()?.let { rooms -> _start.update { it.copy(savedRooms = rooms) } }
                    }
                }
                launch { runCatching { dev.forgesworn.kithmoot.storage.MediaUploadLedger(getApplication()).retry() } }
                launch { runCatching { recordingApplication.recordingUploadJournal.retry { origin, hash, auth ->
                    dev.forgesworn.kithmoot.session.deleteUploadedMedia(origin, hash, auth)
                } } }
                runCatching { sendDestructHeadsUps(epochSeconds()) }
                runCatching { destructTombstones.list(epochSeconds()) }.getOrNull()?.let { rows ->
                    if (rows != _start.value.destructTombstones) _start.update { it.copy(destructTombstones = rows) }
                }
                delay(DESTRUCT_CHECK_MS)
            }
        }
        // Which Ring me rooms cannot answer a call yet, kept current for the banner:
        // whenever the rooms or the account change, and as credentials run down.
        if (!chatOnly) viewModelScope.launch(Dispatchers.IO) {
            credentialRefreshes(start.map { it.account?.pubkey to it.savedRooms }).collect {
                runCatching { dev.forgesworn.kithmoot.service.CredentialRenewal.refresh(getApplication(), post = false) }
            }
        }
        // The call's instance owns the account, its sync and the box checks;
        // a chat-only one is handed the account by `borrowAccount`.
        viewModelScope.launch(Dispatchers.IO) {
            networkPolicy.state.collect { _ -> accountGate.withLock {
                val snapshot = networkPolicy.token()
                val enabled = snapshot.mode == AccountNetworkMode.NOSTR
                _start.update { it.copy(accountNetworkMode = snapshot.mode,
                    accountNetworkError = snapshot.persistenceError,
                    publicProfiles = enabled && display.getBoolean("publicProfiles", true),
                    profileBusy = if (enabled) it.profileBusy else false,
                    privateChatProfiles = if (enabled) it.privateChatProfiles else emptyMap(),
                    account = it.account?.let { account -> if (enabled) account else account.copy(profile = null) }) }
                try {
                    synchronized(boxPreferencesGate) {
                        if (enabled) boxDiscovery.restart() else boxDiscovery.pause()
                    }
                } catch (_: RoomStorageException) {
                    // Keep an unreadable contact vault intact and leave the rest of startup usable.
                    val message = "Contacts could not be read. Your saved data has been kept."
                    _start.update { it.copy(contactsError = message) }
                    note(message)
                }
                if (!enabled) {
                    dev.forgesworn.kithmoot.ui.room.forgetProfilePictures()
                    dev.forgesworn.kithmoot.ui.room.clearSavedProfilePictures(getApplication())
                    val followsJob = followsLookup
                    forgetFollows()
                    followsJob?.join()
                    val workspace = workspaceJob
                    closeWorkspaceActivity()
                    workspace?.join()
                    accountProfileLookup?.cancelAndJoin()
                    accountProfileLookup = null
                    if (!freshNearbyOpening) entryJob?.cancelAndJoin()
                    _room.update { it.copy(profilesEnabled = false, profiles = emptyMap()) }
                }
                pauseStaleOrdinaryRoom(snapshot)
                if (enabled) _room.update { it.copy(profilesEnabled = it.route.internet && !it.anonymous && display.getBoolean("publicProfiles", true)) }
                if (!chatOnly) reconcileAccountServices(accountSession)
                initialNetworkPolicyObservation.complete(Unit)
            } }
        }
        if (!chatOnly) restoreAccount()
        if (!chatOnly) viewModelScope.launch {
            kotlinx.coroutines.yield()
            withContext(Dispatchers.IO) {
                while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                    runCatching { if (networkPolicy.allowsNostr) boxDiscovery.tick() }.onFailure { note("Box checks could not read the contact vault.") }
                    delay(30_000)
                }
            }
        }
    }

    /** Sign this chat-only instance in as `host` is, without opening a second
     *  signer connection or a second copy of the account's sync. */
    fun borrowAccount(host: RoomViewModel) {
        check(chatOnly) { "Only a chat-only instance borrows an account." }
        borrowedAccountOwner = host
        accountSession = host.accountSession
        signerBridge = host.signerBridge
        _start.update { it.copy(account = host._start.value.account) }
        borrowedAccountProfile?.cancel()
        val borrowed = accountSession
        borrowedAccountProfile = viewModelScope.launch {
            host.start.map { it.account }.distinctUntilChanged().collect { account ->
                if (borrowedAccountOwner !== host || accountSession !== borrowed || host.accountSession !== borrowed) return@collect
                _start.update { it.copy(account = account) }
                account?.let { own -> _room.update { it.withAccountName(own.pubkey, own.profile?.name ?: own.name) } }
                account?.profile?.let { profile ->
                    _room.update { state -> if (networkPolicy.allowsNostr) state.withAccountProfile(account.pubkey, profile) else state }
                }
            }
        }
    }

    private var restoring: kotlinx.coroutines.Job? = null

    /**
     * Waits for the saved account to be opened at start-up, if it is being.
     * A call answered from a cold start reaches the room before the account
     * has: a room joined as the account cannot open without it.
     */
    suspend fun awaitAccountRestored() { restoring?.join() }

    private fun restoreAccount() {
        restoring = viewModelScope.launch(Dispatchers.IO) {
            accountStoreGate.withLock {
                if (accountSession != null) return@withLock
                val old = try {
                    _start.update { it.copy(personas = accounts.list().map(::accountView)) }
                    accounts.load()
                } catch (_: RoomStorageException) { null } ?: return@withLock
                val saved = try {
                    val migrated = old.withProvisionTransportKey()
                    try { if (migrated !== old) accounts.save(migrated) }
                    catch (error: Exception) { if (migrated !== old) migrated.clientSecretKey?.fill(0); throw error }
                    migrated
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    _start.update { it.copy(signInError = "The protected provision target could not be saved. The retained account was kept.") }
                    return@withLock
                }
                val bridge = signerBridge ?: LateBridge { signerBridge }
                try {
                    adopt(openAccount(saved, getApplication(), bridge, newAccountScope()), saved)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (saved.method == "local") {
                        retainedLegacyAccount = saved
                        _start.update { it.copy(retainedAccount = accountView(saved), signInError = null) }
                    } else {
                        _start.update { it.copy(savedSignerUnavailable = true, signInError = e.message ?: "The saved account could not be opened.") }
                    }
                }
            }
        }
    }

    /** A bridge that waits for the activity to hand one over, so a restore started before the screen is up still works. */
    private class LateBridge(private val current: () -> Nip55Bridge?) : Nip55Bridge {
        override suspend fun request(intent: Intent): Intent? {
            var bridge = current()
            var waited = 0
            while (bridge == null && waited < 5_000) { kotlinx.coroutines.delay(100); waited += 100; bridge = current() }
            return (bridge ?: throw SignerException("The screen is not ready to open the signer.")).request(intent)
        }
    }

    /** Moves the vault's session epoch durably. In-process it cancels even when the write fails, and the store is reset, so the next start fails safe. */
    private fun endVaultSession() {
        try { getApplication<KithMootApplication>().vaultSessionEnd.end() } catch (_: Exception) { }
    }

    private fun createAccountScope(): CoroutineScope =
        CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))

    private fun newAccountScope(): CoroutineScope {
        accountScope?.cancel()
        return createAccountScope().also { accountScope = it }
    }

    private suspend fun adopt(
        session: AccountSession, account: NostrAccount,
        personaScope: CoroutineScope? = null, guestPreview: Long? = null, activateSavedPersona: () -> Unit = {},
    ) = accountGate.withLock {
        val previous = accountSession
        networkServices.stop()
        networkPolicy.invalidate()
        networkPolicy.joinInvalidated()
        try { activateSavedPersona() } catch (e: RoomStorageException) {
            reconcileAccountServices(previous)
            throw e
        }
        // Signing in over another session is an account change: cancel the old
        // one's vault work. A cold start has no session, so journals still replay.
        if (previous != null) endVaultSession()
        previous?.close()
        if (personaScope != null) {
            accountScope?.cancel()
            accountScope = personaScope
        }
        closeWorkspaceActivity()
        dismissRoomInvite()
        if (personaScope != null && guestPreview == null) {
            guestAdmissionGate.clear()
            projectPreviewAccount = null
        }
        accountSession = session
        pendingProfile = null
        pendingRelayList = null
        synchronized(relayHealthGate) { relayHealthSources.clear() }
        val accountRelays = savedRelayChoices({ display.getString(it, null) }, session.signer.pubkey)
        val defaultRelays = if (personaScope != null || previous != null && previous.account.pubkey != account.pubkey)
            coldStartRelays { display.getString(it, null) }.first else _start.value.relays
        val selectedRelays = accountRelays?.filter { it.read || it.write }?.joinToString("\n") { it.url }
        // A bunker creates this scope while opening its relay pool, whereas a
        // local NIP-55 signer has no transport to create one. The public
        // profile lookup and shared-project recovery need it in both cases.
        if (accountScope == null) newAccountScope()
        val savedPersonas = runCatching { accounts.list().map(::accountView) }.getOrDefault(listOf(accountView(account)))
        val rendezvousState = rendezvousView(account)
        _start.update {
            it.copy(
                account = accountView(account), personas = savedPersonas, rendezvous = rendezvousState,
                retainedAccount = null, savedSignerUnavailable = false, signingIn = guestPreview != null, signInError = null,
                relayChoices = accountRelays.orEmpty(), relays = selectedRelays ?: defaultRelays,
                profileMetadata = null, profileBaseId = null, profileBaseAt = 0, profileMessage = null, profileBusy = false,
                profileBaseTags = emptyList(), relayListCheck = dev.forgesworn.kithmoot.account.RelayListCheck.Idle,
                dmRelays = null, dmRelayOtherTags = emptyList(), dmRelayBaseAt = 0, dmRelaysFailed = false, follows = null, followsLoading = false, followsError = null, followProfiles = emptyMap(),
                privateChatProfiles = emptyMap(), myAccountCard = null, contactCardStatus = null,
                latestMessageTimes = emptyMap(), unreadCounts = emptyMap(), mentionedRooms = emptySet(),
                projects = ProjectAccountSnapshot(), projectsBusy = false, projectError = null,
            )
        }
        if (guestPreview != null) guestAdmissionGate.selectPersona(guestPreview, account.pubkey, account.displayName.orEmpty())
        reconcileAccountServices(session)
        viewModelScope.launch(Dispatchers.IO) { recoverCircleGrantCleanup(account.pubkey, session.signer) }
    }

    private fun accountView(account: NostrAccount) = AccountView(
        pubkey = account.pubkey, npub = account.npub, short = shortNpub(account.pubkey), method = account.method,
        // The signer's name as the phone shows it; on a restore the sheet's list is not loaded yet, so ask the phone.
        signerLabel = account.signerPackage?.let { pkg ->
            (_start.value.signers.ifEmpty { installedSigners(getApplication()) }).firstOrNull { it.packageName == pkg }?.label ?: pkg
        },
        name = account.displayName,
        personaLabel = account.personaLabel,
    )

    private fun rendezvousView(account: NostrAccount): RendezvousView? {
        val clientKey = account.clientSecretKey ?: return null
        val device = runCatching { Schnorr.publicKeyHex(clientKey) }.getOrNull() ?: return null
        val active = runCatching { rendezvous.active(account.pubkey, device) }.getOrNull()
        return try { RendezvousView(activeIndex = active?.receipt?.index) } finally { active?.wipe() }
    }

    private suspend fun saveAndAdopt(session: AccountSession, account: NostrAccount) {
        accountStoreGate.withLock {
            try {
                val retained = retainedLegacyAccount ?: if (
                    getApplication<Application>().applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0
                ) accounts.load()?.takeIf { it.method == "local" } else null
                requireSameRetainedAccount(retained, account)
                accounts.save(account)
            } catch (e: Exception) {
                session.close()
                throw e
            }
            retainedLegacyAccount = null
            adopt(session, account)
        }
    }

    private suspend fun stopSignetContacts() {
        peopleNostrAccount = null
        stopPeopleNostr()
        val pairing = contactPairingJob
        cancelContactPairing()
        pairing?.join()
        contactsScope?.coroutineContext?.get(Job)?.cancelAndJoin(); contactsLifecycle?.join()
        signetContacts = null; contactInbox = null; deviceBlocks = null; contactsScope = null; contactsLifecycle = null
        _start.update { it.copy(signetContacts = SignetDirectoryView(), contactInbox = ContactInboxView(), blockedHere = emptyList(), contactsError = null) }
    }

    private fun startSignetContacts(account: AccountSession) {
        if (!networkPolicy.allowsNostr) return
        val networkToken = networkPolicy.token()
        suspend fun beforeAccountNetwork() {
            AccountWriteHold.process.awaitReleased()
            networkPolicy.requireCurrent(networkToken)
        }
        if (!account.signer.canEncrypt) return
        val urls = runCatching { parseRelays(_start.value.relays).ifEmpty { DEFAULT_RELAYS } }.getOrElse {
            _start.update { state -> state.copy(contactsError = "Check your relay settings, then reopen Contacts.") }; return
        }
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]) + Dispatchers.IO)
        contactsScope = scope
        fun connection(relays: List<String>): ContactsRelay {
            val pool = RelayPool(relays, ordinaryRelaySockets(), scope)
            pool.start()
            return ContactsRelay(pool, pool::stop)
        }
        val directory = SignetContactDirectory(account.signer, ContactAccountVault(getApplication(), account.signer.pubkey, "directory"), scope,
            ::connection, { networkPolicy.current(networkToken) && accountSession === account && contactsScope === scope }, beforeNetwork = ::beforeAccountNetwork)
        signetContacts = directory
        val blocks = dev.forgesworn.kithmoot.account.DeviceBlocks(account.signer.pubkey,
            ContactAccountVault(getApplication(), account.signer.pubkey, "blocks"))
        deviceBlocks = blocks
        contactsLifecycle = scope.launch {
            var inbox: ContactInbox? = null
            val observer = launch { directory.state.collect { value ->
                if (signetContacts === directory) { _start.update { it.copy(signetContacts = value) }; inbox?.repaint(); peopleNostrInbox?.repaint() }
            } }
            // A block made or undone here repaints the inbox at once, as Signet's do.
            val blocksObserver = launch { blocks.state.collect { value ->
                if (deviceBlocks === blocks) { _start.update { it.copy(blockedHere = value) }; inbox?.repaint(); peopleNostrInbox?.repaint() }
            } }
            var releaseKeeperBlocks: (() -> Unit)? = null
            try {
                blocks.open()
                directory.open()
                // Every node keeper on this phone asks the same as the invitation desk, room open or not.
                releaseKeeperBlocks = dev.forgesworn.kithmoot.node.NodeKeeperBlocks.register(account.signer.pubkey) { peer ->
                    directory.blocked(peer) || blocks.contains(peer)
                }
                AccountWriteHold.process.awaitReleased()
                val ownRelays = latestDmRelayList(lookUpDmRelayLists(listOf(account.signer.pubkey), urls), account.signer.pubkey)
                if (accountSession !== account) return@launch
                dev.forgesworn.kithmoot.service.BackgroundCallListenerService.handOffInvitationInbox()
                if (accountSession !== account) return@launch
                val alerts = dev.forgesworn.kithmoot.notifications.PrivateInvitationAlerts(getApplication())
                inbox = ContactInbox(account.signer, ContactAccountVault(getApplication(), account.signer.pubkey, "inbox"), scope,
                    connection((urls.filter { it in selectedReadRelays(urls) } + ownRelays).distinct()), ::connection,
                    { networkPolicy.current(networkToken) && accountSession === account && contactsScope === scope }, { peer -> mayReachContact(directory, peer) },
                    { peer -> blockedFor(directory, peer) },
                    beforeNetwork = ::beforeAccountNetwork,
                    publicRelay = { relays ->
                        val pool = RelayPool(relays, ordinaryRelaySockets(), scope, readRelays = emptySet())
                        pool.start()
                        ContactsRelay(pool, pool::stop)
                    }, publicRelayAllowed = { peoplePublicRelay(account.signer.pubkey, it) }, onIncoming = { invitation ->
                        if (!appVisible && account.account.method == "nip55" && accountSession === account && networkPolicy.current(networkToken) &&
                            runCatching { savedRooms.get(invitation.room) == null }.getOrDefault(false)) {
                            alerts.post(account.signer.pubkey, invitation)
                        }
                    })
                contactInbox = inbox
                val inboxObserver = launch { inbox.state.collect { value ->
                    if (contactInbox !== inbox) return@collect
                    _start.update { it.copy(contactInbox = value) }
                    // The follow list is otherwise looked up when People opens; an
                    // invitation from somebody followed is named before that.
                    if (value.invitations.isNotEmpty() && _start.value.follows == null) lookUpFollows(false)
                } }
                try {
                    inbox.open()
                    if (accountSession === account && contactsScope === scope) {
                        peopleNostrAccount = account
                        refreshPeopleNostr()
                    }
                    kotlinx.coroutines.awaitCancellation()
                } finally { inboxObserver.cancel() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (signetContacts === directory) _start.update { it.copy(contactsError = "Contacts could not open. Check your signer and relays, then retry.") } }
            finally { withContext(NonCancellable) {
                releaseKeeperBlocks?.invoke(); inbox?.close(); directory.close(); blocks.close(); observer.cancel(); blocksObserver.cancel()
                dev.forgesworn.kithmoot.service.BackgroundCallListenerService.refreshInvitationWatch()
            } }
        }
    }

    private fun peopleNostrPreference(account: String) = "nostrPeopleInbox." + account
    private fun peopleNostrEnabled(account: String) = display.getBoolean(peopleNostrPreference(account), true)

    fun setPeopleNostrForeground(active: Boolean) {
        peopleNostrForeground.value = active
        // The open thread and this flag both wait for STARTED, and run in observer order: after picture in
        // picture or a locked call the thread can ask first. Its read waits for the flag, and is dropped
        // if the app goes to the background before then.
        val pending = pendingPeopleRead
        pendingPeopleRead = null
        if (active && pending != null) markPeopleNostrRead(pending)
    }

    fun enablePeopleNostr(enabled: Boolean) {
        val account = accountSigner ?: return
        display.edit().putBoolean(peopleNostrPreference(account.pubkey), enabled).apply()
        if (enabled) AccountWriteHold.process.personActed()
        refreshPeopleNostr()
    }

    fun refreshPeopleNostr() {
        if (chatOnly) return
        viewModelScope.launch(Dispatchers.IO) { accountGate.withLock {
            stopPeopleNostr()
            val account = peopleNostrAccount ?: return@withLock
            val directory = signetContacts ?: return@withLock
            val actor = account.signer
            if (!networkPolicy.allowsNostr || accountSession !== account || !peopleNostrEnabled(actor.pubkey)) return@withLock
            _start.update { it.copy(nostrPeople = dev.forgesworn.kithmoot.account.NostrPeopleView(true, "Connecting to your Nostr inbox…")) }
            val token = networkPolicy.token()
            if (actor.method !in setOf("local", "nip55", "bunker")) {
                _start.update { it.copy(nostrPeople = dev.forgesworn.kithmoot.account.NostrPeopleView(true, "This signer does not offer unattended Nostr inbox decryption.")) }
                return@withLock
            }
            fun accountCurrent() = networkPolicy.current(token) &&
                accountSession === account && peopleNostrAccount === account && peopleNostrEnabled(actor.pubkey)
            peopleNostrJob = launchAccountNetwork(token) {
                val owner = coroutineContext[Job]!!
                fun receiving() = owner.isActive && accountCurrent() && peopleNostrForeground.value && !AccountWriteHold.process.isHeld
                val inbox = dev.forgesworn.kithmoot.account.NostrPeopleInbox(actor,
                    ContactAccountVault(getApplication(), actor.pubkey, "nostr-messages"), { owner.isActive && accountCurrent() },
                    { blockedFor(directory, it) }, ::epochSeconds, keepNodeInvitation = { rumor ->
                        val journal = contactInbox
                        journal?.keepNodeInvitation(rumor) { receiving() && contactInbox === journal } == true
                    }, log = { Log.i("KithMootNostr", it) })
                peopleNostrInbox = inbox
                val view = launch {
                    inbox.state.collect { value ->
                        if (peopleNostrInbox !== inbox || !accountCurrent()) return@collect
                        _start.update { it.copy(nostrPeople = value) }
                        // A message request's sender is named by their short key, and nothing is
                        // looked up about them until the account has replied (P6).
                        val requests = dev.forgesworn.kithmoot.ui.start.peopleSections(_start.value).messages.filter { it.request }.mapTo(HashSet()) { it.pubkey }
                        val senders = value.threads.filter { thread -> thread.messages.any { it.author != actor.pubkey } }.map { it.peer }
                            .filter { it !in requests }
                        if (peopleNostrForeground.value && senders.isNotEmpty()) {
                            if (_start.value.follows == null) lookUpFollows(false)
                            lookUpPeopleProfiles(senders)
                        }
                    }
                }
                try {
                    peopleNostrForeground.first { it }
                    inbox.open()
                    // A visible send may open a signer activity. Keep its journal and scope
                    // while Android pauses this screen, and stop listening for new arrivals.
                    var relays = emptyList<String>()
                    var recheckAt = 0L
                    peopleNostrForeground.collectLatest { active ->
                        if (!active) return@collectLatest
                        try {
                            listenToPeopleInbox(inbox, actor, ::receiving) {
                                if (android.os.SystemClock.elapsedRealtime() >= recheckAt) {
                                    relays = peopleNostrRelays(listOf(actor.pubkey))[actor.pubkey].orEmpty()
                                    val duration = if (relays.isEmpty()) 30_000L else 5 * 60_000L
                                    recheckAt = android.os.SystemClock.elapsedRealtime() + duration
                                }
                                relays.filter { peoplePublicRelay(actor.pubkey, it) }
                            }
                        }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { inbox.connectionStatus("The Nostr relays could not open. Check your connection and refresh.") }
                    }
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) {
                    inbox.connectionStatus("The Nostr inbox could not open. Check your signer and relays, then refresh.")
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    view.cancel()
                    if (peopleNostrInbox === inbox) peopleNostrInbox = null
                    withContext(NonCancellable) { inbox.close() }
                }
            }
        } }
    }

    private suspend fun listenToPeopleInbox(inbox: dev.forgesworn.kithmoot.account.NostrPeopleInbox,
        actor: ParticipantSigner, receiving: () -> Boolean, resolve: suspend () -> List<String>) = coroutineScope {
        AccountWriteHold.process.awaitReleased()
        if (!receiving()) return@coroutineScope
        inbox.connectionStatus("Connecting to your Nostr inbox…")
        val relays = resolve()
        if (!receiving()) return@coroutineScope
        if (relays.isEmpty()) {
            inbox.connectionStatus("Publish your Nostr inbox relays to receive messages.")
            return@coroutineScope
        }
        val auth = dev.forgesworn.kithmoot.relay.RelayAuthenticatorProvider { url ->
            if (url !in relays || !receiving()) null else object : dev.forgesworn.kithmoot.relay.RelayAuthenticator {
                override val pubkey = actor.pubkey
                override suspend fun sign(url: String, challenge: String): NostrEvent {
                    fun allowed() = url in relays && receiving() && peoplePublicRelay(actor.pubkey, url)
                    check(allowed())
                    val at = epochSeconds()
                    val tags = authenticationTags(url, challenge)
                    val signed = actor.signInboxEvent(22242, at, tags, "", ::allowed)
                        ?: throw SignerException("Allow this relay’s authentication in your signer.")
                    check(allowed())
                    return checkedSignedEvent(signed, pubkey, 22242, at, tags, "")
                }
            }
        }
        val pool = RelayPool(relays, ordinaryRelaySockets(), this, authenticators = auth,
            writeRelays = emptySet(), publicAuthOnChallenge = true)
        pool.start()
        try {
            launch {
                delay(12_000)
                val evidence = pool.health.value
                if (relays.all { evidence[it]?.read == "History read confirmed" }) inbox.connectionStatus("")
                else inbox.connectionStatus("Some inbox relays did not confirm their history. Check the relay or signer and refresh.")
                while (true) { delay(30_000); inbox.repaint() }
            }
            val filter = Filter(kinds = listOf(1059), tags = mapOf("#p" to listOf(actor.pubkey)),
                since = epochSeconds() - 32 * 86_400L, limit = dev.forgesworn.kithmoot.account.NostrPeopleInbox.MAX_MESSAGES)
            pool.subscribe(listOf(filter)).collect { event -> inbox.receive(event, receiving) }
        } finally { pool.stop() }
    }

    private suspend fun stopPeopleNostr() {
        peopleNostrJob?.cancelAndJoin(); peopleNostrJob = null
        peopleNostrInbox = null
        _start.update { it.copy(nostrPeople = dev.forgesworn.kithmoot.account.NostrPeopleView()) }
    }

    private fun peoplePublicRelay(account: String, url: String): Boolean {
        if (url in circleRelaySet()) return false
        val pairedRelay = nodeStore.pair(account)?.origin?.replaceFirst("https://", "wss://")?.plus("/events")
        return url != pairedRelay
    }

    /** Explicit public profile lookup from People. No account authentication
     * or private-room routing is supplied to the short-lived search pool. */
    internal suspend fun searchPeopleOnNostr(input: String): List<PeopleSearchResult> = withContext(Dispatchers.IO) {
        val query = requireNotNull(peopleSearchQuery(input))
        val account = requireNotNull(_start.value.account?.pubkey)
        val token = networkPolicy.token()
        fun current(): Boolean {
            val state = _start.value
            return state.account?.pubkey == account && state.publicProfiles && !anonymousRoom && networkPolicy.current(token)
        }
        fun blocked(peer: String) = peer == account || signetContacts?.let { blockedFor(it, peer) } == true || deviceBlocks?.contains(peer) == true
        check(current())
        networkPolicy.guardJob(token, currentCoroutineContext()[Job]!!)
        val address = peopleSearchAddress(query)
        val peer = if (address != null) resolvePeopleAddress(address, networkPolicy, token) else peopleSearchKey(query)
        check(current())
        if (address != null && peer == null || peer != null && blocked(peer)) return@withContext emptyList()
        val relays = if (peer == null) listOf(PEOPLE_SEARCH_RELAY) else listOf(PEOPLE_PROFILE_RELAY, PEOPLE_SEARCH_RELAY)
        val filter = if (peer == null) Filter(kinds = listOf(0), search = query, limit = PEOPLE_SEARCH_LIMIT)
            else Filter(kinds = listOf(0), authors = listOf(peer), limit = PEOPLE_EXACT_PROFILE_LIMIT)
        var profiles = emptyList<PeopleSearchProfile>()
        for (url in relays) {
            if (!peoplePublicRelay(account, url)) continue
            val events = try {
                RoomRouteTransitions.stable {
                    check(current() && peoplePublicRelay(account, url))
                    val pool = RelayPool(listOf(url), ordinaryRelaySockets(), CoroutineScope(currentCoroutineContext()), writeRelays = emptySet())
                    try {
                        pool.start()
                        pool.queryAvailable(listOf(filter), if (peer == null) 5_000L else 3_000L)
                    } finally { pool.stop() }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (peer == null) throw failure else emptyList() }
            check(current())
            profiles = peopleSearchProfiles(events, query, epochSeconds(), peer).filterNot { blocked(it.event.pubkey) }
            if (profiles.isNotEmpty()) break
        }
        check(current())
        if (peer != null && profiles.isEmpty() && !blocked(peer)) return@withContext listOf(PeopleSearchResult(peer))

        val state = _start.value
        val known = state.follows.orEmpty().toSet() + state.nostrPeople.threads.map { it.peer } +
            state.signetContacts.contacts.map { it.pubkey } + state.contactCards.map { it.p }
        val found = profiles.filter { it.event.pubkey in known }
        if (found.isNotEmpty()) {
            val incoming = found.associate { it.event.pubkey to it.profile }
            synchronized(peopleProfileGate) {
                if (current()) {
                    _start.update { value -> if (!current()) value
                        else value.copy(followProfiles = mergedPeopleProfiles(value.followProfiles, incoming, MAX_PEOPLE_PROFILES)) }
                    runCatching { PeopleProfileCache.onDevice(getApplication(), account).put(found.map { it.event }) }
                }
            }
        }
        profiles.map { it.searchResult(address) }
    }

    private suspend fun peopleNostrRelays(authors: List<String>): Map<String, List<String>> {
        val account = accountSigner?.pubkey ?: return emptyMap()
        val directory = (accountRelayChoices().filter { it.read }.map { it.url } + PROFILE_RELAYS)
            .filter { peoplePublicRelay(account, it) }
        val events = lookUpDmRelayLists(authors, directory).filter { it.createdAt in 0..epochSeconds() + 60 }
        return authors.associateWith { author -> latestDmRelayList(events, author).filter { peoplePublicRelay(account, it) } }
    }

    internal fun invitePeopleToNodeChat(peer: String, name: String) {
        if (!nostrActionAllowed() || anonymousRoom) return
        val actor = accountSigner ?: return
        val directory = signetContacts ?: return
        val inbox = contactInbox ?: return
        val token = networkPolicy.token()
        fun allowed() = accountSigner === actor && signetContacts === directory && contactInbox === inbox &&
            networkPolicy.current(token) && peer != actor.pubkey && !blockedFor(directory, peer)
        if (!allowed()) return
        AccountWriteHold.process.personActed()
        if (_stage.value == Stage.ROOM) leave()
        enter(label = "Private chat", opening = "Preparing your KithMoot invitation…") {
            check(allowed() && inbox.state.value.ready) { "Wait for your private invitation inbox to open." }
            val offered = inbox.state.value.invitations.filter { it.node && (it.sender == peer || it.recipient == peer) &&
                roomBookmarks?.forgotten(it.room) != true }
                .minWithOrNull(compareBy<ContactInvitation> { it.sentAt }.thenBy { it.room })
            if (offered != null) {
                if (offered.sender == actor.pubkey) contactsScope?.launch { inbox.retry() }
                openContactInvitationNow(offered, actor)
                return@enter
            }
            val policy = dmPolicy(actor.pubkey, peer).toJson()
            val known = roomBookmarks?.state?.value?.rooms.orEmpty().firstOrNull { room ->
                NodeRooms.parseLink(room.link, epochSeconds())?.existing?.policy == policy && roomBookmarks?.forgotten(room.roomId) != true
            }
            if (known != null) { openContactLink(known.roomId, known.link, actor, name); return@enter }
            val pair = nodeStore.pair(actor.pubkey)
                ?: throw RoomRecoveryException(dev.forgesworn.kithmoot.ui.start.PeopleWords.INVITE_NEEDS_NODE)
            val routes = peopleNostrRelays(listOf(actor.pubkey, peer))
            val theirs = routes[peer].orEmpty()
            val ours = routes[actor.pubkey].orEmpty()
            dev.forgesworn.kithmoot.account.nostrInboxRelayProblem(ours, theirs)?.let {
                throw RoomRecoveryException(it)
            }
            check(allowed() && nodeStore.pair(actor.pubkey) == pair)
            val creator = dev.forgesworn.kithmoot.node.NodeRoomCreator(nodeStore, nodeJoinIdentities,
                dev.forgesworn.kithmoot.node.NodeClient(now = ::epochSeconds, allowed = ::allowed), ::allowed, ::epochSeconds)
            val retained = nodeStore.recoverableCreations(actor.pubkey).filter { it.node.origin == pair.origin &&
                it.node.serviceKey == pair.serviceKey && it.node.endsAt == null && it.node.existing?.policy == policy &&
                roomBookmarks?.forgotten(it.node.room) != true }.minByOrNull { it.node.event.createdAt }
            val room = retained ?: creator.prepare(pair, actor, membersPolicy = policy)
            val created = creator.complete(room.node.room, actor)
            val saved = created.saved(selectedWebApp.joinBase, name, epochSeconds())
            check(allowed())
            dev.forgesworn.kithmoot.ui.start.inviteWithNote({ noteBeforeInvitation(peer) }) {
                check(allowed())
                inbox.enqueue(peer, saved.id, requireNotNull(saved.joinUrl), theirs, ours)
            }
            check(allowed())
            savedRooms.save(saved)
            contactsScope?.launch { inbox.retry() }
            openSaved(saved)
        }
    }

    fun markPeopleNostrRead(ids: Set<String>) {
        val inbox = peopleNostrInbox ?: return
        if (!peopleNostrForeground.value) { pendingPeopleRead = ids; return }
        launchAccountNetwork(networkPolicy.token()) { runCatching { inbox.markRead(ids) } }
    }

    fun sendPeopleNostr(peer: String, text: String, parent: String?) {
        if (!peopleNostrForeground.value) { Log.i("KithMootNostr", "send skipped: People not in the foreground"); return }
        if (accountSession == null) return
        AccountWriteHold.process.personActed()
        launchAccountNetwork(networkPolicy.token()) { sendPeopleNostrNow(peer, text, parent) }
    }

    /**
     * One send through the account's own sockets, finished before it returns. The thread and the
     * invitation note both use it, so a note is an ordinary message with its own outcome.
     * Never a room's sockets: a room open in the background does not block it.
     */
    private suspend fun sendPeopleNostrNow(peer: String, text: String, parent: String?) {
        val account = accountSession ?: return
        val inbox = peopleNostrInbox ?: run {
            // Send must never do nothing at all: say why, in the thread the person is looking at.
            Log.i("KithMootNostr", "send skipped: Nostr inbox not open")
            _start.update { it.copy(nostrPeople = it.nostrPeople.copy(sends = dev.forgesworn.kithmoot.account.NostrPeopleInbox.nextSerial(),
                notSentTo = peer, sendStatus = "Your Nostr inbox is not open yet. Wait for it to connect, then try again.")) }
            return
        }
        val token = networkPolicy.token()
        inbox.send(peer, text, parent, ::peopleNostrRelays) { event, relays, allowed ->
            fun current() = peopleNostrInbox === inbox && accountSession === account && networkPolicy.current(token) &&
                !AccountWriteHold.process.isHeld && allowed() && relays.all { peoplePublicRelay(account.signer.pubkey, it) }
            check(current())
            val accepted = dev.forgesworn.kithmoot.account.deliverToInboxRelays(event, relays, ordinaryRelaySockets(), ::epochSeconds, ::current) {
                Log.i("KithMootNostr", it)
            }
            check(accepted.isNotEmpty()) { "No inbox relay accepted the message." }
            accepted
        }
    }

    /**
     * The one-line note that goes ahead of a new private-chat invitation (P8): its own message,
     * sent and settled before the chat opens, since opening it switches rooms. It never stops the
     * invitation, whatever becomes of it. Nothing is sent when the inbox is off.
     */
    private suspend fun noteBeforeInvitation(peer: String) {
        if (peopleNostrInbox == null || !peopleNostrForeground.value) return
        sendPeopleNostrNow(peer, dev.forgesworn.kithmoot.ui.start.PeopleWords.INVITE_NOTE, null)
    }

    fun refreshSignetContacts() {
        if (!nostrActionAllowed()) return
        val networkToken = networkPolicy.token()
        AccountWriteHold.process.personActed()
        viewModelScope.launch(Dispatchers.IO) { accountGate.withLock {
            if (!networkPolicy.current(networkToken)) return@withLock
            val account = accountSession ?: return@withLock
            stopSignetContacts(); startSignetContacts(account)
        } }
    }

    /** Links Signet's contacts. [tiers] and [checks] are the two opt-in boxes:
     *  off, Signet is asked for names, keys and blocks only. */
    fun linkSignetContacts(tiers: Boolean = false, checks: Boolean = false) {
        if (!nostrActionAllowed()) return
        AccountWriteHold.process.personActed()
        val directory = signetContacts ?: return
        cancelContactPairing()
        contactPairingJob = viewModelScope.launch(Dispatchers.IO) {
            _start.update { it.copy(contactsBusy = true, contactsError = null) }
            try {
                val relay = dev.forgesworn.kithmoot.account.SignetSignIn.RELAYS.first()
                val request = directory.beginPairing(relay, dev.forgesworn.kithmoot.account.signetContactExtras(tiers, checks))
                _start.update { it.copy(contactPairingUri = request.uri) }
                _browser.emit(dev.forgesworn.kithmoot.account.SignetSignIn.ORIGIN + "/pair?" + request.uri.substringAfter('?'))
                val linked = directory.awaitPairing(request, relay) { code ->
                    val reply = kotlinx.coroutines.CompletableDeferred<Boolean>()
                    contactConfirmation = reply
                    _start.update { it.copy(contactPairingCode = code) }
                    try { reply.await() } finally { if (contactConfirmation === reply) contactConfirmation = null }
                }
                if (!linked && signetContacts === directory) _start.update { it.copy(contactsError = "Contacts were not linked. Share names, keys and blocks in Signet, then confirm the code.") }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (signetContacts === directory) _start.update { it.copy(contactsError = "Contacts could not be linked. Check Signet and try again.") } }
            finally { if (signetContacts === directory) _start.update { it.copy(contactsBusy = false, contactPairingCode = null, contactPairingUri = null) } }
        }
    }

    fun confirmContactPairing() { contactConfirmation?.complete(true) }
    fun cancelContactPairing() {
        contactConfirmation?.complete(false); contactConfirmation = null
        contactPairingJob?.cancel(); contactPairingJob = null; signetContacts?.cancelPairing()
        _start.update { it.copy(contactsBusy = false, contactPairingUri = null, contactPairingCode = null) }
    }
    fun retryContactInvitations() {
        AccountWriteHold.process.personActed()
        val inbox = contactInbox ?: return
        contactsScope?.launch { inbox.retry() }
    }
    fun dismissContactInvitation(id: String) {
        val inbox = contactInbox ?: return
        contactsScope?.launch { try { inbox.dismiss(id) } catch (e: CancellationException) { throw e }
            catch (_: Exception) { _start.update { it.copy(contactsError = "This invitation could not be dismissed. Retry any pending delivery first.") } } }
    }

    /** Declines an invitation and blocks its sender on this phone. Dismissed
     *  first, so unblocking later never brings it back. They are not told. */
    fun declineAndBlockInvitation(id: String) {
        val inbox = contactInbox ?: return
        val blocks = deviceBlocks ?: return
        val self = accountSigner?.pubkey ?: return
        val invite = inbox.state.value.invitations.firstOrNull { it.id == id } ?: return
        val peer = if (invite.sender == self) invite.recipient else invite.sender
        contactsScope?.launch { try { inbox.dismiss(id); blocks.block(peer) } catch (e: CancellationException) { throw e }
            catch (_: Exception) { _start.update { it.copy(contactsError = "That invitation could not be declined. Try again.") } } }
    }

    /** Blocks or unblocks somebody on this phone. Nothing is published and
     *  they are not told (owner decision, 20 October 2026). */
    fun setBlocked(peer: String, blocked: Boolean) {
        val blocks = deviceBlocks ?: return
        contactsScope?.launch { try { if (blocked) blocks.block(peer) else blocks.unblock(peer) } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _start.update { it.copy(contactsError = e.message?.takeIf { m -> m.endsWith('.') } ?: "That could not be changed. Try again.") } } }
    }

    /** Blocked in Signet or on this phone: either refuses. */
    private fun blockedFor(directory: SignetContactDirectory, peer: String): Boolean =
        directory.blocked(peer) || deviceBlocks?.contains(peer) == true

    private suspend fun reconcileAccountServices(account: AccountSession?) {
        networkServices.reconcile(account)
        if (account != null && chatGroupSync == null) {
            openChatGroups(account, null, viewModelScope) { false }
        }
    }

    private fun openChatGroups(account: AccountSession, pool: RelayPool?, parent: CoroutineScope, permitted: () -> Boolean) {
        check(chatGroupSync == null)
        val child = SupervisorJob(parent.coroutineContext[Job])
        val scope = CoroutineScope(parent.coroutineContext + child + Dispatchers.IO)
        val layout = ChatGroupSync(account.signer,
            AccountSettingsVault(getApplication(), "${ChatGroupSync.LABEL}.${account.signer.pubkey}", 16 * 1024 * 1024),
            pool, scope, current = { child.isActive && accountSession === account },
            canSync = permitted, changed = { value -> _start.update { it.copy(chatLayout = value) } },
            beforePublish = { AccountWriteHold.process.awaitReleased() })
        chatGroupSync = layout
        chatGroupJob = child
        scope.launch { layout.run() }
        scope.launch {
            _start.map { current ->
                if (!current.chatLayout.ready) emptySet() else current.savedRooms
                    .filter { it.pinned && !it.anonymous && it.account == account.signer.pubkey }
                    .map { it.id }.toSet()
            }.distinctUntilChanged().collect { pins ->
                if (pins.isNotEmpty()) layout.change(ImportChatPins(pins))
            }
        }
    }

    private suspend fun stopRoomBookmarks() {
        chatGroupJob?.cancelAndJoin()
        chatGroupJob = null
        chatGroupSync = null
        _start.update { it.copy(chatLayout = ChatLayout()) }
        spryAccountAction?.cancelAndJoin(); spryAccountAction = null
        roomBookmarkScope?.coroutineContext?.get(Job)?.cancelAndJoin()
        roomBookmarkLifecycle?.join()
        roomBookmarks?.close()
        roomBookmarks = null; roomBookmarkScope = null; roomBookmarkLifecycle = null
        spryAccountSync?.close(); spryAccountSync = null
        readPositionSync?.close(); readPositionSync = null
        reportRelayHealth("rooms", emptyMap())
        _start.update { it.copy(roomBookmarks = RoomBookmarkSnapshot(), roomSyncBusy = false, roomSyncError = null, relayHealth = emptyMap(), sprySyncStatus = "", sprySyncAvailable = false) }
    }

    private fun startRoomBookmarks(account: AccountSession) {
        if (!networkPolicy.allowsNostr) return
        val networkToken = networkPolicy.token()
        suspend fun beforeAccountNetwork() {
            AccountWriteHold.process.awaitReleased()
            networkPolicy.requireCurrent(networkToken)
        }
        if (!account.signer.canEncrypt) {
            _start.update { it.copy(roomBookmarks = RoomBookmarkSnapshot(error = "Your signer needs private-data support to sync chats and rooms."), sprySyncStatus = "Your signer needs private-data support to sync Spry. This pairing stays on this device.", sprySyncAvailable = false) }; return
        }
        val relays = try { parseRelays(_start.value.relays).ifEmpty { DEFAULT_RELAYS } }
        catch (_: Exception) { _start.update { it.copy(roomBookmarks = RoomBookmarkSnapshot(error = "Check Relay settings, then retry room sync.")) }; return }
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]) + Dispatchers.IO)
        val pool = RelayPool(relays, ordinaryRelaySockets(), scope, readRelays = selectedReadRelays(relays), writeRelays = selectedWriteRelays(relays))
        val bookmarks = RoomBookmarks(account.signer, pool, RoomBookmarkVault(getApplication(), account.signer.pubkey), scope,
            beforePublish = ::beforeAccountNetwork,
            onTombstone = { roomId -> if (!chatOnly) viewModelScope.launch(Dispatchers.IO) { bookmarkTombstoned(roomId) } })
        val spry = dev.forgesworn.kithmoot.account.SpryAccountSync(account.signer, pool,
            dev.forgesworn.kithmoot.storage.SpryAccountVault(getApplication(), account.signer.pubkey), scope,
            current = { networkPolicy.current(networkToken) && accountSession === account }, adopt = { pair ->
                if (networkPolicy.current(networkToken) && accountSession === account) {
                    val store = dev.forgesworn.kithmoot.media.SpryPairingStore(getApplication())
                    // Another device cleared the pairing: its records go. It changed: only expired records go,
                    // since pending ones still hold their own copy of the old secret. Each goes only after the
                    // open room has dropped the old pairing, so a lifted gate never grants with it.
                    val gone = if (pair != null) runCatching { store.readId() }.getOrNull().also { store.save(pair) }
                        else store.read(account.signer.pubkey)?.id?.also { store.remove() }
                    withContext(Dispatchers.Main.immediate) {
                        if (networkPolicy.current(networkToken) && accountSession === account) refreshSpryAccess()
                    }
                    if (gone != null && gone != pair?.id) spryWithdrawals.forgetPairing(gone, expiredOnly = pair != null)
                    if (gone != pair?.id) runCatching { spryWithdrawals.forgetDamaged() }
                }
            }, status = { message -> if (networkPolicy.current(networkToken) && accountSession === account) _start.update { it.copy(sprySyncStatus = message) } },
            beforePublish = ::beforeAccountNetwork)
        spryAccountSync = spry
        val readSync = dev.forgesworn.kithmoot.account.ReadPositionSync(
            signer = account.signer,
            transport = pool,
            scope = scope,
            onRemoteAhead = { roomId, positions ->
                if (networkPolicy.current(networkToken) && accountSession === account) {
                    val pos = positions[""] ?: return@ReadPositionSync
                    val saved = savedRooms.get(roomId)?.takeIf { !it.anonymous && it.participant == account.signer.pubkey } ?: return@ReadPositionSync
                    runCatching {
                        val inbox = dev.forgesworn.kithmoot.storage.BackgroundInboxVault(getApplication(), saved.id, saved.participant, saved.devicePubkey).inbox
                        inbox.applyRemoteRead(pos)
                        if (inbox.state().unread.isEmpty()) {
                            dev.forgesworn.kithmoot.notifications.MessageNotices.cancel(getApplication(), saved.id)
                        }
                    }
                }
            },
            beforePublish = ::beforeAccountNetwork,
            now = ::epochSeconds,
        )
        readPositionSync = readSync
        _start.update { it.copy(sprySyncAvailable = true) }
        roomBookmarks = bookmarks; roomBookmarkScope = scope
        openChatGroups(account, pool, scope) { networkPolicy.current(networkToken) }
        _start.update { it.copy(roomBookmarks = RoomBookmarkSnapshot(syncing = true), roomSyncError = null) }
        roomBookmarkLifecycle = scope.launch {
            pool.start()
            val healthObserver = launch { pool.health.collect { value -> if (roomBookmarks === bookmarks) reportRelayHealth("rooms", value) } }
            val observer = launch { bookmarks.state.collect { value ->
                if (roomBookmarks === bookmarks) {
                    _start.update { it.copy(roomBookmarks = value) }
                    reconcileBookmarkedLifetimes(bookmarks, value)
                    reconcilePrivateChatLabels(bookmarks, value)
                    adoptSharedOwners(bookmarks.identity, value)
                }
            } }
            // Once the account's bookmarks have loaded, give any room it already
            // lists the secret this phone holds for it, so another device can open it.
            val sharing = launch {
                bookmarks.state.first { it.ready || it.error != null }
                if (roomBookmarks === bookmarks && bookmarks.state.value.ready) changeRoomBookmarks { shareGroupAdmissions(it); shareOwners(it) }
            }
            val spryLookup = launch {
                try { spry.open() }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { if (networkPolicy.current(networkToken) && accountSession === account) _start.update { it.copy(sprySyncStatus = "Spry sync could not open. Your local pairing is kept.") } }
            }
            val readSyncFollower = launch {
                val followedIds = mutableSetOf<String>()
                start.map { state ->
                    state.savedRooms.filter { !it.anonymous && it.account == account.signer.pubkey }.map { it.id }.toSet()
                }.distinctUntilChanged().collect { wanted ->
                    if (!networkPolicy.current(networkToken) || accountSession !== account) return@collect
                    for (removed in followedIds - wanted) {
                        readSync.forget(removed)
                        followedIds.remove(removed)
                    }
                    for (added in wanted - followedIds) {
                        val saved = savedRooms.get(added)?.takeIf { !it.anonymous && it.participant == account.signer.pubkey } ?: continue
                        val derived = deriveRoom(saved.secret)
                        try {
                            val localPos = runCatching {
                                dev.forgesworn.kithmoot.storage.BackgroundInboxVault(getApplication(), saved.id, saved.participant, saved.devicePubkey)
                                    .inbox.state().readPosition
                            }.getOrNull()
                            val localMap = if (localPos != null) mapOf("" to localPos) else emptyMap()
                            readSync.follow(saved.id, derived.roomKey, localMap, saved.ends)
                            followedIds.add(saved.id)
                        } finally {
                            derived.roomKey.fill(0)
                        }
                    }
                }
            }
            try { bookmarks.open(); kotlinx.coroutines.awaitCancellation() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (roomBookmarks === bookmarks) _start.update { it.copy(roomBookmarks = bookmarks.state.value) } }
            finally { withContext(NonCancellable) { readSyncFollower.cancelAndJoin(); readSync.close(); spryLookup.cancelAndJoin(); spry.close(); bookmarks.close(); pool.stop(); observer.cancel(); healthObserver.cancel(); sharing.cancel() } }
        }
    }

    /** A locally saved room must learn an expiry that another device synced later. */
    private suspend fun reconcileBookmarkedLifetimes(bookmarks: RoomBookmarks, snapshot: RoomBookmarkSnapshot) {
        if (!snapshot.ready || bookmarks.identity != accountSigner?.pubkey) return
        var changed = false
        gate.withLock {
            if (roomBookmarks !== bookmarks || bookmarks.identity != accountSigner?.pubkey) return@withLock
            for (bookmark in snapshot.rooms) {
                val saved = savedRooms.get(bookmark.roomId) ?: continue
                val learned = saved.learnBookmarkLifetime(bookmark, bookmarks.identity)
                if (learned === saved) continue
                val updated = savedRooms.update(saved.id) { it.learnBookmarkLifetime(bookmark, bookmarks.identity) } ?: continue
                changed = true
                if (savedRoom?.id == updated.id) {
                    savedRoom = updated
                    _room.update { if (it.roomId == updated.id) it.copy(endsAt = updated.ends, destruct = updated.destruct, startsAt = updated.startsAt) else it }
                    val live = session
                    val scope = sessionScope
                    if (live != null && scope != null && updated.ends != saved.ends) updated.ends?.let { end ->
                        live.learnRoomEnd(end)
                        endConferenceAt(live, scope, end, updated.id)
                    }
                }
            }
        }
        if (changed) { refreshSavedRooms(); runDueDestructs() }
    }

    private suspend fun reconcilePrivateChatLabels(bookmarks: RoomBookmarks, snapshot: RoomBookmarkSnapshot) {
        if (!snapshot.ready || bookmarks.identity != accountSigner?.pubkey) return
        var changed = false
        gate.withLock {
            if (roomBookmarks !== bookmarks || bookmarks.identity != accountSigner?.pubkey) return@withLock
            for (bookmark in snapshot.rooms) {
                val saved = savedRooms.get(bookmark.roomId) ?: continue
                if (!saved.viaAccount || saved.participant != bookmarks.identity || !isDmPolicy(saved.policy) || saved.chatLabel == bookmark.chatLabel) continue
                val updated = savedRooms.update(saved.id) { it.withChatLabel(bookmark.chatLabel) } ?: continue
                changed = true
                if (savedRoom?.id == updated.id && savedRoom?.participant == updated.participant) {
                    savedRoom = updated
                    _room.update { if (it.roomId == updated.id && it.selfParticipant == updated.participant) it.copy(chatLabel = updated.chatLabel) else it }
                }
            }
        }
        if (changed) refreshSavedRooms()
    }

    fun refreshRoomBookmarks() {
        if (!nostrActionAllowed()) return
        AccountWriteHold.process.personActed()
        viewModelScope.launch(Dispatchers.IO) {
            val bookmarks = restartRoomBookmarks() ?: return@launch
            roomBookmarkScope?.launch {
                bookmarks.state.first { it.ready || it.error != null }
                if (bookmarks.state.value.ready) bookmarks.retry()
            }
        }
    }

    private suspend fun restartRoomBookmarks(): RoomBookmarks? {
        val networkToken = networkPolicy.token()
        return withContext(Dispatchers.IO) { accountGate.withLock {
            if (!networkPolicy.allowsNostr || !networkPolicy.current(networkToken)) return@withLock null
            val account = accountSession ?: return@withLock null
            stopRoomBookmarks(); startRoomBookmarks(account)
            roomBookmarks
        } }
    }

    private fun changeRoomBookmarks(action: suspend (RoomBookmarks) -> Unit) {
        if (!networkPolicy.allowsNostr) return
        val bookmarks = roomBookmarks ?: return
        val scope = roomBookmarkScope ?: return
        scope.launch { roomBookmarkEditing.withLock {
            if (roomBookmarks !== bookmarks) return@withLock
            _start.update { it.copy(roomSyncBusy = true, roomSyncError = null) }
            try { action(bookmarks) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (roomBookmarks === bookmarks) _start.update {
                it.copy(roomSyncError = "This room change could not be synced. Your rooms on this phone have been kept. Check your signer and retry.")
            } }
            finally { if (roomBookmarks === bookmarks) _start.update { it.copy(roomSyncBusy = false) } }
        } }
    }

    private fun accountBookmark(room: SavedRoom, account: String): AccountRoom? {
        if (!room.viaAccount || room.participant != account || room.anonymous || room.secondary || room.retired || room.movedOn) return null
        return try { RoomBookmarks.validateLink(room.joinUrl, room.id, room.openedAt)
            AccountRoom(room.id, room.joinUrl, room.name, room.openedAt, groupAdmission(room), room.ends, room.destruct, room.startsAt, chatLabel = room.chatLabel)
        } catch (_: Exception) { null }
    }

    /** The secret of a group, or a keeper room on its version 8 link, this phone has joined, for the
     *  account's bookmark. They carry no delegated, expiring permission. */
    private fun groupAdmission(room: SavedRoom): String? = room.bookmarkAdmission()

    /** A bookmarked room whose keeper changed it to asking first: the bookmark follows, with the
     *  keeper's link and the room's secret, so the account's other devices keep it. A room not
     *  bookmarked stays so. */
    private fun refreshKeeperBookmark(room: SavedRoom) {
        val bookmarks = roomBookmarks ?: return
        val mine = accountBookmark(room, bookmarks.identity) ?: return
        val listed = bookmarks.state.value.rooms.firstOrNull { it.roomId == room.id } ?: return
        if (listed.link == mine.link && listed.admission == mine.admission) return
        changeRoomBookmarks { if (it === bookmarks) it.save(listed.copy(link = mine.link, admission = mine.admission)) }
    }

    /** A moved room's owner key this phone keeps goes to the account's bookmark,
     *  with any removal the record lacks, so the person's other devices keep
     *  the room too. Each save is a signer request, so new members alone never
     *  send one. Never adds a room to the account on its own. */
    private suspend fun shareOwners(bookmarks: RoomBookmarks) {
        for (bookmarked in bookmarks.state.value.rooms) {
            val mine = try { dev.forgesworn.kithmoot.node.NodeSharedOwners.export(nodeStore, bookmarks.identity, bookmarked.roomId) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: continue
            val listed = bookmarked.owner
            // A room made on this phone keeps its key here, by its native keeper's design: only a
            // moved room, or one whose key the account already carries, sends its news.
            if (listed?.key != mine.key && !dev.forgesworn.kithmoot.node.NodeSharedOwners.moved(nodeStore, bookmarks.identity, bookmarked.roomId)) continue
            // News is the key, a removal, or members where the record names none; not members added to a list.
            if (listed != null && listed.key == mine.key && mine.removed.all { it in listed.removed } &&
                !(listed.members.isEmpty() && mine.members.isNotEmpty())) continue
            bookmarks.save(bookmarked.copy(owner = AccountRoomOwner.merge(mine, listed)))
        }
    }

    /** Owner keys the account's other devices shared: a moved room this phone is a member of is
     *  kept from here too, and their removals apply to this phone's own journal. */
    private fun adoptSharedOwners(account: String, snapshot: RoomBookmarkSnapshot) {
        val shared = snapshot.rooms.mapNotNull { room -> room.owner?.let { room.roomId to it } }
        if (shared.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            // As the closed-room keepers are: nothing reaches a node while the account's network policy forbids it.
            val network = getApplication<KithMootApplication>().accountNetwork; val token = network.token()
            val allowed = { network.allowsNostr && network.current(token) }
            if (!allowed()) return@launch
            val client = dev.forgesworn.kithmoot.node.NodeClient(now = ::epochSeconds, allowed = allowed)
            var adopted = false
            for ((room, owner) in shared) try {
                if (dev.forgesworn.kithmoot.node.NodeSharedOwners.adopt(nodeStore, account, room, owner)) adopted = true
                val node = nodeStore.custody(account, room)?.node ?: continue
                dev.forgesworn.kithmoot.node.NodeSharedOwners.apply(nodeStore, account, room, owner, allowed) { event, root -> client.postGrant(node, event, root) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { /* The next change to the account's rooms tries again. */ }
            if (adopted) getApplication<KithMootApplication>().nodeClosedKeepers.refresh()
        }
    }

    /** Rooms already bookmarked without their secret get it once, so a new
     *  device can open them. Never adds a room to the account on its own. */
    private suspend fun shareGroupAdmissions(bookmarks: RoomBookmarks) {
        val listed = bookmarks.state.value.rooms.associateBy { it.roomId }
        for (summary in savedRoomSummaries()) {
            val bookmarked = listed[summary.id] ?: continue
            if (bookmarked.admission != null) continue
            val saved = savedRooms.get(summary.id) ?: continue
            val mine = accountBookmark(saved, bookmarks.identity) ?: continue
            // The bookmark's own link, name and time stay as they are: only the secret is added.
            if (mine.admission != null) bookmarks.save(bookmarked.copy(admission = mine.admission))
        }
    }

    fun importAccountRooms() {
        AccountWriteHold.process.personActed()
        changeRoomBookmarks { bookmarks ->
            for (summary in savedRoomSummaries()) {
                val saved = savedRooms.get(summary.id) ?: continue
                accountBookmark(saved, bookmarks.identity)?.let { bookmarks.save(it) }
            }
        }
    }

    fun removeAccountRoom(roomId: String) { AccountWriteHold.process.personActed(); changeRoomBookmarks { contactInbox?.forgetRoom(roomId); it.remove(roomId) } }

    /** The account record is only a locator. Verify admission before saving or opening any room.
     *  A room made on a node and not yet saved on this phone opens as its
     *  link does: the account's ask goes to the room's keeper. */
    fun openAccountRoom(room: AccountRoom) {
        val node = runCatching { dev.forgesworn.kithmoot.protocol.NodeRooms.parseLink(room.link, epochSeconds()) }.getOrNull()?.takeIf { it.room == room.roomId }
        if (node == null) { openBookmarkedRoom(room); return }
        cancelNodeJoin()
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { savedRooms.get(room.roomId) }.getOrNull() }
            if (saved != null) openBookmarkedRoom(room)
            else offerNodeRoom(dev.forgesworn.kithmoot.node.NodeJoinView(node, room.link))
        }
    }

    private fun openBookmarkedRoom(room: AccountRoom) = enter(label = room.name?.takeIf { it.isNotBlank() } ?: "That conversation",
        opening = openingLine(room.name, "the conversation")) {
        val bookmarks = roomBookmarks ?: throw RoomRecoveryException("Sign in to open this conversation.")
        val actor = accountSigner ?: throw RoomRecoveryException("Sign in to open this conversation.")
        fun checkSelection() {
            check(roomBookmarks === bookmarks && accountSigner === actor && bookmarks.identity == actor.pubkey) { "The signed-in account changed." }
            check(bookmarks.state.value.rooms.any { it.roomId == room.roomId && it.link == room.link }) { "This conversation changed. Choose it again." }
        }
        checkSelection(); RoomBookmarks.validateLink(room.link, room.roomId, room.openedAt)
        val saved = savedRooms.get(room.roomId)?.let { existing ->
            val learned = existing.learnBookmarkLifetime(room, actor.pubkey)
            if (learned !== existing) savedRooms.update(room.roomId) { it.learnBookmarkLifetime(room, actor.pubkey) } else existing
        }
        if (saved != null) {
            check(saved.participant == actor.pubkey) { "This room is saved under another identity. Open it with that identity first." }
            val who = savedIdentity(saved); checkSelection()
            open(deriveRoom(saved.secret), saved.secret, savedRoomRelays(saved, room.link), who, saved.secondary, saved.joinUrl,
                saved.invitation, saved.host(epochSeconds()), saved.policy, saved)
        } else {
            val invitation = decodeInvitationUrl(room.link)
            val legacy = if (invitation == null) decodeJoinUrl(room.link) else null
            val relays = (invitation?.relays ?: legacy!!.relays).ifEmpty { parseRelays(_start.value.relays).ifEmpty { DEFAULT_RELAYS } }
            check(!anonymousFor(relays)) { "Anonymous rooms stay on their original device." }
            // A group joined on another device lets this one in by the secret
            // its bookmark carries; the signed invitation may be long gone.
            val synced = invitation?.let { syncedGroupFor(it.invitation) }?.takeIf { it.room.roomId == room.roomId }
            var foundFurther = emptyList<String>()
            val admission = invitation?.let { synced?.admission ?: requestAdmission(it, relays) { found -> foundFurther = found } ?: throw RoomRecoveryException("Access could not be restored. Keep another member online and try again.") }
            val secret = admission?.secret ?: legacy!!.secret
            val derived = deriveRoom(secret)
            try { check(derived.roomId == room.roomId) { "This invitation admitted a different room." }; checkSelection() }
            catch (e: Exception) { secret.fill(0); throw e }
            val at = epochSeconds()
            val who = PrimaryIdentity.createWith(actor, derived.roomId, at + CREDENTIAL_TTL_SECONDS, at)
            checkSelection()
            val localUrl = selectedWebApp.joinBase + "#" + room.link.substringAfter('#')
            open(derived, secret, relays + foundFurther, who, false, localUrl, invitation, admission?.delegate,
                invitation?.policy ?: legacy?.policy, localName = room.label, ends = admission?.endsAt, expectedEpoch = admission?.epoch,
                destruct = admission?.destruct == true, startsAt = room.startsAt)
        }
    }

    private suspend fun stopSharedProjects() {
        projectsScope?.coroutineContext?.get(Job)?.cancelAndJoin()
        projectsLifecycle?.join()
        sharedProjects?.close()
        sharedProjects = null; projectsScope = null; projectsLifecycle = null
        reportRelayHealth("projects", emptyMap())
    }

    private fun startSharedProjects(account: AccountSession) {
        if (!networkPolicy.allowsNostr) return
        val networkToken = networkPolicy.token()
        suspend fun beforeAccountNetwork() {
            AccountWriteHold.process.awaitReleased()
            networkPolicy.requireCurrent(networkToken)
        }
        if (!account.signer.canEncrypt) {
            _start.update { it.copy(projects = ProjectAccountSnapshot(error = "Your signer needs private-data support to sync projects.")) }; return
        }
        val relays = try { parseRelays(_start.value.relays).ifEmpty { DEFAULT_RELAYS } }
        catch (_: Exception) { _start.update { it.copy(projects = ProjectAccountSnapshot(error = "Check your relay settings, then sync projects again.")) }; return }
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]) + Dispatchers.IO)
        projectsScope = scope
        val pool = RelayPool(relays, ordinaryRelaySockets(), scope, readRelays = selectedReadRelays(relays), writeRelays = selectedWriteRelays(relays))
        val directory = SharedProjects(account.signer, pool, ProjectVault(getApplication(), account.signer.pubkey), scope,
            beforePublish = ::beforeAccountNetwork)
        sharedProjects = directory
        _start.update { it.copy(projects = ProjectAccountSnapshot(syncing = true), projectError = null) }
        projectsLifecycle = scope.launch {
            pool.start()
            val healthObserver = launch { pool.health.collect { value -> if (sharedProjects === directory) reportRelayHealth("projects", value) } }
            val observer = launch { directory.state.collect { value ->
                if (sharedProjects === directory) _start.update { it.copy(projects = value) }
            } }
            try { directory.open(); kotlinx.coroutines.awaitCancellation() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (sharedProjects === directory) _start.update { it.copy(projects = directory.state.value) } }
            finally { withContext(NonCancellable) { directory.close(); pool.stop(); observer.cancel(); healthObserver.cancel() } }
        }
    }


    fun refreshSharedProjects() {
        if (!nostrActionAllowed()) return
        val networkToken = networkPolicy.token()
        AccountWriteHold.process.personActed()
        viewModelScope.launch(Dispatchers.IO) { accountGate.withLock {
            if (!networkPolicy.current(networkToken)) return@withLock
            val account = accountSession ?: return@withLock
            stopSharedProjects(); startSharedProjects(account)
        } }
    }

    private suspend fun projectChange(action: suspend (SharedProjects) -> Unit): Boolean {
        if (!nostrActionAllowed()) return false
        val directory = sharedProjects ?: return false
        val scope = projectsScope ?: return false
        if (!projectEditing.compareAndSet(false, true)) return false
        AccountWriteHold.process.personActed()
        _start.update { it.copy(projectsBusy = true, projectError = null) }
        return try {
            withContext(scope.coroutineContext) { action(directory) }; true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (sharedProjects === directory) _start.update { it.copy(projectError = e.message ?: "The project change could not be saved.") }
            false
        } finally { projectEditing.set(false); _start.update { it.copy(projectsBusy = false) } }
    }

    fun retryProjectSends() { viewModelScope.launch { projectChange { it.retry() } } }
    fun followSharedProject(project: SharedProject, joined: Boolean) { viewModelScope.launch {
        projectChange { it.follow(project.reference, joined, project.heads, java.util.UUID.randomUUID().toString()) }
    } }
    suspend fun saveSharedProject(project: SharedProject?, definition: JsonObject): Boolean = projectChange {
        val request = java.util.UUID.randomUUID().toString()
        if (project == null) it.create(definition, request) else it.update(project.reference, project.heads, definition, request)
    }

    /** A local crop preview grants only the captured owner's current project-logo edit. */
    fun openProjectLogoEditor(project: SharedProject): dev.forgesworn.kithmoot.ui.room.RoomLogoEditScope? {
        val directory = sharedProjects ?: return null
        val account = accountSession ?: return null
        val heads = project.heads.toList()
        val logoHeads = ProjectLogoEditHeads(project.logoHeads)
        fun current(): Boolean {
            val snapshot = directory.state.value
            val selected = snapshot.projects.find { it.reference == project.reference }
            return sharedProjects === directory && accountSession === account && directory.identity == project.reference.owner &&
                snapshot.ready && selected != null && !selected.archived && !selected.withdrawn && !selected.conflicted &&
                selected.heads == heads && logoHeads.matches(selected.logoHeads)
        }
        if (!current()) {
            _start.update { it.copy(projectError = "This project changed. Review it before opening its logo editor.") }
            return null
        }
        return dev.forgesworn.kithmoot.ui.room.RoomLogoEditScope(project.name ?: "Project", project.logo, ::current,
            canRemove = project.logoHeads.isNotEmpty()) { image, editorAllowed ->
            val saved = projectChange { selected ->
                check(selected === directory && current() && editorAllowed()) { "This project changed. Open the logo editor again." }
                val head = selected.updateLogo(project.reference, heads, logoHeads.reviewed(), image,
                    java.util.UUID.randomUUID().toString(), onAccepted = logoHeads::accepted) { current() && editorAllowed() }
                // Our own accepted head is now current; let the preview close normally.
                logoHeads.completed(head)
            }
            check(saved) { _start.value.projectError ?: "The project logo could not be saved. Try again." }
        }
    }

    suspend fun availableProjectRooms(): List<ProjectRoomChoice> = withContext(Dispatchers.IO) {
        val actor = accountSigner?.pubkey ?: return@withContext emptyList()
        savedRoomSummaries().mapNotNull { summary -> savedRooms.get(summary.id)?.takeIf {
            it.participant == actor && it.invitation?.invitation?.persistent == true && !it.retired && !it.movedOn
        }?.let { ProjectRoomChoice(it.id, dev.forgesworn.kithmoot.protocol.DisplayName.sanitise(it.name) ?: "Room", it.joinUrl) } }
    }

    fun openSharedProjectRoom(project: SharedProject, room: ProjectRoomChoice) = enter {
        fun readingDirectory() = sharedProjects ?: borrowedAccountOwner?.takeIf {
            it._start.value.account?.pubkey == _start.value.account?.pubkey && it.accountSession === accountSession
        }?.sharedProjects
        val directory = readingDirectory() ?: throw RoomRecoveryException("Sign in to open this project.")
        val actor = accountSigner ?: throw RoomRecoveryException("Sign in to open this project.")
        fun checkSelection() {
            if (readingDirectory() !== directory || accountSigner !== actor) throw RoomRecoveryException("The signed-in account changed.")
            selectedProjectRoom(directory.state.value, project.reference, room.room, project.authority)
        }
        checkSelection()
        val selected = selectedProjectRoom(directory.state.value, project.reference, room.room, project.authority)
        val saved = savedRooms.get(room.room)
        if (saved != null) {
            if (saved.participant != actor.pubkey) throw RoomRecoveryException("This room is saved under another identity. Open it there, or forget it before joining with this account.")
            val who = savedIdentity(saved)
            val derived = deriveRoom(saved.secret)
            checkProjectRoomAdmission(room.room, derived.roomId); checkSelection()
            open(derived, saved.secret, savedRoomRelays(saved, selected.link), who, saved.secondary, saved.joinUrl, saved.invitation, saved.host(epochSeconds()), saved.policy, saved,
                projectContext = project.reference)
        } else {
            val invitation = decodeInvitationUrl(selected.link) ?: throw RoomRecoveryException("This project needs a persistent room invitation.")
            if (!invitation.invitation.persistent || decodeInvitationPairingLink(selected.link) != null) throw RoomRecoveryException("This is not a project room invitation.")
            val relays = invitation.relays.ifEmpty { parseRelays(_start.value.relays).ifEmpty { DEFAULT_RELAYS } }
            var foundFurther = emptyList<String>()
            val admission = requestAdmission(invitation, relays) { foundFurther = it } ?: throw RoomRecoveryException(INVITATION_NOT_FOUND)
            val derived = deriveRoom(admission.secret)
            try { checkProjectRoomAdmission(room.room, derived.roomId); checkSelection() }
            catch (e: Exception) { admission.secret.fill(0); throw e }
            val at = epochSeconds()
            val who = try {
                PrimaryIdentity.createWith(actor, derived.roomId, at + CREDENTIAL_TTL_SECONDS, at).also { checkSelection() }
            } catch (e: Exception) { admission.secret.fill(0); throw e }
            open(derived, admission.secret, relays + foundFurther, who, false, encodeInvitationUrl(selectedWebApp.joinBase, invitation.invitation, relays, invitation.policy),
                invitation, admission.delegate, invitation.policy, localName = selected.name, ends = admission.endsAt, expectedEpoch = admission.epoch,
                destruct = admission.destruct, projectContext = project.reference)
        }
    }

    /** Own account metadata is independent of directory lookups for other
     * people. Private account networking still cancels this entire read. */
    private var accountProfileLookup: Job? = null
    private fun lookUpAccountProfile(pubkey: String) {
        val scope = accountScope ?: return
        if (!networkPolicy.allowsNostr) return
        accountProfileLookup?.cancel()
        accountProfileLookup = scope.launch {
            val token = networkPolicy.token()
            networkPolicy.guardJob(token, currentCoroutineContext()[Job]!!)
            val profileRelays = accountProfileLookupRelays(accountRelayChoices().filter { it.read }.map { it.url }, enabled = true)
            val pool = RelayPool(profileRelays, ordinaryRelaySockets(), scope, writeRelays = emptySet())
            pool.start()
            try {
                collectPublicProfiles(listOf(pubkey),
                    current = { networkPolicy.current(token) && _start.value.account?.pubkey == pubkey },
                    subscribe = { authors -> pool.subscribe(listOf(Filter(kinds = listOf(0), authors = authors, limit = authors.size))) },
                    now = ::epochSeconds,
                ) { _, profile ->
                    _start.update { state ->
                        if (!networkPolicy.current(token)) return@update state
                        val account = state.account?.takeIf { it.pubkey == pubkey } ?: return@update state
                        val old = account.profile
                        if (old != null && (old.createdAt > profile.createdAt || old.createdAt == profile.createdAt && old.eventId <= profile.eventId)) state else state.copy(account = account.copy(name = profile.name ?: account.name, profile = profile))
                    }
                    _room.update { state -> if (networkPolicy.current(token)) state.withAccountProfile(pubkey, profile) else state }
                }
            } finally { pool.stop() }
        }
    }

    fun refreshSigners() {
        val found = runCatching { installedSigners(getApplication()) }.getOrDefault(emptyList())
        _start.update { state -> state.copy(signers = found, account = state.account?.let { account ->
            account.copy(signerLabel = account.signerLabel?.let { label -> found.firstOrNull { it.packageName == label }?.label ?: label }) }) }
    }

    private fun signIn(block: suspend () -> Pair<AccountSession, NostrAccount>) {
        AccountWriteHold.process.personActed()
        if (_start.value.signingIn) return
        _start.update { it.copy(signingIn = true, signInError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (session, account) = block()
                saveAndAdopt(session, account)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val message = when (e) {
                    is SignerException -> e.message
                    is RoomStorageException -> "The account could not be saved on this device."
                    else -> "Sign-in failed. Try again."
                }
                _start.update { it.copy(signingIn = false, signInError = message) }
            }
        }
    }

    /** A signer app on this phone: Amber, Cambium, or whatever answers `nostrsigner:`. */
    fun signInWithSignerApp(packageName: String) = signIn {
        val bridge = signerBridge ?: throw SignerException("The screen is not ready to open the signer.")
        val signer = Nip55Signer.connect(getApplication(), bridge, packageName)
        val account = NostrAccount(signer.pubkey, "nip55", signerPackage = signer.packageName, signedInAt = epochSeconds()).withProvisionTransportKey()
        AccountSession(account, signer) to account
    }

    fun addFromMySignet(label: String, leaveRoom: Boolean) = changePersona(leaveRoom) { _ ->
        val packageName = mySignetOnDevice(installedSigners(getApplication()))?.packageName
            ?: throw SignerException("Install My Signet on this phone to add a persona.")
        val bridge = signerBridge ?: throw SignerException("The screen is not ready to open My Signet.")
        val signer = Nip55Signer.connect(getApplication(), bridge, packageName, choosePersona = true)
        val active = accountSession?.account
        if (active?.pubkey == signer.pubkey && active.signerPackage == packageName) {
            throw SignerException("My Signet returned this persona. To add another, update My Signet and choose a different persona.")
        }
        val savedLabel = accounts.list().firstOrNull { it.pubkey == signer.pubkey }?.personaLabel
        val account = NostrAccount(signer.pubkey, "nip55", signerPackage = packageName,
            signedInAt = epochSeconds(), personaLabel = label.trim().take(48).takeIf(String::isNotBlank) ?: savedLabel)
        AccountSession(account, signer)
    }

    fun switchPersona(pubkey: String, leaveRoom: Boolean) = switchPersona(pubkey, leaveRoom, guestPreview = null)

    fun switchInvitationPersona(pubkey: String) {
        val preview = guestAdmission.value?.takeIf { it.persona != null && it.projectInvitation == null &&
            it.persona != pubkey && it.phase == GuestAdmissionPhase.PREVIEW } ?: return
        switchPersona(pubkey, leaveRoom = false, guestPreview = preview.id)
    }

    private fun switchPersona(pubkey: String, leaveRoom: Boolean, guestPreview: Long?) = changePersona(leaveRoom, guestPreview) { scope ->
        val account = accounts.list().firstOrNull { it.pubkey == pubkey }
            ?: throw SignerException("That persona is no longer saved on this phone.")
        if (account.method == "nip55" && installedSigners(getApplication()).none { it.packageName == account.signerPackage }) {
            throw SignerException("Open or reinstall ${accountView(account).signerLabel ?: "your signer"} to use this persona.")
        }
        openAccount(account, getApplication(), LateBridge { signerBridge }, scope)
    }

    /** Stage the new signer before changing the active account or its encrypted record. */
    private fun changePersona(leaveRoom: Boolean, guestPreview: Long? = null, open: suspend (CoroutineScope) -> AccountSession) {
        if (chatOnly || _start.value.signingIn || _start.value.busy) return
        val previous = accountSession
        val openRoom = session
        AccountWriteHold.process.personActed()
        _start.update { it.copy(signingIn = true, signInError = null) }
        val change = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val scope = createAccountScope()
            var candidate: AccountSession? = null
            var adopted = false
            try {
                val target = open(scope)
                candidate = target
                if (leaveRoom && openRoom != null && session === openRoom) {
                    withContext(Dispatchers.Main.immediate) { leave() }
                }
                if (!entering.awaitAcquire(ENTRY_GATE_WAIT_MS)) throw SignerException("The room is still closing. Try switching again.")
                try {
                    accountStoreGate.withLock {
                        if (guestPreview != null && !guestAdmissionGate.isReviewing(guestPreview)) return@withLock
                        if (!signOutStillTargets(previous, accountSession, _stage.value, session != null)) {
                            throw SignerException("The room or account changed. Choose the persona again.")
                        }
                        requireSameRetainedAccount(retainedLegacyAccount, target.account)
                        ensureActive()
                        withContext(NonCancellable) {
                            adopt(target, target.account, scope, guestPreview) { accounts.save(target.account) }
                            retainedLegacyAccount = null
                            adopted = true
                        }
                    }
                } finally { entering.release() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                val message = when (e) {
                    is SignerException -> e.message ?: "The signer could not open that persona."
                    is RoomStorageException -> "The persona could not be saved on this device."
                    else -> "Could not switch personas. Try again."
                }
                if (guestPreview != null) guestAdmissionGate.personaError(guestPreview, message) else note(message)
            } finally {
                if (!adopted) { candidate?.close(); scope.cancel() }
            }
        }
        personaChange = change
        change.invokeOnCompletion {
            if (personaChange === change) {
                personaChange = null
                _start.update { it.copy(signingIn = false) }
            }
        }
        change.start()
    }

    /**
     * Signet: this app mints a NIP-46 invitation, the browser takes it to
     * mysignet.app, the person approves there, and Signet pairs with us over
     * a relay. The sign-in completes on the relay; the browser coming back is
     * only the person returning.
     */
    fun signInWithSignet() {
        AccountWriteHold.process.personActed()
        if (_start.value.signingIn) return
        val webApp = runCatching { selectedWebApp }.getOrElse {
            _start.update { it.copy(signInError = "Choose a valid HTTPS site in Site settings.") }
            return
        }
        val scope = newAccountScope()
        val clientKey = Entropy.bytes(32)
        val secret = Entropy.bytes(16).toHex()
        val relays = SignetSignIn.RELAYS
        val pool = RelayPool(relays, OkHttpRelaySockets(), scope)
        pool.start()
        _start.update { it.copy(signingIn = true, signInError = null) }
        signetPairing = scope.launch {
            try {
                val waiting = async { Nip46Client.awaitNostrConnect(clientKey, relays, secret, pool) }
                _browser.emit(SignetSignIn.url(SignetSignIn.nostrConnectUri(Schnorr.publicKeyHex(clientKey), relays, secret, webApp = webApp), webApp))
                val pointer = waiting.await()
                val client = Nip46Client(pointer, clientKey, pool, scope)
                val pubkey = client.getPublicKey()
                val account = NostrAccount(pubkey, "bunker", bunkerUri = pointer.toUri(), clientSecretKey = clientKey, signedInAt = epochSeconds())
                saveAndAdopt(AccountSession(account, BunkerSigner(pubkey, client, onClose = pool::stop)), account)
            } catch (e: CancellationException) { pool.stop(); throw e }
            catch (e: Exception) {
                pool.stop()
                _start.update { it.copy(signingIn = false, signInError = when (e) {
                    is SignerException -> e.message
                    is RoomStorageException -> "The account could not be saved on this device."
                    else -> "Sign-in with Signet failed. Try again."
                }) }
            } finally { signetPairing = null }
        }
    }

    /** The browser came back from Signet. Approval is finished on the relay; a refusal ends the wait. */
    fun completeSignetSignIn(link: String) {
        when (SignetSignIn.parse(link) ?: return) {
            SignetSignIn.Outcome.APPROVED -> if (signetPairing != null) note("Signet approved. Finishing the pairing…")
            SignetSignIn.Outcome.DENIED -> {
                signetPairing?.cancel()
                _start.update { it.copy(signingIn = false, signInError = "Signet declined the sign-in.") }
            }
        }
    }

    /** Somebody gave up on a sign-in the browser or the signer never finished. */
    fun cancelSignIn() {
        personaChange?.let { it.cancel(); return }
        signetPairing?.cancel()
        signetPairing = null
        _start.update { it.copy(signingIn = false) }
    }

    /** A pasted `bunker://` link: any NIP-46 signer, a Heartwood included. */
    fun signInWithBunker(text: String) {
        AccountWriteHold.process.personActed()
        val uri = text.trim()
        if (BunkerPointer.parse(uri) == null) {
            _start.update { it.copy(signInError = "That is not a bunker link. It starts with bunker:// and names at least one relay.") }
            return
        }
        connectBunker(uri, expected = null, displayName = null)
    }

    private fun connectBunker(uri: String, expected: String?, displayName: String?) = signIn {
        val pointer = BunkerPointer.parse(uri) ?: throw SignerException("That is not a bunker link.")
        val scope = newAccountScope()
        val clientKey = Entropy.bytes(32)
        val pool = RelayPool(pointer.relays, OkHttpRelaySockets(), scope)
        pool.start()
        val client = Nip46Client(pointer, clientKey, pool, scope)
        try {
            client.connect()
            val pubkey = client.getPublicKey()
            if (expected != null && pubkey != expected) throw SignerException("The signer holds ${shortNpub(pubkey)}, not the account Signet named.")
            val account = NostrAccount(pubkey, "bunker", bunkerUri = uri, clientSecretKey = clientKey, displayName = displayName, signedInAt = epochSeconds())
            AccountSession(account, BunkerSigner(pubkey, client, onClose = pool::stop)) to account
        } catch (e: Exception) {
            client.close(); pool.stop()
            throw e
        }
    }

    /** Synthetic local accounts exist only for installed debug-test fixtures. */
    internal fun installLocalTestAccount(key: ByteArray, emulateExternalSigner: Boolean = false) {
        check(getApplication<Application>().applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            "Local test accounts are unavailable in release builds"
        }
        require(key.size == 32) { "A test key is 32 bytes" }
        signIn {
            val local = LocalSigner(key)
            val signer: ParticipantSigner = if (emulateExternalSigner) object : ParticipantSigner by local {} else local
            val account = NostrAccount(signer.pubkey, "local", secretKey = key, signedInAt = epochSeconds())
            AccountSession(account, signer) to account
        }
    }

    fun signOutFromAccountMenu() {
        if (_stage.value == Stage.START) { signOut(); return }
        viewModelScope.launch {
            leave()
            stage.first { it == Stage.START }
            start.first { !it.busy }
            signOut()
        }
    }

    fun signOut() {
        if (_stage.value != Stage.START) { note("Leave the room before signing out."); return }
        val requestedSession = accountSession
        viewModelScope.launch(Dispatchers.IO) {
            val acquired = entering.awaitAcquire(ENTRY_GATE_WAIT_MS)
            if (!acquired) {
                _start.update { it.copy(error = "The room is still closing. Try signing out again shortly.") }
                return@launch
            }
            try {
                var signedOut = false
                accountStoreGate.withLock {
                    if (!signOutStillTargets(requestedSession, accountSession, _stage.value, session != null)) {
                        _start.update { it.copy(error = "The room or account changed. Sign out again from the current account.") }
                        return@withLock
                    }
                    val signedOutAccount = accountSession?.account?.pubkey
                    // First, before anything is released: queued VMLS work for this
                    // account must find the session already over (§6.2).
                    endVaultSession()
                    // Finish every pending write and clear its journal before
                    // releasing the account identity that owns it.
                    signedOutAccount?.let { account ->
                        try {
                            savedRoomSummaries().filter { it.account == account }.forEach { room ->
                                savedRooms.get(room.id)?.let { saved ->
                                    historyFor(saved).forget()
                                    dev.forgesworn.kithmoot.storage.PendingChatVault(getApplication(), saved.id,
                                        saved.participant, saved.devicePubkey).outbox.clear()
                                }
                            }
                        } catch (_: RoomStorageException) { /* Unreadable rooms: nothing to clear. */ }
                    }
                    accountGate.withLock {
                        networkServices.stop()
                        networkPolicy.invalidate()
                        networkPolicy.joinInvalidated()
                        accountSession?.close()
                        synchronized(relayHealthGate) { relayHealthSources.clear(); _start.update { it.copy(relayHealth = emptyMap()) } }
                        accountSession = null
                        accountScope?.cancel()
                        accountScope = null
                    }
                    try { accounts.clear() } catch (_: RoomStorageException) { /* Nothing was saved. */ }
                    signedOutAccount?.let { account ->
                        try { PeopleProfileCache.onDevice(getApplication(), account).clear() } catch (_: Exception) { /* Best-effort local cache cleanup. */ }
                        try { rendezvous.clear(account) } catch (_: RoomStorageException) { /* Best-effort local cleanup. */ }
                        try { nip77Events.clear(account) } catch (_: RoomStorageException) { /* Best-effort local cleanup. */ }
                        try { nip77Offers.clear(account) } catch (_: RoomStorageException) { /* Best-effort local cleanup. */ }
                    }
                    retainedLegacyAccount = null
                    signedOut = true
                }
                if (signedOut) _start.update { it.copy(account = null, rendezvous = null, retainedAccount = null, savedSignerUnavailable = false,
                    signInError = null, signingIn = false, projects = ProjectAccountSnapshot(), projectError = null,
                    personas = runCatching { accounts.list().map(::accountView) }.getOrDefault(emptyList())) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _start.update { it.copy(error = error.message ?: "Sign out could not finish. Your saved data was kept.") }
            } finally {
                entering.release()
            }
        }
    }

    /**
     * Start one explicit person-device ceremony. The index is deliberately
     * supplied by the owner: this phone cannot infer the person's active root
     * index from its own local vault. Heartwood still requires an exact
     * physical approval for the request it sees over the relay.
     */
    fun provisionRendezvous(index: Long) {
        if (_stage.value != Stage.START || _start.value.signingIn || _start.value.busy || _start.value.rendezvous?.busy == true) return
        if (index !in 0..0xffffffffL) {
            _start.update { it.copy(rendezvous = it.rendezvous?.copy(message = "Choose a rendezvous index from 0 to 4294967295.")) }
            return
        }
        val session = accountSession ?: run {
            _start.update { it.copy(rendezvous = it.rendezvous?.copy(message = "Sign in to the Heartwood bunker first.")) }
            return
        }
        val account = session.account
        val signer = session.signer as? RendezvousProvisionSigner ?: run {
            _start.update { it.copy(rendezvous = it.rendezvous?.copy(message = "Rendezvous setup needs Heartwood directly or through the selected Cambium signer.")) }
            return
        }
        val clientKey = account.clientSecretKey ?: run {
            _start.update { it.copy(rendezvous = it.rendezvous?.copy(message = "This connection has no protected provision target. Reopen the app before provisioning.")) }
            return
        }
        val device = runCatching { Schnorr.publicKeyHex(clientKey) }.getOrElse {
            _start.update { it.copy(rendezvous = it.rendezvous?.copy(message = "This bunker device key is invalid.")) }
            return
        }
        val nonce = Entropy.bytes(16)
        // Leave 120 seconds for ordinary clock skew and the owner's physical
        // approval, while staying below Heartwood's hard ten-minute ceiling.
        val requestedAt = epochSeconds()
        val expiresAt = requestedAt + RENDEZVOUS_PROVISION_MAX_SECONDS - 120
        _start.update { it.copy(rendezvous = (it.rendezvous ?: RendezvousView()).copy(busy = true, message = "Approve this exact device and index on Heartwood now…")) }
        viewModelScope.launch(Dispatchers.IO) {
            val targetSecret = clientKey.copyOf()
            val requester = kotlinx.coroutines.currentCoroutineContext()
            try {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val response = signer.provisionRendezvous(device, index, nonce, expiresAt) { requester[Job]?.isActive == true && accountSession === session && _stage.value == Stage.START }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val result = accountGate.withLock {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (accountSession !== session || _stage.value != Stage.START || epochSeconds() < requestedAt || epochSeconds() >= expiresAt) throw SignerException("The signed-in account changed before the rendezvous child arrived.")
                    rendezvous.accept(response, RendezvousProvisionExpect(account.pubkey, device, nonce, epochSeconds(), index, expiresAt), targetSecret)
                }
                // Keystore/storage work is synchronous and can outlive a cancellation or navigation.
                requester.ensureActive()
                val completedAt = epochSeconds()
                if (accountSession !== session || _stage.value != Stage.START || completedAt < requestedAt || completedAt >= expiresAt) {
                    if (accountSession === session) _start.update { it.copy(rendezvous = RendezvousView(message =
                        if (result is RendezvousVaultResult.Accepted) "The protected write completed after this ceremony became stale. Reopen the app to read its protected status."
                        else "The rendezvous ceremony is no longer current. Nothing was released.")) }
                    return@launch
                }
                when (result) {
                    is RendezvousVaultResult.Accepted -> if (accountSession === session) _start.update {
                        it.copy(rendezvous = RendezvousView(activeIndex = result.receipt.index, message = "Rendezvous child for index ${result.receipt.index} is protected on this phone."))
                    }
                    is RendezvousVaultResult.Refused -> if (accountSession === session) _start.update {
                        it.copy(rendezvous = (it.rendezvous ?: RendezvousView()).copy(busy = false, message = "Heartwood's response was refused: ${result.reason}. Nothing was stored."))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (accountSession === session) _start.update {
                    it.copy(rendezvous = (it.rendezvous ?: RendezvousView()).copy(busy = false, message = when (error) {
                        is SignerException -> error.message ?: "Heartwood refused the rendezvous request."
                        else -> "Rendezvous setup did not complete. Nothing was stored."
                    }))
                }
            } finally {
                targetSecret.fill(0)
                nonce.fill(0)
            }
        }
    }

    fun dismissSignInError() { _start.update { it.copy(signInError = null) } }

    /** The GL context the renderers share. Null until the media stack is up. */
    val eglBase: EglBase? get() = engine?.eglBase

    // --- self-destruct -------------------------------------------------------
    //
    // A room whose group invitation or closing rekey says `destruct` (fold-kit
    // 0.9.0) is tidied away on this device when it ends, without asking: by its
    // time while open, at the next start when this phone was off, or when its
    // closing rekey arrives. The design's order: leave; ask the room's relays
    // to delete what this device's key signed (NIP-09), which needs that key,
    // so the saved room stays until then; tombstone the account's bookmark;
    // wipe everything this phone keeps for the room ([RoomWipeStep]); leave a
    // tombstone row that names no room. What it cannot do, it says nothing
    // about: copies others kept, and relays that ignore deletion.

    private val destructor: dev.forgesworn.kithmoot.service.RoomSelfDestructor = (application as KithMootApplication).selfDestructor
    private val _destructEffect = MutableStateFlow(0L)
    val destructEffect: StateFlow<Long> = _destructEffect

    private val destructTombstones get() = destructor.tombstones

    /** Out of [roomId] on this screen, and off its call, saying it self-destructed. */
    private suspend fun leaveForDestruct(roomId: String) {
        try { recordingApplication.forgetRecordingsForRoom(roomId) }
        catch (failure: Exception) {
            // Metadata/storage failure still revokes in-memory retention and
            // must not leave the destroyed room's capture running locally.
            if (_room.value.roomId == roomId) stopNativeRecording()
            throw failure
        }
        gate.withLock {
            if (savedRoom?.id != roomId) return@withLock
            val live = session
            _videos.value = emptyMap()
            _audioActivity.value = dev.forgesworn.kithmoot.media.CallAudioActivity()
            try { live?.leave() } catch (e: CancellationException) { throw e } catch (_: Exception) { } finally { closeSession() }
        }
        closingKeeper?.join()
        if (_room.value.roomId == roomId) {
            _room.value = RoomState(background = backgrounds.load())
            _stage.value = Stage.START
            _start.update { it.copy(notice = dev.forgesworn.kithmoot.session.SELF_DESTRUCTED_MESSAGE, error = null) }
        }
    }

    /**
     * Tidy [roomId] away on this device, if it self-destructs and its end has
     * come ([force]: another of the person's devices already tidied it away).
     * Leaving happens in any instance showing the room; the rest only in the
     * call's instance, which owns the account. The tidy-up itself is
     * [dev.forgesworn.kithmoot.service.RoomSelfDestructor], shared with the
     * background service.
     */
    private suspend fun selfDestruct(roomId: String, force: Boolean = false) {
        val saved = runCatching { savedRooms.get(roomId) }.getOrNull() ?: return
        if (!saved.destruct || !(force || destructor.due(saved))) return
        if (!destructor.claim(roomId)) return
        roomLogos.forget(roomId)
        val wasOnScreen = _room.value.roomId == roomId
        try {
            withContext(NonCancellable) {
                // Leaving closes the node access task that can be running this callback.
                // Once claimed, finish the durable wipe even when that caller is cancelled.
                leaveForDestruct(roomId)
                if (chatOnly) return@withContext
                val outcome = destructor.run(roomId, force = force, claimed = true, inboxQueue = backgroundInboxWrites) { room, delete ->
                    // The room's own relays are read and written whatever this phone's relay choices say.
                    withGroupRelays(dev.forgesworn.kithmoot.service.RoomSelfDestructor.destructRelays(room), room.anonymous, room.sharedRelays.toSet()) { delete(it) }
                }
                if (outcome is dev.forgesworn.kithmoot.service.RoomSelfDestructor.Outcome.Done) {
                    if (wasOnScreen && outcome.left.isEmpty()) _destructEffect.update { it + 1 }
                    sendOwedBookmarkTombstones()
                }
                val rooms = runCatching { savedRoomSummaries() }.getOrNull()
                _start.update { state -> state.copy(savedRooms = rooms ?: state.savedRooms, destructTombstones = destructTombstones.list(epochSeconds())) }
            }
        } finally {
            destructor.release(roomId)
        }
    }

    /**
     * The person's other devices learn a room is gone from the account's
     * bookmark tombstone, even if they missed its end. Sent for every room
     * tidied away here or by the background service, once the account's
     * bookmarks are loaded; a room the account never listed owes nothing.
     */
    private fun sendOwedBookmarkTombstones() {
        val bookmarks = roomBookmarks ?: return
        val snapshot = bookmarks.state.value
        if (!snapshot.ready) return
        for (roomId in destructor.owedBookmarks(bookmarks.identity)) {
            if (snapshot.rooms.any { it.roomId == roomId }) changeRoomBookmarks {
                it.remove(roomId)
                destructor.bookmarkTombstoned(bookmarks.identity, roomId)
            } else destructor.bookmarkTombstoned(bookmarks.identity, roomId)
        }
    }

    /**
     * The account's bookmarks say a room was removed. A self-destructing room
     * this phone still holds goes too: another of the person's devices tidied
     * it away, perhaps at an end this phone missed. Any other room is left
     * exactly as it was ([wipesOnBookmarkTombstone]).
     */
    private suspend fun bookmarkTombstoned(roomId: String) {
        contactInbox?.forgetRoom(roomId)
        val saved = runCatching { savedRooms.get(roomId) }.getOrNull()
        if (!wipesOnBookmarkTombstone(saved)) return
        selfDestruct(roomId, force = true)
    }

    /**
     * The room on screen was closed by its authority. When it self-destructs,
     * by its invitation or by the closing rekey, it goes. A device that missed
     * the rekey (told by the authority's refusal, which carries no flag) reads
     * the closing rekey from the room's relays with the key of the epoch it
     * left; found only when it was one epoch behind at most and while relays
     * keep it. Not found: the room just ends, as it always did.
     */
    private suspend fun roomClosed(roomId: String) {
        val saved = runCatching { savedRooms.get(roomId) }.getOrNull() ?: return
        if (!saved.destruct) {
            if (saved.invitation?.invitation?.persistent != true || !closingRekeyDestructs(saved)) return
            runCatching { savedRooms.update(roomId) { it.withDestruct() } }
        }
        selfDestruct(roomId)
    }

    private suspend fun closingRekeyDestructs(saved: SavedRoom): Boolean {
        val authority = saved.authority ?: return false
        val stored = runCatching { roomEpochs.get(saved.id) }.getOrNull() ?: return false
        val previous = deriveEpoch(RoomEpoch(stored.currentEpoch, stored.currentSecret))
        val filter = Filter(kinds = listOf(KIND_ROOM_REKEY), authors = listOf(authority), tags = mapOf("#d" to listOf(saved.id)), limit = 50)
        val events = try {
            withGroupRelays(dev.forgesworn.kithmoot.service.RoomSelfDestructor.destructRelays(saved), saved.anonymous, saved.sharedRelays.toSet()) { it.queryAvailable(listOf(filter), 8_000) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        return events.any { readRekeyEvidence(it, saved.id, authority, previous.epoch, previous.key)?.destruct == true }
    }

    private val destructSweep = Mutex()

    /** Tidy away every self-destructing room whose end has come. One sweep at a time. */
    private suspend fun runDueDestructs() {
        if (!destructSweep.tryLock()) return
        try {
            val now = epochSeconds()
            val due = runCatching { savedRoomSummaries() }.getOrDefault(emptyList()).filter { it.destruct && !destructor.waiting(it.id, now) }
            for (summary in due) selfDestruct(summary.id)
            sendOwedBookmarkTombstones()
        } finally { destructSweep.unlock() }
    }

    /** The heads-up at red, once per room whoever sends it; not for the room on screen, which has its pill. */
    private fun sendDestructHeadsUps(now: Long) {
        destructor.sendHeadsUps(now) { notifications.foreground && _room.value.roomId == it }
    }

    /** Remove one self-destructed room's row. */
    fun dismissTombstone(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            destructTombstones.dismiss(id)
            _start.update { it.copy(destructTombstones = destructTombstones.list(epochSeconds())) }
        }
    }

    // --- start screen --------------------------------------------------------

    private suspend fun reconcileOpenRoomLifetime() = gate.withLock {
        val current = savedRoom ?: return@withLock
        val stored = savedRooms.get(current.id) ?: return@withLock
        if (stored.participant != current.participant || stored.devicePubkey != current.devicePubkey) return@withLock
        val learned = current.withRoomLifetime(stored.ends, stored.destruct, stored.startsAt)
        savedRoom = learned
        _room.update { state ->
            if (state.roomId != learned.id) state
            else state.copy(endsAt = learned.ends, destruct = learned.destruct, startsAt = learned.startsAt)
        }
        val live = session
        val scope = sessionScope
        if (live != null && scope != null && learned.ends != current.ends) learned.ends?.let { end ->
            live.learnRoomEnd(end)
            endConferenceAt(live, scope, end, learned.id)
        }
    }

    fun onRoomNameChanged(value: String) {
        _start.update { it.copy(roomName = value.take(80)) }
    }

    private fun savedRoomSummaries() = roomLogos.decorate(savedRooms.list(), epochSeconds())

    fun refreshSavedRooms() {
        val observation = savedRoomObservation.begin { _start.update { it.copy(loadingRooms = true) } }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                recoverLinkActivation()
                recoverStandaloneWokActivation()
                accountSession?.let { session ->
                    // Leaving a Tor-only room must not publish the account's revocations at that moment.
                    if (!AccountWriteHold.process.isHeld) recoverCircleGrantCleanup(session.account.pubkey, session.signer)
                    else viewModelScope.launch(Dispatchers.IO) {
                        AccountWriteHold.process.awaitReleased()
                        if (accountSession === session) recoverCircleGrantCleanup(session.account.pubkey, session.signer)
                    }
                }
                val rooms = savedRoomSummaries()
                val pendingNative = NativeRoomCreation.open(getApplication(), savedRooms).use { it.pending() }
                sweepForgottenRooms()
                val linked = activeLinkRooms()
                val grantOwners = activeGrantOwnerRooms()
                savedRoomObservation.commit(observation) {
                    _start.update { it.copy(savedRooms = rooms, unfinishedNativeRoom = pendingNative, linkConnectedRooms = linked, linkGrantOwnerRooms = grantOwners, standaloneWokConnectedRooms = standaloneWokRooms(), loadingRooms = false, storageError = false, error = null) }
                }
            } catch (_: RoomStorageException) { savedRoomObservation.commit(observation) { storageFailed() } }
            catch (error: Exception) { savedRoomObservation.commit(observation) {
                _start.update { it.copy(loadingRooms = false, error = error.message ?: "Room creation recovery could not be inspected.") }
            } }
        }
    }

    /**
     * Erase the epoch keys and member lists of rooms no longer saved: rooms forgotten before
     * forgetting erased them, and any whose erasure failed. Never on a saved-room list that
     * could not be read, which would sweep every room.
     */
    private fun sweepForgottenRooms() {
        val saved = { savedRooms.roomIds() + listOfNotNull(freshNearbyRoomId) }
        runCatching { roomEpochs.retainOnly(saved) }
        runCatching { roomMembers.retainOnly(saved) }
    }

    /** Finish a committed relay change after process death and discard every incomplete or orphaned route. */
    private fun recoverLinkActivation() {
        linkConsents.all().forEach { consent ->
            when (consent.state) {
                LinkConsentState.ACTIVE -> Unit
                LinkConsentState.ACTIVATING -> if (savedRooms.get(consent.roomId)?.relays == listOf(consent.canonicalUrl)) {
                    linkConsents.put(consent.copy(state = LinkConsentState.ACTIVE))
                } else if (consent.grants.isEmpty()) discardLinkConsent(consent)
                LinkConsentState.REVOKING -> Unit
                LinkConsentState.WITHDRAWING -> Unit
                LinkConsentState.RETIRED -> Unit
                LinkConsentState.PENDING -> if (consent.grants.isEmpty()) discardLinkConsent(consent)
            }
        }
        // The routes are read first: one paired after this read is never swept, whoever names it.
        val routes = linkEngine.routeIds()
        val consentedRoutes = linkConsents.all().mapTo(mutableSetOf()) { it.routeId }
        // VMLS boxes keep their own routes (P3-03b-3 decision 16).
        consentedRoutes += getApplication<KithMootApplication>().vmlsRouteIds()
        routes.filterNot(consentedRoutes::contains).forEach(linkEngine::remove)
    }

    private fun discardLinkConsent(consent: LinkConsent) {
        linkConsents.remove(consent.accountPubkey, consent.roomId, consent.bothyNodeId)
        linkEngine.remove(consent.routeId)
    }

    private fun recoverStandaloneWokActivation() {
        standaloneWokConsents.all().forEach { consent ->
            when (consent.state) {
                StandaloneWokState.INSTALLING -> if (savedRooms.get(consent.roomId)?.relays == listOf(consent.canonicalUrl)) {
                    standaloneWokConsents.put(consent.copy(state = StandaloneWokState.ACTIVE))
                } else if (consent.grants.isEmpty()) standaloneWokConsents.remove(consent.accountPubkey, consent.roomId)
                StandaloneWokState.ACTIVE -> Unit
                StandaloneWokState.WITHDRAWING -> Unit
            }
        }
    }

    private fun standaloneWokRooms(): Set<String> = standaloneWokConsents.all().mapTo(mutableSetOf()) { it.roomId }

    private fun activeLinkRooms(): Set<String> = linkConsents.all()
        .filter { it.state in setOf(LinkConsentState.ACTIVE, LinkConsentState.REVOKING, LinkConsentState.WITHDRAWING, LinkConsentState.RETIRED) }
        .mapTo(mutableSetOf()) { it.roomId }

    private fun activeGrantOwnerRooms(): Set<String> = linkConsents.all()
        .filter { consent -> consent.grants.any { it.active.tagValue("p") != consent.accountPubkey } && !consent.grantsRevoked && consent.state in setOf(LinkConsentState.ACTIVE, LinkConsentState.REVOKING) }
        .mapTo(mutableSetOf()) { it.roomId }

    private fun unexpiredRevocations(consent: LinkConsent): List<NostrEvent> = consent.grants
        .map { it.revoked }
        .filter { it.tagValue("expiration")?.toLongOrNull()?.let { expiry -> expiry > epochSeconds() } == true }

    private fun unexpiredGuestRevocations(consent: LinkConsent): List<NostrEvent> = consent.grants
        .filter { it.active.tagValue("p") != consent.accountPubkey }
        .map { it.revoked }
        .filter { it.tagValue("expiration")?.toLongOrNull()?.let { expiry -> expiry > epochSeconds() } == true }

    private fun afterGuestRevocation(consent: LinkConsent): LinkConsent = consent.copy(
        state = LinkConsentState.ACTIVE,
        grants = consent.grants.filter { it.active.tagValue("p") == consent.accountPubkey },
        grantsRevoked = false,
    )

    private data class CadenceContext(
        val scope: CadenceScope,
        val publicRelays: List<String>,
        val grantExpiresAt: Long,
        val deviceSlot: Int,
        val roomKey: ByteArray,
    )

    private data class CadenceAccess(val context: CadenceContext?, val reason: String?)

    private val CadenceContext.key get() = CadenceScopeKey(scope.nodeId, scope.trafficRoom, scope.roomGeneration)

    private fun activeRoomEpoch(record: SavedRoom): EpochKeys {
        val stored = record.authority?.let { roomEpochs.get(record.id) }
        return activeEpochFor(record, stored) ?: throw IllegalArgumentException(
            if (stored?.phase == EpochPhase.CLOSED) "This room was closed" else "You were removed from this room"
        )
    }

    private fun cadenceAccess(record: SavedRoom, who: RoomIdentity, secondary: Boolean): CadenceAccess {
        val epoch = activeRoomEpoch(record)
        val consent = linkConsents.all().singleOrNull {
            it.accountPubkey == who.participant && it.roomId == record.id &&
                it.state in setOf(LinkConsentState.ACTIVE, LinkConsentState.REVOKING)
        } ?: return CadenceAccess(null, "Connect this quiet room to its Bothy before scheduling cover.")
        if (consent.grantsRevoked) {
            return CadenceAccess(null, "Reconnect Bothy to install this device's cadence grant.")
        }
        val nodeId = consent.canonicalUrl.removePrefix("ws://").removeSuffix("/events")
        if (!runCatching { BoxCadence.server(nodeId) }.isSuccess) {
            return CadenceAccess(null, "The saved Bothy route is not a canonical Link address.")
        }
        val now = epochSeconds()
        val grant = consent.grants.singleOrNull { plan ->
            plan.active.tagValue("p") == who.participant && plan.active.tagValue("device") == who.devicePubkey &&
                plan.active.tagValue("status") == CircleGrantStatus.ACTIVE.wire &&
                plan.active.tagValue("expiration")?.toLongOrNull()?.let { it > now } == true
        } ?: return CadenceAccess(null, "Reconnect Bothy from the room creator to install this device's cadence grant.")
        val grantId = grant.active.tagValue("grant")
            ?: return CadenceAccess(null, "The saved cadence grant is incomplete. Reconnect Bothy.")
        val publicRelays = consent.previousRelays.filter { it.startsWith("wss://") }.distinct()
        if (publicRelays.size < 2) {
            return CadenceAccess(null, "Cadence needs at least two canonical public WSS relays from the room's earlier route.")
        }
        return CadenceAccess(CadenceContext(
            CadenceScope(nodeId, record.id, epoch.id, epoch.epoch.toLong() + 1, who.participant, who.devicePubkey, who.credential, grantId),
            publicRelays,
            requireNotNull(grant.active.tagValue("expiration")).toLong(),
            if (secondary) 1 else 0,
            epoch.key,
        ), null)
    }

    private fun initialCadenceView(access: CadenceAccess, room: String, device: String): CadenceViewState {
        if (access.context == null) return CadenceViewState(detail = access.reason ?: "Cadence is unavailable.")
        return runCatching { scheduleView(access.context, room, device) }.getOrElse {
            CadenceViewState(state = "blocked", detail = "The cadence ownership journal could not be opened. Delegated counters remain unavailable.")
        }
    }

    /** The lease Bothy is running now, with any renewal that follows it. */
    private fun scheduleView(context: CadenceContext, room: String, device: String): CadenceViewState {
        val leases = cadenceLeases.all(room, device)
        val epoch = DeadDrop.epochIndexAt(epochSeconds())
        val primary = CadenceSchedule.primary(leases, context.key, epoch)
            ?: return CadenceViewState(eligible = true, detail = "Bothy can take over this phone's quiet cadence for up to twelve hours.")
        val view = cadenceView(primary, eligible = true)
        val successor = CadenceSchedule.successor(leases, context.key, primary)
        if (successor?.ownership == CadenceOwnership.CLIENT_EXCLUDED) return view.copy(
            state = "unresolved",
            detail = "Bothy's reply to the renewal was not confirmed. KithMoot kept its exact bytes and will retry without reclaiming the counters.",
        )
        // Stop lowers only real sends; a staged renewal's cover is already promised to its end.
        val detail = if (successor != null && view.state in setOf("stopping", "cover")) {
            "Real sends stop at the safe boundary. Bothy keeps the fixed cover pattern until the renewal's end, which a stop cannot shorten."
        } else view.detail
        return view.copy(
            detail = detail,
            renewable = CadenceSchedule.renewable(leases, context.key, epoch),
            renewedUntilEpoch = successor?.plan?.endEpoch,
        )
    }

    private fun cadenceView(lease: StoredCadenceLease, eligible: Boolean, busy: Boolean = false): CadenceViewState {
        val receipt = lease.receipt
        val state = if (lease.ownership == CadenceOwnership.CLIENT_EXCLUDED) "unresolved"
            else if (receipt?.code == "stopping") "stopping" else receipt?.state ?: "unresolved"
        val detail = when (state) {
            "unresolved" -> "The lease reply was not confirmed. KithMoot kept its exact bytes and will retry without reclaiming the counters."
            "staged" -> "Bothy accepted the schedule. This phone keeps sending until the delegated start epoch."
            "active" -> "Bothy owns this device's quiet cadence and queued messages during the scheduled window."
            "stopping" -> "Bothy will stop real sends at the safe boundary, then keep cover until the original end epoch."
            "cover" -> "Real sends have stopped. Bothy keeps the fixed cover pattern until the original end epoch."
            "ended" -> "Bothy reports this schedule ended. Its delegated counters are released."
            else -> "Bothy returned cadence state $state."
        }
        return CadenceViewState(
            eligible = eligible,
            busy = busy,
            state = state,
            detail = detail,
            startEpoch = lease.plan.startEpoch,
            endEpoch = lease.plan.endEpoch,
            queueCount = receipt?.queueCount ?: 0,
            sentCount = receipt?.sentItemIds?.size ?: 0,
            failedCount = receipt?.failedItemIds?.size ?: 0,
        )
    }

    /** Resolve Bob's current signed device roster before the public room relay is removed. */
    private suspend fun circleGuestDevices(room: SavedRoom, self: String): List<Pair<String, String>> {
        if (room.invitation?.invitation?.persistent != true) {
            throw RoomRecoveryException("This private relay currently supports only a persistent conversation.")
        }
        val members = room.policy?.members
            ?.takeIf { it.size == 2 && self in it }
            ?: throw RoomRecoveryException("This private relay currently supports only a two-person persistent conversation.")
        val guest = members.single { it != self }
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        val source = RelayPool(room.relays, ordinaryRelaySockets(), scope)
        return try {
            source.start()
            val latest = observeCircleGuestDevices(
                source, room.id, deriveRoom(room.secret).roomKey, guest, ::epochSeconds, CIRCLE_ROSTER_FRESH_SECONDS,
            )
            if (latest.isEmpty()) {
                throw RoomRecoveryException("The other person must have this conversation open before a private relay can grant their current device.")
            }
            latest
        } finally {
            source.stop()
            scope.cancel()
        }
    }

    private suspend fun circleGrantPlans(
        signer: ParticipantSigner,
        server: String,
        room: String,
        guests: List<Pair<String, String>>,
    ): List<CircleGrantPlan> {
        val createdAt = epochSeconds()
        val expiration = createdAt + CIRCLE_GRANT_LIFETIME_SECONDS
        return guests.map { (persona, device) ->
            val terms = CircleGrantTerms(server, room, persona, device, Entropy.bytes(16).toHex(), expiration)
            CircleGrantPlan(
                signer.sign(KIND_CIRCLE_EVENT_GRANT, createdAt, terms.tags(CircleGrantStatus.ACTIVE), ""),
                signer.sign(KIND_CIRCLE_EVENT_GRANT, createdAt + 1, terms.tags(CircleGrantStatus.REVOKED), ""),
            )
        }
    }

    /** Publish through one exact paired route. A second exact send resolves a lost OK safely. */
    private suspend fun publishShelteredEvents(consent: LinkConsent, signer: ParticipantSigner, events: List<NostrEvent>) {
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        val authenticator = object : RelayAuthenticator {
            override val pubkey = signer.pubkey
            override suspend fun sign(url: String, challenge: String) = signer.sign(
                22242, epochSeconds(), listOf(listOf("relay", url), listOf("challenge", challenge)), "",
            )
        }
        val sockets = HybridRelaySockets(ordinaryRelaySockets(), linkEngine, ActiveLinkRoute { url ->
            consent.routeId.takeIf { url == consent.canonicalUrl }
        })
        val relay = RelayPool(listOf(consent.canonicalUrl), sockets, scope,
            authenticators = RelayAuthenticatorProvider { url -> authenticator.takeIf { url == consent.canonicalUrl } })
        try {
            relay.start()
            withTimeoutOrNull(20_000) { relay.connected.first { consent.canonicalUrl in it } }
                ?: throw RoomRecoveryException("Bothy's authenticated relay did not become ready.")
            for (event in events) {
                var failure: Exception? = null
                var confirmed = false
                repeat(2) {
                    if (confirmed) return@repeat
                    try {
                        confirmed = relay.publishConfirmed(event)
                        if (!confirmed) throw RoomRecoveryException("Bothy refused a required sheltered event.")
                    } catch (e: Exception) {
                        failure = e
                    }
                }
                if (!confirmed) throw RoomRecoveryException(failure?.message ?: "Bothy did not confirm a required sheltered event.")
            }
        } finally {
            relay.stop()
            scope.cancel()
        }
    }

    private suspend fun publishStandaloneWokEvents(
        consent: StandaloneWokConsent,
        signer: ParticipantSigner,
        events: List<NostrEvent>,
        readback: NostrEvent? = null,
    ) = StandaloneWokActivation(ordinaryRelaySockets()).publish(consent, signer, events, readback)

    /**
     * A tap on pair, disconnect or revoke usually lands while start-up grant
     * recovery still holds the gate; refusing it then would drop the user's
     * intent, so wait for recovery first and refuse only if it stays busy.
     */
    private suspend fun awaitCircleGrantGate(): Boolean =
        withTimeoutOrNull(CIRCLE_GRANT_WAIT_MS) { circleGrantGate.lock() } != null

    /** Finish authority withdrawal after process death while retaining the only route that can reach it. */
    private suspend fun recoverCircleGrantCleanup(account: String, signer: ParticipantSigner) = circleGrantGate.withLock {
        val pending = linkConsents.all().filter { consent ->
            consent.accountPubkey == account && when (consent.state) {
                LinkConsentState.PENDING -> consent.grants.isNotEmpty()
                LinkConsentState.ACTIVATING -> consent.grants.isNotEmpty() && savedRooms.get(consent.roomId)?.relays != listOf(consent.canonicalUrl)
                LinkConsentState.REVOKING -> consent.grants.isNotEmpty()
                LinkConsentState.WITHDRAWING -> true
                LinkConsentState.RETIRED -> true
                LinkConsentState.ACTIVE -> false
            }
        }
        for (consent in pending) {
            try {
                if (consent.state != LinkConsentState.RETIRED) {
                    val revocations = if (consent.state == LinkConsentState.REVOKING) {
                        unexpiredGuestRevocations(consent)
                    } else unexpiredRevocations(consent)
                    revocations.takeIf { it.isNotEmpty() }?.let { publishShelteredEvents(consent, signer, it) }
                }
                when (consent.state) {
                    LinkConsentState.REVOKING -> linkConsents.put(afterGuestRevocation(consent))
                    LinkConsentState.WITHDRAWING -> {
                        linkEngine.retire(consent.routeId).get()
                        val retired = consent.copy(state = LinkConsentState.RETIRED)
                        linkConsents.put(retired)
                        completeRetiredLinkCleanup(retired)
                    }
                    LinkConsentState.RETIRED -> completeRetiredLinkCleanup(consent)
                    else -> discardLinkConsent(consent)
                }
            } catch (e: Exception) {
                _start.update { it.copy(error = e.message ?: "Bothy grant withdrawal is waiting to retry.") }
            }
        }
        val pendingWok = standaloneWokConsents.all().filter { consent ->
            consent.accountPubkey == account && consent.state in setOf(StandaloneWokState.INSTALLING, StandaloneWokState.WITHDRAWING)
        }
        for (consent in pendingWok) {
            try {
                if (consent.grants.isNotEmpty()) {
                    publishStandaloneWokEvents(consent, signer, consent.grants.map { it.revoked })
                }
                completeStandaloneWokCleanup(consent)
            } catch (error: Exception) {
                _start.update { it.copy(error = error.message ?: "Standalone Wok grant withdrawal is waiting to retry.") }
            }
        }
        _start.update { it.copy(savedRooms = savedRoomSummaries(), linkConnectedRooms = activeLinkRooms(), linkGrantOwnerRooms = activeGrantOwnerRooms(), standaloneWokConnectedRooms = standaloneWokRooms()) }
    }

    private fun completeStandaloneWokCleanup(consent: StandaloneWokConsent) {
        val saved = savedRooms.get(consent.roomId)
            ?: throw RoomRecoveryException("This room is no longer saved on this device.")
        if (saved.relays == listOf(consent.canonicalUrl)) {
            savedRooms.update(consent.roomId) { it.withRelays(consent.previousRelays) }
                ?: throw RoomRecoveryException("This room is no longer saved on this device.")
        }
        standaloneWokConsents.remove(consent.accountPubkey, consent.roomId)
    }

    private fun completeRetiredLinkCleanup(consent: LinkConsent) {
        runCatching { linkEngine.finalize(consent.routeId).get() }
        savedRooms.update(consent.roomId) { it.withRelays(consent.previousRelays) }
            ?: throw RoomRecoveryException("This room is no longer saved on this device.")
        discardLinkConsent(consent)
    }

    private fun storageFailed() {
        savedRoomObservation.failed {
            _start.update { it.copy(loadingRooms = false, storageError = true, savedRooms = emptyList(),
                error = "Saved rooms could not be unlocked or saved. Try again. Your saved data has been kept.") }
        }
    }

    fun forgetRoom(id: String) = changeSavedRooms {
        if (id == callRoomId) throw RoomRecoveryException("Your call is in this room. Leave the call before forgetting it.")
        if (linkConsents.all().any { it.roomId == id } || standaloneWokConsents.all().any { it.roomId == id }) {
            throw RoomRecoveryException("Disconnect Bothy or standalone Wok and confirm grant withdrawal before forgetting this room.")
        }
        // Where this device shared its Spry relay, Forget room queues a request to stop sharing there.
        savedRooms.get(id)?.takeIf { it.nodeRoom == null }?.let { room ->
            val access = spryAccess?.takeIf { session?.room?.roomId == id }
            try {
                if (access != null) withContext(Dispatchers.Main.immediate) { reportLeave(access.leave(), access.pairingKind()) }
                else queueClosedRoomWithdrawal(room)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                val account = _start.value.account?.pubkey
                val hand = runCatching { dev.forgesworn.kithmoot.media.SpryPairingStore(getApplication()).read(account) }.getOrNull()
                val kind = if (hand == null && builtInRelay.pairingFor(account) != null) dev.forgesworn.kithmoot.media.SpryPairingKind.BUILT_IN
                    else dev.forgesworn.kithmoot.media.SpryPairingKind.HAND
                showNotice(dev.forgesworn.kithmoot.media.SpryWithdrawalWords.s8(kind))
            }
        }
        // Forgotten after the room itself, so a save of the grants racing the forget finds no room and keeps nothing.
        readPositionSync?.let { sync -> roomBookmarkScope?.launch { sync.forget(id) } }
        val grantVault = savedRooms.get(id)?.let { dev.forgesworn.kithmoot.storage.StorageGrantVault(getApplication(), it.id, it.devicePubkey) }
        savedRooms.get(id)?.let {
            closingKeeper?.join()
            forgetNativeStores(it)
            it.nodeRoom?.let { node ->
                if (nodeJoin.value?.node?.room == id) cancelNodeJoin()
                dev.forgesworn.kithmoot.storage.RoomRekeyVault(getApplication(), dev.forgesworn.kithmoot.epoch.RoomRekeyBinding(
                    node.room, node.authority, it.devicePubkey, null, listOf(node.relay), RoomRoute.INTERNET)).forget()
                dev.forgesworn.kithmoot.node.NodeIntroductions.android(getApplication<Application>(), it.participant, node) { emptyList() }.forget()
                dev.forgesworn.kithmoot.node.NodeModeratorEndorsements.android(getApplication<Application>(), it.participant, node).forget()
                nodeStore.forgetRoom(id)
                nodeJoinIdentities.forgetRoom(id)
            }
            // A copy that never finished following its move may hold a partial admission for its old
            // device; removing the room drops it, so the room's link can let this account in afresh.
            // Never a reason an ordinary room cannot be removed.
            if (it.nodeRoom == null) runCatching {
                val partial = nodeStore.custody(it.participant, id)
                if (partial != null && partial.wire["rootKey"] == null) { nodeStore.forgetRoom(id); nodeJoinIdentities.forgetRoom(id) }
            }
            historyFor(it).forget()
            recordingApplication.forgetRecordingsForRoom(id)
            RoomSharingVault(getApplication(), it.id, it.participant, it.devicePubkey).forget()
            AssignmentVault(getApplication(),id,it.participant).reset()
            runCatching { dev.forgesworn.kithmoot.storage.RoomBoardVault(getApplication(), id, it.participant).reset() }
            dev.forgesworn.kithmoot.storage.PendingChatVault(getApplication(),
                it.id, it.participant, it.devicePubkey).outbox.clear()
            dev.forgesworn.kithmoot.storage.DeliveryVault(getApplication(), it.id, it.participant, it.devicePubkey).forget()
        }
        savedRooms.forget(id)
        grantVault?.forget()
        roomLogos.forget(id)
        roomNotifications.forget(id)
        // Its keys go with it. What cannot be erased now, the next load's sweep erases.
        runCatching { roomEpochs.forget(id) }
        roomMembers.forget(id)
    }
    private fun forgetNativeStores(saved: SavedRoom) {
        saved.nativeAuthority?.let { b ->
            check(savedRoom?.id != saved.id) { "Leave this room before forgetting its host state." }
            RoomRekeyVault(getApplication(), dev.forgesworn.kithmoot.epoch.RoomRekeyBinding(
                b.room, b.authority, b.device, b.meshScope, b.relays, b.route)).forget()
            NativeKeeperVault.forSavedRoom(getApplication(), saved).forget()
        }
    }
    fun setRoomProject(id: String, project: String) = changeSavedRooms { savedRooms.update(id) { it.inProject(project) } }
    fun setRoomPinned(id: String, pinned: Boolean) {
        val owner = borrowedAccountOwner ?: this
        val state = owner._start.value
        if (state.chatLayout.ready && !state.anonymousMode &&
            (state.savedRooms.any { it.id == id && it.account == state.account?.pubkey && !it.anonymous } ||
                state.roomBookmarks.rooms.any { it.roomId == id })) {
            owner.editChatGroups(ChatGroupEdit.Pin(id, pinned))
        } else changeSavedRooms { savedRooms.update(id) { it.withPinned(pinned) } }
    }

    fun editChatGroups(edit: ChatGroupEdit) {
        if (_start.value.anonymousMode || !_start.value.chatLayout.ready) return
        AccountWriteHold.process.personActed()
        chatGroupSync?.change(edit)
    }

    /** The link for the room row's "Share invite link": read fresh from
     *  storage, handed straight to the share intent, and never kept in
     *  [StartState] or logged (design-home-rooms.md section 10). */
    suspend fun inviteLinkFor(id: String): String? = withContext(Dispatchers.IO) {
        var saved = savedRooms.get(id) ?: return@withContext null
        val summary = saved.summary()
        if (!summary.canShareInvite) return@withContext null
        if (saved.nativeAuthority != null) {
            if (nativeKeeperEntry?.binding?.pin == saved.nativeAuthority?.pin) {
                val expected = _room.value.nativeHosting ?: return@withContext null
                if (!canShareRoomInvitation(expected)) return@withContext null
                saved = try { nativeKeeperEntry?.sharingRoom(expected) ?: return@withContext null }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { return@withContext null }
                if (!canShareRoomInvitation(expected)) return@withContext null
            } else {
                val available = runCatching {
                    NativeKeeperVault.forSavedRoom(getApplication(), saved).open().use { it.canReadStoredInvitation() }
                }.getOrDefault(false)
                if (!available) return@withContext null
            }
        }
        runCatching { selectedWebApp.roomLink(saved.joinUrl) }.getOrNull()
    }
    fun resetSavedRooms() = changeSavedRooms {
        if (linkConsents.all().isNotEmpty() || standaloneWokConsents.all().isNotEmpty()) {
            throw RoomRecoveryException("Disconnect Bothy and standalone Wok from every room and confirm grant withdrawal before resetting saved rooms.")
        }
        closingKeeper?.join()
        NativeRoomCreation.open(getApplication(), savedRooms).use { creation ->
            val readable = dev.forgesworn.kithmoot.storage.NativeSavedReset.records(savedRooms) {
                dev.forgesworn.kithmoot.storage.NativeSavedReset.inspect(getApplication())
            }
            // Inventory first: AtomicFile's intent read can remove an orphaned .new.
            creation.requireSavedReset()
            readable.forEach(::forgetNativeStores)
            linkConsents.reset()
            standaloneWokConsents.reset()
            readable.forEach { saved ->
                historyFor(saved).forget()
                recordingApplication.forgetRecordingsForRoom(saved.id)
                RoomSharingVault(getApplication(), saved.id, saved.participant, saved.devicePubkey).forget()
                dev.forgesworn.kithmoot.storage.StorageGrantVault(getApplication(), saved.id, saved.devicePubkey).forget()
                dev.forgesworn.kithmoot.storage.PendingChatVault(getApplication(),
                    saved.id, saved.participant, saved.devicePubkey).outbox.clear()
                dev.forgesworn.kithmoot.storage.DeliveryVault(getApplication(), saved.id, saved.participant, saved.devicePubkey).forget()
            }
            dev.forgesworn.kithmoot.storage.NativeSavedReset.requireCleared(
                dev.forgesworn.kithmoot.storage.NativeSavedReset.inspect(getApplication()))
            dev.forgesworn.kithmoot.notifications.CallerNames.reset(getApplication())
            savedRooms.reset()
            roomLogos.clear()
            runCatching { roomEpochs.reset() }
            roomMembers.reset()
        }
    }

    fun pairBothy(roomId: String, code: String) {
        if (!takeStartScreenGate()) return
        _start.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            if (!awaitCircleGrantGate()) {
                entering.release()
                _start.update { it.copy(busy = false, error = "Bothy is still finishing an earlier grant change.") }
                return@launch
            }
            var message: String? = null
            try {
                val room = savedRooms.get(roomId) ?: throw RoomRecoveryException("This room is no longer saved on this device.")
                require(!room.route.nearby) { "Choose Internet only before connecting this room to Bothy." }
                require(!room.anonymous) { "Bothy is unavailable in an anonymous room." }
                val account = accountSession?.account ?: throw RoomRecoveryException("Sign in as this room's account before connecting Bothy.")
                require(room.viaAccount && room.participant == account.pubkey) { "This saved room is not owned by the signed-in account." }
                val pairing = BothyPairing.parse(code, epochSeconds())
                if (linkConsents.all().any { it.accountPubkey == account.pubkey && it.roomId == room.id }) {
                    throw RoomRecoveryException("This room already has a Bothy connection or a withdrawal waiting to finish.")
                }
                val signer = accountSession?.signer ?: throw RoomRecoveryException("The signed-in account is no longer available.")
                val nip55 = signer as? Nip55Signer ?: throw RoomRecoveryException("The first Bothy journey requires an on-device NIP-55 signer.")
                // Persistent invitation hosts are retained only by the creator;
                // the invitation key itself is deliberately unrelated to their account.
                val issuesGrants = room.host(epochSeconds()) != null
                val guests = if (issuesGrants) circleGuestDevices(room, account.pubkey) else emptyList()
                nip55.requestPermissions(if (issuesGrants) listOf(22242, KIND_CIRCLE_EVENT_GRANT) else listOf(22242))
                val canonical = LinkRelayAddress.canonicalForNode(pairing.linkNodeId)
                val at = epochSeconds()
                val identity = room.identity(at, signer)
                val plans = if (issuesGrants) circleGrantPlans(
                    signer, canonical, room.id, listOf(identity.participant to identity.devicePubkey) + guests,
                ) else emptyList()
                val readiness = encodeRosterEvent(
                    RosterEntry(identity.participant, identity.devicePubkey, identity.credential, updatedAt = at),
                    room.id, room.secret, identity.deviceSecretKey, roomEnds = room.ends,
                )
                val route = try {
                    linkEngine.pair(pairing.card, pairing.pairingSecret, pairing.expiresAt).get()
                } catch (error: java.util.concurrent.ExecutionException) {
                    throw error.cause ?: error
                }
                var consent = LinkConsent(account.pubkey, room.id, pairing.linkNodeId, route.routeId,
                    canonical, room.relays, LinkConsentState.PENDING, plans)
                try { linkConsents.put(consent) } catch (e: Exception) {
                    runCatching { linkEngine.remove(route.routeId) }
                    throw e
                }
                var roomChanged = false
                var publicationStarted = false
                try {
                    publicationStarted = true
                    publishShelteredEvents(consent, signer, plans.map { it.active } + readiness)
                    consent = consent.copy(state = LinkConsentState.ACTIVATING).also(linkConsents::put)
                    savedRooms.update(room.id) { it.withRelays(listOf(canonical)) }
                        ?: throw RoomRecoveryException("This room is no longer saved on this device.")
                    roomChanged = true
                    linkConsents.put(consent.copy(state = LinkConsentState.ACTIVE))
                    message = if (issuesGrants) {
                        "Bothy is connected to ${room.name}; ${guests.size} guest device grant${if (guests.size == 1) "" else "s"} confirmed."
                    } else "Bothy is connected to ${room.name}; the creator's grant for this device was confirmed."
                } catch (e: Exception) {
                    if (roomChanged) savedRooms.update(room.id) { it.withRelays(room.relays) }
                    val withdrawn = !publicationStarted || plans.isEmpty() || runCatching {
                        publishShelteredEvents(consent, signer, plans.map { it.revoked })
                    }.isSuccess
                    if (withdrawn) discardLinkConsent(consent)
                    throw RoomRecoveryException(if (withdrawn)
                        "Bothy could not confirm the room grants. Your current relays are unchanged."
                    else "Bothy could not confirm grant withdrawal. Your current relays are unchanged and KithMoot kept the route to finish cleanup.")
                }
                _start.update { it.copy(savedRooms = savedRoomSummaries(), linkConnectedRooms = activeLinkRooms(), linkGrantOwnerRooms = activeGrantOwnerRooms(), error = null, notice = message) }
            } catch (_: RoomStorageException) { storageFailed() }
            catch (e: Exception) { _start.update { it.copy(error = e.message ?: "Bothy could not be connected.") } }
            finally { circleGrantGate.unlock(); entering.release(); _start.update { it.copy(busy = false) } }
        }
    }

    fun disconnectBothy(roomId: String) {
        if (!takeStartScreenGate()) return
        _start.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            if (!awaitCircleGrantGate()) {
                entering.release()
                _start.update { it.copy(busy = false, error = "Bothy is still finishing an earlier grant change.") }
                return@launch
            }
            try {
                val room = savedRooms.get(roomId) ?: throw RoomRecoveryException("This room is no longer saved on this device.")
                require(!room.route.nearby) { "Choose Internet only before connecting this room to Bothy." }
                require(!room.anonymous) { "Bothy is unavailable in an anonymous room." }
                val account = accountSession?.account ?: throw RoomRecoveryException("Sign in as this room's account before disconnecting Bothy.")
                val signer = accountSession?.signer ?: throw RoomRecoveryException("The signed-in account is no longer available.")
                val consent = linkConsents.all().singleOrNull {
                    it.accountPubkey == account.pubkey && it.roomId == room.id &&
                        it.state in setOf(LinkConsentState.ACTIVE, LinkConsentState.REVOKING, LinkConsentState.WITHDRAWING, LinkConsentState.RETIRED)
                } ?: throw RoomRecoveryException("This room is not connected through Bothy.")
                if (consent.state == LinkConsentState.RETIRED) {
                    completeRetiredLinkCleanup(consent)
                    _start.update { it.copy(savedRooms = savedRoomSummaries(), linkConnectedRooms = activeLinkRooms(), linkGrantOwnerRooms = activeGrantOwnerRooms(), notice = "Bothy access was withdrawn from ${room.name}.") }
                    return@launch
                }
                if (consent.state in setOf(LinkConsentState.ACTIVE, LinkConsentState.REVOKING)) {
                    stopCadenceBeforeDisconnect(room, signer)
                }
                linkConsents.put(consent.copy(state = LinkConsentState.WITHDRAWING))
                if (consent.grants.isNotEmpty() && !consent.grantsRevoked) {
                    unexpiredRevocations(consent).takeIf { it.isNotEmpty() }?.let { publishShelteredEvents(consent, signer, it) }
                }
                try {
                    linkEngine.retire(consent.routeId).get()
                } catch (error: java.util.concurrent.ExecutionException) {
                    throw error.cause ?: error
                }
                val retired = consent.copy(state = LinkConsentState.RETIRED)
                linkConsents.put(retired)
                completeRetiredLinkCleanup(retired)
                _start.update { it.copy(savedRooms = savedRoomSummaries(), linkConnectedRooms = activeLinkRooms(), linkGrantOwnerRooms = activeGrantOwnerRooms(), notice = "Bothy access was withdrawn from ${room.name}.") }
            } catch (_: RoomStorageException) { storageFailed() }
            catch (e: Exception) { _start.update { it.copy(error = e.message ?: "Bothy access could not be withdrawn; KithMoot kept the route for retry.") } }
            finally { circleGrantGate.unlock(); entering.release(); _start.update { it.copy(busy = false) } }
        }
    }

    fun pairStandaloneWok(roomId: String, address: String) {
        if (!takeStartScreenGate()) return
        _start.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            if (!awaitCircleGrantGate()) {
                entering.release()
                _start.update { it.copy(busy = false, error = "A room grant change is still finishing.") }
                return@launch
            }
            try {
                val room = savedRooms.get(roomId) ?: throw RoomRecoveryException("This room is no longer saved on this device.")
                require(!room.route.nearby) { "Choose Internet only before connecting this room to standalone Wok." }
                require(!room.anonymous) { "Standalone Wok is unavailable in an anonymous room." }
                val account = accountSession?.account ?: throw RoomRecoveryException("Sign in as this room's account before connecting standalone Wok.")
                require(room.viaAccount && room.participant == account.pubkey) { "This saved room is not owned by the signed-in account." }
                val canonical = address.trim().takeIf(::canonicalStandaloneRoomServer)
                    ?: throw RoomRecoveryException("Use a canonical wss:// relay URL ending in /events.")
                if (linkConsents.all().any { it.accountPubkey == account.pubkey && it.roomId == room.id }) {
                    throw RoomRecoveryException("Disconnect this room's Bothy connection before choosing standalone Wok.")
                }
                if (standaloneWokConsents.all().any { it.accountPubkey == account.pubkey && it.roomId == room.id }) {
                    throw RoomRecoveryException("Finish this room's saved standalone Wok transition first.")
                }
                val signer = accountSession?.signer ?: throw RoomRecoveryException("The signed-in account is no longer available.")
                val issuesGrants = room.host(epochSeconds()) != null
                val guests = if (issuesGrants) circleGuestDevices(room, account.pubkey) else emptyList()
                (signer as? Nip55Signer)?.requestPermissions(if (issuesGrants) listOf(22242, KIND_CIRCLE_EVENT_GRANT) else listOf(22242))
                val at = epochSeconds()
                val identity = room.identity(at, signer)
                val plans = if (issuesGrants) circleGrantPlans(
                    signer, canonical, room.id, listOf(identity.participant to identity.devicePubkey) + guests,
                ) else emptyList()
                val readiness = encodeRosterEvent(
                    RosterEntry(identity.participant, identity.devicePubkey, identity.credential, updatedAt = at),
                    room.id, room.secret, identity.deviceSecretKey, roomEnds = room.ends,
                )
                check(accountSession?.signer === signer) { "The signed-in account changed. Your current relays are unchanged." }
                val consent = StandaloneWokConsent(
                    account.pubkey, room.id, canonical, room.relays, StandaloneWokState.INSTALLING, plans,
                )
                standaloneWokConsents.put(consent)
                var roomChanged = false
                try {
                    publishStandaloneWokEvents(consent, signer, plans.map { it.active } + readiness, readiness)
                    check(accountSession?.signer === signer) { "The signed-in account changed before the room route was committed." }
                    savedRooms.update(room.id) { it.withRelays(listOf(canonical)) }
                        ?: throw RoomRecoveryException("This room is no longer saved on this device.")
                    roomChanged = true
                    standaloneWokConsents.put(consent.copy(state = StandaloneWokState.ACTIVE))
                } catch (error: Exception) {
                    if (roomChanged) savedRooms.update(room.id) { it.withRelays(room.relays) }
                    val withdrawn = plans.isEmpty() || runCatching {
                        publishStandaloneWokEvents(consent, signer, plans.map { it.revoked })
                    }.isSuccess
                    if (withdrawn) standaloneWokConsents.remove(account.pubkey, room.id)
                    throw RoomRecoveryException(if (withdrawn)
                        "Standalone Wok could not confirm room access. Your current relays are unchanged."
                    else "Wok could not confirm grant withdrawal. Your current relays are unchanged and KithMoot kept the grant record to finish cleanup.")
                }
                val message = if (issuesGrants) {
                    "Standalone Wok is connected to ${room.name}; ${guests.size} guest device grant${if (guests.size == 1) "" else "s"} confirmed. Text and presence only."
                } else "Standalone Wok is connected to ${room.name}; the creator's grant for this device was confirmed. Text and presence only."
                _start.update { it.copy(savedRooms = savedRoomSummaries(), standaloneWokConnectedRooms = standaloneWokRooms(), error = null, notice = message) }
            } catch (_: RoomStorageException) { storageFailed() }
            catch (error: Exception) { _start.update { it.copy(error = error.message ?: "Standalone Wok could not be connected.") } }
            finally { circleGrantGate.unlock(); entering.release(); _start.update { it.copy(busy = false) } }
        }
    }

    fun disconnectStandaloneWok(roomId: String) {
        if (!takeStartScreenGate()) return
        _start.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            if (!awaitCircleGrantGate()) {
                entering.release()
                _start.update { it.copy(busy = false, error = "A room grant change is still finishing.") }
                return@launch
            }
            try {
                val room = savedRooms.get(roomId) ?: throw RoomRecoveryException("This room is no longer saved on this device.")
                val account = accountSession?.account ?: throw RoomRecoveryException("Sign in as this room's account before disconnecting standalone Wok.")
                val signer = accountSession?.signer ?: throw RoomRecoveryException("The signed-in account is no longer available.")
                val saved = standaloneWokConsents.all().singleOrNull {
                    it.accountPubkey == account.pubkey && it.roomId == room.id
                } ?: throw RoomRecoveryException("This room is not connected through standalone Wok.")
                val consent = if (saved.state == StandaloneWokState.ACTIVE) {
                    saved.copy(state = StandaloneWokState.WITHDRAWING).also(standaloneWokConsents::put)
                } else saved
                if (consent.grants.isNotEmpty()) {
                    publishStandaloneWokEvents(consent, signer, consent.grants.map { it.revoked })
                }
                check(accountSession?.signer === signer) { "The signed-in account changed before grant withdrawal finished." }
                completeStandaloneWokCleanup(consent)
                _start.update { it.copy(savedRooms = savedRoomSummaries(), standaloneWokConnectedRooms = standaloneWokRooms(), notice = "Standalone Wok access was withdrawn from ${room.name}; its earlier relays are restored.") }
            } catch (_: RoomStorageException) { storageFailed() }
            catch (error: Exception) { _start.update { it.copy(error = error.message ?: "Wok access could not be withdrawn; KithMoot kept the grant and earlier relay records for retry.") } }
            finally { circleGrantGate.unlock(); entering.release(); _start.update { it.copy(busy = false) } }
        }
    }

    /** Revoke Bob's authority while Alice keeps her keeper connection and retained ciphertext. */
    fun revokeBothyGuests(roomId: String) {
        if (!takeStartScreenGate()) return
        _start.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            if (!awaitCircleGrantGate()) {
                entering.release()
                _start.update { it.copy(busy = false, error = "Bothy is still finishing an earlier grant change.") }
                return@launch
            }
            try {
                val room = savedRooms.get(roomId) ?: throw RoomRecoveryException("This room is no longer saved on this device.")
                require(!room.route.nearby) { "Choose Internet only before connecting this room to Bothy." }
                require(!room.anonymous) { "Bothy is unavailable in an anonymous room." }
                val account = accountSession?.account ?: throw RoomRecoveryException("Sign in as this room's account before revoking guest access.")
                val signer = accountSession?.signer ?: throw RoomRecoveryException("The signed-in account is no longer available.")
                val consent = linkConsents.all().singleOrNull {
                    it.accountPubkey == account.pubkey && it.roomId == room.id &&
                        it.state in setOf(LinkConsentState.ACTIVE, LinkConsentState.REVOKING) &&
                        it.grants.any { plan -> plan.active.tagValue("p") != account.pubkey } && !it.grantsRevoked
                } ?: throw RoomRecoveryException("This room has no active guest grants issued by this account.")
                val revoking = consent.copy(state = LinkConsentState.REVOKING).also(linkConsents::put)
                unexpiredGuestRevocations(revoking).takeIf { it.isNotEmpty() }?.let { publishShelteredEvents(revoking, signer, it) }
                linkConsents.put(afterGuestRevocation(revoking))
                _start.update { it.copy(linkConnectedRooms = activeLinkRooms(), linkGrantOwnerRooms = activeGrantOwnerRooms(), notice = "Bothy confirmed guest access was revoked for ${room.name}.") }
            } catch (_: RoomStorageException) { storageFailed() }
            catch (e: Exception) { _start.update { it.copy(error = e.message ?: "Bothy guest revocation is waiting to retry.") } }
            finally { circleGrantGate.unlock(); entering.release(); _start.update { it.copy(busy = false) } }
        }
    }

    private fun changeSavedRooms(change: suspend () -> Unit) {
        if (!takeStartScreenGate()) return
        val observation = savedRoomObservation.begin { _start.update { it.copy(busy = true) } }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val changedObservation = savedRoomObservation.afterChange(change)
                val rooms = savedRoomSummaries()
                val linked = activeLinkRooms()
                val grantOwners = activeGrantOwnerRooms()
                savedRoomObservation.commit(changedObservation) {
                    _start.update { it.copy(savedRooms = rooms, linkConnectedRooms = linked, linkGrantOwnerRooms = grantOwners, standaloneWokConnectedRooms = standaloneWokRooms(), loadingRooms = false, storageError = false, error = null) }
                }
            } catch (_: RoomStorageException) { storageFailed() }
            catch (e: Exception) { savedRoomObservation.commit(observation) {
                _start.update { it.copy(loadingRooms = false, error = e.message ?: "The saved room could not be changed.") }
            } }
            finally { entering.release(); _start.update { it.copy(busy = false) } }
        }
    }

    fun setRoomRoute(id: String, route: RoomRoute) = changeSavedRooms {
        RoomRouteTransitions.stable {
            check(!dev.forgesworn.kithmoot.notifications.ActiveRoomRegistry.isOpen(id)) {
                "Leave the room before changing its connection."
            }
            val saved = checkNotNull(savedRooms.get(id)) { "This room is no longer saved." }
            checkNearbyRoute(saved, route)
            dev.forgesworn.kithmoot.service.BackgroundCallListenerService.changeRoomRoute {
                checkNotNull(savedRooms.update(id) { it.withRoute(route) })
            }
        }
    }

    private fun checkNearbyRoute(saved: SavedRoom, route: RoomRoute = saved.route) {
        if (!route.nearby) return
        check(!saved.movedOn && !saved.ended(epochSeconds())) { "This room has ended." }
        check(!chatOnly && callRoomId == null) { "Finish the call before opening a nearby room." }
        check(!saved.anonymous && saved.policy?.quiet != true && saved.quietState == null) {
            "Nearby connections are not yet available for anonymous or quiet rooms."
        }
        check(cadenceLeases.all(saved.id, saved.devicePubkey).none { it.ownership != CadenceOwnership.ENDED }) {
            "Stop this room's Bothy schedule before choosing a nearby connection."
        }
        check(linkConsents.all().none { it.roomId == saved.id } && standaloneWokConsents.all().none { it.roomId == saved.id }) {
            "Disconnect this room's Bothy or standalone Wok before choosing a nearby connection."
        }
        check(route.internet || !saved.destruct) { "Self-destructing rooms still need an Internet cleanup route." }
    }

    private suspend fun savedIdentity(saved: SavedRoom): RoomIdentity {
        checkNearbyRoute(saved)
        return if (saved.route.internet) saved.identity(epochSeconds(), accountSigner, lifetime = callCredentialLifetime(saved.id))
            else saved.offlineIdentity(epochSeconds(), accounts.load()?.pubkey)
    }

    fun nearbyPermissionDenied() {
        _start.update { it.copy(error = "Allow Nearby devices to open this room over Bluetooth. Its connection choice has not changed.") }
    }

    private data class Reader(val room: String, val epoch: Int, val archive: ConversationHistory)
    @Volatile private var reader: Reader? = null

    private fun historyFor(saved: SavedRoom) =
        ConversationHistory.onDevice(getApplication(), saved.id, saved.participant, saved.devicePubkey)

    fun markConversationRead(room: String, message: MessageRef) {
        val current = reader?.takeIf { it.room == room } ?: return
        if (_room.value.roomId != room && _start.value.offlineRoom?.room != room) return
        val sentAt = _room.value.chat.firstOrNull { dev.forgesworn.kithmoot.session.refOf(it) == message }?.sentAt
            ?: _room.value.savedConversation?.messages?.firstOrNull { dev.forgesworn.kithmoot.session.refOf(it) == message }?.sentAt
        val record = savedRoom?.takeIf { it.id == room && !it.anonymous }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { current.archive.mark(current.epoch, message) }
            if (sentAt != null && record != null) {
                val pos = dev.forgesworn.kithmoot.session.ReadPosition(sentAt, message.messageId)
                runCatching {
                    dev.forgesworn.kithmoot.storage.BackgroundInboxVault(getApplication(), record.id, record.participant, record.devicePubkey)
                        .inbox.applyRemoteRead(pos)
                }
                noteReadPosition(record, pos)
            }
        }
    }

    fun closeOfflineReader() {
        stopOpening()
        _start.update { it.copy(offlineRoom = null, error = null) }
        reader = null
    }

    /** Read-only while the normal room opening negotiates live access. No transport or signing capability is installed. */
    private suspend fun showSavedConversation(saved: SavedRoom) {
        if (!saved.keepsConversation()) return
        val now = epochSeconds()
        val account = if (saved.viaAccount) accounts.load()?.pubkey ?: return else null
        if (account != null && (account != saved.participant || _start.value.account?.pubkey != account)) return
        val epoch = saved.authority?.let {
            val state = roomEpochs.get(saved.id) ?: return
            try {
                if (state.authority != it || state.phase != EpochPhase.ACTIVE || saved.participant in state.removed ||
                    state.currentEpoch < (saved.epochHint ?: 0)) return
                state.currentEpoch
            } finally { state.currentSecret.fill(0) }
        } ?: 0
        if (saved.nativeAuthority != null) {
            NativeKeeperVault.forSavedRoom(getApplication(), saved).open().use { source ->
                val retained = source.snapshot()
                if (retained.phase != dev.forgesworn.kithmoot.epoch.KeeperPhase.ACTIVE || retained.epoch != epoch ||
                    retained.pending.isNotEmpty() || retained.replacement != null) return
            }
        }
        var expires = when {
            saved.viaAccount -> saved.keptCredentialExpiry(now) ?: return
            saved.secondary -> saved.offlineIdentity(now).credential.tagValue("expiration")?.toLongOrNull() ?: return
            else -> Long.MAX_VALUE / 1000
        }
        saved.nodeRoom?.let { node ->
            val held = nodeStore.custody(saved.participant, saved.id) ?: return
            if (held.node.event.id != node.event.id || held.device != saved.devicePubkey || held.phase != "admitted" ||
                held.pendingClose != null || held.pendingRekey != null || held.epochHint > epoch) return
            val grant = held.grant ?: return
            if (!NodeRooms.verifyGrant(grant, node, held.device, now)) return
            val receiver = dev.forgesworn.kithmoot.protocol.GrantReceiver.restore(node.authority, node.room, held.device, held.receiver)
            receiver.offer(grant)
            val current = receiver.grantsFor(java.net.URI(node.origin).host, now).firstOrNull {
                it.event.id == NostrEvent.fromJson(grant).id
            } ?: return
            expires = minOf(expires, current.expiration, node.endsAt ?: Long.MAX_VALUE)
        }
        val archive = historyFor(saved)
        val history = archive.load(epoch)
        if (history.messages.isEmpty()) return
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        reader = Reader(saved.id, epoch, archive)
        _start.update { it.copy(offlineRoom = OfflineRoomView(saved.id, saved.chatLabel ?: saved.name,
            saved.participant, account, epoch, expires, history)) }
    }

    fun reopenRoom(id: String): Unit = _start.value.savedRooms.firstOrNull { it.id == id }?.name.let { name ->
        enter(label = name?.takeIf { it.isNotBlank() } ?: "That room", opening = openingLine(name, "the room"),
            diagnostic = DiagnosticEntry(name ?: "Saved room", id) { reopenRoom(id) }) {
            val saved = savedRooms.get(id) ?: throw RoomRecoveryException("This room is no longer saved on this device.")
            runCatching { showSavedConversation(saved) }
            openSaved(saved)
        }
    }

    /**
     * A saved room reads every relay its links name, not only the ones saved
     * here: its history may live on a relay this device never saved. The
     * room's own relays come first and are never cut, whatever a stale
     * bookmark or link says. A room on a private Bothy or standalone Wok route,
     * or an anonymous one, takes no link hints, because adding public relays
     * would undo that choice; `open` adds only the room relays its guard accepts.
     */
    private fun savedRoomRelays(saved: SavedRoom, openedFrom: String? = null): List<String> {
        if (saved.nodeRoom != null || saved.nativeAuthority != null) return saved.relays
        if (keepsOwnRelays(saved)) return saved.relays
        val bookmark = _start.value.roomBookmarks.rooms.firstOrNull { it.roomId == saved.id }?.link
        val linked = listOfNotNull(saved.joinUrl, bookmark, openedFrom).distinct().map(::linkRelays)
        return RoomRelays.atOpen(saved.relays, linked, room = saved.sharedRelays)
    }

    private fun openingLine(name: String?, fallback: String): String =
        "Opening ${name?.takeIf { it.isNotBlank() } ?: fallback}…"

    private suspend fun openSaved(saved: SavedRoom, projectContext: ProjectReference? = null, guest: GuestAdmissionAttempt? = null, deferCallMedia: Boolean = false) {
        saved.nodeRoom?.let { node ->
            if (nodeStore.custody(saved.participant, saved.id)?.pendingClose != null) {
                val actor = accountSigner
                fun current() = accountSigner === actor && (!saved.viaAccount || actor?.pubkey == saved.participant)
                val client = dev.forgesworn.kithmoot.node.NodeClient(now = ::epochSeconds, allowed = ::current)
                dev.forgesworn.kithmoot.node.NodeRoomCloser(node, saved.participant, nodeStore, client::close,
                    { selfDestruct(saved.id, force = true) }, ::current, ::epochSeconds).retry()
                refreshNodeSettings()
                return
            }
        }
        if (saved.anonymous) holdForTorOnlyEntry()
        // Also reached outside runEnter (a room update retry), so the entry share is given back here too.
        try {
            val who = savedIdentity(saved)
            open(deriveRoom(saved.secret), saved.secret, savedRoomRelays(saved), who, saved.secondary,
                saved.joinUrl, saved.invitation, saved.host(epochSeconds()), saved.policy, saved,
                anonymous = saved.anonymous, projectContext = projectContext, guest = guest, deferCallMedia = deferCallMedia)
        } finally { releaseTorOnlyEntry() }
    }

    /** How long a credential minted now for this saved room lasts: longer for a Ring me room, which must stay reachable. */
    private fun callCredentialLifetime(roomId: String): Long =
        dev.forgesworn.kithmoot.service.credentialLifetimeFor(
            dev.forgesworn.kithmoot.service.BackgroundRingSettings(getApplication()).enabled(),
            dev.forgesworn.kithmoot.notifications.CallRingSettings(getApplication()).modeFor(roomId),
        )

    /** The saved identity for this room if there is one, else the signed-in account, else a key made here for this room. */
    private suspend fun primaryFor(roomId: String, now: Long): RoomIdentity = savedRooms.get(roomId)?.let { savedIdentity(it) }
        ?: accountSigner?.let { PrimaryIdentity.createWith(it, roomId, now + CREDENTIAL_TTL_SECONDS, now) }
        ?: PrimaryIdentity.create(roomId, now + CREDENTIAL_TTL_SECONDS, now)

    /** Anonymous rooms never take up an account signer or an existing identity. */
    private fun localPrimary(roomId: String, now: Long): PrimaryIdentity =
        PrimaryIdentity.create(roomId, now + CREDENTIAL_TTL_SECONDS, now)

    /** Onion invitations select the constrained carrier automatically; the explicit switch rejects clearnet input. */
    private fun anonymousFor(relays: List<String>): Boolean {
        val onionOnly = relays.isNotEmpty() && runCatching {
            TorOnlyRelayUrls.assertRoomTransport(relays, emptyList())
        }.isSuccess
        if (_start.value.anonymousMode) return TorOnlyRelayUrls.assertRoomTransport(relays, emptyList()).let { true }
        return onionOnly
    }

    /**
     * A start-screen act that needs the entry gate.
     *
     * True when it may go ahead. False leaves a reason on the start screen,
     * which is the screen the person is looking at: a refusal nobody can see
     * is the same to them as the app doing nothing at all.
     */
    private fun takeStartScreenGate(): Boolean {
        if (_stage.value != Stage.START) return false
        if (entering.tryAcquire()) return true
        _start.update { it.copy(busy = true, error = null, notice = FINISHING_LAST_ROOM) }
        viewModelScope.launch {
            // Nothing to carry out afterwards - these are settings changes, not
            // a room being opened - but the "still finishing" line must not be
            // left standing once it is no longer true.
            entering.awaitAcquire(ENTRY_GATE_WAIT_MS).also { if (it) entering.release() }
            _start.update { it.copy(busy = false, notice = null) }
        }
        return false
    }

    /** A room tap that is waiting for the last room to finish closing. */
    private class QueuedEnter(val label: String, val opening: String, val block: suspend () -> Unit, val diagnostic: DiagnosticEntry)

    /** Storage and network failures stay on the entry screen; parallel taps cannot open two sessions. */
    private fun enter(label: String = "That room", opening: String = "Opening the room…", guest: GuestAdmissionAttempt? = null,
        nodeAdmission: Boolean = false, diagnostic: DiagnosticEntry = DiagnosticEntry(label),
        waitForRoomList: Boolean = true, block: suspend () -> Unit) {
        diagnosticRetryFrom?.next = diagnostic
        // Another room tap or incoming link retires a delayed node admission.
        if (!nodeAdmission) cancelNodeJoin()
        val token = networkPolicy.token()
        val currentBlock: suspend () -> Unit = {
            if (waitForRoomList) start.first { !it.loadingRooms }
            if (!_start.value.storageError) {
                check(networkPolicy.token() == token) { NOSTR_MODE_REQUIRED }
                block()
            }
        }
        if (guest == null) { guestAdmissionGate.clear(); projectPreviewAccount = null }
        else if (!guestAdmissionGate.isCurrent(guest)) return
        // Whatever the person opens wins over reopening a parked room.
        parkedRoomId = null
        if (_stage.value != Stage.START) {
            // The person is in a room, so the room's own snackbar is where they
            // will see this. See KithMootApp's notice effect.
            note("Leave this room before opening another. The invitation will be waiting on the home screen.")
            Log.i(JOIN_LOG, "enter refused reason=already-in-a-room")
            return
        }
        armStopOpening()
        if (entering.tryAcquire()) {
            runEnter(opening, currentBlock, diagnostic)
            return
        }
        // The gate is held, and on this screen that is almost always the last
        // room still tearing down - a farewell over relays, an engine to
        // dispose, sockets to close. A tap dropped here is what "it takes a
        // couple of goes to rejoin" is made of, so it is never dropped.
        //
        // The LATEST tap wins. Somebody who taps a room, thinks better of it
        // and taps another is asking for the second one, and opening the first
        // would be worse than the silence this replaced.
        val startsTheWait = queuedEnter.offer(QueuedEnter(label, opening, currentBlock, diagnostic))
        _start.update { it.copy(busy = true, error = null, notice = waitingNotice(label)) }
        if (!startsTheWait) {
            Log.i(JOIN_LOG, "enter queued replaced an earlier waiting tap")
            return
        }
        Log.i(JOIN_LOG, "enter waiting reason=previous-room-still-closing")
        entryWait = viewModelScope.launch {
            var taken = false
            try {
                taken = entering.awaitAcquire(ENTRY_GATE_WAIT_MS)
                val latest = queuedEnter.take()
                if (!taken) {
                    Log.i(JOIN_LOG, "enter refused reason=previous-room-did-not-finish-closing")
                    disarmStopOpening()
                    _start.update {
                        it.copy(busy = false, notice = null, error = "The last room is still closing. Try that room again in a moment.")
                    }
                    return@launch
                }
                if (latest == null || _stage.value != Stage.START) {
                    entering.release()
                    taken = false
                    disarmStopOpening()
                    _start.update { it.copy(busy = false, notice = null) }
                    Log.i(JOIN_LOG, "enter dropped reason=nothing-left-to-open")
                    return@launch
                }
                _start.update { it.copy(notice = null) }
                taken = false
                runEnter(latest.opening, latest.block, latest.diagnostic)
            } catch (cancelled: CancellationException) {
                if (taken) entering.release()
                throw cancelled
            }
        }
    }

    /** Offer a way out of a room that is taking too long to open: a tester's
     *  old room sat on "Opening" until the app was killed. */
    private fun armStopOpening() {
        stopOpeningTimer?.cancel()
        // Finishing either way disarms this first, so firing means still waiting.
        stopOpeningTimer = viewModelScope.launch {
            delay(STOP_OPENING_AFTER_MS)
            _start.update { it.copy(canStopOpening = true) }
        }
    }

    private fun disarmStopOpening() {
        stopOpeningTimer?.cancel()
        stopOpeningTimer = null
        _start.update { it.copy(canStopOpening = false) }
    }

    /**
     * Stop and go back to your rooms. A room that will not open must never be
     * a reason to quit the app. The rooms come back at once; the entry
     * finishes cancelling behind them, still holding the entry gate, so a
     * room tapped straight away waits for it as it would for any last room.
     * A docked call belongs to the other instance and carries on.
     */
    fun stopOpening() {
        if (_stage.value != Stage.START) return
        if (guestAdmission.value != null) guestAdmissionGate.cancel()
        Log.i(JOIN_LOG, "enter stopped by the person")
        queuedEnter.take()
        entryWait?.cancel()
        entryWait = null
        entryJob?.cancel()
        entryJob = null
        disarmStopOpening()
        _start.update { it.copy(busy = false, notice = null, opening = null) }
    }

    /** "Finishing leaving the last room… Wednesday standup will open next." */
    private fun waitingNotice(label: String): String = "$FINISHING_LAST_ROOM $label will open next."

    /** The body of [enter], with the gate already held. */
    private fun runEnter(opening: String, block: suspend () -> Unit, attempt: DiagnosticEntry) {
        diagnosticEntry = attempt
        lastRoomEntryDiagnostic = null
        _start.update { it.copy(busy = true, error = null, opening = opening, offlineRoom = null) }
        val networkToken = networkPolicy.token()
        entryJob = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            var opened = false
            try {
                block()
                opened = session != null
                attempt.opened = opened
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                lastRoomEntryDiagnostic = roomEntryFailureDiagnostic(e)
                attempt.failure = entryDiagnostic(e)
                // A definitive local denial must close any read-only preview shown while opening.
                if (e is RoomStorageException || e is RoomRecoveryException) _start.update { it.copy(offlineRoom = null) }
                val oldJob = gate.withLock {
                    sessionScope?.coroutineContext?.get(Job).also { closeSession() }
                        .also { _room.value = RoomState(background = backgrounds.load()); _stage.value = Stage.START }
                }
                oldJob?.join()
                val pending = runCatching { NativeRoomCreation.open(getApplication(), savedRooms).use { it.pending() } }.getOrNull()
                if (pending != null) _start.update { it.copy(unfinishedNativeRoom = pending) }
                when (e) {
                    is RoomStorageException -> storageFailed()
                    else -> _start.update { it.copy(error = roomEntryFailureMessage(e)) }
                }
            } finally {
                releaseTorOnlyEntry()
                // Stopped by the person: whatever part of the room had opened
                // is closed again, never shown. See [stopOpening].
                val stopped = !isActive
                if (stopped) withContext(NonCancellable) {
                    val oldJob = gate.withLock {
                        sessionScope?.coroutineContext?.get(Job).also { closeSession() }
                            .also { _room.value = RoomState(background = backgrounds.load()) }
                    }
                    oldJob?.join()
                }
                // Publish room controls only once entry has released its guard.
                // Otherwise a fast Leave tap can be silently rejected. Keep the
                // unlock and UI transition on Main so a tap cannot interleave.
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    entering.release()
                    // A stopped entry already gave the screen back, and a room
                    // tapped since then owns its busy line and its timer.
                    if (!stopped) {
                        disarmStopOpening()
                        if (opened && session != null) {
                            _stage.value = Stage.ROOM
                            // Opened behind other apps: the wait to park starts now.
                            if (!appVisible && parkJob?.isActive != true) armPark()
                        }
                        _start.update { it.copy(busy = false, opening = null, offlineRoom = if (opened) null else it.offlineRoom) }
                    }
                }
            }
        }
        entryJob?.let { job -> networkPolicy.guardJob(networkToken, job); job.start() }
    }

    fun onJoinUrlChanged(value: String) {
        _start.value = _start.value.copy(joinUrl = value, error = null)
    }

    fun onRelaysChanged(value: String) {
        boxRelayRevision.incrementAndGet()
        _start.value = _start.value.copy(relays = value, relayChoices = emptyList(), error = null)
        // Keep the last valid network choice across process restarts. Partial
        // text being edited is not a replacement for working relay settings.
        if (runCatching { parseRelays(value) }.isSuccess) display.edit().putString("relaySettings", value).apply()
        act { runCatching { synchronized(boxPreferencesGate) { boxDiscovery.disableAll() } }.onFailure { note("Box checks could not be stopped in the saved preferences.") } }
    }

    fun accountRelayChoices(): List<RelayChoice> = relayChoicesFor(_start.value.relays, _start.value.relayChoices)

    private fun selectedReadRelays(urls: List<String>): Set<String> = urls.filter { url ->
        accountRelayChoices().firstOrNull { it.url.removeSuffix("/") == url.removeSuffix("/") }?.read != false
    }.toSet()
    private fun selectedWriteRelays(urls: List<String>): Set<String> = urls.filter { url ->
        accountRelayChoices().firstOrNull { it.url.removeSuffix("/") == url.removeSuffix("/") }?.write != false
    }.toSet()

    fun saveAccountRelays(choices: List<RelayChoice>): String? {
        if (_stage.value != Stage.START || _start.value.busy || _start.value.signingIn) return "Leave the room before changing relay connections."
        val clean = try { RelaySelection.validate(choices) } catch (e: Exception) { return e.message ?: "Check the relay addresses." }
        val entries = relayChoiceEntries(accountSigner?.pubkey, clean)
        val relays = enabledRelayText(clean)
        if (!display.edit().also { editor -> entries.forEach { (key, value) -> editor.putString(key, value) } }.commit()) return "Relay settings could not be saved."
        roomRelayAccountConsent.retain(clean.filter { it.read || it.write }.map { it.url }.toSet())
        _start.update { it.copy(relays = relays, relayChoices = clean, relayHealth = emptyMap(), roomRelayAuthentication = roomRelayAccountConsent.urls()) }
        boxRelayRevision.incrementAndGet()
        if (networkPolicy.allowsNostr) { refreshRoomBookmarks(); refreshSharedProjects(); refreshSignetContacts() }
        return null
    }

    fun setRoomRelayAuthentication(url: String, expectedEpoch: Long, enabled: Boolean): String? {
        if (_stage.value != Stage.START || session != null || _start.value.busy || _start.value.signingIn || _start.value.anonymousMode)
            return "Leave the room before changing relay authentication."
        if (accountSession == null || _start.value.account == null) return "Sign in to choose a relay authentication identity."
        val applied = accountRelayChoices().firstOrNull { it.url.removeSuffix("/") == url.removeSuffix("/") && (it.read || it.write) }
            ?: return "Save and enable this relay first."
        return try {
            roomRelayAccountConsent.change(expectedEpoch, applied.url, enabled)
            _start.update { it.copy(roomRelayAuthentication = roomRelayAccountConsent.urls()) }
            null
        } catch (e: IllegalStateException) { e.message }
    }

    private fun roomRelayAccountPermitted(participant: String, url: String): Boolean {
        val owner = borrowedAccountOwner?.takeIf { it.accountSession === accountSession } ?: this
        return owner.accountSession?.signer?.pubkey == participant && owner.roomRelayAccountConsent.permits(accountSession, url)
    }

    private suspend fun <T> withAccountRelayPool(actor: ParticipantSigner, action: suspend (RelayPool) -> T): T {
        networkPolicy.requireNostr()
        val scope = CoroutineScope(kotlin.coroutines.coroutineContext)
        val urls = accountRelayChoices().filter { it.read || it.write }.map { it.url }
        val pool = RelayPool(urls, ordinaryRelaySockets(), scope, readRelays = selectedReadRelays(urls), writeRelays = selectedWriteRelays(urls))
        pool.start()
        val observer = scope.launch { pool.health.collect { health ->
            if (accountSigner === actor) reportRelayHealth("profile", health)
        } }
        try { return action(pool) } finally { observer.cancel(); pool.stop()
            if (accountSigner === actor) reportRelayHealth("profile", pool.health.value) }
    }

    /**
     * One look at the account's own kind [kind] list, on its read relays and the public profile
     * relays the privacy notice names, and nowhere else. Read-only: this pool never publishes.
     * Never throws except on cancellation; anything that goes wrong is [ListLookup.Unknown].
     */
    private suspend fun lookUpOwnList(actor: ParticipantSigner, kind: Int, patient: Boolean = false): ListLookup {
        try {
            networkPolicy.requireNostr()
            val urls = (accountRelayChoices().filter { it.read }.map { it.url } + PROFILE_RELAYS)
                .mapNotNull { runCatching { canonicalRoomRelayUrl(it) }.getOrNull() }.distinct()
            if (urls.isEmpty()) return ListLookup.Unknown("no read relay is selected")
            val pool = RelayPool(urls, ordinaryRelaySockets(), CoroutineScope(kotlin.coroutines.coroutineContext),
                readRelays = urls.toSet(), writeRelays = emptySet())
            pool.start()
            try {
                val evidence = pool.queryWithEvidence(listOf(Filter(kinds = listOf(kind), authors = listOf(actor.pubkey), limit = 1)),
                    if (patient) OWN_LIST_PATIENT_MS else OWN_LIST_LOOKUP_MS, if (patient) OWN_LIST_PATIENT_CONNECT_MS else OWN_LIST_CONNECT_MS)
                return classifyList(kind, actor.pubkey, epochSeconds(), evidence)
            } finally { pool.stop() }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { return ListLookup.Unknown(e.message ?: "the lookup failed") }
    }

    /** Read current signed metadata before offering an editor, so unknown fields survive. */
    fun loadEditableProfile() {
        if (!nostrActionAllowed()) return
        val networkToken = networkPolicy.token()
        val actor = accountSigner ?: return
        if (_start.value.profileBusy) return
        _start.update { it.copy(profileBusy = true, profileMessage = null, profileMetadata = null, profileBaseTags = emptyList()) }
        launchAccountNetwork(networkToken) launch@ {
            try {
                networkPolicy.requireCurrent(networkToken)
                val known = _start.value.account?.profile?.let { it.createdAt to it.eventId }
                val result = resolveProfileBase(known) { patient -> lookUpOwnList(actor, 0, patient) }
                if (accountSigner !== actor) return@launch
                when (result) {
                    is ProfileBaseResult.Ready -> _start.update { it.copy(profileMetadata = result.base.metadata, profileBaseId = result.base.eventId,
                        profileBaseAt = result.base.createdAt, profileBaseTags = result.base.tags) }
                    is ProfileBaseResult.Refused -> _start.update { it.copy(profileMessage = result.message) }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (accountSigner === actor) _start.update { it.copy(profileMessage = PROFILE_NOT_CONFIRMED) } }
            finally { if (accountSigner === actor) _start.update { it.copy(profileBusy = false) } }
        }
    }

    fun publishProfile(values: Map<String, String>) {
        if (!nostrActionAllowed()) return
        val networkToken = networkPolicy.token()
        AccountWriteHold.process.personActed()
        val actor = accountSigner ?: return
        val base = _start.value.profileMetadata ?: return
        if (_start.value.profileBusy) return
        val content = try { ProfileMetadata.edit(base, values).toString() }
        catch (e: Exception) { _start.update { it.copy(profileMessage = e.message ?: "Check the profile fields.") }; return }
        val baseId = _start.value.profileBaseId
        val baseAt = _start.value.profileBaseAt
        val tags = _start.value.profileBaseTags
        _start.update { it.copy(profileBusy = true, profileMessage = null) }
        launchAccountNetwork(networkToken) launch@ {
            try {
                networkPolicy.requireCurrent(networkToken)
                val previousPending = pendingProfile?.takeIf { it.pubkey == actor.pubkey && it.content == content && it.tags == tags }
                // Looked at again now, not trusted from when the editor opened: unknown signs nothing.
                val refusal = profilePublishRefusal(lookUpOwnList(actor, 0, patient = true), baseId, pendingProfile?.id)
                if (refusal != null) { if (accountSigner === actor) _start.update { it.copy(profileMessage = refusal) }; return@launch }
                networkPolicy.requireCurrent(networkToken)
                check(accountSigner === actor) { "The account changed." }
                withAccountRelayPool(actor) { pool ->
                    val at = maxOf(epochSeconds(), baseAt + 1)
                    val event = previousPending ?: checkedSignedEvent(actor.sign(0, at, tags, content), actor.pubkey, 0, at, tags, content)
                    networkPolicy.requireCurrent(networkToken)
                    check(accountSigner === actor) { "The account changed." }
                    pendingProfile = event
                    check(pool.publishConfirmed(event)) { "No write relay accepted the profile. Retry to send the same signed update." }
                    if (accountSigner !== actor) return@withAccountRelayPool
                    pendingProfile = null
                    val profile = decodePublicProfile(event, setOf(actor.pubkey), epochSeconds())
                    _start.update { it.copy(profileMetadata = kotlinx.serialization.json.Json.parseToJsonElement(content).jsonObject,
                        profileBaseId = event.id, profileBaseAt = event.createdAt, account = it.account?.copy(profile = profile),
                        profileMessage = "Profile accepted by a write relay. Other clients may take time to refresh.") }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (accountSigner === actor) _start.update { it.copy(profileMessage = e.message ?: "Profile publication was not confirmed. Check your signer and write relays, then retry.") } }
            finally { if (accountSigner === actor) _start.update { it.copy(profileBusy = false) } }
        }
    }

    /** Look up the account's own DM relay list before offering an editor. A lookup that did not
     *  settle is a failure, shown with Retry and no Save, never an empty list. */
    fun loadDmRelays() {
        if (!nostrActionAllowed()) return
        val networkToken = networkPolicy.token()
        val actor = accountSigner ?: return
        if (_start.value.profileBusy) return
        _start.update { it.copy(profileBusy = true, profileMessage = null, dmRelays = null, dmRelaysFailed = false,
            dmRelayOtherTags = emptyList(), dmRelayBaseAt = 0) }
        launchAccountNetwork(networkToken) launch@ {
            try {
                networkPolicy.requireCurrent(networkToken)
                val load = dmRelayLoad(lookUpOwnList(actor, KIND_DM_RELAYS, patient = true))
                if (accountSigner === actor) _start.update {
                    when (load) {
                        is DmRelayLoad.Loaded -> it.copy(dmRelays = load.relays, dmRelayOtherTags = load.otherTags,
                            dmRelayBaseAt = load.createdAt, dmRelaysFailed = false, profileMessage = null)
                        DmRelayLoad.Failed -> it.copy(dmRelays = null, dmRelaysFailed = true, profileMessage = DM_RELAYS_NOT_LOADED)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (accountSigner === actor) _start.update { it.copy(dmRelays = null, dmRelaysFailed = true, profileMessage = DM_RELAYS_NOT_LOADED) }
            } finally {
                if (accountSigner === actor) _start.update { it.copy(profileBusy = false) }
            }
        }
    }

    /** Publish the account's DM relay list: where private conversations
     *  started with this person, and by them, are kept from now on. */
    fun publishDmRelays(relays: List<String>) {
        if (!nostrActionAllowed()) return
        val networkToken = networkPolicy.token()
        AccountWriteHold.process.personActed()
        val actor = accountSigner ?: return
        if (_start.value.profileBusy) return
        // Only over a list that was looked up: empty means confirmed none, null means not known.
        if (!dmRelaysCanSave(_start.value.dmRelays, busy = false)) {
            _start.update { it.copy(profileMessage = DM_RELAYS_NOT_LOADED) }; return
        }
        val otherTags = _start.value.dmRelayOtherTags
        val baseAt = _start.value.dmRelayBaseAt
        val tags = try { mergedDmRelayTags(relays, otherTags) } catch (e: IllegalArgumentException) {
            _start.update { it.copy(profileMessage = "Not saved: ${e.message}.") }; return
        }
        _start.update { it.copy(profileBusy = true, profileMessage = null) }
        launchAccountNetwork(networkToken) launch@ {
            try {
                networkPolicy.requireCurrent(networkToken)
                val urls = (accountRelayChoices().filter { it.write }.map { it.url } + PROFILE_RELAYS + tags.filter { it[0] == "relay" }.map { it[1] })
                    .mapNotNull { runCatching { canonicalRoomRelayUrl(it) }.getOrNull() }.distinct()
                val pool = RelayPool(urls, ordinaryRelaySockets(), CoroutineScope(kotlin.coroutines.coroutineContext))
                pool.start()
                try {
                    val at = maxOf(epochSeconds(), baseAt + 1)
                    val event = checkedSignedEvent(actor.sign(KIND_DM_RELAYS, at, tags, ""), actor.pubkey, KIND_DM_RELAYS, at, tags, "")
                    networkPolicy.requireCurrent(networkToken)
                    check(accountSigner === actor) { "The account changed." }
                    check(pool.publishConfirmed(event))
                    if (accountSigner === actor) _start.update { it.copy(dmRelays = tags.filter { tag -> tag[0] == "relay" }.map { tag -> tag[1] },
                        dmRelayBaseAt = at, profileMessage = "Your Nostr inbox relays were published.") }
                    if (accountSigner === actor && peopleNostrEnabled(actor.pubkey)) refreshPeopleNostr()
                } finally { pool.stop() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (accountSigner === actor) _start.update { it.copy(profileMessage = "Not saved: no relay accepted the list. Check your signer and connection, then retry.") } }
            finally { if (accountSigner === actor) _start.update { it.copy(profileBusy = false) } }
        }
    }

    /** First step of publishing the public relay list: look at what is published now. The dialog
     *  opens only when that is known; otherwise Settings says it could not check, with Retry. */
    fun checkAccountRelayList() {
        if (!nostrActionAllowed()) return
        val networkToken = networkPolicy.token()
        val actor = accountSigner ?: return
        if (_start.value.profileBusy) return
        if (try { RelaySelection.tags(accountRelayChoices()); false } catch (_: Exception) { true }) return
        _start.update { it.copy(profileBusy = true, profileMessage = null, relayListCheck = RelayListCheck.Checking) }
        launchAccountNetwork(networkToken) launch@ {
            var next: RelayListCheck = RelayListCheck.Failed
            try {
                networkPolicy.requireCurrent(networkToken)
                next = when (val found = lookUpOwnList(actor, 10002, patient = true)) {
                    is ListLookup.Unknown -> RelayListCheck.Failed
                    ListLookup.Absent -> RelayListCheck.Ready(null)
                    is ListLookup.Found -> RelayListCheck.Ready(publishedRelayList(found.event))
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { next = RelayListCheck.Failed }
            finally { if (accountSigner === actor) _start.update { it.copy(profileBusy = false, relayListCheck = next) } }
        }
    }

    fun dismissAccountRelayListCheck() { _start.update { it.copy(relayListCheck = RelayListCheck.Idle) } }

    /** Confirmed in the dialog: publish over exactly the list that was shown. It is looked at again
     *  first, and nothing is signed unless it is still that list. */
    fun publishAccountRelayList() {
        if (!nostrActionAllowed()) return
        val networkToken = networkPolicy.token()
        AccountWriteHold.process.personActed()
        val actor = accountSigner ?: return
        if (_start.value.profileBusy) return
        val ready = _start.value.relayListCheck as? RelayListCheck.Ready ?: return
        val choices = accountRelayChoices()
        if (try { RelaySelection.tags(choices); false } catch (_: Exception) { true }) return
        _start.update { it.copy(profileBusy = true, profileMessage = null, relayListCheck = RelayListCheck.Idle) }
        launchAccountNetwork(networkToken) launch@ {
            try {
                networkPolicy.requireCurrent(networkToken)
                withAccountRelayPool(actor) { pool ->
                    val outcome = publishRelayList(choices, ready.published, pendingRelayList?.takeIf { it.pubkey == actor.pubkey }, ::epochSeconds,
                        lookup = { lookUpOwnList(actor, 10002, patient = true) },
                        sign = { tags, at ->
                            networkPolicy.requireCurrent(networkToken)
                            check(accountSigner === actor) { "The account changed." }
                            checkedSignedEvent(actor.sign(10002, at, tags, ""), actor.pubkey, 10002, at, tags, "")
                        },
                        remember = { event -> networkPolicy.requireCurrent(networkToken); check(accountSigner === actor); pendingRelayList = event },
                        send = { event -> pool.publishConfirmed(event) })
                    if (accountSigner !== actor) return@withAccountRelayPool
                    val message = when (outcome) {
                        is RelayListOutcome.Published -> { pendingRelayList = null; "Public relay list accepted by a write relay." }
                        RelayListOutcome.Unchecked -> RELAY_LIST_NOT_CHECKED
                        RelayListOutcome.Changed -> "Your published relay list changed since it was checked. Nothing was sent. Check it again before replacing it."
                        RelayListOutcome.NotAccepted -> "Relay-list publication was not confirmed. Check your signer and write relays."
                    }
                    _start.update { it.copy(profileMessage = message) }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (accountSigner === actor) _start.update { it.copy(profileMessage = "Relay-list publication was not confirmed. Check your signer and write relays.") } }
            finally { if (accountSigner === actor) _start.update { it.copy(profileBusy = false) } }
        }
    }

    fun onAnonymousModeChanged(value: Boolean) {
        _start.update { it.copy(anonymousMode = value, error = null) }
    }

    fun onPersistentGroupChanged(value: Boolean) {
        _start.update { it.copy(persistentGroup = value, error = null) }
    }

    fun onConferenceLengthChanged(value: ConferenceLength) {
        _start.update { it.copy(conferenceLength = value, error = null) }
    }

    fun onRoomDurationChanged(value: Int) {
        _start.update { it.copy(roomDurationSeconds = value.coerceIn(0, 30 * 86400), error = null) }
    }

    fun onRoomDestructChanged(value: Boolean) {
        _start.update { it.copy(roomDestruct = value, error = null) }
    }

    /**
     * Opens a room.
     *
     * All of it runs off the main thread. Making a participant key, minting a
     * credential and announcing are a key generation, two signatures and a
     * NIP-44 encryption, and the first of them loads libsecp256k1 - which on a
     * cold, busy device is comfortably long enough for the platform to call the
     * application unresponsive.
     */
    fun startRoom(mode: NewRoomCallMode = NewRoomCallMode.OPEN) {
        if (!nostrActionAllowed()) return
        val actor = accountSigner
        if (actor == null || _start.value.anonymousMode) { startRelayRoom(mode); return }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pair = nodeStore.pair(actor.pubkey)
                if (accountSigner !== actor) return@launch
                if (pair == null) { startRelayRoom(mode); return@launch }
                val pending = nodeStore.recoverableCreations(actor.pubkey).firstOrNull { savedRooms.get(it.node.room) == null && it.node.origin == pair.origin && it.node.serviceKey == pair.serviceKey }
                val pendingMode = when {
                    pending?.pendingLiveAudio == true -> NewRoomCallMode.LIVE_AUDIO
                    pending?.pendingModerationAt != null -> NewRoomCallMode.MODERATED
                    else -> NewRoomCallMode.OPEN
                }
                val groups = if (pending != null) emptyList() else try {
                    val saved = NodeVeilGroups.android(getApplication<Application>(), pair).read()
                    saved.mapNotNull { group ->
                        val members = NodeVeilGroups.members(saved, group.id)
                        if (members.size in NodeVeilPolicy.memberCount) NodeVeilChoice(group.id, group.name, members) else null
                    }
                } catch (_: Exception) {
                    showNotice("The saved Veil groups could not be read. Check Settings before starting a Veil room.")
                    emptyList()
                }
                if (accountSigner !== actor) return@launch
                _nodeHostChoice.value = dev.forgesworn.kithmoot.node.NodeHostChoice(pair.origin, pending?.node?.room, mode, pendingMode,
                    finite = _start.value.conferenceLength != ConferenceLength.NEVER, groups = groups)
            } catch (_: Exception) { _start.update { it.copy(error = "The saved node pairing could not be read. Check Settings › Calls › Your KithMoot node.") } }
        }
    }

    private fun startRelayRoom(mode: NewRoomCallMode) {
        if (!nostrActionAllowed()) return
        val anonymous = _start.value.anonymousMode
        val relays = try {
            val parsed = parseRelays(_start.value.relays)
            if (anonymous) TorOnlyRelayUrls.assertRoomTransport(parsed, emptyList()) else parsed
        } catch (error: IllegalArgumentException) {
            _start.value = _start.value.copy(error = error.message ?: "Anonymous rooms need onion relays.")
            return
        }
        if (relays.isEmpty()) {
            _start.value = _start.value.copy(error = "Name at least one relay.")
            return
        }
        val name = _start.value.roomName
        val length = _start.value.conferenceLength
        val durationSeconds = _start.value.roomDurationSeconds
        if (length == ConferenceLength.CUSTOM && durationSeconds < 60) {
            _start.update { it.copy(error = "Choose at least one minute for the room lifetime.") }
            return
        }
        val destructChoice = _start.value.roomDestruct
        enter(label = name.takeIf { it.isNotBlank() } ?: "The new room",
            opening = "Starting ${name.takeIf { it.isNotBlank() } ?: "the room"}…") {
            if (anonymous) holdForTorOnlyEntry()
            val secret = Entropy.bytes(32)
            val invitationHost = createRoomInvitation(persistent = true)
            val invitation = InvitationPayload(invitationHost.invitation, relays, null)
            val derived = deriveRoom(secret)
            val at = epochSeconds()
            val primary = (if (!anonymous) accountSigner?.let { PrimaryIdentity.createWith(it, derived.roomId, at + CREDENTIAL_TTL_SECONDS, at) } else null)
                ?: PrimaryIdentity.create(
                    roomId = derived.roomId,
                    expiresAt = at + CREDENTIAL_TTL_SECONDS,
                    createdAt = at,
                )
            // A conference room ends at a fixed time; only a group room can.
            val ends = length.endsFrom(at, durationSeconds)
            // The room's own relays: the ones this device both reads and
            // writes, fixed now and named in the signed invitation, so every
            // member uses them whatever else they use.
            val roomRelays = if (anonymous) emptyList() else invitationRelaysFrom(relays.filter { it in selectedReadRelays(relays) && it in selectedWriteRelays(relays) })
            // Self-destruct rides beside the end, inside the invitation's encryption.
            val destruct = ends != null && destructChoice
            publishGroup(invitationHost, secret, relays, anonymous, ends, roomRelays, destruct)
            open(
                derived = derived,
                secret = secret,
                relays = relays,
                who = primary,
                secondary = false,
                joinUrl = encodeInvitationUrl(selectedWebApp.joinBase, invitation.invitation, relays, invitation.policy),
                invitation = invitation,
                invitationHost = invitationHost,
                policy = invitation.policy,
                localName = name,
                anonymous = anonymous,
                ends = ends,
                roomRelays = roomRelays,
                roomRelaysSigned = true,
                destruct = destruct,
                initialCallMode = if (anonymous) NewRoomCallMode.OPEN else mode,
            )
        }
    }

    /** A local chat host; the independent journal keeps the sole root signer. */
    fun startNearbyRoom(route: RoomRoute) {
        val chosen = _start.value
        enter(label = "The nearby room", opening = "Starting the nearby room…") {
            require(route.nearby)
            check(appVisible && !chosen.anonymousMode && !chatOnly && callRoomId == null) {
                "Keep KithMoot on screen and finish the call or leave Tor-only mode before starting nearby."
            }
            check(chosen.conferenceLength == ConferenceLength.NEVER) { "Nearby hosting currently needs a room with no fixed end." }
            val relays = if (route.internet) parseRelays(chosen.relays)
                .map(::canonicalRoomRelayUrl).map(::canonicalRelayUrl).distinct().sorted() else emptyList()
            require(!route.internet || relays.size in 1..MAX_INVITATION_RELAYS && relays.all(::isSafeRoomRelayUrl)) {
                "Choose one to $MAX_INVITATION_RELAYS encrypted room relays."
            }
            val at = epochSeconds()
            val creation = NativeKeeperCreation.fresh(at, roomRelays = relays.takeIf { route.internet })
            try {
                val base = creation.roomSecret()
                val invitation = creation.invitation()
                try {
                    val who = PrimaryIdentity.create(creation.room, at + CREDENTIAL_TTL_SECONDS, at)
                    val url = encodeInvitationUrl(selectedWebApp.joinBase, invitation, relays)
                    val draft = SavedRoom.create(base, who, url, relays, chosen.roomName, at,
                        host = null, authority = creation.authority, route = route)
                    val saved = NativeRoomCreation.open(getApplication(), savedRooms).use { it.begin(creation, draft, who.credential) }
                    _start.update { it.copy(savedRooms = savedRoomSummaries(), unfinishedNativeRoom = null) }
                    openSaved(saved)
                } finally { base.fill(0); invitation.bearer.fill(0) }
            } finally { creation.close() }
        }
    }

    fun recoverNativeRoomCreation() {
        enter(label = "The unfinished room", opening = "Recovering the unfinished room…") {
            val saved = NativeRoomCreation.open(getApplication(), savedRooms).use { it.recover() }
                ?: throw RoomRecoveryException("There is no unfinished room to recover.")
            _start.update { it.copy(savedRooms = savedRoomSummaries(), unfinishedNativeRoom = null,
                notice = "Room recovered. Open it when you are ready.") }
        }
    }

    /** Read only the verified directory owned by this instance's current account. */
    private fun projectInvitationState(): StartState {
        val state = _start.value
        val directory = sharedProjects ?: borrowedAccountOwner?.takeIf {
            it.accountSession === accountSession && it._start.value.account?.pubkey == state.account?.pubkey
        }?.sharedProjects
        return state.copy(projects = directory?.state?.value?.takeIf {
            directory.identity == state.account?.pubkey && directory.identity == accountSigner?.pubkey
        } ?: ProjectAccountSnapshot())
    }

    private val _weeklyInvitation = MutableStateFlow<WeeklyMeeting.Invitation?>(null)
    internal val weeklyInvitation = _weeklyInvitation.asStateFlow()
    internal fun closeWeeklyInvitation() { _weeklyInvitation.value = null }

    /** Joins from a pasted or tapped link. The one entry point for both. */
    fun joinFromUrl(raw: String) {
        val url = raw.trim()
        closeWeeklyInvitation()
        if (WeeklyMeeting.isWeeklyLink(url)) {
            val meeting = WeeklyMeeting.read(url, epochSeconds())
            _start.update { it.copy(joinUrl = "") }
            if (meeting != null) _weeklyInvitation.value = meeting
            else showNotice("This weekly invitation could not be opened. Ask the host for the complete link.")
            return
        }
        if (url.isNotEmpty()) cancelNodeJoin()
        val linkNow = epochSeconds()
        diagnosticEntry = null
        dev.forgesworn.kithmoot.protocol.NodeRooms.parseLink(url, linkNow)?.let { node ->
            _start.update { it.copy(joinUrl = "") }
            // A short link is kept in its long form, which every release reads;
            // one that came in on another scheme is kept on this app's own base.
            val kept = dev.forgesworn.kithmoot.protocol.NodeRooms.longLink(dev.forgesworn.kithmoot.ui.start.onJoinPage(url), linkNow)
                ?: runCatching { dev.forgesworn.kithmoot.protocol.NodeRooms.encodeLink(selectedWebApp.joinBase, node.wire, linkNow) }.getOrNull() ?: url
            offerNodeRoom(dev.forgesworn.kithmoot.node.NodeJoinView(node, kept))
            return
        }
        val inspected = dev.forgesworn.kithmoot.protocol.NodeRooms.inspectLink(url, linkNow)
        nodeRoomLinkWords(inspected) {
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it * 1000))
        }?.let { words ->
            diagnosticEntry = DiagnosticEntry("Room invitation", retry = { joinFromUrl(url) }).apply {
                failure = if (inspected is dev.forgesworn.kithmoot.protocol.NodeRoomLinkState.Early)
                    DiagnosticFinding(DiagnosticStage.INVITATION, DiagnosticOutcome.PROBLEM, DiagnosticCode.DEVICE_CLOCK_BEHIND,
                        "This phone’s clock is earlier than the invitation.", "Set date and time to update automatically, then retry.",
                        DiagnosticAction.RETRY_ROOM)
                else DiagnosticFinding(DiagnosticStage.INVITATION, DiagnosticOutcome.PROBLEM, DiagnosticCode.INVITATION_EXPIRED,
                    "The room in this invitation has ended.", "Ask the room owner for an invitation to the current room.")
            }
            diagnosticRetryFrom?.next = diagnosticEntry
            // In a room, the room's own snackbar is where this is seen.
            if (_stage.value != Stage.START) { _start.update { it.copy(joinUrl = "") }; note(words) }
            else _start.update { it.copy(joinUrl = "", error = words, notice = null) }
            return
        }
        if (url.substringAfter('#', "").startsWith("kithmoot-node=")) {
            try { nodeSettingsController.offer(dev.forgesworn.kithmoot.node.NodePairLink.parse(url, epochSeconds())) }
            catch (_: Exception) { showNotice("This node pairing link is unavailable. Open your node and pair again.") }
            _start.update { it.copy(joinUrl = "") }
            return
        }
        if (url.substringAfter('#', "").startsWith("spry=")) {
            try { _spryPairingRequest.value = dev.forgesworn.kithmoot.media.SpryPairLink.parse(url) }
            catch (_: Exception) { showNotice("This Spry link has expired. Open Spry on your node and pair again.") }
            _start.update { it.copy(joinUrl = "") }
            return
        }
        if (url.isEmpty()) {
            diagnosticEntry = DiagnosticEntry("Room invitation").apply {
                failure = DiagnosticFinding(DiagnosticStage.INVITATION, DiagnosticOutcome.PROBLEM, DiagnosticCode.INVITATION_MISSING,
                    "There is no invite link in the field.", "Paste the full invitation the room owner sent you.")
            }
            _start.value = _start.value.copy(error = "Paste a join link first.")
            return
        }
        val preview = guestAdmission.value
        if (preview != null && _start.value.joinUrl == url && _start.value.busy) return
        val payload = runCatching { decodeInvitationUrl(url) }.getOrNull()
        val state = _start.value
        val saved = if (payload == null) null else runCatching { savedRooms.findInvitation(url) }.getOrNull()
            ?.takeUnless(::rotatedRoomNeedsApproval)
        val prior = saved ?: payload?.invitation?.ownerApprovedRoom?.let { room -> runCatching { savedRooms.get(room) }.getOrNull() }
        val privateEntry = payload?.let {
            val relays = it.relays.ifEmpty { parseRelays(state.relays).ifEmpty { DEFAULT_RELAYS } }
            runCatching { anonymousFor(relays) }.getOrDefault(true)
        } ?: state.anonymousMode
        val projectReview = if (privateEntry) null else projectInvitationReview(url, projectInvitationState())
        val persona = state.account.takeUnless { privateEntry || saved?.anonymous == true }
        val savedPersona = prior?.takeIf { it.viaAccount && !it.ended(linkNow) && !it.retired }?.participant
        val personaReview = persona != null && (savedPersona != null && savedPersona != persona.pubkey ||
            state.personas.size > 1 && (saved == null || savedPersona != null))
        if (_stage.value == Stage.START && payload != null && decodeInvitationPairingLink(url) == null &&
            (personaReview || saved == null && (!payload.invitation.persistent || projectReview != null))) {
            guestAdmissionGate.clear()
            if (_start.value.busy) stopOpening()
            _start.update { it.copy(joinUrl = url, error = null, notice = null) }
            projectPreviewAccount = if (projectReview == null) null else accountSession
            guestAdmissionGate.prepare(url, projectReview?.roomName ?: prior?.name ?: payload.name?.take(120).orEmpty(),
                projectReview?.name ?: persona?.shownName.orEmpty(), projectReview, persona = persona?.pubkey,
                savedPersona = savedPersona, opensDirectly = payload.invitation.persistent || saved != null,
                hostApproves = payload.invitation.ownerApprovedRoom != null)
            return
        }
        guestAdmissionGate.clear()
        projectPreviewAccount = null
        val roomName = payload?.name?.take(120)?.takeIf { it.isNotBlank() }
        enter(label = "The invitation", opening = InvitationWords.opening(roomName),
            diagnostic = DiagnosticEntry(roomName ?: "Room invitation", retry = { joinFromUrl(url) })) {
            join(url)
        }
    }

    fun onGuestAdmissionNameChanged(name: String) { guestAdmissionGate.editName(name) }

    fun requestGuestAdmission() {
        if (_stage.value != Stage.START || _start.value.signingIn) return
        val attempt = guestAdmissionGate.request() ?: return
        enter(label = "The invitation", opening = if (attempt.opensDirectly) "Opening your room…" else "Sending your request…", guest = attempt,
            diagnostic = DiagnosticEntry(guestAdmission.value?.roomName?.takeIf { it.isNotBlank() } ?: "Room invitation",
                retry = { retryGuestAdmission(); requestGuestAdmission() })) {
            try {
                ensureGuestAdmissionCurrent(attempt)
                join(attempt.url, attempt)
                if (session != null && guestAdmissionGate.finish(attempt)) projectPreviewAccount = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                guestAdmissionGate.phase(attempt, GuestAdmissionPhase.UNAVAILABLE, roomEntryFailureMessage(error))
                throw error
            }
        }
    }

    fun cancelGuestAdmission() {
        if (_stage.value != Stage.START) return
        guestAdmissionGate.cancel()
        projectPreviewAccount = null
        if (_start.value.busy) stopOpening()
    }

    fun closeGuestAdmission() {
        cancelGuestAdmission()
        guestAdmissionGate.clear()
        projectPreviewAccount = null
    }

    fun retryGuestAdmission() {
        if (_start.value.busy) return
        guestAdmission.value?.projectInvitation?.let { review ->
            if (!projectInvitationReviewStillMatches(review, _start.value.joinUrl, projectInvitationState())) {
                guestAdmissionGate.unavailable("The reviewed account or project changed. Close this invitation and choose it again with the intended account.")
                return
            }
            projectPreviewAccount = accountSession
        }
        guestAdmissionGate.retry()
    }

    private suspend fun ensureGuestAdmissionCurrent(attempt: GuestAdmissionAttempt?) {
        currentCoroutineContext().ensureActive()
        if (attempt != null && !guestAdmissionGate.isCurrent(attempt)) throw CancellationException("Guest entry cancelled")
        if (attempt?.persona?.let { it != accountSession?.account?.pubkey || _start.value.anonymousMode } == true) {
            guestAdmissionGate.phase(attempt, GuestAdmissionPhase.UNAVAILABLE, "The persona changed. Close this invitation and review it again.")
            throw CancellationException("Invitation persona changed")
        }
        attempt?.projectInvitation?.let { review ->
            if (accountSession == null || accountSession !== projectPreviewAccount ||
                !projectInvitationReviewStillMatches(review, attempt.url, projectInvitationState())) {
                guestAdmissionGate.phase(attempt, GuestAdmissionPhase.UNAVAILABLE,
                    "The reviewed account or project changed. Review this invitation again before opening the room.")
                throw CancellationException("Project invitation review changed")
            }
        }
    }

    /** Explicit nearby/local-identity choice; both stages keep the selected owner. */
    fun joinNearbyFromUrl(rawUrl: String, descriptor: String, route: RoomRoute = RoomRoute.NEARBY) {
        val url = rawUrl.trim()
        enter(label = "The nearby invitation", opening = "Waiting for the nearby room keeper…") {
            require(route.nearby) { "Choose Nearby only or Nearby + Internet for this entry." }
            check(!_start.value.anonymousMode && !chatOnly && callRoomId == null) { "Finish the call or leave anonymous mode before joining nearby." }
            check(appVisible) { "Keep KithMoot on screen while joining nearby." }
            val payload = requireNotNull(decodeInvitationUrl(url)) { "Nearby joining needs a persistent room invitation." }
            check(payload.invitation.persistent && decodeInvitationPairingLink(url) == null) { "Nearby joining needs a persistent invitation, not a device pairing link." }
            check(payload.policy?.quiet != true && ((payload.policy?.tier ?: KindredTier.OPEN) == KindredTier.OPEN)) { "This room's policy is not supported for nearby joining." }
            val context = requireNotNull(decodeLivePersistentDescriptor(descriptor.trim(), payload.invitation)) { "The nearby code does not match this invitation." }
            check(savedRooms.get(context.roomId) == null) { "This room is already saved. Choose its connection in the Connection menu." }
            check(linkConsents.all().none { it.roomId == context.roomId }) { "Disconnect this room's Bothy before joining nearby." }
            val selectedRelays = if (route.internet) {
                if (payload.relays.size !in 1..MAX_INVITATION_RELAYS) throw RoomRecoveryException(
                    "Nearby + Internet needs one to $MAX_INVITATION_RELAYS relays in this invitation.")
                if (!payload.relays.all(::isSafeRoomRelayUrl)) throw RoomRecoveryException(
                    "Use encrypted wss:// room relays; ws:// is allowed only on localhost.")
                payload.relays.map(::canonicalRelayUrl).distinct()
            } else emptyList()
            val oldJob = gate.withLock { sessionScope?.coroutineContext?.get(Job).also { closeSession() } }
            oldJob?.join(); closingNearby?.awaitClosed(); closingNearby = null
            val deviceKey = Entropy.bytes(32)
            var owner: RoomNearbyOwner? = null
            var mesh: RoomMeshTransport? = null
            var relay: RelayPool? = null
            val routeScope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
            var who: PrimaryIdentity? = null
            var participantKey: ByteArray? = null
            var admittedSecret: ByteArray? = null
            var committed = false
            freshNearbyOpening = true
            try {
                val discovery = RoomNearbyDiscovery.scope(context.roomId)
                owner = roomNearbyOwnership.open(RoomBleConfig(discovery, Entropy.bytes(32).toHex(), RoomNearbyDiscovery.serviceUuid(discovery))) {
                    nearbyLinkFactory(getApplication())
                }
                check(appVisible) { "KithMoot left the foreground while Bluetooth was starting." }
                val entryMesh = RoomMeshTransport(discovery, owner.link)
                mesh = entryMesh
                relay = if (route.internet) RelayPool(selectedRelays, ordinaryRelaySockets(), routeScope) else null
                val entryOwner = owner
                val selected: RoomTransport = relay?.let { HybridRoomTransport(entryMesh, it) } ?: entryMesh
                relay?.start()
                withLivePersistentRoomAdmission(payload.invitation, descriptor.trim(), Schnorr.publicKeyHex(deviceKey), selected,
                    now = ::epochSeconds) { proof, confirm ->
                    val admission = proof.admission
                    admittedSecret = admission.secret
                    if (route.internet && admission.relays?.map(::canonicalRelayUrl)?.toSet() != selectedRelays.toSet()) {
                        throw RoomRecoveryException("The keeper's relay list differs from this invitation. Ask for its current link before joining with Internet.")
                    }
                    check(!admission.destruct) { "For a self-destructing room, use Open on the invitation." }
                    admission.endsAt?.let { check(!conferenceEnded(it, epochSeconds())) { conferenceEndedMessage(it) } }
                    val derived = deriveRoom(admission.secret)
                    check(savedRooms.get(derived.roomId) == null) { "This room is already saved. Choose Nearby in its Connection menu." }
                    check(linkConsents.all().none { it.roomId == derived.roomId }) { "Disconnect this room's Bothy before joining nearby." }
                    freshNearbyRoomId = derived.roomId
                    val at = epochSeconds()
                    val localKey = Entropy.bytes(32).also { participantKey = it }
                    val identity = PrimaryIdentity.create(derived.roomId, at + CREDENTIAL_TTL_SECONDS, at, participantSecretKey = localKey, deviceSecretKey = deviceKey)
                    who = identity
                    open(derived, admission.secret, admission.relays.orEmpty(), identity, false, url,
                        invitation = payload, policy = payload.policy, localName = payload.name.orEmpty(),
                        ends = admission.endsAt, roomRelays = admission.relays.orEmpty(), roomRelaysSigned = admission.relays != null,
                        expectedEpoch = proof.epochHint.toInt(), freshNearby = FreshNearbyEntry(entryOwner, entryMesh, selected, route, relay, routeScope, confirm))
                }
                currentCoroutineContext().ensureActive()
                committed = true
            } finally {
                freshNearbyOpening = false
                try {
                    if (!committed) withContext(NonCancellable) {
                        try {
                            try {
                                val abandoned = gate.withLock { sessionScope?.coroutineContext?.get(Job).also { closeSession() } }
                                abandoned?.join()
                            } finally {
                                try { relay?.stop() } finally {
                                    routeScope.cancel()
                                    try { mesh?.close() } finally { owner?.close(); owner?.awaitClosed() }
                                }
                            }
                        } finally {
                            who?.let { identity -> savedRooms.forgetIfIdentity(context.roomId, identity.participant, identity.devicePubkey) }
                            _start.update { it.copy(savedRooms = savedRoomSummaries()) }
                        }
                    }
                } finally {
                    freshNearbyRoomId = null
                    if (!committed) { participantKey?.fill(0); admittedSecret?.fill(0); deviceKey.fill(0) }
                }
            }
        }
    }

    private suspend fun join(url: String, guest: GuestAdmissionAttempt? = null) {
        // A contact card opened as a link is not a room. It is offered, and
        // nothing is kept until the person presses the button.
        val read = ContactCards.read(url, epochSeconds())
        if (read is CardResult.Ok) {
            val held = runCatching { contacts.get(read.card.p) }.getOrNull()
            _start.value = _start.value.copy(busy = false, error = null,
                cardOffer = CardOffer(url, read.card.name, read.boxes.size, added = held != null && held.readAt >= read.card.issued))
            return
        }
        val invitation = try {
            decodeInvitationUrl(url)
        } catch (e: JoinUrlException) {
            diagnosticEntry?.failure = incompleteDiagnosticInvitation
            _start.value = _start.value.copy(busy = false, error = e.message ?: "That is not a join link.")
            return
        } catch (_: Exception) {
            diagnosticEntry?.failure = incompleteDiagnosticInvitation
            _start.value = _start.value.copy(busy = false, error = "That is not a join link.")
            return
        }

        if (invitation != null) {
            if (invitation.invitation.ownerApprovedRoom != null) {
                joinRotatedRoom(url, invitation, guest)
                return
            }
            if (decodeInvitationPairingLink(url) == null) {
                savedRooms.findInvitation(url)?.let { saved ->
                    ensureGuestAdmissionCurrent(guest)
                    guest?.projectInvitation?.let { review ->
                        checkProjectRoomAdmission(review.room, saved.id)
                        check(saved.participant == review.account) { "This room is saved under another identity." }
                    }
                    openSaved(saved, guest?.projectInvitation?.project, guest); return
                }
            }
            joinInvitation(url, invitation, guest)
            return
        }

        val payload = try {
            decodeJoinUrl(url)
        } catch (e: JoinUrlException) {
            diagnosticEntry?.failure = incompleteDiagnosticInvitation
            _start.value = _start.value.copy(busy = false, error = e.message ?: "That is not a join link.")
            return
        } catch (_: Exception) {
            diagnosticEntry?.failure = incompleteDiagnosticInvitation
            _start.value = _start.value.copy(busy = false, error = "That is not a join link.")
            return
        }

        val derived = deriveRoom(payload.secret)
        if (savedRooms.get(derived.roomId)?.ownerApprovedEpoch != null) {
            throw RoomRecoveryException("This room has a new key. Open it from Chats or ask the host for the current invitation.")
        }
        val ownRelays = parseRelays(_start.value.relays).ifEmpty { DEFAULT_RELAYS }
        val relays = payload.relays.ifEmpty { ownRelays }
        val anonymous = try { anonymousFor(relays) } catch (error: IllegalArgumentException) {
            _start.value = _start.value.copy(busy = false, error = error.message ?: "Anonymous rooms need onion relays.")
            return
        }
        if (anonymous) holdForTorOnlyEntry()
        // The link's relays are the room's own, on first sight; this device's
        // own relays join them rather than standing in for them.
        val pooled = if (anonymous) relays else RoomRelays.atOpen(payload.relays, listOf(ownRelays))
        val roomRelays = if (anonymous) emptyList() else invitationRelaysFrom(payload.relays)
        val linkName = payload.name?.takeUnless { isDmPolicy(payload.policy) }
        val canonicalUrl = encodeJoinUrl(selectedWebApp.joinBase, payload.secret, relays, payload.policy, name = linkName)
        val at = epochSeconds()

        // A pairing link carries a device key and a credential, so this device
        // joins as another of that person's devices rather than as a stranger.
        val pairing = decodePairingLink(url)
        if (pairing != null) {
            if (anonymous) throw RoomRecoveryException("Anonymous rooms cannot use a paired-device identity.")
            val secondary = SecondaryIdentity.adopt(
                credential = pairing.credential,
                deviceSecretKey = pairing.deviceSecretKey,
                roomId = derived.roomId,
                now = at,
            )
            if (secondary == null) {
                _start.value = _start.value.copy(
                    busy = false,
                    error = "That pairing link has expired, or it was minted for a different room.",
                )
                return
            }
            open(
                derived,
                payload.secret,
                pooled,
                secondary,
                secondary = true,
                joinUrl = canonicalUrl,
                policy = payload.policy,
                localName = linkName.orEmpty(),
                anonymous = anonymous,
                roomRelays = roomRelays,
            )
            return
        }

        savedRooms.get(derived.roomId)?.let { saved ->
            val unnamedLegacyRoom = saved.nodeRoom == null && saved.invitation == null && saved.sharedName == null &&
                !isDmPolicy(saved.policy) && !hasOwnName(saved.name, saved.id)
            openSaved(if (unnamedLegacyRoom && linkName != null) saved.renamed(linkName) else saved)
            return
        }
        val primary = if (anonymous) localPrimary(derived.roomId, at) else primaryFor(derived.roomId, at)
        open(
            derived,
            payload.secret,
            pooled,
            primary,
            secondary = primary is SecondaryIdentity,
            joinUrl = canonicalUrl,
            policy = payload.policy,
            localName = linkName.orEmpty(),
            anonymous = anonymous,
            roomRelays = roomRelays,
        )
    }

    private suspend fun joinRotatedRoom(url: String, payload: InvitationPayload, guest: GuestAdmissionAttempt?) {
        val invitation = payload.invitation
        val roomId = requireNotNull(invitation.ownerApprovedRoom)
        val previous = savedRooms.get(roomId)
        if (previous?.authority?.let { it != invitation.canonicalInviter } == true) {
            throw RoomRecoveryException("This invitation does not match the host already kept for this room.")
        }
        guest?.projectInvitation?.let { checkProjectRoomAdmission(it.room, roomId) }
        ensureGuestAdmissionCurrent(guest)
        val persona = guest?.persona ?: accountSigner?.pubkey
        if (previous != null && (previous.viaAccount && previous.participant != persona || !previous.viaAccount && persona != null)) {
            throw RoomRecoveryException("This room is saved under another persona. Switch to that persona before opening it.")
        }
        if (previous?.ownerApprovedEpoch != null && !rotatedRoomNeedsApproval(previous)) {
            openSaved(previous, guest?.projectInvitation?.project, guest)
            return
        }
        val ownRelays = parseRelays(_start.value.relays).ifEmpty { DEFAULT_RELAYS }
        val relays = payload.relays.ifEmpty { ownRelays }
        if (anonymousFor(relays) || payload.policy?.quiet == true || previous?.let(::keepsOwnRelays) == true) {
            throw RoomRecoveryException("This invitation needs the room’s ordinary relay connection.")
        }
        val who = primaryFor(roomId, epochSeconds()) as? PrimaryIdentity
            ?: throw RoomRecoveryException("Ask the host to approve your primary device.")
        // A version 8 link knocks, and waits up to INVITATION_TIMEOUT_MS for somebody who can let this person in.
        val admission = try {
            requestAdmission(payload, relays, guest = guest, approvedIdentity = who)
        } catch (_: dev.forgesworn.kithmoot.session.DeclinedInvitationException) {
            guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.DECLINED,
                "Someone in the room declined your request. Ask them before trying again.") }
            _start.update { it.copy(busy = false, opening = null, error = InvitationWords.REQUEST_DECLINED) }
            return
        } catch (_: RetiredInvitationException) {
            guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.REVOKED, InvitationWords.LINK_NO_LONGER_VALID) }
            _start.update { it.copy(busy = false, opening = null, error = InvitationWords.LINK_NO_LONGER_VALID) }
            return
        }
        if (admission == null) {
            val message = InvitationWords.NOBODY_ANSWERED_IN_TIME
            guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.EXPIRED, message) }
            _start.update { it.copy(busy = false, opening = null, error = message) }
            return
        }
        val approval = requireNotNull(admission.ownerApprovedEpoch)
        // A rotation this device kept for itself when its keeper switched to asking first
        // is replaced by the one the keeper grants; a granted one must agree.
        if (previous?.ownerApprovedEpoch?.let { it.rotatedAt != approval.rotatedAt } == true ||
            approval.key.epoch < (previous?.epochHint ?: 0)) {
            throw RoomRecoveryException("The host’s answer did not contain this room’s latest key.")
        }
        ensureGuestAdmissionCurrent(guest)
        guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.ADMITTED) }
        open(
            deriveRoom(admission.secret), admission.secret, RoomRelays.atOpen(relays, listOf(ownRelays)), who,
            secondary = false, joinUrl = selectedWebApp.joinBase + "#" + url.substringAfter('#'), invitation = payload,
            policy = payload.policy, localName = payload.name.orEmpty(), roomRelays = invitationRelaysFrom(payload.relays),
            invitationHost = previous?.host(epochSeconds()),
            ownerApprovedEpoch = approval, projectContext = guest?.projectInvitation?.project, guest = guest,
        )
    }

    private fun rotatedRoomNeedsApproval(room: SavedRoom): Boolean {
        val approval = room.ownerApprovedEpoch ?: return false
        val held = roomEpochs.get(room.id)?.currentEpoch ?: approval.key.epoch
        return (room.epochHint ?: 0) > held
    }

    private suspend fun joinInvitation(url: String, payload: InvitationPayload, guest: GuestAdmissionAttempt? = null) {
        val ownRelays = parseRelays(_start.value.relays).ifEmpty { DEFAULT_RELAYS }
        val relays = payload.relays.ifEmpty { ownRelays }
        val anonymous = try { anonymousFor(relays) } catch (error: IllegalArgumentException) {
            _start.update { it.copy(busy = false, error = error.message ?: "Anonymous rooms need onion relays.") }
            guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.UNAVAILABLE,
                error.message ?: "Anonymous rooms need onion relays.") }
            return
        }
        if (anonymous) holdForTorOnlyEntry()
        // A group this account joined on another device opens by the secret its
        // bookmark carries, without the signed invitation, which public relays
        // drop within a day or two. A room this phone already keeps opens as saved.
        val synced = if (anonymous || decodeInvitationPairingLink(url) != null) null else syncedGroupFor(payload.invitation)
        if (synced != null) savedRooms.get(synced.room.roomId)?.let { saved ->
            synced.admission.secret.fill(0); ensureGuestAdmissionCurrent(guest)
            guest?.projectInvitation?.let { review ->
                checkProjectRoomAdmission(review.room, saved.id)
                check(saved.participant == review.account) { "This room is saved under another identity." }
            }
            openSaved(saved, guest?.projectInvitation?.project, guest); return
        }
        var foundFurther = emptyList<String>()
        val admission = synced?.admission ?: try {
            requestAdmission(payload, relays, anonymous, guest) { foundFurther = it }
        } catch (e: GroupInvitationException) {
            guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.UNAVAILABLE, e.message) }
            _start.update { it.copy(busy = false, error = e.message) }
            return
        } catch (_: dev.forgesworn.kithmoot.session.DeclinedInvitationException) {
            guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.DECLINED,
                "Someone in the room declined your request. Ask them before trying again.") }
            _start.update { it.copy(busy = false, opening = null, error = InvitationWords.REQUEST_DECLINED) }
            return
        } catch (_: RetiredInvitationException) {
            guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.REVOKED, InvitationWords.LINK_NO_LONGER_VALID) }
            _start.value = _start.value.copy(busy = false, error = InvitationWords.LINK_NO_LONGER_VALID)
            return
        }
        if (admission == null) {
            guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.EXPIRED,
                "The request expired without an answer. The host may be away or the connection may be unavailable. Retry sends a new request after you review your details.") }
            _start.value = _start.value.copy(
                busy = false,
                error = if (payload.invitation.persistent) INVITATION_NOT_FOUND
                    else "The room is not answering this invitation. Ask for a fresh link.",
            )
            return
        }
        val secret = admission.secret
        try { ensureGuestAdmissionCurrent(guest) }
        catch (cancelled: CancellationException) { secret.fill(0); throw cancelled }
        // A relay that ignores NIP-40 can still hand over an ended room's invitation.
        admission.endsAt?.takeIf { conferenceEnded(it, epochSeconds()) }?.let { ends ->
            secret.fill(0)
            guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.ROOM_ENDED, conferenceEndedMessage(ends)) }
            _start.update { it.copy(busy = false, error = conferenceEndedMessage(ends)) }
            return
        }

        val derived = deriveRoom(secret)
        try { guest?.projectInvitation?.let { checkProjectRoomAdmission(it.room, derived.roomId) } }
        catch (error: Exception) { secret.fill(0); throw error }
        val at = epochSeconds()
        val pairing = decodeInvitationPairingLink(url)
        // The room's own relays: what its signed invitation names, else the
        // link's hints on first sight. Found beyond the link's relays, the
        // room evidently lives there too, so it is read and written there as
        // well, and so are this device's own relays.
        val signedRelays = admission.relays?.takeUnless { anonymous }
        val roomRelays = if (anonymous) emptyList() else signedRelays ?: invitationRelaysFrom(payload.relays)
        val pooled = if (anonymous) relays + foundFurther else RoomRelays.atOpen(payload.relays, listOf(foundFurther, ownRelays))
        if (pairing == null && !payload.invitation.persistent) {
            savedRooms.get(derived.roomId)?.takeIf { it.invitation?.invitation?.persistent == true }
                ?.let { openSaved(it); return }
        }
        if (pairing != null) {
            if (anonymous) {
                _start.value = _start.value.copy(busy = false, error = "Anonymous rooms cannot use a paired-device identity.")
                return
            }
            val secondary = SecondaryIdentity.adopt(
                credential = pairing.credential,
                deviceSecretKey = pairing.deviceSecretKey,
                roomId = derived.roomId,
                now = at,
            )
            if (secondary == null) {
                _start.value = _start.value.copy(
                    busy = false,
                    error = "That pairing link has expired, or it was minted for a different room.",
                )
                return
            }
            open(
                derived,
                secret,
                pooled,
                secondary,
                secondary = true,
                joinUrl = encodeInvitationUrl(selectedWebApp.joinBase, payload.invitation, relays, payload.policy),
                invitation = payload,
                invitationHost = admission.delegate,
                policy = payload.policy,
                anonymous = anonymous,
                ends = admission.endsAt,
                roomRelays = roomRelays,
                roomRelaysSigned = signedRelays != null,
                roomStorage = dev.forgesworn.kithmoot.protocol.roomStorageFromAdmission(admission),
                expectedEpoch = admission.epoch,
                destruct = admission.destruct,
            )
            return
        }

        val primary = if (anonymous) localPrimary(derived.roomId, at) else primaryFor(derived.roomId, at)
        if (guest?.projectInvitation?.account?.let { it != primary.participant } == true) {
            secret.fill(0); throw RoomRecoveryException("This room is saved under another identity. Open it there, or forget it before joining with this account.")
        }
        try { ensureGuestAdmissionCurrent(guest) }
        catch (cancelled: CancellationException) { secret.fill(0); throw cancelled }
        guest?.let { guestAdmissionGate.phase(it, GuestAdmissionPhase.ADMITTED) }
        open(
            derived,
            secret,
            pooled,
            primary,
            secondary = primary is SecondaryIdentity,
            joinUrl = encodeInvitationUrl(selectedWebApp.joinBase, payload.invitation, relays, payload.policy),
            invitation = payload,
            invitationHost = admission.delegate,
            policy = payload.policy,
            // The account's own name for the room, else the one its link carries.
            localName = guest?.projectInvitation?.let { projectInvitationReview(url, projectInvitationState(), it.project)?.roomName }
                ?: synced?.room?.name ?: payload.name.orEmpty(),
            anonymous = anonymous,
            ends = admission.endsAt,
            roomRelays = roomRelays,
            roomRelaysSigned = signedRelays != null,
            roomStorage = dev.forgesworn.kithmoot.protocol.roomStorageFromAdmission(admission),
            expectedEpoch = admission.epoch,
            destruct = admission.destruct,
            projectContext = guest?.projectInvitation?.project,
            guest = guest,
        )
    }

    /** The group [invitation] names, from the signed-in account's own room
     *  bookmarks, when one carries the room's secret. Null when signed out or
     *  while the bookmarks still belong to the previous account. */
    private fun syncedGroupFor(invitation: dev.forgesworn.kithmoot.protocol.RoomInvitation): SyncedGroup? {
        val bookmarks = roomBookmarks ?: return null
        if (bookmarks.identity != accountSigner?.pubkey) return null
        return syncedGroup(bookmarks.state.value.rooms, invitation)
    }

    /** Exchange the bearer for a traffic secret and a bounded responder
     * delegation, without an account or prompt. When none of a group link's
     * relays still has its invitation, [onWider] is for asking this device's
     * relays and the defaults too (see session/InvitationLookup.kt for why that
     * is safe and where it never goes); it hears the relays that answered. */
    private suspend fun requestAdmission(
        payload: InvitationPayload,
        relays: List<String>,
        anonymous: Boolean = false,
        guest: GuestAdmissionAttempt? = null,
        approvedIdentity: PrimaryIdentity? = null,
        onWider: ((List<String>) -> Unit)? = null,
    ): RoomAdmission? {
        currentCoroutineContext().ensureActive()
        networkPolicy.requireNostr()
        check((approvedIdentity == null) == (payload.invitation.ownerApprovedRoom == null)) {
            "Open the host’s invitation to request a fresh room key."
        }
        if (payload.invitation.persistent) {
            val fetch: suspend (RelayPool) -> RoomAdmission = { transport ->
                try {
                    requestPersistentAdmission(payload.invitation) {
                        transport.queryStored(it, if (anonymous) TorCarrierTimings.FIRST_ANSWER_MS else 15_000)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                    throw MissingGroupInvitationException(INVITATION_NOT_FOUND)
                } catch (e: GroupInvitationException) { throw e
                } catch (_: Exception) {
                    throw MissingGroupInvitationException(INVITATION_NOT_FOUND)
                }
            }
            return try { withGroupRelays(relays, anonymous, fetch) }
            catch (e: GroupInvitationException) {
                val wider = if (onWider != null && !anonymous && isMissingInvitation(e)) {
                    val circle = circleRelaySet()
                    widerInvitationRelays(
                        relays,
                        accountRelayChoices().filter { it.read }.map { it.url },
                        DEFAULT_RELAYS,
                    ) { laneOfRelayUrl(it, circle) == Lane.SHELTERED }
                } else emptyList()
                if (wider.isEmpty()) throw e
                Log.i(JOIN_LOG, "group invitation not on the link's relays; asking ${wider.size} more")
                withGroupRelays(wider, false, fetch).also { onWider!!(wider) }
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        currentCoroutineContext().ensureActive()
        networkPolicy.requireNostr()
        val transport = RelayPool(relays, if (anonymous) networkPolicy.ordinarySockets(OrbotTorRelaySockets()) else ordinaryRelaySockets(), scope,
            policy = if (anonymous) TorCarrierTimings.policy else RelayPolicy(),
            readRelays = if (anonymous) relays.toSet() else selectedReadRelays(relays),
            writeRelays = if (anonymous) relays.toSet() else selectedWriteRelays(relays))
        val accountAtRequest = accountSession
        val actor = approvedIdentity?.signer ?: if (anonymous) null else accountSigner?.takeIf {
            it.pubkey == _start.value.account?.pubkey
        }
        transport.start()
        return try {
            dev.forgesworn.kithmoot.session.requestTemporaryRoomAdmission(
                transport, payload.invitation,
                name = if (anonymous) null else guest?.name?.takeIf { it.isNotBlank() } ?: accountAtRequest?.account?.displayName,
                participant = actor?.pubkey,
                signer = actor,
                timeoutMs = if (anonymous) TorCarrierTimings.FIRST_ANSWER_MS else INVITATION_TIMEOUT_MS,
                ownerApproved = approvedIdentity != null,
                stillCurrent = { (anonymous || accountSession === accountAtRequest) &&
                    (guest == null || guestAdmissionGate.isCurrent(guest)) },
                onPhase = { phase ->
                    guest?.let { guestAdmissionGate.phase(it, when (phase) {
                        dev.forgesworn.kithmoot.session.AdmissionRequestPhase.SIGNING -> GuestAdmissionPhase.SIGNING
                        dev.forgesworn.kithmoot.session.AdmissionRequestPhase.SENDING -> GuestAdmissionPhase.SENDING
                        dev.forgesworn.kithmoot.session.AdmissionRequestPhase.WAITING -> GuestAdmissionPhase.WAITING
                        dev.forgesworn.kithmoot.session.AdmissionRequestPhase.RECONNECTING -> GuestAdmissionPhase.RECONNECTING
                    }) }
                    if (_start.value.busy) _start.update { it.copy(opening = when (phase) {
                        dev.forgesworn.kithmoot.session.AdmissionRequestPhase.SIGNING -> "Confirm your identity in your signer…"
                        dev.forgesworn.kithmoot.session.AdmissionRequestPhase.SENDING -> "Sending your request… Waiting for relay confirmation."
                        dev.forgesworn.kithmoot.session.AdmissionRequestPhase.WAITING -> InvitationWords.WAITING_FOR_MEMBER
                        dev.forgesworn.kithmoot.session.AdmissionRequestPhase.RECONNECTING -> "Your request has not been confirmed. Reconnecting…"
                    }) }
                },
            )
        } finally {
            transport.stop()
            scope.cancel()
        }
    }

    private suspend fun <T> withGroupRelays(relays: List<String>, anonymous: Boolean = false, action: suspend (RelayPool) -> T): T =
        withGroupRelays(relays, anonymous, emptySet(), action)

    /** [forced]: relays read and written whatever this device's relay choices say, as an open room does its own. */
    private suspend fun <T> withGroupRelays(relays: List<String>, anonymous: Boolean, forced: Set<String>,
                                            action: suspend (RelayPool) -> T): T {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        currentCoroutineContext().ensureActive()
        networkPolicy.requireNostr()
        val transport = RelayPool(relays, if (anonymous) networkPolicy.ordinarySockets(OrbotTorRelaySockets()) else ordinaryRelaySockets(), scope,
            policy = if (anonymous) TorCarrierTimings.policy else RelayPolicy(),
            readRelays = if (anonymous) relays.toSet() else selectedReadRelays(relays) + forced.filter { it in relays },
            writeRelays = if (anonymous) relays.toSet() else selectedWriteRelays(relays) + forced.filter { it in relays })
        transport.start()
        return try { action(transport) } finally { transport.stop(); scope.cancel() }
    }

    private suspend fun publishGroup(host: RoomInvitationHost, secret: ByteArray, relays: List<String>, anonymous: Boolean = false, ends: Long? = null, roomRelays: List<String>? = null,
                                     destruct: Boolean = false) {
        try {
            withGroupRelays(relays, anonymous) {
                if (!it.publishConfirmed(encodePersistentInvitation(host, secret, epochSeconds(), ends = ends, relays = roomRelays?.takeIf { it.isNotEmpty() && !anonymous }, destruct = destruct),
                        if (anonymous) TorCarrierTimings.FIRST_ANSWER_MS else 15_000)) {
                    throw GroupInvitationException("The relays refused this group invitation. Try again or choose another relay.")
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            throw GroupInvitationException("The group invitation could not be saved to its relays. Try again.")
        } catch (e: GroupInvitationException) { throw e
        } catch (_: Exception) {
            throw GroupInvitationException("The group invitation could not be saved to its relays. Try again.")
        }
    }

    /** Public relays drop a regular-kind event after hours or days (one
     *  keeps it under three days, another under one), and a persistent
     *  link is only as durable as that event. The device that made the link
     *  signs it again while the room is open, so a link shared long after
     *  creation still loads. Best effort: a refused write is tried again
     *  next round. A private conversation (a link limited to named members) is
     *  left to lapse: keeping its link alive would turn a chance expiry into a
     *  standing way back in. A conference room's invitation is signed with its
     *  end, and is no longer signed once the room has ended. */
    private fun keepGroupInvitationAlive(scope: CoroutineScope, transport: RelayPool, host: RoomInvitationHost, secret: ByteArray, linkRelays: List<String>, roomRelays: List<String>, ends: Long? = null, fixedRelays: List<String>? = null,
                                         destruct: Boolean = false) {
        scope.launch {
            while (!conferenceEnded(ends, epochSeconds()) && retiredGroupInvitation != host.invitation) {
                try { transport.publishConfirmed(encodePersistentInvitation(host, secret, epochSeconds(), ends = ends, relays = fixedRelays, destruct = destruct)) }
                catch (e: kotlinx.coroutines.CancellationException) { if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e }
                catch (_: Exception) { /* Retried next round. */ }
                // The link that opened the room may name relays the room has
                // since left, and a copy of that link is still out there
                // looking on them. Circle relays are left to the room's own
                // connection.
                val circle = circleRelaySet()
                val extra = linkOnlyRelays(roomRelays, linkRelays) { laneOfRelayUrl(it, circle) == Lane.SHELTERED }
                if (extra.isNotEmpty()) {
                    try { withGroupRelays(extra) { it.publishConfirmed(encodePersistentInvitation(host, secret, epochSeconds(), ends = ends, relays = fixedRelays, destruct = destruct)) } }
                    catch (e: kotlinx.coroutines.CancellationException) { if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e }
                    catch (_: Exception) { /* Retried next round. */ }
                }
                kotlinx.coroutines.delay(GROUP_INVITATION_REFRESH_MS)
            }
        }
    }

    /** Temporary invitations require an individual decision on each admitted
     * device. A retired invitation permanently closes its decision queue. */
    private fun serveInvitation(
        scope: CoroutineScope,
        transport: RoomTransport,
        host: RoomInvitationHost,
        secret: ByteArray,
        approvedEpoch: (() -> OwnerApprovedRoomEpoch?)? = null,
        /** A knock is let straight in: the maker of a browser room turned asking off. */
        letsStraightIn: () -> Boolean = { false },
        epoch: () -> Int?,
    ): Job {
        val rotatedRoom = host.invitation.ownerApprovedRoom
        val desk = dev.forgesworn.kithmoot.session.TemporaryRoomAdmissionDesk(
            scope, transport, host, secret, epoch,
            stillCurrent = { sessionScope === scope && session != null &&
                roomInvitation?.invitation == host.invitation && _room.value.canShareInvitation &&
                (approvedEpoch == null || session?.epochState?.value is dev.forgesworn.kithmoot.session.RoomEpochState.Active) &&
                (_room.value.endsAt?.let { epochSeconds() < it } ?: true) },
            onRetired = {
                gate.withLock {
                    if (roomInvitation?.invitation == host.invitation) {
                        roomInvitationHost = null
                        savedRoom?.let { persistLiveRoom(it.id) { saved -> saved.invitationRetired() } }
                        _room.update { it.copy(canRotateInvitation = false,
                            notice = "This invitation was retired by its creator. The live room is unchanged.") }
                    }
                }
            },
            onGrantAccepted = {
                _room.update { it.copy(notice = "A relay accepted the admission grant. The guest can now join.") }
            },
            onDeclineAccepted = {
                _room.update { it.copy(notice = "A relay accepted the refusal. The guest can see that their request was declined.") }
            },
            blocked = { participant -> deviceBlocks?.contains(participant) == true ||
                signetContacts?.state?.value?.blocked?.contains(participant) == true ||
                (rotatedRoom != null && roomEpochs.get(rotatedRoom)?.removed?.contains(participant) == true) },
            approvedEpoch = approvedEpoch,
            letsStraightIn = letsStraightIn,
        )
        invitationAdmissionDesk = desk
        val serving = desk.start()
        CoroutineScope(scope.coroutineContext + serving).launch {
            desk.pending.collect { rows ->
                if (invitationAdmissionDesk === desk) _room.update { it.copy(invitationAdmissions = rows) }
            }
        }
        serving.invokeOnCompletion {
            if (invitationAdmissionDesk === desk) {
                invitationAdmissionDesk = null
                _room.update { it.copy(invitationAdmissions = emptyList()) }
            }
        }
        return serving
    }

    fun answerInvitationAdmission(requestId: String, admit: Boolean) {
        val desk = invitationAdmissionDesk ?: return
        if (admit) desk.admit(requestId) else desk.decline(requestId)
    }

    fun dismissInvitationAdmission(requestId: String) { invitationAdmissionDesk?.dismiss(requestId) }

    // --- session lifecycle ---------------------------------------------------

    private suspend fun open(
        derived: Room,
        secret: ByteArray,
        relays: List<String>,
        who: RoomIdentity,
        secondary: Boolean,
        joinUrl: String,
        invitation: InvitationPayload? = null,
        invitationHost: RoomInvitationHost? = null,
        policy: dev.forgesworn.kithmoot.protocol.RoomPolicy? = null,
        restoring: SavedRoom? = null,
        localName: String = "",
        anonymous: Boolean = false,
        /** A conference room's end, from its group invitation, when this opening learnt it. */
        ends: Long? = null,
        /** The room's own relays, when this opening learnt them: from its
         *  signed group invitation ([roomRelaysSigned]) or a link's hints. */
        roomRelays: List<String> = emptyList(),
        roomRelaysSigned: Boolean = false,
        /** The room's group storage list, when this opening read its signed invitation (S5). */
        roomStorage: dev.forgesworn.kithmoot.protocol.RoomStorageRecord? = null,
        /** The epoch the responder that admitted this device said the room
         *  is at (`RoomAdmission.epoch`), when this opening asked one. */
        expectedEpoch: Int? = null,
        /** The room self-destructs, when this opening learnt so (`RoomAdmission.destruct`). */
        destruct: Boolean = false,
        startsAt: Long? = null,
        freshNearby: FreshNearbyEntry? = null,
        projectContext: ProjectReference? = null,
        guest: GuestAdmissionAttempt? = null,
        ownerApprovedEpoch: OwnerApprovedRoomEpoch? = null,
        initialCallMode: NewRoomCallMode = NewRoomCallMode.OPEN,
        deferCallMedia: Boolean = false,
    ) = gate.withLock {
        currentCoroutineContext().ensureActive()
        ensureGuestAdmissionCurrent(guest)
        if (chatOnly && derived.roomId == callRoomId) {
            throw RoomRecoveryException("Your call is in this room. Use Back to the call to return to it.")
        }
        val openBegan = android.os.SystemClock.elapsedRealtime()
        Log.i(
            JOIN_LOG,
            "opening room=${derived.roomId.take(8)} from=${if (restoring != null) "saved" else "link"} " +
                "relays=${relays.size} anonymous=${restoring?.anonymous ?: anonymous}",
        )
        if (policy != null && policy.tier != KindredTier.OPEN) {
            _start.value = _start.value.copy(
                busy = false,
                error = "This room requires a Kindred proof. This Android build cannot obtain one yet.",
            )
            return@withLock
        }
        val route = freshNearby?.route ?: restoring?.route ?: savedRooms.get(derived.roomId)?.route ?: RoomRoute.INTERNET
        val requiresOrdinaryNetwork = route.internet && !dev.forgesworn.kithmoot.account.privatePairedRelayRoom(relays) {
            linkConsents.activeRoute(who.participant, derived.roomId, it) != null
        }
        if (requiresOrdinaryNetwork) networkPolicy.requireNostr()
        val openingNetwork = networkPolicy.token().takeIf { requiresOrdinaryNetwork }
        restoring?.let { checkNearbyRoute(it, route) }
        if (route.nearby) check(appVisible) { "Open KithMoot in the foreground to use nearby Bluetooth." }
        val anonymousProfile = restoring?.anonymous ?: anonymous
        val ownRelays = if (anonymousProfile) TorOnlyRelayUrls.assertRoomTransport(relays, emptyList()) else relays
        if (anonymousProfile && policy?.quiet == true) {
            throw RoomRecoveryException("Anonymous rooms do not support quiet-room cadence or Bothy delivery.")
        }
        val previous = savedRooms.get(derived.roomId)
        if (previous?.ownerApprovedEpoch != null && restoring?.ownerApprovedEpoch == null && ownerApprovedEpoch == null) {
            throw RoomRecoveryException("This room has a new key. Open it from Chats or ask the host for the current invitation.")
        }
        // An ended conference room is not opened, from its saved copy or from a link.
        (restoring?.ends ?: ends ?: previous?.ends)?.takeIf { conferenceEnded(it, epochSeconds()) }?.let {
            throw RoomRecoveryException(conferenceEndedMessage(it))
        }
        if (previous != null && (previous.participant != who.participant || (!previous.secondary && secondary))) {
            throw RoomRecoveryException("This room is saved with a different identity. Forget the saved room first if you want to replace it.")
        }
        if (previous != null && previous.anonymous != anonymousProfile) {
            throw RoomRecoveryException("This room is already saved with a different network profile.")
        }
        if (anonymousProfile && (secondary || who !is PrimaryIdentity || who.participantKeyForStorage() == null)) {
            throw RoomRecoveryException("Anonymous rooms need a new local primary identity.")
        }
        // A name already kept here stands, unless it is only the stand-in a
        // room got before anybody named it and this opening learnt a real one.
        val keptName = previous?.name?.takeUnless { it == "Room ${derived.roomId.take(8)}" && localName.isNotBlank() }
        val preparedRecord = (restoring ?: SavedRoom.create(secret, who, joinUrl, ownRelays,
            keptName ?: localName, epochSeconds(), invitationHost,
            previous?.authority ?: invitation?.invitation?.roomAuthority, anonymousProfile,
            ends = ends?.takeIf { invitation?.invitation?.persistent == true },
            destruct = destruct && invitation?.invitation?.persistent == true, route = route,
            ownerApprovedEpoch = ownerApprovedEpoch)
            .let { if (previous != null) it.retainingHistory(previous) else it }).opened(epochSeconds()).keepingCredential(who)
            .let { if (destruct && !it.destruct && it.invitation?.invitation?.persistent == true) it.withDestruct() else it }
            .let { it.withRoomLifetime(ends, destruct, startsAt) }
            .let { learnRoomRelays(it, roomRelays, roomRelaysSigned) }
            .let { kept -> roomStorage?.takeUnless { anonymousProfile }?.let { kept.withRoomStorage(it) } ?: kept }
            // A room saved before its authority was recorded never followed a
            // rekey; pin the one its link names, as a fresh join would.
            .withInvitationAuthority()
            .withEpochHint(expectedEpoch)
        var record = if (initialCallMode.moderated) {
            preparedRecord.withPendingModeration(System.currentTimeMillis(), initialCallMode == NewRoomCallMode.LIVE_AUDIO)
        } else preparedRecord
        // A fresh device must not overwrite its own synced label while opening the link.
        roomBookmarks?.takeIf { it.identity == record.participant && it.state.value.ready && isDmPolicy(record.policy) }
            ?.state?.value?.rooms?.firstOrNull { it.roomId == record.id }?.let { bookmark ->
                record = record.withChatLabel(bookmark.chatLabel)
            }
        val node = record.nodeRoom
        val nodeCustody = node?.let {
            require((it.existing != null || !secondary && who is PrimaryIdentity) && route == RoomRoute.INTERNET && !anonymousProfile)
            requireNotNull(nodeStore.custody(who.participant, record.id)).also { held ->
                require(held.node.event.id == it.event.id && held.device == who.devicePubkey && held.pendingClose == null)
            }
        }
        val oldSessionJob = sessionScope?.coroutineContext?.get(Job)
        closeSession(keepEntry = true)
        oldSessionJob?.join()
        closingKeeper?.join(); closingKeeper = null
        closingNearby?.awaitClosed(); closingNearby = null
        if (node != null) markOpen(record.id)
        ensureGuestAdmissionCurrent(guest)
        val nativeEntry = if (record.nativeAuthority == null) null else NativeKeeperEntry.openForRoom(record, roomEpochs, savedRooms,
            { NativeKeeperVault.forSavedRoom(getApplication(), record).openForEntry() },
            { binding, initialise -> RoomRekeyVault(getApplication(), binding).open(initialise) })
        nativeKeeperEntry = nativeEntry
        if (nativeEntry != null) record = requireNotNull(savedRooms.get(record.id)).opened(record.openedAt).keepingCredential(who)
        ensureGuestAdmissionCurrent(guest)
        if (freshNearby == null) savedRooms.save(record)
        // Every member's pool includes the room's own relays, first and never
        // cut, so two members always share one. An anonymous room takes only
        // the ones Tor-only mode accepts. A private Bothy room takes its route
        // and circle relays; a standalone Wok room takes only its pinned URL.
        val roomGuard = roomRelayGuard(record)
        val shared = RoomRelays.guarded(record.sharedRelays, roomGuard)
        val activeRelays = node?.let { listOf(it.relay) } ?: nativeEntry?.binding?.relays ?: freshNearby?.relay?.relayUrls ?: if (!route.internet) emptyList() else RoomRelays.atOpen(ownRelays, emptyList(), room = shared.accepted)
            .also { if (anonymousProfile) TorOnlyRelayUrls.assertRoomTransport(it, emptyList()) }
        val forcedRelays = RoomRelays.ofRoom(activeRelays, shared.accepted)
        // The signer has most likely just answered: renew the other Ring me
        // rooms while it will still do so without asking.
        if (node == null && route.internet && record.viaAccount) viewModelScope.launch(Dispatchers.IO) {
            dev.forgesworn.kithmoot.service.CredentialRenewal.renewQuietly(getApplication())
        }
        nodeCustody?.takeIf { it.pendingRemoval != null }?.let { held ->
            val actor = accountSigner
            fun current() = accountSigner === actor && (!record.viaAccount || actor?.pubkey == who.participant)
            val client = dev.forgesworn.kithmoot.node.NodeClient(now = ::epochSeconds, allowed = ::current)
            val keeper = dev.forgesworn.kithmoot.node.NodeKeeperAdmissions(held.node, held.participant, nodeStore,
                { event, signer -> client.postGrant(held.node, event, signer) }, ::current, ::epochSeconds)
            dev.forgesworn.kithmoot.node.NodeKeeperRekeys.prepareRemoval(held, nodeStore, keeper, roomEpochs, ::current, ::epochSeconds)
        }
        nodeCustody?.let { nodeStore.custody(it.participant, it.node.room) }?.takeIf { it.pendingRekey != null }?.let {
            dev.forgesworn.kithmoot.node.NodeKeeperRekeys.restorePending(it, roomEpochs, epochSeconds())
        }
        val rotation = record.ownerApprovedEpoch
        var durableEpoch = record.authority?.let {
            if (nativeEntry != null) requireNotNull(roomEpochs.get(record.id))
            else if (rotation != null) roomEpochs.initialiseApproved(record.id, it, record.secret, rotation, epochSeconds())
            else roomEpochs.initialise(record.id, it, record.secret, epochSeconds())
        }
        if (durableEpoch?.phase == EpochPhase.PENDING_CADENCE_RETIREMENT) {
            durableEpoch = cadenceGate.withLock { resumePendingRoomEpoch(record, who, secondary, durableEpoch!!) }
        }
        if (durableEpoch?.phase == EpochPhase.REMOVED) throw RoomRecoveryException("You were removed from this room")
        if (durableEpoch?.phase == EpochPhase.CLOSED) throw RoomRecoveryException("This room was closed")
        Log.i(JOIN_LOG, "epoch at open durable=${durableEpoch?.currentEpoch ?: "none"} hint=${record.epochHint ?: "none"} authority=${record.authority != null}")
        val openedEpoch = durableEpoch?.let { deriveEpoch(RoomEpoch(it.currentEpoch, it.currentSecret)) }
            ?: EpochKeys(0, derived.roomId, derived.roomKey)
        // The epochs this room left before this opening, so a message that
        // lands late on one is still read (kithmoot-android #128).
        val leftEpochs = pastEpochsFor(record.secret, durableEpoch,
            { roomEpochs.secretAt(record.id, it) }, { roomEpochs.leftAt(record.id, it) }, epochSeconds(), rotation?.rotatedAt)
        if (leftEpochs.isNotEmpty()) Log.i(JOIN_LOG, "left epochs at open ${leftEpochs.map { it.keys.epoch }}")
        val epochAuthorityHost = record.host(epochSeconds())?.takeIf {
            // A room this phone changed to asking first keeps its desk, which now asks who is known.
            (rotation == null || rotation.desk) &&
            it.delegation.isEmpty() && record.authority == Schnorr.publicKeyHex(it.inviterSecretKey)
        }
        // Once the room has removed somebody, its key goes only to people it knows (kithmoot#207):
        // this participant, the authority's member list, whoever this device let in, and anybody
        // in the roster now. Everybody else is asked about.
        var liveForDesks: RoomSession? = null
        val known: (String) -> Boolean = { p ->
            p.equals(who.participant, ignoreCase = true) || roomMembers.knows(record.id, p) || liveForDesks?.hasParticipant(p) == true
        }
        val epochResponder = epochAuthorityHost?.let {
            EpochRecoveryResponder(roomEpochs, record.id, it.inviterSecretKey, derived.roomKey, record.policy, record.ends, ::epochSeconds,
                known = known, onUnknown = { request -> askToLetIn(record.id, request.participant) },
                // Once the room asks first, holding the old key alone is not enough: anybody the
                // room's list does not know waits, and is put to the maker as a card.
                requireKnown = { askFirstStarting == record.id || savedRoom?.takeIf { saved -> saved.id == record.id }?.keeperAsks == true })
        }
        // Any member in step at an epoch past 0 can bring another member's device up to date
        // while the authority's device is away (kind 20471/20472). Not on the authority's own
        // device, which answers as the authority, and never in an anonymous room.
        val memberDesk = record.authority?.takeIf { rotation == null && (node == null || node.existing!=null) && !anonymousProfile && epochResponder == null && nativeEntry == null }?.let { roomAuthority ->
            MemberEpochResponder(
                record.id, roomAuthority, who.deviceSecretKey, derived.roomKey, record.policy,
                current = {
                    roomEpochs.get(record.id)?.takeIf { it.phase == EpochPhase.ACTIVE && it.currentEpoch > 0 }
                        ?.let { RoomEpoch(it.currentEpoch, it.currentSecret) }
                },
                secretAt = { roomEpochs.secretAt(record.id, it) },
                rekeyAt = { roomEpochs.rekeyAt(record.id, it) },
                removed = { roomEpochs.get(record.id)?.removed.orEmpty() },
                known = known,
                closed = { roomEpochs.get(record.id)?.phase == EpochPhase.CLOSED },
                now = ::epochSeconds,
                ends = record.ends,
                onUnknown = { request -> askToLetIn(record.id, request.participant) },
            ).asDesk(Dispatchers.IO)
        }
        val summaries = savedRoomSummaries()
        _start.update { it.copy(savedRooms = summaries) }
        roomBookmarks?.takeIf { node == null && route.internet }?.let { bookmarks -> accountBookmark(record, bookmarks.identity)?.let { bookmark ->
            // Opening an account room is the person's own account action: sent now, the
            // bookmark carries its own time rather than one held back minutes.
            AccountWriteHold.process.personActed()
            changeRoomBookmarks { it.save(bookmark) }
        } }
        openingNetwork?.let(networkPolicy::requireCurrent)
        ordinaryRoomNetwork = openingNetwork
        savedRoom = record
        val scope = freshNearby?.scope ?: CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        sessionScope = scope
        val nodeAccount = accountSigner
        val nodeRuntime = nodeCustody?.let { held ->
            dev.forgesworn.kithmoot.node.NodeLiveRoom.open(held, nodeStore, roomEpochs, ordinaryRelaySockets(), scope,
                allowed = { scope.isActive && accountSigner === nodeAccount &&
                    (!record.viaAccount || nodeAccount?.pubkey == who.participant) },
                onUnavailable = {
                    nodeManagedCall?.close()
                    if (_room.value.roomId == record.id) _room.update { it.copy(notice = "Your node is unavailable. Calls and room traffic are paused. Reopen to retry.") }
                },
                onRemoved = {
                    _start.update { it.copy(offlineRoom = null) }
                    historyFor(record).forget()
                    _room.update { it.copy(savedConversation = null) }
                    if(node.existing?.destruct!=false)selfDestruct(record.id,force=true)
                    else { leaveCall();nodeLiveRoom?.close();roomWork?.close();stopRoomBoard();_room.update { it.copy(roomUpdate="removed",notice="You were removed from this room.") } }
                },
                onClosed = {
                    _start.update { it.copy(offlineRoom = null) }
                    historyFor(record).forget()
                    _room.update { it.copy(savedConversation = null) }
                    if(node.existing?.destruct!=false)selfDestruct(record.id,force=true)
                    else { leaveCall();nodeLiveRoom?.close();roomWork?.close();stopRoomBoard();_room.update { it.copy(roomUpdate="closed",notice="This room was closed.") } }
                }, now = ::epochSeconds, context = getApplication(),
                blocked = dev.forgesworn.kithmoot.node.NodeKeeperBlocks.predicate(getApplication(), held.participant))
                .also { nodeLiveRoom = it }
        }
        val linkRoute = ActiveLinkRoute { url -> linkConsents.activeRoute(who.participant, record.id, url) }
        val standaloneConsent = standaloneWokConsents.all().singleOrNull {
            it.accountPubkey == who.participant && it.roomId == record.id &&
                it.state in setOf(StandaloneWokState.ACTIVE, StandaloneWokState.WITHDRAWING) && record.relays == listOf(it.canonicalUrl)
        }
        fun standalonePermission(url: String) = standaloneConsent?.canonicalUrl == url &&
            standaloneWokConsents.activeRoute(who.participant, record.id, url) != null
        val socketFactory: RelaySocketFactory? = if (freshNearby != null || !route.internet) null else if (anonymousProfile) networkPolicy.ordinarySockets(OrbotTorRelaySockets())
            else HybridRelaySockets(ordinaryRelaySockets(), linkEngine, linkRoute, quietDrops = policy?.quiet == true)
        val accountIdentity = who as? PrimaryIdentity
        val authenticators = RelayAuthenticatorProvider { url ->
            if (!anonymousProfile && (standalonePermission(url) || linkConsents.activeRoute(who.participant, record.id, url) != null || roomRelayAccountPermitted(who.participant, url))) {
                accountIdentity?.let { primary -> object : RelayAuthenticator {
                    override val pubkey = primary.participant
                    override suspend fun sign(url: String, challenge: String): NostrEvent {
                        fun permitted() = standalonePermission(url) || linkConsents.activeRoute(who.participant, record.id, url) != null || roomRelayAccountPermitted(who.participant, url)
                        check(permitted()) { "Relay identity permission was withdrawn." }
                        val signed = primary.signer.sign(22242, epochSeconds(), listOf(listOf("relay", url), listOf("challenge", challenge)), "")
                        check(permitted()) { "Relay identity permission was withdrawn." }
                        return signed
                    }
                } }
            } else null
        }
        val anonymousTrace = if (anonymousProfile) OrbotTrace.session() else null
        anonymousTrace?.let { observer ->
            scope.coroutineContext[Job]?.invokeOnCompletion { error ->
                observer.record(RelayTraceEvent.SCOPE_END,
                    if (error == null) 0 else relayTraceFailure(error).ordinal.toLong())
            }
        }
        val relay = nodeRuntime?.transport?.observationPool ?: freshNearby?.relay ?: socketFactory?.let { sockets -> RelayPool(activeRelays, sockets, scope,
            policy = if (anonymousProfile) TorCarrierTimings.policy else RelayPolicy(),
            readRelays = if (anonymousProfile) activeRelays.toSet() else selectedReadRelays(activeRelays) + forcedRelays,
            writeRelays = if (anonymousProfile) activeRelays.toSet() else selectedWriteRelays(activeRelays) + forcedRelays,
            circle = if (anonymousProfile) { { emptySet() } } else ::circleRelaySet,
            authenticators = authenticators, trace = anonymousTrace,
            pinnedUrls = standaloneConsent?.let { setOf(it.canonicalUrl) }) }
        // Register teardown before starting either path. Failure during entry
        // follows the same closeSession path as leaving an established room.
        pool = relay
        roomTrace = anonymousTrace
        sessionScope = scope
        val nearby = if (freshNearby != null) {
            nearbyOwner = freshNearby.owner
            nearbyTransport = freshNearby.mesh
            check(appVisible) { "Keep KithMoot on screen while joining nearby." }
            freshNearby.mesh
        } else if (route.nearby) {
            val discovery = RoomNearbyDiscovery.scope(record.id)
            val owner = roomNearbyOwnership.open(RoomBleConfig(discovery,
                Entropy.bytes(32).toHex(), RoomNearbyDiscovery.serviceUuid(discovery))) {
                nearbyLinkFactory(getApplication())
            }
            nearbyOwner = owner
            check(appVisible) { "KithMoot left the foreground while Bluetooth was starting." }
            RoomMeshTransport(discovery, owner.link).also { nearbyTransport = it }
        } else null
        val transport: RoomTransport = nodeRuntime?.transport ?: freshNearby?.transport ?: when (route) {
            RoomRoute.INTERNET -> if (standaloneConsent == null) checkNotNull(relay) else StandaloneWokRoomTransport(checkNotNull(relay), record.id)
            RoomRoute.NEARBY -> checkNotNull(nearby)
            RoomRoute.MIXED -> HybridRoomTransport(checkNotNull(nearby), checkNotNull(relay))
        }
        // A quiet room's chat rides in drops: wrap the pool, and keep what the
        // wrapper owes the device between visits. The device holding the
        // identity is slot 0, the device it paired slot 1; each draws from its
        // own half of the member's drop keys. See session/QuietTransport.kt.
        val quietMembers = policy?.members?.takeIf { policy.quiet }
        val quietFingerprint = QuietTransport.fingerprintFor(openedEpoch.key)
        val savedQuietState = record.quietState?.let {
            checkNotNull(quietStateFromJson(it)) { "The saved quiet queue is invalid." }
        }
        val discardedOldQuiet = savedQuietState != null &&
            savedQuietState.keyFingerprint != quietFingerprint && !(openedEpoch.epoch == 0 && savedQuietState.keyFingerprint == null)
        if (discardedOldQuiet) {
            checkNotNull(savedRooms.update(record.id) {
                it.withQuietState(quietStateToJson(QuietTransport.QuietState(emptyMap(), emptyList(), emptySet(), quietFingerprint)))
            })
        }
        val quiet = if (quietMembers != null) QuietTransport(
            transport, openedEpoch.key, who.participant, quietMembers, if (secondary) 1 else 0, scope,
            restore = savedQuietState?.takeUnless { discardedOldQuiet },
            onState = { state -> checkNotNull(savedRooms.update(derived.roomId) { it.withQuietState(quietStateToJson(state)) }) },
            reservedCounters = { epoch -> cadenceLeases.reservedCounters(derived.roomId, who.devicePubkey, epoch).toSet() },
            onRekeyed = { rejected ->
                if (rejected.isNotEmpty()) _room.update { state ->
                    val noun = if (rejected.size == 1) "message was" else "messages were"
                    state.copy(
                        chatSendError = "Conversation rekeyed. ${rejected.size} retained $noun not sent; the local copy remains in this conversation.",
                    )
                }
            },
        ) else null
        quietTransport = quiet
        val cadenceAccess = if (quiet != null) cadenceAccess(record, who, secondary) else CadenceAccess(null, null)
        val cadenceTransport = quiet?.takeIf {node==null}?.let { quietRoom ->
            val guardedRecording = cadenceAccess.context?.let { context ->
                val journal = recordingApplication.recordingNodeHandoffs
                val withdrawal = dev.forgesworn.kithmoot.cadence.OriginalRecordingWithdrawal(
                    who.participant, context.scope, who, recordingWithdrawalClient ?: cadenceClient, cadenceLeases, journal,
                )
                dev.forgesworn.kithmoot.cadence.JournalGuardedCadenceHandoff(
                    who.participant, context.scope, who, cadenceClient, cadenceLeases, journal,
                    bindingFor = { lease, event, deadline ->
                        val draft = recordingApplication.recordingShareDrafts.list(record.id).single {
                            it.preparedSend?.pending?.event == event
                        }
                        val prepared = checkNotNull(draft.preparedSend)
                        check(prepared.participant == who.participant && prepared.device == who.devicePubkey)
                        val original = journal.pending(who.participant).singleOrNull { it.binding.event == event }?.binding
                        original ?: dev.forgesworn.kithmoot.cadence.RecordingNodeHandoffBinding(
                            draft.id, who.participant, context.scope.nodeId, lease.plan.requestBody,
                            cadenceQueueId(event.id), event,
                            minOf(deadline, draft.discardAt ?: Long.MAX_VALUE,
                                Math.multiplyExact(lease.plan.endEpoch, 3600L)),
                        )
                    },
                    receivedEventConfirmsPublication = quietRoom::receivedEventConfirmsPublication,
                    onRevoked = { binding ->
                        // Cleanup has its own original-route authority. A revoked
                        // publication guard cannot authorise or redirect a request.
                        recordingApplication.recordingExports.launch {
                            runCatching {
                                cadenceGate.withLock {
                                    withdrawal.withdraw(binding, cadenceQueueId("withdraw:${binding.event.id}")).get()
                                }
                            }.onFailure {
                                _room.update { state -> if (state.roomId == record.id)
                                    state.copy(chatSendError = "Recording withdrawal is unconfirmed. Its original node request remains pending.")
                                    else state }
                            }
                        }
                    },
                )
            }
            CadenceRoomTransport(
                quietRoom,
                scope,
                leaseAt = { epoch -> cadenceLeases.all(derived.roomId, who.devicePubkey)
                    .singleOrNull { it.ownership != CadenceOwnership.ENDED && epoch in it.plan.startEpoch until it.plan.endEpoch } },
                retain = quietRoom::retainForBox,
                queue = { lease, event ->
                    val context = cadenceAccess.context
                    if (context == null) {
                        CompletableFuture<Boolean>().also {
                            it.completeExceptionally(IllegalStateException(cadenceAccess.reason ?: "Cadence authority is unavailable."))
                        }
                    } else {
                        val queued = CompletableFuture<Boolean>()
                        scope.launch(Dispatchers.IO) {
                            try {
                                val result = cadenceGate.withLock {
                                    val current = cadenceLeases.all(derived.roomId, who.devicePubkey).single {
                                        it.plan.leaseId == lease.plan.leaseId && it.plan.generation == lease.plan.generation
                                    }
                                    cadenceClient.queue(
                                        who.participant, context.scope, who, current, cadenceQueueId(event.id), event,
                                        epochSeconds(), cadenceLeases,
                                        stillAllowed = { !queued.isDone },
                                    ).get()
                                }
                                val view = scheduleView(context, derived.roomId, who.devicePubkey)
                                _room.update { state -> state.copy(cadence = view) }
                                queued.complete(true)
                            } catch (error: Exception) {
                                queued.completeExceptionally((error as? java.util.concurrent.ExecutionException)?.cause ?: error)
                            }
                        }
                        queued
                    }
                },
                release = { eventId -> check(quietRoom.confirmQueued(eventId)) { "The confirmed quiet message was not retained locally." } },
                ownershipGeneration = { cadenceLeases.publicationGeneration(derived.roomId, who.devicePubkey) },
                guardedHandoff = guardedRecording,
                onFailure = { message -> _room.update { state -> state.copy(
                    chatSendError = message,
                    notice = message,
                    cadence = state.cadence?.copy(
                        state = "unresolved-message",
                        detail = "A quiet message is retained on this phone. Retry to resolve Bothy's queue receipt.",
                    ),
                ) } },
            )
        }
        val archive = record.takeIf { it.keepsConversation() }?.let(::historyFor)
        val toArchive = archive?.let { kotlinx.coroutines.channels.Channel<Pair<Int, ChatMessage>>(2000) }
        val archiveOverflow = java.util.concurrent.atomic.AtomicBoolean(false)
        val chatJournal = if (!anonymousProfile) {
            dev.forgesworn.kithmoot.storage.PendingChatVault(getApplication(), record.id,
                who.participant, who.devicePubkey).outbox
        } else null
        val pendingChat = chatJournal.takeIf { quiet == null }
        // When the authority rekeyed into each epoch, from the signed rekeys
        // this visit hears: a rename read under an epoch the room has left
        // counts only up to the rekey out of it (protocol/RoomName.kt).
        val rekeyTimes = java.util.concurrent.ConcurrentHashMap<Int, Long>()
        // The one tick on this device's own messages: what the relays each went to
        // have since been seen to do with it (session/TickState.kt). None without
        // a relay to ask; a room that keeps nothing on this phone keeps them for this visit only.
        val delivery = if (relay == null) null else withContext(Dispatchers.IO) {
            dev.forgesworn.kithmoot.session.DeliveryTicks(
                if (anonymousProfile) null else dev.forgesworn.kithmoot.storage.DeliveryVault(getApplication(),
                    record.id, who.participant, who.devicePubkey).storage,
                evidence = relay::publishEvidence,
                askBack = relay::askBack,
                dropAccepted = { id -> quiet?.dropAccepted(id) == true },
            )
        }
        // The two ticks: this phone confirms what reaches it, and hears who confirmed this
        // person's own messages (session/DeliveryReceiptWriter.kt, DeliveredLedger.kt). Not in a
        // quiet room, whose chat rides drops: a bare receipt would say in the open that a device
        // there just received something. A room that keeps nothing on this phone keeps them for
        // this visit only.
        val receiptVault = if (relay == null || quiet != null || anonymousProfile) null else
            dev.forgesworn.kithmoot.storage.DeliveryVault(getApplication(), record.id, who.participant, who.devicePubkey)
        // Made off the main thread into typed slots rather than returned through withContext: in
        // the 0.6.150 candidate, R8 passed such a returned value to RoomSession without its cast
        // (this method needs more than 256 registers), and the class failed verification at launch.
        val receiptWriters = arrayOfNulls<dev.forgesworn.kithmoot.session.DeliveryReceiptWriter>(1)
        val deliveredLedgers = arrayOfNulls<dev.forgesworn.kithmoot.session.DeliveredLedger>(1)
        if (relay != null && quiet == null) withContext(Dispatchers.IO) {
            receiptWriters[0] = dev.forgesworn.kithmoot.session.DeliveryReceiptWriter(receiptVault?.acks, scope,
                enabled = { display.getBoolean(SEND_DELIVERY_RECEIPTS, true) }).also { it.preload() }
            deliveredLedgers[0] = dev.forgesworn.kithmoot.session.DeliveredLedger(receiptVault?.delivered, scope = scope)
        }
        val receiptWriter = receiptWriters[0]
        val deliveredLedger = deliveredLedgers[0]
        val recoveryResponder: (suspend (NostrEvent) -> NostrEvent?)? = when {
            nodeRuntime?.epochDesk != null -> { request -> nodeRuntime.epochDesk.answer(request) }
            epochResponder != null -> { request -> epochResponder.answer(request) }
            else -> null
        }
        val live = RoomSession(
            derived,
            who,
            cadenceTransport ?: quiet ?: transport,
            scope,
            requireFleetwing = display.getBoolean(REQUIRE_FLEETWING, false),
            policy = policy,
            // The root inviter, and the only key whose rekey this client
            // believes. A legacy link carries none, and a room opened from
            // one goes quiet the old way if it ever moves on.
            authority = record.authority,
            initialEpoch = openedEpoch,
            initialPastEpochs = leftEpochs,
            initialRemoved = durableEpoch?.removed.orEmpty(),
            // Told the room is further on than this device, ask its authority
            // before saying anything, as the web client does; told nothing,
            // ask once without holding the room up - except in a quiet room,
            // whose traffic is shaped not to say when a member opens it.
            expectedEpoch = if (nativeEntry != null) openedEpoch.epoch
                else if (rotation != null) maxOf(openedEpoch.epoch, record.epochHint ?: 0) else record.epochHint,
            requireFreshEpoch = node?.let {it.existing==null}==true || freshNearby != null,
            epochProbe = rotation == null && (node == null || node.existing!=null) && quietMembers == null && nativeEntry == null,
            // A keeper that is the room's desk (a grant's `desk`, or its signed new link) answers catch-up
            // itself, and alone: anybody holding the room's root key may never have been let in.
            epochCatchUp = rotation == null || rotation.desk,
            authorityOnlyCatchUp = rotation?.desk == true,
            nodeRoom = node,
            chatOutbox = pendingChat,
            ends = record.ends,
            epochGate = if (anonymousProfile || record.authority == null) null else { event, notice ->
                withContext(Dispatchers.IO) {
                    cadenceGate.withLock { commitRoomEpoch(record, who, secondary, event, notice) }
                }
            },
            onEpochApplied = { notice, next ->
                // A catch-up grant's time is the grant's, not the rekey's.
                if (!notice.catchUp) rekeyTimes.putIfAbsent(notice.epoch, notice.at)
                roomWork?.rekey(next.id, next.key, next.epoch)
                _roomBoard.value?.rekey(next)
            },
            onEpochBlocked = ::stopMediaForEpoch,
            onEpochReady = {
                if (!anonymousProfile && !chatOnly && standaloneConsent == null) session?.let { current -> startMedia(current, scope, who) }
            },
            epochResponder = recoveryResponder,
            memberEpochDesk = memberDesk,
            onMembers = { members -> withContext(Dispatchers.IO) { roomMembers.setMembers(record.id, members) } },
            onEpochHistory = if (anonymousProfile || record.authority == null) { _, _, _ -> } else { secrets, rekeys, leftAt ->
                record.authority?.let { authority -> for (rekey in rekeys) peekRekeyEpoch(rekey, record.id, authority)?.let { rekeyTimes[it] = rekey.createdAt } }
                withContext(Dispatchers.IO) { roomEpochs.remember(record.id, secrets, rekeys, leftAt) }
            },
            onHistoryMessage = { epoch, message ->
                if (toArchive?.trySend(epoch to message)?.isFailure == true) archiveOverflow.set(true)
            },
            onVerifiedOwnEvent = if (node == null && route.internet && !anonymousProfile && accountSession?.account?.pubkey == who.participant) {
                // Queued, not launched per event: a room opens with its whole
                // history at once, and one job per message held every IO
                // thread for a minute (see relay/BatchDrain.kt).
                val ownEvents = kotlinx.coroutines.channels.Channel<NostrEvent>(kotlinx.coroutines.channels.Channel.UNLIMITED)
                scope.launch(nip77Writes) {
                    dev.forgesworn.kithmoot.relay.drainInBatches(ownEvents) { batch ->
                        runCatching { nip77Events.recordAll(who.participant, record.id, batch) }
                        runCatching { nip77Offers.recordAll(who.participant, record.id, batch) }
                    }
                }
                val enqueue: (NostrEvent) -> Unit = { event -> ownEvents.trySend(event) }
                enqueue
            } else {
                { _: NostrEvent -> }
            },
            credentialRenewer = credentialRenewer(record.id, who, route.internet),
            delivery = delivery,
            deliveryInDrops = quiet != null,
            receiptWriter = receiptWriter,
            deliveredLedger = deliveredLedger,
            // Blocked on this phone: their confirmations never count, as their invitations never do.
            blockedParticipant = { participant -> _start.value.blockedHere.any { it.participant.equals(participant, ignoreCase = true) } },
        )

        if (nativeEntry != null) live.holdKeeperStartup()
        // A move this device saw before stays held from the first moment: the
        // open-time retry below must not offer a kept message on the old route.
        val announcedNode = if (node == null) record.announcedNode else null
        if (announcedNode != null) live.holdChatForMove()
        sessionScope = scope
        pool = relay
        session = live
        anonymousTrace?.record(RelayTraceEvent.SESSION_CURRENT,
            if (chatOnly) 1 else 0)
        liveForDesks = live
        identity = who
        roomSecret = secret
        roomInvitation = record.invitation
        roomInvitationHost = record.host(epochSeconds())
        relayUrls = activeRelays
        synchronized(torOnlyHoldLock) {
            anonymousRoom = anonymousProfile
            if (anonymousProfile && !torOnlySessionHeld) { torOnlySessionHeld = true; AccountWriteHold.process.torOnlyRoomOpened() }
        }
        releaseTorOnlyEntry()
        val nip77Ready = route.internet && !anonymousProfile && record.viaAccount && accountSession?.account?.pubkey == who.participant &&
            ownRelays.singleOrNull()?.let { LinkRelayAddress.canonical(it) == it && it in circleRelaySet() } == true

        val storedLogoSeed = roomLogos.seed(record, epochSeconds())
        val logoSeed = storedLogoSeed?.let { seed ->
            val logos = dev.forgesworn.kithmoot.protocol.RoomLogoBook().apply { this.seed(seed.record, seed.epoch) }
            logos.current(openedEpoch.epoch) { epoch -> roomEpochs.rekeyAt(record.id, epoch)?.createdAt }
                ?.let { dev.forgesworn.kithmoot.storage.SavedRoomLogo(it, seed.epoch) }
        }
        if (storedLogoSeed != null && logoSeed == null) {
            roomLogos.forget(record.id)
            runCatching { savedRooms.update(record.id) { it.withSharedLogo(null) } }
        }
        closingChatComposer?.join()
        val composer = try {
            chatJournal?.takeIf { record.longLived && record.ends == null && !record.destruct }?.openDraft()?.let { draft ->
                dev.forgesworn.kithmoot.ui.room.ChatComposerDraft(draft) { editor, failed ->
                    _room.update { if (it.composerDraft === editor) it.copy(composerDraftSaveFailed = failed) else it }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        _room.value = initialRoomState(
            derived.roomId, record, who, route, secondary, anonymousProfile, activeRelays,
            policy, projectContext, node, nodeRuntime, nativeEntry, quiet, cadenceAccess,
            standaloneConsent != null, epochAuthorityHost != null, announcedNode, nip77Ready,
            discardedOldQuiet, shared.refused.size, logoSeed?.record?.image,
        ).let { state ->
            // An incoming quiet answer opens the room before joining. Even
            // while consent is pending, do not start the usual room preview.
            if (deferCallMedia) state.copy(mediaRunning = false, listeningHere = false) else state
        }.copy(savedConversation = archive?.let { runCatching { it.load(openedEpoch.epoch) }.getOrNull() },
            composerDraft = composer, composerDraftSaveFailed = chatJournal != null && record.longLived && record.ends == null && !record.destruct && composer == null)
        if (record.viaAccount) scope.launch {
            live.credentialExpiry.collect { expiresAt ->
                _room.update { if (session === live) it.copy(roomAccessExpiresAt = expiresAt) else it }
            }
        }
        reader = archive?.let { Reader(record.id, openedEpoch.epoch, it) }
        if (archive != null && toArchive != null) {
            observeSavedConversation(record, live, scope, archive, toArchive, archiveOverflow)
        }
        observeRoomEpoch(live, scope)
        nodeRuntime?.inbox?.let { inbox -> scope.launch {
            combine(inbox.requests, inbox.trouble, live.participants) { _, _, _ -> Unit }.collect { updateNodeHosted(nodeRuntime) }
        } }
        if (node == null && networkPolicy.allowsNostr) _start.value.account?.takeIf { it.pubkey == who.participant }?.profile?.let { profile ->
            _room.update { it.withAccountProfile(who.participant, profile) }
        }
        if (quiet != null) {
            _room.update { state -> state.copy(cadence = state.cadence?.copy(busy = cadenceAccess.context != null)) }
            scope.launch(Dispatchers.IO) {
                try {
                    if (cadenceAccess.context != null) cadenceGate.withLock { refreshCadence(record, who, secondary) }
                } catch (error: Exception) {
                    val message = (error as? java.util.concurrent.ExecutionException)?.cause?.message ?: error.message ?: "Bothy's cadence status is unavailable."
                    _room.update { state -> state.copy(cadence = state.cadence?.copy(state = "blocked", detail = message)) }
                } finally {
                    _room.update { state -> state.copy(cadence = state.cadence?.copy(busy = false)) }
                }
            }
        }
        _start.update { it.copy(error = null) }
        if (node == null && route.internet && !anonymousProfile) refreshContacts()

        // Profile pools belong to the current policy generation, even when a paired
        // room itself remains open through a private/public transition.
        // One lookup pool for the room and its policy generation, asking only for
        // authors not yet known, once the participant set has settled.
        if (node == null && route.internet && !anonymousProfile) scope.launch {
            var lookupPool: RelayPool? = null
            var lookupToken: Any? = null
            val givenUp = mutableSetOf<String>()
            try { combine(networkPolicy.state, _room.map { state ->
                if (state.profilesEnabled) (state.tiles.map { it.participant } + state.chat.map { it.participant })
                    .filter { it != _start.value.account?.pubkey }.distinct().sorted().take(500)
                else emptyList()
            }.distinctUntilChanged()) { token, authors -> token to authors }.collectLatest { (token, authors) ->
                if (!networkPolicy.current(token) || authors.isEmpty()) return@collectLatest
                // A newer participant set cancels this wait: a burst of arrivals is one request.
                delay(PROFILE_BATCH_MS)
                if (lookupToken != token) {
                    lookupPool?.let { old -> if (old !== relay) old.stop() }
                    lookupPool = null; lookupToken = token; givenUp.clear()
                }
                val wanted = profileAuthorsToAsk(authors, _room.value.profiles.keys, givenUp)
                if (wanted.isEmpty()) return@collectLatest
                val profileTransport = lookupPool ?: (if (route.nearby) relay ?: return@collectLatest
                    else RelayPool(distinctRelays(activeRelays + PROFILE_RELAYS), ordinaryRelaySockets(), scope).also { it.start() })
                lookupPool = profileTransport
                profilePool = profileTransport
                run {
                    collectPublicProfiles(wanted,
                        current = { networkPolicy.current(token) && _room.value.profilesEnabled && _room.value.roomId == derived.roomId },
                        subscribe = { keys -> profileTransport.subscribe(listOf(Filter(kinds = listOf(0), authors = keys, limit = keys.size))) },
                        now = ::epochSeconds,
                    ) { author, profile ->
                        _room.update { state ->
                            if (!networkPolicy.current(token) || !state.profilesEnabled || state.roomId != derived.roomId) state else {
                                val old = state.profiles[author]
                                if (old != null && (old.createdAt > profile.createdAt || (old.createdAt == profile.createdAt && old.eventId >= profile.eventId))) state
                                else state.copy(profiles = state.profiles + (author to profile))
                            }
                        }
                    }
                    // Asked in full and not found: not asked again this session.
                    givenUp += wanted.filter { it !in _room.value.profiles }
                }
            } } finally {
                lookupPool?.let { pool -> if (pool !== relay) pool.stop(); if (profilePool === pool) profilePool = null }
            }
        }
        if (nodeRuntime != null) nodeRuntime.start() else relay?.start()
        // Whether this device answers requests to join with the room's link, and if not, why not:
        // a link held by a delegation from the device that made it stops being answered here when
        // the delegation lapses, while the link still shows.
        val admission = record.admissionStatus(epochSeconds())
        val persistentLink = record.invitation?.invitation?.persistent == true
        Log.i(dev.forgesworn.kithmoot.session.ADMISSION_LOG, "room=${record.id.take(8)} admission=$admission persistent=$persistentLink")
        val canMint = rotation == null && node == null && !persistentLink && admission is dev.forgesworn.kithmoot.storage.AdmissionStatus.Unavailable &&
            record.joinUrl.isNotEmpty() && !anonymousProfile && record.authority != null
        _room.update { it.copy(inviteNote = if (rotation != null) "Share this invitation privately. The host approves each new device."
            else dev.forgesworn.kithmoot.ui.room.inviteNote(admission, persistentLink, canMint), canMintOwnLink = canMint,
            linkDoor = dev.forgesworn.kithmoot.ui.room.linkDoor(record.invitation == null, persistentLink, admission,
                knocks = record.invitation?.invitation?.ownerApprovedRoom == record.id)) }
        record.host(epochSeconds())?.let { host ->
            val approved = rotation?.let { change ->
                {
                    roomEpochs.get(record.id)?.takeIf {
                        it.phase == EpochPhase.ACTIVE && it.currentEpoch == live.epochKeys().epoch
                    }?.let { OwnerApprovedRoomEpoch(RoomEpoch(it.currentEpoch, it.currentSecret), change.rotatedAt) }
                }
            }
            if (approved == null) {
                invitationHostJob = serveInvitation(scope, transport, host, secret) { live.epochKeys().epoch }
            } else scope.launch {
                live.epochState.collect { state ->
                    if (session !== live || roomInvitationHost?.invitation != host.invitation) return@collect
                    invitationHostJob?.cancel()
                    if (state is dev.forgesworn.kithmoot.session.RoomEpochState.Active) {
                        invitationHostJob = serveInvitation(scope, transport, host, secret, approved,
                            letsStraightIn = { record.askFirstState != null && letsStraightIn(record.id, roomWork) }) { live.epochKeys().epoch }
                    }
                }
            }
            if (relay != null && host.invitation.persistent && host.delegation.isEmpty() && record.policy?.members.isNullOrEmpty()) {
                // A room that is anonymous or sheltered behind a Bothy keeps
                // exactly its own relays, as savedRoomRelays does.
                val linkRelays = if (anonymousProfile || linkConsents.all().any { it.roomId == record.id }) emptyList() else record.invitation?.relays.orEmpty()
                // Every copy says what the first said: self-destruct sticks, so a copy without it would only confuse.
                keepGroupInvitationAlive(scope, relay, host, secret, linkRelays, activeRelays, record.ends,
                    record.roomRelays.takeIf { record.roomRelaysSigned && !keepsOwnRelays(record) }, record.destruct)
            }
        }
        if (node == null && relay != null && nativeEntry == null) readRoomRelaysOnce(scope, relay, record)
        record.ends?.let { ends -> endConferenceAt(live, scope, ends, record.id) }
        if (freshNearby == null) live.join() else {
            freshNearby.join(live)
            savedRooms.saveNew(record)
            _start.update { it.copy(savedRooms = savedRoomSummaries()) }
        }
        if (nativeEntry != null) {
            val q = nativeEntry.binding.let { b -> dev.forgesworn.kithmoot.epoch.RoomRekeyBinding(
                b.room, b.authority, b.device, b.meshScope, b.relays, b.route) }
            val controller = nativeEntry.start(live, NativeKeeperEndpoints(q, nearby, relay), scope,
                { session === live && nativeKeeperEntry === nativeEntry && appVisible })
            nativeKeeperController = controller
            fun attached() = session === live && nativeKeeperEntry === nativeEntry &&
                nativeKeeperController === controller && appVisible
            scope.launch {
                controller.hosting.collect { hosting ->
                    val share = if (attached() && hosting.canShareInvitation) withContext(Dispatchers.IO) {
                        try { nativeEntry.sharingRoom(hosting) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { null }
                    } else null
                    if (share != null && attached() && controller.hosting.value == hosting) {
                        savedRoom = share
                        _start.update { it.copy(savedRooms = savedRooms.list()) }
                    }
                    _room.update { state ->
                        if (attached() && controller.hosting.value == hosting && state.roomId == record.id &&
                            state.nativeHosting?.binding?.pin == hosting.binding.pin)
                            state.copy(nativeHosting = hosting,
                                joinUrl = share?.let { selectedWebApp.roomLink(it.joinUrl) }.orEmpty(),
                                letInAsks = if (hosting.canShareInvitation) controller.unknownParticipants.value
                                    .map { p -> LetInAsk(p, letInLabel(p)) } else emptyList()) else state
                    }
                    if (attached() && hosting.lifecycle in setOf(NativeHostingLifecycle.RETIRED, NativeHostingLifecycle.CLOSED)) {
                        withContext(Dispatchers.IO) {
                            try {
                                if (attached()) {
                                    val current = savedRooms.get(record.id)
                                    if (current != null && current.nativeAuthority?.pin == hosting.binding.pin && !current.retired) {
                                        val repaired = savedRooms.update(record.id) { stored ->
                                            if (stored.nativeAuthority?.pin == hosting.binding.pin) stored.invitationRetired() else stored
                                        }
                                        if (attached()) savedRoom = repaired
                                        _start.update { it.copy(savedRooms = savedRoomSummaries()) }
                                    }
                                }
                            } catch (cancel: CancellationException) { throw cancel }
                            catch (_: Exception) {
                                _room.update { if (attached()) it.copy(notice =
                                    "The invitation is retired. Its saved-room label could not be updated; reopen to try again.") else it }
                            }
                        }
                    }
                }
            }
            scope.launch {
                controller.unknownParticipants.collect { participants ->
                    _room.update { if (attached()) it.withNativeUnknownApprovals(participants.map { p -> LetInAsk(p, letInLabel(p)) }) else it }
                }
            }
            scope.launch {
                controller.state.collect { state ->
                    if (state == NativeKeeperController.State.Failed || state == NativeKeeperController.State.Suspended)
                        _room.update { if (attached()) it.copy(notice = "Room hosting is paused. Reopen the room to inspect its saved state.") else it }
                    if (state is NativeKeeperController.State.Closed && attached())
                        viewModelScope.launch(Dispatchers.IO) { roomClosed(record.id) }
                }
            }
        }
        loadRoomSharing(live, record, scope)
        if (deliveredLedger != null) scope.launch {
            kotlinx.coroutines.flow.combine(live.delivered, live.participants, live.chat) { confirmed, people, chat ->
                dev.forgesworn.kithmoot.session.deliveredTicks(confirmed, who.participant,
                    people.map { it.participant to it.agent }, chat, policy?.members)
            }.distinctUntilChanged().collect { ticks ->
                _room.update { if (session === live) it.copy(delivered = ticks, deliveredMembersFixed = policy?.members != null) else it }
            }
        }
        if (delivery != null) scope.launch {
            live.deliveryTicks.collect { ticks ->
                val states = ticks.mapValues { it.value.state }
                _room.update { if (session === live) it.copy(deliveryTicks = states) else it }
            }
        }
        if (pendingChat != null) {
            // The list follows the journal; a message leaves it when it shows in the chat.
            scope.launch {
                live.pendingChats.collect { list ->
                    _room.update { if (session === live) it.copy(pendingChats = list, chatPending = list.isNotEmpty()) else it }
                }
            }
            scope.launch(Dispatchers.IO) {
                live.chat.collectLatest { if (live.pendingChats.value.isNotEmpty()) live.reconcilePendingChats() }
            }
            scope.launch(Dispatchers.IO) {
                try {
                    live.refreshPendingChats()
                    live.reconcilePendingChats()
                    // Not the person's Retry: a message past its automatic offers stays as it is.
                    // The first session on the node after a move sends what waited for it, as Retry would.
                    if (live.pendingChat()) retryPendingChat(pressed = node?.existing != null && resendHeldAfterMove.remove(record.id))
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    _room.update { if (session === live) it.copy(
                        chatSendError = error.message ?: "A message remains on this phone. Retry when connected.") else it }
                }
            }
        }
        Log.i(
            JOIN_LOG,
            "joined room=${derived.roomId.take(8)} device=${who.devicePubkey.take(8)} " +
                "relaysUp=${relay?.connected?.value?.size ?: 0}/${activeRelays.size} " +
                "outbox=${relay?.outboxDepth() ?: -1} " +
                "epoch=${live.epochState.value.javaClass.simpleName} openMs=${android.os.SystemClock.elapsedRealtime() - openBegan}",
        )
        // Everything below is what makes a room a room: the shared work
        // journal, the monitor claim, notifications, the tiles and chat
        // collectors, the relay counter and the media engine. All of it used
        // to be abandoned outright when the room opened at a non-active epoch
        // - one `return@withLock` - and nothing ever came back for it. The
        // only route out was the person pressing Join and being told audio and
        // video were "still starting", which was true and stayed true.
        //
        // So it is a block that runs at an active epoch, which is almost
        // always at once, and otherwise waits on the epoch state itself rather
        // than on a timer that fires once and gives up.
        val activate: suspend () -> Unit = {
            if (!anonymousProfile) {
                // Verification, replay and encrypted persistence must not run on the UI thread.
                val workScope=CoroutineScope(scope.coroutineContext+Dispatchers.IO)
                val liveEpoch=live.epochKeys()
                val migrationGrants=linkedMapOf<String,JsonObject>()
                var migrationDestination:JsonObject?=announcedNode?.wire
                var migrationAt=announcedNode?.event?.createdAt ?: Long.MIN_VALUE
                val followBackoff=dev.forgesworn.kithmoot.node.NodeFollowBackoff()
                fun grants()=synchronized(migrationGrants) { migrationGrants.values.toList() }
                fun followDestination() { migrationDestination?.let { followExistingNodeDestination(record,live,it,::grants,followBackoff) } }
                if(node==null) withContext(Dispatchers.Main.immediate) { if(session===live) followCurrentDestination=live to ::followDestination }
                val work = RoomWork(record.id,derived.roomKey,who,quiet?:transport,
                    AssignmentVault(getApplication(),record.id,who.participant),workScope,policy,
                    initialTrafficRoomId=liveEpoch.id,initialTrafficRoomKey=liveEpoch.key,
                    authority=record.authority,initialRoomRelays=record.roomRelayRecord,
                    onRoomRelays={ relaysRecord,sentAt -> onRoomRelaysReceived(record.id,relaysRecord,sentAt) },
                    initialRoomStorage=record.roomStorageRecord,
                    onRoomStorage={ storageRecord,_ -> onRoomStorageReceived(record.id,storageRecord) },
                    onStorageGrant={ event -> offerStorageGrant(record.id,event) },
                    ends=record.ends,nodeRoom=node,
                    legacyInvitationRoom = node == null && nativeEntry == null && record.invitation != null &&
                        route.internet && !isDmPolicy(policy),
                    onNodeDestination={raw ->
                        if(node==null) when(val seen=dev.forgesworn.kithmoot.node.viewNodeDestination(record,raw,epochSeconds())) {
                            is dev.forgesworn.kithmoot.node.NodeDestinationView.Followable -> {
                                if(seen.node.event.createdAt>=migrationAt) {
                                    migrationDestination=raw;migrationAt=seen.node.event.createdAt
                                    noteAnnouncedNode(record,live,seen.node)
                                }
                                followDestination()
                            }
                            is dev.forgesworn.kithmoot.node.NodeDestinationView.Unconfirmed ->
                                noteUnconfirmedNode(live,dev.forgesworn.kithmoot.node.NodeFollowWords.unconfirmed(seen.host))
                            dev.forgesworn.kithmoot.node.NodeDestinationView.Unverified ->
                                noteUnconfirmedNode(live,dev.forgesworn.kithmoot.node.NodeFollowWords.UNVERIFIED)
                            null -> Unit
                        }
                    },
                    onNodeGrant={raw ->
                        if(node==null) {
                            val id=(raw["id"] as? JsonPrimitive)?.content
                            if(id!=null) {
                                synchronized(migrationGrants) { migrationGrants[id]=raw;while(migrationGrants.size>128)migrationGrants.remove(migrationGrants.keys.first()) }
                                followDestination()
                            }
                        }
                    },
                    initialEpoch=liveEpoch.epoch,
                    initialRoomName=record.sharedName,
                    // Kept here, only on a device holding the room's owner key: the
                    // earlier of its start and its node record's signing. A room made
                    // on the node and saved here without its name, as one this phone
                    // was let into was until 12 November 2026, takes the account list's.
                    firstName=node?.let { nodeRoomFirstName(record.name.takeIf { name -> it.existing != null || dev.forgesworn.kithmoot.ui.start.hasOwnName(name,record.id) }
                        ?: accountListedName(record.id,record.participant) ?: record.name,record.id,nodeRuntime?.keeper!=null,
                        listOfNotNull(record.startsAt,it.event.createdAt).min()) },
                    initialRoomLogo=logoSeed?.record,
                    initialRoomLogoEpoch=logoSeed?.epoch,
                    onRoomLogo={ shared,epoch -> onRoomLogoReceived(record,live,shared,epoch) },
                    rekeyedAt={ epoch -> rekeyTimes[epoch] ?: runCatching { roomEpochs.rekeyAt(record.id, epoch)?.createdAt }.getOrNull() },
                    onRoomName={ shared -> onRoomNameReceived(record.id, shared) },
                    onRename={ rename -> onRenameRead(derived.roomId, rename) },
                    onMeetingNews={ news -> if (session === live) onMeetingNews(news) },
                    // The room's own key, only on the device that made it: the
                    // one device that may run its calls as meetings.
                    authoritySecretKey=epochAuthorityHost?.inviterSecretKey ?: nodeCustody?.rootKey,
                    recordingStops=recordingApplication.recordingStops,
                    participantRecordingCall={live.currentCall()?.id},
                    stageCall = { live.currentCall()?.id },
                    stageParticipants = { live.participants.value },
                    participantRecordingCompatible={live.currentCall()?.id?.let(live::participantRecordingCompatible)==true},
                    participantRecordingPublisher={state,allowed -> live.publishLiveRecordingConfirmed(state,allowed)},
                    liveRecordingPublisher=if(quiet==null)null else { state,allowed ->
                        live.publishLiveRecordingConfirmed(state) {
                            allowed() && (!state.recording.notice.on || live.currentCall()?.id?.let(live::liveRecordingCompatible)==true)
                        }
                    })
                roomWork=work
                record.pendingModerationAt?.let { version ->
                    try {
                        work.publishInitialModeration(version, record.pendingLiveAudio)
                        if (nodeCustody?.pendingModerationAt == version) {
                            nodeStore.update(who.participant, record.id) { current ->
                                if (current.pendingModerationAt == version) current.without("pendingModerationAt", "pendingLiveAudio") else current
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        throw RoomRecoveryException("Moderation could not be confirmed. Reopen this room to retry.")
                    }
                    savedRooms.update(record.id) { it.withPendingModeration(null) }?.let { savedRoom = it }
                    withContext(Dispatchers.Main.immediate) { adoptMeeting(work.meeting.state.value) }
                }
                // Every room has its board, as on the web, except a quiet one, which says why (as decided for the
                // web), and those whose route this app cannot yet give one: a Bothy or other single-box route, which
                // grants the board's stream at activation, and nearby rooms.
                if(quiet==null&&standaloneConsent==null&&route==RoomRoute.INTERNET&&(node==null||node.existing!=null))
                    withContext(Dispatchers.Main.immediate) { if(session===live) startRoomBoard(record.id,live,who,transport,policy,record.ends,isDmPolicy(policy)) }
                if(node==null&&migrationDestination!=null) {
                    // Known from an earlier visit: follow now, and again each time the room's relays come back.
                    withContext(Dispatchers.Main.immediate) { followDestination() }
                }
                if(node==null) relay?.let { routePool -> scope.launch {
                    routePool.connected.map { it.isNotEmpty() }.distinctUntilChanged().drop(1).collect { up ->
                        if(up) withContext(Dispatchers.Main.immediate) { followNodeAfterReconnect(::followDestination) }
                    }
                } }
                nodeRuntime?.keeper?.let { keeper -> scope.launch(Dispatchers.IO) {
                    // Whoever this room's history shows, less the removed, is known to its keeper's
                    // journal, so a device of theirs that missed the move is let in without asking.
                    live.chat.map { messages -> messages.mapTo(HashSet()) { it.participant.lowercase() } }.distinctUntilChanged().collect { seen ->
                        val removed = live.removedParticipants().mapTo(HashSet()) { it.lowercase() }
                        runCatching { keeper.learnMembers((seen + roomMembers.knownParticipants(record.id)).filter { it !in removed }) }
                    }
                } }
                if(node==null||node.existing!=null)startGroupFiles(record,who,work,scope)
                work.followLiveRecording(live.liveRecording)
                work.followParticipantRecordings(live.participantRecordings)
                scope.launch { work.recordingStopPending.collect { pending ->
                    _room.update { if (roomWork === work) it.copy(recordingStopPending = pending != null) else it }
                } }
                scope.launch { work.meeting.state.collect { snapshot -> if (roomWork === work) adoptMeeting(snapshot) } }
                scope.launch { work.studioRoles.collect { roles ->
                    _room.update { current ->
                        if (roomWork === work) current.copy(
                            delegatedStageRole = roles?.roles?.get(current.selfParticipant)?.canManageStage == true,
                            studioOwner = roles?.owner,
                        ) else current
                    }
                } }
                scope.launch {
                    val joined = _room.map { if (it.onCall) live.currentCall()?.id else null }.distinctUntilChanged()
                    combine(work.studioEdits, work.studioRoles, work.meeting.state, live.epochState, joined) { _, _, _, epoch, call ->
                        work.currentMix()?.takeIf {
                            call == it.scope.call &&
                                (epoch as? dev.forgesworn.kithmoot.session.RoomEpochState.Active)?.epoch?.toLong() == it.scope.epoch
                        }
                    }.collect { mix ->
                        _room.update { current ->
                            if (roomWork !== work) current
                            else current.copy(
                                roomMix = mix,
                                canProduceBroadcast = mix != null && route.internet && !anonymousProfile &&
                                    policy?.quiet != true && work.canProduceBroadcast(mix.scope),
                                mixError = current.mixError.takeIf { mix?.scope?.call == current.roomMix?.scope?.call },
                            )
                        }
                    }
                }
                if (!chatOnly && route.internet) live.broadcastGuest(work.meeting.state) {
                    appVisible && session === live && !callHeld.value
                }?.let { guest ->
                    broadcastGuest = guest
                    scope.launch(Dispatchers.IO) { guest.watch() }
                    scope.launch { guest.notice.collect { notice ->
                        _room.update { if (broadcastGuest === guest) it.copy(broadcastNotice = notice) else it }
                    } }
                    scope.launch { guest.producerNotice.collect { notice ->
                        _room.update { if (broadcastGuest === guest) it.copy(broadcastProducerNotice = notice) else it }
                    } }
                }
                // A notice that stops being reposted turns unconfirmed, then
                // goes, with nothing arriving to say so: the clock does.
                scope.launch { while (isActive) { delay(30_000); if (roomWork === work) showRecording() } }
                scope.launch { work.journal.state.collect { snapshot -> _room.update { if(roomWork===work)it.copy(work=snapshot)else it } } }
                scope.launch { work.actions.collect { actions -> _room.update { if(roomWork===work)it.copy(workActions=actions)else it } } }
                scope.launch { work.agentOffers.collect { offers ->
                    _room.update { if (roomWork === work) it.copy(agentOffers = offers) else it }
                } }
                scope.launch { work.invitationCloseKeeper.collect { keeper ->
                    _room.update { if (roomWork === work) it.copy(invitationCloseKeeper = keeper) else it }
                } }
                scope.launch { work.roomKeeper.collect { keeper ->
                    _room.update { if (roomWork === work) it.copy(roomKeeper = keeper) else it }
                } }
                followKeeperDoor(scope, record.id, live, work)
                scope.launch { work.error.collect { error -> if(error!=null)_room.update{if(roomWork===work)it.copy(workError=error)else it} } }
                scope.launch(Dispatchers.IO) {
                    try {work.open()} catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){_room.update {if(roomWork===work)it.copy(workError="Shared work could not connect. Check the room connection and try again.")else it}}
                }
            }
            // No speaker claim here. Opening a room is not going on a call, and
            // this runs straight after joining, before the roster can have
            // arrived: a claim stamped now outranked the one held by another of
            // this person's devices already on a call, and took its sound away
            // (11 November 2026). The speaker is claimed on Join instead, as the
            // web client's `currentClaims` does; see takeJoinRoles.

            // What the background inbox has seen does not alert again here.
            val known = if (chatOnly) emptyList() else withContext(Dispatchers.IO) { backgroundSeen(record) }
            if (!chatOnly) notifications.begin(record.id, record.name, who.participant, epochSeconds(), dev.forgesworn.kithmoot.session.isDmPolicy(record.policy), known)
            // The background service (service/BackgroundCallListenerService.kt)
            // skips any room open here: this coordinator already rings for it,
            // and this room shows its messages. What it received while the room
            // was closed is now read.
            withContext(Dispatchers.IO) { markBackgroundRead(record) }
            // Kept current while open, not only at open and close: if the process
            // dies with the room open, the restarted service must neither alert
            // what was read here again nor lose what alerted here unread.
            if (!chatOnly) notifications.inbox = { read, alerted, shown ->
                CoroutineScope(backgroundInboxWrites).launch {
                    runCatching {
                        val inbox = dev.forgesworn.kithmoot.storage.BackgroundInboxVault(getApplication(), record.id, record.participant, record.devicePubkey).inbox
                        inbox.rememberActivity(shown)
                        alerted.forEach(inbox::recordAlerted)
                        if (read) inbox.markRead(epochSeconds(), shown)?.let { pos -> noteReadPosition(record, pos) }
                    }
                }
            }
            markOpen(record.id)
            // Reply on this room's notification goes through this session, not a second connection.
            // Read once, off the main thread; whether its credential still lasts is asked at each post.
            val replyRoom = withContext(Dispatchers.IO) {
                dev.forgesworn.kithmoot.service.noticeReplyRoom(getApplication(), record.id, epochSeconds())
            }
            if (!chatOnly) notifications.replyable = {
                replyRoom != null && dev.forgesworn.kithmoot.notifications.canReplyFromNotice(replyRoom, epochSeconds())
            }
            val replier: suspend (String) -> dev.forgesworn.kithmoot.notifications.ReplyOutcome = { text -> replyFromNotice(live, text) }
            noticeReplier = record.id to replier
            dev.forgesworn.kithmoot.notifications.OpenRoomReplies.register(record.id, replier)
            scope.launch {
                // Roster-only emissions reuse the same chat list; resolving it
                // again for a notice is wasted work.
                var acceptedChat: List<dev.forgesworn.kithmoot.session.ChatMessage>? = null
                var declineCallId: String? = null
                val shownDeclines = mutableSetOf<String>()
                combine(live.participants, live.chat, live.ringDeclines) { people, chat, declines -> Triple(people, chat, declines) }
                    .collect { (people, chat, ringDeclines) ->
                        shownChat = chat
                        if (!chatOnly && chat !== acceptedChat) { acceptedChat = chat; notifications.accept(chat) }
                        // Best-effort, for the background call listener's caller
                        // label while the app is closed - see
                        // service/BackgroundParticipantCache.kt.
                        dev.forgesworn.kithmoot.service.BackgroundParticipantCache(getApplication()).remember(record.id, people)
                        // The names this room shows, so a ring can name its caller.
                        dev.forgesworn.kithmoot.notifications.CallerNames.remember(getApplication(), people.mapNotNull { person ->
                            val name = _room.value.profiles[person.participant]?.name
                                ?: person.devices.firstNotNullOfOrNull { it.name?.takeIf(String::isNotBlank) }
                            name?.let { person.participant to it }
                        }.toMap())
                        // The room's current call is the head of the same list
                        // every other client picks from - see RoomSession.calls.
                        val current = callsOf(people).firstOrNull()
                        val ownCall = live.currentCall()
                        if (declineCallId != ownCall?.id) {
                            declineCallId = ownCall?.id
                            shownDeclines.clear()
                            _room.update { it.copy(callDeclineNotice = null) }
                        }
                        if (session === live && ownCall != null && epochSeconds() - ownCall.since < 60) {
                            val declines = ringDeclines.filterValues { it == ownCall.id }.keys +
                                people.filter { person -> person.devices.any { it.callDeclined == ownCall.id } }.map { it.participant }
                            for (participant in declines) {
                                if (participant == who.participant || people.any { it.participant == participant && it.call?.id == ownCall.id } ||
                                    !shownDeclines.add(participant)) continue
                                val label = dev.forgesworn.kithmoot.notifications.CallerNames.label(getApplication(), participant)
                                _room.update { it.copy(callDeclineNotice = "$label declined the call.") }
                            }
                        }
                        val onCall = current?.devices.orEmpty()
                        // A person's devices answer as one: once any of them is
                        // on the call, none of the others rings for it, whoever
                        // started it, and a ring already going here stops as
                        // answered elsewhere.
                        val hereOnCall = onCall.contains(who.devicePubkey)
                        val elsewhereOnCall = dev.forgesworn.kithmoot.session.ownDeviceElsewhereOnCall(people, who.participant, who.devicePubkey, current?.id)
                        if (!route.nearby) callRinger.update(record.id, dev.forgesworn.kithmoot.ui.start.roomLabel(_room.value.name.ifBlank { record.name }, record.id), current?.id, current?.starter(people), who.participant,
                            joined = hereOnCall || elsewhereOnCall, since = current?.since, answeredElsewhere = elsewhereOnCall && !hereOnCall,
                            here = hereOnCall)
                        val ownAccount = _start.value.account
                        val ownMic = dev.forgesworn.kithmoot.session.micElsewhere(people, who.participant, who.devicePubkey)
                        _room.update { it.copy(
                            micElsewhere = ownMic != null,
                            micMutedElsewhere = ownMic == true,
                            tiles = buildTiles(people, who.participant, who.devicePubkey, cardNames, volumesFor(people)),
                            chat = chat,
                            agentParticipants = people.filter { it.agent }.map { it.participant }.toSet(),
                            soleOtherPerson = dev.forgesworn.kithmoot.session.soleOtherPerson(who.participant,
                                people.map { p -> p.participant to p.agent }, chat.mapTo(HashSet()) { m -> m.participant }, policy?.members),
                            callOtherDevices = onCall.count { device -> device != who.devicePubkey },
                            currentCall = current?.let { CallSummary(it.starter(people), it.participants.size, it.since, it.participants) },
                            privateConversationPeers = if (node == null && route.internet && !anonymousProfile && accountSigner != null && !isDmPolicy(policy) && quiet == null) {
                                people.map { it.participant }.filter { it != who.participant }
                            } else emptyList(),
                            roomInvitePeers = if (node == null && route.internet && !anonymousProfile && accountSigner?.pubkey == who.participant && quiet == null) {
                                people.filter { !it.agent && it.participant != who.participant }.map { it.participant }.distinct()
                            } else emptyList(),
                        ).withAccountName(ownAccount?.pubkey.orEmpty(), ownAccount?.profile?.name ?: ownAccount?.name) }
                        if (session === live) showRecording()
                    }
            }
            // A send waiting on the signer to renew this device's access says so
            // after a few seconds; a key held here renews long before that.
            scope.launch {
                live.credentialRenewalPending.collectLatest { pending ->
                    if (pending) delay(SIGNER_SLOW_MS)
                    if (session === live) _room.update { it.copy(chatWaitingForSigner = pending) }
                }
            }
            var previousUp = emptySet<String>()
            val retirementResend = RetirementResend()
            scope.launch {
                relay?.connected?.collect { up ->
                    anonymousTrace?.record(RelayTraceEvent.CONSUMER_OBSERVED,
                        up.size.toLong(), anonymousTrace.revision())
                    gate.withLock {
                        if (session !== live) {
                            anonymousTrace?.record(RelayTraceEvent.CONSUMER_REJECTED)
                            return@withLock
                        }
                        Log.i(
                            JOIN_LOG,
                            "relays up=${up.size}/${activeRelays.size} outbox=${(transport as? RelayPool)?.outboxDepth() ?: -1}",
                        )
                        _room.update { it.copy(relaysUp = up.size) }
                        anonymousTrace?.record(RelayTraceEvent.CONSUMER_APPLIED,
                            up.size.toLong(), _room.value.relaysUp.toLong())
                        // Only a room coming back from no relay at all tries at once, and that
                        // keeps its place in the count: a relay joining or leaving the set is
                        // not a reason to offer the same message to every relay again.
                        val cameBack = PendingChatRetry.reconnectTriggers(previousUp, up)
                        previousUp = up
                        // The transport's offline queue is bounded and expires. Offer durable
                        // retirements, including rotations made during this session, to each
                        // relay that connects and has not said OK to them, once, so a long
                        // outage cannot drop them and a bouncing relay cannot multiply them.
                        val retirements = savedRoom?.retirements.orEmpty()
                        if (retirements.isNotEmpty() && up.isNotEmpty()) {
                            if (relay != null && transport === relay) {
                                val byId = retirements.associateBy { it.id }
                                retirementResend.due(up, byId.keys.toList()) { id -> relay.acknowledgedBy(id) }
                                    .forEach { (id, urls) -> byId[id]?.let { relay.publishTo(it, urls) } }
                            } else if (cameBack) retirements.forEach(transport::publish)
                        }
                        // A phone that was offline may also have slept through its renewal.
                        if (up.isNotEmpty()) live.checkCredential(dev.forgesworn.kithmoot.session.CredentialMoment.TICK)
                        if (cameBack && _room.value.chatPending && pendingChat != null) {
                            scope.launch { retryPendingChat(auto = true) }
                        }
                    }
                }
            }
            nearbyOwner?.let { owner -> scope.launch {
                owner.link.state.collect { state ->
                    if (session === live) _room.update { it.copy(nearby = state) }
                }
            } }
            scope.launch {
                live.localRoles.collect { roles ->
                    // Another of your devices has taken the microphone. Let go of
                    // the hardware rather than sitting on a hot mic: the roster
                    // already stops anyone hearing this one, but a person looking at
                    // a lit microphone button believes they are being heard.
                    if (_room.value.micOn && !roles.holdsMic && roles.micDevice != null) {
                        engine?.localMedia?.stopMicrophone()
                    }
                }
            }

            if (!anonymousProfile && !chatOnly && standaloneConsent == null) {
                startMedia(live, scope, who)
                if (record.pendingLiveAudio && _room.value.liveAudio) scope.launch {
                    stage.first { it == Stage.ROOM }
                    if (session === live) {
                        showCallView()
                        joinCall(expectedRoom = record.id)
                    }
                }
            }
        }
        val epochAtOpen = live.epochState.value
        if (record.pendingModerationAt != null && epochAtOpen !is dev.forgesworn.kithmoot.session.RoomEpochState.Active) {
            throw RoomRecoveryException("Moderation is waiting for the secure room update. Reopen this room to retry.")
        }
        if (epochAtOpen is dev.forgesworn.kithmoot.session.RoomEpochState.Active) {
            Log.i(JOIN_LOG, "epoch active at open epoch=${epochAtOpen.epoch}")
            activate()
        } else {
            Log.i(JOIN_LOG, "epoch not active at open state=${epochAtOpen.javaClass.simpleName} - media waits for it")
            _room.update { it.copy(mediaStarting = true) }
            scope.launch {
                val settled = kotlinx.coroutines.withTimeoutOrNull(EPOCH_ACTIVATION_TIMEOUT_MS) {
                    live.epochState.first {
                        it is dev.forgesworn.kithmoot.session.RoomEpochState.Active ||
                            it is dev.forgesworn.kithmoot.session.RoomEpochState.Removed ||
                            it is dev.forgesworn.kithmoot.session.RoomEpochState.Closed
                    }
                }
                gate.withLock {
                    if (session !== live) return@withLock
                    if (settled is dev.forgesworn.kithmoot.session.RoomEpochState.Active) {
                        Log.i(JOIN_LOG, "epoch became active epoch=${settled.epoch} - starting the room")
                        _room.update { it.copy(mediaStarting = false) }
                        activate()
                    } else {
                        Log.i(JOIN_LOG, "epoch never became active settled=${settled?.javaClass?.simpleName ?: "timeout"}")
                        _room.update {
                            it.copy(
                                mediaStarting = false,
                                pendingCallAudio = null,
                                mediaFault = "This room did not finish its secure update, so audio and video could not start. Leave and open it again.",
                            )
                        }
                    }
                }
            }
        }
    }

    // Keep the wide RoomState constructor out of open's suspend state machine.
    // Combining its default arguments with the room-opening locals exceeded DEX's
    // short-register range and produced an invalid CadenceViewState reference in R8.
    private fun initialRoomState(
        roomId: String,
        record: SavedRoom,
        who: RoomIdentity,
        route: RoomRoute,
        secondary: Boolean,
        anonymousProfile: Boolean,
        activeRelays: List<String>,
        policy: dev.forgesworn.kithmoot.protocol.RoomPolicy?,
        projectContext: ProjectReference?,
        node: dev.forgesworn.kithmoot.protocol.NodeRoomRecord?,
        nodeRuntime: dev.forgesworn.kithmoot.node.NodeLiveRoom?,
        nativeEntry: NativeKeeperEntry?,
        quiet: QuietTransport?,
        cadenceAccess: CadenceAccess,
        standalone: Boolean,
        hasEpochAuthority: Boolean,
        announcedNode: dev.forgesworn.kithmoot.protocol.NodeRoomRecord?,
        nip77Ready: Boolean,
        discardedOldQuiet: Boolean,
        refusedRelays: Int,
        logo: dev.forgesworn.kithmoot.protocol.LogoImage?,
    ): RoomState {
        val rotation = record.ownerApprovedEpoch
        return RoomState(
            nodeFollow = announcedNode?.let { dev.forgesworn.kithmoot.node.NodeFollowWords.waiting(java.net.URI(it.origin).host) },
            pendingHeldForMove = announcedNode != null,
            nodeHosted = node?.let { dev.forgesworn.kithmoot.node.NodeHostedRoomView(java.net.URI(it.origin).host, nodeRuntime?.keeper != null,
                existingRoom = it.existing != null, destruct = it.existing?.destruct ?: true,
                pairedNode = usesPairedNode(who.participant, it)) },
            roomFilesLine = if (node != null && node.existing==null) "Files are off in this node room" else null,
            // The device's remembered choice, not the constructor's default:
            // this state becomes the camera's background when media starts.
            background = backgrounds.load(),
            roomId = roomId,
            roomAccessExpiresAt = who.credential.tagValue("expiration")?.toLongOrNull().takeIf { record.viaAccount },
            mute = roomNotifications.muteOf(roomId, epochSeconds()),
            route = route,
            nearby = nearbyOwner?.link?.state?.value,
            nativeHosting = nativeEntry?.let { NativeHostingState.starting(it.binding).let { state ->
                if (appVisible) state else state.paused()
            } },
            mediaRunning = !route.nearby && !standalone,
            name = record.name,
            logo = logo,
            projectContext = projectContext,
            joinUrl = if (nativeEntry == null) selectedWebApp.roomLink(record.joinUrl) else "",
            anonymous = anonymousProfile,
            relaysTotal = activeRelays.size,
            roomRelayUrls = activeRelays,
            lane = roomLane(activeRelays, anonymousProfile, ::circleRelaySet),
            privateConversation = isDmPolicy(policy),
            membersOnly = policy?.members?.isNotEmpty() == true,
            ownerApprovedAccess = rotation != null,
            privatePeer = dmPeer(policy, who.participant),
            chatLabel = record.chatLabel,
            chatOnly = chatOnly || standalone,
            profilesEnabled = node == null && networkPolicy.allowsNostr && route.internet && !anonymousProfile && display.getBoolean("publicProfiles", true),
            mirrorSelf = display.getBoolean(MIRROR_SELF, true),
            selfParticipant = who.participant,
            selfDevice = who.devicePubkey,
            secondary = secondary,
            quiet = quiet != null,
            quietCanSend = quiet?.canSend ?: true,
            cadence = if (quiet == null) null else initialCadenceView(cadenceAccess, roomId, who.devicePubkey),
            nip77 = if (node != null || anonymousProfile || standalone) null else Nip77ViewState(
                available = nip77Ready,
                detail = if (nip77Ready) "Compare up to 30 days of this room's outer event IDs with its verified Bothy. No messages move."
                    else "Connect this account-owned room to one verified Link-carried Bothy before comparing history.",
            ),
            canAddDevice = rotation == null && node == null && !standalone && route.internet && who is PrimaryIdentity && !anonymousProfile,
            canRotateInvitation = rotation == null && !standalone && route.internet && record.host(epochSeconds())?.delegation?.isEmpty() == true,
            canRecoverExposedLink = node == null && !standalone && route.internet && !route.nearby &&
                !anonymousProfile && !keepsOwnRelays(record) && record.invitation == null && record.policy?.quiet != true && who is PrimaryIdentity,
            canMoveRoomToNode = rotation==null&&node==null&&!standalone&&hasEpochAuthority&&accountSigner?.pubkey==who.participant&&nodeStore.pair(who.participant)!=null,
            roomMaker = rotation==null&&node==null&&!standalone&&hasEpochAuthority&&accountSigner?.pubkey==who.participant,
            canShowCard = node == null && !standalone && route.internet && who is PrimaryIdentity && !anonymousProfile,
            endsAt = record.ends,
            destruct = record.destruct,
            startsAt = record.startsAt,
            notice = listOfNotNull(
                "Standalone Wok carries text and presence only; calls and advanced room controls are off.".takeIf { standalone },
                "Messages retained under the previous room key were marked Conversation rekeyed.".takeIf { discardedOldQuiet },
                RoomRelays.refusalNotice(refusedRelays, torOnly = anonymousProfile),
            ).joinToString(" ").ifEmpty { null },
        )
    }

    /**
     * Build media once for this session, however many callers ask.
     *
     * Two do at a recovered epoch - the epoch-ready callback and the waiter
     * that starts the room when its epoch goes active - and "is there an
     * engine yet" is not a guard against them, because it only becomes true
     * after ICE and a factory. See [SingleBuild].
     */
    /**
     * Runs [read] on the IO dispatcher and adds where the time went to
     * [spent]: waiting for an IO thread, the read itself, and waiting for
     * this coroutine's own thread to take it back. A media start that took a
     * minute over two small reads said nothing about which of the three it was.
     */
    private suspend fun <T> timedIo(spent: LongArray, read: () -> T): T {
        val asked = android.os.SystemClock.elapsedRealtime()
        var started = asked
        var finished = asked
        val value = withContext(Dispatchers.IO) {
            started = android.os.SystemClock.elapsedRealtime()
            try { read() } finally { finished = android.os.SystemClock.elapsedRealtime() }
        }
        spent[0] += started - asked
        spent[1] += finished - started
        spent[2] += android.os.SystemClock.elapsedRealtime() - finished
        return value
    }

    /**
     * Drops the engine of a node call that has ended itself and builds another.
     *
     * Called under [mediaControlLock], when the call says it has ended and
     * again at Join. Without it the room keeps an engine whose call access is
     * closed: Join then "succeeds" onto a call that reaches nobody, until the
     * app is restarted. Returns true when a fresh engine is now being built.
     *
     * [join] is a Join to carry out when it is ready. It is remembered before
     * the build starts: a build that fails at once clears it, and one set
     * afterwards would never be cleared and would block every later Join.
     */
    private fun rebuildEndedNodeCall(live: RoomSession, join: CallJoinAudio? = null): Boolean {
        val managed = nodeManagedCall
        val media = engine
        if (!dev.forgesworn.kithmoot.ui.room.nodeCallNeedsRebuilding(session === live && live.nodeRoom != null,
                managed?.ended == true, media != null && managed?.engine === media)) return false
        if (mediaBuild.inFlight) return false
        val wasOnCall = _room.value.onCall
        Log.i(JOIN_LOG, "node call ended onCall=$wasOnCall")
        if (wasOnCall) leaveCall()
        stopNativeRecording()
        // Everything that watches the old engine goes with it. Left running, it
        // would go on writing that engine's empty pictures over the new one's.
        opening?.cancel()
        opening = null
        engine?.let(::disposeRoomMedia)
        engine = null
        _videos.value = emptyMap()
        _audioActivity.value = dev.forgesworn.kithmoot.media.CallAudioActivity()
        _room.update { it.copy(micOn = false, micMuted = false, cameraOn = false, screenOn = false, mediaFault = null,
            notice = if (wasOnCall) dev.forgesworn.kithmoot.ui.room.NODE_CALL_LAPSED else it.notice) }
        nodeCallWaitingFor = live
        return retryNodeCall(live, join)
    }

    /** A hidden room may lose its network for hours. Don't repeatedly ask for
     * relay logins there, or after Leave. Keep the retry tied to this session. */
    private fun retryNodeCall(live: RoomSession, join: CallJoinAudio? = null): Boolean {
        if (live.epochState.value !is dev.forgesworn.kithmoot.session.RoomEpochState.Active ||
            _room.value.conferenceEnded) return false
        if (!dev.forgesworn.kithmoot.ui.room.nodeCallMayRetry(session === live && nodeCallWaitingFor === live,
                engine != null, mediaBuild.inFlight)) return false
        val state = _room.value
        if (!dev.forgesworn.kithmoot.ui.room.shouldRestartNodeMedia(
                join != null, appVisible, state.mediaRunning && !state.joinBusy)) return false
        val restart = mediaRestart?.takeIf { it.first === live }?.second ?: return false
        nodeCallWaitingFor = null
        _room.update { it.retryNodeMedia(join) }
        restart()
        return true
    }

    private fun startMedia(live: RoomSession, scope: CoroutineScope, who: RoomIdentity) {
        if (session !== live || savedRoom?.route?.nearby == true) return
        mediaRestart = live to { startMedia(live, scope, who) }
        if (engine != null || mediaBuild.inFlight) return
        _room.update { it.copy(mediaStarting = true, callRelayConfigUnreadable = false) }
        opening = scope.launch {
            val begun = android.os.SystemClock.elapsedRealtime()
            Log.i(JOIN_LOG, "media build begins")
            // A join waiting on this build when it found no relay: asked about a member's relay once the build has ended.
            var askForJoin: Pair<CallJoinAudio, Long>? = null
            val installed = mediaBuild.build(
                held = { engine },
                make = make@{
                    if (live.nodeRoom != null) {
                        val runtime = nodeLiveRoom ?: return@make null
                        var made: dev.forgesworn.kithmoot.node.NodeManagedCall? = null
                        try {
                            val managed = withContext(Dispatchers.Default) {
                                runtime.call(getApplication(), live) { act { rebuildEndedNodeCall(live) } }.also { made = it }
                            }
                            if (session !== live || nodeLiveRoom !== runtime) { managed.dispose(); return@make null }
                            check(!managed.ended) { "Node call ended during setup" }
                            nodeCallWaitingFor = null
                            nodeManagedCall = managed
                            _room.update { it.copy(callHasRelay = true) }
                            return@make managed.engine
                        } catch (cancelled: CancellationException) { made?.dispose(); throw cancelled }
                        catch (failure: Exception) {
                            Log.w(JOIN_LOG, "node call not built: ${failure::class.java.simpleName}")
                            made?.dispose()
                            if (session === live && nodeLiveRoom === runtime) {
                                nodeCallWaitingFor = live
                                _room.update { it.nodeMediaFailed() }
                            }
                            return@make null
                        }
                    }
                    // Read when the call engine is built, as the web reads it at join: a change applies from the next room opened.
                    val hideIp = display.getBoolean(HIDE_IP_ON_CALLS, false)
                    val spent = LongArray(3)
                    val savedRelay = try {
                        timedIo(spent) { dev.forgesworn.kithmoot.media.CallRelayStore(getApplication()).read() }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        _room.update { it.copy(mediaStarting = false, pendingCallAudio = null,
                            mediaFault = "The saved call relay is unavailable. Save it again or remove it in Settings › Calls › Relay server, then reopen the room.",
                            callRelayConfigUnreadable = true) }
                        return@make null
                    }
                    // Never fall back to the default STUN server when the person's own can't be read.
                    val ownStun = if (hideIp) null else try {
                        timedIo(spent) { dev.forgesworn.kithmoot.media.CallStunStore(getApplication()).read() }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        _room.update { it.copy(mediaStarting = false, pendingCallAudio = null,
                            mediaFault = dev.forgesworn.kithmoot.media.CallStunConfig.UNREADABLE) }
                        return@make null
                    }
                    // Made before Spry is asked, so a Spry credential that lands before the engine exists is kept.
                    val selector = dev.forgesworn.kithmoot.media.CallIceSelector(savedRelay, hideIp, ownStun)
                    selector.onRelayChanged = { has -> _room.update { if (session === live) it.copy(callHasRelay = has) else it } }
                    iceSelector = selector
                    // Why the room's Spry relay could not be had, in its own words: a
                    // shared relay says so, this device's own pairing keeps its hint.
                    var spryRefusal: String? = null
                    if (savedRelay == null) {
                        // A relay-only call waits a few seconds for the room's owner to
                        // register this device before it refuses; an ordinary call starts and upgrades.
                        val spry = try { spryAccess?.prepare(patient = hideIp) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (refused: dev.forgesworn.kithmoot.media.SpryRequestException) { spryRefusal = refused.message; null }
                            catch (_: Exception) { null }
                        if (spry != null) selector.updateSpry(spry)
                    }
                    // Relay-only with nothing else but a public relay chosen: built with no servers, logged in at join.
                    val publicChosen = selector.discoveredMayStart() && publicRelaysMayRun()
                    val discoveredChosen = hideIp && publicChosen
                    discoveredAtBuild = discoveredChosen
                    // No relay of the person's own, no Spry node and no public relay chosen: ForgeSworn's default
                    // relay, from a login asked for within four seconds. Any failure leaves STUN alone.
                    defaultTurnAtBuild = !publicChosen && selector.defaultTurnMayStart()
                    if (defaultTurnAtBuild) {
                        val login = dev.forgesworn.kithmoot.media.DefaultTurn.obtain()
                        Log.i(JOIN_LOG, "default turn ${if (login != null) "ok" else "none"} afterMs=${android.os.SystemClock.elapsedRealtime() - begun}")
                        if (login != null) selector.updateDefaultTurn(login.relay)
                    }
                    val ice = selector.initial(discoveredChosen)
                    if (ice == null) {
                        iceSelector = null
                        Log.w(JOIN_LOG, "media not built: relay-only and no relay")
                        relayMissingFor = live
                        val pending = _room.value
                        askForJoin = pending.pendingCallAudio?.let { it to joinRevision.get() }
                        _room.update { it.copy(mediaStarting = false, pendingCallAudio = null, mediaFault = spryRefusal ?: HIDE_IP_NO_RELAY) }
                        return@make null
                    }
                    Log.i(JOIN_LOG, "ice resolved servers=${ice.size} turn=${ice.count { server -> server.urls.any { it.startsWith("turn") } }} relayOnly=$hideIp afterMs=${android.os.SystemClock.elapsedRealtime() - begun} ioWaitMs=${spent[0]} readMs=${spent[1]} resumeMs=${spent[2]}")
                    _room.update { if (session === live) it.copy(
                        callHasRelay = dev.forgesworn.kithmoot.media.CallIceServers.hasRelay(ice), callRelayOnly = hideIp,
                    ) else it }
                    withContext(Dispatchers.Default) {
                        runCatching { WebRtcEngine(getApplication(), live, this@launch, ice, relayOnly = hideIp) }
                    }.getOrElse { failure ->
                        iceSelector = null
                        Log.w(JOIN_LOG, "media failed to build after ${android.os.SystemClock.elapsedRealtime() - begun}ms", failure)
                        _room.update { it.copy(
                            mediaStarting = false,
                            pendingCallAudio = null,
                            mediaFault = "Audio and video are unavailable on this device: " +
                                (failure.message ?: failure::class.java.simpleName),
                        ) }
                        null
                    }
                },
                install = { media ->
                    synchronized(mediaControlLock) {
                        if (session !== live || engine != null) return@synchronized false
                        Log.i(JOIN_LOG, "media built in ${android.os.SystemClock.elapsedRealtime() - begun}ms")
                        media.microphoneGate = microphoneGate
                        media.prioritiseSpeech(display.getBoolean(PRIORITISE_SPEECH, true))
                        engine = media
                        iceSelector?.attach { servers -> media.updateIceServers(servers) }
                        if (media.localMedia.usesFrontCamera() != diagnosticCameraFront) media.localMedia.switchCamera()
                        media.localMedia.onScreenShareStopped = { stopScreenShare() }
                        media.localMedia.onCameraLost = { if (appVisible) cameraLost(media.localMedia) }
                        media.localMedia.onBackgroundTrouble = { message -> showNotice(message) }
                        media.localMedia.onFacePrivacyStatus = { mode, message ->
                            _room.update { if (it.background.face == mode) it.copy(facePrivacyStatus = message) else it }
                        }
                        media.localMedia.setBackground(_room.value.background)
                        media.localMedia.setAppVisible(appVisible)
                        // A Join pressed while there was nothing to join with.
                        // It was remembered rather than refused, and this is
                        // where it happens - no second tap, no timer.
                        if (_room.value.callJoinPending && live.requireFleetwing != display.getBoolean(REQUIRE_FLEETWING, false)) {
                            _room.update { it.copy(pendingCallAudio = null) }
                            note(FLEETWING_REOPEN)
                        }
                        val state = _room.value
                        val installedState = state.withCallMedia()
                        media.setCallActive(installedState.mediaRunning, installedState.callSoundOff)
                        media.start()
                        _room.update { it.withCallMedia() }
                        state.pendingCallAudio?.let { audio ->
                            Log.i(JOIN_LOG, "remembered join carried out now that media exists")
                            adoptRoomCall(pressed = true)
                            takeJoinRoles(live, audio)
                        }
                        true
                    }
                },
            )
            if (!installed) {
                askForJoin?.let { (audio, revision) -> askMemberRelay(live, audio, revision) }
                return@launch
            }
            val media = engine ?: return@launch
            // A default relay login lasts an hour and a room stays open far longer: renewed well inside its life,
            // as the web does (ICE_REFRESH_MS). A renewal that fails keeps the last good login.
            if (live.nodeRoom == null && defaultTurnAtBuild) iceSelector?.let { selector ->
                launch {
                    while (isActive) {
                        delay(DEFAULT_TURN_REFRESH_MS)
                        if (session !== live || iceSelector !== selector) break
                        val fresh = dev.forgesworn.kithmoot.media.DefaultTurn.renew()
                        Log.i(JOIN_LOG, "default turn refresh ${if (fresh != null) "ok" else "kept last"}")
                        if (fresh != null && session === live && iceSelector === selector) selector.updateDefaultTurn(fresh.relay)
                    }
                }
            }
            // A discovered public relay belongs to this device's time on the call: applied at join, dropped at leave.
            iceSelector?.takeIf { live.nodeRoom == null }?.let { selector ->
                launch {
                    val route = publicRelayRoute(live, selector, this, discoveredAtBuild)
                    publicRoute = route
                    // The route acts only on a change, so a room opening off a call ends nothing.
                    _room.map { it.onCall }.distinctUntilChanged().collect { on ->
                        if (session === live && iceSelector === selector) route.onCallChanged(on)
                    }
                }
            }
            launch { media.fleetwingNotice.collect { note -> _room.update { if (session === live) it.copy(fleetwingNotice = note) else it } } }
            launch { media.connections.collect { connections -> _room.update { if (session === live) it.copy(mediaConnections = connections) else it } } }
            launch {
                media.speechPause.collect { pause ->
                    _room.update { if (session === live && engine === media) it.copy(speechPause = pause) else it }
                }
            }
            launch { dev.forgesworn.kithmoot.ui.room.stuckLinks(media.connections).collect { stuck -> _room.update { if (session === live) it.copy(mediaStuck = stuck) else it } } }
            launch {
                media.speakingGain = { device ->
                    live.participants.value.firstOrNull { p -> p.devices.any { it.device == device } }
                        ?.let { person ->
                            val gain = callVolume.gainFor(person.participant).toDouble()
                            val mix = _room.value.roomMix
                            mix?.playbackGain("${person.participant}:${Roles.MIC}", gain) ?: gain
                        } ?: 1.0
                }
                val micLive = _room.map { it.micOn && !it.micMuted }.distinctUntilChanged()
                combine(media.speakingDevices, media.selfSpeaking, micLive, live.participants, meetingState) { devices, self, micOn, people, meeting ->
                    val mine = self && micOn
                    // Nobody off the stage is shown speaking: they are not heard.
                    people.filter { p -> p.devices.any { it.device in devices } && meetingAllows(meeting.meeting, p.participant) }.map { it.participant }.toSet() +
                        (if (mine) setOf(who.participant) else emptySet())
                }.distinctUntilChanged().collect { speaking ->
                    _room.update { if (session === live) it.copy(speaking = speaking) else it }
                }
            }

            launch {
                combine(media.audioActivity, live.participants, meetingState, callHeld) { levels, people, meeting, held ->
                    dev.forgesworn.kithmoot.media.CallAudioActivity(
                        microphone = levels.microphone.takeUnless { held },
                        microphoneWaveform = levels.microphoneWaveform.takeUnless { held }.orEmpty(),
                        microphones = if (held) emptyMap() else levels.microphones.filterKeys { device ->
                            people.any { it.micDevice == device && !it.micMuted && !meetingGated(meeting.meeting, it.participant) }
                        },
                        roomId = live.room.roomId,
                        microphoneHearsOthers = levels.microphoneHearsOthers && !held,
                        microphoneSample = levels.sample.takeIf { !held && levels.microphoneWaveform.isNotEmpty() } ?: 0,
                        privateMicrophone = levels.privateMicrophone,
                    )
                }.collect { if (session === live) _audioActivity.value = it }
            }

            launch {
                combine(media.remoteTracks, media.localMedia.tracks, live.participants, meetingState, callHeld) { arrived, local, people, meeting, _ ->
                    // In meeting mode a picture from anybody off the stage is
                    // not shown, whatever their app sends: see protocol/Meeting.kt.
                    val remote = arrived.filter { !meetingGated(meeting.meeting, ownerOf(it.device, people)) }
                    // Role, not the WebRTC track id, is the tile's identity:
                    // a receiver's track id never matches the sender's once a
                    // slot is swapped, and a renegotiation mints a fresh one
                    // regardless. The roster's advertised trackId->role
                    // mapping is what ties a live receiver back to the slot
                    // it fills. See resolveRemoteByRole and H5 in the call
                    // reliability spec.
                    val roleForTrackId: (String, String) -> String? = { device, trackId ->
                        people.firstNotNullOfOrNull { participant ->
                            participant.tracks.firstOrNull { it.device == device && it.trackId == trackId }?.role
                        }
                    }
                    buildMap {
                        putAll(
                            resolveRemoteByRole(
                                remote = remote.filter { it.track is VideoTrack },
                                device = { it.device },
                                trackId = { it.trackId },
                                receiving = { it.receiving },
                                roleForTrackId = roleForTrackId,
                                valueFor = { it.track as VideoTrack },
                                declaredRole = { it.role },
                                // A face before a screen, as the web client guesses.
                                advertisedRoles = { device ->
                                    val advertised = people.flatMap { it.tracks }.filter { it.device == device }.map { it.role }
                                    listOf(Roles.CAMERA, Roles.SCREEN).filter { it in advertised }
                                },
                            ),
                        )
                        for (track in local) (track.track as? VideoTrack)?.let { put(roleKey(who.devicePubkey, track.role), it) }
                    }
                }.collect {
                    _videos.value = it
                    if (session === live && engine === media) refreshRecordingVideo(media, live)
                }
            }
            launch {
                media.localMedia.tracks.map { local -> local.any { it.role == Roles.MIC } }
                    .distinctUntilChanged().drop(1).collect { hasMicrophone ->
                        if (!hasMicrophone && engine === media) CallMicrophoneService.stop(getApplication())
                    }
            }
            launch {
                media.audioRouting.loudspeakerOn.collect { on ->
                    _room.update { if (session === live && engine === media) it.copy(loudspeakerOn = on) else it }
                }
            }
            launch {
                combine(media.localMedia.tracks, media.remoteTracks, live.localRoles, callHeld, media.output) { local, remote, roles, held, output ->
                    val listeningHere = output.listeningHere(roles, held)
                    _room.update { if (session === live && engine === media && media.output.value === output) it.copy(listeningHere = listeningHere) else it }
                    !held && (local.any { it.microphoneOn } || (listeningHere && remote.any { it.track is AudioTrack }))
                }.distinctUntilChanged().collect { active -> media.audioRouting.setActive(active && media.callActive) }
            }
            launch { dev.forgesworn.kithmoot.telecom.CallTelecom.audio.collect { media.audioRouting.handToTelecom(it) } }
            launch {
                val receivers = remoteAudioPlayback()
                val mixAndVolume = combine(_room.map { it.roomMix }.distinctUntilChanged(), personalVolumeChanged, ::Pair)
                val playback = combine(live.localRoles, media.output, ::Pair)
                combine(media.remoteTracks, live.participants, playback, callHeld, meetingState) { remote, people, (roles, output), held, meeting ->
                    val listeningHere = output.listeningHere(roles, held)
                    val byDevice = people.flatMap { person -> person.devices.map { it.device to person } }.toMap()
                    val mine = people.firstOrNull { it.participant == who.participant }?.devices?.map { it.device }?.toSet().orEmpty()
                    val callId = live.currentCall()?.id
                    output to remote.filter { it.receiving }.mapNotNull { track ->
                        val audio = track.track as? AudioTrack ?: return@mapNotNull null
                        val person = byDevice[track.device]
                        val role = track.role ?: person?.tracks?.firstOrNull { it.device == track.device && it.trackId == track.trackId }?.role
                        val play = shouldPlayRemoteAudio(track.device, mine, listeningHere, person, role, callId) &&
                            !meetingGated(meeting.meeting, person?.participant)
                        val participant = person?.participant
                        val source = if (participant != null && (role == Roles.MIC || role == Roles.SCREEN_AUDIO)) "$participant:$role" else null
                        PlaybackInput(audio, play, participant, source)
                    }
                }.combine(mixAndVolume) { (output, inputs), (mix, _) -> Triple(output, inputs, mix) }.collect { (output, inputs, mix) ->
                    if (media.output.value !== output || !media.callActive) return@collect
                    val activeMix = mix?.takeIf { it.scope.call == live.currentCall()?.id }
                    val recording = mutableMapOf<AudioTrack, Double>()
                    receivers.apply(inputs.map { input ->
                        if (!input.play) return@map input.track to null
                        val personal = input.participant?.let(callVolume::gainFor)?.toDouble() ?: 1.0
                        recording[input.track] = personal
                        input.track to (activeMix?.playbackGain(input.source, personal) ?: personal)
                    })
                    media.playbackApplied(output)
                    // The recording uses this original call's authorised
                    // playback sources, including hold/monitor/meeting gates.
                    // Outgoing microphone mute and app mixing happen inside
                    // WebRtcEngine before its recording callback.
                    val compatible = !live.requiresLiveRecordingWarnings || live.currentCall()?.id?.let(live::liveRecordingCompatible)==true
                    runCatching { media.setRecordingInputs(
                        if (compatible) recording else emptyMap(),
                        localAllowed = compatible && media.callActive && !callHeld.value &&
                            meetingAllows(meetingState.value.meeting, who.participant),
                    ) }.onFailure { stopNativeRecording(); note("Recording stopped: ${it.message ?: "audio capture failed"}") }
                    if(!compatible && synchronized(nativeRecordingLock) {nativeRecordingStarting || nativeRecordingOwner!=null}) {
                        stopNativeRecording()
                        note("Recording stopped. Everyone on this call needs a current KithMoot version before it can be recorded.")
                    }
                }
            }
            launch { media.localMedia.tracks.collect(::onLocalTracks) }
            launch {
                live.agentDevices.collect { agents ->
                    _room.update { it.copy(agentCount = agents.size) }
                    applyAudience(media, agents)
                }
            }
            launch {
                val annotationScope = this
                live.annotations.collect { remote ->
                    val label = live.participants.value
                        .firstOrNull { it.participant == remote.participant }
                        ?.devices?.firstNotNullOfOrNull { it.name }
                        ?: shortId(remote.participant)
                    shareMarks.remember(remote.annotation, MarkAuthor(remote.participant, label))
                    pushShareMarks()
                    ensureMarksTicking(scope = annotationScope)
                }
            }
        }
    }

    fun drawOnShare(annotation: dev.forgesworn.kithmoot.protocol.ScreenAnnotation) {
        val live = session ?: return
        val scope = sessionScope ?: return
        if (!dev.forgesworn.kithmoot.protocol.isValidScreenAnnotation(annotation) ||
            _room.value.tiles.none { tile -> tile.videos.any { it.role == Roles.SCREEN && it.trackId == annotation.shareId } }) return
        shareMarks.remember(annotation, MarkAuthor(live.identity.participant, "You"))
        pushShareMarks()
        ensureMarksTicking(scope)
        scope.launch(Dispatchers.Default) {
            for (device in live.remoteDevices.value) {
                if (session !== live) break
                runCatching { live.sendSignal(device, dev.forgesworn.kithmoot.protocol.SignalBody(
                    type = "annotation", roomId = live.room.roomId, annotation = annotation)) }
            }
        }
    }

    /** Recomputes every share's live marks and publishes them, so a fade in
     *  progress is visible without waiting for the next stroke to arrive. */
    private fun pushShareMarks() {
        val ids = shareMarks.shareIds()
        _room.update { it.copy(shareMarks = ids.associateWith { id -> shareMarks.alive(id) }) }
        engine?.localMedia?.localScreenTrack?.id()?.let { id -> shareDrawingOverlay.paint(id, shareMarks.alive(id)) }
    }

    /** Keeps [pushShareMarks] running while any mark is still fading, and
     *  stops on its own the moment none are - a fixed timer would either
     *  tick for ever or need its own separate teardown. */
    private fun ensureMarksTicking(scope: CoroutineScope) {
        if (marksTicker?.isActive == true) return
        marksTicker = scope.launch {
            while (shareMarks.any()) {
                delay(100)
                pushShareMarks()
            }
        }
    }

    /** Tear down peer connections before an old epoch can continue media exchange. */
    private fun disposeRoomMedia(media: WebRtcEngine) {
        if (engine === media) CallMicrophoneService.stop(getApplication())
        shareDrawingOverlay.close()
        val managed = nodeManagedCall
        if (managed?.engine === media) { managed.dispose(); nodeManagedCall = null }
        else { runCatching { media.stop() }; runCatching { media.dispose() } }
    }

    private fun stopMediaForEpoch() {
        nodeCallWaitingFor = null
        stopNativeRecording()
        opening?.cancel()
        opening = null
        dropCallRelays()
        engine?.let(::disposeRoomMedia)
        engine = null
        _videos.value = emptyMap()
        _audioActivity.value = dev.forgesworn.kithmoot.media.CallAudioActivity()
        _room.update { it.copy(micOn = false, micMuted = false, cameraOn = false, screenOn = false, agentCount = 0) }
    }

    /**
     * A conference room open at its end stops there: the call and the
     * session close, nothing more is signed (it would already have lapsed on
     * every relay that honours NIP-40), and the room says it has ended. The
     * screen stays, so what was said can still be read until it is left.
     */
    private fun endConferenceAt(live: RoomSession, scope: CoroutineScope, ends: Long, roomId: String) {
        scope.launch {
            val wait = (ends - epochSeconds()) * 1000
            if (wait > 0) kotlinx.coroutines.delay(wait)
            withContext(NonCancellable + Dispatchers.IO) {
                val ended = gate.withLock {
                    if (session !== live) return@withLock false
                    val ended = conferenceEndedMessage(ends)
                    _videos.value = emptyMap()
                    _audioActivity.value = dev.forgesworn.kithmoot.media.CallAudioActivity()
                    try { live.leave() } finally { closeSession() }
                    _room.update { it.copy(conferenceEnded = true, canRotateInvitation = false, onCall = false, mediaRunning = false, callSoundOff = false,
                        micOn = false, micMuted = false, cameraOn = false, screenOn = false, notice = ended) }
                    true
                }
                // A room that self-destructs does not stay to be read: it goes.
                if (ended && runCatching { savedRooms.get(roomId)?.destruct == true }.getOrDefault(false)) {
                    viewModelScope.launch(Dispatchers.IO) { selfDestruct(roomId) }
                }
            }
        }
    }

    /** How many of this visit's epoch trouble lines have been dismissed. */
    private var epochTroubleDismissed = 0

    private fun observeSavedConversation(record: SavedRoom, live: RoomSession, scope: CoroutineScope,
        archive: ConversationHistory, arrivals: kotlinx.coroutines.channels.Channel<Pair<Int, ChatMessage>>,
        overflow: java.util.concurrent.atomic.AtomicBoolean) {
        fun current(epoch: Int) = session === live && (live.epochState.value as? dev.forgesworn.kithmoot.session.RoomEpochState.Active)?.epoch == epoch &&
            (!record.viaAccount || _start.value.account?.pubkey == record.participant) && _room.value.roomUpdate !in setOf("removed", "closed")
        fun save(epoch: Int, batch: List<ChatMessage>, checked: Long? = null) {
            if (!current(epoch)) return
            val state = runCatching { archive.merge(epoch, batch, epochSeconds(), checked) { current(epoch) } }.getOrNull()
            _room.update { if (current(epoch)) it.copy(savedConversation = state) else it }
        }
        scope.launch(Dispatchers.IO) {
            dev.forgesworn.kithmoot.relay.drainInBatches(arrivals) { batch ->
                batch.groupBy { it.first }.forEach { (epoch, rows) -> save(epoch, rows.map { it.second }) }
            }
        }
        scope.launch(Dispatchers.IO) {
            combine(live.epochState, live.historyChecked) { state, checked -> state to checked }.collect { (state, checked) ->
                val active = state as? dev.forgesworn.kithmoot.session.RoomEpochState.Active
                if (active == null) {
                    _room.update { if (session === live) it.copy(savedConversation = null) else it }
                    if (state is dev.forgesworn.kithmoot.session.RoomEpochState.Removed || state is dev.forgesworn.kithmoot.session.RoomEpochState.Closed) {
                        _start.update { it.copy(offlineRoom = null) }
                        archive.forget()
                    }
                } else if (current(active.epoch)) {
                    reader = Reader(record.id, active.epoch, archive)
                    save(active.epoch, emptyList(), checked?.takeIf { it.first == active.epoch && !overflow.get() }?.second)
                }
            }
        }
    }

    private fun observeRoomEpoch(live: RoomSession, scope: CoroutineScope) {
        val closedRoom = savedRoom?.id
        epochTroubleDismissed = 0
        scope.launch {
            live.historyCatchUp.collect { view ->
                if (session === live) _room.update { it.copy(historyCatchUp = view) }
            }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(live.epochGaps, live.epochConflicts, ::epochTroubleLines).collect { lines ->
                if (session !== live) return@collect
                _room.update { it.copy(epochTrouble = lines.drop(epochTroubleDismissed)) }
            }
        }
        scope.launch {
            live.epochState.collect { state ->
                if (session !== live) return@collect
                Log.i(JOIN_LOG, "epoch state=${state.javaClass.simpleName}")
                when (state) {
                    is dev.forgesworn.kithmoot.session.RoomEpochState.Active -> _room.update { it.withEpochProgress(state) }
                    is dev.forgesworn.kithmoot.session.RoomEpochState.Updating -> _room.update { it.withEpochProgress(state) }
                    is dev.forgesworn.kithmoot.session.RoomEpochState.RecoveryNeeded -> {
                        savedRoom?.takeIf { it.ownerApprovedEpoch != null }?.let { record ->
                            withContext(Dispatchers.IO) { persistLiveRoom(record.id) { it.withEpochHint(state.expectedEpoch) } }
                        }
                        _room.update {
                            // Asking on its own, nothing to press; once that wait has run out, Retry asks again.
                            if (state.waitingToBeLetIn) it.copy(movedOn = state.expectedEpoch,
                                roomUpdate = if (state.askingOnItsOwn) "letin" else "letin-waited", notice = null)
                            else it.copy(movedOn = state.expectedEpoch, roomUpdate = "recovery", notice = "${state.reason}. Nothing will be sent under the old room key.")
                        }
                    }
                    is dev.forgesworn.kithmoot.session.RoomEpochState.Removed -> {
                        stopRoomSharing()
                        roomWork?.close(); invitationHostJob?.cancel(); roomInvitationHost = null
                        _room.update { it.copy(movedOn = state.epoch, roomUpdate = "removed", canRotateInvitation = false, notice = "You were removed from this room") }
                    }
                    is dev.forgesworn.kithmoot.session.RoomEpochState.Closed -> {
                        stopRoomSharing()
                        roomWork?.close(); invitationHostJob?.cancel(); roomInvitationHost = null
                        _room.update { it.copy(movedOn = state.epoch, roomUpdate = "closed", canRotateInvitation = false, notice = "This room was closed") }
                        closedRoom?.let { id ->
                            if (savedRoom?.nativeAuthority == null) viewModelScope.launch(Dispatchers.IO) { roomClosed(id) }
                            // Native destruction follows the controller's durable Closed state above.
                        }
                    }
                }
            }
        }
    }

    /**
     * Turn "agents can hear me" on or off, and act on it now.
     *
     * The rule is applied to every connection this device holds, so an agent
     * that was receiving stops receiving at once rather than at the next
     * renegotiation - and one that arrives later is judged by the same rule
     * when its connection is opened.
     */
    fun setAgentsMayHear(on: Boolean) {
        _room.update { it.copy(agentsMayHear = on) }
        val media = engine ?: return
        applyAudience(media, session?.agentDevices?.value ?: emptySet())
    }

    private fun applyAudience(media: WebRtcEngine, agents: Set<String>) {
        media.setAudience(mediaAudience(agents, _room.value.agentsMayHear))
    }

    /** This device's remembered call volume for every one of `people`, for the tiles. */
    private fun volumesFor(people: List<dev.forgesworn.kithmoot.session.Participant>): Map<String, Float> =
        people.associate { it.participant to callVolume.gainFor(it.participant) }

    /**
     * Set how loud `participant` is on this device only, and act on it now.
     *
     * Remembered for next time (see media/CallVolume.kt), reflected on their
     * tile at once, and pushed straight to every one of their live remote
     * audio tracks - not just the next renegotiation. This is only ever a
     * multiplier: the room's own rules about which tracks may actually play
     * (one of a person's own devices, or a device that has left) are decided
     * in the `remoteTracks` combine in [startMedia] and always win, because a
     * disabled track renders no audio whatever its gain is set to.
     */
    suspend fun readCallConnections(): dev.forgesworn.kithmoot.media.CallConnectionsSnapshot {
        val live = session ?: return dev.forgesworn.kithmoot.media.CallConnectionsSnapshot(listOf("No active call."))
        val media = engine
        val state = _room.value
        val room = mutableListOf(state.nodeHosted?.let { "KithMoot room node · ${it.host}" } ?: "Room messaging relays")
        room += "Connected relays: ${state.relaysUp} of ${state.relaysTotal}"
        room += relayUrls.mapNotNull { runCatching { java.net.URI(it).host }.getOrNull() }.distinct().map { "Configured · $it" }
        // Counts only: whether scheduled call relay login renewals kept connections.
        media?.nodeRotationCounts()?.let { (kept, replaced) ->
            room += "Call relay login renewals: $kept kept the connection · $replaced replaced it"
        }
        val observed = media?.callConnections().orEmpty()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        check(session === live && engine === media) { "Call changed" }
        val people = live.participants.value
        return dev.forgesworn.kithmoot.media.CallConnectionsSnapshot(room, observed.map { (device, connection) ->
            val person = people.firstOrNull { p -> p.devices.any { it.device == device } }
            val tile = state.tiles.firstOrNull { it.participant == person?.participant }
            val name = if (tile?.isSelf == true) "Your other device" else tile?.cardName?.takeIf { it.isNotBlank() }
                ?: tile?.name?.takeIf { it.isNotBlank() } ?: "Somebody"
            val index = person?.devices?.indexOfFirst { it.device == device } ?: 0
            dev.forgesworn.kithmoot.media.NamedCallConnection(name, "Device ${index + 1}", connection)
        })
    }

    fun setCallVolume(participant: String, gain: Float) {
        val clamped = CallVolume.clamp(gain)
        callVolume.setGain(participant, clamped)
        _room.update { state ->
            state.copy(tiles = state.tiles.map { if (it.participant == participant) it.copy(callVolume = clamped) else it })
        }
        personalVolumeChanged.update { it + 1 }
    }

    private data class PlaybackInput(val track: AudioTrack, val play: Boolean, val participant: String?, val source: String?)

    /** Reads saved consent only. No owner or export authority is restored. */
    private suspend fun loadRoomSharing(live: RoomSession, record: SavedRoom, scope: CoroutineScope) {
        if (record.route != RoomRoute.MIXED || record.anonymous || record.policy?.quiet == true || record.destruct || chatOnly) return
        withContext(Dispatchers.IO) {
            val endpoints = pool?.describe()?.map(::canonicalRelayUrl)?.sorted().orEmpty()
            if (endpoints.size !in 1..8 || linkConsents.all().any { it.roomId == record.id }) return@withContext
            val probe = RoomForwardingBinding(record.id, record.participant, record.devicePubkey,
                RoomNearbyDiscovery.scope(record.id), endpoints, setOf(record.participant))
            if (!live.forwardingProfileMatches(probe)) return@withContext
            val stored = runCatching { RoomSharingVault(getApplication(), record.id, record.participant, record.devicePubkey).selection() }
            synchronized(sharingLock) {
                if (session !== live || !appVisible) return@synchronized
                val selected = stored.getOrNull()?.let { it.pending ?: it.current }?.senders.orEmpty()
                _room.update { it.copy(sharing = RoomSharingState(selected = selected, candidates = selected.sorted(),
                    relays = endpoints, previouslySaved = stored.getOrNull() != null,
                    error = if (stored.isFailure) "Saved sharing settings could not be read. Sharing remains off." else null)) }
            }
            scope.launch(Dispatchers.IO) {
                combine(live.participants, live.chat) { people, chat ->
                    (people.map { it.participant } + chat.map { it.participant }).filter { it != record.participant }
                }.collect { people -> synchronized(sharingLock) {
                    if (session === live) _room.update { state -> state.copy(sharing = state.sharing?.let {
                        it.copy(candidates = (it.selected.sorted() + people.distinct().sorted()).distinct().take(500))
                    }) }
                } }
            }
        }
    }

    /** Invalidate dispatch before cancelling jobs or closing any supplied path. */
    fun stopRoomSharing() = synchronized(sharingLock) {
        sharingGeneration++
        sharingWatch?.cancel(); sharingWatch = null
        sharingOwner?.close(); sharingOwner = null
        _room.update { state -> state.copy(sharing = state.sharing?.copy(enabled = false, busy = false)) }
    }

    fun selectSharingParticipant(participant: String, approved: Boolean) = synchronized(sharingLock) {
        val state = _room.value.sharing ?: return@synchronized
        if (participant !in state.candidates || (approved && state.selected.size >= 32 && participant !in state.selected)) return@synchronized
        stopRoomSharing()
        _room.update { room -> room.copy(sharing = room.sharing?.copy(
            selected = if (approved) state.selected + participant else state.selected - participant, error = null)) }
        prepareRoomSharing(enable = false)
    }

    fun startRoomSharing() = prepareRoomSharing(enable = true)

    private fun prepareRoomSharing(enable: Boolean) {
        val record: SavedRoom
        val live: RoomSession
        val mesh: RoomMeshTransport
        val internet: RelayPool
        val scope: CoroutineScope
        val binding: RoomForwardingBinding
        val ticket: Long
        synchronized(sharingLock) {
            val selection = _room.value.sharing ?: return
            if (selection.busy || selection.enabled || (enable && selection.selected.isEmpty())) return
            if (selection.relays.size !in 1..8) {
                _room.update { it.copy(sharing = it.sharing?.copy(error = "Sharing supports up to eight selected Internet connections.")) }
                return
            }
            record = savedRoom ?: return; live = session ?: return
            mesh = nearbyTransport ?: return; internet = pool ?: return; scope = sessionScope ?: return
            binding = RoomForwardingBinding(record.id, record.participant, record.devicePubkey,
                RoomNearbyDiscovery.scope(record.id), selection.relays, selection.selected)
            stopRoomSharing(); ticket = sharingGeneration
            _room.update { it.copy(sharing = it.sharing?.copy(busy = true, error = null)) }
        }
        // No disk, network or radio work in this guard: transport dispatch calls it.
        val selected = {
            val state = _room.value
            sharingGeneration == ticket && appVisible && _stage.value == Stage.ROOM && session === live &&
                nearbyTransport === mesh && pool === internet && sessionScope === scope &&
                savedRoom?.id == binding.room && state.route == RoomRoute.MIXED && !state.anonymous && !state.quiet &&
                !state.destruct && !state.chatOnly && !state.onCall && !state.callChanging &&
                !state.conferenceEnded && state.movedOn == null && state.sharing?.selected == binding.senders &&
                internet.describe().map(::canonicalRelayUrl).sorted() == binding.relays
        }
        scope.launch(Dispatchers.IO) { sharingPreparation.withLock {
            var ledger: dev.forgesworn.kithmoot.session.RoomForwardingLedger? = null
            try {
                check(selected())
                ledger = RoomSharingVault(getApplication(), record.id, record.participant, record.devicePubkey).prepare(binding)
                synchronized(sharingLock) {
                    check(selected())
                    if (!enable) {
                        _room.update { it.copy(sharing = it.sharing?.copy(busy = false)) }
                        return@withLock
                    }
                    val owner = RoomChatForwarder.start(record, linkConsents, live, mesh, internet,
                        checkNotNull(ledger), scope, selected)
                    sharingOwner = owner; ledger = null // The owner now closes this ledger.
                    _room.update { it.copy(sharing = it.sharing?.copy(enabled = true, busy = false, previouslySaved = true)) }
                    sharingWatch = scope.launch(Dispatchers.IO) watch@ {
                        while (isActive) {
                            delay(1_000)
                            synchronized(sharingLock) {
                                if (sharingGeneration != ticket) return@watch
                                if (owner.isFailed() || !selected() || !live.forwardingProfileMatches(binding)) {
                                    stopRoomSharing()
                                    _room.update { it.copy(sharing = it.sharing?.copy(error =
                                        "Connection sharing stopped. Reopen its settings to resume when the room is ready.")) }
                                    return@watch
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { synchronized(sharingLock) {
                if (sharingGeneration == ticket) {
                    stopRoomSharing()
                    _room.update { it.copy(sharing = it.sharing?.copy(error =
                        "Connection sharing could not start. The room must be active and its saved sharing state intact.")) }
                }
            } } finally { ledger?.close() }
        } }
    }

    fun leave() = leaveWith(null)

    /**
     * The room's Leave dialog: as [leave], and where this device shared its
     * Spry relay here, a request to stop sharing is queued first. Back
     * navigation and room switches use [leave] and queue nothing.
     */
    fun leaveRoom() {
        val access = spryAccess
        leaveWith(access?.let { spry -> suspend {
            // Leaving goes ahead whatever happens here; only this coroutine's own cancellation stops it.
            try { withContext(Dispatchers.Main.immediate) { reportLeave(spry.leave(), spry.pairingKind()) } }
            catch (_: Exception) { currentCoroutineContext().ensureActive() }
        } })
    }

    private fun leaveWith(before: (suspend () -> Unit)?) {
        if (!entering.tryAcquire()) {
            // The gate is held by an entry that has not finished. Saying so on
            // the room's own snackbar is the point: a Leave tap that does
            // nothing and says nothing is indistinguishable from a frozen app.
            note("This room is still opening. Leave will work in a moment.")
            Log.i(JOIN_LOG, "leave refused reason=room-still-opening")
            return
        }
        val live = session
        stopNativeRecording()
        // Withdraw the native authority before the screen changes or IO leave
        // starts; a queued approval/retry must not keep hosting behind Home.
        nativeKeeperEntry?.close()
        stopRoomSharing()
        // The screen changes at once; the last announce and the teardown are a
        // signature and a pile of socket closes, and nobody should watch them.
        _videos.value = emptyMap()
        _audioActivity.value = dev.forgesworn.kithmoot.media.CallAudioActivity()
        _room.value = RoomState(background = backgrounds.load())
        _stage.value = Stage.START
        _start.update { it.copy(busy = true) }
        val began = android.os.SystemClock.elapsedRealtime()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val sessionJob = sessionScope?.coroutineContext?.get(Job)
                gate.withLock { try { before?.invoke(); live?.leave() } finally { closeSession() } }
                sessionJob?.join()
            } finally {
                entering.release()
                Log.i(JOIN_LOG, "left room teardownMs=${android.os.SystemClock.elapsedRealtime() - began}")
                _start.update { it.copy(busy = false) }
                refreshSavedRooms()
            }
        }
    }

    fun retryRoomUpdate() {
        val record = savedRoom ?: return
        val live = session ?: return
        if (sessionScope == null) return
        if (_room.value.roomUpdate == "letin-waited") {
            // Nobody let this device in while it asked on its own: ask again, for another while.
            viewModelScope.launch(Dispatchers.IO) {
                try { live.retryEpoch() }
                catch (cancel: CancellationException) { throw cancel }
                catch (error: Exception) { _room.update { it.copy(notice = error.message) } }
            }
            return
        }
        if (_room.value.roomUpdate !in setOf("updating", "recovery")) return
        if (record.ownerApprovedEpoch != null) {
            if (_room.value.roomUpdate != "recovery") return
            leave()
            if (_stage.value == Stage.START) {
                _start.update { it.copy(joinUrl = record.joinUrl) }
                guestAdmissionGate.prepare(record.joinUrl, record.name, _start.value.account?.shownName.orEmpty(),
                    persona = _start.value.account?.pubkey, savedPersona = record.participant.takeIf { record.viaAccount }, hostApproves = true)
            }
            return
        }
        _room.update { it.copy(notice = "Retrying the secure room update…") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (roomEpochs.get(record.id)?.phase == EpochPhase.PENDING_CADENCE_RETIREMENT) {
                    val oldJob = gate.withLock { if (session === live) sessionScope?.coroutineContext?.get(Job)
                        .also { closeSession() } else null }
                    oldJob?.join()
                    val saved = savedRooms.get(record.id) ?: throw RoomRecoveryException("This room is no longer saved on this device")
                    openSaved(saved)
                    return@launch
                }
                live.retryEpoch()
                if (!anonymousRoom && live.epochState.value is dev.forgesworn.kithmoot.session.RoomEpochState.Active && roomWork == null) {
                    val oldJob = gate.withLock { if (session === live) sessionScope?.coroutineContext?.get(Job)
                        .also { closeSession() } else null }
                    oldJob?.join()
                    val saved = savedRooms.get(record.id) ?: throw RoomRecoveryException("This room is no longer saved on this device")
                    openSaved(saved)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (session == null) {
                    _room.value = RoomState(background = backgrounds.load())
                    _stage.value = Stage.START
                    _start.update {
                        it.copy(error = error.message ?: "The secure room update is still unavailable. Open the room to retry.")
                    }
                } else {
                    _room.update { it.copy(roomUpdate = "recovery", notice = error.message ?: "The secure room update is still unavailable. Try again.") }
                }
            }
        }
    }

    private fun closeSession(keepEntry: Boolean = false) {
        _room.value.composerDraft?.let { composer ->
            closingChatComposer = composer.close()
            _room.update { it.copy(composerDraft = null) }
        }
        val lease = openMarks.take()
        nodeManagedCall?.let { managed -> managed.dispose(); if (engine === managed.engine) engine = null }; nodeManagedCall = null
        nodeLiveRoom?.close(); nodeLiveRoom = null
        ordinaryRoomNetwork = null
        roomTrace?.record(RelayTraceEvent.SESSION_CLOSE)
        roomTrace = null
        stopNativeRecording()
        nativeKeeperEntry?.let { entry ->
            session?.holdKeeperStartup(); entry.close()
            nativeKeeperEntry = null; nativeKeeperController = null
            val previous = closingKeeper
            closingKeeper = CoroutineScope(Dispatchers.IO).launch { previous?.join(); entry.stop() }
        }
        stopRoomSharing()
        stopGroupFiles()
        roomWork?.close()
        roomWork = null
        broadcastGuest?.retire()
        broadcastGuest = null
        _room.update { it.copy(broadcastNotice = null) }
        stopRoomBoard()
        meetingState.value = MeetingSnapshot()
        consentedRecording = null
        askedRecordingConsent = null
        memberRelayAsk = null
        relayMissingFor = null
        dev.forgesworn.kithmoot.ui.room.forgetProfilePictures()
        opening?.cancel()
        opening = null
        // Both belong to the call's instance; a chat-only room has neither.
        if (!chatOnly) {
            ScreenShareService.stop(getApplication())
            CallMicrophoneService.stop(getApplication())
        }
        dropCallRelays()
        engine?.let(::disposeRoomMedia)
        engine = null
        marksTicker?.cancel()
        marksTicker = null
        shareMarks = ShareMarks()
        quietTransport?.stop()
        quietTransport = null
        nearbyTransport?.close()
        nearbyTransport = null
        nearbyOwner?.let { owner -> owner.close(); closingNearby = owner }
        nearbyOwner = null
        pool?.stop()
        profilePool?.stop()
        profilePool = null
        pool = null
        // An opening that never reached its room is let go now; one that did
        // is let go below, once what it read is written through.
        if (lease != null && lease.roomId != savedRoom?.id) lease.release()
        // A chat-only room beside a call has no notifications of its own, so it reads through as before.
        val readThrough = chatOnly || notifications.closeReadsThrough()
        if (!chatOnly) notifications.end(keepNotice = !readThrough)
        callRinger.end()
        lastCallId = null
        // At once, unlike the registry's unmark below: a reply arriving now takes the background path.
        noticeReplier?.let { (id, replier) -> dev.forgesworn.kithmoot.notifications.OpenRoomReplies.unregister(id, replier) }
        noticeReplier = null
        // Read through now before the background service takes the room back,
        // or its catch-up would count messages already shown here. A room that
        // was not being read keeps what it alerted unread: the inbox already
        // knows what it read and alerted while open, so the service re-posts
        // only that.
        val shown = shownChat
        shownChat = emptyList()
        savedRoom?.let { closed -> CoroutineScope(backgroundInboxWrites).launch {
            // Released whatever the write-through does: a lease never released
            // keeps the room from the background listener, and from ringing.
            try { if (readThrough) markBackgroundRead(closed, shown) }
            finally { if (lease?.roomId == closed.id) lease.release() }
        } }
        session = null
        nodeCallWaitingFor = null
        mediaRestart = null
        identity = null
        savedRoom = null
        nip77Plan = null
        roomSecret = null
        roomInvitation = null
        roomInvitationHost = null
        invitationHostJob?.cancel()
        invitationHostJob = null
        // closeSession can run more than once; only the first close of a Tor-only room counts.
        synchronized(torOnlyHoldLock) {
            if (torOnlySessionHeld) { torOnlySessionHeld = false; AccountWriteHold.process.torOnlyRoomClosed() }
            anonymousRoom = false
        }
        if (!keepEntry) releaseTorOnlyEntry()
        sessionScope?.coroutineContext?.get(Job)?.cancel()
        sessionScope = null
    }

    override fun onCleared() {
        savedRoomObservation.close()
        closeWorkspaceActivity()
        stopRoomSharing()
        if (!chatOnly) dev.forgesworn.kithmoot.telecom.CallTelecom.callLeft()
        boxDiscovery.close()
        super.onCleared()
        closeSession()
    }

    /** Runs a control off the main thread. Every one of them ends in a signature. */
    private val mediaControlLock = Any()

    private fun act(block: () -> Unit) {
        viewModelScope.launch(Dispatchers.Default) { synchronized(mediaControlLock) { block() } }
    }

    fun submitWork(assignment:String?,operation:kotlinx.serialization.json.JsonObject,head:String?) {
        val work=roomWork?:return
        if(_room.value.workBusy)return
        _room.update{it.copy(workBusy=true,workError=null)}
        val request=dev.forgesworn.kithmoot.crypto.Entropy.bytes(16).toHex()
        sessionScope?.launch(Dispatchers.IO) {
            try {work.journal.submit(assignment,operation,request,head)
                _room.update{if(roomWork===work)it.copy(workCompleted=it.workCompleted+1)else it}
            }catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){_room.update{if(roomWork===work)it.copy(workError=error.message?:"The update could not be confirmed")else it}}
            finally{_room.update{if(roomWork===work)it.copy(workBusy=false)else it}}
        }
    }
    fun retryWork() {
        val work=roomWork?:return
        if(_room.value.workBusy)return
        _room.update{it.copy(workBusy=true,workError=null)}
        sessionScope?.launch(Dispatchers.IO) {
            try{work.journal.retry();_room.update{if(roomWork===work)it.copy(workCompleted=it.workCompleted+1)else it}}
            catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){_room.update{if(roomWork===work)it.copy(workError=error.message?:"The saved update could not be confirmed")else it}}
            finally{_room.update{if(roomWork===work)it.copy(workBusy=false)else it}}
        }
    }
    fun refreshWorkActions() {
        val work=roomWork?:return
        sessionScope?.launch(Dispatchers.IO){try{if(!work.journal.state.value.ready)work.journal.refreshHistory();work.refreshActions();_room.update{if(roomWork===work)it.copy(workError=null)else it}}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){_room.update{if(roomWork===work)it.copy(workError="Agent discovery could not be refreshed")else it}}}
    }

    suspend fun refreshRoomAgentOffers(roomId: String) {
        val work = roomWork?.takeIf { _room.value.roomId == roomId }
            ?: error("The room is still connecting.")
        withContext(Dispatchers.IO) { work.refreshActions() }
    }

    suspend fun requestRoomAgent(roomId: String, offer: dev.forgesworn.kithmoot.session.RoomAgentOffer) {
        val live = session?.takeIf { _room.value.roomId == roomId }
            ?: error("The room changed.")
        val work = roomWork ?: error("The room is still connecting.")
        withContext(Dispatchers.IO) {
            work.requestAgent(offer) {
                session === live && roomWork === work && _room.value.movedOn == null &&
                    live.participants.value.any { it.participant == offer.host }
            }
        }
    }

    internal fun requestInvitationRoomClose(roomId: String, keeper: String) {
        val live = session ?: return
        val work = roomWork ?: return
        val state = _room.value
        val active = live.epochState.value as? dev.forgesworn.kithmoot.session.RoomEpochState.Active ?: return
        if (state.roomId != roomId || state.invitationCloseKeeper != keeper || state.invitationCloseBusy) return
        val scope = sessionScope ?: return
        fun attached() = session === live && roomWork === work
        _room.update { it.copy(invitationCloseBusy = true) }
        scope.launch(Dispatchers.IO) {
            var notice: String? = null
            try {
                work.requestInvitationRoomClose(keeper, active.epoch) {
                    attached() && live.epochState.value == active && !_room.value.conferenceEnded &&
                        appVisible && live.participants.value.any { it.participant == keeper && it.agent }
                }
                notice = "Asked the keeper to close the room."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IllegalStateException) {
                notice = failure.message ?: "The request to close the room could not be sent."
            } catch (_: Exception) {
                notice = "The request to close the room could not be sent."
            } finally {
                _room.update { current ->
                    if (attached()) current.copy(invitationCloseBusy = false,
                        notice = if (current.movedOn == null) notice ?: current.notice else current.notice) else current
                }
            }
        }
    }

    // --- controls ------------------------------------------------------------

    /** The Ring me rooms where a call cannot be answered yet: what the banner on the rooms list and in the room shows. */
    val reachability: StateFlow<List<dev.forgesworn.kithmoot.service.AtRiskRoom>> =
        dev.forgesworn.kithmoot.service.CredentialRenewal.atRisk

    /** Ringing in the background is off while a room is set to Ring me: the banner offers to turn it back on. */
    val ringingOff: StateFlow<Boolean> = dev.forgesworn.kithmoot.service.CredentialRenewal.ringingOff

    /** The banner's "Turn on": ringing in the background again, as the notification's "Turn back on" does. */
    fun turnBackgroundRingOn() = viewModelScope.launch(Dispatchers.IO) {
        dev.forgesworn.kithmoot.service.turnRingingOn(getApplication())
        dev.forgesworn.kithmoot.service.CredentialRenewal.refresh(getApplication(), post = false)
        showNotice("Calls will ring while KithMoot is closed.")
    }

    private val _renewingCalls = MutableStateFlow(false)
    /** The banner's button was pressed and the signer has not answered yet. */
    val renewingCalls: StateFlow<Boolean> = _renewingCalls.asStateFlow()

    private val _renewalProblem = MutableStateFlow<dev.forgesworn.kithmoot.service.RenewalProblem?>(null)
    /** Why the last renewal left rooms unable to answer calls: the banner keeps it until a later one succeeds. */
    val renewalProblem: StateFlow<dev.forgesworn.kithmoot.service.RenewalProblem?> = _renewalProblem.asStateFlow()

    /** The bunker last asked without a press, and when: see [renewBunkerCallCredentials]. */
    @Volatile private var lastBunkerTry: Pair<ParticipantSigner, Long>? = null

    /** Refreshes the open room's permission before the person needs it. */
    fun renewRoomAccess() {
        val live = session ?: return
        val scope = sessionScope ?: return
        val state = _room.value
        if (!appVisible || state.roomAccessExpiresAt == null || state.renewingRoomAccess ||
            !state.route.internet || state.conferenceEnded || state.movedOn != null
        ) return

        _room.update { it.copy(renewingRoomAccess = true) }
        scope.launch {
            try {
                live.renewCredential()
                if (session === live) note("Room access is up to date.")
            } catch (error: dev.forgesworn.kithmoot.session.CredentialRenewalException) {
                if (session === live) note(when (error.reason) {
                    dev.forgesworn.kithmoot.session.CredentialRenewalReason.STORAGE ->
                        "This phone couldn't save renewed room access. Try again."
                    dev.forgesworn.kithmoot.session.CredentialRenewalReason.NOT_CONNECTED ->
                        "Connect the account you used to join this room, then try again."
                    dev.forgesworn.kithmoot.session.CredentialRenewalReason.CANNOT_RENEW ->
                        "Access to this room can't be renewed here."
                    else -> "Couldn't renew room access. Check your signer and try again."
                })
            } finally {
                _room.update { if (session === live) it.copy(renewingRoomAccess = false) else it }
            }
        }
    }

    /**
     * The "You can't answer KithMoot calls yet" notice or banner was tapped:
     * renew every Ring me room's credential, with the signer shown for the
     * first and the rest through the window that opens. See
     * service/CredentialRenewal.kt.
     */
    fun renewCallCredentials() = viewModelScope.launch(Dispatchers.IO) {
        start.first { !it.loadingRooms }
        val signer = accountSigner ?: return@launch note("Sign in to stay reachable for calls.")
        if (!_renewingCalls.compareAndSet(false, true)) return@launch
        try {
            val outcome = try {
                dev.forgesworn.kithmoot.service.CredentialRenewal.renewWith(getApplication(), signer)
            } catch (e: SignerException) {
                // The signer did not answer in time: say so, and the button is ready to try again.
                val words = e.message ?: "Your signer did not answer. Try again."
                _renewalProblem.value = dev.forgesworn.kithmoot.service.RenewalProblem.of(signer.pubkey, words)
                return@launch note(words)
            }
            val words = dev.forgesworn.kithmoot.service.renewalNotice(outcome, reachability.value)
            keepRenewalProblem(signer, words)
            words?.let(::showNotice)
        } finally {
            _renewingCalls.value = false
        }
    }

    /** Every room can answer calls again, whoever renewed them. */
    fun forgetRenewalProblem() { _renewalProblem.value = null }

    /** The notice passes in seconds; while a room still cannot answer calls, the banner keeps saying why. */
    private fun keepRenewalProblem(signer: ParticipantSigner, words: String?) {
        _renewalProblem.value = if (reachability.value.isEmpty()) null
            else dev.forgesworn.kithmoot.service.RenewalProblem.of(signer.pubkey, words)
    }

    /**
     * Keeps a bunker account's Ring me rooms fresh for as long as the caller
     * runs, which is while KithMoot is on screen: looked at on coming to the
     * front, on signing in, and every [BUNKER_RENEW_CHECK_MS] after that.
     */
    suspend fun keepBunkerCallCredentials() {
        start.map { state -> state.account?.takeIf { it.method == "bunker" && !state.loadingRooms }?.pubkey }
            .distinctUntilChanged().collectLatest { account ->
                while (account != null) {
                    renewBunkerCallCredentials()
                    delay(BUNKER_RENEW_CHECK_MS)
                }
            }
    }

    /**
     * One unasked renewal, if a room is due. It is the same turn as the banner's
     * button, so the signer never has both to answer, and it outlives the screen:
     * the person may be leaving for their signer to approve it. A signer that did
     * not settle it is left alone for [BUNKER_RENEW_RETRY_MS]; the button is not.
     */
    private fun renewBunkerCallCredentials() = viewModelScope.launch(Dispatchers.IO) {
        val signer = accountSigner ?: return@launch
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastBunkerTry?.let { (asked, at) -> asked === signer && now - at < BUNKER_RENEW_RETRY_MS } == true) return@launch
        if (!_renewingCalls.compareAndSet(false, true)) return@launch
        try {
            val outcome = dev.forgesworn.kithmoot.service.CredentialRenewal.renewBunker(getApplication(), signer) ?: return@launch
            lastBunkerTry = signer to now
            if (accountSigner === signer) keepRenewalProblem(signer, dev.forgesworn.kithmoot.service.renewalNotice(outcome, reachability.value))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            android.util.Log.i("KithMootRenew", "bunker not asked: ${e.javaClass.simpleName}")
        } finally {
            _renewingCalls.value = false
        }
    }

    /**
     * Whether a screen share may be asked for now. Checked before Android's
     * own capture prompt, so a person off the stage, or not yet agreed to a
     * recording, is never asked to grant a capture that cannot be used.
     */
    fun mayShareScreen(): Boolean {
        if (!_room.value.meetingSpeaker) { note(MEETING_LOCKED); return false }
        return !askRecordingConsent(RecordingConsent.JOIN)
    }

    /** Says why a locked control does nothing. */
    fun noteMeetingLocked() = note(MEETING_LOCKED)

    /**
     * Before something puts this device on a call that is being recorded,
     * say so and ask: returns true when it asked, and the press waits on the
     * answer. A device already on the call, or a call nobody is recording,
     * is not asked. Mirrors `consentToRecordedCall` in the web client.
     */
    private fun askRecordingConsent(action: RecordingConsent): Boolean {
        if (_room.value.onCall) return false
        val live = session ?: return true
        val snapshot = roomWork?.recordingSnapshot(live) ?: run {
            note("Recording status is changing. Try joining again."); return true
        }
        val calls = live.advertisedRecordingCalls()
        val warnings = snapshot.recordingWarnings(epochSeconds(), calls)
        val key = snapshot.recordingConsentKey(epochSeconds(), calls) ?: return false
        if (consentedRecording == key) return false
        askedRecordingConsent = key
        _room.update { it.copy(recording = snapshot.recordingView(epochSeconds(), calls), recordingWarnings = warnings,
            recordingCapture = warnings.first().capture, recordingCaptures = warnings.mapNotNull { it.capture }, recordingConsent = action) }
        return true
    }

    /** The member relay question on screen: whose relay and which audio choice to carry forward. */
    private data class MemberRelayAsk(val session: RoomSession, val host: String, val audio: CallJoinAudio, val revision: Long)
    private val joinRevision = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var memberRelayAsk: MemberRelayAsk? = null
    /** The session whose media build found no relay with Hide my IP address on. */
    @Volatile private var relayMissingFor: RoomSession? = null
    /** Builds this session's media again, after a yes to the member relay question. */
    @Volatile private var mediaRestart: Pair<RoomSession, () -> Unit>? = null
    /** A failed build or a deferred replacement. No audio choice survives a failed build. */
    @Volatile private var nodeCallWaitingFor: RoomSession? = null

    /**
     * Hide my IP address and another member's own call relay (built-in, or
     * shared over https): it shows that member this device's internet address, so it is
     * used only after a one-time choice naming them, remembered on this device
     * per host. Asks when this room's offer is held back for that reason and
     * one participant offers it; returns true when it asked, and the join
     * waits on the answer. No question for one's own relay, or for a relay
     * the room cannot attribute to one member (a marked copy alone names
     * nobody; the host's own offer is waited for up to 3 seconds). Mirrors
     * `chooseMemberRelay` in the web client.
     */
    private suspend fun askMemberRelay(live: RoomSession, audio: CallJoinAudio, revision: Long): Boolean {
        if (session !== live || !display.getBoolean(HIDE_IP_ON_CALLS, false)) return false
        val blockedHost = suspend { try { spryAccess?.blocked() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null } }
        // A member's copy of the offer can arrive before the host's own, and
        // only the host's own names them: give it a few seconds before refusing.
        if (blockedHost()?.let { it.host == null } == true) {
            withTimeoutOrNull(3000) { live.spryPeers.first { blockedHost().let { it == null || it.host != null } } }
            if (session !== live) return false
        }
        val host = blockedHost()?.host
        if (host == null || host == live.identity.participant) return false
        // The offer can arrive a moment before the host's roster entry with its name.
        withTimeoutOrNull(3000) { _room.first { state -> state.tiles.any { it.participant == host } } }
        synchronized(mediaControlLock) {
            if (session !== live || memberRelayAsk != null || _room.value.joinBusy) return session === live
            // An older lookup must not turn the mic on after a quiet press.
            if (revision != joinRevision.get()) return true
            memberRelayAsk = MemberRelayAsk(live, host, audio, revision)
            _room.update { it.copy(memberRelayHost = personName(host)) }
        }
        return true
    }

    /** The answer to [askMemberRelay]. Not now is the room's no-relay refusal,
     *  never a direct call; Use relay keeps the choice and joins through it. */
    fun answerMemberRelay(use: Boolean) {
        _room.update { it.copy(memberRelayHost = null) }
        val ask = memberRelayAsk ?: return
        memberRelayAsk = null
        val live = ask.session
        if (session !== live) return
        val refusal = { note(_room.value.mediaFault ?: HIDE_IP_NO_RELAY) }
        if (!use) return refusal()
        viewModelScope.launch {
            val access = spryAccess
            val kept = access != null && try { access.allowHost(ask.host); true }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
            synchronized(mediaControlLock) {
                if (session !== live || _room.value.joinBusy) return@launch
                if (ask.revision != joinRevision.get()) return@launch
                if (!kept) return@launch refusal()
                if (engine != null) return@launch joinCall(ask.audio, expectedRevision = ask.revision)
                val restart = mediaRestart?.takeIf { it.first === live }?.second ?: return@launch refusal()
                relayMissingFor = null
                _room.update { it.copy(mediaFault = null, pendingCallAudio = ask.audio) }
                restart()
            }
        }
    }

    /** The answer to [askRecordingConsent]. Yes carries out what was pressed;
     *  no leaves the person in the room, off the call. */
    fun answerRecordingConsent(join: Boolean) {
        val asked = _room.value.recordingConsent ?: return
        val live = session ?: return
        val snapshot = roomWork?.recordingSnapshot(live) ?: run {
            note("Recording status is changing. Try joining again."); return
        }
        val key = snapshot.recordingConsentKey(epochSeconds(), live.advertisedRecordingCalls())
        if (join && key != null && key != askedRecordingConsent) {
            // A new recorder appeared while the dialog was open. Present its
            // current details and require a fresh answer, rather than silently
            // broadening the earlier consent.
            askedRecordingConsent = null
            askRecordingConsent(asked)
            return
        }
        _room.update { it.copy(recordingConsent = null) }
        askedRecordingConsent = null
        if (!join) return
        consentedRecording = key
        when (asked) {
            RecordingConsent.JOIN -> joinCall(micOn = false)
            RecordingConsent.JOIN_WITH_MIC -> joinCall(micOn = true)
            RecordingConsent.JOIN_WITHOUT_AUDIO -> joinWithoutAudio()
            RecordingConsent.MICROPHONE -> toggleMicrophone()
            RecordingConsent.CAMERA -> toggleCamera()
        }
    }

    /** Explicit local audio capture. The UI confirms the action before calling
     * this; confirmed signed notices still precede any capture installation. */
    fun startNativeAudioRecording() = startNativeRecording(null, null)

    fun startNativeVideoRecording(layout: dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout,
        selected: dev.forgesworn.kithmoot.media.recording.RecordingEndpointKey?) = startNativeRecording(layout, selected)

    private fun startNativeRecording(layout: dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout?,
        selected: dev.forgesworn.kithmoot.media.recording.RecordingEndpointKey?) {
        val media = engine ?: return note("Join the call before recording.")
        val work = roomWork?.takeIf { it.canRecord } ?: return note("Join the call before recording.")
        val originalSession = session ?: return note("Join the call before recording.")
        val originalCall = originalSession.currentCall() ?: return note("Join the call before recording.")
        val originalEpoch = originalSession.epochKeys().epoch
        val originalState = _room.value
        val participantWarning = originalSession.participantRecordingCompatible(originalCall.id)
        if(!participantWarning && (!work.moderator || originalSession.requiresLiveRecordingWarnings))
            return note("Everyone on this call needs a current KithMoot version before it can be recorded.")
        val liveWarnings = originalSession.requiresLiveRecordingWarnings || participantWarning
        if(liveWarnings && !originalSession.liveRecordingCompatible(originalCall.id))
            return note("Everyone on this call needs a current KithMoot version before it can be recorded.")
        val origin = dev.forgesworn.kithmoot.media.recording.RecordingOrigin(originalState.roomId, originalCall.id, originalState.name)
        if (dev.forgesworn.kithmoot.media.recording.RecordingCodecs.audioEncoder == null)
            return note("Audio recording is unavailable on this device.")
        if (layout != null && !dev.forgesworn.kithmoot.media.recording.RecordingCodecs.videoSupported)
            return note("Video recording is unavailable on this device. Choose audio only.")
        if (layout != null && !appVisible) return note("Open KithMoot before starting video recording.")
        val initial = recordingVideoSnapshot(media, originalSession, origin)
        val speaker = if (layout == dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout.SPEAKER)
            dev.forgesworn.kithmoot.media.recording.RecordingSpeaker() else null
        val initialSpeaker = speaker?.select(initial.first, _room.value.speaking, android.os.SystemClock.elapsedRealtime())
            ?: initial.first.firstOrNull()
        val chosen = if (speaker != null) initialSpeaker?.key else selected
        val selectedName = initial.first.firstOrNull { it.key == chosen }?.name ?: "Selected device"
        if (layout == dev.forgesworn.kithmoot.media.recording.RecordingVideoLayout.SCREEN_CAMERA &&
            initial.first.none { it.key == selected && it.recordingProfile in listOf(2, 3, 4) && it.allowed })
            return note("Choose a compatible device on this call.")
        val ticket = synchronized(nativeRecordingLock) {
            if (nativeRecordingStarting || nativeRecordingOwner != null || !_room.value.onCall || !media.callActive) return
            if (recordingApplication.recordings.pending() != null) return note("Save or discard the previous recording first.")
            nativeRecordingStarting = true
            _room.update { it.copy(nativeRecordingBusy = true, nativeRecordingPreparing = true) }
            ++nativeRecordingGeneration
        }
        val startup = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            var file: java.io.File? = null
            var noticeId: String? = null
            val installed = AtomicBoolean(false)
            var preparedCapture: dev.forgesworn.kithmoot.media.recording.CallAudioCapture? = null
            try {
                val source = recordingApplication.recordings.begin(
                    format = if (layout == null) dev.forgesworn.kithmoot.media.recording.RecordingFormat.AUDIO else dev.forgesworn.kithmoot.media.recording.RecordingFormat.VIDEO,
                    origin = origin,
                    discardAt = originalState.endsAt?.takeIf { originalState.destruct })
                file = source
                val recordingNotice = work.startRecording(layout?.wire ?: "audio",
                    // A gallery recording can only start in the foreground.
                    // Once capture is installed, its warning stays active while
                    // visibility pauses the capture and until the owner stops it.
                    stillAllowed = { nativeRecordingGeneration == ticket && (layout == null || appVisible || installed.get()) &&
                        originalSession.currentCall()?.id == origin.call &&
                        (originalSession.epochState.value as? dev.forgesworn.kithmoot.session.RoomEpochState.Active)?.epoch == originalEpoch &&
                        (!liveWarnings || originalSession.liveRecordingCompatible(origin.call)) },
                    onArmed = { noticeId = it })
                val recordingId = recordingNotice.id
                noticeId = recordingId
                // Codec/EGL preparation owns no engine inputs and holds no
                // owner lock. Cancellation can revoke this exact candidate
                // while its worker prepares the output.
                val captureAllowed = {
                    nativeRecordingGeneration == ticket && media.callActive && originalSession.recordingCaptureAllowed(origin.call, liveWarnings, participantWarning) &&
                        (originalSession.epochState.value as? dev.forgesworn.kithmoot.session.RoomEpochState.Active)?.epoch == originalEpoch &&
                        (originalState.endsAt == null || epochSeconds() < originalState.endsAt) &&
                        (if (participantWarning) originalSession.participantRecordingActive(recordingNotice,origin.call)
                        else work.recordingActive(recordingNotice,origin.call,epochSeconds()))
                }
                val warming = recordingVideoSnapshot(media, originalSession, origin)
                // Frame callbacks read the accepted roster and signed meeting
                // state directly; UI collectors are never the authority.
                val audioGrant: (AudioTrack?) -> Any? = { track ->
                    recordingAudioGrant(media, originalSession, work, origin.call, track)
                }
                val videoGrant: (dev.forgesworn.kithmoot.media.recording.RecordingVideoKey, VideoTrack) -> Any? = { key, track ->
                    recordingVideoGrant(media, originalSession, work, origin.call, key, track)
                }
                val candidate = if (layout == null) media.prepareAudioRecording(source, captureAllowed, audioGrant) else media.prepareVideoRecording(source,
                    dev.forgesworn.kithmoot.media.recording.RecordingVideoPlan(origin, layout, warming.first, chosen, selectedName), warming.second, captureAllowed, audioGrant, videoGrant)
                preparedCapture = candidate.capture
                val ready = withTimeoutOrNull(30_000) {
                    while (!candidate.capture.prepared()) {
                        candidate.capture.error()?.let { throw IllegalStateException("Recording could not get ready", it) }
                        delay(10)
                    }
                    true
                }
                check(ready == true) { "Recording could not get ready. Try audio only." }
                coroutineContext.ensureActive()
                // Source permission and speaker selection may change during
                // preparation; refresh them before opening the timeline.
                val snapshot = recordingVideoSnapshot(media, originalSession, origin)
                val activeSpeaker = speaker?.select(snapshot.first, _room.value.speaking, android.os.SystemClock.elapsedRealtime())
                val captureKey = activeSpeaker?.key ?: chosen
                val captureName = activeSpeaker?.name ?: selectedName
                if (layout != null) candidate.scene?.setPlan(
                    dev.forgesworn.kithmoot.media.recording.RecordingVideoPlan(origin, layout, snapshot.first, captureKey, captureName), snapshot.second)
                val installedCapture = synchronized(nativeRecordingLock) {
                    // No session lock is acquired while holding the owner
                    // lock: a session collector can synchronously revoke it.
                    check(captureAllowed() && engine === media && roomWork === work && session === originalSession &&
                        _room.value.onCall && (layout == null || appVisible)) {
                        "The original call ended before recording could start"
                    }
                    media.installPreparedRecording(candidate)
                    val capture = candidate.capture
                    nativeRecordingOwner = NativeRecordingOwner(recordingId, media, work, source, capture, origin, layout, captureKey, captureName, speaker)
                    nativeRecordingStarting = false
                    nativeRecordingStartJob = null
                    installed.set(true)
                    _room.update { it.copy(nativeRecording = true, nativeRecordingPaused = false, nativeRecordingBusy = false, nativeRecordingPreparing = false) }
                    capture
                }
                viewModelScope.launch {
                    while (isActive) {
                        delay(500)
                        val owns = synchronized(nativeRecordingLock) { nativeRecordingOwner?.id == noticeId }
                        if (!owns) return@launch
                        refreshRecordingVideo(media, originalSession)
                        if (layout != null && !appVisible && !_room.value.nativeRecordingPaused) changeNativeRecordingPause(true)
                        val error = media.audioRecordingError()
                        if (error != null || installedCapture.permissionRevoked() || engine !== media || session !== originalSession ||
                            originalSession.currentCall()?.id != origin.call || !_room.value.onCall ||
                            !work.recordingActive(recordingNotice,origin.call,epochSeconds())) {
                            stopNativeRecording()
                            if (error != null) note("Recording stopped: ${error.message ?: "audio capture failed"}")
                            return@launch
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (engine === media && nativeRecordingGeneration == ticket) note(error.message ?: "Recording could not start.") }
            finally {
                if (!installed.get()) withContext(NonCancellable) {
                    preparedCapture?.let { runCatching { it.discard() } }
                    file?.let { runCatching { recordingApplication.recordings.abandon(it) } }
                    noticeId?.let { runCatching { work.stopRecording(it) } }
                    synchronized(nativeRecordingLock) {
                        if (nativeRecordingGeneration == ticket) {
                            nativeRecordingStarting = false
                            nativeRecordingStartJob = null
                            if (engine === media) _room.update { it.copy(nativeRecordingBusy = false, nativeRecordingPreparing = false) }
                        }
                    }
                }
            }
        }
        val ownsStart = synchronized(nativeRecordingLock) {
            if (nativeRecordingGeneration == ticket && nativeRecordingStarting) {
                nativeRecordingStartJob = startup
                true
            } else false
        }
        if (ownsStart) startup.start() else startup.cancel()
    }

    private data class RecordingSourceGrant(val source: Any, val meeting: dev.forgesworn.kithmoot.protocol.MeetingPolicy?,
        val holdRevision: Long, val monitor: Long? = null, val microphone: Long? = null, val visibility: Long? = null)

    private fun recordingAudioGrant(media: WebRtcEngine, live: RoomSession,
        work: dev.forgesworn.kithmoot.session.RoomWork, call: String, track: AudioTrack?): Any? {
        if (callHeld.value || !media.callActive) return null
        val authority = live.recordingRosterAuthority
        val policy = work.meeting.state.value.meeting
        if (track == null) {
            val local = media.localMedia.recordingSources.values.singleOrNull { it.track.track is AudioTrack } ?: return null
            if (local.track.muted || !meetingAllows(policy, live.identity.participant)) return null
            if (!local.track.microphoneOn && local.track.role != Roles.SCREEN_AUDIO) return null
            val microphone = if (local.track.microphoneOn && !local.track.microphoneMuted)
                authority.localMicrophone() ?: return null else null
            return RecordingSourceGrant(local.revision, policy, recordingHoldRevision.get(), microphone = microphone)
        }
        val received = media.remoteTracks.value.singleOrNull { it.track === track && it.receiving } ?: return null
        val source = authority.source(call, received.device, received.trackId, received.role) ?: return null
        if (source.meaning.participant == live.identity.participant || !meetingAllows(policy, source.meaning.participant)) return null
        val monitor = authority.localMonitor() ?: return null
        return RecordingSourceGrant(source, policy, recordingHoldRevision.get(), monitor = monitor)
    }

    private fun recordingVideoGrant(media: WebRtcEngine, live: RoomSession,
        work: dev.forgesworn.kithmoot.session.RoomWork, call: String,
        key: dev.forgesworn.kithmoot.media.recording.RecordingVideoKey, track: VideoTrack): Any? {
        if (callHeld.value || !appVisible || !media.callActive) return null
        val policy = work.meeting.state.value.meeting
        if (!meetingAllows(policy, key.endpoint.participant)) return null
        val role = if (key.role == dev.forgesworn.kithmoot.media.recording.RecordingVideoRole.CAMERA) Roles.CAMERA else Roles.SCREEN
        val source: Any = if (key.endpoint.device == live.identity.devicePubkey) {
            if (key.endpoint.participant != live.identity.participant) return null
            val local = media.localMedia.recordingSources[role] ?: return null
            if (local.track.track !== track || local.track.muted) return null
            local.revision
        } else {
            val received = media.remoteTracks.value.singleOrNull { it.device == key.endpoint.device && it.track === track && it.receiving } ?: return null
            if (received.role != null && received.role != role) return null
            val grant = live.recordingRosterAuthority.source(call, received.device, received.trackId, received.role) ?: return null
            if (grant.key.role != role || grant.meaning.participant != key.endpoint.participant ||
                (grant.meaning.profile !in listOf(2, 3, 4))) return null
            grant
        }
        return RecordingSourceGrant(source, policy, recordingHoldRevision.get(), visibility = recordingVisibilityRevision.get())
    }

    private fun recordingVideoSnapshot(media: WebRtcEngine, live: RoomSession,
        origin: dev.forgesworn.kithmoot.media.recording.RecordingOrigin,
        requireRecordingNotice: Boolean = true): Pair<List<dev.forgesworn.kithmoot.media.recording.RecordingVideoEndpoint>,
        Map<dev.forgesworn.kithmoot.media.recording.RecordingVideoKey, VideoTrack>> {
        val who = live.identity
        val local = media.localMedia.tracks.value
        val endpoints = dev.forgesworn.kithmoot.media.recording.recordingVideoEndpoints(origin, live.participants.value,
            dev.forgesworn.kithmoot.media.recording.RecordingEndpointKey(who.participant, who.devicePubkey), personName(who.participant).take(256),
            local.any { it.role == Roles.CAMERA }, local.any { it.role == Roles.SCREEN }, callHeld.value || !appVisible,
            allowed = { (!requireRecordingNotice || !live.requiresLiveRecordingWarnings || live.liveRecordingCompatible(origin.call)) &&
                meetingAllows(meetingState.value.meeting, it) })
        val tracks = buildMap {
            for (endpoint in endpoints) for (role in dev.forgesworn.kithmoot.media.recording.RecordingVideoRole.entries) {
                val wire = if (role == dev.forgesworn.kithmoot.media.recording.RecordingVideoRole.CAMERA) Roles.CAMERA else Roles.SCREEN
                val track = if (endpoint.key.device == who.devicePubkey) local.firstOrNull { it.role == wire }?.track as? VideoTrack
                    else _videos.value[roleKey(endpoint.key.device, wire)]
                track?.let { put(dev.forgesworn.kithmoot.media.recording.RecordingVideoKey(endpoint.key, role), it) }
            }
        }
        return endpoints to tracks
    }

    private fun refreshRecordingVideo(media: WebRtcEngine, live: RoomSession) {
        if (session !== live || engine !== media) return
        val call = live.currentCall() ?: return
        val origin = dev.forgesworn.kithmoot.media.recording.RecordingOrigin(live.room.roomId, call.id, _room.value.name)
        val owner = synchronized(nativeRecordingLock) { nativeRecordingOwner }
        if(owner!=null && live.requiresLiveRecordingWarnings && !live.liveRecordingCompatible(call.id)) {
            stopNativeRecording()
            note("Recording stopped. Everyone on this call needs a current KithMoot version before it can be recorded.")
            return
        }
        val snapshot = recordingVideoSnapshot(media, live, origin)
        _room.update { if (session === live) it.copy(recordingVideoDevices = snapshot.first,
            recordingVideoSupported = dev.forgesworn.kithmoot.media.recording.RecordingCodecs.videoSupported) else it }
        if (owner == null || owner.media !== media || owner.layout == null || owner.origin.call != call.id) return
        val activeSpeaker = owner.speaker?.select(snapshot.first, _room.value.speaking, android.os.SystemClock.elapsedRealtime())
        runCatching { media.updateRecordingVideo(owner.capture,
            dev.forgesworn.kithmoot.media.recording.RecordingVideoPlan(owner.origin, owner.layout, snapshot.first,
                activeSpeaker?.key ?: owner.selected, activeSpeaker?.name ?: owner.selectedName), snapshot.second)
        }.onFailure { failure -> synchronized(nativeRecordingLock) {
            if (nativeRecordingOwner === owner) { stopNativeRecording(); note("Recording stopped: ${failure.message ?: "video inputs failed"}") }
        } }
    }

    private fun revokeLocalRecordingVideo(role: dev.forgesworn.kithmoot.media.recording.RecordingVideoRole) {
        val who = identity ?: return
        engine?.revokeRecordingVideo(dev.forgesworn.kithmoot.media.recording.RecordingVideoKey(
            dev.forgesworn.kithmoot.media.recording.RecordingEndpointKey(who.participant, who.devicePubkey), role))
    }

    fun toggleNativeRecordingPause() = changeNativeRecordingPause(null)

    private fun changeNativeRecordingPause(requested: Boolean?) {
        val (owner, pause) = synchronized(nativeRecordingLock) {
            val owner = nativeRecordingOwner ?: return
            if (_room.value.nativeRecordingBusy) return
            val pause = requested ?: !_room.value.nativeRecordingPaused
            if (pause == _room.value.nativeRecordingPaused) return
            if (!pause && !appVisible && owner.layout != null) return note("Open KithMoot to resume video recording.")
            _room.update { it.copy(nativeRecordingBusy = true) }
            owner to pause
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Retain the exact capture, rather than looking up whatever
                // recording the engine happens to own when this job executes.
                // A queued Resume must recheck visibility when it executes.
                var effectivePause = pause || (owner.layout != null && !appVisible)
                if (effectivePause) owner.capture.pause() else owner.capture.resume()
                while (true) {
                    val pauseAfterResume = synchronized(nativeRecordingLock) {
                        if (nativeRecordingOwner !== owner) return@launch
                        // Commit against the lifecycle boundary, but do not
                        // hold its monitor during the worker's bounded flush.
                        if (owner.layout != null && !appVisible && !effectivePause) true
                        else {
                            _room.update { it.copy(nativeRecordingPaused = effectivePause, nativeRecordingBusy = false) }
                            false
                        }
                    }
                    if (!pauseAfterResume) break
                    owner.capture.pause()
                    effectivePause = true
                }
            } catch (cancelled: CancellationException) {
                synchronized(nativeRecordingLock) {
                    if (nativeRecordingOwner === owner) stopNativeRecording()
                }
                throw cancelled
            } catch (error: Exception) {
                synchronized(nativeRecordingLock) {
                    if (nativeRecordingOwner === owner) {
                        stopNativeRecording()
                        note("Recording stopped: ${error.message ?: "pause failed"}")
                    }
                }
            }
        }
    }

    /** Synchronously revoke input access before leaving/rekeying; finalisation
     * belongs to the application so closing this room cannot cancel it. */
    fun stopNativeRecording() {
        val stopped = synchronized(nativeRecordingLock) {
            ++nativeRecordingGeneration
            nativeRecordingStarting = false
            val startup = nativeRecordingStartJob.also { nativeRecordingStartJob = null }
            val owner = nativeRecordingOwner.also { nativeRecordingOwner = null }
            _room.update { it.copy(nativeRecording = false, nativeRecordingPaused = false, nativeRecordingBusy = owner != null,
                nativeRecordingPreparing = false) }
            (owner?.let { it to it.media.takeAudioRecording(it.capture) }) to startup
        }
        // Cancellation may invoke transport handlers; never do that under the capture lock.
        stopped.second?.cancel()
        val (owner, capture) = stopped.first ?: return
        recordingApplication.recordingExports.launch {
            try {
                check(capture != null) { "Recording capture was interrupted" }
                recordingApplication.recordings.complete(capture.finish())
            } catch (error: Exception) {
                Log.e("KithMootRecording", "Capture finalisation failed", error)
                recordingApplication.recordings.reportExportFailure()
                runCatching { capture?.discard() }
                runCatching { recordingApplication.recordings.abandon(owner.file) }
                if (roomWork === owner.work) note("Recording could not be exported: ${error.message ?: "capture failed"}")
            } finally {
                if (roomWork === owner.work) _room.update { it.copy(nativeRecordingBusy = false) }
            }
            // Save/Discard and encoder cleanup never depend on a relay slot.
            runCatching { owner.work.stopRecording(owner.id) }.onFailure {
                if (roomWork === owner.work) note("Capture stopped locally. The room's stop notice could not be confirmed.")
            }
        }
    }

    private val recordingExportMutex = Mutex()
    private val recordingStopRetryMutex = Mutex()
    fun retryRecordingStop() {
        val work = roomWork ?: return
        val id = work.recordingStopPending.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (!recordingStopRetryMutex.tryLock()) return@launch
            try {
                if (roomWork !== work) return@launch
                _room.update { it.copy(recordingStopRetrying = true) }
                work.stopRecording(id)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (roomWork === work) note("Capture is stopped locally. The room's stop notice still needs confirmation; try again when connected.")
            } finally {
                if (roomWork === work) _room.update { it.copy(recordingStopRetrying = false) }
                recordingStopRetryMutex.unlock()
            }
        }
    }
    fun saveRecording(sourceName: String, uri: android.net.Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!recordingExportMutex.tryLock()) return@launch
            _recordingExportError.value = null
            _recordingExportBusy.value = true
            try {
                val file = recordingApplication.recordings.selectedExport(sourceName)
                recordingApplication.recordings.details(file)
                val resolver = getApplication<android.app.Application>().contentResolver
                try {
                    file.inputStream().use { input ->
                        checkNotNull(resolver.openOutputStream(uri, "wt")) { "The save location is unavailable" }
                            .use { output -> input.copyTo(output, 64 * 1024) }
                    }
                    // A room can be destroyed while the document provider is
                    // copying. Reject that unsaved copy and remove it as well.
                    recordingApplication.recordings.details(file)
                } catch (error: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw error
                }
                recordingApplication.recordings.discard(file)
                note("Recording saved. Your saved copy remains until you remove it.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                val remains = recordingExport.value?.let { runCatching { recordingApplication.recordings.details(it) }.isSuccess } == true
                val message = "Recording could not be saved: ${error.message ?: "storage unavailable"}." +
                    if (remains) " The local export is still available." else " The original recording is no longer available."
                _recordingExportError.value = message
                note(message)
            }
            finally { _recordingExportBusy.value = false; recordingExportMutex.unlock() }
        }
    }

    fun discardRecordingExport() {
        viewModelScope.launch(Dispatchers.IO) {
            if (!recordingExportMutex.tryLock()) return@launch
            try { recordingExport.value?.let { recordingApplication.recordings.discard(it) } }
            catch (error: Exception) { note(error.message ?: "The local recording could not be removed.") }
            finally { recordingExportMutex.unlock() }
        }
    }

    /** Add retains an independently encrypted draft, never an upload or a
     * message. The original local Save/Discard export remains available. */
    fun addRecordingToOriginalChat(sourceName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!recordingExportMutex.tryLock()) return@launch
            _recordingExportBusy.value = true
            _recordingExportError.value = null
            var ticket: dev.forgesworn.kithmoot.media.recording.RecordingDraftTicket? = null
            var retained = false
            try {
                val exports = recordingApplication.recordings
                val file = exports.selectedExport(sourceName)
                val details = exports.details(file)
                val origin = checkNotNull(details.origin) { "This export has no original chat; save a local copy instead" }
                check(savedRooms.get(origin.room) != null) { "The original chat is no longer saved on this phone" }
                val drafts = recordingApplication.recordingShareDrafts
                val existing = drafts.list(origin.room).firstOrNull { it.sourceName == sourceName && it.origin == origin }
                if (existing == null) {
                    val reservation = drafts.begin(origin, sourceName, details.discardAt).also { ticket = it }
                    val sealed = sealCleanedFile(file, reservation.destination, reservation.destination.parentFile!!,
                        "KithMoot-call-${java.time.LocalDate.now()}.${details.format.extension}", details.format.mime,
                        LocalAttachmentCleaner(getApplication<Application>()))
                    ensureActive()
                    exports.withSelectedExport(sourceName) { selected, current ->
                        check(selected == file && current == details && savedRooms.get(origin.room) != null) { "The original recording or room changed while adding" }
                        drafts.complete(reservation, sealed)
                    }
                } else {
                    exports.withSelectedExport(sourceName) { selected, current ->
                        check(selected == file && current == details && savedRooms.get(origin.room) != null)
                        check(drafts.selected(existing.id, origin.room) == existing)
                    }
                }
                retained = true
                withContext(Dispatchers.Main) {
                    _recordingAdded.value = RecordingAdded(sourceName, origin.room, ++recordingAddedRequest)
                    note("Recording added privately to its original chat. Nothing has been uploaded or sent.")
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                _recordingExportError.value = "Recording could not be added: ${failure.message ?: "private storage unavailable"}."
            } finally {
                if (!retained) ticket?.let { pending ->
                    runCatching { recordingApplication.recordingShareDrafts.abandon(pending) }
                        .onFailure { _recordingExportError.value = "The unfinished encrypted draft could not be removed. The local export has been kept." }
                }
                _recordingExportBusy.value = false
                recordingExportMutex.unlock()
            }
        }
    }

    /** Choosing a public storage identity does not contact or bind the server. */
    fun prepareRecordingStorage(id: String, chosen: String) {
        val room = _room.value.roomId
        if (currentRoomStorage() != null) return note(dev.forgesworn.kithmoot.session.GROUP_ROOM_RECORDINGS)
        if (_room.value.mediaBusy) return
        val scope = sessionScope ?: return
        _room.update { it.copy(mediaBusy = true, chatSendError = null, recordingStorageChoice = null) }
        scope.launch(Dispatchers.IO) {
            try {
                val draft = recordingApplication.recordingShareDrafts.selected(id, room)
                val origin = chosenMediaStorage(chosen)
                check(draft.storageOrigin == null || draft.storageOrigin == origin) { "This draft is already bound to its chosen storage server" }
                val key = recordingApplication.recordingUploadJournal.identity(origin)
                val choice = dev.forgesworn.kithmoot.media.recording.RecordingStorageChoice(id, room, origin, key)
                _room.update { if (it.roomId == room) it.copy(recordingStorageChoice = choice) else it }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { _room.update { if (it.roomId == room) it.copy(chatSendError = error.message ?: "Storage identity unavailable") else it } }
            finally { _room.update { if (it.roomId == room) it.copy(mediaBusy = false) else it } }
        }
    }

    fun uploadRecordingDraft(id: String, origin: String, consent: Boolean) {
        val live = session ?: return
        val scope = sessionScope ?: return
        val room = _room.value.roomId
        val choice = _room.value.recordingStorageChoice
        if (!consent || choice == null || choice.draft != id || choice.room != room || choice.origin != origin)
            return note("Choose and authorise this recording's storage server before Upload.")
        // A room that keeps its files on its own storage never sends a recording to this device's server.
        if (currentRoomStorage() != null) return note(dev.forgesworn.kithmoot.session.GROUP_ROOM_RECORDINGS)
        fun permitted(): Boolean = session === live && _room.value.roomId == room && currentRoomStorage() == null &&
            _room.value.route.internet && !_room.value.anonymous &&
            !dev.forgesworn.kithmoot.protocol.conferenceEnded(_room.value.endsAt, epochSeconds())
        if (!permitted()) return note("Recording uploads need an active original room with Internet enabled.")
        if (_room.value.mediaBusy) return
        _room.update { it.copy(mediaBusy = true, recordingUploadRunning = true, chatSendError = null) }
        // Enter the outer finally before dispatching IO, so cancelling a
        // queued upload cannot strand the controls in their busy state.
        recordingUploadJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(Dispatchers.IO) {
                    val ownerJob = currentCoroutineContext().get(Job)!!
                    val owned = dev.forgesworn.kithmoot.media.recording.RecordingUploadRequest(
                        recordingApplication.recordingShareDrafts, recordingApplication.recordingUploadJournal,
                        id, room, origin, { ownerJob.isActive && permitted() },
                        client = recordingUploadClient,
                    )
                    // Install cancellation cleanup before the blocking PUT.
                    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                        try { this@RoomViewModel.room.collect { if (!permitted()) owned.close() } }
                        finally { owned.close() }
                    }
                    try {
                        owned.upload()
                        ensureActive()
                        if (permitted()) note("Recording uploaded privately. No chat message has been sent.")
                    } finally { owned.close(); watcher.cancel() }
                }
            } catch (cancelled: CancellationException) {
                _room.update { if (session === live && it.roomId == room) it.copy(chatSendError = "Recording upload cancelled. No chat message was sent.") else it }
                throw cancelled
            }
            catch (error: Exception) {
                _room.update { if (session === live && it.roomId == room) it.copy(chatSendError = "Recording upload failed: ${error.message ?: "storage unavailable"}. No chat message was sent.") else it }
            } finally {
                _room.update { if (session === live && it.roomId == room) it.copy(mediaBusy = false, recordingUploadRunning = false) else it }
            }
        }
    }

    /** Send is a separate explicit action. Keep the exact signed message in
     * the recording owner before any handoff; retries never sign a replacement. */
    fun sendRecordingDraft(id: String) {
        val live = session ?: return
        val scope = sessionScope ?: return
        val room = _room.value.roomId
        fun permitted() = session === live && _room.value.roomId == room && !_room.value.anonymous &&
            _room.value.movedOn == null && !_room.value.conferenceEnded &&
            !dev.forgesworn.kithmoot.protocol.conferenceEnded(_room.value.endsAt, epochSeconds())
        if (!permitted()) return note("Open the recording's original chat before Send.")
        val custody = runCatching {
            recordingApplication.recordingNodeHandoffs.states(live.identity.participant, room)[id]
        }.getOrElse { return note("Recording delivery status could not be opened. Your recording is retained.") }
        if (custody == dev.forgesworn.kithmoot.cadence.RecordingNodeHandoffState.CANCEL_PENDING) {
            return note("Cancellation is unconfirmed. Retry cancellation keeps the original request.")
        }
        if (custody == dev.forgesworn.kithmoot.cadence.RecordingNodeHandoffState.WITHDRAWN) {
            return note("This recording's Send was cancelled. Its local recording is retained.")
        }
        if (_room.value.cadence?.busy == true) {
            val message = "Finish the quiet schedule change before sending. Your recording has not been sent."
            _room.update { it.copy(chatSendError = message) }
            return note(message)
        }
        if (_room.value.mediaBusy || _room.value.chatSending) return
        val durable = !_room.value.quiet
        _room.update { it.copy(mediaBusy = true, chatSending = true, chatSendError = null) }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(Dispatchers.IO) {
                    val drafts = recordingApplication.recordingShareDrafts
                    val draft = drafts.selected(id, room)
                    val attachment = checkNotNull(draft.uploaded) { "Upload this recording before Send" }
                    val origin = checkNotNull(draft.storageOrigin)
                    fun ready() = permitted() && recordingApplication.recordingUploadJournal.readyToSend(room, origin, draft.sealed.hash)
                    check(ready()) { "This recording's upload is no longer ready for Send" }
                    if (draft.preparedSend == null) live.ensureCredential()
                    val prepared = draft.preparedSend ?: checkNotNull(live.prepareChatForSend(draft.sealed.name,
                        attachments = listOf(attachment))).also { drafts.retainPreparedSend(id, room, it) }
                    ensureActive()
                    fun owned() = ready() && runCatching { drafts.withPreparedSend(id, room, prepared) { } }.isSuccess
                    val confirmed = if (durable) live.sendPreparedChatDurable(prepared,
                        commitGuard = { commit -> drafts.withPreparedSend(id, room, prepared) {
                            check(ready()) { "The original recording's Send was revoked" }; commit()
                        } }, onRetained = {
                            drafts.finishPreparedSend(id, room, prepared)
                            if (session === live) note("Recording message kept in its original chat. Relay confirmation pending.")
                        }) else live.sendPreparedChatConfirmed(prepared, ::owned).also {
                            if (it) drafts.finishPreparedSend(id, room, prepared)
                        }
                    if (session === live) {
                        val pending = live.pendingChats.value.firstOrNull { it.id == prepared.pending.event.id }
                        note(when {
                            confirmed -> "Recording sent to its original chat."
                            durable && pending?.state == dev.forgesworn.kithmoot.session.PendingChatState.MOVED ->
                                "The room changed before this recording message could send. Its unsent message is kept in the original chat."
                            durable && pending?.state == dev.forgesworn.kithmoot.session.PendingChatState.UNKNOWN ->
                                "Recording delivery is unconfirmed. It may have arrived; the original chat keeps the same message."
                            durable -> "Recording message is waiting in its original chat."
                            else -> "The recording message was not confirmed. It may have arrived; Retry Send uses the same message."
                        })
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                _room.update { if (session === live && it.roomId == room)
                    it.copy(chatSendError = "Recording Send could not finish: ${failure.message ?: "message unavailable"}. An earlier attempt may have arrived.") else it }
            } finally {
                _room.update { if (session === live && it.roomId == room) it.copy(mediaBusy = false, chatSending = false) else it }
                if (durable && session === live) scheduleBackoff(live, fresh = true)
            }
        }
    }

    /** Explicit cleanup only. Recovery and Retry Send never replay a withdrawal. */
    fun retryRecordingWithdrawal(id: String) {
        val live = session ?: return
        val record = savedRoom ?: return
        val who = identity ?: return
        val room = _room.value.roomId
        if (record.id != room || who.participant != live.identity.participant || _room.value.mediaBusy) return
        val journal = recordingApplication.recordingNodeHandoffs
        val original = runCatching { journal.pending(who.participant).singleOrNull {
            it.binding.draftId == id && it.binding.room == room &&
                it.state == dev.forgesworn.kithmoot.cadence.RecordingNodeHandoffState.CANCEL_PENDING
        } }.getOrElse { return note("Recording cancellation status could not be opened. Your recording is retained.") } ?: return
        _room.update { it.copy(mediaBusy = true, chatSendError = null) }
        // Leaving the screen must not cancel an already authorised cleanup.
        recordingApplication.recordingExports.launch {
            try {
                cadenceGate.withLock {
                    val draft = recordingApplication.recordingShareDrafts.selected(id, room)
                    check(draft.preparedSend?.pending?.event == original.binding.event)
                    val access = cadenceAccess(record, who, record.secondary)
                    val context = checkNotNull(access.context) { access.reason ?: "Original cancellation authority is unavailable" }
                    check(context.scope.nodeId == original.binding.nodeId) { "The original recording node changed" }
                    val lease = cadenceLeases.all(room, who.devicePubkey).single {
                        it.plan.requestBody == original.binding.leaseBody
                    }
                    // Cleanup retains the original traffic generation after rekey;
                    // the client's original grant, credential and route fences remain.
                    val cleanupScope = context.scope.copy(trafficRoom = lease.plan.trafficRoom,
                        roomGeneration = lease.plan.roomGeneration)
                    dev.forgesworn.kithmoot.cadence.OriginalRecordingWithdrawal(who.participant, cleanupScope,
                        who, cadenceClient, cadenceLeases, journal)
                        .withdraw(original.binding, cadenceQueueId("withdraw:${original.binding.event.id}")).get()
                }
                if (session === live) note("Recording sending cancelled. Your local recording is retained.")
            } catch (failure: Exception) {
                _room.update { if (it.roomId == room && session === live)
                    it.copy(chatSendError = "Cancellation is unconfirmed. Retry cancellation keeps the original request.") else it }
            } finally {
                _room.update { if (it.roomId == room && session === live) it.copy(mediaBusy = false) else it }
            }
        }
    }

    fun removeRecordingDraft(id: String) {
        val room = _room.value.roomId
        if (_room.value.mediaBusy) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                recordingApplication.recordingShareDrafts.discard(id, room) { draft ->
                    draft.storageOrigin?.let { recordingApplication.recordingUploadJournal.discard(it, draft.sealed.hash) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (_room.value.roomId == room) note("Recording draft could not be removed: ${failure.message ?: "storage unavailable"}") }
        }
    }

    fun answerBroadcast(offer: String, allow: Boolean) {
        val guest = broadcastGuest ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (!guest.answer(offer, allow) && broadcastGuest === guest) {
                note(if (allow) "Broadcast permission could not be confirmed. Check the request and try again."
                    else "Permission has stopped renewing. The host could not confirm your withdrawal.")
            }
        }
    }

    fun prepareYouTubeBroadcast(channel: String) {
        val work = roomWork ?: return
        val mix = _room.value.roomMix ?: return
        runBroadcastAction(BroadcastOutputState.PREPARING) { guest ->
            val revision = work.prepareBroadcastRoles(mix.scope)
            check(guest.awaitProducerRoles(revision)) { "The room could not confirm the producer role. Try again." }
            guest.prepareYouTube(channel.trim())
        }
    }

    fun cancelYouTubeBroadcast(offer: String) {
        runBroadcastAction(BroadcastOutputState.PREPARING) { guest ->
            check(guest.cancelYouTube(offer)) { "The room could not confirm cancellation. Try again." }
        }
    }

    fun stopYouTubeBroadcast() {
        if (_room.value.broadcastOutput in setOf(BroadcastOutputState.CONNECTING, BroadcastOutputState.SENDING)) {
            broadcastOutputJob?.cancel()
        }
    }

    fun startYouTubeBroadcast(offer: String, receiver: String, ticket: String) {
        val live = session ?: return
        val media = engine ?: return
        val work = roomWork ?: return
        val call = live.currentCall()?.id ?: return
        val origin = RecordingOrigin(live.room.roomId, call, _room.value.name.take(256))
        val route = _room.value.route
        val network = networkPolicy.token()
        runBroadcastAction(BroadcastOutputState.CONNECTING) { guest ->
            guest.produceYouTube(offer) { channel, admitted, permission ->
                val endpoints = admitted.associateBy { it.device }
                val local = endpoints[live.identity.devicePubkey]?.participant == live.identity.participant
                fun routeCurrent(): Boolean {
                    val state = _room.value
                    return session === live && engine === media && broadcastGuest === guest &&
                        appVisible && !callHeld.value && media.callActive && state.route == route && state.route.internet &&
                        !state.anonymous && state.onCall && state.movedOn == null && !state.conferenceEnded &&
                        networkPolicy.token() == network
                }
                fun allowed() = routeCurrent() && permission.current()

                fun gain(participant: String, role: String?): Double {
                    val mix = _room.value.roomMix?.takeIf { it.scope.call == call && it.scope.moderated } ?: return 0.0
                    return mix.playbackGain(role?.let { "$participant:$it" }, 1.0)
                }

                fun localGain(): Double {
                    if (!local) return 0.0
                    val source = media.localMedia.recordingSources.values.singleOrNull { it.track.track is AudioTrack }
                        ?.track ?: return 0.0
                    val roles = buildList {
                        if (source.microphoneOn && !source.microphoneMuted) add(Roles.MIC)
                        if (source.role == Roles.SCREEN_AUDIO) add(Roles.SCREEN_AUDIO)
                    }
                    // The local tap contains one post-mix buffer. Suppress it
                    // if the shared mix assigns different gains to its components.
                    return roles.map { gain(live.identity.participant, it) }.distinct().singleOrNull() ?: 0.0
                }

                fun audioGain(track: AudioTrack): Double {
                    val remote = media.remoteTracks.value.singleOrNull { it.track === track && it.receiving } ?: return 0.0
                    val endpoint = endpoints[remote.device] ?: return 0.0
                    val source = live.recordingRosterAuthority.source(call, remote.device, remote.trackId, remote.role) ?: return 0.0
                    if (source.meaning.participant != endpoint.participant) return 0.0
                    return gain(endpoint.participant, source.key.role)
                }

                val frames = media.programmeFrames(::allowed, sources = {
                    check(allowed()) { "Broadcast permission ended." }
                    val (allDevices, videos) = recordingVideoSnapshot(media, live, origin, requireRecordingNotice = false)
                    val approved = allDevices.filter { it.allowed && endpoints[it.key.device]?.participant == it.key.participant }
                    val share = approved.firstOrNull { it.screenOn }
                    val layout = if (share == null) RecordingVideoLayout.GALLERY else RecordingVideoLayout.SCREEN_CAMERA
                    val plan = RecordingVideoPlan(origin, layout, approved, share?.key, share?.name ?: "Screen share")
                    val audio = buildMap {
                        for (remote in media.remoteTracks.value) {
                            val track = remote.track as? AudioTrack ?: continue
                            val gain = audioGain(track)
                            if (gain > 0) put(track, gain)
                        }
                    }
                    WebRtcEngine.ProgrammeSources(plan, videos.filterKeys { it in plan.inputs }, audio, localGain())
                }, audioGrant = { track ->
                    val gain = if (track == null) localGain() else audioGain(track)
                    if (gain <= 0) null else recordingAudioGrant(media, live, work, call, track)?.let { it to gain }
                }, videoGrant = { key: RecordingVideoKey, track: VideoTrack ->
                    if (endpoints[key.endpoint.device]?.participant != key.endpoint.participant) null
                    else recordingVideoGrant(media, live, work, call, key, track)
                })
                ProgrammeReceiver(MetadataHttp.client()).send(receiver.trim(), ticket.trim(), channel, "video/mp4",
                    frames, requirePermission = {
                        check(routeCurrent() && permission.validate()) { "Broadcast permission ended." }
                    },
                    onSending = { _room.update { if (session === live) it.copy(broadcastOutput = BroadcastOutputState.SENDING) else it } })
            }
        }
    }

    private fun runBroadcastAction(state: BroadcastOutputState, action: suspend (RoomBroadcastGuest) -> Unit) {
        val guest = broadcastGuest ?: return
        val scope = sessionScope ?: return
        val room = _room.value
        if (!room.onCall || !room.canProduceBroadcast || !appVisible || callHeld.value ||
            room.broadcastOutput != null || broadcastOutputJob?.isActive == true) return
        _room.update { it.copy(broadcastOutput = state, broadcastError = null) }
        broadcastOutputJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var failure: String? = null
            try {
                withContext(Dispatchers.IO) { action(guest) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error.message ?: "The broadcast stopped."
            } finally {
                _room.update {
                    if (broadcastGuest === guest) it.copy(broadcastOutput = null, broadcastError = failure) else it
                }
            }
        }
    }

    /** Raise or lower this person's hand, for the room's authority to see. */
    fun raiseHand(up: Boolean) {
        val work = roomWork ?: return note("Wait for the room to finish connecting, then raise your hand.")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                work.raiseHand(up)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (roomWork === work) note(error.message ?: "Your hand could not be raised. Try again.")
            }
        }
    }

    /**
     * Turn meeting mode on or off: only on the device that made the room.
     * Whoever runs the meeting is on its stage.
     */
    fun setMeetingMode(on: Boolean, audio: Boolean) = moderate { work ->
        work.setMeetingMode(on, audio)
        null
    }

    /** Put [participant] on the stage, or request the owner's approval as a delegate. */
    fun setSpeaker(participant: String, speaking: Boolean) {
        val work = roomWork?.takeIf { it.canManageStage }
            ?: return note("The room owner, Admins and Moderators can change the stage.")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                work.setSpeaker(participant, speaking)
                if (roomWork === work) {
                    val name = personName(participant)
                    note(when {
                        !work.moderator -> "Stage change requested for $name."
                        speaking -> "$name is a speaker now."
                        else -> "$name is no longer a speaker."
                    })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (roomWork === work) note(error.message ?: "The stage could not be changed. Try again.")
            }
        }
    }

    fun editRoomMix(expected: CallStudioMixScope, source: String, control: CallStudioControl, value: Int) {
        val work = roomWork ?: return
        val state = _room.value
        val mix = state.roomMix ?: return
        if (!state.onCall || state.mixSaving || mix.scope != expected || control !in mix.editable || mix.value(source, control) == value) return
        _room.update { it.copy(mixSaving = true, mixError = null) }
        viewModelScope.launch {
            var failure: String? = null
            try {
                val updated = withContext(Dispatchers.IO) {
                    work.editStudioMix(expected, source, control, value)
                    work.currentMix()
                }
                if (roomWork === work) _room.update { current ->
                    if (current.onCall && updated?.scope?.call == current.roomMix?.scope?.call) current.copy(roomMix = updated)
                    else current
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error.message ?: "The mix change could not be confirmed. Try again."
            } finally {
                if (roomWork === work) _room.update { current ->
                    current.copy(mixSaving = false, mixError = failure.takeIf { expected.call == current.roomMix?.scope?.call })
                }
            }
        }
    }

    private fun moderate(change: suspend (RoomWork) -> String?) {
        val work = roomWork?.takeIf { it.moderator } ?: return note("Only the person who made this room can run it as a meeting.")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                change(work)?.let { if (roomWork === work) note(it) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (roomWork === work) note(error.message ?: "The meeting could not be changed. Try again.")
            }
        }
    }

    /** How the room names [participant], as their tile does. */
    private fun personName(participant: String): String {
        val state = _room.value
        val tile = state.tiles.firstOrNull { it.participant == participant }
        return state.profiles[participant]?.name ?: tile?.cardName?.takeIf { it.isNotBlank() } ?: tile?.name
            ?: dev.forgesworn.kithmoot.account.shortNpub(participant)
    }

    /** Which participant [device] belongs to, or null when nobody's roster entry places it. */
    private fun ownerOf(device: String, people: List<dev.forgesworn.kithmoot.session.Participant>): String? =
        people.firstOrNull { p -> p.devices.any { it.device == device } }?.participant

    /**
     * The room's meeting state changed: show it, and hold this device to it.
     * Off the stage, this device stops its own microphone, camera and screen
     * share - the half of meeting mode an honest app does for itself; every
     * other app refusing to play them is the half that does not rely on it.
     */
    private fun adoptMeeting(snapshot: MeetingSnapshot) {
        val warnings = snapshot.recordingWarnings(epochSeconds(), session?.advertisedRecordingCalls())
        val before = meetingState.value
        meetingState.value = snapshot
        // Clear excluded cached pictures before deferred policy collectors.
        val currentMedia = engine
        val currentSession = session
        if (currentMedia != null && currentSession != null) refreshRecordingVideo(currentMedia, currentSession)
        val currentOwner = synchronized(nativeRecordingLock) { nativeRecordingOwner }
        if (currentOwner != null && !currentOwner.work.recordingActive(currentOwner.id,epochSeconds())) {
            stopNativeRecording()
        }
        val me = _room.value.selfParticipant
        val policy = snapshot.meeting
        val could = _room.value.meetingSpeaker
        val can = meetingAllows(policy, me)
        _room.update { it.copy(
            meetingOn = policy?.on == true,
            meetingSpeaker = can,
            liveAudio = snapshot.liveAudio,
            handUp = me in snapshot.hands,
            handsRaised = snapshot.hands.keys.count { p -> !meetingAllows(policy, p) },
            meetingModerator = roomWork?.moderator == true,
            meetingSpeakers = policy?.speakers.orEmpty(),
            raisedHands = snapshot.hands,
            recording = snapshot.recordingView(epochSeconds(), session?.advertisedRecordingCalls()),
            recordingCapture = warnings.firstOrNull()?.capture,
            recordingWarnings = warnings,
            recordingCaptures = warnings.mapNotNull { it.capture },
            recordingAllowed = roomWork?.canRecord == true,
        ) }
        // The host hears about a hand as it goes up, not one found in the log.
        if (roomWork?.canManageStage == true) snapshot.hands.filter { (p, at) -> p !in before.hands && p != me && at >= epochSeconds() - 30 }
            .keys.firstOrNull()?.let { note("${personName(it)} raised their hand.") }
        if (!can) act { stopSendingForMeeting() }
        // Put on the stage, not let off it by the mode ending: that says so itself.
        else if (!could && policy?.on == true) note("You are a speaker now. Your microphone and camera are yours to turn on.")
    }

    private fun showRecording() {
        val snapshot = meetingState.value
        val calls = session?.advertisedRecordingCalls()
        val at = epochSeconds()
        val warnings = snapshot.recordingWarnings(at, calls)
        _room.update { it.copy(recording = snapshot.recordingView(at, calls),
            recordingCapture = warnings.firstOrNull()?.capture, recordingWarnings = warnings,
            recordingCaptures = warnings.mapNotNull { it.capture }) }
    }

    /** Off the stage: everything this device sends is stopped, and it says what. */
    private fun stopSendingForMeeting() {
        val state = _room.value
        if (state.meetingSpeaker) return
        val media = engine?.localMedia ?: return
        val stopped = buildList {
            if (state.micOn) { media.stopMicrophone(); runCatching { session?.release(Roles.MIC) }; add("microphone") }
            if (state.cameraOn) { media.stopCamera(); add("camera") }
            if (state.screenOn) { media.stopScreenShare(); ScreenShareService.stop(getApplication()); add("screen share") }
        }
        if (stopped.isEmpty()) return
        note("Meeting mode: only speakers can talk or show video. Your ${stopped.joinToString(" and ")} ${if (stopped.size == 1) "is" else "are"} off.")
    }

    private fun onMeetingNews(news: MeetingNews) = note(when (news) {
        MeetingNews.MeetingOn -> "This call is now in meeting mode: only speakers can talk or show video."
        MeetingNews.MeetingOff -> "Meeting mode is off: everybody can talk again."
        MeetingNews.RecordingOn -> "This call is being recorded. Everybody on the call is told, and sees a notice until it stops."
        MeetingNews.RecordingOff -> "The recording has stopped."
    })

    /** Shows the call rather than the chat: see [RoomState.callViewRequest]. */
    fun showCallView() { _room.update { it.copy(callViewRequest = it.callViewRequest + 1) } }

    fun leaveCall() {
        val live = session ?: return
        if (!_room.value.onCall || _room.value.callChanging) return
        stopNativeRecording()
        // Joining again asks again, if it is still being recorded.
        consentedRecording = null
        askedRecordingConsent = null
        // A remembered Join must not survive a Leave; it would put the person
        // straight back on the call they just left.
        _room.update { it.copy(onCall = false, mediaRunning = false, callChanging = true, pendingCallAudio = null,
            callProjectContext = null, callProjectContextCaptured = false) }
        // Shuts the self-heal until this leave has settled. Local media is
        // stopped below before the membership is cleared, but the track list
        // is a flow and its last emission can still be in flight behind us:
        // without this, that emission re-declares a call nobody is on and
        // mints a fresh id for it.
        leavingCall = true
        lastCallId = null
        Log.i(JOIN_LOG, "call leave requested")
        act {
            try {
                if (session !== live) return@act
                // Order matters and is the same as the web client's: local
                // media down first, membership cleared second. The other way
                // round leaves a device advertising tracks for a call it has
                // just said it is not on.
                engine?.setCallActive(false)
                CallMicrophoneService.stop(getApplication())
                ScreenShareService.stop(getApplication())
                // Local hang-up must complete even during a relay outage or rekey.
                runCatching { live.release(Roles.MIC) }
                runCatching { live.release(Roles.MONITOR) }
                // Off the call is a stated fact, like leaving the room is.
                // Nobody can guess it from an absent track: a device listening
                // in with everything switched off looks the same.
                runCatching { live.setCall(null) }
                _videos.value = emptyMap()
                _audioActivity.value = dev.forgesworn.kithmoot.media.CallAudioActivity()
                maybeAskBatteryExemption()
            } finally {
                // `callChanging` is a latch on the call control: while it is set
                // the button is disabled and every joinCall() returns without a
                // word. It used to be cleared only when this was still the live
                // session, and the early return above skipped even that, so a
                // session swapped underneath a Leave left the latch set for the
                // rest of the room's life. It is now always cleared; only the
                // local media flags, which belong to THIS session, are held back
                // when the session has moved on.
                leavingCall = false
                if (session === live) {
                    _room.update { it.copy(callChanging = false, callSoundOff = false, micOn = false, micMuted = false, cameraOn = false, screenOn = false, listeningHere = false, mediaConnections = emptyMap(), mediaStuck = emptySet()) }
                } else {
                    _room.update { it.copy(callChanging = false) }
                }
                followPendingNodeMigration()
            }
        }
    }

    /**
     * @param micOn Join with the microphone already live - answering a
     *   ringing call, like a phone call, rather than a manual Join. Camera is
     *   never turned on here; a manual Join keeps today's default of both off.
     *   The caller (see [dev.forgesworn.kithmoot.MainActivity]) is responsible
     *   for the RECORD_AUDIO permission ask; a refusal there still calls this
     *   with `micOn = false` rather than failing the join.
     */
    fun joinCall(micOn: Boolean = false, expectedRoom: String? = null) =
        joinCall(if (micOn) CallJoinAudio.WITH_MIC else CallJoinAudio.LISTEN, expectedRoom)

    fun joinWithoutAudio(expectedRoom: String? = null) = joinCall(CallJoinAudio.WITHOUT_AUDIO, expectedRoom)

    private fun joinCall(audio: CallJoinAudio, expectedRoom: String? = null, expectedRevision: Long? = null) = act {
        if (expectedRoom != null && !isOpenRoom(expectedRoom)) return@act
        if (chatOnly || _room.value.chatOnly) return@act
        if (_room.value.route.nearby) return@act note("Choose Internet only for audio and video calls while nearby chat is being qualified.")
        if (_room.value.joinBusy || memberRelayAsk != null || _room.value.recordingConsent != null) return@act
        if (expectedRevision != null && expectedRevision != joinRevision.get()) return@act
        val live = session ?: return@act
        if (live.requireFleetwing != display.getBoolean(REQUIRE_FLEETWING, false)) return@act note(FLEETWING_REOPEN)
        val revision = joinRevision.incrementAndGet()
        if (audio == CallJoinAudio.WITHOUT_AUDIO) {
            // Silence an already open room before any consent or relay question.
            engine?.silencePreview()
            _room.update { it.copy(callSoundOff = true, listeningHere = false) }
        }
        if (askRecordingConsent(audio.consent)) return@act
        // A node call that ended itself while nobody was looking, or could not
        // be built: build a fresh one and carry this Join out when it is ready.
        if (!_room.value.onCall && (rebuildEndedNodeCall(live, audio) || retryNodeCall(live, audio))) {
            Log.i(JOIN_LOG, "call join remembered reason=node-call-rebuilding")
            return@act
        }
        val state = _room.value
        when (val decision = joinDecision(
            onCall = state.onCall,
            changing = state.callChanging,
            mediaReady = engine != null,
            mediaStarting = state.mediaStarting,
            mediaFault = state.mediaFault,
        )) {
            is JoinDecision.Ignore -> return@act
            is JoinDecision.Refuse -> {
                // Hide my IP address with no relay, and another member's own relay on offer: ask once, naming them.
                if (relayMissingFor === live) {
                    viewModelScope.launch { if (!askMemberRelay(live, audio, revision)) note(decision.message) }
                    return@act
                }
                Log.i(JOIN_LOG, "call join refused reason=no-media")
                return@act note(decision.message)
            }
            is JoinDecision.WhenReady -> {
                // Remembered, not refused. startMedia carries it out.
                Log.i(JOIN_LOG, "call join remembered reason=media-not-ready-yet")
                _room.update { it.copy(pendingCallAudio = audio) }
                return@act
            }
            is JoinDecision.Now -> Unit
        }
        val media = engine ?: return@act
        if (live.nodeRoom != null && nodeManagedCall?.ended != false) {
            return@act note(dev.forgesworn.kithmoot.ui.room.NODE_CALL_UNREACHABLE)
        }
        Log.i(JOIN_LOG, "call join now")
        media.setCallActive(true, soundOff = audio == CallJoinAudio.WITHOUT_AUDIO)
        _room.update { it.copy(onCall = true, pendingCallAudio = audio).withCallMedia() }
        adoptRoomCall(pressed = true)
        takeJoinRoles(live, audio)
    }

    /**
     * The singular roles a join takes, shared by [joinCall] and the
     * remembered join [startMedia] carries out, decided on the call this
     * device has just said it is on.
     *
     * Beside another of this person's devices already on that call, this one
     * joins quietly, whichever way it was joined (Join, or Answer from the
     * banner, the notification or Telecom): no microphone and no microphone
     * claim, and the speaker claimed only weakly ([RoomSession.claimWeakly]),
     * so the sound stays where it is and comes here only once nothing else of
     * theirs claims it. The person moves them by hand, together (Use mic and
     * sound here, or the mic button, which brings the sound with it), or one
     * alone as a deliberate second choice; see [useCallRolesHere]. Nothing
     * starts on its own later. The web client's `besideOwnDevice` in
     * `joinCall` (app/src/main.ts).
     *
     * Otherwise this is the person's device on the call, and it takes the
     * speaker outright: a claim left by another of their devices that is not
     * on this call must not keep its sound from here.
     */
    private fun takeJoinRoles(live: RoomSession, audio: CallJoinAudio) {
        // Even a weak claim would take over the speaker when another device leaves.
        if (audio == CallJoinAudio.WITHOUT_AUDIO) return
        val micOn = audio == CallJoinAudio.WITH_MIC
        val beside = dev.forgesworn.kithmoot.session.ownDeviceElsewhereOnCall(
            live.participants.value, live.identity.participant, live.identity.devicePubkey, live.currentCall()?.id,
        )
        val roles = dev.forgesworn.kithmoot.ui.room.joinClaims(beside, micOn && _room.value.meetingSpeaker)
        if (beside) {
            Log.i(JOIN_LOG, "call joined beside another own device: microphone and sound left where they are")
            roles.weak.forEach { role -> runCatching { live.claimWeakly(role) } }
            return
        }
        // The microphone and the sound together, in one announcement. Clocks
        // that disagree cost only the speaker, never the join or its microphone.
        val together = runCatching { live.claimTogether(roles.claims) }
            .onFailure { Log.w(JOIN_LOG, "speaker claim refused on join") }.isSuccess
        if (micOn) startMicrophoneForJoin(live, claimed = together && Roles.MIC in roles.claims)
    }

    private fun holdCall() = act {
        if (!_room.value.onCall || callHeld.value) return@act
        recordingHoldRevision.incrementAndGet()
        callHeld.value = true
        broadcastGuest?.retire()
        engine?.revokeRecordingVideo(reason = "The call is on hold")
        val state = _room.value
        if (dev.forgesworn.kithmoot.telecom.holdMutesMic(state.micOn, state.micMuted)) {
            micMutedForHold = engine?.localMedia?.setMicrophoneMuted(true) == true
        }
    }

    private fun resumeCall() = act {
        if (!callHeld.value) return@act
        recordingHoldRevision.incrementAndGet()
        callHeld.value = false
        if (micMutedForHold) {
            micMutedForHold = false
            engine?.localMedia?.setMicrophoneMuted(false)
        }
    }

    /**
     * Moves the person's microphone and sound to this device, together, or
     * one of them alone when that is what [choice] asks for: see
     * [dev.forgesworn.kithmoot.ui.room.callRoleHandover]. The device giving
     * them up stops its microphone and its playback when it sees the claims
     * (the role collector beside `startMedia`, and the remote audio gate).
     */
    fun useCallRolesHere(choice: dev.forgesworn.kithmoot.ui.room.CallRoleChoice) = act {
        if (chatOnly || _room.value.chatOnly) return@act
        if (!_room.value.mediaRunning) return@act noteIfJoinPending()
        val live = session ?: return@act
        val state = _room.value
        val plan = dev.forgesworn.kithmoot.ui.room.callRoleHandover(choice, state.micOn, state.micElsewhere, state.micMutedElsewhere)
        val claims = if (Roles.MIC in plan.claims && !state.micOn && !state.meetingSpeaker) {
            // Off the stage: no microphone here, so nothing of the microphone moves.
            if (plan.startMic || Roles.MONITOR !in plan.claims) return@act note(MEETING_LOCKED)
            plan.claims - Roles.MIC
        } else plan.claims
        if (plan.startMic && askRecordingConsent(RecordingConsent.MICROPHONE)) return@act
        val media = if (plan.startMic) engine?.localMedia ?: return@act note(mediaMissing()) else null
        val heldSound = live.localRoles.value.holdsMonitor
        try { live.claimTogether(claims) } catch (e: IllegalStateException) { return@act note(e.message ?: "The handover did not go through.") }
        if (Roles.MONITOR in claims && state.callSoundOff) {
            engine?.listenHere() ?: return@act note(mediaMissing())
            _room.update { it.copy(callSoundOff = false) }
        }
        if (media != null) startClaimedMicrophone(live, media, heldSound || Roles.MONITOR !in claims, muted = plan.startMuted)
    }

    /**
     * Starts the microphone after its claim, muted when the one it replaces
     * was. A microphone that will not start gives back what the press took,
     * the sound included when it was not already here, so the sound never
     * stays on this device while the microphone is on another.
     */
    private fun startClaimedMicrophone(live: RoomSession, media: dev.forgesworn.kithmoot.media.LocalMedia, heldSound: Boolean, muted: Boolean = false) {
        if (!startCallMicrophone(media, muted)) {
            live.release(Roles.MIC)
            if (!heldSound) live.release(Roles.MONITOR)
            note("The microphone would not start.")
        }
    }

    /**
     * The claim-then-start a joining microphone needs, for [takeJoinRoles].
     * Same shape as [toggleMicrophone]'s Start action.
     */
    private fun startMicrophoneForJoin(live: RoomSession, claimed: Boolean) {
        // Joined, but off the stage: in, and listening, with the microphone off.
        if (!_room.value.meetingSpeaker) return note(MEETING_LOCKED)
        val media = engine?.localMedia ?: return
        // Claimed beside the speaker in takeJoinRoles, unless the clocks refused that.
        if (!claimed) live.claim(Roles.MIC)
        if (!startCallMicrophone(media)) {
            live.release(Roles.MIC)
            note("The microphone would not start.")
        }
    }


    private fun startCallMicrophone(media: dev.forgesworn.kithmoot.media.LocalMedia, muted: Boolean = false): Boolean {
        if (appVisible && !CallMicrophoneService.start(getApplication())) {
            note("Keep KithMoot open to use the microphone on this call.")
        }
        var started = false
        try {
            started = media.startMicrophone(muted) != null
            return started
        } finally {
            if (!started) CallMicrophoneService.stop(getApplication())
        }
    }

    /**
     * The mic button's one action, three states.
     *
     * No microphone here yet -> start one. A live microphone -> mute it,
     * keeping it running. A live, muted microphone -> unmute it. Matches the
     * web client: muting never releases the microphone, only leaving the call
     * does (see [leaveCall]). Release stays a distinct, deliberate act - see
     * [setMicrophoneMuted] - this is only the button's own cycle through it.
     */
    fun toggleMicrophone() = act {
        if (chatOnly || _room.value.chatOnly) return@act
        if (!_room.value.mediaRunning) return@act noteIfJoinPending()
        val media = engine?.localMedia ?: return@act note(mediaMissing())
        val live = session ?: return@act
        val action = microphoneAction(_room.value.micOn, _room.value.micMuted)
        if (action != MicrophoneAction.Mute && !_room.value.meetingSpeaker) return@act note(MEETING_LOCKED)
        if (action == MicrophoneAction.Start && askRecordingConsent(RecordingConsent.MICROPHONE)) return@act
        when (action) {
            MicrophoneAction.Start -> {
                // The claim goes first, and not for tidiness: the moment a track
                // appears the roster is republished, and a device that published a
                // microphone it had not yet claimed would see one of its own others
                // still holding the role and shut itself straight back off.
                // The sound comes with it: a microphone here and the sound on
                // another of this person's devices is an echo for everybody else.
                // A deliberate quiet join keeps speaker and mic controls independent.
                val quiet = _room.value.callSoundOff
                val heldSound = live.localRoles.value.holdsMonitor
                live.claimTogether(if (quiet) setOf(Roles.MIC) else dev.forgesworn.kithmoot.ui.room.MIC_BUTTON_CLAIMS)
                startClaimedMicrophone(live, media, heldSound || quiet)
            }
            MicrophoneAction.Mute -> media.setMicrophoneMuted(true)
            MicrophoneAction.Unmute -> media.setMicrophoneMuted(false)
        }
    }

    /**
     * Silence this device's microphone without letting go of it.
     *
     * Deliberately not the same act as [toggleMicrophone] releasing the
     * microphone outright: [toggleMicrophone] never releases it either now,
     * it only mutes and unmutes. This is the lower-level primitive both it
     * and any other caller mute through. Mute keeps the track live and
     * advertises `muted` on the roster, so the room can show who is quiet,
     * and so the slot carrying it keeps progressing for the health ladder to
     * measure.
     */
    fun setMicrophoneMuted(muted: Boolean) = act {
        if (!_room.value.mediaRunning) return@act
        val media = engine?.localMedia ?: return@act
        if (!media.setMicrophoneMuted(muted)) note("There is no microphone running to mute.")
    }

    /** Why a mic, camera or share press found no engine, in the room's own terms. */
    private fun mediaMissing(): String = _room.value.let {
        mediaMissingNote(it.mediaStarting, it.callJoinPending, it.mediaFault)
    }

    /** A press between answering and the engine arriving is not ignored in
     *  silence: the join is remembered, and the person is told it is coming. */
    private fun noteIfJoinPending() {
        if (_room.value.callJoinPending) note(mediaMissing())
    }

    fun setPrioritiseSpeech(on: Boolean) {
        display.edit().putBoolean(PRIORITISE_SPEECH, on).apply()
        _start.update { it.copy(prioritiseSpeech = on) }
        engine?.prioritiseSpeech(on)
    }

    fun showCameraAnyway() {
        if (_room.value.speechPause != null) engine?.showCameraAnyway()
    }

    fun toggleCamera() = act {
        if (chatOnly || _room.value.chatOnly) return@act
        if (!_room.value.mediaRunning) return@act noteIfJoinPending()
        val media = engine?.localMedia ?: return@act note(mediaMissing())
        if (_room.value.cameraOn) {
            revokeLocalRecordingVideo(dev.forgesworn.kithmoot.media.recording.RecordingVideoRole.CAMERA)
            media.stopCamera()
        } else if (!appVisible) {
            return@act
        } else if (!_room.value.meetingSpeaker) {
            note(MEETING_LOCKED)
        } else if (askRecordingConsent(RecordingConsent.CAMERA)) {
            return@act
        } else if (media.startCamera() == null) {
            note("No camera is available here.")
        }
    }

    fun switchCamera() {
        diagnosticCameraFront = !diagnosticUsesFrontCamera()
        engine?.localMedia?.switchCamera()
    }

    /**
     * Whether the application is in front of the person.
     *
     * The camera follows visibility while the call can keep its audio. Camera
     * operations run off the main thread because the driver can take time to
     * finish opening or closing a session.
     */
    fun setAppVisible(visible: Boolean) {
        val resumed = synchronized(nativeRecordingLock) {
            val changed = appVisible != visible
            if (changed) recordingVisibilityRevision.incrementAndGet()
            appVisible = visible
            changed && visible
        }
        if (resumed) session?.takeIf { it.nodeRoom != null }?.let { live ->
            act {
                if (session !== live || !appVisible) return@act
                if (!rebuildEndedNodeCall(live)) retryNodeCall(live)
            }
        }
        runCatching { session?.setCallAway(!visible) }
        if (!visible) broadcastGuest?.retire()
        roomTrace?.record(RelayTraceEvent.VISIBILITY, if (visible) 1 else 0)
        // Back in front of the person, perhaps after a night: renew this
        // device's credential now if the wall clock says it is due.
        if (visible) {
            session?.checkCredential(dev.forgesworn.kithmoot.session.CredentialMoment.RESUME)
            if (engine?.localMedia?.tracks?.value?.any { it.role == Roles.MIC } == true) {
                CallMicrophoneService.start(getApplication())
            }
        }
        if (!visible) {
            val video = synchronized(nativeRecordingLock) { nativeRecordingOwner?.layout != null }
            if (video) {
                engine?.revokeRecordingVideo(reason = "Recording paused while KithMoot is hidden")
                changeNativeRecordingPause(true)
            }
        }
        if (!visible) {
            _room.update { it.copy(nativeHosting = it.nativeHosting?.paused(),
                joinUrl = if (it.nativeHosting != null) "" else it.joinUrl,
                letInAsks = if (it.nativeHosting != null) emptyList() else it.letInAsks) }
            nativeKeeperEntry?.close()
        }
        if (!visible) stopRoomSharing()
        if (!visible && freshNearbyOpening) { entryJob?.cancel(); return }
        engine?.localMedia?.let { media ->
            val preceding = cameraVisibilityJob
            cameraVisibilityJob = viewModelScope.launch(Dispatchers.Default) {
                preceding?.join()
                synchronized(mediaControlLock) {
                    if (engine?.localMedia !== media || (visible && !appVisible)) return@synchronized
                    val room = _room.value
                    if (visible && media.localCameraTrack != null && (!room.mediaRunning || !room.meetingSpeaker)) {
                        media.stopCamera()
                    }
                    media.setAppVisible(visible)
                }
            }
        }
        parkJob?.cancel()
        parkJob = null
        if (!visible && savedRoom?.route?.nearby == true && nearbyParkJob?.isActive != true) {
            nearbyTransport?.close()
            nearbyOwner?.close()
            parkedRoomId = savedRoom?.id
            // Do not cancel this teardown when the app returns quickly. The
            // closed radio must not be left attached to a still-open screen.
            entryJob?.takeIf { it.isActive }?.cancel()
            nearbyParkJob = viewModelScope.launch {
                if (entering.awaitAcquire(ENTRY_GATE_WAIT_MS)) {
                    entering.release()
                    if (_stage.value == Stage.ROOM) leave()
                    _start.first { !it.busy }
                    if (appVisible) resumeParked()
                } else note("Bluetooth is paused. Leave and reopen the room to reconnect.")
            }
        } else if (visible && nearbyParkJob?.isActive != true) resumeParked()
        else if (!visible && savedRoom?.route?.nearby != true) armPark()
    }

    private var nearbyParkJob: Job? = null

    @Volatile private var appVisible: Boolean = true
    private var cameraVisibilityJob: Job? = null

    private var parkJob: Job? = null
    /** The room [armPark] closed while the app was hidden, reopened on the way back unless something else opens first. */
    @Volatile private var parkedRoomId: String? = null

    /**
     * Hands a room left on screen behind other apps to the closed-app
     * listener once it has sat idle for [PARK_HIDDEN_ROOM_AFTER_MS]; see
     * [shouldParkHiddenRoom]. Anything starting in the room meanwhile starts
     * the wait again.
     */
    private fun armPark() {
        if (chatOnly || _stage.value != Stage.ROOM) return
        parkJob = viewModelScope.launch {
            var idleSince: Long? = null
            while (!appVisible) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (_stage.value != Stage.ROOM) return@launch
                if (visibleBoardWindow != null || !shouldParkHiddenRoom(parkCheck())) idleSince = null
                else if (idleSince == null) idleSince = now
                else if (now - idleSince >= PARK_HIDDEN_ROOM_AFTER_MS) {
                    val id = savedRoom?.id ?: return@launch
                    parkedRoomId = id
                    roomTrace?.record(RelayTraceEvent.PARK)
                    Log.i(JOIN_LOG, "parked hidden room after idleMs=${now - idleSince}")
                    leave()
                    return@launch
                }
                delay(PARK_CHECK_INTERVAL_MS)
            }
        }
    }

    private fun parkCheck(): ParkCheck {
        val saved = savedRoom
        val room = _room.value
        val app = getApplication<KithMootApplication>()
        val delivery = saved?.let {
            val usesLink = it.relays.any { url -> linkConsents.activeRoute(it.participant, it.id, url) != null }
            DeliveryCandidate(
                roomId = it.id,
                allowsInternet = it.route.internet,
                anonymous = anonymousRoom || it.anonymous,
                quiet = it.policy?.quiet == true || it.quietState != null,
                ended = it.retired || it.movedOn || it.ended(epochSeconds()),
                epochId = (session?.epochState?.value as? dev.forgesworn.kithmoot.session.RoomEpochState.Active)?.trafficRoom,
                needsBunker = usesLink && it.viaAccount &&
                    runCatching { accounts.load()?.method == "bunker" }.getOrDefault(true),
            )
        }
        return ParkCheck(
            delivery = delivery,
            listenerReceiving = dev.forgesworn.kithmoot.service.BackgroundCallListenerService.alive &&
                dev.forgesworn.kithmoot.service.BackgroundDeliverySettings(app).enabled(),
            chatOnly = chatOnly,
            onCall = room.onCall,
            callJoinPending = room.callJoinPending,
            callChanging = room.callChanging,
            mediaStarting = room.mediaStarting,
            screenOn = room.screenOn,
            recording = room.recording != dev.forgesworn.kithmoot.protocol.RecordingView.Off || consentedRecording != null,
            // Not the `opening` job: it outlives the media build it starts, which mediaStarting already covers.
            busy = entering.held.value || _start.value.busy || room.chatSending || room.chatPending ||
                room.workBusy || room.roomUpdate != null,
        )
    }

    /** A notification tap, answer or link came in with the return: it opens instead of the parked room. */
    fun forgetParkedRoom() { parkedRoomId = null }

    /** Back in front: reopens the room [armPark] closed, unless a notification tap or link opened another first. */
    private fun resumeParked() {
        val id = parkedRoomId ?: return
        viewModelScope.launch {
            delay(RESUME_PARKED_AFTER_MS)
            if (parkedRoomId != id || _stage.value != Stage.START) return@launch
            parkedRoomId = null
            Log.i(JOIN_LOG, "reopening parked room")
            reopenRoom(id)
        }
    }

    /**
     * Choose what is drawn behind you, or choose nothing.
     *
     * Applied to the running camera at once and remembered on this device.
     * Passing a null scene turns it off, which is the only route by which this
     * device's camera goes out untouched.
     */
    fun chooseBackground(scene: SeaScene?, fish: Boolean) {
        val choice = _room.value.background.copy(scene = scene, fish = fish)
        backgrounds.save(choice)
        _room.update { it.copy(background = choice) }
        engine?.localMedia?.setBackground(choice)
    }

    fun chooseFacePrivacy(mode: FacePrivacyMode) {
        val choice = _room.value.background.copy(face = mode)
        backgrounds.save(choice)
        _room.update { it.copy(background = choice, facePrivacyStatus = "") }
        engine?.localMedia?.setBackground(choice)
    }

    /**
     * The camera went away without being asked.
     *
     * The capturer is already dead by the time this arrives; what is left is to
     * let go of it, so the roster stops advertising a camera track that carries
     * nothing and the control stops claiming to be on. Handed to [act] rather
     * than run here, because it arrives on the capturer's own thread and
     * releasing the capturer from there would wait on that same thread.
     */
    private fun cameraLost(media: LocalMedia) = act {
        if (engine?.localMedia !== media || !appVisible || !media.cameraCaptureFailed) return@act
        revokeLocalRecordingVideo(dev.forgesworn.kithmoot.media.recording.RecordingVideoRole.CAMERA)
        media.stopCamera()
        note("Android took the camera away. Tap Camera to start it again.")
    }

    /**
     * Starts sharing the screen from the consent the user has just given.
     *
     * The foreground service goes up first and we wait for it to actually be
     * foreground. On Android 14 and later the platform refuses to create a
     * projection at all unless a `mediaProjection` service is already running,
     * and the failure is a `SecurityException` rather than a null.
     */
    fun startScreenShare(permission: Intent, shareAudio: Boolean = true, redact: Boolean = false, composeAreas: Boolean = false) {
        if (!_room.value.mediaRunning) return
        if (!_room.value.meetingSpeaker) return note(MEETING_LOCKED)
        val media = engine?.localMedia ?: return note(mediaMissing())
        if (media.localScreenTrack != null || screenShareStart?.isActive == true) return
        val scope = sessionScope ?: return
        val live = session
        media.onScreenContent = { width, height, visible ->
            if (engine?.localMedia === media && session === live) shareDrawingOverlay.content(width, height, visible)
        }
        screenShareStart = scope.launch {
            ScreenShareService.start(getApplication())
            val running = withTimeoutOrNull(5_000) { ScreenShareService.running.first { it } }
            if (running != true) {
                ScreenShareService.stop(getApplication())
                return@launch note("Android would not start the screen-sharing notification.")
            }
            val started = withContext(Dispatchers.Default) { synchronized(mediaControlLock) { runCatching {
                check(_room.value.mediaRunning && engine?.localMedia === media && session === live) { "The call has ended." }
                media.startScreenShare(permission, shareAudio, redact, composeAreas)
            } } }
            if (started.getOrNull() == null) {
                ScreenShareService.stop(getApplication())
                note("Screen sharing did not start: " + (started.exceptionOrNull()?.message ?: "the capture was refused"))
            } else if (!redact && !composeAreas && session === live && engine?.localMedia === media) {
                val id = started.getOrThrow()!!.id()
                shareDrawingOverlay.start(id,
                    draw = { annotation -> if (session === live && media.localScreenTrack?.id() == id) drawOnShare(annotation) },
                    ended = { if (session === live && media.localScreenTrack?.id() == id) stopScreenShare() },
                )
            }
        }
    }

    fun stopScreenShare() = act {
        shareDrawingOverlay.close()
        revokeLocalRecordingVideo(dev.forgesworn.kithmoot.media.recording.RecordingVideoRole.SCREEN)
        engine?.localMedia?.stopScreenShare()
        ScreenShareService.stop(getApplication())
    }

    fun screenShareDeclined() {
        note("Screen sharing needs Android's permission. Nothing was shared.")
    }

    /**
     * Settings › Privacy › Confirm when messages reach this device. Kept on this phone. Read at
     * every receipt, so it applies at once in a room already open; ticks from other people's
     * confirmations still show either way.
     */
    fun setSendDeliveryReceipts(on: Boolean) {
        display.edit().putBoolean(SEND_DELIVERY_RECEIPTS, on).apply()
        _start.update { it.copy(sendDeliveryReceipts = on) }
    }

    fun setRequireFleetwing(on: Boolean) {
        display.edit().putBoolean(REQUIRE_FLEETWING, on).apply()
        _start.update { it.copy(requireFleetwing = on) }
    }

    /** Settings › Privacy › Hide my IP address on calls. Kept on this phone; applies from the next room opened. */
    fun setHideIpOnCalls(on: Boolean) {
        display.edit().putBoolean(HIDE_IP_ON_CALLS, on).apply()
        _start.update { it.copy(hideIpOnCalls = on) }
    }

    private val filePreferences: android.content.SharedPreferences
        get() = getApplication<Application>().getSharedPreferences(MEDIA_STORAGE_PREFERENCES, android.content.Context.MODE_PRIVATE)

    private fun refreshFiles(retired: Boolean = _start.value.files.retired) {
        _start.update { it.copy(files = fileChoiceOf(filePreferences, retired)) }
    }

    /**
     * The notice's button (the web's Send in S0): this device now uses the
     * default server, and a held file goes to it. A failed upload after this
     * leaves the choice made: the person did act. A long paste is sent by the
     * composer pressing Send again.
     */
    fun acceptFileNotice() {
        val notice = _room.value.fileNotice ?: return
        val origin = try { dev.forgesworn.kithmoot.session.acceptDefaultFileServer(filePreferences, notice.origin) }
            catch (error: Exception) { return note(error.message ?: "Choose another server.") }
        _room.update { it.copy(fileNotice = null) }
        refreshFiles(retired = false)
        notice.file?.let { uploadChatFile(it, origin) }
    }

    fun dismissFileNotice() = _room.update { it.copy(fileNotice = null) }
    fun dismissFilesOff() = _room.update { it.copy(filesOff = null) }

    /** Settings › Privacy › Where files go › A public server. */
    fun choosePublicFileServer() {
        val first = dev.forgesworn.kithmoot.session.PUBLIC_FILE_SERVERS.firstOrNull() ?: return
        dev.forgesworn.kithmoot.session.chooseFileServer(filePreferences, first.origin, dev.forgesworn.kithmoot.session.FileServerVia.DEFAULT)
        afterFileChoice()
    }

    /** My own server › Use this server. Null when it is saved, else what to say. */
    fun chooseOwnFileServer(value: String): String? = try {
        dev.forgesworn.kithmoot.session.chooseFileServer(filePreferences, value, dev.forgesworn.kithmoot.session.FileServerVia.TYPED)
        afterFileChoice()
        null
    } catch (error: Exception) {
        if (error.message == dev.forgesworn.kithmoot.session.FORGESWORN_STORAGE_CLOSED) "${dev.forgesworn.kithmoot.session.FORGESWORN_STORAGE_CLOSED} Choose another server."
        else "Type an address that starts with https://."
    }

    /** Nowhere. */
    fun chooseNoFileUploads() {
        dev.forgesworn.kithmoot.session.stopFileUploads(filePreferences)
        afterFileChoice()
    }

    /** A choice made from the notice (Choose another server) is the person acting: a held file goes where they chose, or says why it can't. */
    private fun afterFileChoice() {
        refreshFiles(retired = false)
        val held = _room.value.fileNotice?.file
        _room.update { it.copy(fileNotice = null, filesOff = null) }
        held?.let { pickChatAttachment(it) }
    }

    /** Called with the installation accountGate held, including on final-Nostr
     * generations: intermediate private emissions may be conflated by StateFlow. */
    private suspend fun pauseStaleOrdinaryRoom(snapshot: dev.forgesworn.kithmoot.account.AccountNetworkPolicy.Snapshot) {
        val oldSession = gate.withLock {
            if (!dev.forgesworn.kithmoot.account.staleOrdinaryRoomNetwork(ordinaryRoomNetwork, snapshot)) null
            else sessionScope?.coroutineContext?.get(Job).also {
                closeSession()
                _stage.value = Stage.START
                _start.update { state -> state.copy(busy = false, opening = null, notice = "This room is paused after the network choice changed. Open it again when ready.") }
            }
        }
        oldSession?.join()
    }

    fun setAccountNetworkMode(mode: AccountNetworkMode) {
        viewModelScope.launch(Dispatchers.IO) { accountGate.withLock {
            try { networkPolicy.set(mode) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                val message = networkPolicy.state.value.persistenceError ?: "The network choice could not be saved."
                _start.update { it.copy(error = message) }
                note(message)
            } finally {
                networkPolicy.joinInvalidated()
                pauseStaleOrdinaryRoom(networkPolicy.token())
                if (!chatOnly) reconcileAccountServices(accountSession)
            }
        } }
    }

    fun setProfilesEnabled(enabled: Boolean) {
        if (enabled && session?.nodeRoom != null) return
        if (enabled && !nostrActionAllowed()) return
        if ((anonymousRoom || !(_room.value.route.internet)) && enabled) return
        display.edit().putBoolean("publicProfiles", enabled).apply()
        if (!enabled) {
            dev.forgesworn.kithmoot.ui.room.forgetProfilePictures()
            viewModelScope.launch { dev.forgesworn.kithmoot.ui.room.clearSavedProfilePictures(getApplication()) }
        }
        _start.update { it.copy(publicProfiles = enabled, privateChatProfiles = if (enabled) it.privateChatProfiles else emptyMap()) }
        _room.update { state -> state.copy(profilesEnabled = enabled,
            profiles = if (enabled) state.profiles else state.profiles.filterKeys { it == state.selfParticipant && it == _start.value.account?.pubkey }) }
        if (enabled) _start.value.account?.pubkey?.let(::lookUpAccountProfile)
    }

    fun setLoudspeakerOn(on: Boolean) {
        val routing = engine?.audioRouting
        if (routing != null) {
            routing.setLoudspeakerOn(on)
            // The route flow owns the button while media exists. A request
            // alone is not evidence that Android changed the output.
        } else {
            display.edit().putBoolean(dev.forgesworn.kithmoot.media.LOUDSPEAKER_ON_PREFERENCE, on).apply()
            _room.update { if (it.loudspeakerOn == on) it else it.copy(loudspeakerOn = on) }
        }
    }

    /** A self-view shown as a mirror is what most people expect, and some find
     *  it backwards. Remembered for this device, not the room. */
    fun setMirrorSelf(enabled: Boolean) {
        display.edit().putBoolean(MIRROR_SELF, enabled).apply()
        _start.update { it.copy(mirrorSelf = enabled) }
        _room.update { it.copy(mirrorSelf = enabled) }
    }

    fun refreshCadence() = cadenceAction { record, who, secondary ->
        refreshCadence(record, who, secondary)
    }

    /**
     * One explicit NIP-77 comparison of the current room address. It carries
     * only event IDs and timestamps. A box-only event can be retrieved only by
     * the separate button enabled by this comparison. A second, independently
     * visible action may offer only exact phone-only events that this phone
     * retained in its encrypted, bounded offer archive.
     */
    fun compareRoomHistoryWithBothy() {
        val record = savedRoom ?: return
        val who = identity ?: return
        val relay = pool ?: return
        val scope = sessionScope ?: return
        val state = _room.value.nip77 ?: return
        if (state.busy) return
        _room.update { it.copy(nip77 = state.copy(busy = true, detail = "Comparing event IDs with Bothy. No messages move.")) }
        scope.launch(Dispatchers.IO) {
            try {
                val account = accountSession?.account ?: error("Sign in as this room's account before comparing history.")
                require(record.viaAccount && account.pubkey == who.participant) {
                    "This room is not owned by the signed-in account."
                }
                val url = relayUrls.singleOrNull()?.takeIf {
                    LinkRelayAddress.canonical(it) == it && it in circleRelaySet()
                } ?: error("Connect this room to one verified Link-carried Bothy before comparing history.")
                val epoch = session?.epochKeys() ?: error("This room is no longer open.")
                val address = deriveChatChannel(epoch.id, epoch.key).id
                val until = epochSeconds()
                val since = maxOf(0, until - 30L * 24 * 60 * 60)
                val records = nip77Events.records(account.pubkey, record.id, address, since, until)
                val result = relay.reconcileNip77(
                    url = url,
                    filter = Filter(kinds = listOf(KIND_CHAT), tags = mapOf("#d" to listOf(address)),
                        since = since, until = until, limit = 127),
                    records = records,
                )
                val phoneOnly = result.have.map { it.toHex() }.toSet()
                val offerIds = nip77Offers.available(account.pubkey, record.id, address, since, until, phoneOnly)
                    .map(NostrEvent::id).toSet()
                updateNip77Result(relay, result, Nip77ReconciliationPlan(
                    account = account.pubkey,
                    roomId = record.id,
                    relayUrl = url,
                    address = address,
                    since = since,
                    until = until,
                    fetchIds = result.need.map { it.toHex() }.toSet(),
                    offerIds = offerIds,
                ))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = (error as? java.util.concurrent.ExecutionException)?.cause?.message
                    ?: error.message ?: "Bothy could not compare this room's event IDs."
                if (pool === relay) _room.update { current ->
                    current.copy(nip77 = current.nip77?.copy(busy = false, detail = message))
                }
            }
        }
    }

    private fun updateNip77Result(relay: RelayPool, result: Nip77Reconciliation, plan: Nip77ReconciliationPlan) {
        if (pool !== relay) return
        nip77Plan = plan.takeIf { it.fetchIds.isNotEmpty() || it.offerIds.isNotEmpty() }
        _room.update { current ->
            current.copy(nip77 = current.nip77?.copy(
                busy = false,
                fetchAvailable = plan.fetchIds.isNotEmpty(),
                offerAvailable = plan.offerIds.isNotEmpty(),
                detail = "Comparison complete: Bothy has " + result.need.size + " IDs this phone has not fetched; " +
                    "this phone has " + result.have.size + " IDs not offered to Bothy. No messages moved." +
                    if (plan.fetchIds.isEmpty()) "" else " Fetch is available only for Bothy's listed IDs." +
                    if (plan.offerIds.isEmpty()) "" else " Offer is available only for ${plan.offerIds.size} encrypted event(s) retained on this phone.",
            ))
        }
    }

    /**
     * Retrieves exactly the current comparison's box-only IDs from that same
     * Link-authenticated Bothy. Returned outer events still pass the normal
     * room decryption, credential and replay checks before they reach the UI.
     */
    fun fetchComparedHistoryFromBothy() {
        val plan = nip77Plan ?: return
        val record = savedRoom ?: return
        val who = identity ?: return
        val relay = pool ?: return
        val live = session ?: return
        val scope = sessionScope ?: return
        val state = _room.value.nip77 ?: return
        if (state.busy || !state.fetchAvailable) return
        _room.update { it.copy(nip77 = state.copy(busy = true, fetchAvailable = false, detail = "Requesting only Bothy's compared event IDs. Each message will still be verified locally.")) }
        scope.launch(Dispatchers.IO) {
            try {
                val account = accountSession?.account ?: error("Sign in as this room's account before retrieving history.")
                require(record.viaAccount && account.pubkey == who.participant && plan.account == account.pubkey && plan.roomId == record.id) {
                    "This comparison no longer belongs to the signed-in room account."
                }
                require(pool === relay && relayUrls.singleOrNull() == plan.relayUrl && plan.relayUrl in circleRelaySet()) {
                    "This room's verified Bothy changed. Compare IDs again before retrieving anything."
                }
                val epoch = live.epochKeys()
                require(deriveChatChannel(epoch.id, epoch.key).id == plan.address) {
                    "This room changed its encryption epoch. Compare IDs again before retrieving anything."
                }
                val events = relay.fetchNip77Events(
                    url = plan.relayUrl,
                    filter = Filter(
                        ids = plan.fetchIds.sorted(),
                        kinds = listOf(KIND_CHAT),
                        tags = mapOf("#d" to listOf(plan.address)),
                        since = plan.since,
                        until = plan.until,
                        limit = plan.fetchIds.size,
                    ),
                    ids = plan.fetchIds,
                )
                events.forEach(live::onChatEvent)
                val remaining = plan.fetchIds - events.map(NostrEvent::id).toSet()
                if (pool === relay && nip77Plan == plan) {
                    nip77Plan = plan.copy(fetchIds = remaining).takeIf { it.fetchIds.isNotEmpty() || it.offerIds.isNotEmpty() }
                    _room.update { current -> current.copy(nip77 = current.nip77?.copy(
                        busy = false,
                        fetchAvailable = remaining.isNotEmpty(),
                        offerAvailable = plan.offerIds.isNotEmpty(),
                        detail = "Bothy returned ${events.size} compared record(s). They are shown only if normal local decryption and credential checks accept them." +
                            if (remaining.isEmpty()) "" else " ${remaining.size} compared ID(s) were not returned; compare again before retrying.",
                    )) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = (error as? java.util.concurrent.ExecutionException)?.cause?.message
                    ?: error.message ?: "Bothy could not retrieve the compared event IDs."
                if (pool === relay && nip77Plan == plan) _room.update { current ->
                    current.copy(nip77 = current.nip77?.copy(busy = false, fetchAvailable = true, detail = message))
                }
            }
        }
    }

    /**
     * Offers only the current comparison's phone-only events that remain in
     * the encrypted local archive. The same Link-authenticated box must
     * acknowledge every exact event; this is never background replication.
     */
    fun offerComparedHistoryToBothy() {
        val plan = nip77Plan ?: return
        val record = savedRoom ?: return
        val who = identity ?: return
        val relay = pool ?: return
        val live = session ?: return
        val scope = sessionScope ?: return
        val state = _room.value.nip77 ?: return
        if (state.busy || !state.offerAvailable) return
        _room.update { it.copy(nip77 = state.copy(busy = true, offerAvailable = false,
            detail = "Offering only this comparison's encrypted phone events to Bothy. Nothing goes to a public relay.")) }
        scope.launch(Dispatchers.IO) {
            try {
                val account = accountSession?.account ?: error("Sign in as this room's account before offering history.")
                require(record.viaAccount && account.pubkey == who.participant && plan.account == account.pubkey && plan.roomId == record.id) {
                    "This comparison no longer belongs to the signed-in room account."
                }
                require(pool === relay && relayUrls.singleOrNull() == plan.relayUrl && plan.relayUrl in circleRelaySet()) {
                    "This room's verified Bothy changed. Compare IDs again before offering anything."
                }
                val epoch = live.epochKeys()
                require(deriveChatChannel(epoch.id, epoch.key).id == plan.address) {
                    "This room changed its encryption epoch. Compare IDs again before offering anything."
                }
                val events = nip77Offers.available(account.pubkey, record.id, plan.address, plan.since, plan.until, plan.offerIds)
                require(events.map(NostrEvent::id).toSet() == plan.offerIds) {
                    "The compared phone events are no longer retained here. Compare IDs again before offering anything."
                }
                val offered = relay.offerNip77Events(
                    url = plan.relayUrl,
                    filter = Filter(ids = plan.offerIds.sorted(), kinds = listOf(KIND_CHAT), tags = mapOf("#d" to listOf(plan.address)),
                        since = plan.since, until = plan.until, limit = plan.offerIds.size),
                    events = events,
                )
                if (pool === relay && nip77Plan == plan) {
                    nip77Plan = plan.copy(offerIds = emptySet()).takeIf { it.fetchIds.isNotEmpty() }
                    _room.update { current -> current.copy(nip77 = current.nip77?.copy(
                        busy = false,
                        fetchAvailable = plan.fetchIds.isNotEmpty(),
                        offerAvailable = false,
                        detail = "Bothy acknowledged $offered exact encrypted event(s) from this phone. No public relay was used.",
                    )) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = (error as? java.util.concurrent.ExecutionException)?.cause?.message
                    ?: error.message ?: "Bothy could not accept this custody offer."
                if (pool === relay && nip77Plan == plan) _room.update { current ->
                    current.copy(nip77 = current.nip77?.copy(busy = false, offerAvailable = true, detail = message))
                }
            }
        }
    }

    fun startCadence() = cadenceAction { record, who, secondary ->
        val access = cadenceAccess(record, who, secondary)
        val context = requireNotNull(access.context) { access.reason ?: "Cadence is unavailable." }
        val existing = CadenceSchedule.primary(
            cadenceLeases.all(record.id, who.devicePubkey), context.key, DeadDrop.epochIndexAt(epochSeconds()),
        )
        if (existing != null) {
            refreshCadence(record, who, secondary)
            return@cadenceAction
        }
        require(!_room.value.chatSending && _room.value.pendingChats.none { it.state == dev.forgesworn.kithmoot.session.PendingChatState.SENDING }) {
            "Wait for this phone's current quiet message to finish before scheduling Bothy."
        }
        require(quietTransport?.pending == 0) {
            "Wait for this phone's queued quiet messages to leave before scheduling Bothy."
        }
        val now = epochSeconds()
        val status = cadenceClient.status(who.participant, context.scope, cadenceId(), who, now).get().answer
        if (!status.ready) {
            _room.update { it.copy(cadence = CadenceViewState(
                eligible = true,
                state = "not-ready",
                detail = "Bothy is not ready: ${status.missing.joinToString(", ")}.",
            )) }
            return@cadenceAction
        }
        val start = status.earliestStartEpoch
        val credentialExpiry = who.credential.tagValue("expiration")?.toLongOrNull()
            ?: throw IllegalStateException("The device credential has no expiry.")
        val end = minOf(start + 12, credentialExpiry / 3600, context.grantExpiresAt / 3600)
        require(end > start) { "This device credential expires too soon. Reopen the room and try again." }
        val generation = (cadenceLeases.all(record.id, who.devicePubkey).maxOfOrNull { it.plan.generation } ?: 0) + 1
        val options = CadenceLeaseOptions(
            context.scope, cadenceId(), cadenceId(), generation, context.deviceSlot,
            status.currentEpoch, start, end, context.roomKey, context.publicRelays, listOf("local"), epochSeconds(),
        )
        cadenceClient.stage(who.participant, options, who, epochSeconds(), cadenceLeases).get()
        val view = scheduleView(context, record.id, who.devicePubkey)
        _room.update { it.copy(cadence = view) }
    }

    /**
     * Stage the next generation of the running lease, starting exactly at its
     * end so there is never a second scheduler or a gap. Only ever pressed by
     * the person; a lease that is not renewed ends at its promised boundary.
     */
    fun renewCadence() = cadenceAction { record, who, secondary ->
        val access = cadenceAccess(record, who, secondary)
        val context = requireNotNull(access.context) { access.reason ?: "Cadence is unavailable." }
        val status = cadenceClient.status(who.participant, context.scope, cadenceId(), who, epochSeconds()).get().answer
        val credentialExpiry = who.credential.tagValue("expiration")?.toLongOrNull()
            ?: throw IllegalStateException("The device credential has no expiry.")
        val renewal = if (!status.ready) CadenceRenewal.Refused("Bothy is not ready: ${status.missing.joinToString(", ")}.")
            else CadenceSchedule.renewal(
                cadenceLeases.all(record.id, who.devicePubkey), context.key, status.currentEpoch,
                status.earliestStartEpoch, credentialExpiry / 3600, context.grantExpiresAt / 3600,
            )
        when (renewal) {
            is CadenceRenewal.Refused -> {
                val view = scheduleView(context, record.id, who.devicePubkey).copy(detail = renewal.reason)
                _room.update { it.copy(cadence = view) }
            }
            is CadenceRenewal.Ready -> {
                val options = CadenceLeaseOptions(
                    context.scope, cadenceId(), renewal.leaseId, renewal.generation, context.deviceSlot,
                    status.currentEpoch, renewal.startEpoch, renewal.endEpoch, context.roomKey, context.publicRelays,
                    listOf("local"), epochSeconds(),
                )
                cadenceClient.stage(who.participant, options, who, epochSeconds(), cadenceLeases).get()
                val view = scheduleView(context, record.id, who.devicePubkey)
                _room.update { it.copy(cadence = view) }
            }
        }
    }

    fun stopCadence() = cadenceAction { record, who, secondary ->
        val access = cadenceAccess(record, who, secondary)
        val context = requireNotNull(access.context) { access.reason ?: "Bothy could not stop the schedule." }
        val failure = runCatching { stopCadenceLeases(context, who, record.id) }.exceptionOrNull()
        runCatching { scheduleView(context, record.id, who.devicePubkey) }.onSuccess { view -> _room.update { it.copy(cadence = view) } }
        failure?.let { throw it }
    }

    private fun cadenceAction(action: suspend (SavedRoom, RoomIdentity, Boolean) -> Unit) {
        val record = savedRoom ?: return
        val who = identity ?: return
        val scope = sessionScope ?: return
        if (_room.value.cadence?.busy == true) return
        _room.update { state -> state.copy(cadence = state.cadence?.copy(busy = true)) }
        scope.launch(Dispatchers.IO) {
            try {
                cadenceGate.withLock { action(record, who, _room.value.secondary) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = (error as? java.util.concurrent.ExecutionException)?.cause?.message ?: error.message ?: "Cadence could not be changed."
                _room.update { state -> state.copy(cadence = state.cadence?.copy(state = "blocked", detail = message)) }
            } finally {
                _room.update { state -> state.copy(cadence = state.cadence?.copy(busy = false)) }
            }
        }
    }

    private fun refreshCadence(record: SavedRoom, who: RoomIdentity, secondary: Boolean) {
        val access = cadenceAccess(record, who, secondary)
        val context = access.context
        if (context == null) {
            _room.update { it.copy(cadence = CadenceViewState(detail = access.reason ?: "Cadence is unavailable.")) }
            return
        }
        val live = CadenceSchedule.live(cadenceLeases.all(record.id, who.devicePubkey), context.key)
        if (live.isEmpty()) {
            val status = cadenceClient.status(who.participant, context.scope, cadenceId(), who, epochSeconds()).get().answer
            _room.update { it.copy(cadence = CadenceViewState(
                eligible = true,
                state = if (status.ready) "off" else "not-ready",
                detail = if (status.ready) "Bothy is ready to take over this phone's quiet cadence for up to twelve hours."
                    else "Bothy is not ready: ${status.missing.joinToString(", ")}.",
            )) }
            return
        }
        // A renewal leaves two live leases; each is resolved, because the earlier one is the one Bothy is running.
        for (current in live) {
            val resolved = resolveCadence(context, who, current)
            val result = if (resolved === current) {
                cadenceClient.leaseStatus(who.participant, context.scope, who, current, cadenceId(), epochSeconds(), cadenceLeases).get().lease
            } else resolved
            recoverCadenceQueue(context, who, result)
        }
        val view = scheduleView(context, record.id, who.devicePubkey)
        _room.update { it.copy(cadence = view) }
    }

    /** Learn the outcome of a lease whose reply was lost, never reclaiming its counters on a timeout. */
    private fun resolveCadence(context: CadenceContext, who: RoomIdentity, current: StoredCadenceLease): StoredCadenceLease {
        if (current.ownership != CadenceOwnership.CLIENT_EXCLUDED) return current
        return try {
            cadenceClient.retryStage(who.participant, context.scope, who, current, epochSeconds(), cadenceLeases).get().lease
        } catch (_: Exception) {
            cadenceClient.leaseStatus(who.participant, context.scope, who, current, cadenceId(), epochSeconds(), cadenceLeases).get().lease
        }
    }

    /**
     * Stop every live lease, including a staged renewal, each at its own safe
     * boundary. Bothy checks a boundary against its own epoch. A phone clock
     * behind Bothy's, within the two-minute signing allowance, can still read
     * the previous hour, and a boundary from it is one Bothy refuses, so the
     * boundaries come from Bothy's epoch.
     */
    private fun stopCadenceLeases(context: CadenceContext, who: RoomIdentity, room: String) {
        CadenceSchedule.live(cadenceLeases.all(room, who.devicePubkey), context.key).forEach { resolveCadence(context, who, it) }
        val epoch = cadenceClient.status(who.participant, context.scope, cadenceId(), who, epochSeconds()).get().answer.currentEpoch
        val targets = CadenceSchedule.stopTargets(cadenceLeases.all(room, who.devicePubkey), context.key, epoch)
        var failure: Exception? = null
        for ((lease, boundary) in targets) {
            try {
                cadenceClient.stop(who.participant, context.scope, who, lease, cadenceId(), boundary, epochSeconds(), cadenceLeases).get()
            } catch (error: Exception) {
                failure = failure ?: error
            }
        }
        failure?.let { throw it }
    }

    /**
     * Bothy's rekey retires every lease under the old key but reports only its
     * target, so the target is the lease holding this epoch's queued messages.
     */
    private fun epochCadence(record: SavedRoom, who: RoomIdentity, epoch: EpochKeys): StoredCadenceLease? {
        val live = cadenceLeases.all(record.id, who.devicePubkey).filter {
            it.ownership != CadenceOwnership.ENDED &&
                it.plan.trafficRoom == epoch.id && it.plan.roomGeneration == epoch.epoch.toLong() + 1
        }
        val now = DeadDrop.epochIndexAt(epochSeconds())
        return live.firstOrNull { now in it.plan.startEpoch until it.plan.endEpoch } ?: live.minByOrNull { it.plan.startEpoch }
    }

    private fun cadenceCoordinate(lease: StoredCadenceLease?) = lease?.let {
        CadenceEpochCoordinate(
            it.plan.nodeId, it.plan.leaseId, it.plan.generation,
            it.plan.trafficRoom, it.plan.roomGeneration,
        )
    }

    private fun cadenceRekeyId(cause: String, lease: StoredCadenceLease, nextRoomGeneration: Long): String =
        Digests.sha256(
            "kithmoot/cadence/rekey/v1\u0000$cause\u0000${lease.plan.leaseId}\u0000${lease.plan.generation}\u0000$nextRoomGeneration"
                .toByteArray(Charsets.UTF_8),
        ).toHex().take(32)

    /** Resolve a possibly lost lease result, then advance Bothy's durable room-generation fence. */
    private fun retireCadenceForEpoch(
        record: SavedRoom,
        who: RoomIdentity,
        secondary: Boolean,
        cause: String,
        nextRoomGeneration: Long,
        coordinate: CadenceEpochCoordinate?,
    ): StoredCadenceLease? {
        if (coordinate == null) return null
        val access = cadenceAccess(record, who, secondary)
        val context = requireNotNull(access.context) { access.reason ?: "Bothy cadence authority is unavailable" }
        require(
            context.scope.nodeId == coordinate.nodeId && context.scope.trafficRoom == coordinate.trafficRoom &&
                context.scope.roomGeneration == coordinate.roomGeneration
        ) { "The pending room update does not match the saved Bothy scope" }
        var current = cadenceLeases.all(record.id, who.devicePubkey).singleOrNull {
            it.plan.nodeId == coordinate.nodeId && it.plan.leaseId == coordinate.leaseId &&
                it.plan.generation == coordinate.generation && it.plan.trafficRoom == coordinate.trafficRoom &&
                it.plan.roomGeneration == coordinate.roomGeneration
        } ?: throw RoomRecoveryException("The pending room update has lost its Bothy lease journal")
        if (current.ownership == CadenceOwnership.CLIENT_EXCLUDED) {
            current = try {
                cadenceClient.retryStage(who.participant, context.scope, who, current, epochSeconds(), cadenceLeases).get().lease
            } catch (_: Exception) {
                cadenceClient.leaseStatus(
                    who.participant, context.scope, who, current,
                    cadenceRekeyId(cause, current, nextRoomGeneration), epochSeconds(), cadenceLeases,
                ).get().lease
            }
        }
        if (current.ownership == CadenceOwnership.ENDED || current.receipt?.state in setOf("cover", "ended")) return current
        require(current.ownership == CadenceOwnership.BOX_OWNED) { "Bothy's old room ownership is unresolved" }
        val result = cadenceClient.rekey(
            who.participant, context.scope, who, current,
            cadenceRekeyId(cause, current, nextRoomGeneration), nextRoomGeneration,
            epochSeconds(), cadenceLeases,
        ).get()
        require(result.lease.receipt?.code == "rekeyed" && result.lease.receipt?.state in setOf("cover", "ended")) {
            "Bothy did not prove that old room sends were retired"
        }
        _room.update { state -> state.copy(cadence = state.cadence?.copy(
            state = result.lease.receipt?.state ?: "cover",
            detail = "Bothy retired real sends under the previous room key and is finishing its promised cover.",
            failedCount = result.lease.receipt?.failedItemIds?.size ?: 0,
        )) }
        return result.lease
    }

    private fun commitRoomEpoch(
        record: SavedRoom,
        who: RoomIdentity,
        secondary: Boolean,
        event: NostrEvent,
        notice: RekeyNotice,
    ): EpochGateResult {
        val durable = roomEpochs.get(record.id) ?: throw RoomRecoveryException("The room epoch journal is missing")
        if (durable.phase == EpochPhase.ACTIVE && durable.currentEpoch == notice.epoch && notice.secret != null) {
            require(durable.currentSecret.contentEquals(notice.secret)) { "The committed room epoch has a different secret" }
            return EpochGateResult.COMMITTED
        }
        require(
            durable.currentEpoch + 1 == notice.epoch || notice.catchUp && notice.epoch > durable.currentEpoch
        ) { "The room update skipped an unproved epoch" }
        val current = deriveEpoch(RoomEpoch(durable.currentEpoch, durable.currentSecret))
        val lease = epochCadence(record, who, current)
        val coordinate = cadenceCoordinate(lease)
        if (notice.closed || notice.secret == null && notice.removed.any { it.equals(who.participant, ignoreCase = true) }) {
            // Written down before the room is marked closed, so a device that
            // stops here still tidies the room away when the app next starts.
            if (notice.closed && notice.destruct) runCatching { savedRooms.update(record.id) { it.withDestruct() } }
            retireCadenceForEpoch(record, who, secondary, event.id, notice.epoch.toLong() + 1, coordinate)
            roomEpochs.terminal(record.id, durable.currentEpoch, notice, event.id, epochSeconds())
            return EpochGateResult.COMMITTED
        }
        require(notice.secret != null) { "The room authority must restore this device" }
        if (notice.catchUp) {
            roomEpochs.beginCatchUp(record.id, durable.currentEpoch, notice, event.id, coordinate, epochSeconds())
        } else {
            roomEpochs.beginTransition(record.id, durable.currentEpoch, notice, event.id, coordinate, epochSeconds())
        }
        try {
            retireCadenceForEpoch(record, who, secondary, event.id, notice.epoch.toLong() + 1, coordinate)
        } catch (_: Exception) {
            return EpochGateResult.PENDING
        }
        roomEpochs.activate(record.id, notice.epoch, epochSeconds())
        return EpochGateResult.COMMITTED
    }

    private fun resumePendingRoomEpoch(
        record: SavedRoom,
        who: RoomIdentity,
        secondary: Boolean,
        durable: StoredRoomEpoch,
    ): StoredRoomEpoch {
        val pending = requireNotNull(durable.pending)
        retireCadenceForEpoch(record, who, secondary, pending.cause, pending.epoch.toLong() + 1, pending.cadence)
        return roomEpochs.activate(record.id, pending.epoch, epochSeconds())
    }

    private fun cadenceId(): String = Entropy.bytes(16).toHex()

    private fun cadenceQueueId(eventId: String): String = Digests.sha256(
        "kithmoot/cadence/queue/v1\u0000$eventId".toByteArray(Charsets.UTF_8),
    ).toHex().take(32)

    /** Resolve exact phone-retained messages after a lost queue reply or process restart. */
    private fun recoverCadenceQueue(
        context: CadenceContext,
        who: RoomIdentity,
        lease: StoredCadenceLease,
    ): StoredCadenceLease {
        val quiet = quietTransport ?: return lease
        var current = lease
        for (event in quiet.queuedEvents()) {
            val receipt = current.receipt
            if (event.id in (receipt?.sentItemIds ?: emptyList()) || event.id in (receipt?.failedItemIds ?: emptyList())) {
                quiet.confirmQueued(event.id)
                continue
            }
            val epoch = DeadDrop.epochIndexAt(epochSeconds())
            if (current.ownership != CadenceOwnership.BOX_OWNED || epoch !in current.plan.startEpoch until current.plan.endEpoch) continue
            current = cadenceClient.queue(
                who.participant, context.scope, who, current, cadenceQueueId(event.id), event,
                epochSeconds(), cadenceLeases,
            ).get().lease
            check(quiet.confirmQueued(event.id)) { "The queued quiet message was not retained locally." }
        }
        return current
    }

    /** Real sends stop before the Link route and its circle authority are retired. */
    private suspend fun stopCadenceBeforeDisconnect(record: SavedRoom, signer: ParticipantSigner) = cadenceGate.withLock {
        val who = record.identity(epochSeconds(), signer)
        if (cadenceLeases.all(record.id, who.devicePubkey).none { it.ownership != CadenceOwnership.ENDED }) return@withLock
        val access = cadenceAccess(record, who, record.secondary)
        val context = access.context ?: throw RoomRecoveryException(access.reason ?: "Cadence authority is unavailable.")
        stopCadenceLeases(context, who, record.id)
    }

    fun removeChatAttachment(hash: String) {
        _room.update { it.copy(chatAttachments = it.chatAttachments.filterNot { file -> file.sha256 == hash }) }
        viewModelScope.launch(Dispatchers.IO) { dev.forgesworn.kithmoot.storage.MediaUploadLedger(getApplication()).due(hash = hash) }
    }

    // -------------------------------------------------------------------------
    // Group storage (S5b): a room that keeps its files on its group's own
    // computers. Its keeper signs the list into the room's invitation and a
    // `storage` op; this device holds the newest (`SavedRoom.roomStorageRecord`)
    // and a listed room's files go there and nowhere else. A grant the keeper
    // signs for this device's key arrives as a `storage-grant` op; every
    // request to a node carries a token signed with the room's device key.
    // -------------------------------------------------------------------------

    /** The storage list this device holds for the open room, or null when it names none. */
    private fun currentRoomStorage(): dev.forgesworn.kithmoot.protocol.RoomStorageRecord? =
        savedRoom?.takeIf { it.id == _room.value.roomId && !it.anonymous }?.roomStorageRecord

    private fun roomIsShelteredForFiles(roomId: String): Boolean =
        savedRoom?.takeIf { it.id == roomId }?.relays.orEmpty().any(LinkRelayAddress::looksLikeLink) ||
            linkConsents.all().any { it.roomId == roomId }

    private fun selectedBothyForFiles(roomId: String, participant: String): LinkConsent? =
        linkConsents.all().singleOrNull {
            it.roomId == roomId && it.accountPubkey == participant && it.state == LinkConsentState.ACTIVE
        }

    private data class BothyFileRoom(
        val consent: LinkConsent,
        val signer: ParticipantSigner,
        val until: Long,
        val current: () -> Boolean,
    ) {
        val scope get() = PrivateBothyFileVault.Scope(consent)
    }

    private fun bothyFileRoom(live: RoomSession, roomId: String, cleanup: Boolean = false): BothyFileRoom? {
        val state = _room.value
        if (state.roomId != roomId || state.anonymous || !state.route.internet) return null
        val participant = live.identity.participant
        val account = accountSession?.takeIf { it.account.pubkey == participant } ?: return null
        val signer = accountSigner?.takeIf { it.pubkey == participant } ?: return null
        val consent = selectedBothyForFiles(roomId, participant) ?: return null
        val epoch = live.epochState.value as? dev.forgesworn.kithmoot.session.RoomEpochState.Active
        val until = state.endsAt ?: Long.MAX_VALUE
        fun current(): Boolean {
            val actual = _room.value
            return session === live && accountSession === account && accountSigner === signer &&
                actual.roomId == roomId && !actual.anonymous && actual.route.internet &&
                (cleanup || (epoch != null && live.epochState.value == epoch && actual.endsAt == state.endsAt &&
                    actual.movedOn == null && epochSeconds() < until)) &&
                selectedBothyForFiles(roomId, participant) == consent &&
                linkEngine.privateInboxRouteCurrent(consent.canonicalUrl, consent.routeId)
        }
        return BothyFileRoom(consent, signer, until, ::current).takeIf { it.current() }
    }

    internal data class BothyFileSettings(val allowed: Boolean?, val uploads: List<PrivateBothyFileVault.Upload>)

    internal suspend fun bothyFileSettings(roomId: String): BothyFileSettings? = withContext(Dispatchers.IO) {
        val live = session ?: return@withContext null
        val room = bothyFileRoom(live, roomId, cleanup = true) ?: return@withContext null
        val uploads = bothyFiles.uploads(room.scope)
        val allowed = if (currentRoomStorage() == null && bothyFileRoom(live, roomId) != null)
            bothyFiles.permission(room.scope, epochSeconds()) != null else null
        if (room.current() && (allowed != null || uploads.isNotEmpty())) BothyFileSettings(allowed, uploads) else null
    }

    internal suspend fun setBothyFilePermission(roomId: String, allow: Boolean): Unit = withContext(Dispatchers.IO) {
        val live = checkNotNull(session)
        val room = checkNotNull(bothyFileRoom(live, roomId)) { "Connect this room to its Bothy first." }
        check(appVisible && currentRoomStorage() == null && room.current()) { "Where this room keeps files changed." }
        if (allow) bothyFiles.allow(room.scope, room.until) else bothyFiles.revoke(room.scope.account, roomId)
        if (!room.current()) {
            bothyFiles.revoke(room.scope.account, roomId)
            error("The room or its Bothy connection changed.")
        }
    }

    internal suspend fun removeBothyUpload(roomId: String, upload: PrivateBothyFileVault.Upload): String =
        withContext(Dispatchers.IO) {
            val room = checkNotNull(session?.let { bothyFileRoom(it, roomId, cleanup = true) }) {
                "Open this room with the account and Bothy that stored the file."
            }
            withBothyFileTransfer {
                val task = currentCoroutineContext()
                deleteBothyAttachment(upload, room.consent, room.signer, bothyFiles, linkEngine, ::epochSeconds) {
                    task.isActive && appVisible && room.current()
                }
            }
        }

    private suspend fun <T> withBothyFileTransfer(transfer: suspend () -> T): T {
        check(bothyFileTransfer.tryLock()) { "Another private file transfer is running. Try again when it finishes." }
        try {
            return transfer()
        } finally {
            bothyFileTransfer.unlock()
        }
    }

    private val bothyUploadLimit: Long
        get() = minOf(MAX_BOTHY_FILE_BYTES, Runtime.getRuntime().maxMemory() / 6)

    private fun bothyUploadRoom(live: RoomSession, roomId: String): BothyFileRoom {
        val room = checkNotNull(bothyFileRoom(live, roomId)) { "Connect this room to its Bothy first." }
        check(bothyFiles.permission(room.scope, epochSeconds()) != null) {
            "Allow encrypted files on this room's Bothy under Room info → Privacy and connection."
        }
        return room
    }

    private suspend fun uploadPrivateRoomFile(room: BothyFileRoom, hash: String, body: ByteArray): String {
        val task = currentCoroutineContext()
        check(body.size <= bothyUploadLimit) {
            "This device can upload encrypted files to Bothy up to ${dev.forgesworn.kithmoot.session.formatLimit(bothyUploadLimit)}."
        }
        val permission = checkNotNull(bothyFiles.permission(room.scope, epochSeconds())) { "Private file permission changed." }
        return uploadBothyAttachment(hash, body, room.consent, room.signer, permission, bothyFiles, linkEngine, ::epochSeconds) {
            task.isActive && appVisible && room.current() && currentRoomStorage() == null
        }
    }

    private suspend fun uploadPrivateRoomFile(room: BothyFileRoom, file: SealedFile): ChatAttachment = withBothyFileTransfer {
        check(file.file.length() <= bothyUploadLimit) {
            "This device can upload encrypted files to Bothy up to ${dev.forgesworn.kithmoot.session.formatLimit(bothyUploadLimit)}."
        }
        val bytes = file.file.readBytes()
        try {
            file.attachmentAt(uploadPrivateRoomFile(room, file.hash, bytes))
        } finally {
            bytes.fill(0)
        }
    }

    /** Load this device's grants for the room off the main thread, then follow its storage. */
    private fun startGroupFiles(record: SavedRoom, who: dev.forgesworn.kithmoot.session.RoomIdentity, work: RoomWork, scope: CoroutineScope) {
        val authority = record.authority ?: return
        val app = getApplication<Application>()
        val device = record.devicePubkey
        // Grants name the key this device signs its messages and tokens with; a room whose saved key differs uses no group storage.
        if (dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(who.deviceSecretKey) != device) return
        val deviceKey = who.deviceSecretKey.copyOf()
        val generation = synchronized(earlyStorageGrants) { groupGeneration }
        _room.update { if (it.roomId == record.id) it.copy(
            roomFilesLine = dev.forgesworn.kithmoot.session.roomFilesLine(record.roomStorageRecord),
            roomStorageNodes = record.roomStorageRecord?.nodes,
        ) else it }
        scope.launch(Dispatchers.IO) {
            val vault = dev.forgesworn.kithmoot.storage.StorageGrantVault(app, record.id, device)
            val files = try {
                dev.forgesworn.kithmoot.session.GroupRoomFiles(record.id, deviceKey,
                    object : dev.forgesworn.kithmoot.session.GroupRoomFiles.GrantStore {
                        override fun load() = vault.load(authority, record.id, device)
                        // A room forgotten meanwhile keeps nothing.
                        override fun save(receiver: dev.forgesworn.kithmoot.protocol.GrantReceiver) =
                            runCatching { savedRooms.get(record.id) != null }.getOrDefault(false) && vault.save(receiver)
                    }, scope,
                    nodes = { savedRoom?.takeIf { it.id == record.id }?.roomStorageRecord?.nodes ?: emptyList() },
                    askKeeper = { work.askForStorageGrants() },
                    say = { words -> viewModelScope.launch { if (groupFiles?.roomId == record.id) note(words) } })
            } finally { deviceKey.fill(0) }
            val early = synchronized(earlyStorageGrants) {
                if (groupGeneration != generation || !isActive) { files.close(keep = false); return@launch }
                groupFiles = files
                earlyStorageGrants.filter { it.first == record.id }.map { it.second }.also { earlyStorageGrants.clear() }
            }
            early.forEach { files.offerGrant(it) }
            if (record.roomStorageRecord?.nodes?.isNotEmpty() == true) files.checkGrantsSoon()
            launch { files.wake.collect { retryHeldGroupFiles(files) } }
            launch { while (isActive) { delay(60_000); if (synchronized(heldGroupFiles) { heldGroupFiles.isNotEmpty() }) files.poke() } }
        }
    }

    /** Open [roomId]'s board for this session: the pinned page, kept in step by this device, its copy sealed here. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun startRoomBoard(roomId: String, live: RoomSession, who: RoomIdentity, transport: RoomTransport,
        policy: dev.forgesworn.kithmoot.protocol.RoomPolicy?, ends: Long?, privateChat: Boolean) {
        stopRoomBoard()
        val vault = dev.forgesworn.kithmoot.storage.RoomBoardVault.reopen(getApplication(), roomId, who.participant)
        // Its own, so the page can finish writing its copy after the room's own work has stopped.
        val boardScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        fun isCurrentBoard(): Boolean = session === live && _roomBoard.value?.roomId == roomId
        val canAssign = !privateChat && who is PrimaryIdentity && !chatOnly && roomWork != null
        val canOfferFiles = !privateChat && live.nodeRoom?.let { it.existing == null } != true
        fun canUseFiles(): Boolean = canOfferFiles && isCurrentBoard() && _room.value.route.internet &&
            !_room.value.anonymous && !dev.forgesworn.kithmoot.protocol.conferenceEnded(_room.value.endsAt, epochSeconds())
        val app = getApplication<dev.forgesworn.kithmoot.KithMootApplication>()
        val boardFiles = if (canOfferFiles) dev.forgesworn.kithmoot.board.RoomBoardFiles(
            boardScope, { app.roomBoardOutgoingCache },
            upload = { file, name, type, said -> uploadRoomBoardFile(live, roomId, file, name, type, ::canUseFiles, said) },
            open = { file -> if (canUseFiles()) openRoomBoardFile(live, roomId, file) },
        ) else null
        val board = dev.forgesworn.kithmoot.board.RoomBoard(screen?.get() ?: getApplication(), boardScope, roomId, who.participant) { send ->
            // The credential as it stands, with a quiet renewal nudged: the board sends when nobody pressed anything,
            // so it never brings a signer app up. One that has run out waits for the room's own renewal.
            dev.forgesworn.kithmoot.board.RoomBoardBridge(roomId, who.participant, who.deviceSecretKey,
                { live.checkCredential(dev.forgesworn.kithmoot.session.CredentialMoment.TICK); live.identity.credential },
                transport, vault, boardScope, send, live.epochKeys(), policy = policy, ends = ends,
                offers = dev.forgesworn.kithmoot.board.RoomBoardBridge.Offers(invite = !privateChat, assign = canAssign, files = canOfferFiles, save = true),
                hooks = dev.forgesworn.kithmoot.board.RoomBoardBridge.Hooks(
                    discuss = { card -> if (isCurrentBoard()) _boardDiscuss.value = card.title },
                    invite = { if (isCurrentBoard()) _boardInvite.tryEmit(Unit) },
                    assign = { card -> if (isCurrentBoard() && canAssign) _boardAssignment.tryEmit(card) },
                    files = boardFiles,
                    save = { name, bytes -> if (isCurrentBoard()) boardSaves.keep(name, bytes) else dev.forgesworn.kithmoot.board.RoomBoardSaves.DROPPED }))
        }
        roomBoardScope = boardScope
        _roomBoard.value = board
        boardScope.launch {
            live.participants.collect { people ->
                board.members(people.map { p -> p.participant to (p.devices.firstNotNullOfOrNull { it.name } ?: dev.forgesworn.kithmoot.ui.room.shortId(p.participant)) })
            }
        }
        board.open()
    }

    private var roomBoardScope: CoroutineScope? = null

    /** Let the board's page finish with its copy, then take it away. */
    private fun stopRoomBoard() {
        val board = _roomBoard.value ?: return
        val boardScope = roomBoardScope
        _roomBoard.value = null
        visibleBoardWindow = null
        roomBoardScope = null
        _boardDiscuss.value = null
        dismissBoardFiles()
        boardSaves.drop()
        CoroutineScope(Dispatchers.IO).launch { try { board.close() } finally { boardScope?.cancel() } }
    }

    internal fun dismissBoardFiles() {
        _boardFileConsent.value?.decision?.complete(false)
        _boardFile.value = null
    }

    internal fun closeBoardFile() { _boardFile.value = null }

    internal fun answerBoardFileConsent(consent: dev.forgesworn.kithmoot.board.RoomBoardFileConsent, agreed: Boolean) {
        if (_boardFileConsent.value !== consent || consent.decision.isCompleted) return
        if (agreed) {
            val destination = dev.forgesworn.kithmoot.session.resolveFileDestination(filePreferences)
            if (destination is dev.forgesworn.kithmoot.session.FileDestination.Default && destination.origin == consent.origin) {
                val accepted = runCatching { dev.forgesworn.kithmoot.session.acceptDefaultFileServer(filePreferences, consent.origin) }.isSuccess
                if (!accepted) { consent.decision.complete(false); return }
                refreshFiles(retired = false)
            }
        }
        consent.decision.complete(agreed)
    }

    private suspend fun uploadRoomBoardFile(
        live: RoomSession, roomId: String, source: java.io.File, name: String, type: String?,
        canUse: () -> Boolean, said: (String) -> Unit,
    ): JsonObject = kotlinx.coroutines.coroutineScope {
        fun refuse(words: String): Nothing = throw dev.forgesworn.kithmoot.board.RoomBoardFileRefusal(words)
        fun checkRoom() {
            ensureActive()
            if (!canUse()) refuse("File sharing needs an active room and an Internet connection.")
        }
        fun location(): dev.forgesworn.kithmoot.session.RoomFiles {
            return dev.forgesworn.kithmoot.session.resolveRoomFiles(currentRoomStorage()) {
                dev.forgesworn.kithmoot.session.resolveFileDestination(filePreferences)
            }
        }
        checkRoom()
        fun usesBothy() = currentRoomStorage() == null && roomIsShelteredForFiles(roomId)
        val privateRoom = if (usesBothy()) try {
            bothyUploadRoom(live, roomId)
        } catch (error: IllegalStateException) {
            refuse(error.message ?: "Open the room with its paired Bothy before attaching a file.")
        } else null
        val ask = if (privateRoom != null) null else
            (location() as? dev.forgesworn.kithmoot.session.RoomFiles.Device)
                ?.destination as? dev.forgesworn.kithmoot.session.FileDestination.Default
        if (ask != null) {
            val consent = dev.forgesworn.kithmoot.board.RoomBoardFileConsent(ask.origin)
            said("Waiting for you to choose where files go…")
            _boardFileConsent.value = consent
            val accepted = try { consent.decision.await() } finally { _boardFileConsent.compareAndSet(consent, null) }
            if (!accepted) refuse("Choose where files go before attaching a file.")
        }
        checkRoom()
        val destination = location()
        if (destination == dev.forgesworn.kithmoot.session.RoomFiles.Withdrawn) refuse(dev.forgesworn.kithmoot.session.GROUP_NO_STORAGE)
        val group = destination is dev.forgesworn.kithmoot.session.RoomFiles.Group
        val origin = if (group || privateRoom != null) null else {
            val selected = (destination as? dev.forgesworn.kithmoot.session.RoomFiles.Device)
                ?.destination as? dev.forgesworn.kithmoot.session.FileDestination.Server
                ?: refuse("Choose a file server in Settings, under Privacy, to attach files.")
            chosenMediaStorage(selected.origin)
        }
        val limit = if (privateRoom != null) bothyUploadLimit else origin?.let { dev.forgesworn.kithmoot.session.publicFileServer(it)?.maxBytes }
            ?: dev.forgesworn.kithmoot.session.MAX_CLEAN_ATTACHMENT_BYTES
        if (source.length() > limit) refuse("This file is larger than the selected server accepts.")
        val app = getApplication<Application>()
        val ledger = dev.forgesworn.kithmoot.storage.MediaUploadLedger(app)
        val sealedPath = java.io.File.createTempFile("sealed-", ".wbenc", source.parentFile).also { check(it.delete()) }
        var sealed: SealedFile? = null
        var attached = false
        try {
            said("Preparing encrypted file…")
            val file = dev.forgesworn.kithmoot.session.sealCleanedFile(source, sealedPath, checkNotNull(source.parentFile),
                name, type, LocalAttachmentCleaner(app), limit)
            sealed = file
            if (file.file.length() > limit && origin != null) refuse("The encrypted file is larger than the selected server accepts.")
            checkRoom()
            if ((privateRoom != null) != usesBothy() || (privateRoom == null && destination != location())) {
                refuse("Where this room keeps files changed. Add the file again.")
            }
            said("Uploading encrypted file…")
            val server = when {
                privateRoom != null -> {
                    try {
                        uploadPrivateRoomFile(privateRoom, file)
                    } catch (error: IllegalStateException) {
                        refuse(error.message ?: "Bothy could not store the file.")
                    }
                    bothyFileOrigin(privateRoom.consent)
                }
                origin != null -> {
                    runInterruptible {
                        uploadSealedChatFile(live, roomId, origin, ledger, file.hash, "Add the file again.") { auth ->
                            uploadFileMedia(file, origin, auth, fileTransferHttp)
                        }
                    }
                    dev.forgesworn.kithmoot.board.boardFileOrigin(origin)
                }
                else -> {
                    val files = groupFiles?.takeIf { it.roomId == roomId }
                        ?: refuse("The room’s storage is still opening. Try again.")
                    when (val result = files.storage.upload(file.file, file.hash)) {
                        is dev.forgesworn.kithmoot.session.GroupUploadResult.Held -> refuse(result.reason.words)
                        is dev.forgesworn.kithmoot.session.GroupUploadResult.Stored -> {
                            recordGroupUpload(live, roomId, result.url, file.hash)
                            dev.forgesworn.kithmoot.protocol.listedBaseOf(currentRoomStorage()?.nodes.orEmpty(), result.url, file.hash)
                                ?.let { dev.forgesworn.kithmoot.board.boardFileOrigin(it) }
                        }
                    }
                }
            } ?: refuse("This file server returned an address a board card cannot use.")
            checkRoom()
            val result = buildJsonObject {
                put("hash", file.hash); put("key", file.key); put("name", file.name)
                put("type", file.type); put("size", checkNotNull(file.contentSize)); put("encryptedSize", file.file.length())
                put("servers", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(server))))
            }
            attached = true
            result
        } catch (cleaning: dev.forgesworn.kithmoot.session.AttachmentCleaningFailed) {
            refuse(checkNotNull(cleaning.message))
        } finally {
            sealed?.let {
                if (!attached) runCatching { ledger.due(hash = it.hash) }
                ledger.finish(it.hash)
            }
            sealedPath.delete()
        }
    }

    private fun openRoomBoardFile(live: RoomSession, roomId: String, file: JsonObject) {
        val (attachment, base) = dev.forgesworn.kithmoot.board.boardChatFile(file, currentRoomStorage()?.nodes)
            ?: return note("This file is stored on a server this room cannot use.")
        val selected = groupFiles
        val source = when {
            privateBothyLocation(attachment.url, attachment.sha256) != null -> GroupFileSource { share, target, limit ->
                runBlocking { fetchPrivateRoomFile(live, roomId, share, target, limit) }
                true
            }
            base != null -> GroupFileSource { share, target, limit ->
                val files = selected?.takeIf { session === live && groupFiles === it && it.roomId == roomId &&
                    base in currentRoomStorage()?.nodes.orEmpty() }
                    ?: throw dev.forgesworn.kithmoot.session.GroupStorageException(dev.forgesworn.kithmoot.session.GroupStorageReason.ABSENT)
                runBlocking { files.storage.getToFile(share.sha256, prefer = base, maxBytes = limit, destination = target) }
                true
            }
            else -> null
        }
        _boardFile.value = dev.forgesworn.kithmoot.board.RoomBoardAttachment(attachment, source)
    }

    private fun stopGroupFiles() {
        val files = synchronized(earlyStorageGrants) { earlyStorageGrants.clear(); groupGeneration++; groupFiles.also { groupFiles = null } }
        synchronized(heldGroupFiles) { heldGroupFiles.values.forEach { it.file.delete() }; heldGroupFiles.clear() }
        _room.update { it.copy(waitingFiles = emptyList(), roomFilesLine = null, roomStorageNodes = null) }
        files?.let { f -> CoroutineScope(Dispatchers.IO).launch { f.close(keep = true) } }
    }

    /** A `storage-grant` op from the room's control channel. */
    private fun offerStorageGrant(roomId: String, event: kotlinx.serialization.json.JsonElement) {
        val files = synchronized(earlyStorageGrants) {
            groupFiles?.takeIf { it.roomId == roomId } ?: run {
                if (earlyStorageGrants.size < 512) earlyStorageGrants += roomId to event
                null
            }
        } ?: return
        files.offerGrant(event)
    }

    /** A signed `storage` op changed the list this device holds: keep it with the room and follow it. */
    private fun onRoomStorageReceived(roomId: String, record: dev.forgesworn.kithmoot.protocol.RoomStorageRecord) {
        viewModelScope.launch {
            persistLiveRoom(roomId) { it.withRoomStorage(record) }
            if (savedRoom?.id != roomId) return@launch
            val storage = savedRoom?.roomStorageRecord
            _room.update { if (it.roomId == roomId) it.copy(
                roomFilesLine = dev.forgesworn.kithmoot.session.roomFilesLine(storage),
                roomStorageNodes = storage?.nodes,
            ) else it }
            groupFiles?.takeIf { it.roomId == roomId }?.nodesChanged()
        }
    }

    /** What a waiting chip says for a held upload. */
    private fun waitingFor(reason: dev.forgesworn.kithmoot.session.GroupStorageReason): String = reason.words

    /** Written down as soon as a node has the file: a single-use delete for that exact URL, so a file never sent can be tidied away. */
    private fun recordGroupUpload(live: RoomSession, roomId: String, url: String, hash: String) {
        val server = dev.forgesworn.kithmoot.protocol.storageNodeServer(url.substringBeforeLast('/')) ?: return
        val token = dev.forgesworn.kithmoot.protocol.buildGroupToken("delete", hash, server, epochSeconds(), live.identity.deviceSecretKey, target = url)
        runCatching { dev.forgesworn.kithmoot.storage.MediaUploadLedger(getApplication()).recordGroup(roomId, url, hash, token) }
    }

    /** The share a message carries: the name and type hint as the reference's `normaliseAttachment` writes them, which cleans the name and drops a type's parameters. */
    private fun SealedMedia.attachmentAt(url: String) =
        ChatAttachment(url, hash, key, dev.forgesworn.kithmoot.session.sanitiseAttachmentName(name),
            dev.forgesworn.kithmoot.session.attachmentTypeHint(type), envelope.size.toLong())

    private fun SealedFile.attachmentAt(url: String) =
        ChatAttachment(url, hash, key, dev.forgesworn.kithmoot.session.sanitiseAttachmentName(name),
            dev.forgesworn.kithmoot.session.attachmentTypeHint(type), file.length())

    private var chatFileJob: Job? = null

    /** Stop upload: ends the sealing or upload of the file being added, and sends nothing. */
    fun cancelChatFileUpload() { chatFileJob?.cancel() }

    /** What the document picker says about a picked file. [size] is null when the provider does not say, or says 0. */
    private class PickedFile(val name: String?, val size: Long?, val type: String?)

    private fun pickedFile(input: ChatFileInput): PickedFile {
        val uri = when (input) {
            is ChatFileInput.VoiceNote -> return PickedFile("Voice note.m4a", input.bytes.size.toLong(), "audio/mp4")
            is ChatFileInput.Document -> input.uri
        }
        val resolver = getApplication<Application>().contentResolver
        var name: String? = null
        var declared: Long? = null
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                name = if (cursor.isNull(0)) null else cursor.getString(0)
                declared = if (cursor.isNull(1)) null else cursor.getLong(1)
            }
        }
        return PickedFile(name, declared?.takeIf { it > 0 }, pickedFileType(resolver.getType(uri), name))
    }

    /** A provider that cannot say, or says only octet-stream, is asked of the extension instead. */
    private fun pickedFileType(reported: String?, name: String?): String? {
        val type = reported?.lowercase()
        if (type != null && type != "application/octet-stream") return type
        val extension = name?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotEmpty() }
        return extension?.let { android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) } ?: type
    }

    /**
     * The picked file, cleaned locally before its FSWNENC2 envelope is created in [work].
     * [limit] is the most it may be: a file of unknown size stops being copied once it passes it.
     */
    private suspend fun sealPicked(input: ChatFileInput, picked: PickedFile, work: java.io.File,
        limit: Long = dev.forgesworn.kithmoot.session.MAX_ATTACHMENT_SOURCE_BYTES): SealedFile {
        val resolver = getApplication<Application>().contentResolver
        return sealPrivatePickedFile({
            when (input) {
                is ChatFileInput.Document -> checkNotNull(resolver.openInputStream(input.uri)) { "The file could not be read." }
                is ChatFileInput.VoiceNote -> input.bytes.inputStream()
            }
        },
            picked.size, work, picked.name ?: "file", picked.type, LocalAttachmentCleaner(getApplication<Application>()), limit)
    }

    /** Held group files live here, apart from the scratch directory a device-server upload clears on each pick. */
    private fun heldFilesDirectory(): java.io.File = java.io.File(getApplication<Application>().cacheDir, "outgoing-group-files")
        .apply { mkdirs(); listFiles()?.filter { stray -> synchronized(heldGroupFiles) { heldGroupFiles.values.none { it.file == stray } } }?.forEach { it.delete() } }

    /**
     * A file picked in a room that keeps its files on its group's own
     * computers: any file, not only a picture. It is sealed here, streamed from
     * the phone into a private file, and put on the first node that takes it,
     * signed with the room's device key. Nothing is announced and no other
     * server is ever asked. When no node takes it yet, its sealed envelope waits
     * in private cache as a chip and goes once one does; a wrong clock, a
     * lock-out or an open node say so instead, since nothing will change by itself.
     */
    private fun uploadGroupFile(input: ChatFileInput) {
        val live = session ?: return
        val roomId = _room.value.roomId
        val scope = sessionScope ?: return
        val record = currentRoomStorage() ?: return
        if (dev.forgesworn.kithmoot.session.reachableGroupNodes(record.nodes).isEmpty()) {
            return _room.update { it.copy(chatSendError = dev.forgesworn.kithmoot.session.GROUP_STORAGE_OUT_OF_REACH) }
        }
        val files = groupFiles?.takeIf { it.roomId == roomId } ?: return note("The room is still opening. Try again in a moment.")
        _room.update { it.copy(mediaBusy = true, fileUploadRunning = true, chatSendError = null) }
        chatFileJob = scope.launch(Dispatchers.IO) {
            var sealed: SealedFile? = null
            var held = false
            try {
                val picked = pickedFile(input)
                val work = heldFilesDirectory()
                val file = sealPicked(input, picked, work)
                sealed = file
                ensureActive()
                val result = files.storage.upload(file.file, file.hash)
                // Written down at once: a file left on a node by a room that changed mid-upload is still this device's to tidy away.
                if (result is dev.forgesworn.kithmoot.session.GroupUploadResult.Stored) recordGroupUpload(live, roomId, result.url, file.hash)
                if (session !== live) {
                    if (result is dev.forgesworn.kithmoot.session.GroupUploadResult.Stored) runCatching { dev.forgesworn.kithmoot.storage.MediaUploadLedger(getApplication()).due(hash = file.hash) }
                    error("The room changed while ${file.name} was uploading, so it wasn’t sent. Add it again to send it here.")
                }
                when (result) {
                    is dev.forgesworn.kithmoot.session.GroupUploadResult.Stored -> {
                        _room.update { if (session === live) it.copy(chatAttachments = it.chatAttachments + file.attachmentAt(result.url)) else it }
                    }
                    is dev.forgesworn.kithmoot.session.GroupUploadResult.Held -> if (result.reason.final) {
                        _room.update { it.copy(chatSendError = result.reason.words) }
                    } else {
                        held = true
                        synchronized(heldGroupFiles) { heldGroupFiles[file.hash] = file }
                        _room.update { if (session === live) it.copy(waitingFiles = it.waitingFiles.filterNot { w -> w.sha256 == file.hash } +
                            dev.forgesworn.kithmoot.session.WaitingFile(file.hash, file.name, waitingFor(result.reason))) else it }
                    }
                }
            } catch (cancelled: CancellationException) {
                if (session === live) _room.update { it.copy(chatSendError = UPLOAD_STOPPED) }
                throw cancelled
            } catch (error: Exception) {
                // Stop upload interrupts the work, which surfaces as an I/O or state error, not a cancellation.
                val words = if (!isActive) UPLOAD_STOPPED else error.message ?: "The file could not be uploaded."
                if (session === live) _room.update { it.copy(chatSendError = words) }
            } finally {
                if (!held) sealed?.file?.delete()
                if (session === live) _room.update { it.copy(mediaBusy = false, fileUploadRunning = false) }
            }
        }
    }

    /** The files waiting for the group's storage try again: a grant arrived, the nodes changed, or a minute passed. */
    private suspend fun retryHeldGroupFiles(files: dev.forgesworn.kithmoot.session.GroupRoomFiles) {
        val live = session ?: return
        val roomId = files.roomId
        for ((hash, sealed) in synchronized(heldGroupFiles) { heldGroupFiles.toMap() }) {
            if (groupFiles !== files || session !== live) return
            val waiting = _room.value.waitingFiles.firstOrNull { it.sha256 == hash } ?: continue
            if (waiting.final) continue
            // The keeper withdrew every node meanwhile: the file stays here, unsent, and says why.
            if (currentRoomStorage()?.nodes.isNullOrEmpty()) {
                _room.update { it.copy(waitingFiles = it.waitingFiles.map { w -> if (w.sha256 == hash) w.copy(words = dev.forgesworn.kithmoot.session.GROUP_NO_STORAGE, final = true) else w }) }
                continue
            }
            val result = try { files.storage.upload(sealed.file, hash) }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { continue }
            if (groupFiles !== files || session !== live) return
            when (result) {
                is dev.forgesworn.kithmoot.session.GroupUploadResult.Stored -> {
                    if (synchronized(heldGroupFiles) { heldGroupFiles.remove(hash) } == null) continue
                    recordGroupUpload(live, roomId, result.url, sealed.hash)
                    val attachment = sealed.attachmentAt(result.url)
                    sealed.file.delete()
                    _room.update { it.copy(waitingFiles = it.waitingFiles.filterNot { w -> w.sha256 == hash }, chatAttachments = it.chatAttachments + attachment) }
                }
                is dev.forgesworn.kithmoot.session.GroupUploadResult.Held -> _room.update {
                    it.copy(waitingFiles = it.waitingFiles.map { w -> if (w.sha256 == hash) w.copy(words = waitingFor(result.reason), final = result.reason.final) else w })
                }
            }
        }
    }

    /** A paste over the chat limit in a listed room: sealed and put on the group's storage, or nothing is sent and the text stays. */
    private suspend fun uploadLongTextToGroup(live: RoomSession, roomId: String, fullText: String): ChatAttachment {
        val files = groupFiles?.takeIf { it.roomId == roomId } ?: error("The room is still opening. Try again in a moment.")
        val record = currentRoomStorage() ?: error(dev.forgesworn.kithmoot.session.GROUP_NO_STORAGE)
        check(dev.forgesworn.kithmoot.session.reachableGroupNodes(record.nodes).isNotEmpty()) { dev.forgesworn.kithmoot.session.GROUP_STORAGE_OUT_OF_REACH }
        val document = sealLongChatDocument(fullText, java.time.Instant.now())
        try {
            return when (val result = files.storage.upload(document.envelope, document.hash)) {
                is dev.forgesworn.kithmoot.session.GroupUploadResult.Stored -> {
                    check(session === live) { "The room changed. Send the message again." }
                    recordGroupUpload(live, roomId, result.url, document.hash)
                    document.attachmentAt(result.url)
                }
                is dev.forgesworn.kithmoot.session.GroupUploadResult.Held -> error(result.reason.words)
            }
        } finally { document.envelope.fill(0) }
    }

    /**
     * The bytes of an attachment on one of the room's own nodes, read with a
     * signed token; null for any other attachment, which is fetched the way it
     * always was. A node never answers an unauthenticated read.
     */
    suspend fun fetchGroupAttachment(attachment: ChatAttachment): ByteArray? {
        val nodes = currentRoomStorage()?.nodes ?: return null
        val base = dev.forgesworn.kithmoot.protocol.listedBaseOf(nodes, attachment.url, attachment.sha256) ?: return null
        val files = groupFiles?.takeIf { it.roomId == _room.value.roomId }
            ?: throw dev.forgesworn.kithmoot.session.GroupStorageException(dev.forgesworn.kithmoot.session.GroupStorageReason.ABSENT)
        return files.storage.get(attachment.sha256, prefer = base, maxBytes = dev.forgesworn.kithmoot.session.MAX_IMAGE_ENVELOPE_BYTES.toLong())
    }

    /**
     * A received file read from one of the room's own nodes into a file,
     * streamed with a signed token; false for a share that is not on the room's
     * storage, which is fetched the way it always was. Blocking: the caller is
     * already off the main thread and can be interrupted.
     */
    fun roomFileSource(expectedRoom: String) = GroupFileSource { attachment, destination, limit ->
        val live = session
        check(live != null && _room.value.roomId == expectedRoom) { "The room changed. Open the file again." }
        runBlocking {
            if (privateBothyLocation(attachment.url, attachment.sha256) != null) {
                fetchPrivateRoomFile(live, expectedRoom, attachment, destination, limit)
                true
            } else fetchGroupAttachmentToFile(attachment, destination, limit)
        }
    }

    private suspend fun fetchPrivateRoomFile(live: RoomSession, roomId: String, attachment: ChatAttachment,
        destination: java.io.File, limit: Long) {
        val room = checkNotNull(bothyFileRoom(live, roomId)) { "Connect this room to the Bothy that holds the file." }
        val permission = checkNotNull(bothyFiles.permission(room.scope, epochSeconds())) {
            "Allow encrypted files on this room's Bothy under Room info → Privacy and connection."
        }
        val task = currentCoroutineContext()
        withBothyFileTransfer {
            fetchBothyAttachment(attachment, room.consent, destination, limit, linkEngine) {
                task.isActive && appVisible && room.current() && bothyFiles.permission(room.scope, epochSeconds()) == permission
            }
        }
    }

    private suspend fun fetchGroupAttachmentToFile(attachment: ChatAttachment, destination: java.io.File, limit: Long): Boolean {
        val nodes = currentRoomStorage()?.nodes ?: return false
        val base = dev.forgesworn.kithmoot.protocol.listedBaseOf(nodes, attachment.url, attachment.sha256) ?: return false
        val files = groupFiles?.takeIf { it.roomId == _room.value.roomId }
            ?: throw dev.forgesworn.kithmoot.session.GroupStorageException(dev.forgesworn.kithmoot.session.GroupStorageReason.ABSENT)
        files.storage.getToFile(attachment.sha256, prefer = base, maxBytes = limit, destination = destination)
        return true
    }

    /** A file waiting for the group's storage, removed before any node took it: nothing was uploaded, and its sealed bytes go. */
    fun removeWaitingFile(hash: String) {
        synchronized(heldGroupFiles) { heldGroupFiles.remove(hash) }?.file?.delete()
        _room.update { it.copy(waitingFiles = it.waitingFiles.filterNot { file -> file.sha256 == hash }, chatSendError = null) }
    }

    fun addChatArtwork(reference: ChatArtwork) {
        if (session?.nodeRoom?.let { it.existing==null }==true) return note("Files are off in this node room.")
        if (resolveCatalogueArtwork(reference) == null) return
        _room.update { if (it.chatArtwork.size >= 4) it else it.copy(chatArtwork = it.chatArtwork + reference.copy()) }
    }

    fun removeChatArtwork(index: Int) {
        _room.update { it.copy(chatArtwork = it.chatArtwork.filterIndexed { position, _ -> position != index }) }
    }

    /**
     * Uploads one sealed file, for any file and for a long paste's document
     * alike. [send] puts the envelope on [origin] with the signed
     * authorisation it is given. The permission to delete it is written to
     * [ledger] before the upload, so a file the room never uses, or outlives,
     * is still tidied away. The caller owns the envelope: it clears it and marks
     * the file for deletion when this throws. [again] finishes the sentence
     * saying what to do after a room change.
     */
    private fun CoroutineScope.uploadSealedChatFile(
        live: RoomSession, roomId: String, origin: String,
        ledger: dev.forgesworn.kithmoot.storage.MediaUploadLedger, hash: String, again: String,
        send: (dev.forgesworn.kithmoot.protocol.NostrEvent) -> ChatAttachment,
    ): ChatAttachment {
        ensureActive()
        check(session === live) { "The room changed. $again" }
        // The last word: a room that names its own storage never sends a file to this device's server.
        check(currentRoomStorage() == null) { "This room keeps its files on the group’s own storage. $again" }
        check(!roomIsShelteredForFiles(roomId)) { "This room now keeps files on Bothy. $again" }
        val at = epochSeconds(); val ends = _room.value.endsAt
        check(ends == null || ends > at) { "This room has ended." }
        val key = live.identity.deviceSecretKey
        val auth = mediaAuthorisation("upload", hash, origin, key, at, minOf(at + 300, ends ?: Long.MAX_VALUE))
        val deletion = mediaAuthorisation("delete", hash, origin, key, at, (ends ?: (at + 31_536_000)) + 2_592_000)
        ledger.begin(hash)
        ledger.record(roomId, origin, hash, deletion)
        check(session === live && currentRoomStorage() == null && !roomIsShelteredForFiles(roomId)) {
            "Where this room keeps files changed. $again"
        }
        val attachment = send(auth)
        ensureActive()
        check(session === live && !dev.forgesworn.kithmoot.protocol.conferenceEnded(_room.value.endsAt, epochSeconds())) { "The room changed or ended while uploading. The file will be deleted." }
        return attachment
    }

    /** A paste over the chat limit, sealed and uploaded as an encrypted text document the message then carries. */
    private fun CoroutineScope.uploadLongTextDocument(live: RoomSession, roomId: String, origin: String, fullText: String): ChatAttachment {
        val ledger = dev.forgesworn.kithmoot.storage.MediaUploadLedger(getApplication())
        var sealed: SealedMedia? = null
        try {
            val document = sealLongChatDocument(fullText, java.time.Instant.now())
            sealed = document
            return uploadSealedChatFile(live, roomId, origin, ledger, document.hash, "Send the message again.") { auth -> uploadMedia(document, origin, auth) }
        } catch (failure: Throwable) {
            sealed?.let { ledger.due(hash = it.hash) }; throw failure
        } finally {
            sealed?.let { it.envelope.fill(0); ledger.finish(it.hash) }
        }
    }

    private suspend fun uploadLongTextToBothy(live: RoomSession, roomId: String, fullText: String): ChatAttachment =
        withBothyFileTransfer {
            val room = bothyUploadRoom(live, roomId)
            val document = sealLongChatDocument(fullText, java.time.Instant.now())
            try {
                document.attachmentAt(uploadPrivateRoomFile(room, document.hash, document.envelope))
            } finally {
                document.envelope.fill(0)
            }
        }

    /**
     * A photo or any other file picked under the paperclip, up to 256 MiB. No
     * external file traffic for an anonymous room. A chosen server takes it at
     * once; with nothing chosen yet it waits behind the one-time notice; with
     * uploads off it waits with the line saying so. A room that names its own
     * storage keeps it there. Never sent anywhere the person did not act on.
     */
    fun pickChatFile(uri: android.net.Uri) = pickChatAttachment(ChatFileInput.Document(uri))

    internal fun attachVoiceNote(roomId: String, audio: ByteArray) {
        val state = _room.value
        if (session == null || _stage.value != Stage.ROOM || callRoomId != null || roomId != state.roomId ||
            state.voiceNoteBlocked() || callRingBanner.value != null ||
            microphoneGate.voiceMask.value != dev.forgesworn.kithmoot.media.VoiceMaskPreset.OFF ||
            audio.size !in 1..VOICE_NOTE_MAX_BYTES) return
        pickChatAttachment(ChatFileInput.VoiceNote(audio))
    }

    private fun pickChatAttachment(input: ChatFileInput) {
        if (session?.nodeRoom?.let { it.existing==null }==true) return note("Files are off in this node room.")
        if (!_room.value.route.internet) return note("Choose an Internet connection to share files.")
        if (_room.value.anonymous) return note("File sharing is unavailable in an anonymous room.")
        if (_room.value.mediaBusy || _room.value.chatAttachments.size + _room.value.waitingFiles.size >= 4) return
        // The room's own storage comes first: a listed room never uses this device's server, and a withdrawn one keeps files off.
        val roomFiles = dev.forgesworn.kithmoot.session.resolveRoomFiles(currentRoomStorage()) {
            dev.forgesworn.kithmoot.session.resolveFileDestination(filePreferences)
        }
        when (roomFiles) {
            is dev.forgesworn.kithmoot.session.RoomFiles.Group -> return uploadGroupFile(input)
            dev.forgesworn.kithmoot.session.RoomFiles.Withdrawn ->
                return _room.update { it.copy(chatSendError = dev.forgesworn.kithmoot.session.GROUP_NO_STORAGE, fileNotice = null, filesOff = null) }
            is dev.forgesworn.kithmoot.session.RoomFiles.Device -> Unit
        }
        if (roomIsShelteredForFiles(_room.value.roomId)) return uploadBothyChatFile(input)
        when (val destination = roomFiles.destination) {
            is dev.forgesworn.kithmoot.session.FileDestination.Server -> uploadChatFile(input, destination.origin)
            is dev.forgesworn.kithmoot.session.FileDestination.Default ->
                _room.update { it.copy(fileNotice = FileNotice(destination.origin, input), filesOff = null) }
            is dev.forgesworn.kithmoot.session.FileDestination.Off -> _room.update { it.copy(filesOff = destination, fileNotice = null) }
        }
    }

    private fun uploadBothyChatFile(input: ChatFileInput) {
        val live = session ?: return
        val scope = sessionScope ?: return
        val roomId = _room.value.roomId
        _room.update { it.copy(mediaBusy = true, fileUploadRunning = true, chatSendError = null) }
        chatFileJob = scope.launch(Dispatchers.IO) {
            var sealed: SealedFile? = null
            try {
                val room = bothyUploadRoom(live, roomId)
                check(currentRoomStorage() == null) { "Where this room keeps files changed. Choose the file again." }
                val directory = java.io.File(getApplication<Application>().cacheDir, "outgoing-files").apply { mkdirs() }
                val file = sealPicked(input, pickedFile(input), directory, bothyUploadLimit)
                sealed = file
                val share = uploadPrivateRoomFile(room, file)
                _room.update { if (session === live) it.copy(chatAttachments = it.chatAttachments + share) else it }
            } catch (cancelled: CancellationException) {
                if (session === live) _room.update { it.copy(chatSendError = UPLOAD_STOPPED) }
                throw cancelled
            } catch (error: Exception) {
                if (session === live) _room.update { it.copy(chatSendError = error.message ?: "Bothy could not store the file.") }
            } finally {
                sealed?.file?.delete()
                if (session === live) _room.update { it.copy(mediaBusy = false, fileUploadRunning = false) }
            }
        }
    }

    private fun uploadChatFile(input: ChatFileInput, chosen: String) {
        if (session?.nodeRoom?.let { it.existing==null }==true) return note("Files are off in this node room.")
        // A choice made before the room's storage list arrived (a notice left open) does not send the file there.
        when (dev.forgesworn.kithmoot.session.resolveRoomFiles(currentRoomStorage()) { dev.forgesworn.kithmoot.session.FileDestination.Off(chosen = false) }) {
            is dev.forgesworn.kithmoot.session.RoomFiles.Group -> return uploadGroupFile(input)
            dev.forgesworn.kithmoot.session.RoomFiles.Withdrawn -> return _room.update { it.copy(chatSendError = dev.forgesworn.kithmoot.session.GROUP_NO_STORAGE) }
            is dev.forgesworn.kithmoot.session.RoomFiles.Device -> Unit
        }
        val live = session ?: return
        val roomId = _room.value.roomId
        val scope = sessionScope ?: return
        if (_room.value.mediaBusy || _room.value.chatAttachments.size >= 4) return
        val origin = try { chosenMediaStorage(chosen) } catch (error: Exception) { return note(error.message ?: "Choose an HTTPS storage origin.") }
        val host = dev.forgesworn.kithmoot.session.fileHost(origin)
        // A public server's own limit applies as well as the 256 MiB ceiling: the smaller of the two decides.
        val limit = dev.forgesworn.kithmoot.session.publicFileServer(origin)?.maxBytes
        val sealLimit = minOf(limit ?: dev.forgesworn.kithmoot.session.MAX_ATTACHMENT_SOURCE_BYTES, dev.forgesworn.kithmoot.session.MAX_ATTACHMENT_SOURCE_BYTES)
        val own = dev.forgesworn.kithmoot.session.storedFileServer(filePreferences)?.let { it.origin == origin && it.via == dev.forgesworn.kithmoot.session.FileServerVia.TYPED } == true
        _room.update { it.copy(mediaBusy = true, fileUploadRunning = true, chatSendError = null) }
        chatFileJob = scope.launch(Dispatchers.IO) {
            val ledger = dev.forgesworn.kithmoot.storage.MediaUploadLedger(getApplication())
            var sealed: SealedFile? = null
            var pickedName = "file"
            var pickedSize = 0L
            fun tooBig(name: String, size: Long) {
                if (session === live) _room.update { it.copy(chatSendError = "$host takes files up to ${dev.forgesworn.kithmoot.session.formatLimit(checkNotNull(limit))}. $name is ${dev.forgesworn.kithmoot.session.formatFileSize(size)}.") }
            }
            try {
                val picked = pickedFile(input)
                pickedName = picked.name ?: "file"
                // The sealed envelope is never smaller than the file, so a file of known size over the server's limit is
                // refused before it is read; one of unknown size stops being copied once it passes the limit.
                if (limit != null && picked.size != null && picked.size > limit) return@launch tooBig(pickedName, picked.size)
                // Only this action writes here and mediaBusy serialises it, so anything left is from an interrupted earlier attempt.
                val work = java.io.File(getApplication<Application>().cacheDir, "outgoing-files").apply { listFiles()?.forEach { it.delete() } }
                val file = sealPicked(input, picked, work, sealLimit)
                sealed = file
                pickedSize = file.file.length()
                if (limit != null && pickedSize > limit) return@launch tooBig(pickedName, pickedSize)
                val attachment = runInterruptible {
                    uploadSealedChatFile(live, roomId, origin, ledger, file.hash, "Choose the file again.") { auth -> uploadFileMedia(file, origin, auth, fileTransferHttp) }
                }
                _room.update { if (session === live) it.copy(chatAttachments = it.chatAttachments + attachment) else it }
            } catch (cancelled: CancellationException) {
                sealed?.let { ledger.due(hash = it.hash) }
                if (session === live) _room.update { it.copy(chatSendError = UPLOAD_STOPPED) }
                throw cancelled
            } catch (error: Exception) {
                sealed?.let { ledger.due(hash = it.hash) }
                val words = when {
                    // Stop upload interrupts the work, which surfaces as an I/O or state error, not a cancellation.
                    !isActive -> UPLOAD_STOPPED
                    // An unknown-size file passed the server's limit while being copied, so only the limit is known.
                    error is dev.forgesworn.kithmoot.session.PickedFileTooLarge && limit != null && error.limit == limit ->
                        "$host takes files up to ${dev.forgesworn.kithmoot.session.formatLimit(limit)}. $pickedName is bigger than that."
                    else -> dev.forgesworn.kithmoot.session.describeUploadFailure(error, host, pickedName,
                        dev.forgesworn.kithmoot.session.formatFileSize(pickedSize), limit?.let { dev.forgesworn.kithmoot.session.formatLimit(it) }, own)
                        ?: error.message ?: "The file could not be uploaded."
                }
                if (session === live) _room.update { it.copy(chatSendError = words) }
            } finally {
                sealed?.let { ledger.finish(it.hash); it.file.delete() }
                if (session === live) _room.update { it.copy(mediaBusy = false, fileUploadRunning = false) }
            }
        }
    }

    /**
     * How an open room renews this device's credential (session/RoomCredentialRenewal.kt).
     * A key held on this phone mints its own, silently. A room joined as the
     * signed-in account goes through the same path as opening it and as Ring
     * me's renewal (`SavedRoom.identity`, `service/CredentialRenewal.kt`): a
     * fresh credential already kept with the room is taken up without asking,
     * and a new one is kept for the next opening. The signer may show itself
     * only when the session says the person is present and KithMoot is on
     * screen; otherwise only its content provider is asked, which never shows
     * anything. A paired device has none: only its main device can renew it.
     */
    private fun credentialRenewer(roomId: String, who: RoomIdentity, internet: Boolean): dev.forgesworn.kithmoot.session.RoomCredentialRenewer? {
        val primary = who as? PrimaryIdentity ?: return null
        val signer = primary.signer
        if (signer is LocalSigner) return dev.forgesworn.kithmoot.session.RoomCredentialRenewer { _ ->
            val at = epochSeconds()
            primary.enrol(primary.devicePubkey, roomId, at + CREDENTIAL_TTL_SECONDS, at)
        }
        // A cached credential may speak for an account offline, but its signer is never asked then.
        if (!internet || signer is dev.forgesworn.kithmoot.account.OfflineParticipantSigner) {
            return dev.forgesworn.kithmoot.session.RoomCredentialRenewer { _ ->
                throw dev.forgesworn.kithmoot.session.CredentialRenewalException(
                    dev.forgesworn.kithmoot.session.CredentialRenewalReason.CANNOT_RENEW, dev.forgesworn.kithmoot.session.CredentialWords.NEARBY_ONLY)
            }
        }
        return dev.forgesworn.kithmoot.session.RoomCredentialRenewer { visible -> renewAccountCredential(roomId, primary, visible) }
    }

    private suspend fun renewAccountCredential(roomId: String, primary: PrimaryIdentity, visible: Boolean): NostrEvent? {
        val current = accountSigner
        if (current == null || current.pubkey != primary.participant) {
            throw dev.forgesworn.kithmoot.session.CredentialRenewalException(dev.forgesworn.kithmoot.session.CredentialRenewalReason.NOT_CONNECTED)
        }
        val showSigner = visible && appVisible
        val signer = if (showSigner) current else quietSigner(current) ?: return null
        val at = epochSeconds()
        val record = withContext(Dispatchers.IO) { savedRooms.get(roomId) }?.takeIf { it.viaAccount }
        val lifetime = if (record != null) callCredentialLifetime(roomId) else CREDENTIAL_TTL_SECONDS
        val reuseWhileRemaining = when {
            !showSigner -> lifetime / 2
            // The open copy can lag a renewal that was already saved.
            (primary.credential.tagValue("expiration")?.toLongOrNull() ?: 0) <= at -> 0
            else -> lifetime
        }
        val renewed = try {
            record?.identity(at, signer, lifetime, reuseWhileRemaining)
                ?: PrimaryIdentity.createWith(signer, roomId, at + lifetime, at, primary.deviceSecretKey)
        } catch (_: QuietSignerWouldAsk) {
            return null
        } catch (ended: dev.forgesworn.kithmoot.storage.RoomRecoveryException) {
            // Moved on or ended: no signer can renew it, and saying the signer refused would mislead.
            throw dev.forgesworn.kithmoot.session.CredentialRenewalException(
                dev.forgesworn.kithmoot.session.CredentialRenewalReason.CANNOT_RENEW, ended.message ?: "This room has ended or changed its keys.", ended)
        }
        if (accountSigner !== current) {
            throw dev.forgesworn.kithmoot.session.CredentialRenewalException(dev.forgesworn.kithmoot.session.CredentialRenewalReason.NOT_CONNECTED)
        }
        if (record != null) withContext(Dispatchers.IO) {
            try {
                savedRooms.update(roomId) { it.keepingCredential(renewed) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                throw dev.forgesworn.kithmoot.session.CredentialRenewalException(dev.forgesworn.kithmoot.session.CredentialRenewalReason.STORAGE, cause = error)
            }
            // A Ring me room's banner follows its kept credential.
            runCatching { dev.forgesworn.kithmoot.service.CredentialRenewal.refresh(getApplication(), post = false) }
        }
        return renewed.credential
    }

    /** A twin of [signer] that never shows a screen: a signer app's content provider only. Null for a bunker, asked only while the person is here. */
    private fun quietSigner(signer: ParticipantSigner): ParticipantSigner? = when (signer) {
        is LocalSigner -> signer
        is Nip55Signer -> Nip55Signer(signer.pubkey, signer.packageName, getApplication(), QuietSignerBridge)
        else -> null
    }

    private class QuietSignerWouldAsk : SignerException("The signer would have to ask, so this waits until the person is here.")

    private object QuietSignerBridge : Nip55Bridge {
        override suspend fun request(intent: Intent): Intent? = throw QuietSignerWouldAsk()
    }

    fun sendChat(body: String) = sendChat(body, null)

    fun sendChat(body: String, onRetained: () -> Unit) = sendChat(body, null, onRetained, fromComposer = true)

    /** Sends [body] as a reply to [to], the message as received; it quotes [to] in the log. */
    fun sendReply(body: String, to: ChatMessage, onRetained: () -> Unit) =
        sendChat(body, null, onRetained, replyTo = to, fromComposer = true)

    /** Publishes an edit replacing this person's own [target] message with [body]. */
    fun editChat(target: ChatMessage, body: String, onRetained: () -> Unit) =
        sendChat(body, null, onRetained, replaces = target.id,
            explicitAttachments = target.attachments, explicitArtwork = target.artwork)

    /** Publishes a cooperative retraction for this person's own [target] message. */
    fun retractChat(target: ChatMessage) =
        sendChat(dev.forgesworn.kithmoot.session.retractionText(), null, retracts = target.id,
            explicitAttachments = emptyList(), explicitArtwork = emptyList())

    /** Retries only unfinished relays for the active conversation without disturbing working relays. */
    fun retryUnfinishedRelays() {
        session?.retryUnfinishedChatRelays()
    }

    fun sendPoll(poll: ChatPoll, onRetained: () -> Unit) =
        sendChat(dev.forgesworn.kithmoot.session.chatPollFallback(poll), null, onRetained, poll = poll)

    private fun sendChat(body: String, reaction: ChatReaction?, onRetained: () -> Unit = {},
        replyTo: ChatMessage? = null, fromComposer: Boolean = false, poll: ChatPoll? = null,
        replaces: String? = null, retracts: String? = null,
        explicitAttachments: List<ChatAttachment>? = null, explicitArtwork: List<ChatArtwork>? = null) {
        val live = session ?: return
        val scope = sessionScope ?: return
        val isStatement = reaction != null || poll != null || replaces != null || retracts != null
        val attachments = explicitAttachments ?: if (!isStatement) _room.value.chatAttachments else emptyList()
        val artwork = explicitArtwork ?: if (!isStatement) _room.value.chatArtwork else emptyList()
        // A paste over the chat limit goes as an encrypted text document with a
        // short preview, as the web client sends it, never cut and never dropped.
        val asDocument = !isStatement && body.isNotBlank() && chatTextNeedsDocument(body)
        if (live.nodeRoom?.let {it.existing==null}==true && (asDocument || attachments.isNotEmpty() || artwork.isNotEmpty())) {
            _room.update { it.copy(chatSendError = if (asDocument) "Shorten this message. Files are off in this node room." else "Files are off in this node room.") }
            return
        }
        val text = if (body.isBlank()) (listOf(artworkFallback(artwork)).filter(String::isNotBlank) +
            attachments.map { it.name ?: "File" }).joinToString("; ").take(MAX_CHAT_TEXT_LENGTH) else body
        if (_room.value.cadence?.busy == true) {
            note("Finish the quiet schedule change before sending.")
            return
        }
        val durable = !_room.value.anonymous && !_room.value.quiet
        // Claim the composer before launching: repeated taps must not sign the
        // same draft while it is still being retained. Durable messages release
        // it once kept locally, so the next draft need not wait for a relay.
        if (_room.value.chatSending) return
        // A file still waiting for the group's storage is never left behind: the message waits for it.
        if (!isStatement && _room.value.waitingFiles.isNotEmpty()) {
            _room.update { it.copy(chatSendError = dev.forgesworn.kithmoot.session.GROUP_FILE_STILL_WAITING) }
            return
        }
        val roomFiles = if (asDocument) dev.forgesworn.kithmoot.session.resolveRoomFiles(currentRoomStorage()) {
            dev.forgesworn.kithmoot.session.resolveFileDestination(filePreferences)
        } else null
        if (roomFiles == dev.forgesworn.kithmoot.session.RoomFiles.Withdrawn) {
            _room.update { it.copy(chatSendError = dev.forgesworn.kithmoot.session.GROUP_NO_STORAGE) }
            return
        }
        val toGroup = roomFiles is dev.forgesworn.kithmoot.session.RoomFiles.Group
        val toBothy = !toGroup && asDocument && roomIsShelteredForFiles(_room.value.roomId)
        val destination = (roomFiles as? dev.forgesworn.kithmoot.session.RoomFiles.Device)?.destination.takeUnless { toBothy }
        val storage = (destination as? dev.forgesworn.kithmoot.session.FileDestination.Server)?.origin
        if (asDocument) {
            val state = _room.value
            // Every other reason first; then where the document would go, as an image picked now would.
            val refusal = longChatRefusal(body, state.anonymous, state.route.internet, storageChosen = true, state.mediaBusy, attachments.size)
            if (refusal != null) {
                _room.update { it.copy(chatSendError = refusal) }
                return
            }
            when (destination) {
                is dev.forgesworn.kithmoot.session.FileDestination.Default -> {
                    _room.update { it.copy(fileNotice = FileNotice(destination.origin, null), filesOff = null) }
                    return
                }
                is dev.forgesworn.kithmoot.session.FileDestination.Off -> {
                    _room.update { it.copy(filesOff = destination, fileNotice = null) }
                    return
                }
                else -> Unit
            }
        }
        val roomId = _room.value.roomId
        val composer = _room.value.composerDraft.takeIf { fromComposer }
        // The upload is a file upload: it holds the file controls too, so nothing else is staged meanwhile.
        _room.update { it.copy(chatSending = true, chatSendError = null, mediaBusy = it.mediaBusy || asDocument) }
        scope.launch(Dispatchers.IO) {
            var composerReleased = false
            var document: ChatAttachment? = null
            var kept = false
            try {
                if (asDocument) {
                    document = try {
                        when {
                            toGroup -> uploadLongTextToGroup(live, roomId, body)
                            toBothy -> uploadLongTextToBothy(live, roomId, body)
                            else -> uploadLongTextDocument(live, roomId, checkNotNull(storage), body)
                        }
                    }
                        finally { if (session === live) _room.update { it.copy(mediaBusy = false) } }
                }
                val outgoingText = if (asDocument) longChatPreviewBody(body) else text
                val outgoing = attachments + listOfNotNull(document)
                val retainedOnMain: suspend () -> Unit = {
                    kept = true
                    withContext(Dispatchers.Main.immediate) { if (session === live) {
                        if (explicitAttachments == null && explicitArtwork == null) {
                            _room.update {
                                it.copy(chatAttachments = it.chatAttachments.filterNot { file -> file in attachments },
                                    chatArtwork = it.chatArtwork.filterNot { staged -> artwork.any { submitted -> staged === submitted } })
                            }
                        }
                        onRetained()
                        if (durable) {
                            composerReleased = true
                            _room.update { it.copy(chatSending = false) }
                        }
                    } }
                }
                if (durable) composer?.flush()
                val confirmed = if (durable) live.sendChatDurable(outgoingText, reaction, outgoing, artwork,
                    replyTo = replyTo, submittedDraft = body.takeIf { composer != null }, poll = poll,
                    replaces = replaces, retracts = retracts, onRetained = retainedOnMain)
                    else live.sendChatConfirmed(outgoingText, reaction, outgoing, artwork, replyTo = replyTo,
                        poll = poll, replaces = replaces, retracts = retracts).also { if (it) retainedOnMain() }
                // A durable message that did not go is on the chat as pending, saying why.
                if (!confirmed && !durable) _room.update { if (session === live) it.copy(chatSendError = "No relay confirmed this message.") else it }
            } catch (_: TimeoutCancellationException) {
                if (session === live && !durable) _room.update { it.copy(chatSendError = "No relay confirmed this message.", notice = "No relay confirmed this message. Try again.") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (renewal: dev.forgesworn.kithmoot.session.CredentialRenewalException) {
                // Nothing was signed: the draft is still in the box, and Send tries again.
                document?.takeIf { !kept }?.let { runCatching { dev.forgesworn.kithmoot.storage.MediaUploadLedger(getApplication()).due(hash = it.sha256) } }
                if (session === live && renewal.reason != dev.forgesworn.kithmoot.session.CredentialRenewalReason.LEFT) {
                    val words = renewal.message ?: dev.forgesworn.kithmoot.session.CredentialWords.failure(renewal.reason)
                    _room.update { it.copy(chatSendError = words, notice = words) }
                }
            } catch (error: Exception) {
                // A document nothing keeps would stay on the server with no message
                // pointing at it; one a kept message names must stay.
                document?.takeIf { !kept }?.let { runCatching { dev.forgesworn.kithmoot.storage.MediaUploadLedger(getApplication()).due(hash = it.sha256) } }
                if (session === live) {
                    val detail = error.message ?: "The message could not be confirmed."
                    val message = if (asDocument && document == null) "Nothing was sent: the full text could not be uploaded as a document. $detail" else detail
                    _room.update { it.copy(chatSendError = message, notice = "$message Try again.") }
                }
            } finally {
                // A completed older publication must not unlock a newer draft.
                if (!composerReleased && session === live) _room.update { it.copy(chatSending = false) }
                if (durable && session === live) scheduleBackoff(live, fresh = true)
            }
        }
    }

    /**
     * A reply typed on this room's notification, sent as the composer sends:
     * kept on this phone before it is first published, and held to the
     * receiver's few seconds rather than the room's long confirmation wait.
     * Unconfirmed in that time, it stays kept and this room retries it as
     * it would its own. Refused, without sending, while another message is
     * being sent or waits for a retry.
     */
    private suspend fun replyFromNotice(live: RoomSession, text: String): dev.forgesworn.kithmoot.notifications.ReplyOutcome {
        val failed = dev.forgesworn.kithmoot.notifications.ReplyOutcome.FAILED
        val began = withContext(Dispatchers.Main.immediate) {
            val state = _room.value
            if (session !== live || state.chatSending || state.cadence?.busy == true ||
                state.anonymous || state.quiet) false
            else { _room.update { it.copy(chatSending = true, chatSendError = null) }; true }
        }
        if (!began) return failed
        var retained = false
        val kept = dev.forgesworn.kithmoot.notifications.ReplyOutcome.KEPT
        return try {
            val confirmed = withTimeoutOrNull(NOTICE_REPLY_CONFIRM_MS) { live.sendChatDurable(text, null) { retained = true } }
            if (confirmed == true) dev.forgesworn.kithmoot.notifications.ReplyOutcome.SENT
            else if (retained) kept else failed
        } catch (cancelled: CancellationException) {
            if (cancelled is TimeoutCancellationException) { if (retained) kept else failed } else throw cancelled
        } catch (error: Exception) {
            if (session === live) _room.update { it.copy(chatSendError = error.message ?: "The message could not be confirmed.") }
            if (retained) kept else failed
        } finally {
            if (session === live) _room.update { it.copy(chatSending = false) }
            if (!chatOnly) notifications.replied()
        }
    }

    /** [shown] is what the room showed, so a sender's slow clock cannot have it counted again. */
    private fun markBackgroundRead(record: SavedRoom, shown: List<dev.forgesworn.kithmoot.session.ChatMessage> = emptyList()) {
        val pos = try {
            dev.forgesworn.kithmoot.storage.BackgroundInboxVault(getApplication(), record.id, record.participant, record.devicePubkey)
                .inbox.markRead(epochSeconds(), shown)
        } catch (_: Exception) {
            // Unreadable storage only costs a repeated unread count, never a message.
            null
        }
        if (pos != null) noteReadPosition(record, pos)
        // What the background service showed while the room was closed is read now.
        dev.forgesworn.kithmoot.notifications.MessageNotices.cancel(getApplication(), record.id)
    }

    private fun noteReadPosition(record: SavedRoom, position: dev.forgesworn.kithmoot.session.ReadPosition) {
        if (record.anonymous || !networkPolicy.allowsNostr) return
        val sync = readPositionSync ?: return
        val scope = roomBookmarkScope ?: return
        if (record.participant != accountSigner?.pubkey) return
        scope.launch { sync.note(record.id, mapOf("" to position)) }
    }

    private fun backgroundSeen(record: SavedRoom): List<String> = runCatching {
        dev.forgesworn.kithmoot.storage.BackgroundInboxVault(getApplication(), record.id, record.participant, record.devicePubkey)
            .inbox.state().seen
    }.getOrDefault(emptyList())

    private val pendingRetries = PendingChatRetry()
    private var pendingBackoff: Job? = null
    /** One retry at a time; a Retry pressed meanwhile runs when it ends. See [PendingRetryRunner]. */
    private val pendingRetry = PendingRetryRunner(
        begin = { kind ->
            if (kind != RetryKind.AUTO) { pendingRetries.reset(); pendingBackoff?.cancel() }
            _room.update { it.copy(chatSendError = null, pendingRetriesStopped = false) }
        },
        attempt = { kind ->
            val live = session
            if (live != null) try {
                if (kind == RetryKind.AUTO) pendingRetries.attempted(offered = live.relaysReachable())
                live.retryPendingChat(pressed = kind == RetryKind.PRESSED)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (session === live) _room.update { it.copy(chatSendError =
                    error.message ?: "A message remains on this phone. Retry when connected.") }
            } finally {
                if (session === live) scheduleBackoff(live)
            }
        },
        waitingChanged = { waiting -> _room.update { it.copy(pendingRetryWaiting = waiting) } },
    )

    /** Offers what waits, oldest first. [auto] is an automatic attempt, which keeps its place in the
     *  sequence and counts towards its cap; anything else starts the count again. [pressed] is the
     *  person's own Retry, the only call that signs afresh a message past its automatic offers; pressed
     *  while an attempt is running, it is kept and runs when that one ends. */
    fun retryPendingChat(auto: Boolean = false, pressed: Boolean = false) {
        if (session == null) return
        val scope = sessionScope ?: return
        val kind = if (auto) RetryKind.AUTO else if (pressed) RetryKind.PRESSED else RetryKind.OPEN
        pendingRetry.request(scope, kind, Dispatchers.IO)
    }

    /** Retry on a message the relays took and did not keep: the same signed message again. */
    fun retryNotKept(messageId: String) {
        val live = session ?: return
        val scope = sessionScope ?: return
        scope.launch(Dispatchers.IO) {
            try { live.retryNotKept(messageId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Its tick says Not kept again. */ }
        }
    }

    /** Try again on [PendingChatRetry]'s schedule while something that can still go is waiting;
     *  [fresh] when a new message has just been kept, which earns a fresh count. */
    private fun scheduleBackoff(live: RoomSession, fresh: Boolean = false) {
        val scope = sessionScope ?: return
        pendingBackoff?.cancel()
        if (fresh) pendingRetries.reset()
        // One past its automatic offers waits for Retry, so it keeps no schedule going.
        val at = epochSeconds()
        val goes = live.pendingChats.value.any { it.state != dev.forgesworn.kithmoot.session.PendingChatState.MOVED && at < it.autoUntil }
        if (!goes) { pendingRetries.reset(); _room.update { it.copy(pendingRetriesStopped = false) }; return }
        val wait = pendingRetries.nextDelayMs()
        _room.update { if (session === live) it.copy(pendingRetriesStopped = wait == null) else it }
        if (wait == null) return
        pendingBackoff = scope.launch {
            delay(wait)
            if (session === live) retryPendingChat(auto = true)
        }
    }

    /** Edit: the message goes back to the composer as text. [onText] runs on the main thread, or not at all. */
    fun editPendingChat(id: String, onText: (String) -> Unit) {
        val live = session ?: return
        val scope = sessionScope ?: return
        scope.launch(Dispatchers.IO) {
            try {
                val text = live.editPendingChat(id)
                if (text == null) note("That message has already gone out, or is on its way. It can no longer be edited.")
                else withContext(Dispatchers.Main.immediate) { if (session === live) onText(text) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (session === live) _room.update { it.copy(chatSendError = error.message ?: "The pending message could not be edited.") }
            }
        }
    }

    /** Delete: for a message that never left this phone. */
    fun deletePendingChat(id: String) {
        val live = session ?: return
        val scope = sessionScope ?: return
        scope.launch(Dispatchers.IO) {
            try {
                if (live.deletePendingChat(id)) note("Deleted. Nobody will see that message.")
                else note("That message has already gone out, or is on its way. It cannot be deleted.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (session === live) _room.update { it.copy(chatSendError = error.message ?: "The pending message could not be deleted.") }
            }
        }
    }

    /** For a message a relay may already hold: it leaves the list and nothing is unsent. */
    fun removePendingChat(id: String) {
        val live = session ?: return
        val scope = sessionScope ?: return
        scope.launch(Dispatchers.IO) {
            try {
                if (live.removePendingChat(id)) note("Removed from this list. A relay may already have received it, and people may still see it.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (session === live) _room.update { it.copy(chatSendError = error.message ?: "The pending message could not be removed.") }
            }
        }
    }

    /** Create, retain and signer-seal a two-person room before leaving the introduction room. */
    /** Kind 10050 lists for these authors from these relays, as many as arrive
     *  before the relays finish or [DM_RELAY_LOOKUP_MS] is up. Never throws. */
    private suspend fun lookUpDmRelayLists(authors: List<String>, urls: List<String>): List<NostrEvent> {
        networkPolicy.requireNostr()
        val distinct = urls.mapNotNull { runCatching { canonicalRoomRelayUrl(it) }.getOrNull() }.distinct()
        if (distinct.isEmpty()) return emptyList()
        val scope = CoroutineScope(kotlin.coroutines.coroutineContext)
        val pool = RelayPool(distinct, ordinaryRelaySockets(), scope, writeRelays = emptySet())
        pool.start()
        return try {
            pool.queryAvailable(listOf(Filter(kinds = listOf(KIND_DM_RELAYS), authors = authors, limit = authors.size * 4)), DM_RELAY_LOOKUP_MS)
        } catch (e: CancellationException) {
            if (e is kotlinx.coroutines.TimeoutCancellationException) emptyList() else throw e
        } catch (_: Exception) {
            emptyList()
        } finally {
            pool.stop()
        }
    }

    /** The relays a new private conversation with [peer] starts on. The other
     *  person's list is asked for only while public profiles are on: asking a
     *  public relay for it names their key there. */
    private suspend fun relaysForConversationWith(self: String, peer: String, fallback: List<String>): List<String> {
        val askAboutPeer = _room.value.profilesEnabled
        val lists = lookUpDmRelayLists(if (askAboutPeer) listOf(self, peer) else listOf(self),
            fallback + accountRelayChoices().filter { it.read }.map { it.url } + PROFILE_RELAYS)
        return relaysForPrivateConversation(latestDmRelayList(lists, self),
            if (askAboutPeer) latestDmRelayList(lists, peer) else emptyList(), fallback)
    }

    /** Contact-first entry: no introduction room or roster membership is needed. */
    fun messageSignetContact(peer: String) = messageContact(peer, call = null)

    /**
     * Opens, or makes, the private chat with [peer]; with [call] set (true for
     * Video) it then says so through [contactCallReady], once that chat is the
     * open room, so the screen can start the call. A chat that fails to open
     * says nothing, and no call starts.
     */
    fun messageContact(peer: String, call: Boolean?, inviteTo: String? = null) {
        if (!nostrActionAllowed()) return
        AccountWriteHold.process.personActed()
        val actor = accountSigner ?: return
        val directory = signetContacts ?: return
        if (!mayReachContact(directory, peer) || anonymousRoom) return
        if (_stage.value == Stage.ROOM) leave()
        enter(label = "Private conversation", opening = "Opening your private conversation…") {
            openPrivateChatWith(peer, actor, directory)
            // The screen shows the room once entry finishes; the call starts there.
            if (call != null && _stage.value == Stage.ROOM) _contactCallReady.value = ContactCallReady(_room.value.roomId, call, ++contactCallSequence, System.currentTimeMillis())
            // An invitation from People rides in the private chat, as the web's does.
            if (inviteTo != null && _stage.value == Stage.ROOM) _contactInviteReady.value = ContactInviteReady(_room.value.roomId, peer, inviteTo, System.currentTimeMillis())
        }
    }

    /** A private chat opened for People's Invite: the chat, who, and the room to invite them to. */
    data class ContactInviteReady(val chat: String, val peer: String, val room: String, val at: Long)
    private val _contactInviteReady = MutableStateFlow<ContactInviteReady?>(null)
    val contactInviteReady: StateFlow<ContactInviteReady?> = _contactInviteReady.asStateFlow()
    fun contactInviteTaken() { _contactInviteReady.value = null }

    private val _roomInvitePicker = MutableStateFlow<RoomInvitePicker?>(null)
    /** The room-invite picker, while it is open. */
    val roomInvitePicker: StateFlow<RoomInvitePicker?> = _roomInvitePicker.asStateFlow()

    /** Opens the picker for somebody in the room on screen (their member sheet). */
    fun openRoomInvite(peer: String) {
        if (_stage.value != Stage.ROOM || peer !in _room.value.roomInvitePeers) return
        val name = dev.forgesworn.kithmoot.ui.room.ownName(_room.value.tiles.firstOrNull { it.participant == peer }, _room.value.profiles, peer)
        _roomInvitePicker.value = RoomInvitePicker(peer, name, fromPeople = false)
    }

    /** Opens the picker for a contact in People: the invite will ride in your private chat with them. */
    fun openContactRoomInvite(peer: String) {
        if (!nostrActionAllowed()) return
        val directory = signetContacts ?: return
        if (accountSigner == null || anonymousRoom || !mayReachContact(directory, peer)) return
        _roomInvitePicker.value = RoomInvitePicker(peer, dev.forgesworn.kithmoot.ui.start.knownPersonName(_start.value, peer), fromPeople = true)
    }

    fun dismissRoomInvite() { if (_roomInvitePicker.value?.sending != true) _roomInvitePicker.value = null }

    /** Send invite: from a room, at once; from People, once the private chat with them is open. */
    fun sendRoomInvite(roomId: String) {
        val picker = _roomInvitePicker.value ?: return
        if (picker.sending) return
        if (!picker.fromPeople) { inviteToRoom(picker.peer, roomId, inPicker = true); return }
        _roomInvitePicker.value = null
        messageContact(picker.peer, call = null, inviteTo = roomId)
    }

    /**
     * Invites [peer], who is in the room on screen, to the saved room
     * [roomId]: its link sealed to them with the account's signer and sent
     * in this room, where only they can open it. The same envelope and
     * fallback text the web client sends (`sendRoomInvite`), so nothing on
     * the wire is new. [inPicker] reports to the open picker; otherwise the
     * outcome is the room's notice.
     */
    fun inviteToRoom(peer: String, roomId: String, inPicker: Boolean = false) {
        if (!nostrActionAllowed()) return
        val live = session
        val signer = accountSigner
        val self = _room.value.selfParticipant
        fun refuse(message: String) {
            if (inPicker) _roomInvitePicker.update { it?.copy(sending = false, error = message) } else note(message)
        }
        if (_stage.value != Stage.ROOM || live == null) return refuse("Open the room again, then send the invite.")
        if (!_room.value.route.internet || anonymousRoom) return refuse("Choose Internet before inviting somebody to a room.")
        if (signer == null || signer.pubkey != self) return refuse("Sign in with the room's account before inviting somebody.")
        if (peer == self || deviceBlocks?.contains(peer) == true) return refuse("You cannot invite this person from here.")
        val here = _room.value.roomId
        val present = peer in _room.value.roomInvitePeers
        val who = dev.forgesworn.kithmoot.ui.room.ownName(_room.value.tiles.firstOrNull { it.participant == peer }, _room.value.profiles, peer)
        if (inPicker) _roomInvitePicker.update { it?.copy(sending = true, error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val saved = savedRoomSummaries()
                // Somebody here, or the other person in this private chat, who need not have opened it yet:
                // the invite waits in its history for them, as the web's does.
                if (!present && peer != saved.firstOrNull { it.id == here }?.privatePeer) {
                    throw RoomRecoveryException("You cannot invite this person from here.")
                }
                val summary = saved.firstOrNull { it.id == roomId }
                val link = runCatching { savedRooms.get(roomId)?.joinUrl }.getOrNull()
                val payload = link?.let { runCatching { decodeInvitationUrl(it) }.getOrNull() }
                if (summary == null || link == null || payload == null || !invitable(summary, signer.pubkey) || !payload.invitation.persistent ||
                    isDmPolicy(payload.policy) || decodeInvitationPairingLink(link) != null) {
                    throw RoomRecoveryException("That room cannot be shared from this phone.")
                }
                val sealed = sealInvite(link, peer, roomId, signer)
                if (session !== live || accountSigner !== signer || deviceBlocks?.contains(peer) == true) {
                    throw RoomRecoveryException("The room or this person changed while the signer was open. Nothing was sent.")
                }
                if (!live.sendInviteConfirmed(sealed, roomInviteText())) {
                    throw RoomRecoveryException("The relays refused the invitation; nobody was told its link.")
                }
                if (inPicker) _roomInvitePicker.value = null
                note(InvitationWords.invited(who, dev.forgesworn.kithmoot.ui.start.roomLabel(summary.name, summary.id)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refuse(e.message ?: "The invitation could not be sent.")
            }
        }
    }

    /** A private chat opened for People's Voice or Video: the room, and whether the camera should come on. */
    data class ContactCallReady(val roomId: String, val video: Boolean, val sequence: Int, val at: Long)
    private var contactCallSequence = 0
    private val _contactCallReady = MutableStateFlow<ContactCallReady?>(null)
    val contactCallReady: StateFlow<ContactCallReady?> = _contactCallReady.asStateFlow()
    fun contactCallStarted() { _contactCallReady.value = null }

    private suspend fun openPrivateChatWith(peer: String, actor: ParticipantSigner, directory: SignetContactDirectory) {
        networkPolicy.requireNostr()
        val inbox = contactInbox ?: throw RoomRecoveryException("Wait for your private inbox to open.")
        fun permission() = accountSigner === actor && signetContacts === directory && mayReachContact(directory, peer)
        check(permission()) { "The account or contact permission changed." }
        check(roomBookmarks?.state?.value?.ready == true) { "Wait for your account's conversations to finish syncing." }
        val name = directory.state.value.contacts.firstOrNull { it.pubkey == peer }?.name
            ?: _start.value.followProfiles[peer]?.name ?: shortNpub(peer)
        val known = (savedRoomSummaries().filter { it.account == actor.pubkey && it.privatePeer == peer && !it.ended && it.route.internet }
            .mapNotNull { summary -> savedRooms.get(summary.id)?.let { AccountRoom(summary.id, it.joinUrl ?: return@let null, summary.name, summary.openedAt) } } +
            roomBookmarks!!.state.value.rooms.filter { room -> decodeInvitationUrl(room.link)?.policy?.let { dev.forgesworn.kithmoot.session.dmPeer(it, actor.pubkey) } == peer })
            .filterNot { roomBookmarks!!.forgotten(it.roomId) }.minWithOrNull(compareBy<AccountRoom> { it.openedAt }.thenBy { it.roomId })
        val offered = inbox.state.value.invitations.filter { (it.sender == peer || it.recipient == peer) && roomBookmarks?.forgotten(it.room) != true }
            .minWithOrNull(compareBy<ContactInvitation> { it.sentAt }.thenBy { it.room })
        if (offered != null && (known == null || offered.sentAt < known.openedAt || offered.sentAt == known.openedAt && offered.room <= known.roomId)) {
            openContactInvitationNow(offered, actor); return
        }
        if (known != null) { openContactLink(known.roomId, known.link, actor, known.name); return }
        check(inbox.state.value.ready) { "Wait for your private inbox to open." }
        val fallback = parseRelays(_start.value.relays).ifEmpty { DEFAULT_RELAYS }
        val connectionScope = CoroutineScope(currentCoroutineContext())
        // The public profile relays are asked only while public profiles are
        // on, as everywhere else (D9); otherwise only the account's own relays.
        val ownRelays = fallback + accountRelayChoices().filter { it.read }.map { it.url }
        val lookupRelays = (if (_start.value.publicProfiles) ownRelays + PROFILE_RELAYS else ownRelays).distinct()
        val pool = RelayPool(lookupRelays, ordinaryRelaySockets(), connectionScope)
        val lists = try {
            pool.start(); pool.queryAvailable(listOf(Filter(kinds = listOf(10050, 10002), authors = listOf(actor.pubkey, peer), limit = 24)))
        } finally { pool.stop() }
        val ours = contactReceivingRelays(lists, actor.pubkey)
        val theirs = contactReceivingRelays(lists, peer)
        check(permission()) { "The account or contact permission changed." }
        val relays = relaysForPrivateConversation(ours, theirs, fallback)
        val secret = Entropy.bytes(32)
        val derived = deriveRoom(secret)
        val host = createRoomInvitation(persistent = true)
        val policy = dmPolicy(actor.pubkey, peer)
        val roomRelays = invitationRelaysFrom(relays)
        val link = encodeInvitationUrl(selectedWebApp.joinBase, host.invitation, relays, policy)
        var saved = false
        var queued = false
        try {
            publishGroup(host, secret, relays, roomRelays = roomRelays)
            check(permission())
            val at = epochSeconds()
            val who = PrimaryIdentity.createWith(actor, derived.roomId, at + CREDENTIAL_TTL_SECONDS, at)
            check(permission())
            val retained = SavedRoom.create(secret, who, link, relays, "Private with $name", at, host = host,
                authority = host.invitation.canonicalInviter, roomRelays = roomRelays, roomRelaysSigned = roomRelays.isNotEmpty())
            savedRooms.save(retained); saved = true
            dev.forgesworn.kithmoot.ui.start.inviteWithNote({ noteBeforeInvitation(peer) }) {
                check(permission())
                inbox.enqueue(peer, derived.roomId, link, theirs.ifEmpty { fallback }, ours.ifEmpty { fallback }); queued = true
            }
            contactsScope?.launch { inbox.retry() }
            check(permission())
            refreshSavedRooms()
            open(derived, secret, relays, who, false, link, InvitationPayload(host.invitation, relays, policy), host, policy, retained)
        } catch (e: Exception) {
            if (saved && !queued) { savedRooms.forget(derived.roomId); refreshSavedRooms() }
            throw e
        } finally { if (!queued) secret.fill(0) }
    }

    private fun contactReceivingRelays(events: List<NostrEvent>, author: String): List<String> {
        val dm = latestDmRelayList(events, author)
        if (dm.isNotEmpty()) return dm
        return events.filter { it.kind == 10002 && it.pubkey == author && Events.verify(it) && it.createdAt <= epochSeconds() + 60 }
            .sortedWith(compareByDescending<NostrEvent> { it.createdAt }.thenBy { it.id }).firstOrNull()?.tags.orEmpty()
            .filter { it.size in 2..3 && it[0] == "r" && (it.size == 2 || it[2] == "read") }
            .mapNotNull { runCatching { canonicalRoomRelayUrl(it[1]) }.getOrNull() }.distinct().take(12)
    }

    fun openContactInvitation(id: String) {
        if (!nostrActionAllowed()) return
        AccountWriteHold.process.personActed()
        val actor = accountSigner ?: return
        val offered = contactInbox?.state?.value?.invitations?.firstOrNull { it.id == id } ?: return
        if (anonymousRoom) return
        if (_stage.value == Stage.ROOM) leave()
        enter(label = "Private conversation", opening = "Opening your private conversation…") { openContactInvitationNow(offered, actor) }
    }
    private suspend fun openContactInvitationNow(invite: ContactInvitation, actor: ParticipantSigner) {
        check(accountSigner === actor && contactInbox?.state?.value?.invitations?.any { it.id == invite.id } == true)
        val peer = if (invite.sender == actor.pubkey) invite.recipient else invite.sender
        check(signetContacts?.state?.value?.let { it.status != "unavailable" && peer !in it.blocked } == true && deviceBlocks?.contains(peer) != true) { "This contact is unavailable." }
        check(roomBookmarks?.state?.value?.ready == true && roomBookmarks?.forgotten(invite.room) != true) { "Wait for room sync, or choose a current invitation." }
        openContactLink(invite.room, invite.link, actor, signetContacts?.state?.value?.contacts?.find { it.pubkey == peer }?.name?.let { "Private with $it" }, requireNode = invite.node)
    }
    private suspend fun openContactLink(expectedRoom: String, link: String, actor: ParticipantSigner, label: String?, requireNode: Boolean = false) {
        fun selected() = check(accountSigner === actor && roomBookmarks?.forgotten(expectedRoom) != true) { "The account or conversation changed." }
        selected()
        val node = NodeRooms.parseLink(link, epochSeconds())
        if (node != null || requireNode) {
            val pinned = node?.takeIf { it.room == expectedRoom } ?: throw RoomRecoveryException("This private chat invitation is unavailable.")
            val policy = pinned.existing?.policy?.let(RoomPolicy::fromJson)
            val peer = dev.forgesworn.kithmoot.session.dmPeer(policy, actor.pubkey)
                ?: throw RoomRecoveryException("This invitation addresses a different account.")
            check(signetContacts?.let { !blockedFor(it, peer) } == true)
            val saved = savedRooms.get(expectedRoom)
            if (saved != null) {
                check(saved.viaAccount && saved.participant == actor.pubkey && saved.nodeRoom?.event?.id == pinned.event.id)
                openSaved(saved)
            } else {
                cancelNodeJoin()
                offerNodeRoom(dev.forgesworn.kithmoot.node.NodeJoinView(pinned, selectedWebApp.joinBase + "#" + link.substringAfter('#'),
                    contactAccount = actor.pubkey, contactPeer = peer))
            }
            return
        }
        val payload = decodeInvitationUrl(link) ?: throw RoomRecoveryException("This private invitation is invalid.")
        val peer = dev.forgesworn.kithmoot.session.dmPeer(payload.policy, actor.pubkey) ?: throw RoomRecoveryException("This invitation addresses a different account.")
        fun permitted() { selected(); check(signetContacts?.state?.value?.let { it.status != "unavailable" && peer !in it.blocked } == true && deviceBlocks?.contains(peer) != true) { "This contact is unavailable." } }
        savedRooms.get(expectedRoom)?.let { saved ->
            check(saved.viaAccount && saved.participant == actor.pubkey &&
                dev.forgesworn.kithmoot.node.samePolicyEvidence(saved.policy?.toJson(), dmPolicy(actor.pubkey, peer).toJson()))
            permitted(); openSaved(saved); return
        }
        val relays = payload.relays.ifEmpty { parseRelays(_start.value.relays).ifEmpty { DEFAULT_RELAYS } }
        check(!anonymousFor(relays)) { "Private contact invitations need Internet relays." }
        var further = emptyList<String>()
        val admission = syncedGroupFor(payload.invitation)?.takeIf { it.room.roomId == expectedRoom }?.admission
            ?: requestAdmission(payload, relays) { further = it } ?: throw RoomRecoveryException("This invitation could not be restored. Try again when its relays are available.")
        val secret = admission.secret
        try {
            val derived = deriveRoom(secret)
            check(derived.roomId == expectedRoom) { "This invitation admitted a different room." }; permitted()
            val at = epochSeconds()
            val who = PrimaryIdentity.createWith(actor, derived.roomId, at + CREDENTIAL_TTL_SECONDS, at)
            permitted()
            open(derived, secret, relays + further, who, false, selectedWebApp.joinBase + "#" + link.substringAfter('#'), payload,
                admission.delegate, payload.policy, localName = label.orEmpty(), ends = admission.endsAt, expectedEpoch = admission.epoch,
                destruct = admission.destruct, startsAt = null)
        } catch (e: Exception) { secret.fill(0); throw e }
    }

    fun startPrivateConversation(peer: String) {
        val live = session
        val signer = accountSigner
        val source = savedRoom
        val self = _room.value.selfParticipant
        val currentPeers = _room.value.privateConversationPeers
        if (_stage.value != Stage.ROOM || live == null || source == null) return
        if (!source.route.internet) return note("Choose Internet before starting another private conversation.")
        if (anonymousRoom) return note("Private conversations are unavailable in an anonymous room.")
        if (signer == null || signer.pubkey != self) {
            note("Sign in with the room's account before starting a private conversation.")
            return
        }
        if (peer !in currentPeers) {
            note("That person is no longer present in this room.")
            return
        }
        if (!entering.tryAcquire()) {
            note("Finish the current room action first.")
            return
        }
        _room.update { it.copy(privateConversationBusy = true) }
        viewModelScope.launch(Dispatchers.IO) {
            var retained: SavedRoom? = null
            try {
                val policy = dmPolicy(self, peer)
                val secret = Entropy.bytes(32)
                val derived = deriveRoom(secret)
                val host = createRoomInvitation(persistent = true)
                // The two people's own DM relay lists, or this room's relays
                // when neither has one; the invitation and the link both name
                // exactly these. See docs/messages.md, "Where it lives".
                val relays = relaysForConversationWith(self, peer, relayUrls.toList())
                val invitation = InvitationPayload(host.invitation, relays, policy)
                val link = encodeInvitationUrl(selectedWebApp.joinBase, host.invitation, relays, policy)

                val roomRelays = invitationRelaysFrom(relays)
                publishGroup(host, secret, relays, roomRelays = roomRelays)
                val at = epochSeconds()
                val who = PrimaryIdentity.createWith(signer, derived.roomId, at + CREDENTIAL_TTL_SECONDS, at)
                val sealed = sealInvite(link, peer, derived.roomId, signer)
                if (session !== live || accountSigner !== signer || peer !in _room.value.privateConversationPeers) {
                    throw RoomRecoveryException("The introduction room changed while the signer was open. Try again.")
                }

                val peerName = _room.value.profiles[peer]?.name
                    ?: _room.value.tiles.firstOrNull { it.participant == peer }?.cardName
                    ?: shortNpub(peer)
                retained = SavedRoom.create(
                    secret = secret,
                    identity = who,
                    joinUrl = link,
                    relays = relays,
                    name = "Private with $peerName",
                    now = epochSeconds(),
                    host = host,
                    authority = host.invitation.canonicalInviter,
                    roomRelays = roomRelays,
                    roomRelaysSigned = roomRelays.isNotEmpty(),
                )
                savedRooms.save(retained)
                _start.update { it.copy(savedRooms = savedRoomSummaries()) }
                if (!live.sendInviteConfirmed(sealed)) {
                    throw RoomRecoveryException("The relays refused the private invitation; nobody was told its link.")
                }
                if (session !== live || accountSigner !== signer) {
                    throw RoomRecoveryException("The private invitation was sent, but this room changed before KithMoot could open it. Open the saved private room from Home.")
                }
                open(
                    derived = derived,
                    secret = secret,
                    relays = relays,
                    who = who,
                    secondary = false,
                    joinUrl = link,
                    invitation = invitation,
                    invitationHost = host,
                    policy = policy,
                    restoring = retained,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: RoomStorageException) {
                storageFailed()
                note("The private conversation could not be saved.")
            } catch (e: Exception) {
                val fallback = if (retained != null) " The private room remains saved on Home." else ""
                note((e.message ?: "The private conversation could not be started.") + fallback)
            } finally {
                entering.release()
                _room.update { it.copy(privateConversationBusy = false) }
            }
        }
    }

    /**
     * Deliberately open a verified invitation through the account signer that
     * it addresses: a private conversation, or an invitation to an ordinary
     * persistent room (what the web client sends from a roster row).
     */
    fun openPrivateConversation(message: ChatMessage) {
        if (!_room.value.route.internet) return note("Choose Internet before opening a new invitation.")
        val live = session ?: return
        val signer = accountSigner
        val invite = message.invite ?: return
        val self = _room.value.selfParticipant
        val peer = invitePeer(invite, self, message.participant)
        if (signer == null || signer.pubkey != self || peer == null || message !in _room.value.chat) {
            note("This invitation is not addressed to the signed-in room account.")
            return
        }
        if (!entering.tryAcquire()) {
            note("Finish the current room action first.")
            return
        }
        _room.update { it.copy(privateConversationBusy = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val link = openInvite(invite, self, message.participant, signer)
                    ?: throw RoomRecoveryException("The signer could not open this invitation.")
                val opened = classifyOpenedInvite(link, invite, self, message.participant)
                    ?: throw RoomRecoveryException(refusedInvitationReason(link))
                val payload = opened.payload
                val privateConversation = opened is OpenedInvitation.PrivateConversation
                if (session !== live || accountSigner !== signer) {
                    throw RoomRecoveryException("The introduction room changed while the signer was open. Try again.")
                }

                // A room already held is found by its own link, never by the
                // sender's claimed identifier, for an ordinary room. A private
                // conversation keeps its exact identity check.
                val existing = if (privateConversation) savedRooms.get(invite.room) else savedRooms.findInvitation(link)
                if (existing != null) {
                    if (privateConversation && (existing.participant != self ||
                        !dev.forgesworn.kithmoot.node.samePolicyEvidence(existing.policy?.toJson(), payload.policy?.toJson()) ||
                        existing.invitation?.invitation != payload.invitation)) {
                        throw RoomRecoveryException("A different saved room already uses this invitation's identifier.")
                    }
                    openSaved(existing)
                    return@launch
                }

                val relays = payload.relays
                if (relays.isEmpty()) throw RoomRecoveryException("The invitation names no relay.")
                // An onion-only room never takes the account signer, and this
                // invitation was addressed to the account. Refuse rather than
                // join it under the wrong identity.
                if (runCatching { TorOnlyRelayUrls.assertRoomTransport(relays, emptyList()) }.isSuccess) {
                    throw RoomRecoveryException("This invitation is for an anonymous room. Ask for its link and open it from the home screen.")
                }
                val admission = requestAdmission(payload, relays)
                    ?: throw RoomRecoveryException("The invitation could not be loaded from its relays. Try again.")
                val derived = deriveRoom(admission.secret)
                if (derived.roomId != invite.room) {
                    throw RoomRecoveryException("The invitation opened a different room than it claimed.")
                }
                val at = epochSeconds()
                val who = PrimaryIdentity.createWith(signer, derived.roomId, at + CREDENTIAL_TTL_SECONDS, at)
                if (session !== live || accountSigner !== signer) {
                    throw RoomRecoveryException("The introduction room changed while the signer was open. Try again.")
                }
                open(
                    derived = derived,
                    secret = admission.secret,
                    relays = relays,
                    who = who,
                    secondary = false,
                    joinUrl = link,
                    invitation = payload,
                    invitationHost = admission.delegate,
                    policy = payload.policy,
                    localName = if (privateConversation) "Private with ${shortNpub(peer)}"
                        else payload.name?.take(120)?.takeIf { it.isNotBlank() } ?: "Room from ${shortNpub(peer)}",
                    expectedEpoch = admission.epoch,
                    destruct = admission.destruct,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: RoomStorageException) {
                storageFailed()
                note("The room could not be saved.")
            } catch (e: Exception) {
                note(e.message ?: "The invitation could not be opened.")
            } finally {
                entering.release()
                _room.update { it.copy(privateConversationBusy = false) }
            }
        }
    }

    fun react(message: ChatMessage, emoji: String) = act {
        if (session == null) return@act
        runCatching {
            val reaction = dev.forgesworn.kithmoot.session.toggleReaction(_room.value.chat, message, _room.value.selfParticipant, emoji)
            sendChat(dev.forgesworn.kithmoot.session.reactionText(reaction), reaction)
        }.onFailure { note("The reaction could not be sent. Try again.") }
    }

    // --- adding a device -----------------------------------------------------

    /**
     * Mints a link that makes another device this same person.
     *
     * Only the device holding the participant key can do this, because doing it
     * means signing a credential. A device that joined from a pairing link
     * cannot pass the identity on, which is the point of not giving it the key.
     */
    fun mintPairingLink() = viewModelScope.launch(Dispatchers.Default) {
        if (anonymousRoom) return@launch note("Paired devices are unavailable in an anonymous room.")
        val primary = identity as? PrimaryIdentity
            ?: return@launch note("Only the device that opened the room can add another device.")
        val secret = roomSecret ?: return@launch
        val live = session ?: return@launch
        // A signer app can take a while (a hardware signer that is not near
        // took 15 s and then showed nothing): say what the press is waiting for,
        // and take no second press meanwhile.
        if (!pairingInFlight.compareAndSet(false, true)) return@launch
        _room.update { it.copy(pairingWaiting = true) }
        val at = epochSeconds()
        val deviceKey = Entropy.bytes(32)
        val credential = try {
            primary.enrol(
                devicePubkey = Schnorr.publicKeyHex(deviceKey),
                roomId = live.room.roomId,
                expiresAt = at + CREDENTIAL_TTL_SECONDS,
                createdAt = at,
            )
        } catch (e: SignerException) {
            return@launch note(e.message ?: "Your signer did not sign the pairing.")
        } finally {
            pairingInFlight.set(false)
            _room.update { it.copy(pairingWaiting = false) }
        }
        // Eight relays at most, as in every other link: the room's own
        // first, then this device's.
        val linkRelays = RoomRelays.forLink(relayUrls, savedRoom?.sharedRelays.orEmpty())
        _room.update { it.copy(
            pairingLink = roomInvitation?.let { invitation ->
                encodeInvitationPairingLink(
                    base = selectedWebApp.joinBase,
                    invitation = invitation.invitation,
                    relays = linkRelays,
                    policy = invitation.policy,
                    deviceSecretKey = deviceKey,
                    credential = credential,
                )
            } ?: encodePairingLink(
                    base = selectedWebApp.joinBase,
                    secret = secret,
                    relays = linkRelays,
                    deviceSecretKey = deviceKey,
                    credential = credential,
                ),
        ) }
    }

    private val pairingInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    fun dismissPairingLink() {
        _room.update { it.copy(pairingLink = null) }
    }

    /**
     * A link of this phone's own, for a member that can no longer answer for the
     * room's link: one held by a delegation that has run out (12 hours after it
     * was given), or made on another device that has since gone. Without this a
     * room whose link-maker left shut to new devices for good (The moot, 3 Oct).
     *
     * It hands a newcomer nothing a member could not already: whoever this phone
     * lets in gets the room key, as with any link, and only when this person
     * presses Let in. The old link is not retired, since only its maker can sign
     * that; it just stops being this phone's link.
     */
    fun mintOwnInvitation() {
        viewModelScope.launch(Dispatchers.IO) {
            gate.withLock {
                val saved = savedRoom ?: return@withLock
                if (!_room.value.canMintOwnLink) return@withLock
                val secret = roomSecret ?: return@withLock
                val scope = sessionScope ?: return@withLock
                val transport = pool ?: return@withLock
                val authority = saved.authority ?: return@withLock
                val inviterKey = Entropy.bytes(32)
                // This phone's fresh key answers; the link (version 5) names the
                // room's authority, so whoever it lets in pins the key every
                // member pinned and catches up on the room's keys.
                val host = RoomInvitationHost(
                    dev.forgesworn.kithmoot.protocol.RoomInvitation(Entropy.bytes(32), Schnorr.publicKeyHex(inviterKey), persistent = false, authority = authority),
                    inviterKey,
                )
                val linkRelays = RoomRelays.forLink(relayUrls, saved.sharedRelays)
                val url = encodeInvitationUrl(selectedWebApp.joinBase, host.invitation, linkRelays, saved.policy)
                val next = try { saved.withOwnInvitation(host, url).also(savedRooms::save) }
                    catch (_: Exception) { return@withLock note("The new link could not be saved. Nothing has changed.") }
                savedRoom = next
                invitationHostJob?.cancel()
                roomInvitationHost = host
                roomInvitation = InvitationPayload(host.invitation, linkRelays, saved.policy)
                invitationHostJob = serveInvitation(scope, transport, host, secret) { session?.epochKeys()?.epoch }
                Log.i(dev.forgesworn.kithmoot.session.ADMISSION_LOG, "room=${saved.id.take(8)} made a link of this device's own")
                _room.update { it.copy(joinUrl = url, canMintOwnLink = false, canRotateInvitation = true,
                    inviteNote = dev.forgesworn.kithmoot.ui.room.INVITE_NOTE_ASK, linkDoor = dev.forgesworn.kithmoot.ui.settings.RoomDoor.THIS_DEVICE,
                    notice = "This phone has a link of its own for this room. It lets people in while the room is open here.") }
            }
        }
    }

    /** Replace the public admission capability without moving the live room. */
    fun rotateInvitation() {
        viewModelScope.launch(Dispatchers.IO) {
            gate.withLock {
                val oldHost = roomInvitationHost
                if (oldHost == null || oldHost.delegation.isNotEmpty()) return@withLock note("Only the device that opened this room can rotate its link.")
                val saved = savedRoom ?: return@withLock
                val secret = roomSecret ?: return@withLock
                val scope = sessionScope ?: return@withLock
                val transport = pool ?: return@withLock
                val nextHost = RoomInvitationHost(
                    // A member's own link names the room's authority: its new one does too.
                    dev.forgesworn.kithmoot.protocol.RoomInvitation(Entropy.bytes(32), oldHost.invitation.canonicalInviter, oldHost.invitation.persistent, oldHost.invitation.authority),
                    oldHost.inviterSecretKey,
                )
                if (nextHost.invitation.persistent) {
                    try { publishGroup(nextHost, secret, relayUrls, saved.anonymous, saved.ends, saved.roomRelays.takeIf { saved.roomRelaysSigned && !keepsOwnRelays(saved) }, saved.destruct) }
                    catch (e: GroupInvitationException) { return@withLock note(e.message ?: "The new group link could not be saved.") }
                }
                // The link names the room's own relays first, then the rest of
                // this pool, within the eight a link may carry.
                val linkRelays = RoomRelays.forLink(relayUrls, saved.sharedRelays)
                val nextInvitation = InvitationPayload(nextHost.invitation, linkRelays, saved.policy)
                val url = encodeInvitationUrl(selectedWebApp.joinBase, nextHost.invitation, linkRelays, saved.policy)
                val retirement = encodeInvitationRetirement(oldHost.invitation, oldHost.inviterSecretKey, epochSeconds(), ends = saved.ends)
                val next = try {
                    saved.rotated(nextHost, url, retirement).also(savedRooms::save)
                } catch (_: Exception) { return@withLock note("The new invitation could not be saved. The current link is unchanged.") }
                savedRoom = next
                transport.publish(retirement)
                invitationHostJob?.cancel()
                roomInvitationHost = nextHost
                roomInvitation = nextInvitation
                invitationHostJob = serveInvitation(scope, transport, nextHost, secret) { session?.epochKeys()?.epoch }
                _room.update { it.copy(joinUrl = url, notice = "A fresh link is ready. The old link's retirement will be sent when a relay connects. Existing members stay.") }
            }
        }
    }

    fun recoverExposedRoomLink() {
        if (_stage.value != Stage.ROOM || !_room.value.canRecoverExposedLink || !nostrActionAllowed()) return
        val saved = savedRoom?.takeIf { !it.ended(epochSeconds()) && it.invitation == null && !keepsOwnRelays(it) } ?: return
        val oldSession = session ?: return
        val usableRelays = selectedReadRelays(relayUrls) intersect selectedWriteRelays(relayUrls)
        val relays = invitationRelaysFrom(RoomRelays.forLink(relayUrls, saved.sharedRelays).filter { it in usableRelays })
        if (relays.isEmpty()) { note("This room needs a relay that can both read and write before it can be replaced."); return }
        val account = accountSession
        val project = _room.value.projectContext
        _room.update { it.copy(canRecoverExposedLink = false, notice = "Replacing the room key…") }
        viewModelScope.launch {
            try {
                val who = savedIdentity(saved) as? PrimaryIdentity
                    ?: throw RoomRecoveryException("Open this room on your primary device.")
                check(session === oldSession && accountSession === account && who.participant == saved.participant && oldSession.epochKeys().epoch == 0)
                val host = createRoomInvitation(ownerApprovedRoom = saved.id)
                val approval = OwnerApprovedRoomEpoch(RoomEpoch(1, Entropy.bytes(32)), epochSeconds())
                val link = encodeInvitationUrl(selectedWebApp.joinBase, host.invitation, relays, saved.policy, saved.name)
                open(deriveRoom(saved.secret), saved.secret, savedRoomRelays(saved), who, false, link,
                    invitation = InvitationPayload(host.invitation, relays, saved.policy, saved.name),
                    invitationHost = host, policy = saved.policy, localName = saved.name, roomRelays = relays,
                    ownerApprovedEpoch = approval, projectContext = project)
                if (savedRoom?.id == saved.id && savedRoom?.ownerApprovedEpoch != null) {
                    note("Room key replaced. Share the new invitation privately and approve each returning device.")
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (session === oldSession) _room.update { it.copy(canRecoverExposedLink = true) }
                note(roomEntryFailureMessage(error))
            }
        }
    }

    /** A stale render cannot hand out a native invitation after a source commit.
     * Only cheap in-memory guards run here; Home storage reads stay on IO. */
    fun canShareRoomInvitation(expected: NativeHostingState?): Boolean {
        val state = _room.value
        if (!appVisible || !state.canShareInvitation || state.nativeHosting != expected) return false
        if (expected == null) return nativeKeeperEntry == null && nativeKeeperController == null
        val entry = nativeKeeperEntry ?: return false
        val controller = nativeKeeperController ?: return false
        return session != null && entry.binding.pin == expected.binding.pin &&
            state.roomId == expected.binding.room && controller.canShareObservedInvitation(expected)
    }

    internal fun mayScheduleWeeklyMeeting(state: RoomState): Boolean =
        state.canShareInvitation && state.route.internet && state.endsAt == null &&
            !state.anonymous && !state.chatOnly && !state.quiet &&
            (state.nativeHosting != null || state.nodeHosted?.keeper == true || state.canRotateInvitation)

    internal suspend fun scheduleWeeklyMeeting(expected: RoomState, schedule: WeeklyMeeting.Schedule): WeeklyMeeting.Invitation {
        val live = checkNotNull(session)
        val address = selectedWebApp
        val node = nodeLiveRoom
        val native = nativeKeeperEntry
        fun stillSelected(): Boolean {
            val current = _room.value
            return appVisible && session === live && nodeLiveRoom === node && nativeKeeperEntry === native &&
                selectedWebApp === address && expected.joinUrl == current.joinUrl &&
                current.nativeHosting == expected.nativeHosting && mayScheduleWeeklyMeeting(current)
        }
        check(stillSelected()) { "The room invitation has changed. Open it again." }
        val meeting = withContext(Dispatchers.IO) {
            check(stillSelected()) { "The room invitation has changed. Open it again." }
            if (native != null) {
                native.scheduleWeeklyMeeting(checkNotNull(expected.nativeHosting), expected.joinUrl, schedule)
            } else {
                val authority = if (node != null) {
                    check(node.keeper != null && node.permitted())
                    nodeStore.custody(live.identity.participant, node.node.room)?.takeIf {
                        it.node.event.id == node.node.event.id && it.pendingClose == null && it.pendingRekey == null
                    }?.rootKey
                } else roomInvitationHost?.takeIf { it.delegation.isEmpty() }?.inviterSecretKey?.copyOf()
                check(authority != null) { "Only the room host can schedule a meeting." }
                try { WeeklyMeeting.create(expected.joinUrl, schedule, authority, epochSeconds()) }
                finally { authority.fill(0) }
            }
        }
        check(stillSelected()) { "The room invitation has changed. Open it again." }
        return meeting
    }

    /** Uses the native source's complete audience; no legacy host key. */
    fun changeNativeRoomKey(expected: NativeHostingState) = changeNativeMembers(expected, emptyList())

    fun removeNativeRoomMember(expected: NativeHostingState, participant: String) =
        changeNativeMembers(expected, listOf(participant))

    private fun changeNativeMembers(expected: NativeHostingState, removed: List<String>) {
        val gone = removed.toList()
        runNativeCommand(expected, { it.canChangeMembers }) {
            it.rekeyObservedMembers(expected, gone)
            "Room update saved. Hosting state does not confirm delivery to members."
        }
    }

    fun endNativeRoom(expected: NativeHostingState) = runNativeCommand(expected, { it.canChangeMembers }) {
        it.rekeyObservedMembers(expected, closed = true)
        if (it.hosting.value.status == NativeHostingStatus.CLOSED) "Room ended."
        else "Room closure saved. Delivery will retry when the room route is available."
    }

    fun retireNativeInvitation(expected: NativeHostingState) = runNativeCommand(expected,
        { it.canRetireInvitation }) {
        it.retireObservedInvitation(expected)
        "Invitation retired. Existing members can still chat."
    }

    fun replaceNativeInvitation(expected: NativeHostingState) = runNativeCommand(expected,
        { it.canReplaceInvitation }) {
        it.replaceObservedInvitation(expected)
        if (it.hosting.value.canShareInvitation) "Invitation replaced. Existing approved members can still chat."
        else "Invitation replacement is saved and pending. Existing approved members can still chat."
    }

    fun resendNativeRetirement(expected: NativeHostingState, id: String) = runNativeCommand(expected,
        { it.canResendRetirement && id in it.retirementOriginals }) {
        it.retryObservedRetirement(expected, id)
        "Notice resend requested. This does not confirm delivery to members."
    }

    fun recoverNativePendingUpdate(expected: NativeHostingState) = runNativeCommand(expected, { it.canRetry }) {
        val outcome = it.retryObservedPending(expected)
        when (outcome.status) {
            NativeHostingStatus.RECOVERING -> "Room update is still pending. Check the connection and remaining retry limits."
            NativeHostingStatus.READY -> "Saved room update recovered. This does not confirm delivery to members."
            else -> "Room hosting is unavailable. Reopen to inspect the saved update."
        }
    }

    private fun runNativeCommand(expected: NativeHostingState, allowed: (NativeHostingState) -> Boolean,
        action: suspend (NativeKeeperController) -> String) {
        val entry = nativeKeeperEntry
        val controller = nativeKeeperController
        val live = session
        fun attached() = entry != null && controller != null && live != null && appVisible &&
            nativeKeeperEntry === entry && nativeKeeperController === controller && session === live
        // Capture before dispatch so switching rooms cannot select another owner.
        viewModelScope.launch {
            while (true) {
                val state = _room.value
                val current = state.nativeHosting
                if (!attached() || state.roomId != expected.binding.room || current == null ||
                    current.binding != expected.binding || current.revision != expected.revision ||
                    current.epoch != expected.epoch || current.lifecycle != expected.lifecycle ||
                    current.invitationGeneration != expected.invitationGeneration ||
                    current.replacementGeneration != expected.replacementGeneration ||
                    current.pendingOriginals != expected.pendingOriginals ||
                    current.ownerGeneration != expected.ownerGeneration || !allowed(current) || !allowed(expected)) {
                    _room.update { if (attached() && it.roomId == expected.binding.room)
                        it.copy(notice = "Room hosting changed. Open the confirmation again.") else it }
                    return@launch
                }
                if (state.nativeHostingBusy) return@launch
                if (_room.compareAndSet(state, state.copy(nativeHostingBusy = true))) break
            }
            var result: String? = null
            try {
                result = withContext(Dispatchers.IO) { action(requireNotNull(controller)) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { result = "Room update could not complete. Inspect the hosting state before trying again." }
            finally {
                _room.update { if (attached() && it.roomId == expected.binding.room &&
                    it.nativeHosting?.binding == expected.binding)
                    it.copy(nativeHostingBusy = false, notice = result ?: it.notice) else it }
            }
        }
    }

    private suspend fun persistLiveRoom(id: String,
        failure: String = "The room's changed access could not be saved. Check its current invitation before returning.",
        change: (SavedRoom) -> SavedRoom) {
        withContext(Dispatchers.IO) {
            try {
                val saved = savedRooms.update(id, change)
                if (savedRoom?.id == id) savedRoom = saved
            } catch (_: RoomStorageException) {
                note(failure)
            }
        }
    }

    /**
     * A `relays` record from the room's authority has verified and outranks
     * anything this device held. Adds the listed relays to the live
     * connection - no rejoin - and keeps the record with the saved room, so
     * reopening it later uses them too, then tells the person unless they
     * made the room themselves. The record's relays join the room's own,
     * ahead of this device's and never cut; the saved list of this device's
     * own relays is left alone. Mirrors `ingestRoomRelays`/`adoptRoomRelays`
     * in the web client's `app/src/main.ts`. An anonymous room, or one
     * sheltered behind a Bothy, adds only the relays its guard accepts
     * ([roomRelayGuard]) and says how many it left out.
     */
    /**
     * The room's shared name changed: the newest rename that counts, read
     * on the control channel, carried, or made here. It replaces this
     * device's name for the room everywhere - the saved room and the rooms
     * list, the title, chat notifications and the call ringer - and is kept
     * with its order key, so an older link does not put the old name back.
     * Mirrors `adoptSharedRoomName` in the web client's `app/src/main.ts`.
     */
    private fun onRoomLogoReceived(target: SavedRoom, expected: RoomSession,
        shared: dev.forgesworn.kithmoot.protocol.RoomLogoRecord?, epoch: Int) {
        fun current(): Boolean = session === expected && roomWork?.roomLogoEpoch() == epoch &&
            savedRoom?.let { it.id == target.id && it.participant == target.participant && it.devicePubkey == target.devicePubkey } == true
        if (!current()) return
        val room = savedRoom ?: return
        roomLogos.rememberForDisplay(room, shared, epoch, epochSeconds()) { accepted ->
            _room.update { if (current() && it.roomId == target.id && !it.anonymous && !it.quiet && !it.privateConversation)
                it.copy(logo = accepted?.record?.image) else it }
        }
        viewModelScope.launch(Dispatchers.IO) {
            if (!current()) return@launch
            persistLiveRoom(target.id, "The room logo could not be saved on this phone. It still shows here.") { stored ->
                if (!current() || stored.participant != target.participant || stored.devicePubkey != target.devicePubkey) stored
                else {
                    val previous = stored.sharedLogo
                    if (shared == null) {
                        if (previous != null && previous.epoch >= epoch) stored else stored.withSharedLogo(null)
                    } else if (previous != null && (previous.epoch > epoch || previous.epoch == epoch &&
                            dev.forgesworn.kithmoot.protocol.compareRoomLogos(previous.record, shared) > 0)) stored
                    else stored.withSharedLogo(shared, epoch)
                }
            }
        }
    }

    private fun onRoomNameReceived(roomId: String, shared: RoomNameRecord) {
        if (savedRoom?.id != roomId || isDmPolicy(savedRoom?.policy)) return
        viewModelScope.launch(Dispatchers.IO) {
            if (savedRoom?.id != roomId || isDmPolicy(savedRoom?.policy)) return@launch
            if (savedRoom?.sharedName?.let { it.id == shared.id && it.at == shared.at && it.name == shared.name } != true) {
                persistLiveRoom(roomId, "The room's new name could not be saved on this phone. It still shows here.") { it.withSharedName(shared) }
                runCatching { savedRoomSummaries() }.getOrNull()?.let { rooms -> _start.update { it.copy(savedRooms = rooms) } }
            }
            notifications.rename(roomId, shared.name)
            withContext(Dispatchers.Main) {
                _room.update { it.withSharedName(roomId, shared) }
            }
        }
    }

    /** A rename, not a carried copy, read for the first time this visit:
     *  the chat says who renamed the room, once per rename. */
    private fun onRenameRead(roomId: String, rename: RoomNameRecord) {
        _room.update { it.withRenameRead(roomId, rename) }
    }

    /** Open a local image preview bound to this admitted room and epoch. */
    fun openRoomLogoEditor(): dev.forgesworn.kithmoot.ui.room.RoomLogoEditScope? {
        val work = roomWork ?: return null
        val live = session ?: return null
        val target = savedRoom ?: return null
        val epoch = work.roomLogoEpoch()
        // This predicate is also read beneath the transport dispatch guard:
        // use snapshots/StateFlow values, never receiver locks or IO here.
        fun current(): Boolean {
            val state = _room.value
            val phase = live.epochState.value
            return session === live && roomWork === work && work.roomLogoEpoch() == epoch &&
                phase is dev.forgesworn.kithmoot.session.RoomEpochState.Active && phase.epoch == epoch &&
                savedRoom?.let { it.id == target.id && it.participant == target.participant && it.devicePubkey == target.devicePubkey } == true &&
                state.roomId == target.id && !state.anonymous && !state.quiet && !state.privateConversation &&
                state.movedOn == null && !state.conferenceEnded && (state.endsAt == null || state.endsAt > epochSeconds())
        }
        if (!current()) {
            _room.update { it.copy(notice = "Wait for this room to finish connecting before changing its logo.") }
            return null
        }
        return dev.forgesworn.kithmoot.ui.room.RoomLogoEditScope(_room.value.name, _room.value.logo, ::current) { image, editorAllowed ->
            withContext(Dispatchers.IO) {
                check(current() && editorAllowed()) { "This room changed. Open the logo editor again." }
                work.replaceRoomLogo(image) { current() && editorAllowed() }
                _room.update { if (current()) it.copy(notice = if (image == null) "Removed the room logo for everyone."
                    else "Shared the room logo with everyone.") else it }
            }
        }
    }

    /** A direct chat's label belongs to this person; a group name belongs to its members. */
    fun renameRoomForEveryone(name: String) {
        if (_room.value.privateConversation) { nameDirectChatForMe(name); return }
        val work = roomWork ?: run {
            _room.update { it.copy(notice = "Wait for the room to finish connecting, then rename it.") }
            return
        }
        val clean = dev.forgesworn.kithmoot.protocol.DisplayName.sanitise(name)
        if (clean == null) { _room.update { it.copy(notice = "A room name cannot be empty.") }; return }
        if (clean == _room.value.name) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val record = work.rename(clean)
                _room.update { if (roomWork === work) it.copy(notice = "Renamed the room to “${record.name}” for everyone.") else it }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                _room.update { if (roomWork === work) it.copy(notice = error.message ?: "The room could not be renamed. Try again.") else it }
            }
        }
    }

    private fun nameDirectChatForMe(name: String) {
        val target = savedRoom ?: return
        if (!isDmPolicy(target.policy) || target.anonymous || _room.value.movedOn != null || _room.value.conferenceEnded) return
        val label = DisplayName.sanitise(name)
        AccountWriteHold.process.personActed()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val updated = gate.withLock {
                    if (savedRoom?.id != target.id || savedRoom?.participant != target.participant) return@withLock null
                    savedRooms.update(target.id) { stored ->
                        check(stored.participant == target.participant)
                        stored.withChatLabel(label)
                    }?.also { savedRoom = it }
                } ?: return@launch
                _room.update { if (it.roomId == target.id && it.selfParticipant == target.participant)
                    it.copy(chatLabel = label, notice = if (label == null) "This chat uses the other person's name again." else "Saved your name for this chat. Only you see it.") else it }
                refreshSavedRooms()
                accountBookmark(updated, accountSigner?.pubkey ?: "")?.let { bookmark ->
                    changeRoomBookmarks { if (it.identity == target.participant) it.save(bookmark) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { _room.update { if (it.roomId == target.id) it.copy(notice = "Your chat name could not be saved. Try again.") else it } }
        }
    }

    private fun onRoomRelaysReceived(roomId: String, record: RoomRelaysRecord, sentAt: Long) {
        if (savedRoom?.id != roomId) return
        if (savedRoom?.nativeAuthority != null) return
        viewModelScope.launch(Dispatchers.IO) {
            if (savedRoom?.id != roomId) return@launch
            persistLiveRoom(roomId) { it.withRoomRelaysRecord(record) }
            val added = adoptSharedRelays(roomId)
            val room = savedRoom?.takeIf { it.id == roomId } ?: return@launch
            val refused = RoomRelays.guarded(record.relays, roomRelayGuard(room)).refused.size
            if (added.isEmpty() && refused == 0) return@launch
            val ownRoom = room.host(epochSeconds())?.let { it.delegation.isEmpty() && room.authority == Schnorr.publicKeyHex(it.inviterSecretKey) } == true
            val notice = listOfNotNull(
                "This room now also uses ${added.joinToString(", ")}, as its owner asked.".takeIf { added.isNotEmpty() && !ownRoom },
                RoomRelays.refusalNotice(refused, torOnly = room.anonymous),
            ).joinToString(" ").ifEmpty { null }
            withContext(Dispatchers.Main) {
                _room.update {
                    if (it.roomId != roomId) it else it.copy(
                        relaysTotal = relayUrls.size,
                        roomRelayUrls = relayUrls,
                        lane = roomLane(relayUrls, anonymousRoom, ::circleRelaySet),
                        notice = notice ?: it.notice,
                    )
                }
            }
        }
    }

    /** A room whose saved relays are its own choice: anonymous, Bothy or
     *  standalone Wok. Adding public relays would undo that choice. Link hints
     *  never join its saved relays, and its room relays pass [roomRelayGuard]. */
    private fun keepsOwnRelays(room: SavedRoom): Boolean =
        room.anonymous || linkConsents.all().any { it.roomId == room.id } || standaloneWokConsents.all().any { it.roomId == room.id }

    /**
     * Which of the room's own relays this room may use, or null for an
     * ordinary room, which uses them all. An anonymous room takes only what
     * Tor-only mode accepts: v3 onion relays, which it can reach over Tor. A
     * room sheltered behind a Bothy takes only its active Link route and its
     * circle's relays. A standalone Wok room takes only its exact granted URL.
     * What a guard refuses is left out of the pool, never dialled.
     */
    private fun roomRelayGuard(room: SavedRoom): ((String) -> Boolean)? = when {
        room.anonymous -> { url -> runCatching { TorOnlyRelayUrls.normalise(url) }.isSuccess }
        standaloneWokConsents.all().any { it.roomId == room.id } -> {
            val guard: (String) -> Boolean = { url -> standaloneWokConsents.activeRoute(room.participant, room.id, url) != null }
            guard
        }
        linkConsents.all().any { it.roomId == room.id } -> {
            val circle = circleRelaySet()
            val guard: (String) -> Boolean = { url ->
                linkConsents.activeRoute(room.participant, room.id, url) != null ||
                    laneOfRelayUrl(url, circle) == Lane.SHELTERED
            }
            guard
        }
        else -> null
    }

    /** This device made the room: it holds the inviter key itself, so what it
     *  says the room's relays are is what the group invitation will say. */
    private fun madeHere(room: SavedRoom): Boolean =
        room.invitation?.invitation?.persistent == true && room.host(epochSeconds())?.delegation?.isEmpty() == true

    /**
     * The room's own relays, as this opening settles them: a signed list from
     * the group invitation wins; else what the saved room already holds; else
     * the link's hints, on first sight. The device that made the room signs
     * what it holds, which is how a room made before invitations carried
     * relays gets them: [keepGroupInvitationAlive] republishes with them.
     */
    private fun learnRoomRelays(room: SavedRoom, learnt: List<String>, signed: Boolean): SavedRoom {
        // An anonymous room's own relays are the onion relays its link named,
        // already in its pool; only its authority's record can add to them.
        if (room.anonymous) return room
        var next = room.withRoomRelays(learnt, signed)
        if (next.roomRelays.isEmpty()) next = next.withRoomRelays(invitationRelaysFrom(linkRelays(next.joinUrl)), signed = false)
        if (next.roomRelays.isNotEmpty() && !next.roomRelaysSigned && madeHere(next)) next = next.withRoomRelays(next.roomRelays, signed = true)
        return next
    }

    private fun linkRelays(link: String): List<String> =
        runCatching { decodeInvitationUrl(link)?.relays ?: decodeJoinUrl(link).relays }.getOrDefault(emptyList())

    /**
     * A member of a group room whose relays did not come from its signed
     * invitation reads that invitation once, in the background, after
     * opening, and adopts the relays it names. This is how members of a room
     * made before invitations carried relays converge on them. It never
     * fails the room: a retirement, a missing invitation or a timeout here
     * changes nothing.
     */
    private fun readRoomRelaysOnce(scope: CoroutineScope, transport: RelayPool, room: SavedRoom) {
        val invitation = room.invitation?.invitation ?: return
        if (!invitation.persistent || room.roomRelaysSigned || room.anonymous) return
        scope.launch(Dispatchers.IO) {
            val admission = try {
                withTimeoutOrNull(ROOM_RELAYS_READ_MS) { requestPersistentAdmission(invitation) { transport.queryStored(it) } }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                null
            } catch (_: Exception) { null }
            admission?.secret?.fill(0)
            val relays = admission?.relays ?: return@launch
            if (savedRoom?.id != room.id) return@launch
            persistLiveRoom(room.id) { it.withRoomRelays(relays, signed = true) }
            val added = adoptSharedRelays(room.id)
            if (added.isNotEmpty()) withContext(Dispatchers.Main) {
                _room.update {
                    if (it.roomId != room.id) it else it.copy(
                        relaysTotal = relayUrls.size,
                        roomRelayUrls = relayUrls,
                        lane = roomLane(relayUrls, anonymousRoom, ::circleRelaySet),
                    )
                }
            }
        }
    }

    /**
     * Adds to the live pool whichever of the room's shared relays it lacks,
     * after the saved room learnt more of them. No rejoin. An own relay the
     * sixteen-relay cap would now leave out stays connected until the room is
     * next opened: a running pool can add a relay, not drop one. Returns the
     * relays added.
     */
    private fun adoptSharedRelays(roomId: String): List<String> {
        val room = savedRoom?.takeIf { it.id == roomId } ?: return emptyList()
        val transport = pool ?: return emptyList()
        val accepted = RoomRelays.guarded(room.sharedRelays, roomRelayGuard(room)).accepted
        val added = RoomRelays.missing(relayUrls, RoomRelays.atOpen(relayUrls, emptyList(), room = accepted))
        if (added.isEmpty()) return emptyList()
        stopRoomSharing()
        transport.addRelays(added)
        relayUrls = relayUrls + added
        _room.update { it.copy(sharing = it.sharing?.copy(relays = transport.describe().map(::canonicalRelayUrl).sorted(),
            error = "Internet connections changed. Review them before resuming sharing.")) }
        return added
    }

    /** Says something short to the person in the room. Shown once, then cleared. */
    fun showNotice(message: String) = note(message)

    /**
     * Somebody the room does not know asked this device's desk for the room's key, after the
     * room removed somebody (kithmoot#207): a newcomer, or a removed person back under a new key.
     * Shown as a "wants to join" card; nothing is handed over unless this person says yes.
     */
    private fun askToLetIn(stableRoom: String, participant: String) {
        viewModelScope.launch {
            if (savedRoom?.id != stableRoom) return@launch
            val p = participant.lowercase()
            // "Not now" holds while they go on asking on their own: the card does not come back each minute.
            if (notNow["$stableRoom:$p"]?.let { epochSeconds() - it < dev.forgesworn.kithmoot.session.LET_IN_WAIT_SECONDS } == true) return@launch
            _room.update { state ->
                if (state.letInAsks.any { it.participant == p }) state
                else state.copy(letInAsks = state.letInAsks + LetInAsk(p, letInLabel(p)))
            }
        }
    }

    /** When this phone said "Not now" to each room's waiting participant, unix seconds. */
    private val notNow = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** A contact's name when this device has one for them, else their short npub. */
    private fun letInLabel(participant: String): String =
        runCatching { contacts.get(participant)?.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: shortNpub(participant)

    /** The answer to a "wants to join" card: a yes lets them in from this device. */
    /** A switch an admin turned on a keeper room's dial, until the keeper's signed state says so. */
    private data class AskFirstChange(val roomId: String, val to: Boolean, val since: Long, val failed: String? = null)
    @Volatile private var askFirstChange: AskFirstChange? = null

    /**
     * Follow a keeper room's door: its signed state for the dial, its knock cards for the
     * room's admins, and its signed new link, which this device then shares instead of the
     * old one. Once the room asks first, or its link only knocks, this device hands the
     * room's key to nobody: the keeper's desk alone does, as on the web.
     */
    private fun followKeeperDoor(scope: CoroutineScope, roomId: String, live: RoomSession, work: RoomWork) {
        // A switch turned on an earlier visit says nothing about this one.
        askFirstChange = null
        scope.launch {
            combine(work.roomKeeper, work.keeperDoor, work.keeperAdmin, work.keeperRunning) { _, door, _, _ -> door }.collect { door ->
                if (roomWork !== work) return@collect
                door?.state?.let { state ->
                    // A keeper's word only: a browser room's maker answers its own new link.
                    if (state.on && work.roomKeeper.value != null) { live.stopMemberEpochDesk(); stopOwnLinkForKeeper() }
                    askFirstChange?.takeIf { it.roomId == roomId && (state.on == it.to || !state.can) }?.let { askFirstChange = null }
                }
                refreshAskFirst(work)
            }
        }
        scope.launch { work.knocks.collect { showKnockCards(work) } }
        if (savedRoom?.takeIf { it.id == roomId }?.askFirstRetirement != null) scope.launch {
            live.epochState.first { it is dev.forgesworn.kithmoot.session.RoomEpochState.Active }
            announceAskFirst(scope, roomId, live, work)
        }
        scope.launch {
            combine(work.keeperLink.filterNotNull(), live.epochState) { link, _ -> link }.collect { link ->
                if (roomWork !== work) return@collect
                if (work.roomKeeper.value != null) adoptKeeperLink(roomId, live, link)
                else followBrowserLink(scope, roomId, live, work, link)
            }
        }
    }

    private fun refreshAskFirst(work: RoomWork) {
        val keeper = work.roomKeeper.value
        val door = work.keeperDoor.value
        _room.update { state ->
            if (roomWork !== work) return@update state
            val change = askFirstChange?.takeIf { it.roomId == state.roomId }
            state.copy(askFirst = if (keeper == null && door == null) null else dev.forgesworn.kithmoot.ui.settings.KeeperAskFirst(
                // Running at this key, and never a word on its door: a keeper from before asking first.
                door?.state, silent = door == null && work.keeperRunning.value, admin = work.keeperAdmin.value,
                pendingTo = change?.takeIf { it.failed == null }?.to, failed = change?.failed),
                browserAskFirst = savedRoom?.takeIf { it.id == state.roomId }?.let { browserAskFirstFacts(it, work, state, change) })
        }
    }

    /** A room made in a browser and its switch, as the web's `roomAskFirstSwitch` has it. */
    private fun browserAskFirstFacts(saved: SavedRoom, work: RoomWork, state: RoomState, change: AskFirstChange?): dev.forgesworn.kithmoot.ui.settings.BrowserAskFirst? {
        if (work.roomKeeper.value != null) return null
        if (!dev.forgesworn.kithmoot.session.askFirstRoom(saved, keeper = false,
                bothy = dev.forgesworn.kithmoot.ui.room.usesBothyRoute(state, saved.id in _start.value.linkConnectedRooms))) return null
        val knocks = saved.invitation?.invitation?.ownerApprovedRoom == saved.id
        val maker = browserMaker(saved)
        // A maker whose room cannot keep a link that knocks (a paired phone, an anonymous room),
        // or whose link was replaced after it was exposed, keeps the way it has: no switch.
        if (maker && (!saved.canKeepKnockingLink || knocks && saved.ownerApprovedEpoch?.desk != true)) return null
        val newest = listOfNotNull(work.keeperDoor.value?.state, saved.askFirstState?.state).maxByOrNull { it.version }
        return dev.forgesworn.kithmoot.ui.settings.BrowserAskFirst(maker, knocks, newest?.on,
            change?.takeIf { it.failed == null }?.to, change?.failed)
    }

    /** This phone holds the room's own key: the link it answers is signed by the room's authority. */
    private fun browserMaker(saved: SavedRoom): Boolean = saved.host(epochSeconds())?.let { host ->
        host.delegation.isEmpty() && saved.authority?.equals(Schnorr.publicKeyHex(host.inviterSecretKey), ignoreCase = true) == true
    } == true

    /** This phone stops answering any link of its own: the keeper's is the room's now. */
    private fun stopOwnLinkForKeeper() {
        if (roomInvitationHost == null && invitationHostJob == null && !_room.value.canMintOwnLink) return
        invitationHostJob?.cancel(); invitationHostJob = null
        roomInvitationHost = null
        _room.update { it.copy(canMintOwnLink = false, canRotateInvitation = false, invitationAdmissions = emptyList()) }
    }

    /**
     * The keeper's signed new link: share it from now on, keep the room as one whose desk is
     * its keeper, and answer no link here. Kept once this device follows the room's new key,
     * which the keeper's switch rekeys to.
     */
    private suspend fun adoptKeeperLink(roomId: String, live: RoomSession, link: dev.forgesworn.kithmoot.protocol.SignedRoomLink) {
        live.stopMemberEpochDesk()
        stopOwnLinkForKeeper()
        val saved = savedRoom?.takeIf { it.id == roomId } ?: return
        val url = saved.askFirstLinkUrl(link.bearer) ?: return
        val decoded = runCatching { decodeInvitationUrl(url) }.getOrNull() ?: return
        // The link kept already, as the keeper wrote it, when it is this one.
        val sharing = if (saved.invitation?.invitation == decoded.invitation) saved.joinUrl else url
        val shared = runCatching { selectedWebApp.roomLink(sharing) }.getOrNull() ?: return
        roomInvitation = runCatching { decodeInvitationUrl(sharing) }.getOrNull() ?: decoded
        _room.update { if (it.roomId == roomId) it.copy(joinUrl = shared, ownerApprovedAccess = true) else it }
        if (saved.keepsAskFirstLink(url)) { refreshKeeperBookmark(saved); return }
        val held = roomEpochs.get(roomId)?.takeIf { it.phase == EpochPhase.ACTIVE && it.currentEpoch > 0 } ?: return
        try {
            // The room's rotatedAt as the keeper signed it: every grant on this link carries the same.
            persistLiveRoom(roomId, "This room’s new link could not be kept here. Reopen the room to try again.") {
                it.withAskFirstLink(url, OwnerApprovedRoomEpoch(RoomEpoch(held.currentEpoch, held.currentSecret), link.rotatedAt, desk = true))
            }
            Log.i(dev.forgesworn.kithmoot.session.ADMISSION_LOG, "room=${roomId.take(8)} keeper asks first: shares its new link")
            savedRoom?.takeIf { it.id == roomId && it.keeperAsks }?.let(::refreshKeeperBookmark)
        } catch (error: IllegalArgumentException) {
            // A paired device, or a room kept in a way a version 8 link cannot be: the link is shared, not kept.
            Log.w(dev.forgesworn.kithmoot.session.ADMISSION_LOG, "room=${roomId.take(8)} keeper link not kept: ${error.message}")
        }
    }

    /** A room this phone began changing to asking first: its desk asks who is known from then on. */
    @Volatile private var askFirstStarting: String? = null
    /** The session whose room this phone rekeyed for its switch to asking first. */
    @Volatile private var askFirstRekeyed: RoomSession? = null
    /** The group link this phone stopped keeping alive when it changed the room to asking first. */
    @Volatile private var retiredGroupInvitation: dev.forgesworn.kithmoot.protocol.RoomInvitation? = null

    /** The switch was turned on a browser room this phone made. The first turn on changes the
     *  room; after that each turn is a new signed state. As the web's `flipAskFirst`. */
    private fun flipBrowserAskFirst(work: RoomWork, facts: dev.forgesworn.kithmoot.ui.settings.BrowserAskFirst, to: Boolean) {
        val live = session ?: return
        val roomId = _room.value.roomId
        if (!facts.maker || (!facts.knocks && !to)) return
        val change = AskFirstChange(roomId, to, epochSeconds())
        askFirstChange = change
        refreshAskFirst(work)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                askFirstBlocked(live)?.let { error(it) }
                // The first turn changes the room's key, which would cut a recording.
                if (!facts.knocks) dev.forgesworn.kithmoot.ui.room.askFirstRecordingBlock(_room.value)?.let { error(it) }
                if (facts.knocks) sayAskFirst(roomId, live, work, to) else changeToAskFirst(roomId, live, work)
                if (askFirstChange === change) askFirstChange = null
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                if (askFirstChange === change) askFirstChange = change.copy(failed = error.message ?: ASK_FIRST_NOT_TOLD)
            }
            if (roomWork === work) refreshAskFirst(work)
        }
    }

    /** What has to happen first before this phone can change the room now. */
    private fun askFirstBlocked(live: RoomSession): String? = when {
        session !== live -> "Open the room on this phone, then try again."
        live.epochState.value !is dev.forgesworn.kithmoot.session.RoomEpochState.Active ->
            "This phone is still catching up with the room. Try again in a moment."
        else -> null
    }

    private fun nextAskFirstVersion(saved: SavedRoom, work: RoomWork?, now: Long): Long {
        val previous = listOfNotNull(work?.keeperDoor?.value?.state?.version, saved.askFirstState?.state?.version).maxOrNull()
        return if (previous == null) now else maxOf(now, previous + 1)
    }

    /** Change the room in place to a link that knocks: every step is safe to repeat if a later
     *  one fails, and nobody leaves. As the web's `changeToAskFirst`. */
    private suspend fun changeToAskFirst(roomId: String, live: RoomSession, work: RoomWork) {
        val saved = savedRoom?.takeIf { it.id == roomId } ?: error(ONLY_MAKER_CAN_CHANGE)
        val before = saved.host(epochSeconds())?.takeIf { browserMaker(saved) && it.invitation.ownerApprovedRoom == null }
            ?: error(ONLY_MAKER_CAN_CHANGE)
        val authoritySk = before.inviterSecretKey
        // From here on only this phone hands out the room's keys, and only to people the room
        // knows: holding the old key proves nothing any more.
        askFirstStarting = roomId
        live.stopMemberEpochDesk()
        // A new key for everybody here, removing nobody, so calls go on.
        if (askFirstRekeyed !== live) {
            try { live.rekeyScheduled(authoritySk, roomMembers.knownParticipants(roomId)) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { error(ASK_FIRST_RELAYS_REFUSED) }
            askFirstRekeyed = live
        }
        check(session === live) { "Open the room on this phone, then try again." }
        val durable = roomEpochs.get(roomId)?.takeIf { it.phase == EpochPhase.ACTIVE && it.currentEpoch > 0 }
            ?: error("This phone is still catching up with the room. Try again in a moment.")
        val now = epochSeconds()
        val payload = requireNotNull(saved.invitation)
        val next = RoomInvitationHost(dev.forgesworn.kithmoot.protocol.RoomInvitation(Entropy.bytes(32), before.invitation.inviter,
            ownerApprovedRoom = roomId), authoritySk)
        val url = encodeInvitationUrl(saved.joinUrl.substringBefore('#'), next.invitation, payload.relays, payload.policy, payload.name)
        val state = dev.forgesworn.kithmoot.protocol.AskFirstState(on = true, can = true, version = nextAskFirstVersion(saved, work, now))
        val signed = dev.forgesworn.kithmoot.protocol.SignedAskFirstState(state, dev.forgesworn.kithmoot.protocol.signAskFirstState(roomId, state, authoritySk))
        val rotatedAt = minOf(roomEpochs.leftAt(roomId, 0) ?: now, now)
        val held = OwnerApprovedRoomEpoch(RoomEpoch(durable.currentEpoch, durable.currentSecret), rotatedAt)
        val retirement = encodeInvitationRetirement(before.invitation, authoritySk, now, ends = saved.ends)
        // The new link, kept here before anybody hears of it.
        gate.withLock { persistLiveRoom(roomId, ASK_FIRST_NOT_SAVED) { it.askingFirst(next, url, retirement, held, signed) } }
        val kept = savedRoom?.takeIf { it.id == roomId && it.askFirstRetirement?.id == retirement.id } ?: error(ASK_FIRST_NOT_SAVED)
        if (session !== live) return
        // Saved: this phone answers the new link from now on, and the old one no longer.
        retiredGroupInvitation = before.invitation
        invitationHostJob?.cancel(); invitationHostJob = null
        roomInvitationHost = next
        roomInvitation = decodeInvitationUrl(url)
        val transport = pool
        val scope = sessionScope
        val secret = roomSecret
        if (transport != null && scope != null && secret != null) {
            val approved = { roomEpochs.get(roomId)?.takeIf { it.phase == EpochPhase.ACTIVE && it.currentEpoch == live.epochKeys().epoch }
                ?.let { OwnerApprovedRoomEpoch(RoomEpoch(it.currentEpoch, it.currentSecret), rotatedAt) } }
            invitationHostJob = serveInvitation(scope, transport, next, secret, approved, letsStraightIn = { letsStraightIn(roomId, work) }) { live.epochKeys().epoch }
        }
        val shared = runCatching { selectedWebApp.roomLink(kept.joinUrl) }.getOrNull() ?: kept.joinUrl
        _room.update { if (it.roomId == roomId) it.copy(joinUrl = shared, ownerApprovedAccess = true, canMintOwnLink = false,
            linkDoor = dev.forgesworn.kithmoot.ui.settings.RoomDoor.OWNER, inviteNote = "Share this invitation privately. The host approves each new device.",
            notice = "This room asks before letting people in now. Share its new link.") else it }
        if (kept.keeperAsks) refreshKeeperBookmark(kept)
        // Then tell the room: the old link is retired, and here is the new one.
        sessionScope?.let { announceAskFirst(it, roomId, live, work, force = true) }
    }

    /** Asking off lets a knock straight in, unless the room has removed somebody. */
    private fun letsStraightIn(roomId: String, work: RoomWork?): Boolean {
        val saved = savedRoom?.takeIf { it.id == roomId } ?: return false
        return dev.forgesworn.kithmoot.session.letsKnocksStraightIn(listOfNotNull(work?.keeperDoor?.value?.state, saved.askFirstState?.state),
            roomEpochs.get(roomId)?.removed.orEmpty())
    }

    /** Turn asking on or off in a room whose link already knocks. As the web's `sayAskFirst`. */
    private suspend fun sayAskFirst(roomId: String, live: RoomSession, work: RoomWork, on: Boolean) {
        val saved = savedRoom?.takeIf { it.id == roomId } ?: error(ONLY_MAKER_CAN_CHANGE)
        val host = saved.host(epochSeconds())?.takeIf { browserMaker(saved) && it.invitation.ownerApprovedRoom == roomId }
            ?: error(ONLY_MAKER_CAN_CHANGE)
        val state = dev.forgesworn.kithmoot.protocol.AskFirstState(on, can = true, version = nextAskFirstVersion(saved, work, epochSeconds()))
        val signed = dev.forgesworn.kithmoot.protocol.SignedAskFirstState(state,
            dev.forgesworn.kithmoot.protocol.signAskFirstState(roomId, state, host.inviterSecretKey))
        try { work.sendRoomControl(dev.forgesworn.kithmoot.protocol.encodeAskFirstStateOp(signed)) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { error(ASK_FIRST_NOT_TOLD) }
        // Heard again from the room on the next visit if this write is lost.
        runCatching { persistLiveRoom(roomId, ASK_FIRST_NOT_SAVED) { it.withAskFirstState(signed) } }
        if (session === live) _room.update { if (it.roomId == roomId) it.copy(ownerApprovedAccess = true) else it }
    }

    /**
     * The maker of a changed room says, again until it is heard, that the old link is retired,
     * which link is the room's now and whether the room asks: every twenty days at most, and
     * every thirty seconds while it fails. As the web's `announceAskFirst`.
     */
    private suspend fun announceAskFirst(scope: CoroutineScope, roomId: String, live: RoomSession, work: RoomWork, force: Boolean = false) {
        val saved = savedRoom?.takeIf { it.id == roomId } ?: return
        val retirement = saved.askFirstRetirement ?: return
        val state = saved.askFirstState ?: return
        val held = saved.ownerApprovedEpoch ?: return
        val host = saved.host(epochSeconds())?.takeIf { it.invitation.ownerApprovedRoom == roomId && browserMaker(saved) } ?: return
        val now = epochSeconds()
        if (!force && saved.askFirstAnnounced?.let { now - it < ASK_FIRST_REPOST_SECONDS } == true) return
        if (session !== live || roomWork !== work) return
        // Every grant on the new link carries the room's rotatedAt, so the link says it too; it
        // names the change, so it is the link's version as well.
        val rotatedAt = held.rotatedAt
        val bearer = host.invitation.bearer.toHex()
        val link = dev.forgesworn.kithmoot.protocol.SignedRoomLink(bearer, rotatedAt, rotatedAt,
            dev.forgesworn.kithmoot.protocol.signRoomLink(roomId, rotatedAt, rotatedAt, bearer, host.inviterSecretKey))
        try {
            check(pool?.publishConfirmed(retirement) == true)
            work.sendRoomControl(dev.forgesworn.kithmoot.protocol.encodeRoomLinkOp(link))
            work.sendRoomControl(dev.forgesworn.kithmoot.protocol.encodeAskFirstStateOp(state))
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            if (session === live) scope.launch { delay(ASK_FIRST_RETRY_MS); announceAskFirst(scope, roomId, live, work, force = true) }
            if (askFirstChange?.roomId == roomId || force) askFirstChange = AskFirstChange(roomId, true, now, ASK_FIRST_NOT_REACHED)
            if (roomWork === work) refreshAskFirst(work)
            return
        }
        runCatching { persistLiveRoom(roomId) { it.askFirstAnnouncedAt(now) } }
        if (askFirstChange?.let { it.roomId == roomId && it.failed == ASK_FIRST_NOT_REACHED } == true) {
            askFirstChange = null
            if (roomWork === work) refreshAskFirst(work)
        }
    }

    /** The session whose old link this phone stopped answering for a browser maker's switch. */
    @Volatile private var leftOldLink: RoomSession? = null

    /**
     * The maker of a room made in a browser changed it to asking first and signed its new link:
     * once this phone holds the new key, it hands the room's key to nobody, catches up from the
     * maker alone, retires its own link if it made one, and keeps and shares the maker's link.
     * It stays in the room. As the web's `adoptAnnouncedLink`.
     */
    private suspend fun followBrowserLink(scope: CoroutineScope, roomId: String, live: RoomSession, work: RoomWork,
                                          link: dev.forgesworn.kithmoot.protocol.SignedRoomLink) {
        val saved = savedRoom?.takeIf { it.id == roomId } ?: return
        val bothy = dev.forgesworn.kithmoot.ui.room.usesBothyRoute(_room.value, roomId in _start.value.linkConnectedRooms)
        val browserRoom = dev.forgesworn.kithmoot.session.askFirstRoom(saved, keeper = false, bothy = bothy)
        val epoch = roomEpochs.get(roomId)?.takeIf { it.phase == EpochPhase.ACTIVE }?.let { RoomEpoch(it.currentEpoch, it.currentSecret) }
        val step = dev.forgesworn.kithmoot.session.followAnnouncedLink(saved, link, epoch, browserRoom, epochSeconds())
        if (step == dev.forgesworn.kithmoot.session.AnnouncedLinkStep.Ignore) return
        if (leftOldLink !== live) {
            leftOldLink = live
            live.stopMemberEpochDesk()
            retireOwnMemberLink(saved)
            stopOwnLinkForKeeper()
        }
        when (step) {
            is dev.forgesworn.kithmoot.session.AnnouncedLinkStep.Later -> scope.launch {
                delay(step.seconds * 1000)
                if (roomWork === work) followBrowserLink(scope, roomId, live, work, link)
            }
            is dev.forgesworn.kithmoot.session.AnnouncedLinkStep.Keep -> {
                val kept = try {
                    persistLiveRoom(roomId, "This room’s new link could not be kept here. Reopen the room to try again.") { current ->
                        (dev.forgesworn.kithmoot.session.followAnnouncedLink(current, link, epoch, browserRoom, epochSeconds())
                            as? dev.forgesworn.kithmoot.session.AnnouncedLinkStep.Keep)?.room ?: current
                    }
                    savedRoom?.takeIf { it.id == roomId && it.invitation?.invitation?.ownerApprovedRoom == roomId } ?: return
                } catch (error: IllegalArgumentException) {
                    Log.w(dev.forgesworn.kithmoot.session.ADMISSION_LOG, "room=${roomId.take(8)} maker's link not kept: ${error.message}")
                    return
                }
                roomInvitation = runCatching { decodeInvitationUrl(kept.joinUrl) }.getOrNull() ?: return
                val shared = runCatching { selectedWebApp.roomLink(kept.joinUrl) }.getOrNull() ?: kept.joinUrl
                _room.update { if (it.roomId == roomId) it.copy(joinUrl = shared, ownerApprovedAccess = true,
                    linkDoor = dev.forgesworn.kithmoot.ui.settings.RoomDoor.OWNER, notice = BROWSER_ROOM_ASKS_FIRST) else it }
                Log.i(dev.forgesworn.kithmoot.session.ADMISSION_LOG, "room=${roomId.take(8)} maker asks first: shares its new link")
                if (kept.keeperAsks) refreshKeeperBookmark(kept)
                if (roomWork === work) refreshAskFirst(work)
            }
            is dev.forgesworn.kithmoot.session.AnnouncedLinkStep.ShareOnly -> {
                // A paired phone, or a room kept in a way a link that knocks cannot be: shared, not kept.
                roomInvitation = runCatching { decodeInvitationUrl(step.url) }.getOrNull() ?: return
                val shared = runCatching { selectedWebApp.roomLink(step.url) }.getOrNull() ?: step.url
                _room.update { if (it.roomId == roomId) it.copy(joinUrl = shared, ownerApprovedAccess = true,
                    linkDoor = dev.forgesworn.kithmoot.ui.settings.RoomDoor.OWNER) else it }
                Log.i(dev.forgesworn.kithmoot.session.ADMISSION_LOG, "room=${roomId.take(8)} maker asks first: its new link is shared, not kept")
            }
            else -> Unit
        }
    }

    /** A member's own link (version 5) is theirs to retire, as the web member's is. */
    private fun retireOwnMemberLink(saved: SavedRoom) {
        val own = saved.host(epochSeconds())?.takeIf {
            it.delegation.isEmpty() && it.invitation.roomAuthority != it.invitation.canonicalInviter && it.invitation.ownerApprovedRoom == null
        } ?: return
        val transport = pool ?: return
        val retirement = runCatching { encodeInvitationRetirement(own.invitation, own.inviterSecretKey, epochSeconds(), ends = saved.ends) }.getOrNull() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            // Its holder can no longer answer it either way: the key goes with the old link.
            runCatching { transport.publish(retirement) }
        }
    }

    /** An admin turned "Ask before letting people in": ask the keeper, and wait for its signed word. */
    fun setAskFirst(on: Boolean) {
        val work = roomWork ?: return
        val roomId = _room.value.roomId
        if (askFirstChange?.let { it.roomId == roomId && it.failed == null } == true) return
        if (work.roomKeeper.value == null) { _room.value.browserAskFirst?.let { flipBrowserAskFirst(work, it, on) }; return }
        val change = AskFirstChange(roomId, on, epochSeconds())
        askFirstChange = change
        refreshAskFirst(work)
        viewModelScope.launch(Dispatchers.IO) {
            try { work.requestAskFirst(on) }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                failAskFirst(work, change, error.message ?: "Couldn’t reach this room’s keeper. Check your connection, then try again.")
                return@launch
            }
            delay(ASK_FIRST_ANSWER_MS)
            // The keeper says its door again whatever it did: heard since, and still not changed, it said no.
            val door = work.keeperDoor.value
            failAskFirst(work, change, if (door != null && door.heardAt >= change.since)
                dev.forgesworn.kithmoot.ui.settings.KEEPER_DID_NOT_CHANGE else dev.forgesworn.kithmoot.ui.settings.KEEPER_DID_NOT_ANSWER)
        }
    }

    private fun failAskFirst(work: RoomWork, change: AskFirstChange, why: String) {
        if (askFirstChange !== change) return
        askFirstChange = change.copy(failed = why)
        refreshAskFirst(work)
    }

    /** Knock cards answered here and on their way: hidden, so one tap is one answer. */
    private val answeringKnocks: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    private fun showKnockCards(work: RoomWork) {
        _room.update { if (roomWork === work) it.copy(knockCards = work.knocks.value.filterNot { card -> card.id in answeringKnocks }) else it }
    }

    /** An admin answered a keeper's knock card: Let in, or Not now. A card whose answer did not go comes back. */
    fun answerKnock(id: String, letIn: Boolean) {
        val work = roomWork ?: return
        if (!answeringKnocks.add(id)) return
        showKnockCards(work)
        viewModelScope.launch(Dispatchers.IO) {
            try { work.answerKnock(id, letIn) }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { _room.update { it.copy(notice = error.message ?: "Your answer didn’t reach the room. Try again.") } }
            finally { answeringKnocks.remove(id); showKnockCards(work) }
        }
    }

    fun answerLetIn(participant: String, yes: Boolean) {
        val room = savedRoom ?: return
        val ask = _room.value.letInAsks.firstOrNull { it.participant == participant } ?: return
        _room.update { it.copy(letInAsks = it.letInAsks.filterNot { a -> a.participant == participant }) }
        if (!yes) { notNow["${room.id}:${participant.lowercase()}"] = epochSeconds(); return }
        notNow.remove("${room.id}:${participant.lowercase()}")
        if (room.nativeAuthority != null) {
            val controller = nativeKeeperController ?: run { note("Reopen the room before approving this participant."); return }
            viewModelScope.launch(Dispatchers.IO) {
                try { controller.approve(participant) }
                catch (cancel: CancellationException) { throw cancel }
                catch (error: Exception) { _room.update { it.copy(notice = error.message ?: "The approval could not be saved.") } }
            }
            return
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { roomMembers.letIn(room.id, participant) }
            _room.update { it.copy(notice = "You let ${ask.label} in.") }
        }
    }

    fun dismissEpochTrouble() {
        epochTroubleDismissed += _room.value.epochTrouble.size
        _room.update { it.copy(epochTrouble = emptyList()) }
    }

    fun dismissNotice() {
        _room.update { it.copy(notice = null) }
    }

    // --- internals -----------------------------------------------------------

    private fun onLocalTracks(tracks: List<LocalTrack>) {
        val screenOn = tracks.any { it.role == Roles.SCREEN }
        _screenRedaction.value = if (screenOn) engine?.localMedia?.screenRedaction else null
        if (!screenOn) shareDrawingOverlay.close()
        _room.update { it.copy(
            micOn = tracks.any { it.microphoneOn },
            micMuted = tracks.any { it.microphoneOn && it.microphoneMuted },
            cameraOn = tracks.any { it.role == Roles.CAMERA },
            screenOn = screenOn,
        ) }
        // The self-heal the web client does in `publishActiveTracks`: a device
        // with something live that is not saying which call it is on is the
        // exact shape of the complaint - a phone streaming to a Mac that still
        // offered to Start one. Adopt the call that is on rather than minting a
        // second. Only while this device is meant to be on a call at all:
        // `leaveCall` clears `mediaRunning` before anything else, so a track
        // emission landing behind a Leave declares nothing.
        if (tracks.isNotEmpty() && _room.value.mediaRunning) adoptRoomCall(pressed = false)
    }

    /**
     * Say which call this device is on: the room's current one if any present
     * device advertises one, else the one this device was last on, else - for
     * a press of Join only - a new one. See [callToDeclare].
     *
     * The choice rule is the head of [RoomSession.calls], which is the web's
     * `calls()[0]` - most people, then oldest - so two clients adopting at the
     * same moment adopt the same call rather than each other's.
     */
    private fun adoptRoomCall(pressed: Boolean) {
        val live = session ?: return
        live.setCallAway(!appVisible)
        // Never while a leave is settling. See leaveCall.
        if (leavingCall) {
            Log.i(JOIN_LOG, "call adopt skipped reason=leave-in-flight")
            return
        }
        if (live.currentCall() != null) {
            // Already a member. Keep the screen's mirror of it honest anyway:
            // it is what the control reads as "on the call".
            _room.update { if (session === live) dev.forgesworn.kithmoot.ui.room.captureCallProjectOrigin(it, _start.value).copy(onCall = true) else it }
            return
        }
        val existing = live.calls().firstOrNull()?.id
        val remembered = lastCallId
        val id = callToDeclare(existing, remembered, pressed, ::newCallId)
        if (id == null) {
            Log.i(JOIN_LOG, "call adopt skipped reason=no-call-visible")
            return
        }
        val how = when (id) { existing -> "joined"; remembered -> "rejoined"; else -> "started" }
        Log.i(JOIN_LOG, "call $how id=${id.take(8)} by=${if (pressed) "press" else "self-heal"}")
        stopRoomSharing()
        runCatching {
            val membership = CallMembership(id, epochSeconds())
            if (pressed) live.setCall(membership) else live.restoreCall(membership)
        }
            .onSuccess {
                lastCallId = id
                _room.update { if (session === live) dev.forgesworn.kithmoot.ui.room.captureCallProjectOrigin(it, _start.value).copy(onCall = true) else it }
                // Back on a call with live media, in a session that has claimed
                // nothing yet: the speaker comes here only if nothing of this
                // person's holds it, as the web client's `currentClaims` does.
                // A press takes its roles in takeJoinRoles instead.
                if (!pressed && !_room.value.callSoundOff && live.localRoles.value.monitorDevice == null) runCatching { live.claim(Roles.MONITOR) }
            }
            .onFailure { Log.w(JOIN_LOG, "call declaration could not be published") }
    }

    /** A fresh call id, in the web client's format: 16 random bytes as hex. */
    private fun newCallId(): String = Entropy.bytes(16).toHex()

    private fun note(message: String) {
        _room.update { it.copy(notice = message) }
    }

    /**
     * The one moment the battery-optimisation exemption behind "Ring when
     * KithMoot is closed" is ever asked for: after this device's first call
     * ends, never at first launch and never again once declined - see
     * `service/BackgroundRingSettings.takeBatteryAsk` and
     * `service/BatteryOptimisation.kt`. A call just ended is the moment a
     * person has direct evidence the feature exists and works, rather than
     * a cold prompt on an app they have not used yet.
     */
    private fun maybeAskBatteryExemption() {
        val context: android.content.Context = getApplication()
        val settings = dev.forgesworn.kithmoot.service.BackgroundRingSettings(context)
        if (!settings.enabled()) return
        if (!settings.takeBatteryAsk()) return
        note("Ring me rooms can still ring you while KithMoot is closed if Android does not restrict its battery use.")
        dev.forgesworn.kithmoot.service.requestIgnoreBatteryOptimizations(context)
    }

    // --- contact cards -------------------------------------------------------

    /** Who holds a card, to the name on it, for the tiles. */
    @Volatile private var cardNames: Map<String, String> = emptyMap()

    /**
     * Re-read the book into the room: the rows, the tiles' badges and the
     * lane, which a new box can move from public to sheltered.
     */
    private fun refreshContacts() {
        val list = try { contacts.list() } catch (e: RoomStorageException) { return note(e.message ?: "Contacts are unavailable.") }
        cardNames = list.associate { it.p to (it.name ?: "") }
        val rows = list.map { c ->
            ContactRow(
                p = c.p, npub = npubOf(c.p), name = c.name,
                boxes = c.boxes.map { b ->
                    ContactBoxRow(b.p, ContactBook.discoveryRevision(c, b), "Box ${npubOf(b.p).take(16)}…: ${boxDiscovery.message(c.p, b.p)}", boxDiscovery.enabled(c.p, b.p))
                },
                expires = c.expires,
            )
        }
        val circle = circleRelaySet()
        val live = session
        _start.update { it.copy(contactCards = rows) }
        _room.update { state ->
            state.copy(
                contacts = rows,
                lane = if (relayUrls.isEmpty()) state.lane else roomLane(relayUrls, anonymousRoom) { circle },
                tiles = if (live == null) state.tiles else buildTiles(live.participants.value, state.selfParticipant, state.selfDevice, cardNames, volumesFor(live.participants.value)),
            )
        }
    }

    fun checkContactBox(contact: String, box: String, revision: String, on: Boolean) {
        if (on && !nostrActionAllowed()) return
        val selectedText = _start.value.relays
        val selectedRevision = boxRelayRevision.get()
        act { synchronized(boxPreferencesGate) {
        try {
            if (on) {
                require(selectedRevision == boxRelayRevision.get()) { "The read relays changed. Check this box again when ready." }
                val selected = parseRelays(selectedText)
                require(selected.isNotEmpty() && selected.size <= 8 && selected.all { dev.forgesworn.kithmoot.protocol.LinkCards.isRelayUrl(it) }) { "Choose one to eight secure read relays on the start screen first." }
                val next = selected.joinToString("\n")
                if (next != discoveryRelays) boxDiscovery.disableAll()
                check(display.edit().putString("boxReadRelays", next).commit()) { "The selected read relays could not be saved." }
                discoveryRelays = next
            }
            require(!on || selectedRevision == boxRelayRevision.get()) { "The read relays changed. Check this box again when ready." }
            boxDiscovery.setEnabled(contact, box, on, revision)
        } catch (e: Exception) { _room.update { it.copy(cardStatus = e.message ?: "The box preference could not be saved.") } }
        } }
    }

    /** A card pasted into the sheet: read, kept, and said back in one line. */
    fun addContactCard(text: String) = act {
        val added = try { contacts.add(text, epochSeconds()) } catch (e: RoomStorageException) {
            return@act _room.update { it.copy(cardStatus = e.message ?: "Contacts are unavailable.") }
        }
        val words = when (added) {
            is ContactBook.Added.Refused -> added.words
            is ContactBook.Added.Ok -> {
                val who = added.contact.name ?: npubOf(added.contact.p).take(16) + "…"
                val boxes = when (added.contact.boxes.size) { 0 -> "no box"; 1 -> "one box"; else -> "${added.contact.boxes.size} boxes" }
                (if (added.replaced) "Updated $who: $boxes" else "Added $who: $boxes") +
                    (if (added.contact.boxes.isNotEmpty()) ". Their box is endorsed by this card; its message endpoint still needs verification." else ".")
            }
        }
        _room.update { it.copy(cardStatus = words) }
        _start.update { it.copy(contactCardStatus = words) }
        boxDiscovery.reconcile()
        refreshContacts()
    }

    fun forgetContact(p: String) = act {
        try { contacts.forget(p) } catch (e: RoomStorageException) { return@act note(e.message ?: "Contacts are unavailable.") }
        // A forgotten contact forgets everything local tied to them, including
        // how loud this device remembered them being.
        callVolume.forget(p)
        _room.update { it.copy(cardStatus = null) }
        _start.update { it.copy(contactCardStatus = null) }
        boxDiscovery.reconcile()
        refreshContacts()
    }

    /** The card a person met at the door, kept now that they pressed the button. */
    fun addOfferedCard() = act {
        val offer = _start.value.cardOffer ?: return@act
        val added = try { contacts.add(offer.link, epochSeconds()) } catch (e: RoomStorageException) {
            return@act _start.update { it.copy(error = e.message ?: "Contacts are unavailable.") }
        }
        when (added) {
            is ContactBook.Added.Refused -> _start.update { it.copy(error = added.words) }
            is ContactBook.Added.Ok -> _start.update { it.copy(error = null, cardOffer = offer.copy(added = true)) }
        }
    }

    fun dismissCardOffer() {
        _start.update { it.copy(cardOffer = null, joinUrl = if (it.joinUrl == it.cardOffer?.link) "" else it.joinUrl) }
    }

    /**
     * This person's own card: a kind 21641 event signed by whatever holds
     * the identity, with the room's relays as their public relays and no
     * box, because this phone runs none. Seven days.
     */
    fun showMyCard() = viewModelScope.launch(Dispatchers.Default) {
        val primary = identity as? PrimaryIdentity
            ?: return@launch note("Only the device that holds your identity can make your card.")
        val at = epochSeconds()
        val event = try {
            val rz = Schnorr.publicKeyHex(contacts.rendezvousSecret())
            val eph = Schnorr.publicKeyHex(Entropy.bytes(32))
            val relays = relayUrls.filter { it.startsWith("wss://") }.take(ContactCards.MAX_RELAYS)
            // The name on the card is the one the account carries, if any:
            // a room's name is the room's, not the person's.
            val name = _start.value.account?.profile?.name ?: accountSession?.account?.displayName
            val content = ContactCardBuilder.content(rz = rz, eph = eph, relays = relays, name = name?.takeIf { it.isNotBlank() })
            primary.signer.sign(ContactCards.KIND, at, ContactCardBuilder.tags(at + CARD_TTL_SECONDS), content)
        } catch (e: SignerException) {
            return@launch note(e.message ?: "Your signer did not sign the card.")
        } catch (e: RoomStorageException) {
            return@launch note(e.message ?: "Contacts are unavailable.")
        } catch (e: IllegalArgumentException) {
            return@launch note(e.message ?: "This room's relays cannot go on a card.")
        }
        // The signer returned an event; the reader says whether it is still the card.
        val link = ContactCardBuilder.link(selectedWebApp.joinBase, event)
        val read = ContactCards.read(link, at)
        if (read !is CardResult.Ok || read.card.p != primary.participant) {
            return@launch note("Your signer returned something that is not your card.")
        }
        _room.update { it.copy(myCard = link) }
    }

    fun dismissMyCard() {
        _room.update { it.copy(myCard = null) }
    }

    /** The contact book read into People: local storage only, nothing fetched. */
    fun refreshContactCards() = act { refreshContacts() }

    /**
     * The signed-in account's own card, made from People where no room is
     * open: signed by the account's signer, with the account's secure read
     * relays on it instead of a room's. Seven days, no box, as [showMyCard].
     */
    fun showAccountCard() = viewModelScope.launch(Dispatchers.Default) {
        val signer = accountSigner ?: return@launch _start.update { it.copy(contactCardStatus = "Sign in with Nostr to make your card.") }
        val at = epochSeconds()
        val event = try {
            val rz = Schnorr.publicKeyHex(contacts.rendezvousSecret())
            val eph = Schnorr.publicKeyHex(Entropy.bytes(32))
            val relays = parseRelays(_start.value.relays).filter { it.startsWith("wss://") }.take(ContactCards.MAX_RELAYS)
            val name = _start.value.account?.profile?.name ?: accountSession?.account?.displayName
            val content = ContactCardBuilder.content(rz = rz, eph = eph, relays = relays, name = name?.takeIf { it.isNotBlank() })
            signer.sign(ContactCards.KIND, at, ContactCardBuilder.tags(at + CARD_TTL_SECONDS), content)
        } catch (e: SignerException) {
            return@launch _start.update { it.copy(contactCardStatus = e.message ?: "Your signer did not sign the card.") }
        } catch (e: RoomStorageException) {
            return@launch _start.update { it.copy(contactCardStatus = e.message ?: "Contacts are unavailable.") }
        } catch (e: IllegalArgumentException) {
            return@launch _start.update { it.copy(contactCardStatus = e.message ?: "Your relays cannot go on a card.") }
        }
        val link = ContactCardBuilder.link(selectedWebApp.joinBase, event)
        val read = ContactCards.read(link, at)
        if (read !is CardResult.Ok || read.card.p != signer.pubkey) {
            return@launch _start.update { it.copy(contactCardStatus = "Your signer returned something that is not your card.") }
        }
        _start.update { it.copy(myAccountCard = link) }
    }

    fun dismissAccountCard() { _start.update { it.copy(myAccountCard = null, contactCardStatus = null) } }

    // --- People: the follow list and its names --------------------------------

    /**
     * Who this account may open a private chat with, through People's Message,
     * Voice and Video and the private inbox's sends: a Signet-granted contact,
     * or anyone the account follows on Nostr (owner's rule, 19 October 2026).
     * Blocked in Signet always wins. The follow list counts once People has
     * looked it up, and never while public profiles are switched off (it is
     * forgotten then). Incoming invitations are not gated here: the inbox
     * already accepts any sender Signet has not blocked.
     */
    private fun mayReachContact(directory: SignetContactDirectory, peer: String): Boolean =
        !blockedFor(directory, peer) && (directory.allowed(peer) || peer in followSet)

    /** The signed-in account's follows, for People and [mayReachContact]; memory only. */
    @Volatile private var followSet: Set<String> = emptySet()
    private var followsLookup: Job? = null
    private val peopleProfileGate = Any()
    private var peopleProfileLifetime = SupervisorJob(viewModelScope.coroutineContext[Job])
    /** Reservations bound retries and prevent two visible lists asking for the same key. */
    private val peopleProfilesAsked = mutableMapOf<String, Long>()

    private fun reservePeopleProfiles(keys: List<String>, limit: Int): List<String> = synchronized(peopleProfileGate) {
        val now = android.os.SystemClock.elapsedRealtime()
        peopleProfilesAsked.entries.removeAll { now - it.value >= 10 * 60_000L }
        keys.distinct().filter { it !in peopleProfilesAsked }.take(limit).also { wanted ->
            wanted.forEach { peopleProfilesAsked[it] = now }
        }
    }

    /** Forgets the follow list and its profiles: another account, a sign-out, or public profiles switched off. */
    private fun forgetFollows() {
        followsLookup?.cancel(); followsLookup = null
        followSet = emptySet()
        synchronized(peopleProfileGate) {
            peopleProfileLifetime.cancel()
            peopleProfileLifetime = SupervisorJob(viewModelScope.coroutineContext[Job])
            peopleProfilesAsked.clear()
        }
        _start.update { it.copy(follows = null, followsLoading = false, followsError = null, followProfiles = emptyMap()) }
        contactInbox?.repaint()
    }

    /**
     * Looks up the account's public follow list (kind 3, newest wins), once
     * per account unless [again], over the public-profile relays and behind
     * the same switch as every public-profile lookup. Never while a Tor-only
     * room is open. Read-only; nothing is ever written to it.
     */
    fun lookUpFollows(again: Boolean = false) {
        val state = _start.value
        val account = state.account?.pubkey ?: return
        if (!networkPolicy.allowsNostr || !state.publicProfiles || anonymousRoom) return
        if (followsLookup?.isActive == true && !again) return
        // Known already: only the names still missing, if an earlier pass was cut short.
        state.follows?.takeIf { !again }?.let { known ->
            followsLookup = viewModelScope.launch(Dispatchers.IO) { lookUpFollowNames(account, known) }
            return
        }
        followsLookup?.cancel()
        _start.update { it.copy(followsLoading = true, followsError = null) }
        followsLookup = viewModelScope.launch(Dispatchers.IO) {
            var found: List<String>? = null
            var reached = false
            try {
                RoomRouteTransitions.stable {
                    if (_start.value.account?.pubkey != account || !_start.value.publicProfiles || anonymousRoom) return@stable
                    val pool = RelayPool(PROFILE_RELAYS, ordinaryRelaySockets(), CoroutineScope(currentCoroutineContext()), writeRelays = emptySet())
                    try {
                        pool.start()
                        val events = runCatching { pool.queryAvailable(listOf(Filter(kinds = listOf(3), authors = listOf(account), limit = 4)), 10_000) }.getOrNull()
                        if (events != null) { reached = true; found = dev.forgesworn.kithmoot.account.newestFollowList(events, account, epochSeconds()) }
                    } finally { pool.stop() }
                }
            } finally {
                withContext(NonCancellable) {
                    val current = _start.value.account?.pubkey == account && _start.value.publicProfiles
                    if (current && reached) followSet = (found ?: emptyList()).toSet()
                    _start.update { s ->
                        when {
                            !current -> s.copy(followsLoading = false)
                            reached -> s.copy(followsLoading = false, follows = found ?: emptyList(), followsError = null)
                            else -> s.copy(followsLoading = false, followsError = "The people you follow could not be looked up.")
                        }
                    }
                    if (current && reached) contactInbox?.repaint()
                }
            }
            // Then names for the whole list, so Following reads A to Z. The list
            // is public already, so asking for its profiles tells the relays
            // nothing new; still only behind the public-profile switch.
            if (reached) found?.let { lookUpFollowNames(account, it) }
        }
    }

    /** Gradual background batches, prioritising people with an invitation waiting. */
    private suspend fun lookUpFollowNames(account: String, follows: List<String>) {
        val inviters = _start.value.contactInbox.invitations.map { it.sender }.toSet()
        for (batch in dev.forgesworn.kithmoot.account.followNameOrder(follows, inviters).chunked(FOLLOW_NAME_BATCH)) {
            if (_start.value.account?.pubkey != account || !_start.value.publicProfiles) return
            val wanted = reservePeopleProfiles(batch, FOLLOW_NAME_BATCH)
            if (wanted.isNotEmpty()) fetchPeopleProfiles(account, wanted)
        }
    }

    /** Local verified cache first; bounded streaming retries for missing/stale metadata.
     * The read-only subscription also reaches relays that connect after the first EOSE. */
    private suspend fun fetchPeopleProfiles(account: String, keys: List<String>) {
        val token = networkPolicy.token()
        val lifetime = synchronized(peopleProfileGate) { peopleProfileLifetime }
        fun current() = lifetime.isActive && networkPolicy.current(token) &&
            _start.value.account?.pubkey == account && _start.value.publicProfiles && !anonymousRoom
        if (!current()) return
        networkPolicy.guardJob(token, currentCoroutineContext()[Job]!!)
        val pool = RelayPool(PROFILE_RELAYS, ordinaryRelaySockets(), CoroutineScope(currentCoroutineContext()), writeRelays = emptySet())
        var started = false
        try {
            loadPeopleProfiles(keys, PeopleProfileCache.onDevice(getApplication(), account), ::current,
                subscribe = { authors -> kotlinx.coroutines.flow.flow {
                    // Release the route gate between attempts, including the
                    // retry pause, so gradual lookup cannot monopolise it.
                    RoomRouteTransitions.stable {
                        if (current()) {
                            if (!started) { pool.start(); started = true }
                            emitAll(pool.subscribe(listOf(Filter(kinds = listOf(0), authors = authors, limit = authors.size * 2))))
                        }
                    }
                } }, now = ::epochSeconds,
            ) { profiles ->
                _start.update { state -> if (!current() || state.account?.pubkey != account || !state.publicProfiles) state
                    else state.copy(followProfiles = mergedPeopleProfiles(state.followProfiles, profiles, MAX_PEOPLE_PROFILES)) }
            }
        } finally { if (started) pool.stop() }
    }

    /** Visible contacts are restored/refreshed in small batches, with a ten-minute
     * retry cooldown after bounded misses. Public-profile and account-network
     * choices gate both cached display and networking. */
    fun lookUpPeopleProfiles(keys: List<String>) {
        val state = _start.value
        val account = state.account?.pubkey ?: return
        if (!networkPolicy.allowsNostr || !state.publicProfiles || anonymousRoom) return
        synchronized(peopleProfileGate) {
            // A message request's sender is never asked about until the account has replied (P6),
            // whichever list or thread asks.
            val requests = dev.forgesworn.kithmoot.ui.start.peopleSections(state).messages.filter { it.request }.mapTo(HashSet()) { it.pubkey }
            val wanted = reservePeopleProfiles(keys.filter { it !in requests }, PEOPLE_PROFILE_BATCH)
            if (wanted.isEmpty()) return
            viewModelScope.launch(Dispatchers.IO + peopleProfileLifetime) { fetchPeopleProfiles(account, wanted) }
        }
    }


    /** A real construction regression can await the first policy pass without
     * sleeps or swallowing failures from the observer coroutine. */
    private val initialNetworkPolicyObservation = kotlinx.coroutines.CompletableDeferred<Unit>()
    internal suspend fun awaitInitialNetworkPolicyObservation() = initialNetworkPolicyObservation.await()

    // Keep startup after ALL property initializers. This includes the follow/profile
    // sets, contact decorations, restore job owner and teardown/destructor state.
    init { startModelObservers() }


}

internal fun epochSeconds(): Long = System.currentTimeMillis() / 1000

/**
 * Whether a bookmark tombstone from the account wipes a room this phone holds:
 * only a self-destructing one, which another of the person's devices has
 * tidied away. Removing any other room from the account removes only its
 * bookmark, as it always has.
 */
internal fun wipesOnBookmarkTombstone(saved: SavedRoom?): Boolean = saved?.destruct == true

/** Accepts a list separated by newlines, commas or spaces, and keeps only websocket URLs. */
/** The hand-marked circle boxes, normalised as `ContactBook.normalise` does, so a
 *  typed URL and a room's relay compare equal. Lines that are not relay URLs are ignored. */
internal fun circleMarks(text: String): Set<String> =
    parseRelays(text).mapNotNull(ContactBook::normalise).toSet()

internal fun parseRelays(text: String): List<String> = text
    .split('\n', ',', ' ', '\t')
    .map { it.trim() }
    .filter { it.startsWith("ws://") || it.startsWith("wss://") }
    .distinct()

/** The quiet state as the saved room keeps it. */
internal fun quietStateToJson(state: QuietTransport.QuietState): JsonObject = buildJsonObject {
    put("used", buildJsonObject {
        for ((member, u) in state.used) put(member, buildJsonObject { put("epoch", u.epoch); put("counters", buildJsonArray { for (c in u.counters) add(JsonPrimitive(c)) }) })
    })
    put("queued", buildJsonArray { for (e in state.queued) add(e.toJson()) })
    put("boxPending", buildJsonArray { for (id in state.boxPending.sorted()) add(JsonPrimitive(id)) })
    state.keyFingerprint?.let { put("keyFingerprint", it) }
    if (state.offeredThroughSlot >= 0) put("offeredThroughSlot", state.offeredThroughSlot)
}

internal fun quietStateFromJson(json: JsonObject): QuietTransport.QuietState? = runCatching {
    val used = (json["used"] as? JsonObject)?.mapValues { (_, v) ->
        val o = v.jsonObject
        QuietKeys.UsedCounters(o.getValue("epoch").jsonPrimitive.long, o.getValue("counters").jsonArray.map { it.jsonPrimitive.int }.toSet())
    } ?: emptyMap()
    val queued = (json["queued"] as? JsonArray)?.map { NostrEvent.fromJson(it.jsonObject) } ?: emptyList()
    require(queued.size <= QuietTransport.MAX_PENDING && queued.map { it.id }.distinct().size == queued.size)
    val retainedIds = queued.mapTo(mutableSetOf()) { it.id }
    val boxPending = json["boxPending"]?.jsonArray?.map {
        it.jsonPrimitive.also { value -> require(value.isString) }.content
    } ?: emptyList()
    require(boxPending.size <= QuietTransport.MAX_PENDING && boxPending.distinct().size == boxPending.size)
    require(boxPending.all { it.matches(Regex("[0-9a-f]{64}")) && it in retainedIds })
    val keyFingerprint = json["keyFingerprint"]?.jsonPrimitive?.content
    require(keyFingerprint == null || keyFingerprint.matches(Regex("[0-9a-f]{64}")))
    val offeredThroughSlot = json["offeredThroughSlot"]?.jsonPrimitive?.also { require(!it.isString) }?.long ?: -1L
    require(offeredThroughSlot >= -1)
    QuietTransport.QuietState(used, queued, boxPending.toSet(), keyFingerprint, offeredThroughSlot)
}.getOrNull()

/** What the room screen says about the room's current call. */
data class CallSummary(val starter: String?, val people: Int, val since: Long, val participants: List<String> = emptyList())
