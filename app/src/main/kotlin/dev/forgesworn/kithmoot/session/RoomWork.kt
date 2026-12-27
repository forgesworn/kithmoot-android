package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.DisplayName
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.ROOM_RELAYS_REPOST_SECONDS
import dev.forgesworn.kithmoot.protocol.RoomNameBook
import dev.forgesworn.kithmoot.protocol.RoomNameRecord
import dev.forgesworn.kithmoot.protocol.LogoImage
import dev.forgesworn.kithmoot.protocol.RoomLogoBook
import dev.forgesworn.kithmoot.protocol.RoomLogoPayload
import dev.forgesworn.kithmoot.protocol.RoomLogoRecord
import dev.forgesworn.kithmoot.protocol.encodeRoomLogoOp
import dev.forgesworn.kithmoot.protocol.roomLogoFromMessage
import dev.forgesworn.kithmoot.protocol.roomLogoOp
import dev.forgesworn.kithmoot.protocol.carryRoomNameOp
import dev.forgesworn.kithmoot.protocol.encodeRoomNameOp
import dev.forgesworn.kithmoot.protocol.renameRoomOp
import dev.forgesworn.kithmoot.protocol.roomNameFromMessage
import dev.forgesworn.kithmoot.protocol.RoomPolicy
import dev.forgesworn.kithmoot.protocol.RoomRelaysRecord
import dev.forgesworn.kithmoot.protocol.decodeRoomRelaysOp
import dev.forgesworn.kithmoot.protocol.encodeRoomRelaysOp
import dev.forgesworn.kithmoot.protocol.ROOM_STORAGE_REPOST_SECONDS
import dev.forgesworn.kithmoot.protocol.RoomStorageRecord
import dev.forgesworn.kithmoot.protocol.adoptRoomStorage
import dev.forgesworn.kithmoot.protocol.decodeRoomStorageOp
import dev.forgesworn.kithmoot.protocol.encodeRoomStorageOp
import dev.forgesworn.kithmoot.protocol.roomStorageFromOp
import dev.forgesworn.kithmoot.protocol.encodeHandOp
import dev.forgesworn.kithmoot.protocol.encodeMeetingOp
import dev.forgesworn.kithmoot.protocol.signAudioMeeting
import dev.forgesworn.kithmoot.protocol.MEETING_REPOST_SECONDS
import dev.forgesworn.kithmoot.protocol.MeetingPolicy
import dev.forgesworn.kithmoot.protocol.SignedMeetingPolicy
import dev.forgesworn.kithmoot.protocol.signMeetingPolicy
import dev.forgesworn.kithmoot.protocol.RECORDING_REPOST_SECONDS
import dev.forgesworn.kithmoot.protocol.RecordingNotice
import dev.forgesworn.kithmoot.protocol.LiveRecordingState
import dev.forgesworn.kithmoot.protocol.RecordingCaptureNotice
import dev.forgesworn.kithmoot.protocol.SignedRecordingNotice
import dev.forgesworn.kithmoot.protocol.SignedRecordingCaptureNotice
import dev.forgesworn.kithmoot.protocol.signRecordingNotice
import dev.forgesworn.kithmoot.protocol.signRecordingCaptureNotice
import dev.forgesworn.kithmoot.protocol.decodeRecordingOp
import dev.forgesworn.kithmoot.protocol.encodeRecordingOp
import dev.forgesworn.kithmoot.protocol.encodeRecordingCaptureOp
import dev.forgesworn.kithmoot.protocol.withMeetingMode
import dev.forgesworn.kithmoot.protocol.withSpeaker
import dev.forgesworn.kithmoot.protocol.verifyRoomRelays
import dev.forgesworn.kithmoot.protocol.verifyAdmins
import dev.forgesworn.kithmoot.protocol.verifyDeviceCredential
import dev.forgesworn.kithmoot.protocol.CredentialCheck
import dev.forgesworn.kithmoot.protocol.CALL_STUDIO_CHANNEL
import dev.forgesworn.kithmoot.protocol.CallStudioControl
import dev.forgesworn.kithmoot.protocol.CallStudioMixChange
import dev.forgesworn.kithmoot.protocol.CallStudioMixScope
import dev.forgesworn.kithmoot.protocol.CallStudioRole
import dev.forgesworn.kithmoot.protocol.CallStudioRolePolicy
import dev.forgesworn.kithmoot.protocol.ModeratorEndorsements
import dev.forgesworn.kithmoot.protocol.signCallStudioRolePolicy
import dev.forgesworn.kithmoot.protocol.CallStudioStageRequest
import dev.forgesworn.kithmoot.protocol.decodeCallStudioMixChange
import dev.forgesworn.kithmoot.protocol.decodeCallStudioRolePolicy
import dev.forgesworn.kithmoot.protocol.decodeCallStudioStageRequest
import dev.forgesworn.kithmoot.protocol.encodeCallStudioMixChange
import dev.forgesworn.kithmoot.protocol.encodeCallStudioRolePolicy
import dev.forgesworn.kithmoot.protocol.encodeCallStudioStageRequest
import dev.forgesworn.kithmoot.protocol.permitsMix
import dev.forgesworn.kithmoot.protocol.signInitialCallStudioRolePolicy
import dev.forgesworn.kithmoot.protocol.verifyCallStudioRolePolicy
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import dev.forgesworn.kithmoot.relay.StoredHistoryUnavailableException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

data class AvailableAssignmentAction(val owner:String,val agentName:String,val definition:JsonObject) {
    val id get()=definition.assignmentText("id")!!
    val label get()=definition.assignmentText("label")!!
    val description get()=definition.assignmentText("description")!!
}

/** The keeper's signed word on its door, and when this device last heard it said. */
data class KeeperDoor(val state: dev.forgesworn.kithmoot.protocol.AskFirstState, val heardAt: Long)

data class RoomAgentOffer(val host: String, val hostName: String, val id: String, val name: String, val running: Boolean)

private val agentId = Regex("[a-z0-9][a-z0-9_-]{0,31}")

/** Who heard the owner ask for more relays: anybody reading the room's own
 *  relays, only somebody reading another this phone uses, or nobody. */
enum class RoomRelaysAsked { EVERYONE, SOME, NOBODY }

/** Discovery describes capabilities. The signed assignment and executor enforce authority. */
class RoomWork(
    private val roomId:String,private val roomKey:ByteArray,private val identity:RoomIdentity,
    private val transport:RoomTransport,storage:AssignmentStorage,private val scope:CoroutineScope,
    private val policy:RoomPolicy?=null,private val now:()->Long={System.currentTimeMillis()/1000},
    initialTrafficRoomId:String=roomId,initialTrafficRoomKey:ByteArray=roomKey,
    /** The inviter pinned in this room's link: the only key whose `relays`
     *  op a device believes. Null (a legacy link, or none pinned) simply
     *  means this room never adopts one. */
    private val authority:String?=null,
    /** The newest `relays` record this device already holds for the room,
     *  read from its saved copy at open. Reposted once, if stale, after the
     *  control log has loaded; superseded the moment a newer one arrives. */
    initialRoomRelays:RoomRelaysRecord?=null,
    /** A `relays` record has verified against [authority] and outranks
     *  anything this device held before. The caller adopts it: unions the
     *  relays into the live connection and the saved room, and tells the
     *  room. Never called for a record this device already holds or an
     *  older one. */
    private val onRoomRelays:(RoomRelaysRecord,Long)->Unit={_,_->},
    /** The room's group storage list this device already holds (S5), read
     *  from its saved copy at open: reposted once if stale, like `relays`. */
    initialRoomStorage:RoomStorageRecord?=null,
    /** A `storage` op verified against [authority] changed what this device
     *  holds. The caller keeps it with the saved room and follows it. */
    private val onRoomStorage:(RoomStorageRecord,Long)->Unit={_,_->},
    /** A `storage-grant` op: the keeper-signed event, whole, for the
     *  caller's `GrantReceiver`, which checks it. Believed whoever sent it. */
    private val onStorageGrant:(JsonElement)->Unit={},
    /** A conference room's end: every control and assignment event carries it as its NIP-40 expiration. */
    private val ends:Long?=null,
    /** The epoch [initialTrafficRoomId] belongs to: every rename read is
     *  filed under the epoch whose control log carried it. */
    initialEpoch:Int=0,
    /** The rename this device accepted before and kept with the saved room,
     *  so it counts toward the name, and is posted again, after every copy
     *  in the log has gone. */
    initialRoomName:RoomNameRecord?=null,
    /** The name this device gave a room it keeps on a KithMoot node, or the
     *  account's room list gave it, which nobody else has: a node link
     *  carries no name. Posted once, as a carried copy, when the scheduled
     *  carry finds no name in the room at all; with it, for a room made on the
     *  node, that carry comes a few seconds after opening rather than a
     *  minute. See `nodeRoomFirstName`. */
    private val firstName:RoomNameRecord?=null,
    /** When the authority rekeyed the room into an epoch, unix seconds: the
     *  signed `created_at` of that rekey, if this device holds it. A rename
     *  read under an epoch the room has left counts only up to the rekey out
     *  of it, plus the clock-skew grace. See `RoomNameBook`. */
    private val rekeyedAt:(Int)->Long?={null},
    /** The room's shared name changed. Called with the newest rename that
     *  counts, whether read, carried or made here. */
    private val onRoomName:(RoomNameRecord)->Unit={},
    /** A rename that is not a carried copy was read for the first time,
     *  whether or not it won: what the chat shows as "<who> renamed the
     *  room". Once per rename id. */
    private val onRename:(RoomNameRecord)->Unit={},
    /** Milliseconds, for a rename's `at`. */
    private val nowMs:()->Long={System.currentTimeMillis()},
    /** Meeting mode or a recording started or stopped, read as it happened. */
    onMeetingNews:(MeetingNews)->Unit={},
    /** The secret half of [authority], when this device made the room and
     *  so may run it as a meeting. Null everywhere else. */
    private val authoritySecretKey:ByteArray?=null,
    private val recordingStops:RecordingStopJournal?=null,
    initialRoomLogo:RoomLogoRecord?=null,
    /** Preserve the epoch a cached logo was accepted under. */
    initialRoomLogoEpoch:Int?=null,
    private val onRoomLogo:(RoomLogoRecord?,Int)->Unit={_,_->},
    /** Quiet call warnings use live presence with a real relay ACK. Null
     * retains the legacy control route for rooms whose chat is not quiet. */
    private val liveRecordingPublisher:(suspend (LiveRecordingState,()->Boolean)->Boolean)?=null,
    private val participantRecordingPublisher:(suspend (LiveRecordingState,()->Boolean)->Boolean)?=null,
    private val participantRecordingCall:()->String?={null},
    private val participantRecordingCompatible:()->Boolean={false},
    private val nodeRoom:dev.forgesworn.kithmoot.protocol.NodeRoomRecord?=null,
    private val onNodeDestination:(JsonObject)->Unit={},
    private val onNodeGrant:(JsonObject)->Unit={},
    private val stageCall: () -> String? = { null },
    private val stageParticipants: (() -> List<Participant>)? = null,
    private val legacyInvitationRoom: Boolean = false,
) {
    init {
        nodeRoom?.let { require(it.room==roomId&&it.authority==authority&&it.endsAt==ends)
            require((transport as? dev.forgesworn.kithmoot.node.NodeRoomTransport)?.boundTo(it,identity.devicePubkey)==true ||
                it.existing!=null && policy?.quiet==true && (transport as? QuietTransport)?.boundNode(it,identity.devicePubkey)==true)
            if(it.existing==null)require(initialRoomRelays==null) }
    }
    private fun signingEnd():Long?=if(nodeRoom==null||nodeRoom.existing!=null)ends else minOf(now()+dev.forgesworn.kithmoot.protocol.NODE_HORIZON_SECONDS,ends?:Long.MAX_VALUE)
    private val nodeMigrationFrames=dev.forgesworn.kithmoot.protocol.NodeMigrationFrameReceiver()
    /** Announce one root-signed destination through the existing encrypted
     * control stream. Quiet rooms keep their normal cadence and carriers. */
    internal suspend fun announceNodeDestination(node:dev.forgesworn.kithmoot.protocol.NodeRoomRecord,allowed:()->Boolean) {
        require(nodeRoom==null&&node.existing!=null&&node.room==roomId&&node.authority==authority)
        val direct=buildJsonObject {put("op","node");put("event",node.wire)}.toString()
        val bodies=if(direct.length<=dev.forgesworn.kithmoot.session.MAX_CHAT_TEXT_LENGTH)listOf(direct)
            else dev.forgesworn.kithmoot.protocol.NodeMigrationFrames.encode(node.wire).map {it.toJson().toString()}
        for(body in bodies) {
            check(allowed()&&!closed)
            val generation=transport.publicationGeneration()
            val (id,key)=synchronized(recordingTrafficLock) {trafficRoomId to trafficRoomKey}
            val sentAt=now()
            require(verifyDeviceCredential(identity.credential,roomId,sentAt) is CredentialCheck.Valid)
            val event=encodeChatEvent(body,identity.participant,identity.credential,id,key,identity.deviceSecretKey,sentAt,
                channel="control",credentialRoomId=roomId,roomEnds=signingEnd())
            check(transport.publishConfirmedGuarded(event,generation,{allowed()&&!closed&&trafficRoomId==id},
                transport.guardedConfirmationTimeoutMs(event.kind))) {"The room relays have not confirmed the destination"}
        }
    }

    private val recordingTrafficLock=Any()
    @Volatile private var trafficRoomId=initialTrafficRoomId
    @Volatile private var trafficRoomKey=initialTrafficRoomKey.copyOf()
    /** The room's meeting policy, recording notice and raised hands, all
     *  read from this control channel and believed on [authority]'s
     *  signature, as the relay list is. */
    val meeting=RoomMeeting(roomId,authority,now,onMeetingNews)
    val journal=AssignmentJournal(roomId,roomKey,identity,transport,storage,scope,policy,now=now,
        initialTrafficRoomId=initialTrafficRoomId,initialTrafficRoomKey=initialTrafficRoomKey,ends=ends,expirationDeadline=::signingEnd)
    private val mutableActions=MutableStateFlow<List<AvailableAssignmentAction>>(emptyList())
    val actions=mutableActions.asStateFlow()
    private val mutableError=MutableStateFlow<String?>(null)
    val error=mutableError.asStateFlow()
    private data class Catalogue(val sentAt: Long, val actions: List<AvailableAssignmentAction>, val agents: List<RoomAgentOffer>)
    private val catalogues = linkedMapOf<String, Catalogue>()
    private val mutableAgentOffers = MutableStateFlow<List<RoomAgentOffer>>(emptyList())
    val agentOffers = mutableAgentOffers.asStateFlow()
    private var collector:Job?=null
    private var studioCollector: Job? = null
    private val mutableStudioRoles = MutableStateFlow<CallStudioRolePolicy?>(null)
    val studioRoles = mutableStudioRoles.asStateFlow()
    private val mutableStudioEdits = MutableStateFlow<List<ReceivedMixEdit>>(emptyList())
    internal val studioEdits = mutableStudioEdits.asStateFlow()
    private val stageMutex = Mutex()
    private val mixMutex = Mutex()
    private val seenStageRequests = linkedSetOf<String>()
    private var liveRecordingCollector:Job?=null
    private var participantRecordingCollector:Job?=null
    fun followParticipantRecordings(source:StateFlow<Map<String,ReceivedLiveRecording>>) {
        check(!closed) {"This room has closed"}
        participantRecordingCollector?.cancel()
        participantRecordingCollector=scope.launch {
            source.collect { received -> if(!closed)received.values.forEach { receiveLiveRecording(it) } }
        }
    }
    fun followLiveRecording(source:kotlinx.coroutines.flow.StateFlow<ReceivedLiveRecording?>) {
        check(!closed) {"This room has closed"}
        liveRecordingCollector?.cancel()
        liveRecordingCollector=scope.launch {
            source.collect { received -> if(received!=null&&!closed)receiveLiveRecording(received) }
        }
    }
    /** Consent reads accepted session snapshots directly, without waiting for
     * UI or warning collectors. Only this work's original room is eligible. */
    internal fun recordingSnapshot(live:RoomSession):MeetingSnapshot? {
        if(closed || live.room.roomId!=roomId)return null
        live.liveRecording.value?.let(::receiveLiveRecording)
        live.participantRecordings.value.values.forEach { receiveLiveRecording(it) }
        return if(closed)null else meeting.state.value
    }
    private val discoveryMutex=Mutex()
    @Volatile private var closed=false
    // Room relays: kept in memory only, the way the web client keeps them -
    // a fresh visit starts with no view of how recently the log carried the
    // record, so a copy that scrolled out of a newcomer's history window
    // gets reposted rather than assumed still there.
    @Volatile private var knownRoomRelays:RoomRelaysRecord?=initialRoomRelays
    @Volatile private var roomRelaysSeenAt:Long=0L
    @Volatile private var repostedRoomRelays=false
    @Volatile private var knownRoomStorage:RoomStorageRecord?=initialRoomStorage
    @Volatile private var roomStorageSeenAt:Long=0L
    @Volatile private var repostedRoomStorage=false
    // The room's shared name: every rename read, by the epoch it was read
    // under. Mirrors `followRoomName` in the web client's src/room-name.ts.
    @Volatile private var trafficEpoch=initialEpoch
    private var invitationAdminsAt = Long.MIN_VALUE
    private val mutableInvitationCloseKeeper = MutableStateFlow<String?>(null)
    internal val invitationCloseKeeper = mutableInvitationCloseKeeper.asStateFlow()
    private val mutableRoomKeeper = MutableStateFlow<String?>(null)
    /** The keeper whose signed admin list this room carries, for every member: a keeper room. */
    internal val roomKeeper = mutableRoomKeeper.asStateFlow()
    private val mutableKeeperDoor = MutableStateFlow<KeeperDoor?>(null)
    internal val keeperDoor = mutableKeeperDoor.asStateFlow()
    private val mutableKeeperLink = MutableStateFlow<dev.forgesworn.kithmoot.protocol.SignedRoomLink?>(null)
    internal val keeperLink = mutableKeeperLink.asStateFlow()
    private val mutableKeeperRunning = MutableStateFlow(false)
    /**
     * The room's keeper is plainly running at this key: its signed admin list, or its answer to
     * `catalogue?`, was heard here. Every keeper that asks first says its door with both, so one
     * that is running here and has never said it ([keeperDoor] still null) needs an update. A
     * keeper not heard at this key yet says nothing either way.
     */
    internal val keeperRunning = mutableKeeperRunning.asStateFlow()
    private val mutableKeeperAdmin = MutableStateFlow(false)
    internal val keeperAdmin = mutableKeeperAdmin.asStateFlow()
    private val mutableKnocks = MutableStateFlow<List<dev.forgesworn.kithmoot.protocol.KeeperKnock>>(emptyList())
    /** Somebody knocking on the keeper's link, while this person is one of its admins and
     *  nobody has answered: the keeper's own cards, newest last, each until it expires. */
    internal val knocks = mutableKnocks.asStateFlow()
    // What the room's keeper asks first about. Not an epoch's: a rekey keeps it all.
    private val keeperAdmins = HashSet<String>()
    private class HeardKnock(val knock: dev.forgesworn.kithmoot.protocol.KeeperKnock, val from: String)
    private val heardKnocks = linkedMapOf<String, HeardKnock>()
    private val answeredKnocks = linkedSetOf<String>()
    private var knockExpiry: Job? = null

    /** The signed `ask-first-state`: any member may repost it, only the authority's
     *  signature counts, the highest version wins, and the same one said again later says
     *  when the keeper last said it. Not epoch-scoped. */
    private fun receiveAskFirstState(message: ChatMessage) {
        val pinned = authority ?: return
        if (nodeRoom != null || message.sentAt > now() + 5) return
        val signed = dev.forgesworn.kithmoot.protocol.decodeAskFirstStateOp(message.body) ?: return
        if (!dev.forgesworn.kithmoot.protocol.verifyAskFirstState(roomId, signed.state, signed.sig, pinned)) return
        synchronized(recordingTrafficLock) {
            if (closed) return
            val held = mutableKeeperDoor.value
            // An equal version is taken, as the keeper's own reader takes it, unless it is older news.
            if (held != null && (held.state.version > signed.state.version ||
                    held.state.version == signed.state.version && held.heardAt >= message.sentAt)) return
            mutableKeeperDoor.value = KeeperDoor(signed.state, message.sentAt)
        }
    }

    /** The signed `link`: the room's link is now the keeper's version 8 one. Believed as the
     *  door state is; only a higher version replaces one held. */
    private fun receiveRoomLink(message: ChatMessage) {
        val pinned = authority ?: return
        if (nodeRoom != null || message.sentAt > now() + 5) return
        val signed = dev.forgesworn.kithmoot.protocol.decodeRoomLinkOp(message.body) ?: return
        if (!dev.forgesworn.kithmoot.protocol.verifyRoomLink(roomId, signed.version, signed.rotatedAt, signed.bearer, signed.sig, pinned)) return
        synchronized(recordingTrafficLock) {
            if (closed) return
            val held = mutableKeeperLink.value
            if (held != null && held.version >= signed.version) return
            mutableKeeperLink.value = signed
        }
    }

    private fun receiveKnock(message: ChatMessage) {
        if (nodeRoom != null || authority == null) return
        val knock = dev.forgesworn.kithmoot.protocol.decodeKeeperKnock(message.body) ?: return
        synchronized(recordingTrafficLock) {
            if (closed || knock.id in heardKnocks) return
            heardKnocks[knock.id] = HeardKnock(knock, message.participant.lowercase())
            while (heardKnocks.size > 32) heardKnocks.remove(heardKnocks.keys.first())
        }
        showKnocks()
    }

    /** An `approval` from the keeper or one of its admins answers the card for everybody. */
    private fun receiveApproval(message: ChatMessage) {
        val (id, _) = dev.forgesworn.kithmoot.protocol.decodeApprovalOp(message.body) ?: return
        if (!id.startsWith(dev.forgesworn.kithmoot.protocol.KNOCK_ID_PREFIX)) return
        val by = message.participant.lowercase()
        synchronized(recordingTrafficLock) {
            if (closed || (by !in keeperAdmins && by != mutableRoomKeeper.value)) return
            answered(id)
        }
        showKnocks()
    }

    private fun answered(id: String) {
        answeredKnocks += id
        while (answeredKnocks.size > 128) answeredKnocks.remove(answeredKnocks.first())
    }

    private fun showKnocks() {
        val shown: List<dev.forgesworn.kithmoot.protocol.KeeperKnock>
        synchronized(recordingTrafficLock) {
            val keeper = mutableRoomKeeper.value
            val at = now()
            shown = if (closed || keeper == null || !mutableKeeperAdmin.value) emptyList() else heardKnocks.values
                .filter { it.from == keeper && it.knock.id !in answeredKnocks && it.knock.expiresAt > at }
                .map { it.knock }
            mutableKnocks.value = shown
            knockExpiry?.cancel()
            knockExpiry = shown.minOfOrNull { it.expiresAt }?.let { next ->
                scope.launch { delay((next - at).coerceAtLeast(0) * 1000 + 1); showKnocks() }
            }
        }
    }

    /** Send [id]'s answer to the keeper, which takes the first answer from an admin. */
    internal suspend fun answerKnock(id: String, letIn: Boolean) {
        check(knocks.value.any { it.id == id }) { "Somebody else already answered, or the request ran out." }
        val verdict = if (letIn) dev.forgesworn.kithmoot.protocol.KNOCK_LET_IN else dev.forgesworn.kithmoot.protocol.KNOCK_NOT_NOW
        sendGuardedControl(dev.forgesworn.kithmoot.protocol.encodeApprovalOp(id, verdict),
            { knocks.value.any { it.id == id } }, "No relay took your answer. Try again.")
        synchronized(recordingTrafficLock) { answered(id) }
        showKnocks()
    }

    /** Ask the room's keeper to start, or stop, asking before letting people in. Only an
     *  admin it announced may; the keeper says what it did in its signed state. Returns when
     *  the request went, unix seconds. */
    internal suspend fun requestAskFirst(on: Boolean): Long {
        check(roomKeeper.value != null) { "This room's keeper isn't here. Wait for it to come back, then try again." }
        check(keeperAdmin.value) { "Only this room's admins can change this." }
        return sendGuardedControl(dev.forgesworn.kithmoot.protocol.encodeAskFirstOp(on),
            { roomKeeper.value != null && keeperAdmin.value }, "No relay took the request. Check your connection, then try again.")
    }

    /** The maker's signed word on its room's link or door, confirmed by a relay; unix seconds sent. */
    internal suspend fun sendRoomControl(body: String): Long =
        sendGuardedControl(body, { true }, "No relay took the change. Check your connection, then try again.")

    /** A control message only while [stillWanted], confirmed by a relay; unix seconds sent. */
    private suspend fun sendGuardedControl(body: String, stillWanted: () -> Boolean, failure: String): Long {
        val generation = transport.publicationGeneration()
        val (id, key) = synchronized(recordingTrafficLock) { trafficRoomId to trafficRoomKey }
        fun current(): Boolean = !closed && trafficRoomId == id && stillWanted()
        check(current()) { failure }
        val sentAt = now()
        val deadline = identity.credential.tagValue("expiration")?.toLongOrNull() ?: 0L
        check(verifyDeviceCredential(identity.credential, roomId, sentAt) is CredentialCheck.Valid &&
            (ends == null || sentAt < ends)) { "This room access is no longer current." }
        val event = encodeChatEvent(body, identity.participant, identity.credential, id, key,
            identity.deviceSecretKey, sentAt, channel = CONTROL_CHANNEL, credentialRoomId = roomId, roomEnds = signingEnd())
        check(transport.publishConfirmedGuarded(event, generation, {
            current() && now() < deadline && (ends == null || now() < ends)
        }, transport.guardedConfirmationTimeoutMs(event.kind))) { failure }
        return sentAt
    }
    private val names=RoomNameBook().apply { initialRoomName?.let { seed(it.name,it.id,it.at) } }
    private val nameMessages=HashSet<String>()
    private val renameIds=HashSet<String>()
    private var shownName:RoomNameRecord?=null
    private var nameCarry:Job?=null
    @Volatile private var nameCarryScheduled=false
    private val logos=RoomLogoBook().apply { initialRoomLogo?.let { seed(it,initialRoomLogoEpoch) } }
    private val logoDelivery=Any()
    private val logoMessages=HashSet<String>()
    private var shownLogo:String?=null
    private var logoAwaitingSeed=initialRoomLogo!=null
    private var logoCarry:Job?=null
    @Volatile private var logoCarryScheduled=false
    fun roomLogo():RoomLogoRecord?=synchronized(logos){logos.current(trafficEpoch,rekeyedAt)}
    fun roomLogoEpoch():Int=trafficEpoch
    /** The room's shared name now, or null while nobody has renamed it. */
    fun roomName():RoomNameRecord?=synchronized(names){names.current(trafficEpoch,rekeyedAt)}
    private fun receive(message:ChatMessage,epoch:Int) {
        val control=runCatching{Json.parseToJsonElement(message.body).jsonObject}.getOrNull()?:return
        val operation=control.assignmentText("op")
        if (operation == "admins") {
            receiveInvitationAdmins(message, control, epoch)
            return
        }
        when (operation) {
            "ask-first-state" -> { receiveAskFirstState(message); return }
            "link" -> { receiveRoomLink(message); return }
            "approval-request" -> { receiveKnock(message); return }
            "approval" -> { receiveApproval(message); return }
        }
        if (nodeRoom != null && operation == "relays") return
        when(operation) {
            "node-grant" -> { if(control.keys==setOf("op","event")) (control["event"] as? JsonObject)?.let(onNodeGrant);return }
            "node" -> { if(nodeRoom==null&&control.keys==setOf("op","event")) (control["event"] as? JsonObject)?.let(onNodeDestination);return }
            "node-migration" -> { if(nodeRoom==null)nodeMigrationFrames.push(control,message.device,now())?.let(onNodeDestination);return }
        }
        if(control.assignmentText("op")=="relays") { receiveRoomRelays(message);return }
        if(control.assignmentText("op")=="storage") { receiveRoomStorage(message);return }
        if(control.assignmentText("op")=="storage-grant") { if(control.keys==setOf("op","event")) control["event"]?.let(onStorageGrant);return }
        if(control.assignmentText("op")=="storage-grant?") return
        if(receiveMeeting(message.body,message.participant,message.sentAt))return
        if(control.assignmentText("op")=="name") { roomNameFromMessage(message.body,message.participant,message.sentAt)?.let{ingestName(message.id,it,epoch)};return }
        if(control.assignmentText("op")=="logo") {
            message.roomLogo?.let { payload -> roomLogoFromMessage(message.body,payload.image?.toJson()?:JsonNull,
                "control",message.participant,message.sentAt)?.let { ingestLogo(message.id,it,epoch) } }
            return
        }
        if(control.assignmentText("op")!="catalogue"||control.assignmentText("host")!=message.participant)return
        val entries=control["agents"] as? JsonArray?:return
        val running=control["running"] as? JsonArray?:return
        if(entries.size>32||running.size>32)return
        val actions=mutableListOf<AvailableAssignmentAction>()
        val offers = mutableListOf<RoomAgentOffer>()
        val hostName = DisplayName.sanitise(control.assignmentText("name")) ?: "Agent host"
        for(value in entries) {
            val entry=value as? JsonObject?:continue
            val id=entry.assignmentText("id")?:continue
            if (!id.matches(agentId)) continue
            val definitions = if (entry["actions"] == null) emptyList() else validateAssignmentActions(entry["actions"]) ?: continue
            val name=DisplayName.sanitise(entry.assignmentText("name"))?:"Agent"
            if (nodeRoom == null && !isDmPolicy(policy)) {
                val active = running.any { (it as? JsonObject)?.assignmentText("id") == id }
                offers.add(RoomAgentOffer(message.participant, hostName, id, name, active))
            }
            for(item in running) {
                val run=item as? JsonObject?:continue
                val owner=run.assignmentText("participant")?:continue
                if(run.assignmentText("id")!=id||!owner.matches(Regex("[0-9a-f]{64}")))continue
                actions.addAll(definitions.map{AvailableAssignmentAction(owner,name,it.jsonObject)})
            }
        }
        // The keeper's own answer to `catalogue?`, at this key: it is running here.
        synchronized(recordingTrafficLock) {
            if (!closed && epoch == trafficEpoch && message.participant == mutableRoomKeeper.value) mutableKeeperRunning.value = true
        }
        synchronized(catalogues) {
            if(closed||catalogues[message.participant]?.sentAt?.let{it>message.sentAt}==true)return
            if(message.participant !in catalogues&&catalogues.size>=64)return
            catalogues[message.participant] = Catalogue(message.sentAt, actions, offers.distinctBy { it.id })
            mutableActions.value = catalogues.values.flatMap { it.actions }.distinctBy { it.owner to it.id }.take(128)
            mutableAgentOffers.value = catalogues.values.flatMap { it.agents }.take(128)
        }
    }

    suspend fun requestAgent(offer: RoomAgentOffer, hostPresent: () -> Boolean) {
        check(nodeRoom == null && !isDmPolicy(policy)) { "Agent invitations are unavailable in this room." }
        val generation = transport.publicationGeneration()
        val (id, key) = synchronized(recordingTrafficLock) { trafficRoomId to trafficRoomKey }
        fun current(): Boolean = !closed && trafficRoomId == id && hostPresent() &&
            synchronized(catalogues) { offer in catalogues[offer.host]?.agents.orEmpty() }
        check(current()) { "The agent host or its offer changed. Refresh agents and try again." }
        val sentAt = now()
        val deadline = identity.credential.tagValue("expiration")?.toLongOrNull() ?: 0L
        check(verifyDeviceCredential(identity.credential, roomId, sentAt) is CredentialCheck.Valid &&
            (ends == null || sentAt < ends)) { "This room access is no longer current." }
        val body = buildJsonObject {
            put("op", if (offer.running) "dismiss" else "invite")
            put("host", offer.host)
            put("agent", offer.id)
        }
        val event = encodeChatEvent(body.toString(), identity.participant, identity.credential, id, key,
            identity.deviceSecretKey, sentAt, channel = "control", credentialRoomId = roomId, roomEnds = signingEnd())
        check(transport.publishConfirmedGuarded(event, generation, {
            current() && now() < deadline && (ends == null || now() < ends)
        }, transport.guardedConfirmationTimeoutMs(event.kind))) { "No relay confirmed the request to the agent host." }
    }

    private fun receiveInvitationAdmins(message: ChatMessage, control: JsonObject, epoch: Int) {
        val pinned = authority ?: return
        if (!legacyInvitationRoom || nodeRoom != null || message.sentAt > now() + 5) return
        val keeper = control.assignmentText("host")?.lowercase()?.takeIf { it == message.participant } ?: return
        val announcedEpoch = (control["epoch"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        if (announcedEpoch != epoch || epoch != trafficEpoch) return
        val entries = (control["admins"] as? JsonArray)?.takeIf { it.size <= 32 } ?: return
        val admins = entries.map { (it as? JsonPrimitive)?.takeIf { entry -> entry.isString }?.content ?: return }
        val signature = control.assignmentText("sig") ?: return
        if (!verifyAdmins(roomId, epoch, admins, signature, pinned)) return
        synchronized(recordingTrafficLock) {
            if (closed || epoch != trafficEpoch || message.sentAt < invitationAdminsAt) return
            invitationAdminsAt = message.sentAt
            mutableRoomKeeper.value = keeper
            // The signature covers membership in the admin list. Only the keeper
            // can act on a close request or issue the signed terminal rekey.
            mutableInvitationCloseKeeper.value = keeper.takeIf { admins.any { it.equals(identity.participant, ignoreCase = true) } }
            keeperAdmins.clear()
            admins.mapTo(keeperAdmins) { it.lowercase() }
            mutableKeeperAdmin.value = identity.participant.lowercase() in keeperAdmins
            mutableKeeperRunning.value = true
        }
        showKnocks()
    }

    internal suspend fun requestInvitationRoomClose(keeper: String, activeEpoch: Int, keeperPresent: () -> Boolean) {
        val generation = transport.publicationGeneration()
        val (id, key, epoch) = synchronized(recordingTrafficLock) { Triple(trafficRoomId, trafficRoomKey, trafficEpoch) }
        fun current(): Boolean = !closed && epoch == activeEpoch && trafficRoomId == id && trafficEpoch == epoch &&
            invitationCloseKeeper.value == keeper && keeperPresent()
        check(current()) { "The room keeper is no longer available. Wait for it to return." }
        val sentAt = now()
        val deadline = identity.credential.tagValue("expiration")?.toLongOrNull() ?: 0L
        check(verifyDeviceCredential(identity.credential, roomId, sentAt) is CredentialCheck.Valid &&
            (ends == null || sentAt < ends)) { "This room access is no longer current." }
        val event = encodeChatEvent("{\"op\":\"close\"}", identity.participant, identity.credential, id, key,
            identity.deviceSecretKey, sentAt, channel = CONTROL_CHANNEL, credentialRoomId = roomId, roomEnds = signingEnd())
        check(transport.publishConfirmedGuarded(event, generation, {
            current() && now() < deadline && (ends == null || now() < ends)
        }, transport.guardedConfirmationTimeoutMs(event.kind))) { "No relay confirmed the request to close the room." }
    }
    /** Any member may repost a `relays` record - the signature, not the
     *  sender, is what a device believes - so this is not gated on
     *  [message]'s participant being the authority at all. */
    private fun receiveRoomRelays(message:ChatMessage) {
        val auth=authority?:return
        val record=decodeRoomRelaysOp(message.body)?:return
        if(!verifyRoomRelays(roomId,record.version,record.relays,record.sig,auth))return
        val known=knownRoomRelays
        if(known!=null&&known.version==record.version) { roomRelaysSeenAt=maxOf(roomRelaysSeenAt,message.sentAt);return }
        if(known!=null&&known.version>=record.version)return
        knownRoomRelays=record
        roomRelaysSeenAt=message.sentAt
        onRoomRelays(record,message.sentAt)
    }
    /** A signed `storage` op (S5). Like `relays`, any member may repost it:
     *  only the authority's signature counts, and the newest version wins. */
    private fun receiveRoomStorage(message:ChatMessage) {
        val auth=authority?:return
        val op=decodeRoomStorageOp(message.body)?:return
        val record=roomStorageFromOp(op,roomId,auth)?:return
        val known=knownRoomStorage
        if(known!=null&&known.version==record.version) roomStorageSeenAt=maxOf(roomStorageSeenAt,message.sentAt)
        val next=adoptRoomStorage(known,record)?:return
        knownRoomStorage=next
        roomStorageSeenAt=maxOf(roomStorageSeenAt,message.sentAt)
        onRoomStorage(next,message.sentAt)
    }
    /** As for `relays`: once the control log settles, post the held storage
     *  list again if its newest copy there is about to leave the window a
     *  newcomer reads. Only a list that came from an op has a signature to post. */
    private fun maybeRepostRoomStorage() {
        if(repostedRoomStorage)return
        repostedRoomStorage=true
        val record=knownRoomStorage?.takeIf{it.sig!=null}?:return
        if(roomStorageSeenAt>now()-ROOM_STORAGE_REPOST_SECONDS)return
        scope.launch(Dispatchers.IO) {
            delay(30_000L+(0 until 30_000L).random())
            if(closed)return@launch
            runCatching {
                val event=encodeChatEvent(encodeRoomStorageOp(record),identity.participant,identity.credential,trafficRoomId,trafficRoomKey,identity.deviceSecretKey,now(),channel="control",credentialRoomId=roomId,roomEnds=signingEnd())
                transport.publish(event)
            }
        }
    }
    /** Keeper, send this device's storage grants again: `{"op":"storage-grant?"}`.
     *  The asker is this message's own device, so it names nothing. The caller rate-limits. */
    suspend fun askForStorageGrants():Boolean {
        if (closed) return false
        // Ordinary rooms can request grants before the signed list arrives.
        // A new node room keeps files off until an owner explicitly opts in.
        if (nodeRoom != null && nodeRoom.existing == null && knownRoomStorage?.nodes.isNullOrEmpty()) return false
        val event=encodeChatEvent("{\"op\":\"storage-grant?\"}",identity.participant,identity.credential,trafficRoomId,trafficRoomKey,identity.deviceSecretKey,now(),channel="control",credentialRoomId=roomId,roomEnds=signingEnd())
        return runCatching{transport.publishConfirmed(event)}.getOrDefault(false)
    }
    /** The room's owner asks everybody to use [record]'s relays too. Held at
     *  once, so an unconfirmed post is posted again by the next session.
     *  [heard] says whether the event with this id is on a relay the others
     *  read: any relay's OK sent it somewhere, not necessarily to them.
     *  [adopt] moves this phone, and only once the room has been asked, so
     *  the relay being added can't be the one that answers for the rest. */
    suspend fun askRoomToUse(record:RoomRelaysRecord,adopt:suspend()->Unit={},heard:suspend(String)->Boolean={true}):RoomRelaysAsked {
        val event=postRoomRelays(record)
        val asked=if(event==null)RoomRelaysAsked.NOBODY else if(heard(event))RoomRelaysAsked.EVERYONE else RoomRelaysAsked.SOME
        if(asked==RoomRelaysAsked.EVERYONE)roomRelaysSeenAt=now()
        adopt()
        return asked
    }
    /** The id of the event a relay confirmed, or null when none did. */
    private suspend fun postRoomRelays(record:RoomRelaysRecord):String? {
        require(authority!=null&&verifyRoomRelays(roomId,record.version,record.relays,record.sig,authority)) { "Only the person who made this room can change its relays for everyone." }
        if(closed)return null
        knownRoomRelays=record
        val event=encodeChatEvent(encodeRoomRelaysOp(record),identity.participant,identity.credential,trafficRoomId,trafficRoomKey,identity.deviceSecretKey,now(),channel="control",credentialRoomId=roomId,roomEnds=signingEnd())
        val posted=try { transport.publishConfirmed(event) }
            catch(timeout:kotlinx.coroutines.TimeoutCancellationException) { currentCoroutineContext().ensureActive();false }
            catch(cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
            catch(_:Exception) { false }
        return event.id.takeIf{posted}
    }
    /** Once, after the control log this session has read settles: if this
     *  device holds a record and the newest copy it saw of it in that log is
     *  more than [ROOM_RELAYS_REPOST_SECONDS] old (including never, which
     *  reads as the whole of it), post the very same record again so it
     *  stays inside the window a newcomer reads. A short random delay keeps
     *  every member who reaches this at once from all reposting together. */
    private fun maybeRepostRoomRelays() {
        if(repostedRoomRelays)return
        repostedRoomRelays=true
        val record=knownRoomRelays?:return
        if(roomRelaysSeenAt>now()-ROOM_RELAYS_REPOST_SECONDS)return
        scope.launch(Dispatchers.IO) {
            delay(30_000L+(0 until 30_000L).random())
            if(closed)return@launch
            runCatching {
                val body=encodeRoomRelaysOp(record)
                val event=encodeChatEvent(body,identity.participant,identity.credential,trafficRoomId,trafficRoomKey,identity.deviceSecretKey,now(),channel="control",credentialRoomId=roomId,roomEnds=signingEnd())
                transport.publish(event)
            }
        }
    }
    /** File [record], carried by chat message [messageId], under [epoch];
     *  announce a first-seen rename and a changed name. */
    private fun ingestName(messageId:String,record:RoomNameRecord,epoch:Int) {
        val fresh=synchronized(names) {
            if(closed||!nameMessages.add(messageId))return
            names.add(record,epoch)
            record.by!=null&&renameIds.add(record.id)
        }
        if(fresh)runCatching{onRename(record)}
        settleName()
    }
    /** Work the name out again: after a message, or a rekey, which can
     *  discount renames read under the epoch the room left. */
    private fun settleName() {
        val next=synchronized(names) {
            val next=names.current(trafficEpoch,rekeyedAt)
            val shown=shownName
            if(next==null||(shown!=null&&shown.id==next.id&&shown.at==next.at&&shown.name==next.name))return
            shownName=next
            next
        }
        runCatching{onRoomName(next)}
    }
    /**
     * Rename the room for everybody in it: a `name` op on this epoch's
     * control channel, confirmed by a relay. Throws on an empty name, a
     * closed room or no confirmation.
     */
    suspend fun rename(name:String):RoomNameRecord {
        check(!closed) {"This room has closed"}
        val id=trafficRoomId;val key=trafficRoomKey;val epoch=trafficEpoch
        val at=nowMs()
        val op=renameRoomOp(name,at)
        val sentAt=Math.floorDiv(at,1000L)
        val messageId=Entropy.bytes(16).toHex()
        val event=encodeChatEvent(encodeRoomNameOp(op),identity.participant,identity.credential,id,key,identity.deviceSecretKey,sentAt,
            id=messageId,channel="control",credentialRoomId=roomId,roomEnds=signingEnd(),sentAtMs=at)
        check(transport.publishConfirmed(event)) {"No relay confirmed the rename"}
        val record=RoomNameRecord(op.name,op.id,op.at,identity.participant,sentAt)
        // Shown now rather than when a relay echoes it back; the echo is the
        // same message id and changes nothing.
        ingestName(messageId,record,epoch)
        return record
    }
    /** A while from now, post the room's name again if this epoch's control
     *  log lacks a recent copy: random, so members do not all post at once,
     *  and a second copy is harmless. */
    private fun scheduleNameCarry(minMs:Long,spreadMs:Long) {
        synchronized(names) {
            nameCarry?.cancel()
            if(closed)return
            nameCarry=scope.launch {
                delay(minMs+(0 until spreadMs).random())
                carryNameIfDue()
            }
        }
    }
    /** Post the current name again, unchanged and marked carried, if this
     *  epoch's control log holds no copy of it newer than
     *  `ROOM_NAME_REPOST_SECONDS`; or, with no name in the room at all, the
     *  [firstName] this device keeps. Returns whether it posted. */
    internal suspend fun carryNameIfDue():Boolean {
        if(closed)return false
        val id=trafficRoomId;val key=trafficRoomKey;val epoch=trafficEpoch
        val sentAt=now()
        val due=synchronized(names){names.carryDue(epoch,sentAt,rekeyedAt)
            ?:firstName?.takeIf{names.current(epoch,rekeyedAt)==null}}?:return false
        val messageId=Entropy.bytes(16).toHex()
        val carried=carryRoomNameOp(due)
        val event=encodeChatEvent(encodeRoomNameOp(carried),identity.participant,identity.credential,id,key,identity.deviceSecretKey,sentAt,
            id=messageId,channel="control",credentialRoomId=roomId,roomEnds=signingEnd())
        val confirmed=runCatching{transport.publishConfirmed(event)}.getOrElse{if(it is CancellationException)throw it;false}
        if(confirmed)ingestName(messageId,RoomNameRecord(due.name,due.id,due.at,null,sentAt),epoch)
        return confirmed
    }
    private fun ingestLogo(messageId:String,record:RoomLogoRecord,epoch:Int) {
        synchronized(logos) {
            if(closed||!logoMessages.add(messageId))return
            logos.add(record,epoch)
        }
        settleLogo()
    }

    private fun settleLogo() {
        // Stored replay, live control and local edits can settle concurrently.
        // Deliver observers in order, taking the current record only after the
        // delivery guard is acquired. Keep callbacks outside the book's lock
        // so new authority can still be accepted while an observer is busy.
        synchronized(logoDelivery) {
            val next=synchronized(logos) {
                if(closed)return
                val record=logos.current(trafficEpoch,rekeyedAt)
                val identity=record?.let { "$trafficEpoch:${it.at}:${it.id}:${it.image?.sha256?:"removed"}" }
                if(!logoAwaitingSeed&&shownLogo==identity)return
                logoAwaitingSeed=false
                shownLogo=identity
                record to trafficEpoch
            }
            runCatching { onRoomLogo(next.first,next.second) }
        }
    }

    /** Confirm a private room override or explicit removal in this epoch only. */
    suspend fun replaceRoomLogo(image:LogoImage?, stillAllowed:()->Boolean={true}):RoomLogoRecord {
        check(!closed&&stillAllowed()) {"This room or its logo editor has closed"}
        val generation=transport.publicationGeneration()
        val id=trafficRoomId;val key=trafficRoomKey;val epoch=trafficEpoch
        val at=nowMs();val sentAt=Math.floorDiv(at,1000L)
        val op=roomLogoOp(image,at)
        val messageId=Entropy.bytes(16).toHex()
        val event=encodeChatEvent(encodeRoomLogoOp(op),identity.participant,identity.credential,id,key,identity.deviceSecretKey,sentAt,
            id=messageId,channel="control",credentialRoomId=roomId,roomEnds=signingEnd(),sentAtMs=at,roomLogo=RoomLogoPayload(image))
        val allowed={ !closed&&trafficEpoch==epoch&&trafficRoomId==id&&trafficRoomKey.contentEquals(key)&&stillAllowed() }
        check(allowed()&&transport.publishConfirmedGuarded(event,generation,allowed)&&allowed()) {"No relay confirmed the current room logo"}
        val record=RoomLogoRecord(image,op.id,op.at,sentAt,identity.participant)
        ingestLogo(messageId,record,epoch)
        return record
    }

    private fun scheduleLogoCarry(minMs:Long,spreadMs:Long) {
        synchronized(logos) {
            logoCarry?.cancel()
            if(closed)return
            logoCarry=scope.launch { delay(minMs+(0 until spreadMs).random());carryLogoIfDue() }
        }
    }

    internal suspend fun carryLogoIfDue():Boolean {
        if(closed)return false
        val generation=transport.publicationGeneration()
        val id=trafficRoomId;val key=trafficRoomKey;val epoch=trafficEpoch
        val sentAt=now()
        val due=synchronized(logos){logos.carryDue(epoch,sentAt,rekeyedAt)}?:return false
        val op=roomLogoOp(due.image,due.at,due.id).copy(carried=true)
        val messageId=Entropy.bytes(16).toHex()
        val event=encodeChatEvent(encodeRoomLogoOp(op),identity.participant,identity.credential,id,key,identity.deviceSecretKey,sentAt,
            id=messageId,channel="control",credentialRoomId=roomId,roomEnds=signingEnd(),roomLogo=RoomLogoPayload(due.image))
        val allowed={ !closed&&trafficEpoch==epoch&&trafficRoomId==id&&trafficRoomKey.contentEquals(key) }
        val confirmed=runCatching{allowed()&&transport.publishConfirmedGuarded(event,generation,allowed)&&allowed()}
            .getOrElse{if(it is CancellationException)throw it;false}
        if(confirmed)ingestLogo(messageId,due.copy(sentAt=sentAt,by=null),epoch)
        return confirmed
    }

    /**
     * Raise or lower this person's hand for everybody in the room: a `hand`
     * op on this epoch's control channel. Shown here at once; throws when no
     * relay confirmed it.
     */
    suspend fun raiseHand(up:Boolean) {
        check(!closed) {"This room has closed"}
        val sentAt=now()
        meeting.hand(identity.participant,up,sentAt)
        val event=encodeChatEvent(encodeHandOp(up),identity.participant,identity.credential,trafficRoomId,trafficRoomKey,identity.deviceSecretKey,sentAt,
            channel="control",credentialRoomId=roomId,roomEnds=signingEnd())
        check(transport.publishConfirmed(event)) {"No relay confirmed your hand"}
    }
    /** Whether this device holds the room's authority key, and so may run
     *  it as a meeting. */
    val moderator:Boolean=authority!=null&&authoritySecretKey?.let{runCatching{Schnorr.publicKeyHex(it)}.getOrNull()}==authority.lowercase()
    val canRecord:Boolean get()=participantRecordingPublisher!=null||moderator
    fun recordingActive(id:String,at:Long):Boolean=
        meeting.state.value.activeRecording(id,at,identity.devicePubkey)
    fun recordingActive(notice:RecordingNotice,call:String,at:Long):Boolean=
        meeting.state.value.activeRecording(notice,at,identity.devicePubkey,call)

    private var activeParticipantRecording:LiveRecordingState?=null
    private fun pendingRecordingStop():SignedRecordingNotice? {
        val signer=if(recordingStops?.pendingCall(roomId,identity.devicePubkey)!=null)identity.devicePubkey else authority?:return null
        return recordingStops?.pending(roomId,identity.devicePubkey,signer)
    }
    @Volatile private var meetingRepost:Job?=null
    private val recordingMutex=Mutex()
    private val recordingStopGeneration=recordingStops?.generation(roomId)
    @Volatile private var recordingRepost:Job?=null
    private val mutableRecordingStopPending=MutableStateFlow<String?>(pendingRecordingStop()?.notice?.id)
    /** A locally stopped recording whose off notice still needs acknowledgement. */
    val recordingStopPending=mutableRecordingStopPending.asStateFlow()
    private fun receiveMeeting(body:String,participant:String,sentAt:Long):Boolean {
        val before=meeting.state.value.policy
        val recordingBefore=meeting.state.value.recording?.notice
        if(!meeting.receive(body,participant,sentAt))return false
        if(meeting.state.value.policy!=before)scheduleMeetingRepost()
        reconcileRecording(recordingBefore)
        return true
    }
    internal fun receiveLiveRecording(received:ReceivedLiveRecording):Boolean {
        if(closed)return false
        if(received.state.call!=null)return meeting.receiveParticipant(received)
        val before=meeting.state.value.recording?.notice
        if(!meeting.receiveLive(received.state,received.sentAt))return false
        reconcileRecording(before)
        return true
    }
    private fun reconcileRecording(recordingBefore:RecordingNotice?) {
        if(recordingStops?.pendingCall(roomId,identity.devicePubkey)!=null)return
        if(meeting.state.value.recording?.notice!=recordingBefore)recordingRepost?.cancel()
        val retained=authority?.let { recordingStops?.pending(roomId,identity.devicePubkey,it) }
        if(retained!=null) {
            val heard=meeting.state.value.recording?.notice
            // An empty replay or an unrelated meeting op is not stop proof.
            // Equal-version conflicting On cannot prove the retained Off.
            if(heard!=null && (heard.version>retained.notice.version ||
                    (heard.id!=retained.notice.id && heard.version>=retained.notice.version))) {
                runCatching { recordingStops?.confirm(roomId,identity.devicePubkey,retained) }
                    .onSuccess { mutableRecordingStopPending.value=null }
                    .onFailure { mutableError.value="The recording stop notice was confirmed but could not be cleared on this device." }
            }
        } else if(recordingStops==null) mutableRecordingStopPending.value?.let { id ->
            if(meeting.state.value.recording?.notice?.let { it.on&&it.id==id }!=true) mutableRecordingStopPending.value=null
        }
    }
    /** Confirm details before the running notice. Capture may begin only after
     * this returns. A failed publication never authorises local capture. */
    suspend fun startRecording(capture:String,stillAllowed:()->Boolean={true},onArmed:(String)->Unit={}):RecordingNotice=recordingMutex.withLock {
        check(stillAllowed()) {"Recording was cancelled before it could start"}
        check(!closed) {"This room has closed"}
        if(participantRecordingPublisher!=null&&participantRecordingCompatible())
            return@withLock startParticipantRecording(capture,stillAllowed,onArmed)
        check(participantRecordingPublisher==null||liveRecordingPublisher==null) {
            "Everyone on this call needs a current KithMoot version before it can be recorded."
        }
        val sk=authoritySecretKey
        check(moderator&&sk!=null) {"Only the room's authority can start recording."}
        check(pendingRecordingStop()==null) {
            "Confirm the earlier recording's stop notice before starting another recording"
        }
        check(meeting.state.value.recording?.notice?.on!=true) {"A recording is already running"}
        val id=Entropy.bytes(16).toHex()
        val version=maxOf(nowMs(),(meeting.state.value.recording?.notice?.version?:0)+1,
            (meeting.state.value.capture?.notice?.version?:0)+1)
        val details=RecordingCaptureNotice(id,version,capture,identity.participant,identity.devicePubkey)
        val signedDetails=SignedRecordingCaptureNotice(details,signRecordingCaptureNotice(roomId,details,sk))
        val notice=RecordingNotice(true,id,version)
        val signed=SignedRecordingNotice(notice,signRecordingNotice(roomId,notice,sk))
        val off=RecordingNotice(false,id,version+1)
        val signedOff=SignedRecordingNotice(off,signRecordingNotice(roomId,off,sk))
        recordingStops?.arm(roomId,identity.devicePubkey,signedOff,checkNotNull(authority),checkNotNull(recordingStopGeneration))
        try {
            onArmed(id)
            publishRecordingState(signed,signedDetails,stillAllowed)
        } catch(error:Exception) {
            if(recordingStops!=null) mutableRecordingStopPending.value=id
            throw error
        }
        recordingRepost=scope.launch {
            while(isActive) {
                delay(RECORDING_REPOST_SECONDS*1000)
                recordingMutex.withLock {
                    if(closed||meeting.state.value.recording?.notice!=notice)return@launch
                    // A failed refresh leaves the last confirmed notice intact;
                    // peers eventually show it as unconfirmed, never silently off.
                    try {
                        publishRecordingState(signed,signedDetails,stillAllowed)
                    } catch(cancelled:CancellationException) {throw cancelled}
                    catch(_:Exception) {mutableError.value="The recording notice could not be refreshed."}
                }
            }
        }
        notice
    }

    /** Stop only the recording this caller owns: an old completion must never
     * turn off a newer recorder's notice. Call after capture has detached. */
    suspend fun stopRecording(id:String)=recordingMutex.withLock {
        if(activeParticipantRecording?.recording?.notice?.id==id||recordingStops?.pendingCall(roomId,identity.devicePubkey)!=null) {
            stopParticipantRecording(id)
            return@withLock
        }
        val retained=authority?.let { recordingStops?.pending(roomId,identity.devicePubkey,it) }
        if(retained!=null && retained.notice.id!=id) return@withLock
        if(retained!=null) mutableRecordingStopPending.value=id
        check(!closed) {"This room has closed"}
        val sk=authoritySecretKey
        check(retained!=null || (moderator&&sk!=null)) {"Only the room's authority can stop recording."}
        val before=meeting.state.value.recording?.notice
        if(retained==null && (before==null||before.id!=id||!before.on))return@withLock
        if(retained!=null && before!=null && (before.version>retained.notice.version ||
                (before.id!=id && before.version>=retained.notice.version))) {
            recordingStops?.confirm(roomId,identity.devicePubkey,retained)
            mutableRecordingStopPending.value=null
            return@withLock
        }
        // Capture has already detached. Never refresh an On notice afterwards,
        // even if the relay cannot currently confirm its replacement.
        recordingRepost?.cancel()
        val signed=retained?:RecordingNotice(false,id,maxOf(nowMs(),checkNotNull(before).version+1)).let {
            SignedRecordingNotice(it,signRecordingNotice(roomId,it,checkNotNull(sk)))
        }
        try {
            publishRecordingState(signed)
            if(retained!=null) {
                // A local echo or replay of Off can precede a transport
                // refusal. Only explicit publication confirmation completes
                // this exact retained stop; keep its retry on any failure.
                recordingStops?.confirm(roomId,identity.devicePubkey,retained)
                mutableRecordingStopPending.value=null
            }
        } catch(error:Exception) {
            if(meeting.state.value.recording?.notice?.let { it.on&&it.id==id }==true)
                mutableRecordingStopPending.value=id
            throw error
        }
    }

    private suspend fun startParticipantRecording(capture:String,stillAllowed:()->Boolean,onArmed:(String)->Unit):RecordingNotice {
        val call=participantRecordingCall()?:error("Join the call before recording.")
        check(participantRecordingCompatible()) {"Everyone on this call needs a current KithMoot version before it can be recorded."}
        check(pendingRecordingStop()==null) {"Confirm the earlier recording's stop notice before starting another recording"}
        check(activeParticipantRecording==null) {"This device is already recording"}
        val id=Entropy.bytes(16).toHex()
        val previous=meeting.state.value.participantRecordings["$call:${identity.devicePubkey}"]?.state?.recording?.notice?.version?:0
        val version=maxOf(nowMs(),previous+1)
        val notice=RecordingNotice(true,id,version)
        val details=RecordingCaptureNotice(id,version,capture,identity.participant,identity.devicePubkey)
        val signed=SignedRecordingNotice(notice,signRecordingNotice(roomId,notice,identity.deviceSecretKey))
        val signedDetails=SignedRecordingCaptureNotice(details,signRecordingCaptureNotice(roomId,details,identity.deviceSecretKey))
        val off=notice.copy(on=false,version=version+1)
        val signedOff=SignedRecordingNotice(off,signRecordingNotice(roomId,off,identity.deviceSecretKey))
        recordingStops?.arm(roomId,identity.devicePubkey,signedOff,identity.devicePubkey,
            checkNotNull(recordingStopGeneration),call,identity.participant)
        val state=LiveRecordingState(signed,signedDetails,call,identity.participant,identity.devicePubkey)
        try {
            onArmed(id)
            publishParticipantRecording(state,stillAllowed)
            activeParticipantRecording=state
        } catch(error:Exception) {
            if(recordingStops!=null)mutableRecordingStopPending.value=id
            throw error
        }
        recordingRepost=scope.launch {
            while(isActive) {
                delay(RECORDING_REPOST_SECONDS*1000)
                recordingMutex.withLock {
                    if(closed||activeParticipantRecording?.recording?.notice!=notice)return@launch
                    try {publishParticipantRecording(state,stillAllowed)}
                    catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){mutableError.value="The recording notice could not be refreshed."}
                }
            }
        }
        return notice
    }

    private suspend fun stopParticipantRecording(id:String) {
        val retained=pendingRecordingStop()
        if(retained!=null&&retained.notice.id!=id)return
        val active=activeParticipantRecording?.takeIf {it.recording.notice.id==id}
        val call=recordingStops?.pendingCall(roomId,identity.devicePubkey)?:active?.call?:return
        val participant=recordingStops?.pendingParticipant(roomId,identity.devicePubkey)?:active?.recorder?:identity.participant
        check(participant==identity.participant) {"Retry this recording's stop notice with its original account."}
        check(!closed) {"This room has closed"}
        recordingRepost?.cancel()
        activeParticipantRecording=null
        val signed=retained?:RecordingNotice(false,id,maxOf(nowMs(),checkNotNull(active).recording.notice.version+1)).let {
            SignedRecordingNotice(it,signRecordingNotice(roomId,it,identity.deviceSecretKey))
        }
        mutableRecordingStopPending.value=id
        try {
            publishParticipantRecording(LiveRecordingState(signed,null,call,participant,identity.devicePubkey))
            if(retained!=null)recordingStops?.confirm(roomId,identity.devicePubkey,retained)
            mutableRecordingStopPending.value=null
        } catch(error:Exception) {throw error}
    }

    private suspend fun publishParticipantRecording(state:LiveRecordingState,stillAllowed:()->Boolean={true}) {
        val publish=participantRecordingPublisher?:error("This connection cannot confirm a participant recording warning.")
        val epoch=trafficRoomId
        val allowed={stillAllowed()&&!closed&&trafficRoomId==epoch&&(ends==null||now()<ends)&&
            (recordingStops==null||recordingStops.generation(roomId)==recordingStopGeneration)&&
            (!state.recording.notice.on||(participantRecordingCall()==state.call&&participantRecordingCompatible()))}
        check(allowed()) {"Recording publication is no longer allowed"}
        check(publish(state,allowed)) {"No relay confirmed the recording notice"}
        check(allowed()) {"Recording publication is no longer allowed"}
        check(receiveLiveRecording(ReceivedLiveRecording(state,now(),identity.participant,identity.devicePubkey,participantRecordingCall()))) {
            "A newer recording notice has already been received"
        }
    }

    private suspend fun publishRecordingState(recording:SignedRecordingNotice,
        capture:SignedRecordingCaptureNotice?=null,stillAllowed:()->Boolean={true}) {
        val publish=liveRecordingPublisher
        if(publish==null) {
            if(capture!=null)publishRecordingControl(encodeRecordingCaptureOp(capture),stillAllowed)
            publishRecordingControl(encodeRecordingOp(recording),stillAllowed)
            return
        }
        check(!closed) {"This room has closed"}
        check(ends==null||now()<ends) {"This room has ended"}
        val id=trafficRoomId
        val sentAt=now()
        val state=LiveRecordingState(recording,capture)
        val allowed={stillAllowed()&&!closed&&trafficRoomId==id&&(ends==null||now()<ends)&&
            (recordingStops==null||recordingStops.generation(roomId)==recordingStopGeneration)}
        check(allowed()) {"Recording publication is no longer allowed"}
        check(publish(state,allowed)) {"No relay confirmed the recording notice"}
        check(allowed()) {"Recording publication is no longer allowed"}
        check(receiveLiveRecording(ReceivedLiveRecording(state,sentAt))) {"A newer recording notice has already been received"}
    }

    private suspend fun publishRecordingControl(body:String,stillAllowed:()->Boolean={true}) {
        check(!closed) {"This room has closed"}
        check(ends==null||now()<ends) {"This room has ended"}
        val generation=transport.publicationGeneration()
        val (id,key)=synchronized(recordingTrafficLock) {trafficRoomId to trafficRoomKey}
        val sentAt=now()
        check(verifyDeviceCredential(identity.credential,roomId,sentAt) is CredentialCheck.Valid) {
            "The recording device's room credential needs renewal"
        }
        val credentialDeadline=identity.credential.tagValue("expiration")?.toLongOrNull()?:0L
        val event=encodeChatEvent(body,identity.participant,identity.credential,id,key,
            identity.deviceSecretKey,sentAt,channel="control",credentialRoomId=roomId,roomEnds=signingEnd())
        val remainingSeconds=minOf(credentialDeadline-sentAt,ends?.minus(sentAt)?:Long.MAX_VALUE)
        val credentialBudget=remainingSeconds.coerceIn(0,Long.MAX_VALUE/1000)*1000
        // An On/capture announcement must leave at least one refresh interval
        // before it becomes stale. Off still needs its real room/credential deadline.
        val freshnessBudget=if(decodeRecordingOp(body)?.notice?.on==false) Long.MAX_VALUE
            else (dev.forgesworn.kithmoot.protocol.RECORDING_STALE_SECONDS-RECORDING_REPOST_SECONDS)*1000
        val timeout=minOf(transport.guardedConfirmationTimeoutMs(event.kind).coerceAtLeast(1),
            credentialBudget,freshnessBudget).coerceAtLeast(1)
        check(transport.publishConfirmedGuarded(event,generation,{
            stillAllowed() && !closed && trafficRoomId==id && now()<credentialDeadline && (ends==null||now()<ends) &&
                (recordingStops==null||recordingStops.generation(roomId)==recordingStopGeneration)
        },timeout)) {"No relay confirmed the recording notice"}
        receiveMeeting(body,identity.participant,sentAt)
    }
    private fun stagePolicy(): MeetingPolicy = meeting.state.value.meeting ?: MeetingPolicy(false, emptyList(), 0)

    private fun hasStageRole(participant: String): Boolean = studioRoles.value?.let {
        it.epoch == trafficEpoch.toLong() && it.roles[participant]?.canManageStage == true
    } == true

    val canManageStage: Boolean get() = !closed && (moderator ||
        (stageCall() != null && stagePolicy().on && hasStageRole(identity.participant)))

    private fun followCallStudio() {
        if (stageParticipants == null || closed || studioCollector?.isActive == true) return
        val (id, key, epoch) = synchronized(recordingTrafficLock) { Triple(trafficRoomId, trafficRoomKey, trafficEpoch) }
        val address = deriveChatChannel(id, key, CALL_STUDIO_CHANNEL)
        val filter = Filter(kinds = listOf(KIND_CHAT), tags = mapOf("#d" to listOf(address.id)))
        studioCollector = scope.launch {
            try {
                transport.subscribe(listOf(filter)).collect { event ->
                    if (closed || trafficRoomId != id || trafficEpoch != epoch) return@collect
                    val message = decodeChatEvent(event, id, key, now(), policy, CALL_STUDIO_CHANNEL, credentialRoomId = roomId)
                        ?: return@collect
                    val observedAt = now()
                    if (message.sentAt > observedAt + 5) return@collect
                    val roles = decodeCallStudioRolePolicy(message.body)
                    if (roles != null) {
                        val pinnedAuthority = authority ?: return@collect
                        if (roles.epoch != epoch.toLong() || roles.revision > (message.sentAt + 6) * 1_000 ||
                            !verifyCallStudioRolePolicy(roomId, roles, pinnedAuthority)) return@collect
                        receiveStudioRoles(roles)
                        return@collect
                    }
                    val mix = decodeCallStudioMixChange(message.body)
                    if (mix != null) {
                        receiveStudioMix(message, mix)
                    } else if (moderator) {
                        val request = decodeCallStudioStageRequest(message.body) ?: return@collect
                        if (request.epoch == epoch.toLong() && request.call == stageCall() && message.sentAt >= observedAt - 15) {
                            scope.launch { answerStageRequest(message, request) }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableError.value = "Moderation disconnected. Refresh when the room reconnects."
            }
        }
    }

    private fun receiveStudioRoles(roles: CallStudioRolePolicy) {
        mutableStudioRoles.update { current ->
            when {
                closed || trafficEpoch.toLong() != roles.epoch -> current
                current == null || current.epoch != roles.epoch -> roles
                roles.revision > current.revision -> roles
                roles.revision == current.revision && roles.signature > current.signature -> roles
                else -> current
            }
        }
    }

    private fun receiveStudioMix(message: ChatMessage, change: CallStudioMixChange) {
        val edit = ReceivedMixEdit(change, message.participant, message.sentAtMs ?: message.sentAt * 1_000, message.id)
        mutableStudioEdits.update { history ->
            if (closed || trafficEpoch.toLong() != change.scope.epoch) return@update history
            val index = history.binarySearch(edit, mixEditOrder)
            if (index >= 0) return@update history
            val insertion = -index - 1
            buildList {
                addAll(history.subList(0, insertion))
                add(edit)
                addAll(history.subList(insertion, history.size))
            }.takeLast(1024)
        }
    }

    private fun mixScope(): CallStudioMixScope? {
        if (closed) return null
        val call = stageCall() ?: return null
        val epoch = trafficEpoch.toLong()
        val revision = studioRoles.value?.takeIf { it.epoch == epoch }?.revision ?: 0
        return CallStudioMixScope(call, epoch, stagePolicy().on, revision)
    }

    internal fun moderatorEndorsementCall(): ModeratorEndorsements.Call? =
        mixScope()?.takeIf { it.moderated && nodeRoom != null }?.let {
            ModeratorEndorsements.Call(it.call, it.epoch, it.roleRevision)
        }

    internal fun moderatorCandidates(): List<String> {
        val active = moderatorEndorsementCall() ?: return emptyList()
        val previous = studioRoles.value?.takeIf { it.epoch == active.epoch }
        return stageParticipants?.invoke().orEmpty().filter {
            val assigned = previous?.roles?.get(it.participant)
            it.call?.id == active.id && it.participant != identity.participant &&
                assigned != CallStudioRole.MODERATOR && assigned != CallStudioRole.ADMIN
        }.map { it.participant }
    }

    internal fun appointedModerators(): List<String> {
        val active = moderatorEndorsementCall() ?: return emptyList()
        return studioRoles.value?.takeIf { it.epoch == active.epoch }?.roles.orEmpty()
            .filterValues { it == CallStudioRole.MODERATOR }.keys.sorted()
    }

    internal suspend fun appointEndorsedModerator(
        expected: ModeratorEndorsements.Call, candidate: String, evidenceStillCurrent: () -> Boolean,
    ) = changeModerator(expected, candidate, appoint = true, evidenceStillCurrent)

    internal suspend fun revokeModerator(expected: ModeratorEndorsements.Call, candidate: String, stillCurrent: () -> Boolean) =
        changeModerator(expected, candidate, appoint = false, stillCurrent)

    private suspend fun changeModerator(
        expected: ModeratorEndorsements.Call,
        candidate: String,
        appoint: Boolean,
        stillCurrent: () -> Boolean,
    ): Unit = mixMutex.withLock {
        val key = authoritySecretKey
        val previous = studioRoles.value?.takeIf { it.epoch == expected.epoch }
        fun allowed(): Boolean {
            if (!moderator || !stillCurrent() || moderatorEndorsementCall() != expected) return false
            return if (appoint) candidate in moderatorCandidates() else candidate in appointedModerators()
        }
        check(key != null && allowed()) { "The room, call, roles or endorsements changed." }
        val roles = previous?.roles.orEmpty().let {
            if (appoint) it + (candidate to CallStudioRole.MODERATOR) else it - candidate
        }
        val next = signCallStudioRolePolicy(roomId, expected.epoch, identity.participant,
            maxOf(nowMs(), expected.revision + 1), roles, key)
        publishStudioChange(encodeCallStudioRolePolicy(next)) {
            allowed() || studioRoles.value == next && moderatorEndorsementCall()?.let {
                it.id == expected.id && it.epoch == expected.epoch && it.revision == next.revision
            } == true && stillCurrent()
        }
        receiveStudioRoles(next)
        check(studioRoles.value == next) { "The room roles changed. Review the current moderator list." }
    }

    internal fun currentMix(): RoomMix? = mixScope()?.let {
        roomMix(it, studioRoles.value, studioEdits.value, identity.participant, moderator)
    }

    internal fun canProduceBroadcast(scope: CallStudioMixScope): Boolean {
        if (!scope.moderated) return false
        val policy = studioRoles.value?.takeIf { it.epoch == scope.epoch && it.revision == scope.roleRevision }
            ?: return scope.roleRevision == 0L && moderator && authoritySecretKey != null
        return policy.owner == identity.participant || when (policy.roles[identity.participant]) {
            CallStudioRole.ADMIN, CallStudioRole.HOST, CallStudioRole.CO_HOST -> true
            else -> false
        }
    }

    internal suspend fun prepareBroadcastRoles(expected: CallStudioMixScope): Long = mixMutex.withLock {
        check(mixScope() == expected && canProduceBroadcast(expected)) { "Broadcast permissions changed." }
        ensureStudioRoles(expected).roleRevision
    }

    private suspend fun ensureStudioRoles(expected: CallStudioMixScope): CallStudioMixScope {
        if (!expected.moderated || expected.roleRevision != 0L) return expected
        val key = authoritySecretKey
        check(moderator && key != null) { "The room owner needs to initialise the shared mix." }
        val roles = signInitialCallStudioRolePolicy(roomId, expected.epoch, identity.participant, nowMs(), key)
        val active = expected.copy(roleRevision = roles.revision)
        publishStudioChange(encodeCallStudioRolePolicy(roles)) {
            val current = mixScope()
            current == expected || (current == active && studioRoles.value == roles)
        }
        receiveStudioRoles(roles)
        check(studioRoles.value == roles) { "The mix permissions changed. Try again." }
        return active
    }

    suspend fun editStudioMix(expected: CallStudioMixScope, source: String, control: CallStudioControl, value: Int) =
        mixMutex.withLock {
            check(mixScope() == expected) { "The call or mix permissions changed." }
            val active = ensureStudioRoles(expected)
            fun allowed() = mixScope() == active && studioRoles.value.permitsMix(active.moderated, identity.participant, control)
            check(allowed()) { "This role cannot change that mix control." }
            val change = CallStudioMixChange(active, source, control, value)
            val event = publishStudioChange(encodeCallStudioMixChange(change), stillAllowed = ::allowed)
            check(allowed()) { "The mix permissions changed. Try again." }
            receiveStudioMix(checkNotNull(event) { "The relay confirmed a mix change that this device could not read." }, change)
        }

    private suspend fun answerStageRequest(message: ChatMessage, request: CallStudioStageRequest) {
        val participants = stageParticipants ?: return
        fun allowed(): Boolean {
            if (closed || !moderator || request.epoch != trafficEpoch.toLong() || stageCall() != request.call ||
                message.sentAt !in (now() - 15)..(now() + 5) || !hasStageRole(message.participant) ||
                request.participant == identity.participant) return false
            val stage = stagePolicy()
            if (!stage.on || stage.version != request.meetingVersion) return false
            val roster = participants()
            return roster.any { it.participant == request.participant } &&
                roster.any { it.participant == message.participant && it.call?.id == request.call && message.device in it.callDevices }
        }
        stageMutex.withLock {
            if (!seenStageRequests.add(message.id)) return
            if (seenStageRequests.size > 500) seenStageRequests.remove(seenStageRequests.first())
            if (!allowed()) return
            try {
                publishMeeting(withSpeaker(stagePolicy(), request.participant, request.speaking, nowMs()), ::allowed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (allowed()) mutableError.value = "The stage change could not be confirmed."
            }
        }
    }

    /** Reuse the creation version after an uncertain acknowledgement. A newer
     * stage policy always wins over a retried initial setup. */
    internal suspend fun publishInitialModeration(version: Long, audio: Boolean) = stageMutex.withLock {
        if (stagePolicy().version < version) {
            publishMeeting(MeetingPolicy(true, listOf(identity.participant.lowercase()), version), audio = audio)
        }
    }

    /** The owner controls whether the room is moderated and belongs on its stage when enabling it. */
    suspend fun setMeetingMode(on: Boolean, audio: Boolean = false) = stageMutex.withLock {
        var next = withMeetingMode(stagePolicy(), on, nowMs())
        if (on && identity.participant !in next.speakers) next = withSpeaker(next, identity.participant, true, next.version)
        publishMeeting(next, audio = audio)
    }

    /** The owner writes the signed policy. Delegated moderators ask the owner's current call to write it. */
    suspend fun setSpeaker(participant: String, speaking: Boolean): Unit = stageMutex.withLock {
        if (moderator) {
            publishMeeting(withSpeaker(stagePolicy(), participant, speaking, nowMs()))
            return@withLock
        }
        val call = stageCall() ?: error("Join the call before changing the stage.")
        val previous = stagePolicy()
        val epoch = trafficEpoch.toLong()
        fun allowed() = canManageStage && stageCall() == call && trafficEpoch.toLong() == epoch &&
            stagePolicy().version == previous.version && studioRoles.value?.owner?.let { it != participant } == true &&
            stageParticipants?.invoke()?.any { it.participant == participant } == true
        check(allowed()) { "The room does not allow this stage change." }
        val request = CallStudioStageRequest(call, epoch, previous.version, participant, speaking)
        publishStudioChange(encodeCallStudioStageRequest(request), stillAllowed = ::allowed)
    }

    private suspend fun publishStudioChange(
        body: String,
        channel: String = CALL_STUDIO_CHANNEL,
        stillAllowed: () -> Boolean,
    ): ChatMessage? {
        val generation = transport.publicationGeneration()
        val (id, key) = synchronized(recordingTrafficLock) { trafficRoomId to trafficRoomKey }
        val sentAt = now()
        val expiration = signingEnd()
        check(stillAllowed() && !closed && (expiration == null || sentAt < expiration) &&
            verifyDeviceCredential(identity.credential, roomId, sentAt) is CredentialCheck.Valid) {
            "The call, room or device credential has changed."
        }
        val credentialDeadline = identity.credential.tagValue("expiration")?.toLongOrNull() ?: 0
        val preciseTime = nowMs().takeIf { Math.floorDiv(it, 1_000L) == sentAt }
        val event = encodeChatEvent(body, identity.participant, identity.credential, id, key,
            identity.deviceSecretKey, sentAt, channel = channel, credentialRoomId = roomId, roomEnds = expiration, sentAtMs = preciseTime)
        val valid = {
            val currentTime = now()
            !closed && trafficRoomId == id && currentTime <= sentAt + 15 && currentTime < credentialDeadline &&
                (expiration == null || currentTime < expiration) && stillAllowed()
        }
        check(transport.publishConfirmedGuarded(event, generation, valid, minOf(15_000, transport.guardedConfirmationTimeoutMs(event.kind)))) {
            "No relay confirmed the call control change"
        }
        return decodeChatEvent(event, id, key, now(), policy, channel, credentialRoomId = roomId)
    }

    private suspend fun publishMeeting(
        next: MeetingPolicy,
        stillAllowed: (() -> Boolean)? = null,
        audio: Boolean = meeting.state.value.liveAudio,
    ) {
        check(!closed) { "This room has closed" }
        val sk = authoritySecretKey
        check(moderator && sk != null) { "Only the person who made this room can run it as a meeting." }
        val body = encodeMeetingOp(SignedMeetingPolicy(
            next,
            signMeetingPolicy(roomId, next, sk),
            if (next.on && audio) signAudioMeeting(roomId, next.version, sk) else null,
        ))
        val sentAt = now()
        if (stillAllowed != null) {
            publishStudioChange(body, "control", stillAllowed)
        } else {
            val event = encodeChatEvent(body, identity.participant, identity.credential, trafficRoomId, trafficRoomKey,
                identity.deviceSecretKey, sentAt, channel = "control", credentialRoomId = roomId, roomEnds = signingEnd())
            check(transport.publishConfirmed(event)) { "No relay confirmed the meeting change" }
        }
        receiveMeeting(body, identity.participant, sentAt)
    }
    /** On the authority's device, post a policy that is on again every
     *  [MEETING_REPOST_SECONDS], so somebody who arrives hours in still reads
     *  it from the control log. Restarted by every newer policy. */
    private fun scheduleMeetingRepost() {
        if(!moderator)return
        synchronized(this) {
            meetingRepost?.cancel()
            if(closed)return
            meetingRepost=scope.launch {
                while(isActive) {
                    delay(MEETING_REPOST_SECONDS*1000)
                    val signed=meeting.state.value.policy?.takeIf{it.policy.on}?:return@launch
                    if(closed)return@launch
                    runCatching {
                        transport.publish(encodeChatEvent(encodeMeetingOp(signed),identity.participant,identity.credential,trafficRoomId,trafficRoomKey,
                            identity.deviceSecretKey,now(),channel="control",credentialRoomId=roomId,roomEnds=signingEnd()))
                    }
                }
            }
        }
    }
    suspend fun open() = supervisorScope {
        followCallStudio()
        // Moderation and other signed room controls must keep working even
        // when the assignment journal cannot verify complete relay history.
        val controls = async {
            settleLogo()
            refreshActions()
        }
        val assignments = async { journal.open() }
        joinAll(controls, assignments)
        assignments.await()
        controls.await()
    }
    suspend fun refreshActions() = discoveryMutex.withLock {
        check(!closed) {"This room has closed"}
        val id=trafficRoomId;val key=trafficRoomKey;val epoch=trafficEpoch
        if(collector?.isActive!=true) {
        val address=deriveChatChannel(id,key,"control")
        val filters=listOf(Filter(kinds=listOf(KIND_CHAT),tags=mapOf("#d" to listOf(address.id))))
        collector=scope.launch(start=CoroutineStart.UNDISPATCHED) {
            try { transport.subscribe(filters).collect { event -> if(!closed)decodeChatEvent(event,id,key,now(),policy,"control",credentialRoomId=roomId)?.let{receive(it,epoch)} } }
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){mutableError.value="Agent discovery disconnected. Refresh when the room reconnects."}
        }
        // Stored discovery may be absent; the explicit request also reaches a
        // host that joined after this query. History itself is never a job.
        try {transport.queryAvailable(filters).sortedWith(compareBy({it.createdAt},{it.id})).forEach {decodeChatEvent(it,id,key,now(),policy,"control",credentialRoomId=roomId)?.let{message->receive(message,epoch)}}}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){mutableError.value="Stored agent discovery is unavailable; requesting current actions."}
        maybeRepostRoomRelays()
        maybeRepostRoomStorage()
        // The keeper of a room made on a node names it within seconds rather
        // than a minute in, so a maker that closes soon after has still named
        // it for everybody. A room moved onto a node keeps its own timing.
        if(!nameCarryScheduled) { nameCarryScheduled=true
            if(firstName!=null&&nodeRoom?.existing==null)scheduleNameCarry(3_000L,5_000L) else scheduleNameCarry(30_000L,30_000L) }
        if(!logoCarryScheduled) { logoCarryScheduled=true;scheduleLogoCarry(30_000L,30_000L) }
        }
        check(!closed) {"This room has closed"}
        val request=encodeChatEvent("{\"op\":\"catalogue?\"}",identity.participant,identity.credential,id,key,identity.deviceSecretKey,now(),channel="control",credentialRoomId=roomId,roomEnds=signingEnd())
        check(transport.publishConfirmed(request)) {"No relay confirmed the agent discovery request"}
        mutableError.value=null
    }
    /** Move onto [epoch]'s keys. The room's name is worked out again, since
     *  a rename read under the epoch left may no longer count, and carried
     *  into the new epoch a few seconds later by whichever member gets there
     *  first. */
    suspend fun rekey(id:String,key:ByteArray,epoch:Int=trafficEpoch+1) {
        require(id.matches(Regex("[0-9a-f]{64}"))&&key.size==32)
        check(!closed) {"This room has closed"}
        collector?.cancelAndJoin();collector=null
        studioCollector?.cancelAndJoin()
        studioCollector = null
        synchronized(recordingTrafficLock) {
            trafficRoomId=id;trafficRoomKey=key.copyOf();trafficEpoch=epoch
            invitationAdminsAt = Long.MIN_VALUE
            mutableInvitationCloseKeeper.value = null
            // Heard again at the new key, or not at all.
            mutableKeeperRunning.value = false
        }
        mutableStudioRoles.value = null
        mutableStudioEdits.value = emptyList()
        followCallStudio()
        settleName()
        settleLogo()
        scheduleNameCarry(3_000L,12_000L)
        scheduleLogoCarry(3_000L,12_000L)
        synchronized(catalogues) {
            catalogues.clear()
            mutableActions.value = emptyList()
            mutableAgentOffers.value = emptyList()
        }
        try { journal.rekey(id,key) }
        catch (_:StoredHistoryUnavailableException) {
            // The journal already moved its traffic key and refused readiness.
            // Mesh cannot prove complete assignment history; this must neither
            // revive work publication nor strand the authenticated chat epoch.
            check(!journal.state.value.ready && !journal.state.value.historyComplete)
            mutableError.value="Shared work is unavailable on this connection. Room chat can continue."
        }
        val address=deriveChatChannel(id,key,"control")
        val filters=listOf(Filter(kinds=listOf(KIND_CHAT),tags=mapOf("#d" to listOf(address.id))))
        collector=scope.launch(start=CoroutineStart.UNDISPATCHED) {
            try {transport.subscribe(filters).collect {event -> if(!closed)decodeChatEvent(event,id,key,now(),policy,"control",credentialRoomId=roomId)?.let{receive(it,epoch)}}}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){mutableError.value="Agent discovery disconnected. Refresh when the room reconnects."}
        }
    }
    fun close() {closed=true;journal.close();collector?.cancel();studioCollector?.cancel();liveRecordingCollector?.cancel();participantRecordingCollector?.cancel();recordingRepost?.cancel();synchronized(names){nameCarry?.cancel()};synchronized(logos){logoCarry?.cancel()};synchronized(this){meetingRepost?.cancel()};mutableActions.value=emptyList();mutableAgentOffers.value=emptyList()
        synchronized(recordingTrafficLock) { mutableInvitationCloseKeeper.value = null; knockExpiry?.cancel(); mutableKnocks.value = emptyList() }
    }
}
