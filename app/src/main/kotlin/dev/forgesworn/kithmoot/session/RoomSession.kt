package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.MlKem768
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.CALL_STUDIO_CHANNEL
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.NodeRooms
import dev.forgesworn.kithmoot.protocol.NODE_HORIZON_SECONDS
import dev.forgesworn.kithmoot.node.NodeRoomTransport

import dev.forgesworn.kithmoot.protocol.KIND_ROOM_REKEY
import dev.forgesworn.kithmoot.protocol.KIND_ROOM_REKEY_SHARD
import dev.forgesworn.kithmoot.protocol.KIND_EPOCH_GRANT
import dev.forgesworn.kithmoot.protocol.KIND_EPOCH_REQUEST
import dev.forgesworn.kithmoot.protocol.Lane
import dev.forgesworn.kithmoot.protocol.laneOfRelays
import dev.forgesworn.kithmoot.protocol.KIND_ROSTER
import dev.forgesworn.kithmoot.protocol.KIND_ROOM_DESCRIPTOR
import dev.forgesworn.kithmoot.protocol.SpryKey
import dev.forgesworn.kithmoot.protocol.SpryOffer
import dev.forgesworn.kithmoot.protocol.SpryDescriptor
import dev.forgesworn.kithmoot.protocol.decodeSpryDescriptor
import dev.forgesworn.kithmoot.protocol.encodeSpryDescriptor
import dev.forgesworn.kithmoot.protocol.EpochKeys
import dev.forgesworn.kithmoot.protocol.RekeyNotice
import dev.forgesworn.kithmoot.protocol.RekeyRecipient
import dev.forgesworn.kithmoot.protocol.EPOCH_MAX_AGE_SECONDS
import dev.forgesworn.kithmoot.protocol.EpochGrant
import dev.forgesworn.kithmoot.protocol.RoomEpoch
import dev.forgesworn.kithmoot.protocol.LeftEpoch
import dev.forgesworn.kithmoot.protocol.MAX_HISTORY_EPOCHS
import dev.forgesworn.kithmoot.protocol.decodeRekeyEvent
import dev.forgesworn.kithmoot.protocol.decodeRekeyShardEvent
import dev.forgesworn.kithmoot.protocol.decodeEpochGrant
import dev.forgesworn.kithmoot.protocol.deriveEpoch
import dev.forgesworn.kithmoot.protocol.encodeEpochRequest
import dev.forgesworn.kithmoot.protocol.peekRekeyEpoch
import dev.forgesworn.kithmoot.protocol.readRekeyCommit
import dev.forgesworn.kithmoot.protocol.encodeRekeyEvent
import dev.forgesworn.kithmoot.protocol.encodeRekeyEvents
import dev.forgesworn.kithmoot.protocol.verifiedPqSealEk
import dev.forgesworn.kithmoot.protocol.HISTORY_WINDOW_SECONDS
import dev.forgesworn.kithmoot.protocol.KIND_MEMBER_EPOCH_GRANT
import dev.forgesworn.kithmoot.protocol.KIND_MEMBER_EPOCH_REQUEST
import dev.forgesworn.kithmoot.protocol.MemberEpochGrant
import dev.forgesworn.kithmoot.protocol.decodeMemberEpochGrant
import dev.forgesworn.kithmoot.protocol.encodeMemberEpochRequest
import dev.forgesworn.kithmoot.protocol.KIND_SIGNAL_WRAP
import dev.forgesworn.kithmoot.protocol.SIGNAL_MAX_AGE_SECONDS
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.DecodeDeliveryReceiptOptions
import dev.forgesworn.kithmoot.protocol.DeliveryReceiptStream
import dev.forgesworn.kithmoot.protocol.EncodeDeliveryReceiptOptions
import dev.forgesworn.kithmoot.protocol.KIND_DELIVERY_RECEIPT
import dev.forgesworn.kithmoot.protocol.decodeDeliveryReceipt
import dev.forgesworn.kithmoot.protocol.encodeDeliveryReceipt
import dev.forgesworn.kithmoot.protocol.CALL_BELL_TTL_SECONDS
import dev.forgesworn.kithmoot.protocol.CallBellState
import dev.forgesworn.kithmoot.protocol.CallMembership
import dev.forgesworn.kithmoot.protocol.EncodeCallBellOptions
import dev.forgesworn.kithmoot.protocol.encodeCallBellEvent
import dev.forgesworn.kithmoot.protocol.callBellListenTags
import dev.forgesworn.kithmoot.protocol.decodeCallBellEvent
import dev.forgesworn.kithmoot.protocol.KIND_CALL_BELL
import dev.forgesworn.kithmoot.protocol.KindredProof
import dev.forgesworn.kithmoot.protocol.Room
import dev.forgesworn.kithmoot.protocol.RoomPolicy
import dev.forgesworn.kithmoot.protocol.KindredTier
import dev.forgesworn.kithmoot.protocol.CredentialCheck
import dev.forgesworn.kithmoot.protocol.verifyDeviceCredential
import dev.forgesworn.kithmoot.protocol.RosterEntry
import dev.forgesworn.kithmoot.protocol.RtpPresence
import dev.forgesworn.kithmoot.protocol.SignedRtpCall
import dev.forgesworn.kithmoot.protocol.RecordingNotice
import dev.forgesworn.kithmoot.protocol.RecordingView
import dev.forgesworn.kithmoot.protocol.recordingView
import dev.forgesworn.kithmoot.protocol.LiveRecordingState
import dev.forgesworn.kithmoot.protocol.verifyLiveRecordingState
import dev.forgesworn.kithmoot.protocol.verifyParticipantRecordingState
import dev.forgesworn.kithmoot.protocol.ScreenAnnotation
import dev.forgesworn.kithmoot.protocol.LocalAddressPrivacy
import dev.forgesworn.kithmoot.protocol.SignalBody
import dev.forgesworn.kithmoot.protocol.SignalGuard
import dev.forgesworn.kithmoot.protocol.TrackRef
import dev.forgesworn.kithmoot.protocol.UnwrappedSignal
import dev.forgesworn.kithmoot.protocol.decodeRosterEvent
import dev.forgesworn.kithmoot.protocol.encodeRosterEvent
import dev.forgesworn.kithmoot.protocol.evaluateAccess
import dev.forgesworn.kithmoot.protocol.isValidScreenAnnotation
import dev.forgesworn.kithmoot.protocol.RELAY_TEST_SIGNALS_PER_WINDOW
import dev.forgesworn.kithmoot.protocol.SIGNAL_RELAY_TEST
import dev.forgesworn.kithmoot.protocol.SIGNAL_RELAY_TEST_RESULT
import dev.forgesworn.kithmoot.protocol.unwrapSignal
import dev.forgesworn.kithmoot.protocol.wrapSignal
import dev.forgesworn.kithmoot.crypto.SecureTimingRandom
import dev.forgesworn.kithmoot.epoch.EpochOpening
import dev.forgesworn.kithmoot.epoch.epochOpening
import dev.forgesworn.kithmoot.epoch.MemberDeskDecision
import dev.forgesworn.kithmoot.epoch.MemberEpochDesk
import dev.forgesworn.kithmoot.epoch.EpochVault
import dev.forgesworn.kithmoot.epoch.EpochPhase
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import dev.forgesworn.kithmoot.relay.publishConfirmedBounded
import dev.forgesworn.kithmoot.relay.PublicationUnconfirmedException
import dev.forgesworn.kithmoot.relay.PublicationNotOfferedException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withTimeout
import java.util.TreeMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock as withStateLock
import kotlin.random.Random

/** One message kept on this phone and not yet in the room's log, as the chat lists it. */
data class PendingChat(val id: String, val text: String, val messageId: String, val state: PendingChatState, val editable: Boolean, val sentAt: Long,
    /** When automatic offers of this message stop: a day after writing, or when the credential or proof inside it
     *  ends, if sooner. After it, only Retry sends it, signed afresh. */
    val autoUntil: Long = sentAt + UNSENT_AUTO_RETRY_LIMIT_SECONDS)

private const val CHAT_CONFIRM_TIMEOUT_MS = 75_000L
/** How long a delivery receipt waits for a relay's OK before it is tried again on the writer's next turn. */
private const val RECEIPT_CONFIRM_TIMEOUT_MS = 15_000L
/** The most receipts a subscription asks a relay for: the web's `MAX_DELIVERY_RECEIPTS_FETCHED`. */
internal const val MAX_DELIVERY_RECEIPTS_FETCHED = 1_000
// Recording controls must release a refused notice promptly so an explicit
// retry can confirm the retained stop, independently of the chat send budget.
private const val RECORDING_CONFIRM_TIMEOUT_MS = 15_000L
private const val DEFAULT_EPOCH_SETTLE_MS = 1_500L
private const val EPOCH_RECOVERY_TIMEOUT_MS = 30_000L
/**
 * How long a device the room does not know keeps asking on its own to be let in: as long as
 * the maker's card for it is kept up, since every ask raises it again at most once a minute.
 */
const val LET_IN_WAIT_SECONDS = 10L * 60
/** The first ask again after a knock, as soon as the web's `EPOCH_RETRY_MS`. */
internal const val LET_IN_FIRST_ASK_MS = 5_000L
/** The widest gap between asks, and so the longest wait after somebody lets this device in. */
internal const val LET_IN_LAST_ASK_MS = 15_000L
/** The most other devices a session remembers seeing, oldest forgotten first. */
private const val MAX_DEVICES_SEEN = 1024
/** The biggest rekey frame a relay is sent: the web's `MAX_REKEY_EVENT_BYTES`. */
internal const val MAX_REKEY_EVENT_BYTES = 64 * 1024

/**
 * Encode a rekey for as many of [ordered] as fit in [maxBytes], keeping those at the front;
 * a device cut off asks the room's desk when it is next online. Nothing is cut when even no
 * recipients would not fit. The web's `capRecipients`.
 */
internal fun capRekeyRecipients(ordered: List<String>, maxBytes: Int = MAX_REKEY_EVENT_BYTES, encode: (List<String>) -> NostrEvent): NostrEvent {
    fun frameBytes(event: NostrEvent) = "[\"EVENT\",${event.toJson()}]".toByteArray(Charsets.UTF_8).size
    var n = ordered.size
    var event = encode(ordered)
    var size = frameBytes(event)
    if (size <= maxBytes || n == 0) return event
    val base = frameBytes(encode(emptyList()))
    if (base > maxBytes) return event
    while (size > maxBytes && n > 0) {
        val each = maxOf(1.0, (size - base).toDouble() / n)
        n = maxOf(0, n - maxOf(1, kotlin.math.ceil((size - maxBytes) / each).toInt()))
        event = encode(ordered.take(n))
        size = frameBytes(event)
    }
    return event
}
/** How long an unprompted epoch question waits for an answer: the web client's request timeout. */
private const val EPOCH_PROBE_TIMEOUT_MS = 20_000L
/** How often a fresh member epoch request goes out while an epoch question is open: fold-kit's `retryMs`. */
private const val MEMBER_EPOCH_RETRY_MS = 4_000L
/** How long the first member request waits for the relays to replay the room's rekeys, so the rollback floor is known. */
private const val REKEY_REPLAY_WAIT_MS = 1_500L
/** How many of this device's member request ids a grant may answer. */
private const val MEMBER_EPOCH_REQUESTS_KEPT = 16
/** What a device waiting to be let in is told (kithmoot#207), as the web client says it. */
const val WAITING_TO_BE_LET_IN = "Waiting for somebody in this room to let you in"

/**
 * How recently another endpoint must have been heard from for its say-so
 * about a call to count, in seconds: two heartbeats and five seconds over,
 * so one lost or late heartbeat never makes a live call look dead. A live
 * call that looked dead would be offered to nobody, and the next person to
 * press Call would start a second call beside it. Kept above two
 * [SessionTiming.heartbeatIntervalMs] (a test holds it there): if heartbeats
 * slow, as [SessionTiming.presenceTtlSeconds] allows, this must grow with
 * them.
 *
 * Presence lives for [SessionTiming.presenceTtlSeconds], and a device that
 * vanishes without a farewell (a crashed app, a phone that lost its signal)
 * goes on saying it is on its call for that long. Pressing Call in that
 * window used to join the dead call: the device sent an `answer` bell rather
 * than a `start`, the call's `since` was already old, and nobody rang. A
 * call nobody has been heard on for this long is not offered, not joined and
 * not counted when deciding which bell to ring. A device whose media
 * connection to this one is up is heard by that fact, as it is for presence.
 * Matches `CALL_HEARD_SECONDS` in the web client.
 */
const val CALL_HEARD_SECONDS = 45L

/**
 * The timings that govern presence. All of them are guesses that can be tuned;
 * none of them changes what is correct.
 */
data class SessionTiming(
    /**
     * The window a re-announce is scattered across.
     *
     * When one device joins a room of twenty, all twenty are about to answer it
     * at once. Spreading the answers over a jitter window turns a burst that a
     * relay will rate-limit into a trickle it will accept.
     */
    val announceJitterMs: Long = 750,
    /**
     * How often a device restates that it is still here. Stays at 20 seconds
     * while clients that lapse presence at 75 are still in use; see
     * [presenceTtlSeconds].
     */
    val heartbeatIntervalMs: Long = 20_000,
    /**
     * How long a device stays in the roster after its last heartbeat.
     *
     * 100 seconds, up from 75, so that heartbeats can later slow to one every
     * 30 seconds and still leave room for two to be lost. The lapse is the
     * reader's half and the interval the sender's, so the interval only
     * changes once readers have moved. Matches `PRESENCE_TTL_SECONDS` in the
     * web client.
     */
    val presenceTtlSeconds: Long = 100,
    val sweepIntervalMs: Long = 5_000,
    /** See [CALL_HEARD_SECONDS]. */
    val callHeardSeconds: Long = CALL_HEARD_SECONDS,
    /** How many chat lines are kept in memory. */
    val chatHistory: Int = 500,
    /** Advance just the first restatement by up to half an interval. */
    val heartbeatAdvanceMs: Long = 0,
)

/** Which singular roles this device holds, and who holds them if not us. */
data class LocalRoles(
    val holdsMic: Boolean = false,
    val holdsMonitor: Boolean = false,
    val micDevice: String? = null,
    val monitorDevice: String? = null,
)

/**
 * A screen-share drawing, attributed to the participant it came from -
 * every device of theirs, and every stroke of theirs however it arrived,
 * carries the same participant key, so a colour and a name label stay one
 * person's rather than one wire event's. Mirrors the web client's
 * `RemoteAnnotation` (`src/mesh.ts`).
 */
data class RemoteAnnotation(val participant: String, val device: String, val annotation: ScreenAnnotation)

/**
 * A relay outside test message from another device in the roster: a host's
 * `relay-test` request or a tester's `relay-test-result`, its shape already
 * checked by [unwrapSignal] (see `RelayTest.kt`). [createdAt] is the sender's
 * signed inner time. The web's `RemoteRelayTest` (`src/mesh.ts`).
 */
data class RemoteRelayTest(val participant: String, val device: String, val createdAt: Long, val type: String, val relayTest: kotlinx.serialization.json.JsonObject)

/** One present device as a Spry registrar or voucher sees it ([RoomSession.spryRoster]).
 *  [spryKey] is null for a client that predates the field, or a malformed claim. */
data class SpryRosterRow(val device: String, val participant: String, val spryKey: String?, val agent: Boolean, val call: String? = null)
data class ReceivedLiveRecording(val state: LiveRecordingState, val sentAt: Long,
    val participant: String? = null, val device: String? = null, val call: String? = null)

enum class EpochGateResult { COMMITTED, PENDING }

/**
 * How many epochs a session has left it still reads chat on: fold-kit's `MAX_HISTORY_EPOCHS`,
 * as the web client's `MAX_PAST_EPOCHS` is. Sixteen, so a weekly scheduled rekey and the odd
 * removal still leave the last month readable; [keepPastLocked] also drops any left longer ago
 * than chat is kept, which is the history window's other half.
 */
const val MAX_PAST_EPOCHS = MAX_HISTORY_EPOCHS

/**
 * This session moved from epoch [from] straight to [to] without the keys of
 * the epochs between, so whatever was said in them cannot be read here. [at]
 * is unix seconds. The web client's `EpochGap`.
 */
data class EpochGap(val from: Int, val to: Int, val at: Long)

/**
 * Two rekeys signed by the room's authority for one epoch: [kept] is the
 * event this device follows, [other] the one it does not. Whoever followed
 * [other] is in a different room, however alike the two look. The web
 * client's `EpochConflict`.
 */
data class EpochConflict(val epoch: Int, val kept: String, val other: String)

/** An epoch this session has left, and when it was left (unix seconds). */
class PastEpoch(val keys: EpochKeys, val leftAt: Long)

sealed interface RoomEpochState {
    /** [scheduled]: entered by a scheduled turn of the key (`RekeyNotice.scheduled`), which is not announced. */
    data class Active(val epoch: Int, val trafficRoom: String, val scheduled: Boolean = false) : RoomEpochState
    /** [scheduled]: as on [Active]; a catch-up after a gap never is. */
    data class Updating(val epoch: Int, val scheduled: Boolean = false) : RoomEpochState
    /** [waitingToBeLetIn]: the authority answered that the room does not know this participant
     *  yet (kithmoot#207). Not a refusal; a member lets them in, and asking again then works. */
    data class RecoveryNeeded(val expectedEpoch: Int, val reason: String, val waitingToBeLetIn: Boolean = false,
        /** Waiting to be let in and still asking on its own, so nobody need press Retry: false
         *  once [LET_IN_WAIT_SECONDS] have passed with nobody letting this device in. */
        val askingOnItsOwn: Boolean = false) : RoomEpochState
    data class Removed(val epoch: Int) : RoomEpochState
    data class Closed(val epoch: Int) : RoomEpochState
}

/**
 * One device's participation in one room.
 *
 * The behaviour that matters, and the reason this is not just a subscription
 * wrapper, is **announce-and-respond**. Roster events are kind 20461, which is
 * in the ephemeral range: relays do not store them and will not replay them to
 * a new subscriber. A device that joins and only listens therefore hears
 * nothing, forever, because everyone else already announced before it arrived.
 *
 * So an arriving device announces, and every device already present answers by
 * re-announcing itself. Without the answer, whoever joins second sees an empty
 * room. With a naive answer, every answer looks like an arrival to somebody and
 * the room melts down into an announce storm. Both failure modes are guarded
 * here and both are covered by tests.
 */
class RoomSession(
    val room: Room,
    val identity: RoomIdentity,
    private val transport: RoomTransport,
    private val scope: CoroutineScope,
    private val timing: SessionTiming = SessionTiming(),
    /** Unix seconds, as the wire format uses. */
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    /** Milliseconds, for chat's `sentAtMs`; written only when it agrees with [now]'s second. */
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val random: Random = SecureTimingRandom(),
    private val policy: RoomPolicy? = null,
    private val proof: KindredProof? = null,
    /**
     * The room's authority: the root inviter from the join link, and the only
     * key whose rekey this client believes.
     *
     * Null for a legacy link that carries no inviter, in which case a room
     * that moves on is simply a room that goes quiet - which is the
     * behaviour this exists to replace, and cannot be replaced without
     * somebody to trust. See `peekRekeyEpoch`.
     */
    private val authority: String? = null,
    initialEpoch: EpochKeys = EpochKeys(0, room.roomId, room.roomKey),
    private val epochSettleMs: Long = DEFAULT_EPOCH_SETTLE_MS,
    private val epochGate: (suspend (NostrEvent, RekeyNotice) -> EpochGateResult)? = null,
    private val onEpochApplied: suspend (RekeyNotice, EpochKeys) -> Unit = { _, _ -> },
    private val onEpochBlocked: () -> Unit = {},
    private val onEpochReady: (EpochKeys) -> Unit = {},
    /** Present only on the authority device; validates a request and returns its signed answer. */
    private val epochResponder: (suspend (NostrEvent) -> NostrEvent?)? = null,
    /**
     * The member desk (`MemberEpochResponder`): lets this device, while in step at an epoch
     * above 0, bring another member's device up to date when the authority's device is away.
     * Null where the room is not followed, on the authority device, and in anonymous rooms.
     */
    private val memberEpochDesk: MemberEpochDesk? = null,
    /**
     * Epoch secrets and authority rekeys this session has learnt, for the member desk to hand
     * on later: every authority-signed rekey the relays show, every epoch a member grant
     * proved, and every left epoch an authority grant handed over (`passed`). The third
     * argument says when each such epoch was left, where no kept rekey out of it will.
     * Advisory; see `EpochVault.remember`.
     */
    private val onEpochHistory: suspend (List<RoomEpoch>, List<NostrEvent>, Map<Int, Long>) -> Unit = { _, _, _ -> },
    /**
     * The epoch the responder that admitted this device said the room is at
     * (`RoomAdmission.epoch`), or one this device was told earlier and has not
     * reached. Above [initialEpoch], the session asks the authority for it
     * before it says anything, as the web client's `expectedEpoch` does. See
     * [epochOpening].
     */
    private val expectedEpoch: Int? = null,
    /** Fresh live admission requires the pinned root even at epoch zero. */
    private val requireFreshEpoch: Boolean = false,
    private val freshEpochTimeoutMs: Long = 20_000,
    /**
     * Whether, told nothing newer, the session may ask the authority once as
     * it opens whether the room has moved on. Off by default; the app turns it
     * on for rooms whose traffic shape does not matter (not a quiet room).
     */
    private val epochProbe: Boolean = false,
    /** The host-approved route renews access through its own invitation. */
    private val epochCatchUp: Boolean = true,
    /**
     * The room's keeper is its desk (an owner-approved grant's `desk: "authority"`): catching
     * up asks the authority alone, never the room's members (fold-kit's
     * `epochCatchUp: 'authority'`). A keeper that asks first hands its key only to people it
     * knows, which a member's desk cannot tell.
     */
    authorityOnlyCatchUp: Boolean = false,
    /**
     * A device-local, encrypted metadata catalogue for the signed-in person's
     * verified outer events. It is deliberately not a relay operation.
     */
    private val onVerifiedOwnEvent: (NostrEvent) -> Unit = {},
    private val onHistoryMessage: (Int, ChatMessage) -> Unit = { _, _ -> },
    /**
     * `false` never publishes a call bell (kind 1464) when this device is
     * the first onto a call or the last off it - a test-only escape hatch,
     * mirroring the web client's `callBell` option in `session.ts`.
     */
    private val callBellEnabled: Boolean = true,
    private val chatOutbox: PendingChatOutbox? = null,
    /**
     * A conference room's end, unix seconds: every event this session signs
     * carries a NIP-40 `expiration` no later than it, so relays drop the
     * room's traffic when it ends. Null for a room that does not end, whose
     * events are unchanged. See `withRoomExpiration`.
     */
    ends: Long? = null,
    /**
     * Epochs this device left before this session opened, rebuilt from the
     * epoch history it kept (`pastEpochsFor`), so a room reopened after a
     * rekey still reads a message that lands late on the epoch just left, as
     * the web client rebuilds its left epochs on opening. Held to the same
     * age and count limits as an epoch left while open.
     */
    initialPastEpochs: List<PastEpoch> = emptyList(),
    /** Everybody the room's rekeys have removed, as the epoch journal holds them: refused on [initialPastEpochs]. */
    initialRemoved: Collection<String> = emptyList(),
    /**
     * The authority's member list (kithmoot#207), each time a rekey this session follows, or an
     * answer that brings it up to date, carries one: what this device's desk then knows.
     */
    private val onMembers: suspend (List<String>) -> Unit = {},
    /**
     * Renews this device's credential while the room is open (see
     * `RoomCredentialRenewal.kt`). Null where it cannot be renewed here: a
     * paired device, whose credential only its main device can renew.
     */
    private val credentialRenewer: RoomCredentialRenewer? = null,
    /**
     * Whether the relays kept this device's own messages: the one tick (see
     * `DeliveryState.kt`). Null shows none, as on a route with no relay to ask.
     */
    private val delivery: DeliveryTicks? = null,
    /** A quiet room: chat rides drops, so the drop being accepted is the whole of one tick. */
    private val deliveryInDrops: Boolean = false,
    /**
     * Says which messages reached this device (kind 1465, see
     * `DeliveryReceiptWriter.kt`). Null sends none. Never used in a quiet
     * room, where a bare receipt would say in the open that a device there
     * just received something.
     */
    private val receiptWriter: DeliveryReceiptWriter? = null,
    /**
     * Who has confirmed this person's own messages, the two ticks (see
     * `DeliveredLedger.kt`). Given, the chat subscription asks for receipts
     * too. Null reads none, as in a quiet room.
     */
    private val deliveredLedger: DeliveredLedger? = null,
    /** Somebody blocked on this phone: their receipts never count. */
    private val blockedParticipant: (String) -> Boolean = { false },
    /** Signed node profile; requires its sole scoped transport as one unit. */
    val nodeRoom: NodeRoomRecord? = null,
    requireFleetwing: Boolean = false,
    /** A separate, authority-signed store may serve a node room. */
    private val allowNodeAttachment: (ChatAttachment) -> Boolean = { false },
    private val mlsChatHeld: () -> Boolean = { false },
    /** Long messages require an ordinary internet route for this session. */
    private val constrainedChatTransport: Boolean = false,
) {

    init {
        nodeRoom?.let { record ->
            val pinned = requireNotNull(NodeRooms.read(record.wire, now(), record.authority))
            require(pinned.room == room.roomId && pinned.authority == authority && pinned.endsAt == ends)
            require(boundNode(pinned)) { "Node rooms need their pinned transport" }
            require(pinned.existing != null || memberEpochDesk == null && !epochProbe && policy?.quiet != true) { "Node rooms use only the keeper desk" }
        }
    }
    private fun boundNode(record: NodeRoomRecord): Boolean = when (transport) {
        is NodeRoomTransport -> transport.boundTo(record, identity.devicePubkey)
        is QuietTransport -> record.existing != null && policy?.quiet == true && transport.boundNode(record, identity.devicePubkey)
        else -> false
    }
    // An untimed node room limits retention from the signed event's own timestamp.
    // A second clock read here can put a valid event one second over that limit.
    private fun signingEnd(at: Long): Long? = if (nodeRoom == null || nodeRoom.existing != null) ends else minOf(at + NODE_HORIZON_SECONDS, ends ?: Long.MAX_VALUE)
    private fun requireFilesAllowed(attachments: List<ChatAttachment>, artwork: List<ChatArtwork>) {
        require(nodeRoom == null || nodeRoom.existing != null || attachments.all(allowNodeAttachment) && artwork.isEmpty()) { "Files are off in this node room" }
    }
    private val lock = ReentrantLock()
    private val epochMutex = Mutex()
    private var activeEpoch = initialEpoch
    @Volatile private var ends: Long? = ends

    /** Apply a deadline learned during this visit to subsequent signed room traffic. */
    fun learnRoomEnd(end: Long) = lock.withStateLock {
        require(end > 0)
        ends = minOf(ends ?: Long.MAX_VALUE, end)
    }

    private val pendingRekeys = TreeMap<Int, NostrEvent>()
    private val pendingRekeyShards = TreeMap<Int, MutableList<NostrEvent>>()
    private val peerCredentials = LinkedHashMap<String, NostrEvent>()
    private val peerPqSeals = LinkedHashMap<String, String>()
    @Volatile private var lastRekeyMode: String? = null
    /**
     * The rollback floor: the newest epoch an authority-signed rekey has been seen for on the
     * relays. A member grant short of it is refused, so a member removed at that epoch cannot
     * hold this device one epoch back on a key it still has. Read outside [epochMutex], since an
     * epoch question is asked while holding it.
     */
    private val rekeyFloor = java.util.concurrent.atomic.AtomicInteger(0)
    /** Completes once the relays have had [REKEY_REPLAY_WAIT_MS] to replay the room's rekeys. */
    private val rekeysReplayed = CompletableDeferred<Unit>()
    /** The authority's rekey this session followed into each epoch, by event id. Under [epochMutex]. */
    private val followed = HashMap<Int, String>()

    /** A rekey this session signed, from just before its first offer until this device has followed it. */
    private class HeldRekey(val epoch: Int, val epochId: String, val primary: NostrEvent, val parts: List<NostrEvent>) {
        /** A relay is known to have kept [primary]. */
        @Volatile var confirmed = false
    }

    /** Replaced under [epochMutex], set and let go on leaving under [lock]. In memory only. */
    @Volatile private var heldRekey: HeldRekey? = null
    internal val holdsUnconfirmedRekey: Boolean get() = heldRekey != null
    /**
     * Epochs this session has left and still reads chat on. A member whose
     * device has not followed the rekey yet, or a relay slow to deliver, still
     * lands a message on the epoch left; and a member's grant that carried
     * this device over epochs hands their keys too, so what was said in them
     * can be read. At most [MAX_PAST_EPOCHS], none left longer ago than chat
     * is kept. Under [lock].
     */
    private val pastEpochs = TreeMap<Int, PastEpoch>()
    /** Everybody a rekey this session followed removed, lower case: refused on the epochs left. Under [lock]. */
    private val removedParticipants = mutableSetOf<String>()
    private val chatIngestGuard = dev.forgesworn.kithmoot.protocol.ChatIngestGuard().apply {
        markKnownDevice(identity.devicePubkey)
    }
    private val chatDedupLock = Any()
    private val decodedChatEvents = object : LinkedHashMap<String, Boolean>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>): Boolean =
            size > (timing.chatHistory * 4).coerceAtLeast(2_000)
    }
    private val rejectedChatEvents = object : LinkedHashMap<String, Boolean>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>): Boolean =
            size > dev.forgesworn.kithmoot.protocol.ChatIngestGuard.REJECTED_EVENT_CAP
    }

    init {
        lock.withStateLock {
            for (past in initialPastEpochs.filter { it.keys.epoch < initialEpoch.epoch }) {
                keepPastLocked(listOf(past.keys), past.leftAt)
            }
            initialRemoved.forEach { removedParticipants += it.lowercase() }
        }
    }
    private val roster = linkedMapOf<String, RosterEntry>()

    /** Whether [participant] is in this room's roster now: they hold its current key. */
    fun hasParticipant(participant: String): Boolean = lock.withStateLock {
        roster.values.any { it.participant.equals(participant, ignoreCase = true) }
    }

    /** This device's Spry key in this room, announced as `spryKey` (protocol/SpryKey.kt). */
    val spryPublicKey: String by lazy { SpryKey.publicKeyHex(identity.deviceSecretKey) }

    /**
     * Each present device's Spry key claim, one row per device, this device
     * included: what a paired member's app registers with its node, and what
     * decides whether the room's grant may be sealed. Participants a rekey
     * removed are left out. A block on this phone never reaches the roster
     * (it is kept in the view model, for contacts and invitations), so a
     * blocked person's devices are here like anybody else's: a block is never
     * revealed, so it must not cost them the room's relay.
     */
    fun spryRoster(): List<SpryRosterRow> = lock.withStateLock {
        roster.values.filter { !it.left && it.participant.lowercase() !in removedParticipants }.map {
            SpryRosterRow(it.device, it.participant, it.spryKey, it.agent, it.call?.id)
        }
    }

    /** Current authorised source devices, independent of session-id support.
     * Offline or expired devices can ask the original keeper after updating. */
    internal fun nodeMigrationDevices(): List<NostrEvent> = lock.withStateLock {
        check(joined && publicationAllowed)
        val own = verifyDeviceCredential(identity.credential,room.roomId,now())
        require(own is CredentialCheck.Valid && own.device==identity.devicePubkey && own.participant==identity.participant)
        (roster.values.filter { !it.left && it.participant.lowercase() !in removedParticipants }.map {it.credential}+identity.credential)
            .filter { credential -> verifyDeviceCredential(credential,room.roomId,now()) is CredentialCheck.Valid }
            .distinctBy { credential -> (verifyDeviceCredential(credential,room.roomId,now()) as CredentialCheck.Valid).device }
    }

    /** Everybody a rekey this session followed removed, lower case. */
    fun removedParticipants(): Set<String> = lock.withStateLock { removedParticipants.toSet() }

    /** True while the authority's latest answer was that it does not know this participant. */
    @Volatile private var unknownHere = false
    private val letInWaitLock = Any()
    private var letInWait: Job? = null

    /**
     * Devices we have already answered.
     *
     * This one set is the whole loop guard. We answer a device the first time we
     * see it and never again, so an answer - which looks exactly like an
     * announce - cannot provoke another answer from someone who has already
     * answered us. The exchange settles after one round trip.
     */
    private val respondedTo = mutableSetOf<String>()

    /**
     * Devices that said goodbye, and when. An entry stamped at or before a
     * device's farewell is one a slower relay delivered late, and is not a
     * return; one stamped after it is a genuine rejoin, and is an arrival
     * again. Forgotten once the presence timeout has passed, by which point the
     * late entry would have lapsed anyway.
     */
    private val departed = mutableMapOf<String, Long>()

    /**
     * Every other device this session has seen speak for the room, from its
     * presence (a farewell or a stale entry still counts) and from the chat it
     * holds: device to participant and when, by the sender's clock capped at
     * ours. What a scheduled rekey is sealed to beyond the roster, so a member
     * offline through it still has a copy. The web's `recentCredentials`.
     */
    private val devicesSeen = linkedMapOf<String, Pair<String, Long>>()

    private fun noteSeenLocked(device: String, participant: String, at: Long) {
        val d = device.lowercase()
        if (d == identity.devicePubkey.lowercase()) return
        val seen = minOf(at, now())
        val held = devicesSeen[d]
        if (held != null && held.second >= seen) return
        devicesSeen.remove(d)
        devicesSeen[d] = participant.lowercase() to seen
        while (devicesSeen.size > MAX_DEVICES_SEEN) devicesSeen.remove(devicesSeen.keys.first())
    }

    /**
     * When each roster entry last arrived, by our clock. Presence is timed
     * from this rather than from the sender's timestamp, so a peer whose
     * clock runs slow is not treated as having gone quiet.
     */
    private val seenAt = mutableMapOf<String, Long>()

    /**
     * When each endpoint last said something new, by our clock, for deciding
     * whether a call it says it is on is still going - see
     * [CALL_HEARD_SECONDS]. Unlike [seenAt], a first sighting counts from when
     * the entry was stamped, not when it arrived: a relay replays the last
     * heartbeat of a device that died without a farewell to every new
     * subscriber, and that heartbeat is not news. A device whose clock runs
     * behind ours is judged a little early until its next heartbeat, which is
     * counted on our clock.
     */
    private val heardAt = mutableMapOf<String, Long>()

    /**
     * Whether the call engine has a working connection to a device. Set by
     * the engine; read under the session lock, so it must only read state,
     * never wait on the engine.
     */
    @Volatile var mediaConnected: (String) -> Boolean = { false }

    /**
     * Deduplication and rate limiting for signalling - two of the three rules
     * §3 of the design says are reused from NIP-AC. The third, staleness, is
     * applied inside [unwrapSignal].
     */
    private val signalGuard = SignalGuard()
    private val annotationGuard = SignalGuard(480)
    /** Relay tests have a budget of their own, far below a call's, so a test
     *  can neither starve the call nor be used to keep a device busy. */
    private val relayTestGuard = SignalGuard(RELAY_TEST_SIGNALS_PER_WINDOW)
    private val chatSeen = mutableSetOf<String>()
    private val chatSendGate = Mutex()
    private val inFlight = java.util.Collections.synchronizedSet(HashSet<String>())
    private val _pendingChats = MutableStateFlow<List<PendingChat>>(emptyList())
    private val chatLog = mutableListOf<ChatMessage>()
    private val chatSenderTimes = linkedMapOf<String, MutableList<Long>>()

    private var responseJob: Job? = null
    private val jobs = mutableListOf<Job>()
    private val trafficJobs = mutableListOf<Job>()
    private val watchedCall = MutableStateFlow<CallMembership?>(null)
    private val _ringDeclines = MutableStateFlow<Map<String, String>>(emptyMap())
    internal val ringDeclines: StateFlow<Map<String, String>> = _ringDeclines.asStateFlow()
    private var joined = false
    private var settled = false
    @Volatile private var publicationAllowed = false
    @Volatile private var keeperStartupHeld = false
    private var keeperTransitionFrom: RoomEpochState.Active? = null
    private fun trafficAllowed() = publicationAllowed && !keeperStartupHeld && (nodeRoom == null || boundNode(nodeRoom))

    /** Set once this room is known to have moved to its node and this device is
     *  still waiting to be let in there. What the person sends is kept in the
     *  outbox and offered to nobody on this route; the session on the node offers
     *  it. Following the move opens a new session, so only [releaseChatHold] clears it. */
    @Volatile private var heldForMove = false
    val chatHeldForMove: Boolean get() = heldForMove
    fun holdChatForMove() {
        if (nodeRoom != null || heldForMove) return
        heldForMove = true
        scope.launch { runCatching { refreshPendingChats() } }
    }
    /** Let in at the node, but staying on this route until a call ends: the people on
     *  that call are here too, so what the person sends goes here as normal meanwhile. */
    fun releaseChatHold() {
        if (!heldForMove) return
        heldForMove = false
        scope.launch { runCatching { refreshPendingChats() } }
    }

    /** Set before join and synchronously on foreground-owner withdrawal. */
    internal fun holdKeeperStartup() = lock.withStateLock { keeperStartupHeld = true }

    internal fun releaseKeeperStartup(stableRoom: String, root: String, participant: String, device: String,
        stillAllowed: () -> Boolean = { true }) {
        val released = lock.withStateLock {
            if (!stillAllowed()) { keeperStartupHeld = true; return@withStateLock false }
            require(keeperProfileMatches(stableRoom, root, participant, device) && publicationAllowed &&
                _epochState.value is RoomEpochState.Active)
            keeperStartupHeld.also { keeperStartupHeld = false }
        }
        // The keeper checks itself every few seconds and says so here each time.
        // Announcing on every check filled a Bluetooth link with 6 KB of
        // presence every five seconds, so nobody could join through it.
        if (released) announceIfPublishing()
    }
    @Volatile private var freshJoinJob: Job? = null
    /** Joining through the phone that keeps the room: a last look at the link
     * before anything is sent. Null for every other join. */
    private var liveEntryCheck: (() -> Unit)? = null
    private var liveGrantExpiresAt: Long? = null
    @Volatile private var transportBlocked = false

    private val signedMediaChosen = requireFleetwing
    /** The room's node forwards its calls. Once known it stays so: this
     * device never connects to anybody here directly again. */
    @Volatile internal var forwardsCalls: Boolean = false
        private set
    /** Every device on the call has to sign and encrypt its media, by this
     * person's own choice or because a node forwards it. */
    val requireFleetwing: Boolean get() = signedMediaChosen || forwardsCalls
    private var fleetwingReady = false
    private var legacySignedJoin: String? = null

    /** Only mark support after the native library and both codecs are available.
     * A room may already have a call when the media engine finishes starting. */
    internal fun enableFleetwingSupport() {
        val active = lock.withStateLock {
            if (fleetwingReady || requireFleetwing || !CALL_PROFILE_2_ENABLED) return@withStateLock false
            fleetwingReady = true
            callJoin != null
        }
        if (active) { recompute(); announceIfPublishing(reply = true) }
    }

    internal fun forwardCalls() {
        val changed = lock.withStateLock {
            check(nodeRoom != null && nodeRoom.existing == null)
            if (forwardsCalls) return@withStateLock false
            forwardsCalls = true
            tracks = emptyList()
            claimsWithheld = true
            refreshRecordingCaptureStateLocked()
            true
        }
        if (changed) { recompute(); announceIfPublishing() }
    }

    /** Sealed call messages for this device, just as they came. Only the
     * forwarded call reads them, and it checks each one for itself. The buffer
     * holds the keys of a full call arriving at once, several times over. */
    private val _callWraps = MutableSharedFlow<NostrEvent>(replay = 0, extraBufferCapacity = 256)
    internal val callWraps: SharedFlow<NostrEvent> = _callWraps.asSharedFlow()

    private var tracks: List<TrackRef> = emptyList()
    private var rtpTrackOwner: SignedRtpCall.Active? = null
    private var retiredRtpReferences = emptyMap<String, Set<String>>()

    internal fun retiredRtpReferences(): Map<String, Set<String>> = lock.withStateLock { retiredRtpReferences }
    private var claims: Map<String, Long> = emptyMap()
    /** Kept, and not shown, while this device has no place in a forwarded
     * call. Another of the same person's devices that has one keeps the
     * microphone and the sound until then. */
    private var claimsWithheld = false
    private fun shownClaimsLocked() = if (claimsWithheld) emptyMap() else claims

    /**
     * The call this device says it is on, restated on every announcement
     * while it lasts. See [CallMembership]: a call is a claim on presence, not
     * a kind of its own, and it ends when the last device stops saying it.
     */
    private var call: CallMembership? = null
    private var callJoin: String? = null
    private var callAway = false
    private var callDeclined: CallView? = null
    private val rosterSessionId = Entropy.bytes(4).toHex()

    private data class RecordingCaptureState(val callId: String?, val incompatibleCalls: Set<String>, val incompatibleMemberCalls: Set<String>)
    @Volatile private var recordingCaptureState = RecordingCaptureState(null, emptySet(), emptySet())
    internal val recordingRosterAuthority = RecordingRosterAuthority(identity.participant, identity.devicePubkey, now,
        requiresProof = policy?.tier?.let { it != KindredTier.OPEN } == true)

    /** Updated under the session lock before any flow can invoke a media
     * collector. Capture callbacks must never take that lock: collectors may
     * already hold it while acquiring the capture's audio monitor. */
    private fun refreshRecordingCaptureStateLocked() {
        // Local track/claim changes take effect before their asynchronous
        // announcement or UI collectors can run.
        recordingRosterAuthority.update(roster.values.map {
            if (it.device == identity.devicePubkey) it.copy(tracks = tracks, claims = shownClaimsLocked(), call = call) else it
        })
        recordingCaptureState = RecordingCaptureState(call?.id, roster.values.mapNotNull {
            if (!it.left && it.recordingProfile !in listOf(3, 4)) it.call?.id else null
        }.toSet(), roster.values.mapNotNull {
            if (!it.left && it.recordingProfile != 4) it.call?.id else null
        }.toSet())
    }

    /** Deadlines were authenticated at admission; media callbacks read them
     * without signature work, transport calls or the session lock. */
    private fun recordingAdmissionCurrent(): Boolean {
        val at = now()
        val credentialDeadline = identity.credential.tagValue("expiration")?.toLongOrNull() ?: 0L
        val accessDeadline = policy?.takeIf { it.tier != KindredTier.OPEN }?.let { proof?.expiresAt ?: 0L } ?: Long.MAX_VALUE
        return trafficAllowed() && at < credentialDeadline && at < accessDeadline && at < (ends ?: Long.MAX_VALUE)
    }

    fun recordingCaptureAllowed(callId: String, requireLiveWarnings: Boolean, participantWarning: Boolean = false): Boolean {
        val snapshot = recordingCaptureState
        return recordingAdmissionCurrent() && snapshot.callId == callId && (!requireLiveWarnings || callId !in snapshot.incompatibleCalls) &&
            (!participantWarning || callId !in snapshot.incompatibleMemberCalls)
    }

    private val _participants = MutableStateFlow<List<Participant>>(emptyList())

    /** The room as people, not as devices. */
    val participants: StateFlow<List<Participant>> = _participants.asStateFlow()

    private val _mediaRoster = MutableStateFlow(MediaRoster())
    internal val mediaRoster = _mediaRoster.asStateFlow()
    private val _remoteDevices = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Connect every other device, including our own paired cameras. Audio
     * monitoring separately excludes our own participant to prevent feedback.
     */
    val remoteDevices: StateFlow<Set<String>> = _remoteDevices.asStateFlow()

    private val _movedOn = MutableStateFlow<Int?>(null)

    /** The observed successor epoch while its transition is pending or terminal. */
    val movedOn: StateFlow<Int?> = _movedOn.asStateFlow()

    private val _epochState = MutableStateFlow<RoomEpochState>(RoomEpochState.Active(initialEpoch.epoch, initialEpoch.id))
    val epochState: StateFlow<RoomEpochState> = _epochState.asStateFlow()
    /** Internal assertion diagnostics; never part of room state or storage. */
    @Volatile internal var epochFailureDiagnostic: String? = null
        private set

    private val _epochGaps = MutableStateFlow<List<EpochGap>>(emptyList())

    /** Every jump this session made over epochs it holds no key for. */
    val epochGaps: StateFlow<List<EpochGap>> = _epochGaps.asStateFlow()

    private val _epochConflicts = MutableStateFlow<List<EpochConflict>>(emptyList())

    /** Every epoch the authority's rekeys disagree about, as this session saw them. */
    val epochConflicts: StateFlow<List<EpochConflict>> = _epochConflicts.asStateFlow()

    data class PqProtectionStatus(
        val mode: String,
        val backend: String,
        val pqDevices: Int,
        val totalDevices: Int,
        val lastRekeyMode: String? = null,
    )

    private fun computePqProtectionLocked(): PqProtectionStatus {
        val ownPq = identity.activePqSealEk != null
        val peers = roster.values.filter { !it.left && it.device != identity.devicePubkey && it.participant.lowercase() !in removedParticipants }
        val pqPeers = peers.count { it.device.lowercase() in peerPqSeals }
        val total = 1 + peers.size
        val pqCount = (if (ownPq) 1 else 0) + pqPeers
        val mode = when {
            pqCount == total && ownPq -> "active"
            pqCount > 0 -> "mixed"
            else -> "classical"
        }
        return PqProtectionStatus(
            mode = mode,
            backend = MlKem768.activeBackend(),
            pqDevices = pqCount,
            totalDevices = total,
            lastRekeyMode = lastRekeyMode,
        )
    }

    private val _pqProtection = MutableStateFlow(computePqProtectionLocked())
    val pqProtection: StateFlow<PqProtectionStatus> = _pqProtection.asStateFlow()

    fun pqProtection(): PqProtectionStatus = lock.withStateLock { computePqProtectionLocked() }

    fun pqSealFor(device: String): String? {
        val dev = device.lowercase()
        if (dev == identity.devicePubkey.lowercase()) return identity.activePqSealEk
        return lock.withStateLock { peerPqSeals[dev] }
    }

    fun epochKeys(): EpochKeys = lock.withStateLock { EpochKeys(activeEpoch.epoch, activeEpoch.id, activeEpoch.key) }

    /** Guard callbacks run under transport locks: read the published phase without taking the session lock. */
    private fun activeTrafficRoomIs(id: String): Boolean =
        (_epochState.value as? RoomEpochState.Active)?.trafficRoom == id

    private val _spryOffer = MutableStateFlow<SpryOffer?>(null)
    val spryOffer: StateFlow<SpryOffer?> = _spryOffer.asStateFlow()
    private var spryDescriptor: SpryDescriptor? = null
    private val spryDescriptors = mutableMapOf<String, Pair<SpryDescriptor, String>>()
    private val _spryPeers = MutableStateFlow<List<SpryDescriptor>>(emptyList())
    val spryPeers: StateFlow<List<SpryDescriptor>> = _spryPeers.asStateFlow()
    fun currentSpryPeers(): List<SpryDescriptor> = lock.withStateLock {
        spryDescriptors.values.map { it.first }.filter { it.participant !in removedParticipants }
    }

    fun publishSpryOffer(offer: SpryOffer) {
        require(nodeRoom == null) { "Node rooms use only their own call relay" }
        if (!trafficAllowed()) return
        val epoch = epochKeys()
        val event = encodeSpryDescriptor(offer, epoch, identity.participant, identity.credential, identity.deviceSecretKey, now(), proof, spryDescriptor, ends)
        transport.publish(event)
    }

    internal fun onSpryDescriptor(event: NostrEvent) {
        if (nodeRoom != null) return
        val descriptor = decodeSpryDescriptor(event, epochKeys(), room.roomId, now(), policy) ?: return
        lock.withStateLock {
            if (descriptor.participant in removedParticipants) return
            val old = spryDescriptors[descriptor.device]
            if ((old == null || descriptor.updatedAt > old.first.updatedAt || descriptor.updatedAt == old.first.updatedAt && event.id > old.second) &&
                (old != null || spryDescriptors.size < 256)) {
                spryDescriptors[descriptor.device] = descriptor to event.id
                _spryPeers.value = spryDescriptors.values.map { it.first }.filter { it.participant !in removedParticipants }
            }
            if ((spryDescriptor?.updatedAt ?: 0) > descriptor.updatedAt) return
            spryDescriptor = descriptor
            _spryOffer.value = descriptor.offer
        }
    }

    /** Only read outside authority/transport dispatch locks. A real closed
     * receiver may prove its terminal commit after normal traffic stopped. */
    internal fun keeperProfileMatches(stableRoom: String, root: String, participant: String, device: String): Boolean = lock.withStateLock {
        room.roomId == stableRoom && authority == root && identity.participant == participant && identity.devicePubkey == device &&
            policy == null && (call == null || nodeRoom != null) && (joined || _epochState.value is RoomEpochState.Closed)
    }

    /** Current source/receiver agreement without IO. Never called beneath a
     * transport handoff lock; an ongoing receiver transition refuses readiness. */
    internal enum class KeeperEpochAgreement { MATCH, BUSY, MISMATCH }

    internal fun keeperEpochMatches(keys: EpochKeys, removed: List<String>): Boolean =
        keeperEpochAgreement(keys, removed) == KeeperEpochAgreement.MATCH

    /** BUSY proves no agreement. Background owners may hold and retry; ordinary
     * boolean readers continue to refuse both contention and a real mismatch. */
    internal fun keeperEpochAgreement(keys: EpochKeys, removed: List<String>): KeeperEpochAgreement {
        if (!epochMutex.tryLock()) return KeeperEpochAgreement.BUSY
        try { return lock.withStateLock {
            if (publicationAllowed && _epochState.value is RoomEpochState.Active && activeEpoch.epoch == keys.epoch &&
                activeEpoch.id == keys.id && activeEpoch.key.contentEquals(keys.key) && removedParticipants == removed.toSet())
                KeeperEpochAgreement.MATCH else KeeperEpochAgreement.MISMATCH
        } } finally { epochMutex.unlock() }
    }

    /** Called outside authority and transport locks after receiver activation.
     * Defer while the original authority event is still being applied. */
    internal fun keeperAppliedRekey(event: NostrEvent, persistedCause: String?): Boolean {
        if (!epochMutex.tryLock()) return false
        try {
            val epoch = event.tagValue("epoch")?.toIntOrNull() ?: return false
            val current = epochKeys()
            return event.pubkey == authority && event.tagValue("d") == room.roomId && persistedCause == event.id &&
                current.epoch == epoch && _epochState.value is RoomEpochState.Active &&
                (followed[epoch] == null || followed[epoch] == event.id)
        } finally { epochMutex.unlock() }
    }

    /** Called by the exclusive foreground source owner before it signs.
     * Uses the ordinary epoch barrier, never a transport handoff lock. */
    internal suspend fun holdKeeperTransition(stableRoom: String, root: String, participant: String, device: String,
        recoveringEpoch: Int? = null) {
        require(keeperProfileMatches(stableRoom, root, participant, device))
        epochMutex.withLock {
            require(keeperProfileMatches(stableRoom, root, participant, device))
            if (_epochState.value is RoomEpochState.Closed) return@withLock
            // A courier echo can finish adoption between the controller's
            // recovery snapshot and this barrier. Never hold the next epoch
            // merely to replay an original notice already adopted here.
            if (recoveringEpoch != null && epochKeys().epoch >= recoveringEpoch) return@withLock
            keeperTransitionFrom = _epochState.value as? RoomEpochState.Active
            blockForRekey()
            _epochState.value = RoomEpochState.Updating(epochKeys().epoch + 1)
        }
    }

    /** Undo only an unchanged, source-proved pre-signing refusal. The actual
     * receiver is read under the same epoch barrier as normal adoption; no
     * source/transport dispatch lock is held by the caller. */
    internal suspend fun abortKeeperTransition(stableRoom: String, root: String, participant: String, device: String,
        keys: EpochKeys, removed: List<String>, vault: EpochVault, cause: String?, stillAllowed: () -> Boolean) {
        epochMutex.withLock {
            require(stillAllowed() && keeperProfileMatches(stableRoom, root, participant, device))
            require(settled && joined && _epochState.value == RoomEpochState.Updating(keys.epoch + 1))
            val previous = requireNotNull(keeperTransitionFrom)
            require(previous.epoch == keys.epoch && previous.trafficRoom == keys.id)
            val durable = requireNotNull(vault.get(stableRoom))
            try {
                require(durable.stableRoom == stableRoom && durable.authority == root && durable.phase == EpochPhase.ACTIVE &&
                    durable.pending == null && durable.currentEpoch == keys.epoch && durable.activationCause == cause &&
                    durable.removed == removed)
                val durableKeys = deriveEpoch(RoomEpoch(durable.currentEpoch, durable.currentSecret))
                try { require(durableKeys.id == keys.id && durableKeys.key.contentEquals(keys.key)) }
                finally { durableKeys.key.fill(0) }
            } finally { durable.currentSecret.fill(0); durable.pending?.secret?.fill(0) }
            lock.withStateLock {
                require(!publicationAllowed && activeEpoch.epoch == keys.epoch && activeEpoch.id == keys.id &&
                    activeEpoch.key.contentEquals(keys.key) && removedParticipants == removed.toSet())
            }
            try {
                require(stillAllowed())
                if (transportBlocked) { transport.completeRekey(); transportBlocked = false }
                require(stillAllowed() && keeperProfileMatches(stableRoom, root, participant, device))
                _epochState.value = previous
                onEpochReady(epochKeys())
                require(stillAllowed())
                lock.withStateLock { publicationAllowed = true }
                keeperTransitionFrom = null
            } catch (error: Exception) {
                lock.withStateLock { publicationAllowed = false; keeperStartupHeld = true }
                _epochState.value = RoomEpochState.RecoveryNeeded(keys.epoch + 1, "Native rekey refusal needs verified recovery")
                throw error
            }
        }
        announceIfPublishing(reply = true)
    }

    /** Feed this device's exact original signed source notice through the
     * normal authenticated receiver gate without depending on relay echo. */
    internal suspend fun applyKeeperRekey(event: NostrEvent, participant: String, device: String) {
        require(keeperProfileMatches(room.roomId, requireNotNull(authority), participant, device))
        val epoch = requireNotNull(peekRekeyEpoch(event, room.roomId, authority!!))
        onRekeyEvent(event)
        epochMutex.withLock {
            require(keeperProfileMatches(room.roomId, authority!!, participant, device))
            val phase = _epochState.value
            require(if (phase is RoomEpochState.Closed) phase.epoch == epoch
                else phase is RoomEpochState.Active && epochKeys().epoch == epoch && followed[epoch] == event.id)
        }
    }

    /** Current authority for the separately consented foreground chat owner.
     * Reuses the room decoder and removal floor; a disk queue is not authority. */
    internal fun forwardingProfileMatches(binding: RoomForwardingBinding): Boolean = lock.withStateLock {
        room.roomId == binding.room && identity.participant == binding.participant && identity.devicePubkey == binding.device &&
            policy?.quiet != true && (policy == null || policy.tier == KindredTier.OPEN) && call == null && joined
    }

    /** Ordinary observation waits for current state; dispatch cannot wait while
     * holding a transport lock. Contention there defers the original reservation
     * without a receipt or refund. */
    internal fun forwardingVerdict(event: NostrEvent, binding: RoomForwardingBinding, at: Long,
        waitForState: Boolean = true): ForwardingVerdict {
        if (waitForState) lock.lock() else if (!lock.tryLock()) return ForwardingVerdict.WAITING
        try {
            if (!forwardingProfileMatches(binding) || identity.participant in removedParticipants ||
                _epochState.value is RoomEpochState.Removed || _epochState.value is RoomEpochState.Closed) return ForwardingVerdict.MOVED
            if (!trafficAllowed() || _epochState.value !is RoomEpochState.Active) return ForwardingVerdict.WAITING
            if (at >= (ends ?: Long.MAX_VALUE) ||
                verifyDeviceCredential(identity.credential, room.roomId, at) !is CredentialCheck.Valid ||
                (policy != null && !evaluateAccess(policy, identity.participant, proof, at, room.roomId).admitted)) return ForwardingVerdict.MOVED
            val message = decodeChatEvent(event, activeEpoch.id, activeEpoch.key, at, policy, credentialRoomId = room.roomId, messageTimers = messageTimers)
                ?: return ForwardingVerdict.MOVED
            return if (message.participant !in binding.senders || message.participant in removedParticipants) ForwardingVerdict.MOVED
            else ForwardingVerdict.CURRENT
        } finally { lock.unlock() }
    }

    suspend fun retryEpoch() = epochMutex.withLock {
        check(epochGate != null) { "This room has no pinned epoch authority" }
        val state = _epochState.value
        val current = epochKeys().epoch
        // Told the room is ahead, with no rekey in hand to read: only the
        // authority can help, so ask it again rather than draining nothing.
        if (state is RoomEpochState.RecoveryNeeded && state.expectedEpoch > current && pendingRekeys.keys.none { it > current }) {
            recoverFromAuthority(state.expectedEpoch, state.reason)
        } else {
            drainRekeys()
        }
    }

    private val _agentDevices = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Every remote device that says it is an automated participant.
     *
     * Self-declared - see `RosterEntry.agent` - and published here so the
     * media engine can be told who this device's person is willing to be
     * heard by. A device is in this set if ANY of its participant's devices
     * declares itself an agent: the switch is about a person, and a person
     * who brought an agent and a phone under one participant key is one
     * member either way.
     */
    val agentDevices: StateFlow<Set<String>> = _agentDevices.asStateFlow()

    private val _profileTwoDevices = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Every remote device whose roster entry says it speaks call profile 2:
     * fixed media slots, reliable signalling and pair health.
     *
     * Only the exact number 2 counts (call reliability spec section 2.1), and
     * absence means profile 1, which is every client from before this work and
     * the honest default for anything that does not say. The media engine reads
     * it per pair; a pair is profile 2 only when both ends say so.
     */
    val profileTwoDevices: StateFlow<Set<String>> = _profileTwoDevices.asStateFlow()

    private val _localRoles = MutableStateFlow(LocalRoles())
    val localRoles: StateFlow<LocalRoles> = _localRoles.asStateFlow()

    private val _historyChecked = MutableStateFlow<Pair<Int, Long>?>(null)
    val historyChecked = _historyChecked.asStateFlow()
    private val _historyCatchUp = MutableStateFlow(
        dev.forgesworn.kithmoot.relay.computeHistoryCatchUpView(
            relays = transport.describe().map { dev.forgesworn.kithmoot.relay.RelayCheckState(url = it) },
            relayBacked = transport.describe().isNotEmpty(),
        ),
    )
    val historyCatchUp: StateFlow<dev.forgesworn.kithmoot.relay.HistoryCatchUpView> = _historyCatchUp.asStateFlow()
    @Volatile private var catchUpController: dev.forgesworn.kithmoot.relay.HistoryCatchUpController? = null
    private val _chat = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chat: StateFlow<List<ChatMessage>> = _chat.asStateFlow()

    /** Explicitly retry only unfinished chat read relays without disturbing healthy relays. */
    fun retryUnfinishedChatRelays() {
        catchUpController?.retryUnfinished()
    }

    private val _liveRecording = MutableStateFlow<ReceivedLiveRecording?>(null)
    private val liveRecordingPublicationMutex = Mutex()
    @Volatile private var outgoingLiveRecording: LiveRecordingState? = null
    @Volatile private var outgoingLiveRecordingAllowed: (() -> Boolean)? = null
    @Volatile private var liveRecordingGeneration = 0L
    /** Latest complete authority-verified warning received in authenticated presence. */
    val liveRecording: StateFlow<ReceivedLiveRecording?> = _liveRecording.asStateFlow()
    private val _participantRecordings = MutableStateFlow<Map<String, ReceivedLiveRecording>>(emptyMap())
    val participantRecordings: StateFlow<Map<String, ReceivedLiveRecording>> = _participantRecordings.asStateFlow()
    fun advertisedRecordingCalls(): Set<String> = lock.withStateLock {
        roster.values.filterNot { it.left }.mapNotNull { it.call?.id }.toSet()
    }

    private val _signals = MutableSharedFlow<UnwrappedSignal>(replay = 0, extraBufferCapacity = 256)

    /** Negotiation traffic, already unwrapped and already checked against the roster. */
    val signals: SharedFlow<UnwrappedSignal> = _signals.asSharedFlow()

    private val _annotations = MutableSharedFlow<RemoteAnnotation>(replay = 0, extraBufferCapacity = 64)

    /**
     * Temporary screen-share drawing, already unwrapped, checked against the
     * roster and rate-limited exactly like [signals], and separately
     * validated against the documented shape - never chat history and never
     * replayed to a device that was absent. See [onSignalEvent].
     */
    val annotations: SharedFlow<RemoteAnnotation> = _annotations.asSharedFlow()

    private val _relayTests = MutableSharedFlow<RemoteRelayTest>(replay = 0, extraBufferCapacity = 16)

    /**
     * Relay outside test messages, admitted from any device in the roster
     * (a host and its tester usually have no media connection to each
     * other) on their own budget of [RELAY_TEST_SIGNALS_PER_WINDOW] per
     * sender per window. Never negotiation: they never reach [signals].
     */
    val relayTests: SharedFlow<RemoteRelayTest> = _relayTests.asSharedFlow()

    // --- lifecycle -----------------------------------------------------------

    /** Only the verified live-entry owner may bind its proof to this session. */
    internal suspend fun joinFromLiveAdmission(
        context: dev.forgesworn.kithmoot.protocol.LivePersistentContext,
        ownerDevice: String,
        epochHint: Int,
        proofExpiresAt: Long,
        selectedTransport: RoomTransport,
        stillAllowed: () -> Unit = {},
    ) {
        check(requireFreshEpoch && authority == context.invitation.inviter && room.roomId == context.roomId &&
            identity.devicePubkey == ownerDevice && expectedEpoch == epochHint && transport === selectedTransport && !joined) {
            "The session does not match this fresh admission"
        }
        // The proof is the root's word at the time it signed, not a lease: it
        // starts this stage and no more. What lets this device in is a grant the
        // root signs for a question asked from here on, so a person has time to
        // decide. [confirmFreshEpoch] takes no other answer.
        check(proofExpiresAt - now() in 1..30) { "The live admission proof expired" }
        liveEntryCheck = stillAllowed
        withTimeout(LET_IN_WAIT_MS + 30_000) { join() }
    }

    suspend fun join() {
        if (!requireFreshEpoch) return joinInternal()
        require(authority != null && epochGate != null && (epochResponder == null || nodeRoom != null)) {
            "Fresh admission requires a pinned root and epoch persistence gate"
        }
        coroutineScope {
            val attempt = requireNotNull(currentCoroutineContext()[Job])
            lock.withStateLock {
                check(freshJoinJob == null) { "Fresh admission is already running" }
                freshJoinJob = attempt
            }
            try {
                joinInternal()
                currentCoroutineContext().ensureActive()
                check(joined) { "Room admission was cancelled" }
            } catch (error: Throwable) {
                lock.withStateLock { if (freshJoinJob === attempt) freshJoinJob = null }
                leave()
                throw error
            } finally {
                lock.withStateLock { if (freshJoinJob === attempt) freshJoinJob = null }
            }
        }
    }

    private suspend fun joinInternal() {
        policy?.let {
            val decision = evaluateAccess(it, identity.participant, proof, now(), room.roomId)
            require(decision.admitted) { decision.reason }
        }
        lock.withStateLock {
            if (joined) return
            if (requireFreshEpoch) settled = false
            joined = true
        }
        // Left epochs seeded at opening: a quiet room's transport opens drops
        // under them only once it is told (kithmoot-android #127, #128).
        if (lock.withStateLock { pastEpochs.isNotEmpty() }) handPastToTransport()
        if (authority != null) {
            val replayed = CompletableDeferred<Unit>()
            jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
                transport.subscribeReplayed(listOf(rekeyFilter())) {
                    replayed.complete(Unit)
                    rekeysReplayed.complete(Unit)
                }.collect { event ->
                    // Before [epochMutex], which [rekeyScheduled] holds while it waits for this very answer.
                    heldRekey?.takeIf { it.primary.id == event.id && transport.receivedEventConfirmsPublication(event.id) }
                        ?.confirmed = true
                    onRekeyEvent(event)
                }
            }
            jobs += scope.launch {
                delay(REKEY_REPLAY_WAIT_MS)
                rekeysReplayed.complete(Unit)
            }
            if (memberEpochDesk != null && epochResponder == null && !requireFreshEpoch) startMemberDesk(memberEpochDesk)
            if (epochResponder != null) {
                jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    transport.subscribe(listOf(epochRequestFilter())).collect { request ->
                        epochResponder.invoke(request)?.let(transport::publishRecovery)
                    }
                }
            }
            if (requireFreshEpoch) {
                confirmFreshEpoch()
                currentCoroutineContext().ensureActive()
                check(joined) { "Room admission was cancelled" }
                if (memberEpochDesk != null) startMemberDesk(memberEpochDesk)
            } else {
                val opening = epochOpening(expectedEpoch, epochKeys().epoch, epochGate != null, epochResponder != null, epochProbe && !keeperStartupHeld)
                // Told where the room is, there is nothing to wait for; told
                // nothing, wait for the rekeys a relay replays.
                if (opening !is EpochOpening.Recover && epochSettleMs > 0) {
                    withTimeoutOrNull(epochSettleMs) { replayed.await() }
                }
                when (opening) {
                    is EpochOpening.Recover -> beginRecoveryAtOpen(opening.epoch)
                    EpochOpening.Probe -> jobs += scope.launch { probeAuthority() }
                    EpochOpening.None -> Unit
                }
            }
        }
        liveEntryCheck?.let { stillAllowed ->
            check(now() < requireNotNull(liveGrantExpiresAt)) { "The room's answer expired" }
            stillAllowed()
        }
        settled = true
        var resumedTransition = false
        if (_epochState.value is RoomEpochState.Active) {
            resumedTransition = transportBlocked
            if (transportBlocked) {
                transport.completeRekey()
                transportBlocked = false
            }
            // Mesh subscriptions emit their discovery query at registration.
            // Open the verified epoch barrier before registering that traffic.
            startTrafficJobs()
            lock.withStateLock { publicationAllowed = true }
        }
        jobs += scope.launch {
            val interval = timing.heartbeatIntervalMs
            val advance = timing.heartbeatAdvanceMs.takeIf { it in 1L..(interval / 2) } ?: 0L
            var next = interval - advance
            while (true) {
                delay(next)
                next = interval
                // The delay runs on uptime, which stands still in deep sleep;
                // the credential's expiry does not, so the first tick after a
                // wake is where an overdue renewal is noticed.
                checkCredential(CredentialMoment.TICK)
                announceIfPublishing()
            }
        }
        jobs += scope.launch {
            while (true) {
                delay(timing.sweepIntervalMs)
                sweep()
            }
        }
        announceIfPublishing()
        if (resumedTransition) onEpochReady(epochKeys())
    }

    private fun startTrafficJobs() {
        if (trafficJobs.isNotEmpty()) return
        if (callBellEnabled) trafficJobs += scope.launch {
            val epoch = epochKeys()
            watchedCall.collectLatest { membership ->
                if (membership == null) return@collectLatest
                val at = now()
                val remaining = membership.since + 60 - at
                if (remaining <= 0) return@collectLatest
                val filter = Filter(kinds = listOf(KIND_CALL_BELL), tags = mapOf("#d" to callBellListenTags(epoch.key, at)), since = at - CALL_BELL_TTL_SECONDS)
                try {
                    withTimeoutOrNull(remaining * 1000) {
                        transport.subscribe(listOf(filter)).collect { event ->
                            val now = now()
                            val bell = decodeCallBellEvent(event, room.roomId, epoch.key, now) ?: return@collect
                            val participant = bell.participant ?: return@collect
                            if (bell.state != CallBellState.DECLINE || bell.call.id != membership.id ||
                                participant == identity.participant || blockedParticipant(participant)) return@collect
                            lock.withStateLock {
                                if (joined && call?.id == membership.id && activeEpoch.id == epoch.id && participant !in removedParticipants &&
                                    now - membership.since < 60 && now < (ends ?: Long.MAX_VALUE)) {
                                    _ringDeclines.value = _ringDeclines.value + (participant to membership.id)
                                }
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // This transport can still carry declines from open rooms in presence.
                }
            }
        }
        trafficJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.subscribe(listOf(rosterFilter())).collect(::onRosterEvent)
        }
        trafficJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // The epochs are fixed for this traffic start (an epoch change restarts
            // it, with the full window everywhere); a relay that reconnects is asked
            // only from the newest chat it delivered, less the catch-up skew.
            val epochs = chatEpochIds()
            val checking = epochKeys().epoch
            val relays = transport.describe()
            kotlinx.coroutines.coroutineScope {
                var control: dev.forgesworn.kithmoot.relay.CatchUpSubscriptionControl? = null
                val controller = dev.forgesworn.kithmoot.relay.HistoryCatchUpController(
                    relays = relays,
                    scope = this,
                    onRetry = { urls, force -> control?.retryRelays(urls, force) },
                    relayBacked = relays.isNotEmpty(),
                    initialLastConfirmedAt = _historyCatchUp.value.lastConfirmedAt,
                    nodeBacked = nodeRoom != null,
                    now = now,
                )
                catchUpController = controller
                val observer = launch(start = CoroutineStart.UNDISPATCHED) {
                    controller.view.collect { view ->
                        if (epochKeys().epoch == checking) _historyCatchUp.value = view
                    }
                }
                try {
                    val monitored = transport as? dev.forgesworn.kithmoot.relay.MonitoredCatchUpTransport
                    val flow = if (monitored != null) {
                        monitored.subscribeCatchingUpMonitored(
                            filters = { listOf(chatFilter(epochs)) },
                            skewSeconds = CHAT_CATCH_UP_SKEW_SECONDS,
                            onRelay = { update -> controller.onRelayUpdate(update) },
                            onControl = { control = it },
                            onComplete = {
                                if (epochKeys().epoch == checking) _historyChecked.value = checking to now()
                            },
                        )
                    } else {
                        transport.subscribeCatchingUp({ listOf(chatFilter(epochs)) }, CHAT_CATCH_UP_SKEW_SECONDS) {
                            if (epochKeys().epoch == checking) _historyChecked.value = checking to now()
                        }
                    }
                    flow.collect(::onChatEvent)
                } finally {
                    if (catchUpController === controller) catchUpController = null
                    controller.close()
                    observer.cancel()
                }
            }
        }
        // Receipts get a subscription of their own, so a transport that refuses
        // their filter (the nearby mesh caps sizes and limits) can never take
        // chat down with it. A receipt is never worth a message.
        receiptFilter()?.let { filter ->
            trafficJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try { transport.subscribe(listOf(filter)).collect(::onChatEvent) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* No second ticks on this transport; chat is unaffected. */ }
            }
        }
        trafficJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.subscribe(listOf(signalFilter())).collect(::onSignalEvent)
        }
        trafficJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.subscribe(listOf(Filter(kinds = listOf(KIND_ROOM_DESCRIPTOR), tags = mapOf("#d" to listOf(epochKeys().id))))).collect(::onSpryDescriptor)
        }
    }

    /**
     * Stands down.
     *
     * The last entry this device publishes carries no tracks and no claims -
     * which releases the microphone immediately - and is marked `left`, so
     * everybody else drops it now rather than when its presence lapses. It is
     * marked `reply` too, because a farewell is not an arrival and must not
     * provoke every remaining device into re-announcing at it. A device that
     * is switched off mid-call is removed by the presence sweep instead, so
     * there is only one path to test.
     */
    fun leave() {
        freshJoinJob?.cancel()
        synchronized(letInWaitLock) { letInWait?.cancel() }
        val cancelling: List<Job>
        val traffic: List<Job>
        val farewell: Boolean
        var offCall: CallMembership? = null
        lock.withStateLock {
            heldRekey = null
            if (!joined) return
            farewell = trafficAllowed()
            joined = false
            watchedCall.value = null
            _ringDeclines.value = emptyMap()
            publicationAllowed = false
            clearOutgoingLiveRecordingLocked()
            tracks = emptyList()
            rtpTrackOwner = null
            retiredRtpReferences = emptyMap()
            claims = emptyMap()
            // A farewell is never on a call. Leaving the room is leaving
            // everything in it. The last device off a call rings it closed,
            // decided on the presence as it stood before this farewell.
            val leaving = call
            if (leaving != null && !othersOnCallLocked(leaving.id)) offCall = leaving
            call = null
            callJoin = null
            _mediaRoster.value = MediaRoster()
            refreshRecordingCaptureStateLocked()
            cancelling = jobs.toList()
            jobs.clear()
            traffic = trafficJobs.toList()
            trafficJobs.clear()
            pastEpochs.clear()
        }
        synchronized(renewalLock) { renewal?.cancel(); renewal = null }
        // A receipt waiting, or being signed, goes no further; what it named is
        // confirmed on the next visit instead.
        receiptWriter?.cancel()
        deliveredLedger?.flush()
        try {
            offCall?.let { ringBell(CallBellState.END, it) }
            if (farewell) publishAnnouncement(reply = true, left = true)
        } catch (_: Exception) {
            // A failed or already closed link cannot keep a departed session
            // alive. Farewell is best-effort, never a delivery receipt.
        } finally {
            responseJob?.cancel()
            for (job in cancelling) job.cancel()
            for (job in traffic) job.cancel()
        }
    }

    // --- publishing ----------------------------------------------------------

    /** Says who we are and what we are publishing, right now. `reply` marks
     *  an answer or a farewell rather than an arrival; `left` marks the
     *  farewell itself. */
    fun announce(reply: Boolean = false, left: Boolean = false) {
        lock.withStateLock {
            check(trafficAllowed()) { "Room publication is blocked during a secure update" }
            publishAnnouncement(reply, left)
        }
    }

    /**
     * Background presence is best-effort. A secure epoch transition may close
     * the publication gate after a heartbeat or delayed reply has been queued;
     * in that case the stale presence entry must be dropped, not crash the app
     * or race traffic onto the predecessor epoch. The shared lock makes closing
     * the gate and publishing one of these entries mutually exclusive.
     * Deliberate caller actions still use [announce] and keep its fail-closed
     * behaviour.
     */
    private fun announceIfPublishing(reply: Boolean = false) {
        lock.withStateLock {
            if (!joined || !trafficAllowed()) return
            try { publishAnnouncement(reply, left = false) }
            catch (_: Exception) { /* Presence retries on its next tick; deliberate sends retain their errors. */ }
        }
    }

    // --- credential renewal (RoomCredentialRenewal.kt) -------------------------

    private val renewalLock = Any()
    /** The one renewal in flight, shared by checks, waiting sends and Renew access. Under [renewalLock]. */
    private var renewal: Deferred<Result<NostrEvent?>>? = null
    /** Whether [renewal] may show the signer. Under [renewalLock]. */
    private var renewalVisible = false
    /** Wall-clock seconds before which an unasked attempt is not made again. Under [renewalLock]. */
    private var quietRenewalAfter = 0L
    /** Wall-clock seconds before which coming back to the room does not show the signer again. Under [renewalLock]. */
    private var visibleRenewalAfter = 0L
    private val waitingSends = java.util.concurrent.atomic.AtomicInteger(0)
    private val _credentialRenewalPending = MutableStateFlow(false)
    private val _credentialExpiry = MutableStateFlow(credentialExpiresAt(identity.credential))

    /** A send is waiting for this device's credential to be renewed before it is signed. */
    val credentialRenewalPending: StateFlow<Boolean> = _credentialRenewalPending.asStateFlow()
    val credentialExpiry: StateFlow<Long> = _credentialExpiry.asStateFlow()

    /**
     * Check the wall clock against this device's credential and, when it is
     * past halfway through its life, renew it now. Cheap, and safe to call as
     * often as the app likes: on every heartbeat, when the room comes back to
     * the front, when relays come back. Does nothing while a renewal is in
     * flight or soon after one failed. A resume can show the signer once
     * the credential has expired. While it is usable, renewal stays quiet.
     */
    fun checkCredential(moment: CredentialMoment) {
        val primary = identity as? PrimaryIdentity ?: return
        if (credentialRenewer == null || !lock.withStateLock { joined }) return
        val at = now()
        val credential = primary.credential
        if (at < credentialRenewAt(credential)) return
        val expired = credentialExpiresAt(credential) <= at
        synchronized(renewalLock) {
            if (renewal?.isActive == true) return
            val show = moment == CredentialMoment.RESUME && expired && at >= visibleRenewalAfter
            if (!show && at < quietRenewalAfter) return
            renewalLocked(show)
        }
    }

    /**
     * An external signer can be unavailable during a trip, so use its credential
     * until expiry and try to renew it quietly in the meantime. When renewal
     * can happen locally, leave time for a queued message to reach the relay.
     */
    suspend fun ensureCredential(): NostrEvent {
        val at = now()
        val credential = identity.credential
        val signer = (identity as? PrimaryIdentity)?.signer
        val margin = if (signer != null && signer !is LocalSigner) 0 else SEND_CREDENTIAL_MARGIN_SECONDS
        if (credentialExpiresAt(credential) - at > margin) {
            if (at >= credentialRenewAt(credential) && identity is PrimaryIdentity && credentialRenewer != null) {
                synchronized(renewalLock) { if (renewal?.isActive != true && at >= quietRenewalAfter) renewalLocked(false) }
            }
            return credential
        }
        _credentialRenewalPending.value = waitingSends.incrementAndGet() > 0
        val renewed = try {
            renewCredential()
        } finally {
            _credentialRenewalPending.value = waitingSends.decrementAndGet() > 0
        }
        if (credentialExpiresAt(renewed) - now() <= margin) {
            throw CredentialRenewalException(CredentialRenewalReason.SIGNER_REFUSED)
        }
        return renewed
    }

    /** A deliberate renewal can show the signer and shares work with sends waiting for access. */
    internal suspend fun renewCredential(): NostrEvent {
        if (!lock.withStateLock { joined }) throw CredentialRenewalException(CredentialRenewalReason.LEFT)
        if (identity !is PrimaryIdentity || credentialRenewer == null) throw CredentialRenewalException(CredentialRenewalReason.CANNOT_RENEW)
        val outcome = try {
            synchronized(renewalLock) { renewalLocked(true) }.await()
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw CredentialRenewalException(CredentialRenewalReason.LEFT, cause = cancelled)
        }
        outcome.getOrElse { throw renewalFailure(it) } ?: throw CredentialRenewalException(CredentialRenewalReason.SIGNER_NEEDED)
        return identity.credential
    }

    private fun renewalFailure(error: Throwable): CredentialRenewalException = when (error) {
        is CredentialRenewalException -> error
        is dev.forgesworn.kithmoot.account.SignerTimeoutException -> CredentialRenewalException(CredentialRenewalReason.SIGNER_NO_ANSWER, cause = error)
        else -> CredentialRenewalException(CredentialRenewalReason.SIGNER_REFUSED, cause = error)
    }

    /**
     * The renewal to wait on, started if there is none or the one running may
     * not show the signer and this one may. A quiet one already running is
     * let finish first: it may need no screen at all. Under [renewalLock].
     */
    private fun renewalLocked(visible: Boolean): Deferred<Result<NostrEvent?>> {
        val running = renewal?.takeIf { it.isActive }
        if (running != null && (renewalVisible || !visible)) return running
        val renewer = checkNotNull(credentialRenewer)
        val primary = identity as PrimaryIdentity
        val work = scope.async {
            if (running != null) {
                val earlier = try { running.await().getOrNull() } catch (cancelled: CancellationException) { ensureActive(); null }
                if (earlier != null || now() < credentialRenewAt(primary.credential)) return@async Result.success(earlier ?: primary.credential)
            }
            try {
                val minted = renewer.renew(visible)
                if (minted == null) {
                    synchronized(renewalLock) { quietRenewalAfter = now() + QUIET_SIGNER_RETRY_SECONDS }
                    return@async Result.success(null)
                }
                primary.adoptRenewed(minted, room.roomId, now())
                _credentialExpiry.value = credentialExpiresAt(primary.credential)
                synchronized(renewalLock) { quietRenewalAfter = 0; visibleRenewalAfter = 0 }
                // Restated at once, so every other device holds the new credential
                // before the old one lapses, and a heartbeat skipped meanwhile is made up.
                announceIfPublishing(reply = true)
                Result.success(minted)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                synchronized(renewalLock) {
                    quietRenewalAfter = now() + RENEWAL_RETRY_SECONDS
                    if (visible) visibleRenewalAfter = now() + VISIBLE_RENEWAL_RETRY_SECONDS
                }
                Result.failure(error)
            }
        }
        renewal = work
        renewalVisible = visible
        return work
    }

    /** The last check before a message is signed: never under an expired credential. */
    private fun requireCurrentCredential(at: Long) {
        if (at >= credentialExpiresAt(identity.credential)) {
            throw CredentialRenewalException(if (identity is PrimaryIdentity && credentialRenewer != null) CredentialRenewalReason.EXPIRED
                else CredentialRenewalReason.CANNOT_RENEW)
        }
    }

    private fun announcementEntryLocked(reply: Boolean, left: Boolean, live: LiveRecordingState? = null): RosterEntry =
            RosterEntry(
                participant = identity.participant,
                device = identity.devicePubkey,
                credential = identity.credential,
                proof = proof,
                tracks = tracks,
                claims = shownClaimsLocked(),
                updatedAt = now(),
                reply = reply,
                left = left,
                // Absent unless this build is switched on, so the wire does not
                // change for anybody until it is. Saying it is what lets a far
                // end open a profile-2 pair with this device; a pair is profile
                // 2 only when both entries say so.
                callProfile = if (CALL_PROFILE_2_ENABLED) CALL_PROFILE_2 else null,
                // Announced in every room, used there or not, so an admitted
                // device without one reliably means an older client: the seal
                // rule in media/SpryRoomRegistrar.kt depends on it.
                spryKey = spryPublicKey,
                recordingProfile = 4,
                sid = rosterSessionId,
                liveRecording = if (left) null else live,
                // Omitted on a farewell, as the web client omits it: a device
                // on its way out is not on the call either, and the last thing
                // it publishes should not say it is.
                call = if (left) null else call,
                callJoin = if (left) null else callJoin,
                fleetwing = if (!left && callJoin != null && (requireFleetwing || legacySignedJoin == callJoin)) 1 else null,
                fleetwingReady = if (!left && callJoin != null && (requireFleetwing || fleetwingReady)) 1 else null,
                callAway = !left && call != null && callAway,
                callDeclined = callDeclined?.takeIf { !left && now() - it.since < 60 }?.id,
                pqSeal = if (left) null else identity.activePqSealEk,
            )

    private fun clearOutgoingLiveRecordingLocked() {
        outgoingLiveRecording = null
        outgoingLiveRecordingAllowed = null
        liveRecordingGeneration++
    }

    val requiresLiveRecordingWarnings: Boolean get() = policy?.quiet == true

    /** Checks each device's own call claim before UI flow delivery. */
    fun liveRecordingCompatible(callId: String): Boolean = lock.withStateLock {
        roster.values.none { !it.left && it.call?.id == callId && it.recordingProfile !in listOf(3, 4) }
    }

    /** Media callbacks read authenticated ownership directly, without waiting
     * for a RoomWork/UI collector or acquiring the session lock. */
    fun participantRecordingActive(notice: RecordingNotice, callId: String): Boolean {
        if (!recordingAdmissionCurrent() || outgoingLiveRecording?.recording?.notice != notice) return false
        val received = _participantRecordings.value["$callId:${identity.devicePubkey}"] ?: return false
        val state = received.state
        return state.call == callId && state.device == identity.devicePubkey && state.recorder == identity.participant &&
            state.recording.notice == notice &&
            recordingView(notice, received.sentAt, received.sentAt, now()) is RecordingView.On
    }

    fun participantRecordingCompatible(callId: String): Boolean = lock.withStateLock {
        roster.values.none { !it.left && it.call?.id == callId && it.recordingProfile != 4 }
    }

    private fun liveRecordingStillCurrent(state: LiveRecordingState): Boolean {
        val before = (if (state.call != null) _participantRecordings.value["${state.call}:${state.device}"] else _liveRecording.value)?.state ?: return true
        val next = state.recording.notice
        return before.recording.notice.version < next.version ||
            (before.recording.notice == next && before.capture?.notice == state.capture?.notice)
    }

    /** Live presence bypasses quiet chat slots, but requires the relay's exact
     * acknowledgement. A queued or local echo never permits capture. The
     * owner's guard must be cheap and must not call the transport. */
    suspend fun publishLiveRecordingConfirmed(state: LiveRecordingState, stillAllowed: () -> Boolean = { true }): Boolean {
        val requestGeneration = liveRecordingGeneration
        return liveRecordingPublicationMutex.withLock {
            val member = state.call != null
            require(if (member) verifyParticipantRecordingState(room.roomId, state, identity.participant, identity.devicePubkey, currentCall()?.id)
                else authority?.let { verifyLiveRecordingState(room.roomId, state, it) } == true) { "The recording warning is not authorised" }
            state.capture?.notice?.let {
                require(it.recorder == identity.participant && it.device == identity.devicePubkey) {
                    "Only the recording device can publish its running warning"
                }
            }
            val transportGeneration = transport.publicationGeneration()
            val epoch = epochKeys()
            val localGeneration: Long
            val entry = lock.withStateLock {
                check(joined && trafficAllowed() && stillAllowed() && liveRecordingGeneration == requestGeneration) {
                    "Recording publication is no longer allowed"
                }
                check(liveRecordingStillCurrent(state)) { "A newer recording warning has already been received" }
                // Stop retires this device's matching On before waiting for a
                // relay. A failed Off must never keep refreshing the old On.
                val running = outgoingLiveRecording
                if (!state.recording.notice.on && running?.recording?.notice?.id == state.recording.notice.id &&
                    running.call == state.call && running.device == state.device && running.recorder == state.recorder)
                    clearOutgoingLiveRecordingLocked()
                localGeneration = liveRecordingGeneration
                announcementEntryLocked(reply = true, left = false, live = state)
            }
            val at = entry.updatedAt
            check(verifyDeviceCredential(identity.credential, room.roomId, at) is CredentialCheck.Valid)
            policy?.let { check(evaluateAccess(it, identity.participant, proof, at, room.roomId).admitted) }
            val credentialDeadline = identity.credential.tagValue("expiration")?.toLongOrNull() ?: 0L
            val accessDeadline = policy?.takeIf { it.tier != KindredTier.OPEN }?.let { proof?.expiresAt ?: 0L } ?: Long.MAX_VALUE
            val allowed = {
                stillAllowed() && trafficAllowed() && liveRecordingGeneration == localGeneration &&
                    epochKeys().id == epoch.id && liveRecordingStillCurrent(state) &&
                    (!member || !state.recording.notice.on ||
                        (currentCall()?.id == state.call && participantRecordingCompatible(checkNotNull(state.call)))) &&
                    now() < credentialDeadline && now() < accessDeadline && now() < (ends ?: Long.MAX_VALUE) &&
                    now() < at + timing.presenceTtlSeconds
            }
            val event = encodeRosterEvent(entry, epoch.id, epoch.key, identity.deviceSecretKey, roomEnds = signingEnd(at))
            val confirmed = transport.publishConfirmedGuarded(event, transportGeneration, allowed, RECORDING_CONFIRM_TIMEOUT_MS)
            if (!confirmed) return@withLock false
            val currentTransportGeneration = transport.publicationGeneration()
            lock.withStateLock {
                if (!allowed() || currentTransportGeneration != transportGeneration) return@withLock false
                outgoingLiveRecording = state
                // Presence refresh has its own TTL. The recording owner and
                // the original publication's admission deadlines remain bound.
                outgoingLiveRecordingAllowed = {
                    stillAllowed() && trafficAllowed() && liveRecordingGeneration == localGeneration &&
                        liveRecordingStillCurrent(state) && now() < credentialDeadline &&
                        now() < accessDeadline && now() < (ends ?: Long.MAX_VALUE)
                }
                roster[identity.devicePubkey] = entry
                refreshRecordingCaptureStateLocked()
                val received = ReceivedLiveRecording(state, at, identity.participant, identity.devicePubkey, call?.id)
                if (member) _participantRecordings.update { it + ("${state.call}:${state.device}" to received) }
                else _liveRecording.value = received
            }
            recompute()
            true
        }
    }

    private fun publishAnnouncement(reply: Boolean, left: Boolean) {
        val epoch = epochKeys()
        val entry = lock.withStateLock {
            if (runCatching { outgoingLiveRecordingAllowed?.invoke() }.getOrDefault(false) == false ||
                outgoingLiveRecording?.let { !liveRecordingStillCurrent(it) } == true) clearOutgoingLiveRecordingLocked()
            announcementEntryLocked(reply, left, outgoingLiveRecording).also {
                roster[identity.devicePubkey] = it
                refreshRecordingCaptureStateLocked()
            }
        }
        // Every reader refuses an entry under an expired credential, so none
        // is published; a renewal restates this device once it has a good one.
        if (entry.updatedAt >= credentialExpiresAt(entry.credential)) { recompute(); return }
        transport.publish(
            encodeRosterEvent(
                entry = entry,
                roomId = epoch.id,
                roomKey = epoch.key,
                deviceSecretKey = identity.deviceSecretKey,
                roomEnds = signingEnd(entry.updatedAt),
            ),
        )
        recompute()
    }

    /**
     * Go on a call, or off it.
     *
     * Starting and joining are the same act: say which call this device is on.
     * A fresh id starts one, somebody else's id joins theirs, and null drops
     * off it. Tracks are a separate matter - a device can be on a call with
     * everything switched off, which is how somebody listens in from a train.
     * Mirrors `Session.setCall` in the web client's `src/session.ts`.
     */
    fun setCall(membership: CallMembership?) {
        updateCall(membership, announceStart = true)
    }

    internal fun setCallAway(away: Boolean) {
        val changed = lock.withStateLock {
            if (callAway == away) return@withStateLock false
            callAway = away
            call != null
        }
        if (changed) announce(reply = true)
    }

    internal fun declineCall(id: String) {
        val incoming = calls().firstOrNull { it.id == id && now() - it.since < 60 } ?: return
        val changed = lock.withStateLock {
            if (!joined || call?.id == id || callDeclined?.id == id) return@withStateLock false
            callDeclined = incoming
            true
        }
        if (changed) announce(reply = true)
    }

    /** Recover membership after media/session recovery without announcing a
     * new incoming call. Missing peer presence is not a fresh Start press,
     * and this device was already on the call, so it answers nothing either:
     * only an end may ring. */
    fun restoreCall(membership: CallMembership) {
        updateCall(membership, announceStart = false)
    }

    private fun updateCall(membership: CallMembership?, announceStart: Boolean) {
        val bells = lock.withStateLock {
            val previous = call
            val next = membership?.let { CallMembership(it.id.lowercase(), it.since) }
            if (next?.id != previous?.id) {
                callJoin = next?.let { Entropy.bytes(16).toHex() }
                legacySignedJoin = null
                retiredRtpReferences = emptyMap()
                if (rtpTrackOwner != null || forwardsCalls) {
                    tracks = emptyList()
                    rtpTrackOwner = null
                    claimsWithheld = forwardsCalls
                }
            }
            call = next
            if (next?.id != previous?.id) {
                _ringDeclines.value = emptyMap()
                watchedCall.value = next
            }
            refreshRecordingCaptureStateLocked()
            bellsFor(previous, next).filter { announceStart || it.first == CallBellState.END }
        }
        recompute()
        announce(reply = true)
        for ((state, on) in bells) ringBell(state, on)
    }

    /** Explicit trial entry only. The session owns the node and current
     * admission view. A signed call plan cannot manufacture either one. */
    internal fun signedRtpCall(): SignedRtpCall =
        SignedRtpCall(checkNotNull(nodeRoom), identity.devicePubkey, ::signedRtpPresence)

    /** The keeper's signed removal must already have reached this room.
     * Bind to its own device and live permission view throughout recovery. */
    internal fun resumeSignedRtp(owner: SignedRtpCall.Active, consent: () -> Set<String>) =
        owner.afterRemoval({ removedParticipants() }) {
            check(owner.nodeId == nodeRoom?.event?.id)
            val roles = consent().toSet()
            check(Roles.MIC !in roles || localRoles.value.holdsMic)
            roles
        }

    /** Use the exact signed room socket throughout a grant batch. The
     * dispatch guard runs under the relay lock, so it must never wait
     * for the session lock or call into native media. */
    internal suspend fun publishSignedRtpGrants(owner: SignedRtpCall.Active,
        available: () -> Boolean, seal: () -> Map<String, NostrEvent>): Map<String, String> {
        val generation = transport.publicationGeneration()
        val local = identity.devicePubkey
        val expected = checkNotNull(signedRtpPresence())
        check(transport is NodeRoomTransport && owner.nodeId == nodeRoom?.event?.id && trafficAllowed())
        check(owner.admits(local, expected) && available())
        // Never anybody who has come since the keeper approved this.
        val recipients = owner.tracks.keys - local
        val issued = seal()
        fun current(): Boolean {
            if (!available() || !publicationAllowed || keeperStartupHeld ||
                now() >= _credentialExpiry.value || !lock.tryLock()) return false
            return try { owner.shownBy(signedRtpPresence()) } finally { lock.unlock() }
        }
        return publishRtpGrantBatch(recipients, issued, ::current) { event, permit ->
            check(transport.publicationGeneration() == generation)
            val limit = checkNotNull(event.tagValue("expiration")?.toLongOrNull())
            transport.publishConfirmedGuarded(event, generation, { now() < limit && permit() }, 4000)
        }.also {
            check(transport.publicationGeneration() == generation && trafficAllowed() && owner.admits(local, expected))
        }
    }

    /** Only an exclusive, currently admitted sender can own these adverts.
     * Check the roster again under the lock without calling media code there.
     * A retired owner must never clear the next call's tracks. */
    internal fun setSignedRtpTracks(owner: SignedRtpCall.Active, next: List<TrackRef>) {
        val expected = checkNotNull(signedRtpPresence())
        check(owner.nodeId == nodeRoom?.event?.id && owner.admits(identity.devicePubkey, expected))
        val approved = owner.tracks.getValue(identity.devicePubkey)
        check(next.map { it.role }.distinct().size == next.size)
        check(next.all { it.role in approved && it.trackId !in approved.values })
        lock.withStateLock {
            check(owner.shownBy(signedRtpPresence()))
            check(rtpTrackOwner === owner || (rtpTrackOwner == null && tracks.isEmpty()))
            rtpTrackOwner = owner
            tracks = next.toList()
            refreshRecordingCaptureStateLocked()
        }
        announceIfPublishing()
    }

    /** What a device in a forwarded call shows of itself, for the join it
     * belongs to. The references are nobody's track or publication. */
    internal fun showForwarded(join: String, next: List<TrackRef>, holding: Boolean) {
        val changed = lock.withStateLock {
            if (!forwardsCalls || !joined || callJoin != join || tracks == next && claimsWithheld == !holding) return@withStateLock false
            check(next.map { it.role }.distinct().size == next.size)
            tracks = next.toList()
            claimsWithheld = !holding
            refreshRecordingCaptureStateLocked()
            true
        }
        if (changed) announceIfPublishing()
    }

    /** This device's own join of the call it is on. */
    internal fun forwardedJoin(): String? = lock.withStateLock { callJoin.takeIf { forwardsCalls && joined && call != null } }

    /** Send one sealed call message on the room's own connection, unless the
     * room has moved on. The last check runs under the relay's lock, so it
     * reads only what needs no other. */
    internal suspend fun publishCallWrap(event: NostrEvent): Boolean {
        check(forwardsCalls && event.kind == KIND_SIGNAL_WRAP && transport is NodeRoomTransport && trafficAllowed())
        val generation = transport.publicationGeneration()
        val epoch = activeEpoch.epoch
        val limit = minOf(event.tagValue("expiration")?.toLongOrNull() ?: Long.MAX_VALUE, event.createdAt + SIGNAL_MAX_AGE_SECONDS, _credentialExpiry.value)
        return transport.publishConfirmedGuarded(event, generation, {
            now() < limit && publicationAllowed && !keeperStartupHeld && rekeyFloor.get() <= epoch && _movedOn.value == null
        }, 4000)
    }

    internal fun clearSignedRtpTracks(owner: SignedRtpCall.Active) {
        val changed = lock.withStateLock {
            if (rtpTrackOwner !== owner) return@withStateLock false
            rtpTrackOwner = null
            tracks = emptyList()
            refreshRecordingCaptureStateLocked()
            true
        }
        if (changed) announceIfPublishing()
    }

    /** Share one authenticated view between keeper requests and ongoing
     * membership checks. No caller supplies a session or join identifier. */
    internal fun signedRtpPresence(): RtpPresence? = lock.withStateLock { call?.takeIf { callJoin != null }?.let { rtpRosterLocked(it.id) } }

    /** Everybody on [id] who could take part in it, for a device that keeps
     * the call and may not be on it itself. */
    internal fun forwardedRoster(id: String): RtpPresence? = lock.withStateLock { if (forwardsCalls) rtpRosterLocked(id) else null }

    /** The call that this device is on, or could join. */
    internal fun forwardedCall(): String? = lock.withStateLock { call?.id } ?: calls().firstOrNull()?.id

    private fun rtpRosterLocked(id: String): RtpPresence? {
        if (nodeRoom == null) return null
        if (!joined || !requireFleetwing || !CALL_PROFILE_2_ENABLED || heldForMove ||
            !recordingAdmissionCurrent() || _epochState.value !is RoomEpochState.Active ||
            // An authenticated successor may still be awaiting storage or
            // missing a local committer. Neither case permits the old call.
            rekeyFloor.get() > activeEpoch.epoch || _movedOn.value != null ||
            identity.participant in removedParticipants) return null
        val devices = mutableMapOf<String, RtpPresence.Join>()
        callJoin?.takeIf { call?.id == id }?.let { devices[identity.devicePubkey] = RtpPresence.Join(identity.participant, rosterSessionId, it) }
        for (entry in roster.values) {
            if (entry.device == identity.devicePubkey || entry.left || entry.call?.id != id) continue
            // Leave out whoever cannot be in an approved audience. If the
            // keeper has approved one of them, that audience ends. One person
            // on an older version must not end it for the rest.
            val sid = entry.sid ?: continue
            val join = entry.callJoin ?: continue
            if (entry.agent || entry.fleetwing != 1 || entry.callProfile != CALL_PROFILE_2 ||
                !heardRecentlyLocked(entry) || entry.participant in removedParticipants ||
                credentialExpiresAt(entry.credential) <= now() || blockedParticipant(entry.participant)) continue
            if (devices.containsKey(entry.device)) return null
            devices[entry.device] = RtpPresence.Join(entry.participant, sid, join)
        }
        return RtpPresence(room.roomId, activeEpoch.epoch.toLong(), id, devices)
    }

    internal fun broadcastGuest(meeting: StateFlow<MeetingSnapshot>, visible: () -> Boolean): RoomBroadcastGuest? {
        val trusted = authority ?: return null
        if (policy?.quiet == true) return null

        fun attendance(): BroadcastAttendance? {
            if (!visible()) return null
            val moderated = meeting.value.meeting?.takeIf { it.on && it.version > 0 } ?: return null
            return lock.withStateLock {
                val on = call ?: return@withStateLock null
                val join = callJoin ?: return@withStateLock null
                if (!joined || !trafficAllowed() || heldForMove || now() >= (ends ?: Long.MAX_VALUE)) return@withStateLock null
                BroadcastAttendance(activeEpoch.id, activeEpoch.epoch, on.id, moderated.version,
                    BroadcastEndpoint(identity.participant, identity.devicePubkey, join))
            }
        }

        return RoomBroadcastGuest(room.roomId, trusted,
            readRoom = {
                val here = attendance()
                if (here == null || !transport.reachable()) null else {
                    val (remote, names) = lock.withStateLock {
                        val entries = roster.values.filter {
                            it.device != here.me.device && !it.left && it.call?.id == here.call && it.callJoin != null &&
                                it.participant !in removedParticipants && heardRecentlyLocked(it)
                        }
                        entries to roster.values.mapNotNull { row -> row.name?.let { row.participant to it } }.toMap()
                    }
                    val endpoints = remote.filterNot { blockedParticipant(it.participant) }.associate {
                        it.device to BroadcastEndpoint(it.participant, it.device, checkNotNull(it.callJoin))
                    } + (here.me.device to here.me)
                    if (attendance() == here) BroadcastRoom(here, endpoints, names) else null
                }
            },
            subscribe = { here ->
                val epoch = epochKeys()
                check(here.epochId == epoch.id && here.epoch == epoch.epoch)
                val channels = BroadcastChannel.entries.associateBy { deriveChatChannel(epoch.id, epoch.key, it.wire).id }
                val filters = channels.map { (id, channel) ->
                    Filter(kinds = listOf(KIND_CHAT), tags = mapOf("#d" to listOf(id)),
                        since = channel.ttl?.let { now() - it }, limit = 256)
                }
                transport.subscribe(filters).mapNotNull { event ->
                    val channel = channels[event.tagValue("d")] ?: return@mapNotNull null
                    val message = decodeChatEvent(event, epoch.id, epoch.key, now(), policy, channel.wire, room.roomId)
                        ?: return@mapNotNull null
                    if (blockedParticipant(message.participant) || message.participant in removedParticipants()) null
                    else channel to message
                }
            },
            publish = { here, channel, body, id, permit ->
                val at = now()
                val epoch = epochKeys()
                val credential = identity.credential
                val credentialEnd = credential.tagValue("expiration")?.toLongOrNull() ?: 0
                val accessEnd = policy?.takeIf { it.tier != KindredTier.OPEN }?.let { proof?.expiresAt ?: 0 } ?: Long.MAX_VALUE
                val deadline = minOf(signingEnd(at) ?: Long.MAX_VALUE, at + checkNotNull(channel.ttl), credentialEnd, accessEnd)
                val allowed = { permit() && attendance() == here && now() < deadline }
                if (epoch.id != here.epochId || !allowed() || !transport.reachable() ||
                    verifyDeviceCredential(credential, room.roomId, at) !is CredentialCheck.Valid ||
                    policy?.let { !evaluateAccess(it, identity.participant, proof, at, room.roomId).admitted } == true) false
                else {
                    val event = encodeChatEvent(body, identity.participant, credential, epoch.id, epoch.key,
                        identity.deviceSecretKey, at, proof, id = id ?: Entropy.bytes(16).toHex(),
                        channel = channel.wire, credentialRoomId = room.roomId,
                        roomEnds = deadline, sentAtMs = millisWithin(at))
                    transport.publishConfirmedBounded(event, transport.publicationGeneration(), deadline, allowed,
                        minOf(3_000, (deadline - at) * 1_000))
                }
            },
            nowMs = nowMs,
        )
    }

    /** The call this device says it is on, if any. */
    fun currentCall(): CallMembership? = lock.withStateLock { call }

    /**
     * Decided on the presence as it stood before the change: the bell is
     * for the first device on a call and the last one off it, and an
     * `answer` for a device joining a call young enough to be ringing, so
     * this person's other devices stop ringing for it. Must be called under
     * [lock], since it reads [roster]. Mirrors `Session.setCall` in the web
     * client's `src/session.ts`.
     */
    private fun bellsFor(previous: CallMembership?, next: CallMembership?): List<Pair<CallBellState, CallMembership>> {
        val bells = mutableListOf<Pair<CallBellState, CallMembership>>()
        if (previous != null && previous.id != next?.id && !othersOnCallLocked(previous.id)) {
            bells += CallBellState.END to previous
        }
        if (next != null && next.id != previous?.id) {
            if (!othersOnCallLocked(next.id)) bells += CallBellState.START to next
            else if (callMayBeRingingLocked(next.id)) bells += CallBellState.ANSWER to next
        }
        return bells
    }

    /** Whether a call another endpoint carries began recently enough that a
     *  phone could still be ringing for it: its start bell is accepted for
     *  [CALL_BELL_TTL_SECONDS], and no ring outlasts that. Must be called
     *  under [lock]. Mirrors `#callMayBeRinging` in `src/session.ts`. */
    private fun callMayBeRingingLocked(id: String): Boolean {
        val began = roster.values
            .filter { it.device != identity.devicePubkey && !it.left && it.call?.id == id && heardRecentlyLocked(it) }
            .minOfOrNull { it.call!!.since } ?: return false
        return now() - began <= CALL_BELL_TTL_SECONDS
    }

    /** Whether any other present endpoint - another device, or another page
     *  session of this one - says it is on [id]. Must be called under [lock]. */
    private fun othersOnCallLocked(id: String): Boolean =
        roster.values.any { it.device != identity.devicePubkey && !it.left && it.call?.id == id && heardRecentlyLocked(it) }

    /** Whether what another endpoint says about a call is current: it has been
     *  heard from within [CALL_HEARD_SECONDS], or its media connection to this
     *  device is up. Must be called under [lock]. Mirrors `#heardRecently` in
     *  `src/session.ts`. */
    private fun heardRecentlyLocked(entry: RosterEntry): Boolean {
        if (entry.device == identity.devicePubkey) return true
        if ((heardAt[entry.device] ?: entry.updatedAt) >= now() - timing.callHeardSeconds) return true
        return mediaConnected(entry.device)
    }

    /** The calls some present endpoint is still heard on, this device's own
     *  included. Must be called under [lock]. */
    private fun heardCallsLocked(): Set<String> {
        val ids = mutableSetOf<String>()
        call?.let { ids += it.id }
        for (entry in roster.values) {
            if (entry.device == identity.devicePubkey || entry.left) continue
            val on = entry.call ?: continue
            if (heardRecentlyLocked(entry)) ids += on.id
        }
        return ids
    }

    /**
     * Publish one call bell (kind 1464) for a phone waiting with the app
     * closed - see `protocol/CallBell.kt`. Fire and forget: it never holds
     * up going on or off a call, and a failure costs only the ring, so it
     * is swallowed.
     */
    private fun ringBell(state: CallBellState, call: CallMembership) {
        if (!callBellEnabled) return
        try {
            val epoch = epochKeys()
            val at = now()
            val event = encodeCallBellEvent(
                EncodeCallBellOptions(
                    roomId = room.roomId,
                    key = epoch.key,
                    deviceSecretKey = identity.deviceSecretKey,
                    state = state,
                    call = call,
                    createdAt = at,
                    roomEnds = signingEnd(at),
                    // As this device's roster entry carries it, so a phone
                    // with the app closed can tell whose device rang.
                    credential = identity.credential,
                ),
            )
            transport.publish(event)
        } catch (_: Exception) {
            // Only the ring is lost; going on or off the call already happened.
        }
    }

    /**
     * The calls in progress in this room, best first. See [callsOf].
     *
     * Read off presence, so it is only ever as fresh as the last heartbeat,
     * which is exactly right: a call is on while somebody present says it is.
     * Only calls some endpoint has been heard on within [CALL_HEARD_SECONDS]
     * (or this device is on) are listed: a call whose every device died
     * without a farewell would otherwise sort first for as long as presence
     * lasts, by its old `since`, and draw everybody who pressed Call into it.
     */
    fun calls(): List<CallView> {
        val heard = lock.withStateLock { heardCallsLocked() }
        return callsOf(_participants.value.filter { person -> person.call?.id.let { it == null || it in heard } })
    }

    /**
     * What this device is publishing, for the roster.
     *
     * Best-effort like a heartbeat, not fail-closed like a chat message: the
     * engine calls this on every local track change, and a camera toggle
     * does not stop for a secure update. While the gate is shut the set is
     * kept and nothing is published; the successor epoch's first
     * announcement (`applyEpoch`) and every heartbeat after it carry it.
     */
    fun setTracks(tracks: List<TrackRef>) {
        lock.withStateLock {
            check(rtpTrackOwner == null)
            this.tracks = tracks
            refreshRecordingCaptureStateLocked()
        }
        announceIfPublishing()
    }

    /**
     * Takes a singular role for this device.
     *
     * There is no negotiation and no lock: the claim is stamped with the current
     * time and published, and every client independently arbitrates. Most recent
     * wins, so picking up your phone moves the microphone to your phone without
     * anything having to agree first.
     */
    fun claim(role: String) = claimTogether(setOf(role))

    /**
     * Takes several singular roles at once, each stamped exactly as [claim]
     * stamps it, in one roster announcement: the microphone and the sound
     * move between a person's devices together, so the far end never hears
     * one device's microphone while another plays the sound back into it.
     * Either every role is claimed or, when the clocks disagree, none is.
     * On the wire this is nothing new: one timestamp per role in `claims`.
     */
    fun claimTogether(roles: Collection<String>) {
        if (roles.isEmpty()) return
        lock.withStateLock {
            val at = now()
            val mine = roster.values
                .filter { it.participant == identity.participant && it.updatedAt >= at - timing.presenceTtlSeconds }
            val stamps = roles.associateWith { role ->
                val latest = maxOf(claims[role] ?: 0L, mine.maxOfOrNull { it.claims[role] ?: 0L } ?: 0L)
                check(latest < at + 60) { "Device clocks disagree. Wait a moment and try the handover again." }
                maxOf(at, latest + 1)
            }
            claims = claims + stamps
            refreshRecordingCaptureStateLocked()
        }
        announce()
    }

    fun release(role: String) {
        lock.withStateLock { claims = claims - role; refreshRecordingCaptureStateLocked() }
        announce()
    }

    /**
     * Claims [role] so weakly that any real claim outranks it: [WEAK_ROLE_CLAIM]
     * rather than a timestamp. A device that joins a call beside another of
     * its person's devices claims the speaker this way, so the sound stays
     * where it is and comes here only once nothing else of theirs claims it,
     * never before. Does nothing when this device already claims [role].
     * Mirrors `WEAK_MONITOR_CLAIM` in the web client's app/src/main.ts.
     */
    fun claimWeakly(role: String) {
        val changed = lock.withStateLock {
            if (claims.containsKey(role)) return@withStateLock false
            claims = claims + (role to WEAK_ROLE_CLAIM)
            refreshRecordingCaptureStateLocked()
            true
        }
        if (changed) announce()
    }

    /** [sentAt] in milliseconds when the clocks agree on the second; a test's fixed [now] gets none. */
    private fun millisWithin(sentAt: Long): Long? = nowMs().takeIf { Math.floorDiv(it, 1000L) == sentAt }

    // Preserve indentation and trailing newlines in pasted text. Short messages
    // and whitespace-only drafts keep their existing behaviour.
    private fun chatBody(body: String): String =
        if (body.length > MAX_CHAT_TEXT_LENGTH && body.isNotBlank()) body else body.trim()

    private fun routeAllowsText(text: String): Boolean =
        text.length <= MAX_CHAT_TEXT_LENGTH || (!constrainedChatTransport && policy?.quiet != true)

    private fun requireChatSize(text: String) {
        require(fitsInlineChat(text) && routeAllowsText(text)) {
            "This message exceeds the text limit for this conversation."
        }
    }

    fun sendChat(body: String, reaction: ChatReaction? = null) {
        check(trafficAllowed()) { "Room publication is blocked during a secure update" }
        check(!mlsChatHeld()) { "Open the verified MLS conversation to write." }
        check(!heldForMove) { dev.forgesworn.kithmoot.node.NodeFollowWords.NOT_SENT_WHILE_MOVING }
        val text = chatBody(body)
        if (text.isEmpty()) return
        requireChatSize(text)
        val sentAt = now()
        check(sentAt < (ends ?: Long.MAX_VALUE)) { "This conference room has ended" }
        requireCurrentCredential(sentAt)
        val epoch = epochKeys()
        val event = encodeChatEvent(
            body = text,
            participant = identity.participant,
            credential = identity.credential,
            roomId = epoch.id,
            roomKey = epoch.key,
            deviceSecretKey = identity.deviceSecretKey,
            sentAt = sentAt,
            sentAtMs = millisWithin(sentAt),
            proof = proof,
            reaction = reaction,
            credentialRoomId = room.roomId,
            roomEnds = signingEnd(sentAt),
        )
        transport.publish(event)
        // Shown at once rather than waiting for a relay to echo it back. The id
        // is the event id, so the echo is de-duplicated against this.
        decodeChatEvent(event, epoch.id, epoch.key, sentAt, policy, credentialRoomId = room.roomId, messageTimers = messageTimers)?.let {
            if (ingestChat(it)) acceptedChat(event, it)
        }
    }

    /** A person's message is shown as sent only after at least one relay accepts it. */
    suspend fun sendChatConfirmed(body: String, reaction: ChatReaction? = null, attachments: List<ChatAttachment> = emptyList(),
        artwork: List<ChatArtwork> = emptyList(), replyTo: ChatMessage? = null, poll: ChatPoll? = null,
        replaces: String? = null, retracts: String? = null, mentions: List<String>? = null): Boolean {
        val validated = validateChatSend(body, reaction, attachments, artwork, replyTo, poll, replaces, retracts, mentions)
            ?: return false
        requireFilesAllowed(validated.attachments, validated.artwork)
        check(trafficAllowed()) { "Room publication is blocked during a secure update" }
        check(!mlsChatHeld()) { "Open the verified MLS conversation to write." }
        check(!heldForMove) { dev.forgesworn.kithmoot.node.NodeFollowWords.NOT_SENT_WHILE_MOVING }
        ensureCredential()
        check(trafficAllowed()) { "Room publication is blocked during a secure update" }
        val sentAt = now()
        requireCurrentCredential(sentAt)
        check(sentAt < (ends ?: Long.MAX_VALUE)) { "This conference room has ended" }
        val epoch = epochKeys()
        val event = encodeChatEvent(
            body = validated.text,
            participant = identity.participant,
            credential = identity.credential,
            roomId = epoch.id,
            roomKey = epoch.key,
            deviceSecretKey = identity.deviceSecretKey,
            sentAt = sentAt,
            sentAtMs = millisWithin(sentAt),
            proof = proof,
            reaction = reaction,
            reply = validated.refs?.first,
            thread = validated.refs?.second,
            replaces = replaces,
            retracts = retracts,
            mentions = validated.mentions,
            attachments = validated.attachments,
            artwork = validated.artwork,
            poll = poll,
            credentialRoomId = room.roomId,
            roomEnds = signingEnd(sentAt),
        )
        val message = decodeOwnChat(event, sentAt, epoch)
        if (mlsChatHeld() || !transport.publishConfirmed(event, CHAT_CONFIRM_TIMEOUT_MS)) return false
        if (ingestChat(message)) acceptedChat(event, message)
        noteDelivery(message, event)
        return true
    }

    /**
     * Persist the exact ciphertext before first publication, then reuse it on every
     * retry. Messages queue: each is kept as soon as it is signed and they go
     * oldest first, one at a time. An unconfirmed mesh offer keeps its record
     * while permitting later offers. True only when this message was confirmed.
     */
    suspend fun sendChatDurable(body: String, reaction: ChatReaction? = null,
        attachments: List<ChatAttachment> = emptyList(), artwork: List<ChatArtwork> = emptyList(),
        replyTo: ChatMessage? = null, submittedDraft: String? = null, poll: ChatPoll? = null,
        replaces: String? = null, retracts: String? = null, mentions: List<String>? = null,
        onRetained: suspend () -> Unit = {}): Boolean {
        checkNotNull(chatOutbox) { "This room has no durable message journal" }
        // Renewed first when it has run out: the draft stays in the composer
        // while it waits, and nothing is signed or kept until it is good.
        ensureCredential()
        val prepared = prepareChatForSend(body, reaction, attachments, artwork, replyTo, poll, replaces, retracts, mentions) ?: return false
        return sendPreparedChatDurable(prepared, submittedDraft = submittedDraft, submittedReply = replyTo?.let(::refOf), onRetained = onRetained)
    }

    /** Signs but neither retains nor publishes. Recording Send first commits
     * this exact message to its private draft owner, so a failed handoff can
     * retry without creating another signed message. */
    fun prepareChatForSend(body: String, reaction: ChatReaction? = null,
        attachments: List<ChatAttachment> = emptyList(), artwork: List<ChatArtwork> = emptyList(),
        replyTo: ChatMessage? = null, poll: ChatPoll? = null,
        replaces: String? = null, retracts: String? = null, mentions: List<String>? = null): PreparedRoomChat? {
        val validated = validateChatSend(body, reaction, attachments, artwork, replyTo, poll, replaces, retracts, mentions)
            ?: return null
        check(!mlsChatHeld()) { "Open the verified MLS conversation to write." }
        requireFilesAllowed(validated.attachments, validated.artwork)
        check(trafficAllowed()) { "Room publication is blocked during a secure update" }
        val at = now()
        check(at < (ends ?: Long.MAX_VALUE)) { "This conference room has ended" }
        requireCurrentCredential(at)
        val epoch = epochKeys()
        val event = encodeChatEvent(validated.text, identity.participant, identity.credential, epoch.id, epoch.key,
            identity.deviceSecretKey, at, proof, reaction = reaction, reply = validated.refs?.first, thread = validated.refs?.second,
            replaces = replaces, retracts = retracts, mentions = validated.mentions,
            credentialRoomId = room.roomId, roomEnds = signingEnd(at),
            sentAtMs = millisWithin(at), attachments = validated.attachments, artwork = validated.artwork, poll = poll)
        val own = decodeOwnChat(event, at, epoch)
        // Edit puts a kept message's words back in the composer as a new
        // message, so it is offered only where nothing else would be lost:
        // not for a reaction, edit, retraction, files, artwork or a reply.
        return PreparedRoomChat(room.roomId, identity.participant, identity.devicePubkey,
            PendingChatOutbox.Pending(epoch.id, event,
                editable = reaction == null && poll == null && replaces == null && retracts == null &&
                    validated.attachments.isEmpty() && validated.artwork.isEmpty() && validated.refs == null,
                text = validated.text, messageId = own.id))
    }

    private data class ValidatedChatSend(
        val text: String,
        val refs: Pair<MessageRef, MessageRef>?,
        val attachments: List<ChatAttachment>,
        val artwork: List<ChatArtwork>,
        val mentions: List<String>?,
    )

    private fun validateChatSend(
        body: String,
        reaction: ChatReaction?,
        attachments: List<ChatAttachment>,
        artwork: List<ChatArtwork>,
        replyTo: ChatMessage?,
        poll: ChatPoll?,
        replaces: String?,
        retracts: String?,
        mentions: List<String>?,
    ): ValidatedChatSend? {
        val statements = listOfNotNull(reaction, replaces, retracts, poll)
        require(statements.size <= 1) { "a message says one thing about another message, not two" }
        if (replyTo != null) require(statements.isEmpty()) { "only a message can answer another" }
        if (replaces != null) {
            require(validMessageId(replaces)) { "an edit must name the message it replaces" }
            val resolved = resolveConversation(_chat.value)
            val target = resolved.byKey[MessageRef(replaces, identity.participant).key]
            require(target != null && !target.retracted && target.original.poll == null && target.original.invite == null) {
                "Only your own un-retracted message can be edited"
            }
        }
        if (retracts != null) {
            require(validMessageId(retracts)) { "a retraction must name the message it retracts" }
            require(attachments.isEmpty() && artwork.isEmpty() && mentions == null) {
                "a retraction carries no attachments, artwork or mentions"
            }
            val resolved = resolveConversation(_chat.value)
            val target = resolved.byKey[MessageRef(retracts, identity.participant).key]
            require(target != null && !target.retracted && target.original.invite == null &&
                (target.original.poll == null || target.original.poll is ChatPoll.Open)) {
                "Only your own un-retracted message can be retracted"
            }
        }
        val refs = replyRefs(reaction, replyTo)
        val text = if (retracts != null) body.trim().ifEmpty { retractionText() }
            else chatBody(body).ifEmpty { artworkFallback(artwork.map { requireNotNull(normaliseArtwork(it)) }) }
        if (text.isEmpty()) return null
        requireChatSize(text)
        return ValidatedChatSend(text, refs, attachments, artwork, mentions)
    }

    /** The `reply` and `thread` a message answering [replyTo] carries; a reaction answers nothing. */
    private fun replyRefs(reaction: ChatReaction?, replyTo: ChatMessage?): Pair<MessageRef, MessageRef>? {
        if (replyTo == null) return null
        require(reaction == null) { "only a message can answer another" }
        return replyRefsFor(replyTo)
    }

    /** Transfers the same prepared event on every retry. The synchronous guard
     * checks the recording owner at the outbox storage boundary. Existing
     * authority, epoch and admission checks still control publication. */
    suspend fun sendPreparedChatDurable(prepared: PreparedRoomChat,
        commitGuard: ((() -> Unit) -> Unit) = { it() }, submittedDraft: String? = null, submittedReply: MessageRef? = null, onRetained: suspend () -> Unit = {}): Boolean {
        val outbox = checkNotNull(chatOutbox) { "This room has no durable message journal" }
        require(prepared.room == room.roomId && prepared.participant == identity.participant &&
            prepared.device == identity.devicePubkey) { "The prepared message belongs to another room or sending identity" }
        require(ownsChat(prepared.pending.event)) { "The prepared message was not written by this device" }
        check(trafficAllowed()) { "Room publication is blocked during a secure update" }
        check(now() < (ends ?: Long.MAX_VALUE)) { "This conference room has ended" }
        check(!mlsChatHeld()) { "Open the verified MLS conversation to write." }
        requireChatSize(prepared.pending.text)
        outbox.retainPrepared(prepared.pending, submittedDraft, submittedReply, commitGuard)
        sendTracer.enqueue(prepared.pending.event.id)
        refreshPendingChats()
        onRetained()
        drainPendingChats(outbox)
        return outbox.items().none { it.event.id == prepared.pending.event.id }
    }

    /** Non-retaining chat keeps only its recording draft's exact message
     * until confirmation. It never creates an ordinary chat outbox row. */
    suspend fun sendPreparedChatConfirmed(prepared: PreparedRoomChat, stillOwned: () -> Boolean): Boolean {
        require(prepared.room == room.roomId && prepared.participant == identity.participant &&
            prepared.device == identity.devicePubkey) { "The prepared message belongs to another room or sending identity" }
        require(ownsChat(prepared.pending.event)) { "The prepared message was not written by this device" }
        check(trafficAllowed() && stillOwned()) { "The original recording's Send is no longer allowed" }
        check(!mlsChatHeld()) { "Open the verified MLS conversation to write." }
        check(!heldForMove) { dev.forgesworn.kithmoot.node.NodeFollowWords.NOT_SENT_WHILE_MOVING }
        val at = now()
        val epoch = epochKeys()
        check(epoch.id == prepared.pending.epochId) { "This recording's signed message belongs to an earlier secure room state" }
        check(at < (ends ?: Long.MAX_VALUE) && prepared.pending.event.createdAt >= at - CHAT_RETENTION_SECONDS)
        check(verifyDeviceCredential(identity.credential, room.roomId, at) is CredentialCheck.Valid)
        policy?.let { check(evaluateAccess(it, identity.participant, proof, at, room.roomId).admitted) }
        val own = decodeOwnChat(prepared.pending.event, prepared.pending.event.createdAt, epoch)
        requireChatSize(own.body)
        val originalDeadline = originalChatPublicationDeadline(prepared.pending.event, epoch.id, epoch.key)
        check(at < originalDeadline) { "This recording's original signed authority has expired" }
        val credentialDeadline = identity.credential.tagValue("expiration")?.toLongOrNull() ?: 0L
        val accessDeadline = policy?.takeIf { it.tier != KindredTier.OPEN }?.let { proof?.expiresAt ?: 0L } ?: Long.MAX_VALUE
        val publishBefore = minOf(originalDeadline, credentialDeadline, accessDeadline,
            ends ?: Long.MAX_VALUE, prepared.pending.event.createdAt + CHAT_RETENTION_SECONDS)
        val confirmationTimeout = minOf(
            maxOf(CHAT_CONFIRM_TIMEOUT_MS, transport.guardedConfirmationTimeoutMs(prepared.pending.event.kind)),
            (publishBefore - at).coerceAtMost(Long.MAX_VALUE / 1_000) * 1_000,
        )
        val confirmed = transport.publishConfirmedBounded(prepared.pending.event, transport.publicationGeneration(),
            publishBefore, {
            trafficAllowed() && !mlsChatHeld() && stillOwned() && activeTrafficRoomIs(prepared.pending.epochId) &&
                now() < originalDeadline &&
                now() < credentialDeadline && now() < accessDeadline && now() < (ends ?: Long.MAX_VALUE) &&
                prepared.pending.event.createdAt >= now() - CHAT_RETENTION_SECONDS
        }, confirmationTimeout)
        if (confirmed && ingestChat(own)) acceptedChat(prepared.pending.event, own)
        if (confirmed) noteDelivery(own, prepared.pending.event)
        return confirmed
    }

    /** Everything kept on this phone for the room, oldest first, with what became of each. */
    val pendingChats: StateFlow<List<PendingChat>> = _pendingChats.asStateFlow()

    /** The tick on each of this device's own messages, by message id. No entry means no tick. */
    val deliveryTicks: StateFlow<Map<String, DeliveryRecord>> = delivery?.records ?: MutableStateFlow(emptyMap())

    /** Who has confirmed each of this person's own messages, by message id: the two ticks. Empty without a ledger. */
    val delivered: StateFlow<Map<String, List<DeliveredBy>>> = deliveredLedger?.state ?: MutableStateFlow(emptyMap())
    private val deliveryLock = Any()
    private var deliveryWatch: Job? = null

    /** A relay acknowledged one of this device's messages: show a clock until the relays say whether they kept it. */
    private fun noteDelivery(message: ChatMessage, event: NostrEvent) {
        val ticks = delivery ?: return
        if (!isTickMessage(message)) return
        ticks.note(message.id, event, deliveryInDrops)
        watchDelivery()
    }

    /** The relays answer about a write a few seconds after it, so the clocks are looked at again each second
     *  until they have. Bounded by count as well as by the ticks' own clock, so it always ends. */
    private fun watchDelivery() {
        val ticks = delivery ?: return
        synchronized(deliveryLock) {
            if (deliveryWatch?.isActive == true) return
            val limit = (if (deliveryInDrops) DeliveryTicks.QUIET_GIVE_UP_AFTER_MS else DeliveryTicks.GIVE_UP_AFTER_MS) / 1_000 + 5
            deliveryWatch = scope.launch {
                for (pass in 0 until limit) {
                    delay(1_000)
                    ticks.refresh()
                    if (!ticks.waiting()) break
                }
            }
        }
    }

    /** Retry on a message that was not kept: the same signed event again, which a relay that has it keeps once.
     *  True when a relay took it; whether it is kept this time shows on its tick. */
    suspend fun retryNotKept(messageId: String): Boolean {
        val ticks = delivery ?: return false
        if (heldForMove || mlsChatHeld()) return false
        val event = ticks.retry(messageId)?.event ?: return false
        watchDelivery()
        return try {
            (trafficAllowed() && transport.publishConfirmed(event, CHAT_CONFIRM_TIMEOUT_MS)).also { if (!it) ticks.failed(messageId) }
        } catch (timeout: TimeoutCancellationException) {
            ticks.failed(messageId)
            if (!currentCoroutineContext().isActive) throw timeout
            false
        } catch (cancelled: CancellationException) {
            ticks.failed(messageId)
            throw cancelled
        } catch (_: Exception) {
            ticks.failed(messageId)
            false
        }
    }

    suspend fun pendingChat(): Boolean = chatOutbox?.items()?.isNotEmpty() == true

    /**
     * The files that messages still waiting on this phone will need when they go. They are not in [chat]
     * until a relay has them. One marked moved, or written under a key the room has left, never goes as it
     * stands ([publishPendingChat]) and needs none. Throws when one that may still go can't be read.
     */
    suspend fun waitingFiles(): Set<String> {
        val epoch = epochKeys()
        return chatOutbox?.items().orEmpty().filter { it.state != PendingChatState.MOVED && it.epochId == epoch.id }
            .flatMapTo(HashSet()) { item -> decodeOwnChat(item.event, item.event.createdAt, epoch).attachments.map { it.sha256 } }
    }

    /** Reads the journal into [pendingChats]; call when a room opens. */
    suspend fun refreshPendingChats() {
        val outbox = chatOutbox ?: return
        val items = outbox.items()
        val epoch = epochKeys()
        _pendingChats.value = items.map {
            PendingChat(it.event.id, it.text, it.messageId, if (it.event.id in inFlight) PendingChatState.SENDING else it.state, it.editable, it.event.createdAt,
                autoUntil(it, epoch))
        }
        autoUntilByEvent.keys.retainAll(items.mapTo(HashSet()) { it.event.id })
    }

    private val autoUntilByEvent = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** When automatic offers of [item] stop: a day after writing, or sooner when the authority inside it ends.
     *  Read once per event, since it means opening the ciphertext. */
    private fun autoUntil(item: PendingChatOutbox.Pending, epoch: EpochKeys): Long {
        val day = item.event.createdAt + UNSENT_AUTO_RETRY_LIMIT_SECONDS
        if (item.epochId != epoch.id) return day
        return autoUntilByEvent.getOrPut(item.event.id) {
            runCatching { minOf(day, originalChatPublicationDeadline(item.event, epoch.id, epoch.key)) }.getOrDefault(day)
        }
    }

    /** A message that has reached the room's own log no longer needs its row, however it got there. */
    suspend fun reconcilePendingChats() {
        val outbox = chatOutbox ?: return
        val shown = _chat.value.mapTo(HashSet()) { it.id }
        val epoch = epochKeys()
        // A message kept by the one-slot journal has no message id on file: read it, while its key is current.
        fun idOf(item: PendingChatOutbox.Pending): String = item.messageId.ifEmpty {
            if (item.epochId != epoch.id) "" else runCatching { decodeOwnChat(item.event, item.event.createdAt, epoch).id }.getOrDefault("")
        }
        val arrived = outbox.items().filter {
            (it.event.id in shown || idOf(it) in shown) && it.event.id !in inFlight &&
                transport.receivedEventConfirmsPublication(it.event.id)
        }
        if (arrived.isEmpty()) return
        arrived.forEach { outbox.confirm(it.event.id) }
        refreshPendingChats()
    }

    /** Offers what waits, oldest first. True when nothing that can still go remains. */
    /** Whether a write relay could take a message now; an attempt without one offers nothing. */
    fun relaysReachable(): Boolean = transport.reachable()

    /** [pressed] only for the person's own Retry: a message past its automatic offers (see [PendingChat.autoUntil])
     *  is then signed afresh and sent; on any other call it is left as it is. */
    suspend fun retryPendingChat(pressed: Boolean = false): Boolean {
        val outbox = chatOutbox ?: return false
        val before = outbox.items().filter { it.state != PendingChatState.MOVED }.map { it.event.id }
        if (before.isEmpty()) return false
        val epoch = epochKeys()
        if (pressed && outbox.items().any { it.state != PendingChatState.MOVED && now() >= autoUntil(it, epoch) }) {
            // One that did arrive leaves the list first, and is not signed again.
            reconcilePendingChats()
            // Renewed outside the send gate, as Send does, so a slow signer holds nothing else up.
            ensureCredential()
        }
        drainPendingChats(outbox, pressed)
        val after = outbox.items()
        return before.any { id -> after.none { it.event.id == id } } && after.none { it.state != PendingChatState.MOVED }
    }

    /** Edit: hands back the text of a plain message that has not left this phone, and drops it. */
    suspend fun editPendingChat(id: String): String? =
        chatOutbox?.take(id, editableOnly = true)?.text.also { refreshPendingChats() }

    /** Delete: drops a message that has not left this phone. */
    suspend fun deletePendingChat(id: String): Boolean =
        (chatOutbox?.take(id) != null).also { refreshPendingChats() }

    /** For a message that may already have arrived: stops listing it, which unsends nothing. */
    suspend fun removePendingChat(id: String): Boolean {
        if (id in inFlight) return false
        return (chatOutbox?.remove(id) != null).also { refreshPendingChats() }
    }

    private suspend fun drainPendingChats(outbox: PendingChatOutbox, pressed: Boolean = false) = chatSendGate.withLock {
        for (item in outbox.items()) {
            if (item.state == PendingChatState.MOVED) continue
            // Offer each retained record once in order. An unconfirmed handoff
            // keeps UNKNOWN but cannot hold all future mesh chat indefinitely.
            // A message past its automatic offers is skipped, not a block: later ones still go.
            if (publishPendingChat(outbox, item, pressed) == PendingPublication.BLOCKED) break
        }
    }

    /** [EXPIRED]: past its automatic offers and left alone, waiting for Retry. */
    private enum class PendingPublication { COMPLETE, UNCONFIRMED, BLOCKED, EXPIRED, OTHER_ROUTE }

    /** Scheduling progress is separate from the evidence needed to clear a record. */
    private suspend fun publishPendingChat(outbox: PendingChatOutbox, item: PendingChatOutbox.Pending,
        pressed: Boolean = false): PendingPublication {
        val event = item.event
        // Only a message that never left may be called never sent; see PendingChatOutbox.setState.
        suspend fun moved(): PendingPublication { outbox.setState(event.id, PendingChatState.MOVED); refreshPendingChats(); return PendingPublication.COMPLETE }
        // Kept exactly as it is for the node: neither offered here nor judged against this route's state.
        if (heldForMove || mlsChatHeld()) return PendingPublication.BLOCKED
        if (!trafficAllowed()) return PendingPublication.BLOCKED
        val generation = transport.publicationGeneration()
        val epoch = epochKeys()
        if (epoch.id != item.epochId) return moved()
        // An envelope 2 the journal says is this device's is shown to be before it is offered.
        if (item.outer && !ownsChat(event)) return moved()
        if (verifyDeviceCredential(identity.credential, room.roomId, now()) !is CredentialCheck.Valid) return moved()
        policy?.let { if (!evaluateAccess(it, identity.participant, proof, now(), room.roomId).admitted) return moved() }
        if (event.createdAt < now() - CHAT_RETENTION_SECONDS) return moved()
        if (now() >= (ends ?: Long.MAX_VALUE)) return moved()
        // A retained message can outlive the route on which it was composed.
        // Keep it for an internet session without blocking later short messages.
        if (!routeAllowsText(item.text)) return PendingPublication.OTHER_ROUTE
        val message = try { decodeOwnChat(event, event.createdAt, epoch) } catch (_: IllegalStateException) { return moved() }
        if (!routeAllowsText(message.body)) return PendingPublication.OTHER_ROUTE
        val originalDeadline = runCatching { originalChatPublicationDeadline(event, epoch.id, epoch.key) }.getOrNull() ?: return moved()
        // Never offered again after a day, or once the credential or proof inside it has run out (12 to 24 hours
        // after writing in an ordinary room): only Retry sends it then, as a new signed event. The room's current
        // epoch, credential, access and end were all checked above, so signing it again is no wider than Send.
        val offerBefore = minOf(originalDeadline, event.createdAt + UNSENT_AUTO_RETRY_LIMIT_SECONDS)
        if (now() >= offerBefore) return if (pressed) resignPendingChat(outbox, item, message, epoch) else PendingPublication.EXPIRED
        // Not offered while no relay is connected: it stays cleanly unsent.
        if (!transport.reachable()) return PendingPublication.BLOCKED
        val before = outbox.begin(event.id) ?: return PendingPublication.COMPLETE
        sendTracer.publish(event.id)
        inFlight += event.id
        refreshPendingChats()
        val credentialDeadline = identity.credential.tagValue("expiration")?.toLongOrNull() ?: 0L
        val accessDeadline = policy?.takeIf { it.tier != KindredTier.OPEN }
            ?.let { proof?.expiresAt ?: 0L } ?: Long.MAX_VALUE
        try {
            val confirmed = transport.publishConfirmedBounded(event, generation,
                minOf(offerBefore, credentialDeadline, accessDeadline, ends ?: Long.MAX_VALUE,
                    event.createdAt + CHAT_RETENTION_SECONDS), {
                trafficAllowed() && !mlsChatHeld() && activeTrafficRoomIs(item.epochId) && now() < offerBefore && now() < credentialDeadline && now() < accessDeadline && now() < (ends ?: Long.MAX_VALUE) &&
                    event.createdAt >= now() - CHAT_RETENTION_SECONDS
            }, CHAT_CONFIRM_TIMEOUT_MS, retryRestricted = pressed)
            if (confirmed) {
                sendTracer.ack(event.id, SendTraceOutcome.CONFIRMED)
                if (ingestChat(message)) acceptedChat(event, message)
                sendTracer.display(event.id)
                outbox.confirm(event.id)
                noteDelivery(message, event)
                return PendingPublication.COMPLETE
            }
            // Every relay said no. A rekey also ends an attempt that way, and that one was on the wire.
            sendTracer.ack(event.id, SendTraceOutcome.REFUSED)
            if (transport.publicationGeneration() == generation) withContext(NonCancellable) {
                outbox.setState(event.id, PendingChatState.REFUSED, force = before.state != PendingChatState.UNKNOWN)
            }
            return PendingPublication.BLOCKED
        } catch (_: PublicationNotOfferedException) {
            // This call never offered. Restore only what was known before it;
            // an earlier UNKNOWN must stay uncertain even after admission ends.
            withContext(NonCancellable) { outbox.setState(event.id, before.state, force = true) }
            if (epochKeys().id != item.epochId || now() >= credentialDeadline || now() >= accessDeadline || now() >= (ends ?: Long.MAX_VALUE) ||
                event.createdAt < now() - CHAT_RETENTION_SECONDS) moved()
            // Past its automatic offers it simply waits for Retry, as it stood.
            else if (now() >= offerBefore) return PendingPublication.EXPIRED
            return PendingPublication.BLOCKED
        } catch (_: PublicationUnconfirmedException) {
            // A mesh offer or a lost relay reply has no receipt. begin() persisted UNKNOWN.
            // Never turn it into REFUSED or restore the earlier unsent state.
            return PendingPublication.UNCONFIRMED
        } catch (timeout: TimeoutCancellationException) {
            // No relay answered in time: it may have arrived, and stays UNKNOWN. When it was
            // the caller's own deadline that ran out, that is cancellation, and passes on.
            if (!currentCoroutineContext().isActive) throw timeout
            return PendingPublication.BLOCKED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // An arbitrary failure can happen after dispatch. begin() already
            // persisted UNKNOWN; only explicit pre-offer proof may refund it.
            throw error
        } finally {
            inFlight -= event.id
            withContext(NonCancellable) { refreshPendingChats() }
        }
    }

    /**
     * Retry on a message past its automatic offers: the same words, files and reply signed again now,
     * under the current epoch, credential and proof, with the same message id so the chat and its ticks show one
     * message. The old event leaves the journal in the same write that keeps the new one, so it is never offered
     * again. One a relay already said OK to was sent: it is cleared as sent, never signed again.
     */
    private suspend fun resignPendingChat(outbox: PendingChatOutbox, item: PendingChatOutbox.Pending,
        message: ChatMessage, epoch: EpochKeys): PendingPublication {
        val old = item.event
        if (old.id in inFlight) return PendingPublication.BLOCKED
        if (relayAccepted(item)) {
            if (ingestChat(message)) acceptedChat(old, message)
            outbox.confirm(old.id)
            refreshPendingChats()
            return PendingPublication.COMPLETE
        }
        // Only what Send keeps can be rebuilt; anything else waits as it is.
        if (message.replaces != null || message.retracts != null || message.invite != null ||
            message.roomLogo != null || message.assignment != null || message.poll != null) return PendingPublication.EXPIRED
        val at = now()
        requireCurrentCredential(at)
        val event = encodeChatEvent(message.body, identity.participant, identity.credential, epoch.id, epoch.key,
            identity.deviceSecretKey, at, proof, id = message.id, reaction = message.reaction, reply = message.reply,
            thread = message.thread, mentions = message.mentions, credentialRoomId = room.roomId, roomEnds = signingEnd(at),
            sentAtMs = millisWithin(at), attachments = message.attachments, artwork = message.artwork)
        val own = decodeOwnChat(event, at, epoch)
        check(own.id == message.id) { "A message signed again must keep its id" }
        val fresh = PendingChatOutbox.Pending(epoch.id, event, editable = item.editable, text = item.text, messageId = own.id)
        if (!outbox.replace(old.id, fresh)) return PendingPublication.COMPLETE
        refreshPendingChats()
        return publishPendingChat(outbox, fresh)
    }

    /** Whether a relay said OK to this exact event: in this visit's pool, or on its kept tick. */
    private fun relayAccepted(item: PendingChatOutbox.Pending): Boolean =
        transport.relayAccepted(item.event.id) ||
            (item.messageId.isNotEmpty() && delivery?.get(item.messageId)?.eventId == item.event.id)

    /**
     * A room capability is exposed only after at least one relay confirms its
     * durable event. [body] is the fallback text other clients show:
     * [inviteText] for a private conversation, [roomInviteText] for an
     * invitation to an ordinary room, the web client's own words for each.
     */
    suspend fun sendInviteConfirmed(invite: ChatInvite, body: String = inviteText()): Boolean {
        require(nodeRoom == null) { "Share the ask-only node link" }
        check(trafficAllowed()) { "Room publication is blocked during a secure update" }
        require(body == inviteText() || body == roomInviteText()) { "An invitation says what it is in the web client's words" }
        ensureCredential()
        check(trafficAllowed()) { "Room publication is blocked during a secure update" }
        val sentAt = now()
        requireCurrentCredential(sentAt)
        val epoch = epochKeys()
        val event = encodeChatEvent(
            body = body,
            participant = identity.participant,
            credential = identity.credential,
            roomId = epoch.id,
            roomKey = epoch.key,
            deviceSecretKey = identity.deviceSecretKey,
            sentAt = sentAt,
            sentAtMs = millisWithin(sentAt),
            proof = proof,
            invite = invite,
            credentialRoomId = room.roomId,
            roomEnds = signingEnd(sentAt),
        )
        val message = decodeOwnChat(event, sentAt, epoch)
        if (mlsChatHeld() || !transport.publishConfirmed(event, CHAT_CONFIRM_TIMEOUT_MS)) return false
        if (ingestChat(message)) acceptedChat(event, message)
        return true
    }

    /** A confirmed send cannot report success for an event this room refuses. */
    private fun decodeOwnChat(event: NostrEvent, sentAt: Long, epoch: EpochKeys): ChatMessage {
        decodeChatEvent(event, epoch.id, epoch.key, sentAt, policy, credentialRoomId = room.roomId, messageTimers = messageTimers)?.let { requireFilesAllowed(it.attachments, it.artwork); return it }
        if (decodeChatEvent(event, epoch.id, epoch.key, sentAt, credentialRoomId = room.roomId, messageTimers = messageTimers) != null) {
            error("The current room policy refused this sender.")
        }
        error("The generated message failed local integrity validation.")
    }

    /**
     * Whether [event], a chat message of this room's main chat kept or prepared on this phone, is this device's own:
     * signed by the device key, or an envelope 2 whose outer key was derived from it (`isOwnChatEvent`). Opened under
     * the epoch its `d` tag names, among the one the room is on and the ones it has left and still reads.
     */
    private fun ownsChat(event: NostrEvent): Boolean {
        if (event.kind == KIND_CHAT && event.pubkey.equals(identity.devicePubkey, ignoreCase = true)) return true
        val d = event.tagValue("d") ?: return false
        val keys = lock.withStateLock {
            if (d.equals(activeEpoch.id, ignoreCase = true)) EpochKeys(activeEpoch.epoch, activeEpoch.id, activeEpoch.key)
            else pastEpochs.values.firstOrNull { it.keys.id.equals(d, ignoreCase = true) }?.keys
        } ?: return false
        val stream = ChatStream(keys.id, keys.key)
        try {
            return isOwnChatEvent(event, listOf(stream), identity.deviceSecretKey)
        } finally {
            stream.wipe()
        }
    }

    fun sendSignal(toDevice: String, body: SignalBody) {
        require(nodeRoom == null || body.type !in listOf(SIGNAL_RELAY_TEST, SIGNAL_RELAY_TEST_RESULT)) { "Node rooms do not probe other relays" }
        check(trafficAllowed()) { "Room publication is blocked during a secure update" }
        // The last stop before a signal is built and signed: whatever put it
        // together, no description or candidate leaves carrying this device's
        // local network addresses. Idempotent, so an earlier filter is harmless.
        val outgoing = LocalAddressPrivacy.signal(body) ?: return
        val epoch = epochKeys()
        val at = now()
        transport.publish(
            wrapSignal(
                body = outgoing.copy(roomId = epoch.id),
                senderSecretKey = identity.deviceSecretKey,
                recipientPubkey = toDevice,
                // Stamped on the session's own clock, which is what the
                // recipient's staleness check is measured against.
                createdAt = at,
                roomEnds = signingEnd(at),
            ).wrap,
        )
    }

    /**
     * One relay outside test message to exactly one other device in the
     * roster, through the encrypted signalling wrap. False, and nothing
     * sent, when that device is not in the roster or this session may not
     * publish now. The web's `RoomSession.sendRelayTest`.
     */
    fun sendRelayTest(toDevice: String, type: String, relayTest: kotlinx.serialization.json.JsonObject): Boolean {
        if (nodeRoom != null) return false
        require(type == SIGNAL_RELAY_TEST || type == SIGNAL_RELAY_TEST_RESULT)
        val to = toDevice.lowercase()
        if (to == identity.devicePubkey || lock.withStateLock { roster[to] } == null || !trafficAllowed()) return false
        return runCatching { sendSignal(to, SignalBody(type = type, roomId = epochKeys().id, relayTest = relayTest)); true }.getOrDefault(false)
    }

    // --- incoming ------------------------------------------------------------

    internal fun onRosterEvent(event: NostrEvent) {
        val epoch = epochKeys()
        val entry = decodeRosterEvent(event, epoch.id, epoch.key, now(), room.roomId) ?: return
        policy?.let {
            if (!evaluateAccess(it, entry.participant, entry.proof, now(), room.roomId).admitted) return
        }
        if (entry.device == identity.devicePubkey) return
        // Before the presence checks: a stale entry or a farewell is not presence, but it is
        // still a device of the room's, which a scheduled rekey keeps a copy for.
        lock.withStateLock {
            noteSeenLocked(entry.device, entry.participant, entry.updatedAt)
            val devKey = entry.device.lowercase()
            val heldCred = peerCredentials[devKey]
            if (heldCred == null || entry.credential.createdAt >= heldCred.createdAt) {
                peerCredentials.remove(devKey)
                peerCredentials[devKey] = entry.credential
                while (peerCredentials.size > MAX_DEVICES_SEEN) peerCredentials.remove(peerCredentials.keys.first())
            }
            val latestCred = peerCredentials[devKey] ?: entry.credential
            val entryPq = entry.pqSeal
            if (entryPq != null && verifiedPqSealEk(entryPq, latestCred) != null) {
                peerPqSeals.remove(devKey)
                peerPqSeals[devKey] = entryPq
                while (peerPqSeals.size > MAX_DEVICES_SEEN) peerPqSeals.remove(peerPqSeals.keys.first())
            }
        }
        // Presence is timed from arrival, so an entry that was already out of
        // date when it arrived must not start a fresh window: a relay replaying
        // an old announce would otherwise bring back a device that has gone.
        if (entry.updatedAt < now() - timing.presenceTtlSeconds) return

        val respond: Boolean
        lock.withStateLock {
            val existing = roster[entry.device]
            // Strictly older is dropped; equal is accepted. Timestamps are
            // whole seconds, and an announce and the answer to it routinely
            // land inside the same second.
            if (existing != null && entry.updatedAt < existing.updatedAt) return
            if (entry.left) {
                // A farewell. The device goes now, not when its presence
                // lapses, and the moment it left is kept so a slower relay
                // delivering something it said earlier cannot put it back.
                // Forgetting that we answered it is what lets a genuine
                // rejoin be answered again.
                departed[entry.device] = entry.updatedAt
                respondedTo.remove(entry.device)
                seenAt.remove(entry.device)
                heardAt.remove(entry.device)
                if (roster.remove(entry.device) == null) return
                respond = false
            } else {
                val leftAt = departed[entry.device]
                if (leftAt != null) {
                    // Stamped at or before the farewell: delivered late, not
                    // come back. After it: they really are back.
                    if (entry.updatedAt <= leftAt) return
                    departed.remove(entry.device)
                }
                roster[entry.device] = entry
                seenAt[entry.device] = now()
                // Only a newer restatement is news: the same entry again, from
                // a second relay or a replay on reconnect, says nothing new.
                if (existing == null || entry.updatedAt > existing.updatedAt) {
                    heardAt[entry.device] = if (existing == null) minOf(now(), entry.updatedAt) else now()
                }
                respond = respondedTo.add(entry.device)
            }
            refreshRecordingCaptureStateLocked()
        }
        if (!entry.left && entry.recordingProfile in listOf(3, 4)) entry.liveRecording?.let { state ->
            val root = authority
            val member = state.call != null
            val valid = if (member) entry.recordingProfile == 4 &&
                verifyParticipantRecordingState(room.roomId, state, entry.participant, entry.device, entry.call?.id)
                else root != null && verifyLiveRecordingState(room.roomId, state, root)
            if (valid) {
                // Shares the ACK commit lock: a concurrent newer Off cannot
                // be overwritten by completion of an earlier local On.
                lock.withStateLock {
                    if (roster[entry.device] != entry) return@withStateLock
                    if (member) {
                        val key = "${state.call}:${state.device}"
                        val previous = _participantRecordings.value[key]
                        if (previous == null || previous.state.recording.notice.version < state.recording.notice.version || previous.state == state) {
                            _participantRecordings.update { it + (key to ReceivedLiveRecording(state,
                                maxOf(entry.updatedAt, previous?.sentAt ?: 0), entry.participant, entry.device, entry.call?.id)) }
                        }
                        return@withStateLock
                    }
                    _liveRecording.update { before ->
                        val previous = before?.state?.recording?.notice
                        val next = state.recording.notice
                        when {
                            previous != null && previous.version > next.version -> before
                            before != null && previous != null && previous.version == next.version &&
                                (previous != next || before.state.capture?.notice != state.capture?.notice) -> before
                            before != null && previous?.version == next.version -> ReceivedLiveRecording(state, maxOf(before.sentAt, entry.updatedAt))
                            else -> ReceivedLiveRecording(state, entry.updatedAt)
                        }
                    }
                }
            }
        }
        recompute()
        if (respond) scheduleResponse()
    }

    /** Read the source's retained ordinary conversation before changing its
     * route. Queries fail on interruption or overflow; every copied message
     * is decoded under its original room, channel, policy and epoch. */
    internal suspend fun nodeMigrationHistory(): List<NostrEvent> {
        require(policy?.quiet != true) { "Quiet history needs its original sealed carriers" }
        val initialEpoch = epochKeys().epoch
        val roots = lock.withStateLock {
            (listOf(activeEpoch) + pastEpochs.values.map { it.keys }).distinctBy { it.id }
                .map { EpochKeys(it.epoch, it.id, it.key) }
        }
        val result = linkedMapOf<String, NostrEvent>()
        var bytes = 0L
        try {
            for (root in roots) for (channel in listOf(null, "control", "assignments", "agents", "transcript", "minutes", "boards", CALL_STUDIO_CHANNEL)) {
                val stream = if (channel == null) root.id else deriveChatChannel(root.id, root.key, channel).id
                var until: Long? = null
                while (true) {
                    check(lock.withStateLock { joined } && epochKeys().epoch == initialEpoch) { "The room changed during history transfer" }
                    val page = transport.queryStored(listOf(Filter(kinds = listOf(KIND_CHAT), tags = mapOf("#d" to listOf(stream)),
                        since = now() - CHAT_RETENTION_SECONDS, until = until, limit = 500)))
                    check(page.size <= 500) { "The history query exceeded its bound" }
                    for (event in page) {
                        if (decodeChatEvent(event, root.id, root.key, now(), policy, channel, credentialRoomId = room.roomId) == null) continue
                        if (result.putIfAbsent(event.id, event) == null) bytes += event.toJson().toString().length
                        check(result.size <= 100_000 && bytes <= 64L * 1024 * 1024) { "The retained history exceeds the migration bound" }
                    }
                    if (page.size < 500) break
                    val oldest = page.minOf { it.createdAt }
                    check(until == null || oldest < until) { "The history page cannot advance safely" }
                    until = oldest
                }
            }
            check(lock.withStateLock { joined } && epochKeys().epoch == initialEpoch)
            return result.values.toList()
        } finally { roots.forEach { it.key.fill(0) } }
    }

    internal var chatEventDecoder: (
        NostrEvent, String, ByteArray, Long, RoomPolicy?, String?, String, dev.forgesworn.kithmoot.protocol.RoomMessageTimers?,
    ) -> ChatMessage? = ::decodeChatEvent

    internal fun onChatEvent(event: NostrEvent) {
        // Receipts are not chat: none of chat's retention, rate or log rules apply to them.
        if (event.kind == KIND_DELIVERY_RECEIPT) { onDeliveryReceipt(event); return }
        if (event.kind != KIND_CHAT) return
        val at = now()
        if (chatEventDeadline(event)?.let { it == 0L || it <= at } == true) return
        val tag = event.tagValue("d")
        val (epoch, left) = lock.withStateLock {
            if (tag == activeEpoch.id) activeEpoch to false
            else pastEpochs.values.firstOrNull { it.keys.id == tag }?.let { it.keys to true }
        } ?: return
        val seenBefore = synchronized(chatDedupLock) {
            event.id in decodedChatEvents || event.id in rejectedChatEvents
        }
        if (seenBefore) return
        val via = transport.receivedViaRelays(event.id).firstOrNull()
        val externalKnown = event.pubkey.equals(identity.devicePubkey, ignoreCase = true) || lock.withStateLock {
            roster.containsKey(event.pubkey) || roster.keys.any { it.equals(event.pubkey, ignoreCase = true) }
        }
        if (!chatIngestGuard.admit(event.pubkey, via, at, externalKnown)) return
        val message = chatEventDecoder(event, epoch.id, epoch.key, at, policy, null, room.roomId, messageTimers)
        if (message == null) {
            synchronized(chatDedupLock) { rejectedChatEvents[event.id] = true }
            chatIngestGuard.recordInvalid(event.pubkey, via, at)
            return
        }
        synchronized(chatDedupLock) { decodedChatEvents[event.id] = true }
        chatIngestGuard.recordValid(event.pubkey)
        // Somebody removed from the room still holds the keys of the epochs
        // before their removal: on those, what they write now is refused.
        if (left && lock.withStateLock { message.participant.lowercase() in removedParticipants }) return
        if (ingestChat(message)) acceptedChat(event, message)
    }

    internal fun onSignalEvent(event: NostrEvent) {
        val at = now()
        if (forwardsCalls) _callWraps.tryEmit(event)

        // Deduplication first, because it is the cheapest check and the most
        // common case it catches - the same wrap arriving from every relay we
        // published to - costs a NIP-44 decryption otherwise.
        if (!signalGuard.admitEvent(event.id) || !signalGuard.admitUnwrap(at)) return

        // Unwrapping applies the staleness rule, judged by the session's own
        // clock rather than the wall clock.
        val signal = unwrapSignal(event, identity.deviceSecretKey, epochKeys().id, now = at) ?: return

        // Rate limiting against the *sending device* rather than the wrap's
        // pubkey: every wrap is signed by a fresh ephemeral key, so the only
        // stable identity a budget can be held against is the one inside.
        if (!signalGuard.admitEvent("inner:${signal.id}")) return

        val sender = lock.withStateLock { roster[signal.from] }
        // The roster authenticates sibling devices too. Only our exact local
        // device is excluded; paired cameras need ordinary negotiation.
        if (sender == null || signal.from == identity.devicePubkey) return
        if (nodeRoom != null && signal.body.type in listOf(SIGNAL_RELAY_TEST, SIGNAL_RELAY_TEST_RESULT)) return
        if (signal.body.type == "annotation") {
            if (!annotationGuard.admitSender(signal.from, at)) return
            // Shape-checked here, after the same roster and rate-limit checks
            // every other signal passes, and never falls through to ordinary
            // negotiation: an old reader that does not know this branch
            // still safely ignores the type in WebRtcEngine.
            val annotation = signal.body.annotation
            if (annotation != null && isValidScreenAnnotation(annotation)) {
                _annotations.tryEmit(RemoteAnnotation(sender.participant, signal.from, annotation))
            }
            return
        }
        if (signal.body.type == SIGNAL_RELAY_TEST || signal.body.type == SIGNAL_RELAY_TEST_RESULT) {
            // Admitted by the roster above, never by a media peer, and on a
            // budget of its own; never falls through to negotiation.
            if (!relayTestGuard.admitSender(signal.from, at)) return
            val relayTest = signal.body.relayTest ?: return
            _relayTests.tryEmit(RemoteRelayTest(sender.participant, signal.from, signal.createdAt, signal.body.type, relayTest))
            return
        }
        if (!signalGuard.admitSender(signal.from, at)) return
        _signals.tryEmit(signal)
    }

    // --- announce-and-respond ------------------------------------------------

    /**
     * Answers a newly seen device, after a jitter delay, at most once at a time.
     *
     * Coalescing matters as much as the jitter does. Twenty devices arriving in
     * a burst - which is what a relay reconnect looks like - schedule one answer
     * between them, not twenty.
     */
    private fun scheduleResponse() {
        lock.withStateLock {
            if (responseJob?.isActive == true) return
            responseJob = scope.launch {
                delay(random.nextLong(timing.announceJitterMs + 1))
                announceIfPublishing(reply = true)
            }
        }
    }

    private fun sweep() {
        var changed = false
        lock.withStateLock {
            val cutoff = now() - timing.presenceTtlSeconds
            // A farewell only needs remembering for as long as an entry from
            // before it could still be delivered and still be fresh.
            departed.entries.removeAll { it.value < cutoff }
            val lapsed = roster.filter { (device, entry) -> (seenAt[device] ?: entry.updatedAt) < cutoff }.keys - identity.devicePubkey
            // Media still flowing from a device is stronger evidence that it
            // is here than a heartbeat carried by someone else's relay. A
            // relay can hang or drop a socket for a minute while the call
            // carries on, and closing a working call because the relay went
            // quiet is what dropped calls on one bad relay out of three. When
            // the connection really goes, it stops reading connected and the
            // ordinary timeout takes over. The web client does the same.
            val gone = lapsed.filterNot { device ->
                mediaConnected(device).also { alive -> if (alive) seenAt[device] = now() }
            }
            for (device in gone) {
                roster.remove(device)
                seenAt.remove(device)
                heardAt.remove(device)
                // Forgetting that we answered them is what lets a genuine rejoin
                // be answered again, later, without opening the loop back up:
                // they are gone from the roster, so the next thing we hear from
                // them really is an arrival.
                respondedTo.remove(device)
                changed = true
            }
            refreshRecordingCaptureStateLocked()
        }
        if (changed) recompute()
    }

    /**
     * The lane a message sent now would take: the weakest of the relays this
     * session writes to. Null when the transport cannot say. Shown beside the
     * box people type into, so the answer is there before they send.
     */
    fun sendLane(): Lane? = laneOfRelays(transport.describe(), transport.circleRelays())

    private fun retainOwnOuterEvent(event: NostrEvent, message: ChatMessage) {
        if (message.participant == identity.participant) onVerifiedOwnEvent(event)
    }

    /**
     * A message entered the log, from a relay or from this device: this
     * person's own goes to the ledger, to be matched against receipts; anybody
     * else's to the writer, to be confirmed. Never told twice for one message,
     * since [ingestChat] refuses one it has seen.
     */
    private fun acceptedChat(event: NostrEvent, message: ChatMessage) {
        retainOwnOuterEvent(event, message)
        try {
            if (message.participant.equals(identity.participant, ignoreCase = true)) {
                deliveredLedger?.own(message)
            } else {
                val d = event.tagValue("d") ?: return
                receiptWriter?.received(message, d, identity.participant) { stream, ids, createdAt, index ->
                    publishDeliveryReceipt(stream, ids, createdAt, index)
                }
            }
        } catch (_: Exception) { /* A receipt is never worth a message. */ }
    }

    // --- delivery receipts ---------------------------------------------------

    /** Every chat stream this session reads, with its key: the current epoch's and each left one's. */
    private fun receiptStreams(): List<DeliveryReceiptStream> = lock.withStateLock {
        (listOf(EpochKeys(activeEpoch.epoch, activeEpoch.id, activeEpoch.key)) + pastEpochs.values.map { it.keys })
            .distinctBy { it.id.lowercase() }
            .map { DeliveryReceiptStream(it.id, it.key) }
    }

    private fun onDeliveryReceipt(event: NostrEvent) {
        val ledger = deliveredLedger ?: return
        try {
            if (!lock.withStateLock { joined } || !receiptsSeen.add(event.id)) return
            synchronized(receiptsSeen) { while (receiptsSeen.size > MAX_DELIVERY_RECEIPTS_FETCHED * 4) receiptsSeen.remove(receiptsSeen.first()) }
            val receipt = decodeDeliveryReceipt(event, DecodeDeliveryReceiptOptions(room.roomId, receiptStreams(), now(), policy)) ?: return
            val who = receipt.participant.lowercase()
            if (lock.withStateLock { who in removedParticipants } || blockedParticipant(who)) return
            ledger.receipt(receipt, identity.participant)
        } catch (_: Exception) {
            // A receipt is never worth the room.
        }
    }

    /**
     * Publish one delivery receipt for messages that arrived on stream [d].
     * True once a relay has taken it; false, never a throw to the writer, when
     * it cannot go now. Refused in a quiet room, where a bare receipt would
     * say in the open that a device just received something, and once this
     * session has left or may not publish. A credential that has lapsed (a
     * phone that slept) is renewed quietly first: a receipt never shows the
     * signer, so one that needs it waits for the next send to renew.
     */
    internal suspend fun publishDeliveryReceipt(d: String, messageIds: List<String>, createdAt: Long, index: Int): Boolean {
        if (deliveryInDrops || policy?.quiet == true) return false
        if (!lock.withStateLock { joined } || !trafficAllowed()) return false
        val stream = receiptStreams().firstOrNull { it.d.equals(d, ignoreCase = true) } ?: return false
        if (verifyDeviceCredential(identity.credential, room.roomId, createdAt) !is CredentialCheck.Valid) {
            renewQuietlyForReceipt()
            if (verifyDeviceCredential(identity.credential, room.roomId, createdAt) !is CredentialCheck.Valid) return false
        }
        if (!lock.withStateLock { joined } || !trafficAllowed()) return false
        val event = encodeDeliveryReceipt(EncodeDeliveryReceiptOptions(
            roomId = room.roomId,
            stream = stream,
            deviceSecretKey = identity.deviceSecretKey,
            credential = identity.credential,
            proof = proof,
            messageIds = messageIds,
            createdAt = createdAt,
            index = index,
            roomEnds = signingEnd(createdAt),
        ))
        return transport.publishConfirmed(event, RECEIPT_CONFIRM_TIMEOUT_MS)
    }

    /** Joins or starts a renewal that never shows the signer, and waits for it. */
    private suspend fun renewQuietlyForReceipt() {
        if (identity !is PrimaryIdentity || credentialRenewer == null) return
        val work = synchronized(renewalLock) {
            if (renewal?.isActive != true && now() < quietRenewalAfter) return
            renewalLocked(false)
        }
        try { work.await() }
        // The renewal cancelled (the room was left) is not this receipt cancelled.
        catch (e: CancellationException) { currentCoroutineContext().ensureActive() }
        catch (_: Exception) { /* Tried; the writer tries again later. */ }
    }

    /** Local 4-stage send latency trace (no message text or secrets). */
    val sendTracer: SendTracer = SendTracer()

    @Volatile
    private var messageTimers: dev.forgesworn.kithmoot.protocol.RoomMessageTimers? = null

    fun setMessageTimers(timers: dev.forgesworn.kithmoot.protocol.RoomMessageTimers) {
        messageTimers = timers
    }

    fun currentMessageTimers(): dev.forgesworn.kithmoot.protocol.RoomMessageTimers? = messageTimers

    /** Purge any expired disappearing messages before display, search or offline wake. */
    fun purgeExpiredMessages(at: Long = now()): List<ChatMessage> = lock.withStateLock {
        val expired = chatLog.filter { it.disappearsAt != null && it.disappearsAt <= at }
        if (expired.isEmpty()) return emptyList()
        val expiredIds = expired.map { it.id }.toSet()
        chatLog.removeAll { it.id in expiredIds }
        chatSeen.removeAll(expiredIds)
        _chat.value = chatLog.filterNot { blockedParticipant(it.participant) }
        expired
    }

    /** Receipts already decoded, by event id: every relay replays them on each subscription. */
    private val receiptsSeen: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())

    private fun ingestChat(incoming: ChatMessage): Boolean {
        if (blockedParticipant(incoming.participant)) return false
        // The lane is the reader's finding: the relays this session reads
        // over, never anything the message says about itself.
        val display = if (nodeRoom == null || nodeRoom.existing != null) incoming else incoming.copy(attachments = incoming.attachments.filter(allowNodeAttachment), artwork = emptyList(), roomLogo = null)
        val message = display.copy(lane = laneOfRelays(transport.receivedViaRelays(incoming.id), transport.circleRelays()))
        val at = now()
        if (message.disappearsAt != null && message.disappearsAt <= at) return false
        lock.withStateLock {
            if (message.sentAt < at - CHAT_RETENTION_SECONDS) return false
            if (!chatSeen.add(message.id)) return false
            val times = chatSenderTimes.getOrPut(message.device) { mutableListOf() }
            times.removeAll { it < at - CHAT_RETENTION_SECONDS }
            if (times.count { kotlin.math.abs(it - message.sentAt) < 60 } >= MAX_CHAT_MESSAGES_PER_MINUTE) {
                chatSeen.remove(message.id)
                return false
            }
            times += message.sentAt
            noteSeenLocked(message.device, message.participant, message.sentAt)
            while (chatSenderTimes.size > timing.chatHistory) {
                chatSenderTimes.remove(chatSenderTimes.keys.first())
            }
            chatLog += message
            chatLog.sortBy { it.sentAt }
            while (chatLog.size > timing.chatHistory) {
                chatSeen.remove(chatLog.removeAt(0).id)
            }
            _chat.value = chatLog.filterNot { blockedParticipant(it.participant) }
            // Keep the same permitted projection the live reader received, including node media restrictions.
            (_epochState.value as? RoomEpochState.Active)?.let { onHistoryMessage(it.epoch, message) }
            return true
        }
    }

    // Publish capabilities and media attendance from one ordered snapshot.
    // A slower recompute must never restore the previous call or peer.
    private fun recompute() = lock.withStateLock {
        val snapshot = roster.values.toList()
        val localCall = call?.id
        val join = callJoin
        val grouped = groupByParticipant(snapshot)
        _participants.value = grouped
        _pqProtection.value = computePqProtectionLocked()
        val remote = snapshot.filter { it.device != identity.devicePubkey }
        val agentParticipants = grouped.filter { it.agent }.map { it.participant }.toSet()
        _agentDevices.value = remote.filter { it.participant in agentParticipants }.map { it.device }.toSet()
        _profileTwoDevices.value = remote.filter { it.callProfile == CALL_PROFILE_2 }.map { it.device }.toSet()
        // The media dispatcher opens links as soon as this changes. Publish
        // authenticated capabilities first, so an arriving profile-2 device
        // cannot open an irreversible legacy pair against the previous view.
        _remoteDevices.value = remote
            .filter { nodeRoom == null || localCall != null && it.call?.id == localCall }
            .map { it.device }.toSet()
        // Older required clients only recognise a requirement. Commit to
        // signed media for this join if no ordinary caller would lose a link.
        if (joined && join != null && fleetwingReady && !requireFleetwing && legacySignedJoin != join) {
            val peers = remote.filter { !it.left && it.call?.id == localCall }
            if (peers.any { it.fleetwing == 1 && it.fleetwingReady != 1 } && peers.all { it.fleetwing == 1 }) {
                legacySignedJoin = join
                announceIfPublishing(reply = true)
            }
        }
        _mediaRoster.value = if (joined) {
            mediaRosterFor(remote, identity.devicePubkey, localCall, join,
                requireFleetwing || (join != null && legacySignedJoin == join), nodeRoom != null, fleetwingReady)
        } else MediaRoster()
        val me = grouped.firstOrNull { it.participant == identity.participant }
        _localRoles.value = LocalRoles(
            holdsMic = me?.micDevice == identity.devicePubkey,
            holdsMonitor = me?.monitorDevice == identity.devicePubkey,
            micDevice = me?.micDevice,
            monitorDevice = me?.monitorDevice,
        )
    }

    // --- filters -------------------------------------------------------------

    /**
     * A rekey the authority published for this room.
     *
     * Tagged with the ROOM id rather than the epoch id, because the room id
     * never moves - a device credential binds to it - so a client that has
     * fallen several epochs behind still sees every later rekey and can
     * still say how far behind it is.
     */
    private suspend fun onRekeyEvent(event: NostrEvent) {
        val trusted = authority ?: return
        if (event.kind == KIND_ROOM_REKEY_SHARD) {
            if (!event.pubkey.equals(trusted, ignoreCase = true)) return
            if (event.tagValue("d")?.equals(room.roomId, ignoreCase = true) != true) return
            val epoch = event.tagValue("epoch")?.toIntOrNull()?.takeIf { it > 0 } ?: return
            epochMutex.withLock {
                if (epoch <= epochKeys().epoch) return
                val list = pendingRekeyShards.getOrPut(epoch) { mutableListOf() }
                if (list.none { it.id == event.id } && list.size < 64) list += event
                if (epochGate != null) drainRekeys()
            }
            return
        }
        val epoch = peekRekeyEpoch(event, room.roomId, trusted) ?: return
        // Before the lock: an epoch question in progress holds it, and must see the floor rise.
        rekeyFloor.accumulateAndGet(epoch, ::maxOf)
        runCatching { onEpochHistory(emptyList(), listOf(event), emptyMap()) }.onFailure { if (it is CancellationException) throw it }
        epochMutex.withLock { onAuthorityRekey(event, epoch) }
    }

    private suspend fun onAuthorityRekey(event: NostrEvent, epoch: Int) {
        // The first rekey held for an epoch is the one followed; another the
        // authority signed for the same epoch splits the room, and is said.
        val known = followed[epoch] ?: pendingRekeys[epoch]?.id
        if (known != null && known != event.id) {
            noteConflict(EpochConflict(epoch, known, event.id))
            return
        }
        // Heard again, as every notice is that this device sends out itself.
        // One that ended its time in the room leaves the epoch where it was, so
        // the check below would not stop it from being followed a second time.
        if (followed[epoch] == event.id) return
        val current = epochKeys()
        if (epoch <= current.epoch) return
        pendingRekeys[epoch] = event
        if (epochGate == null) {
            if (epoch > (_movedOn.value ?: 0)) _movedOn.value = epoch
            return
        }
        drainRekeys()
    }

    private suspend fun drainRekeys() {
        while (true) {
            val current = epochKeys()
            val nextEvent = pendingRekeys[current.epoch + 1]
            if (nextEvent == null) {
                val ahead = pendingRekeys.lastKeyOrNull()?.takeIf { it > current.epoch }
                if (ahead != null) recoverFromAuthority(ahead, "The room update was missed on this device")
                return
            }
            val trusted = requireNotNull(authority)
            val decodedNotice = decodeRekeyEvent(nextEvent, room.roomId, trusted, current, identity.deviceSecretKey,
                identity.sealKeys, identity.pqSealKeys)
            if (decodedNotice == null) {
                recoverFromAuthority(current.epoch + 1, "The room update could not be authenticated")
                return
            }
            var notice: RekeyNotice = decodedNotice
            if (notice.secret == null && !notice.closed && notice.removed.none { it.equals(identity.participant, ignoreCase = true) }) {
                val expectedCommit = readRekeyCommit(nextEvent, room.roomId, trusted, current)
                val shards = pendingRekeyShards[current.epoch + 1].orEmpty()
                for (shard in shards) {
                    val sn = decodeRekeyShardEvent(shard, room.roomId, trusted, current, identity.deviceSecretKey,
                        identity.sealKeys, identity.pqSealKeys, primaryId = nextEvent.id, expectedCommit = expectedCommit)
                    val shardSecret = sn?.secret
                    if (shardSecret != null) {
                        notice = RekeyNotice(notice.epoch, notice.removed, notice.by, notice.closed, shardSecret,
                            notice.at, notice.catchUp, notice.commit, notice.members, notice.scheduled, notice.destruct,
                            sn.sealedMode ?: notice.sealedMode)
                        shardSecret.fill(0)
                        break
                    }
                }
            }
            notice.members?.let { onMembers(it) }
            if (notice.secret == null && !notice.closed && notice.removed.none { it.equals(identity.participant, ignoreCase = true) }) {
                recoverFromAuthority(notice.epoch, "The room authority must restore this device")
                return
            }
            blockForRekey()
            _epochState.value = RoomEpochState.Updating(notice.epoch, notice.scheduled)
            val outcome = try {
                requireNotNull(epochGate).invoke(nextEvent, notice)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                epochFailureDiagnostic = codeLocationDiagnostic(error)
                _epochState.value = RoomEpochState.RecoveryNeeded(notice.epoch, error.message ?: "The room update could not be recovered on this device")
                _movedOn.value = notice.epoch
                return
            }
            if (outcome == EpochGateResult.PENDING) return
            when {
                notice.closed -> {
                    stopTraffic()
                    followed[notice.epoch] = nextEvent.id
                    pendingRekeys.remove(notice.epoch)
                    _epochState.value = RoomEpochState.Closed(notice.epoch)
                    _movedOn.value = notice.epoch
                    return
                }
                notice.secret == null && notice.removed.any { it.equals(identity.participant, ignoreCase = true) } -> {
                    stopTraffic()
                    followed[notice.epoch] = nextEvent.id
                    pendingRekeys.remove(notice.epoch)
                    _epochState.value = RoomEpochState.Removed(notice.epoch)
                    _movedOn.value = notice.epoch
                    return
                }
                notice.secret == null -> {
                    recoverFromAuthority(notice.epoch, "The room authority must restore this device")
                    return
                }
                else -> try {
                    applyEpoch(notice)
                    followed[notice.epoch] = nextEvent.id
                    pendingRekeys.remove(notice.epoch)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    epochFailureDiagnostic = codeLocationDiagnostic(error)
                    _epochState.value = RoomEpochState.RecoveryNeeded(
                        notice.epoch, error.message ?: "The room update could not move every local subsystem",
                    )
                    _movedOn.value = notice.epoch
                    return
                }
            }
        }
    }

    /**
     * Told at admission that the room is at [target], past this device: hold
     * every publication now, before `join` decides whether traffic may start,
     * and ask the authority without holding `join` up. Applying the answer
     * starts traffic under the recovered epoch (see [applyEpoch]); no answer
     * leaves the room saying it needs recovery, never looking current.
     */
    private suspend fun beginRecoveryAtOpen(target: Int) {
        val held = epochMutex.withLock {
            if (epochKeys().epoch >= target || _epochState.value !is RoomEpochState.Active) return@withLock false
            blockForRekey()
            _epochState.value = RoomEpochState.Updating(target)
            true
        }
        if (!held) return
        jobs += scope.launch {
            epochMutex.withLock {
                // A replayed rekey may have carried this device there already.
                if (epochKeys().epoch < target) recoverFromAuthority(target, "The room has moved on and its authority has not restored this device yet")
            }
        }
    }

    /** A fresh root answer is required even when rekeys already brought us current. */
    private suspend fun confirmFreshEpoch() = epochMutex.withLock {
        blockForRekey()
        val floor = { maxOf(epochKeys().epoch, expectedEpoch ?: 0, rekeyFloor.get()) }
        val live = liveEntryCheck != null
        val response = requestFreshRootEpoch(room, requireNotNull(authority), identity, transport,
            floor, now, if (live) LET_IN_WAIT_MS else freshEpochTimeoutMs, proof, signingEnd(now()), awaitLetIn = live)
        liveGrantExpiresAt = response.event.createdAt + EPOCH_MAX_AGE_SECONDS
        currentCoroutineContext().ensureActive()
        val grant = response.grant
        check(joined && grant.epoch >= floor()) { "Room admission changed while awaiting its authority" }
        check(identity.participant !in grant.removed && lock.withStateLock { identity.participant !in removedParticipants }) { "Epoch admission refused: removed" }
        check(_epochState.value !is RoomEpochState.Closed && _epochState.value !is RoomEpochState.Removed) { "This room is unavailable" }
        if (grant.epoch > epochKeys().epoch) {
            answerFromAuthority(EpochAnswer.Authority(response.event, grant), grant.epoch, "The root epoch could not be committed")
            check(epochKeys().epoch == grant.epoch && _epochState.value is RoomEpochState.Active) { "The root epoch is not committed" }
        } else {
            if (grant.epoch > 0) check(deriveEpoch(RoomEpoch(grant.epoch, requireNotNull(grant.secret))).id == epochKeys().id) {
                "The room authority returned a conflicting epoch key"
            }
            grant.members?.let { onMembers(it) }
            lock.withStateLock { removedParticipants += grant.removed }
        }
    }

    /**
     * Ask the authority, once and without blocking anything, where the room
     * is. An answer naming a newer epoch is followed exactly as a recovery
     * would be; a refusal is the authority's word and is final; silence, or an
     * answer no further on than this device, changes nothing.
     */
    private suspend fun probeAuthority() {
        val response = try {
            askAuthority(EPOCH_PROBE_TIMEOUT_MS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return
        epochMutex.withLock {
            if (_epochState.value !is RoomEpochState.Active) return
            val current = epochKeys().epoch
            val target = when (response) {
                is EpochAnswer.Member -> response.grant.epoch.epoch.takeIf { it > current } ?: return
                is EpochAnswer.Authority -> when (val grant = response.grant) {
                    is EpochGrant.Current -> grant.epoch.takeIf { it > current && grant.secret != null } ?: return
                    is EpochGrant.Refused -> current + 1
                }
            }
            blockForRekey()
            _epochState.value = RoomEpochState.Updating(target)
            answerFromAuthority(response, target, "The room has moved on and its authority has not restored this device yet")
        }
    }

    /** An answer to an epoch question: the authority's grant or refusal, or a member's verified grant. */
    private sealed interface EpochAnswer {
        val event: NostrEvent
        class Authority(override val event: NostrEvent, val grant: EpochGrant) : EpochAnswer
        class Member(override val event: NostrEvent, val grant: MemberEpochGrant) : EpochAnswer
    }

    /**
     * One epoch question, and the first answer that checks out; null when none came in
     * [timeoutMs]. The authority is asked once (kind 20468). The room's current members are
     * asked too (kind 20471), every [MEMBER_EPOCH_RETRY_MS] with a fresh request, once the
     * relays have had their chance to replay the room's rekeys: a member's grant is believed
     * only as far as the authority's own signatures prove it, and never short of the newest
     * rekey seen ([rekeyFloor]). As fold-kit's `requestRoomEpoch({ members })` does.
     */
    private suspend fun askAuthority(timeoutMs: Long, untilUnknown: Boolean = false): EpochAnswer? {
        val trusted = requireNotNull(authority)
        return coroutineScope {
            val settled = CompletableDeferred<EpochAnswer>()
            // Asking again while waiting to be let in: 'unknown' is the answer, and the next ask comes on a timer.
            val refusedUnknown = CompletableDeferred<Unit>()
            val requestedAt = now()
            val request = encodeEpochRequest(
                room.roomId, trusted, room.roomKey, identity.deviceSecretKey, identity.credential, requestedAt, proof,
                roomEnds = signingEnd(requestedAt), pqSeal = identity.activePqSealEk,
            )
            val listeners = mutableListOf<Job>()
            listeners += launch(start = CoroutineStart.UNDISPATCHED) {
                transport.subscribe(listOf(epochGrantFilter())).collect { event ->
                    if (settled.isCompleted) return@collect
                    when (val grant = decodeEpochGrant(event, room.roomId, trusted, identity.deviceSecretKey, request.id, now(),
                        sealSks = identity.sealKeys, pqSealKeys = identity.pqSealKeys)) {
                        null -> Unit
                        // Not final (kithmoot#207): the room does not know this participant yet.
                        // Keep listening; a member who lets them in answers with a grant.
                        is EpochGrant.Refused -> if (grant.reason == "unknown") { unknownHere = true; refusedUnknown.complete(Unit) }
                            else settled.complete(EpochAnswer.Authority(event, grant))
                        is EpochGrant.Current -> settled.complete(EpochAnswer.Authority(event, grant))
                    }
                }
            }
            // A room whose keeper is its desk asks the authority alone.
            if (nodeRoom == null && !authorityOnlyCatchUp) {
            val asked = ArrayDeque<String>()
            listeners += launch(start = CoroutineStart.UNDISPATCHED) {
                transport.subscribe(listOf(memberGrantFilter())).collect { event ->
                    if (settled.isCompleted) return@collect
                    val current = epochKeys()
                    val ids = synchronized(asked) { asked.toList() }
                    decodeMemberEpochGrant(
                        event, room.roomId, trusted, identity.deviceSecretKey, ids, current.epoch, current.key,
                        identity.participant, now(), expected = rekeyFloor.get().takeIf { it > 0 },
                        sealSks = identity.sealKeys, pqSealKeys = identity.pqSealKeys,
                    )?.let { settled.complete(EpochAnswer.Member(event, it)) }
                }
            }
            listeners += launch {
                rekeysReplayed.await()
                while (!settled.isCompleted) {
                    val askedAt = now()
                    val ask = encodeMemberEpochRequest(
                        room.roomId, trusted, room.roomKey, identity.deviceSecretKey, identity.credential,
                        epochKeys().epoch, askedAt, proof, roomEnds = signingEnd(askedAt), pqSeal = identity.activePqSealEk,
                    )
                    synchronized(asked) {
                        asked.addLast(ask.id)
                        while (asked.size > MEMBER_EPOCH_REQUESTS_KEPT) asked.removeFirst()
                    }
                    transport.publishRecovery(ask)
                    delay(MEMBER_EPOCH_RETRY_MS)
                }
            }
            }
            try {
                unknownHere = false
                transport.publishRecovery(request)
                withTimeoutOrNull(timeoutMs) {
                    if (!untilUnknown) settled.await()
                    else kotlinx.coroutines.selects.select<EpochAnswer?> {
                        settled.onAwait { it }
                        // A member's desk may still hand the key on: a moment for it, never the whole wait.
                        refusedUnknown.onAwait {
                            if (nodeRoom == null && !authorityOnlyCatchUp) withTimeoutOrNull(LET_IN_FIRST_ASK_MS) { settled.await() } else null
                        }
                    }
                }?.also { unknownHere = false }
            } finally {
                listeners.forEach(Job::cancel)
            }
        }
    }

    /** Recover directly to the authority's signed current epoch over the stable room channel. */
    private suspend fun recoverFromAuthority(expectedEpoch: Int, reason: String) {
        if (!epochCatchUp) return requireRecovery(expectedEpoch, "The host needs to approve this device for the new room key.")
        if (authority == null) return requireRecovery(expectedEpoch, reason)
        blockForRekey()
        _epochState.value = RoomEpochState.Updating(expectedEpoch)
        val response = try {
            askAuthority(EPOCH_RECOVERY_TIMEOUT_MS, untilUnknown = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireRecovery(expectedEpoch, error.message ?: reason)
            return
        }
        if (response == null) {
            if (unknownHere) requireRecovery(expectedEpoch, WAITING_TO_BE_LET_IN, waitingToBeLetIn = true)
            else requireRecovery(expectedEpoch, reason)
            return
        }
        answerFromAuthority(response, expectedEpoch, reason)
    }

    /**
     * Follow an answer: the authority's refusal is terminal, and a newer epoch - the
     * authority's, or one a member's grant proved - is committed and entered.
     */
    private suspend fun answerFromAuthority(response: EpochAnswer, expectedEpoch: Int, reason: String) {
        if (response is EpochAnswer.Member) return answerFromMember(response, expectedEpoch, reason)
        val event = response.event
        when (val grant = (response as EpochAnswer.Authority).grant) {
            is EpochGrant.Refused -> {
                if (nodeRoom != null) {
                    // Recovery refusal can block traffic. Only the node access
                    // verifier may act on explicit closure or device revocation.
                    requireRecovery(expectedEpoch, "The keeper has not restored this device")
                    return
                }
                if (grant.reason == "unknown") {
                    requireRecovery(expectedEpoch, WAITING_TO_BE_LET_IN, waitingToBeLetIn = true)
                    return
                }
                val current = epochKeys()
                val terminal = RekeyNotice(
                    current.epoch + 1,
                    if (grant.reason == "removed") listOf(identity.participant) else emptyList(),
                    null,
                    grant.reason == "closed",
                    null,
                    event.createdAt,
                    catchUp = true,
                )
                val outcome = try {
                    requireNotNull(epochGate).invoke(event, terminal)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    requireRecovery(expectedEpoch, error.message ?: reason)
                    return
                }
                if (outcome == EpochGateResult.PENDING) return
                stopTraffic()
                _epochState.value = if (terminal.closed) RoomEpochState.Closed(expectedEpoch) else RoomEpochState.Removed(expectedEpoch)
                _movedOn.value = expectedEpoch
            }
            is EpochGrant.Current -> {
                val current = epochKeys()
                val secret = grant.secret
                if (grant.epoch <= current.epoch || secret == null) {
                    requireRecovery(expectedEpoch, "The authority did not prove a newer room epoch")
                    return
                }
                grant.members?.let { onMembers(it) }
                val notice = RekeyNotice(grant.epoch, grant.removed, null, false, secret, event.createdAt, catchUp = true)
                val outcome = try {
                    requireNotNull(epochGate).invoke(event, notice)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    requireRecovery(expectedEpoch, error.message ?: reason)
                    return
                }
                if (outcome == EpochGateResult.PENDING) return
                // The window the authority handed over (`passed`): each is read as an epoch left,
                // at the time it was left, so a newcomer or a device back after several rekeys
                // reads the last month and not only the current epoch.
                val passed = grant.passed.map(LeftEpoch::roomEpoch)
                val leftAt = grant.passed.associate { it.epoch to it.leftAt }
                try {
                    applyEpoch(notice, crossed = passed, leftAt = leftAt)
                    pendingRekeys.keys.removeAll { it <= notice.epoch }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    requireRecovery(notice.epoch, error.message ?: "The recovered room update could not move every local subsystem")
                    return
                }
                if (passed.isNotEmpty()) {
                    runCatching { onEpochHistory(passed, emptyList(), leftAt) }.onFailure { if (it is CancellationException) throw it }
                }
            }
        }
    }

    /**
     * Enter the epoch a member's grant proved. `decodeMemberEpochGrant` has already checked
     * the whole chain against the authority's signatures, so it is committed as a catch-up,
     * exactly as the authority's own grant would be; the chain is kept so this device can hand
     * it on in turn.
     */
    private suspend fun answerFromMember(response: EpochAnswer.Member, expectedEpoch: Int, reason: String) {
        val grant = response.grant
        if (grant.epoch.epoch <= epochKeys().epoch) {
            requireRecovery(expectedEpoch, "The answer did not prove a newer room epoch")
            return
        }
        grant.members?.let { onMembers(it) }
        val notice = RekeyNotice(grant.epoch.epoch, grant.removed, null, false, grant.epoch.secret, response.event.createdAt, catchUp = true)
        val outcome = try {
            requireNotNull(epochGate).invoke(response.event, notice)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireRecovery(expectedEpoch, error.message ?: reason)
            return
        }
        if (outcome == EpochGateResult.PENDING) return
        try {
            // Every epoch the grant carried this device over is read as one left.
            applyEpoch(notice, crossed = grant.chain.dropLast(1))
            grant.chain.zip(grant.rekeys).forEach { (value, rekey) -> followed.putIfAbsent(value.epoch, rekey.id) }
            pendingRekeys.keys.removeAll { it <= notice.epoch }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireRecovery(notice.epoch, error.message ?: "The recovered room update could not move every local subsystem")
            return
        }
        runCatching { onEpochHistory(grant.chain, grant.rekeys, emptyMap()) }.onFailure { if (it is CancellationException) throw it }
    }

    /** The epoch this session is in step at, above 0, for the member desk; null when it is not. */
    private fun inStepEpoch(): Int? {
        val state = _epochState.value as? RoomEpochState.Active ?: return null
        return state.epoch.takeIf { it > 0 && it == epochKeys().epoch }
    }

    /**
     * Run the member desk for as long as the session lasts: every 20472 on the room tells it
     * somebody answered a device, and every 20471 may be answered after its jitter. Each
     * answer is a child of the request listener, so leaving the room cancels it.
     */
    /**
     * This device answers no member's catch-up again, for as long as the session lasts, and asks
     * the room's authority alone: the room now asks before letting people in, and only the
     * authority's desk, which asks who is known, may hand the room's key on. As the web
     * session's `stopMemberEpochDesk`.
     */
    fun stopMemberEpochDesk() {
        // Nor does it ask a member: the room's authority alone hands its key on now.
        authorityOnlyCatchUp = true
        val running = synchronized(memberDeskJobs) {
            memberDeskOff = true
            memberDeskJobs.toList().also { memberDeskJobs.clear() }
        }
        running.forEach(Job::cancel)
    }

    /**
     * The room's authority turns its key, removing nobody, so calls go on: the web session's
     * `rekey({ scheduled: true })`, as its maker does on changing a room to asking first.
     * Sealed to every device in the roster now and to this one, with the epoch commitment and
     * the room's member list ([members] with everybody in the roster and this participant,
     * less the removed). Published, then followed as any rekey is, through the same gate and
     * vault, so a restart finds it as it would a rekey from anybody else. The new epoch.
     *
     * Every part a large room needs is kept by a relay before the event that names them is
     * offered. Without a relay's word that it kept that event, this throws
     * [RekeyUnconfirmedException]: one may hold it all the same, and members may have followed
     * it, so the next call sends the same signed event again, whatever [members] says by then.
     * A second key for the epoch would split the room. It is signed afresh only when the first
     * offer reached no relay or every relay refused it outright, or once another rekey took its
     * epoch. The signed event is held in memory: leaving or a restart lets go of it, and joining
     * again follows it if a relay did keep it. One no relay will be offered again (see RelayGate)
     * stays unconfirmed until then.
     */
    suspend fun rekeyScheduled(authoritySecretKey: ByteArray, members: Collection<String>): Int =
        rekeyScheduled(authoritySecretKey, members, MAX_REKEY_EVENT_BYTES)

    /** [maxBytes] is the size past which a rekey is split into parts; tests lower it. */
    internal suspend fun rekeyScheduled(authoritySecretKey: ByteArray, members: Collection<String>, maxBytes: Int): Int {
        val trusted = requireNotNull(authority) { "This room has no authority" }
        require(Schnorr.publicKeyHex(authoritySecretKey).equals(trusted, ignoreCase = true)) { "Only the room's authority can turn its key" }
        val rekey = epochMutex.withLock {
            val state = _epochState.value
            if (state is RoomEpochState.Closed || state is RoomEpochState.Removed) {
                heldRekey = null
                error("This device is no longer in the room")
            }
            val again = heldRekey?.takeIf { epochKeys().epoch < it.epoch || followedInto(it) }
            if (again != null) again.also { offerHeldRekey(it, first = false) }
            else {
                heldRekey = null
                val signed = signScheduledRekey(authoritySecretKey, members, maxBytes)
                try { for (part in signed.parts) if (!keptByRelay(part)) throw RekeyUnconfirmedException() }
                catch (none: PublicationNotOfferedException) { throw RekeyUnconfirmedException(none) }
                // Held before it is offered: from then on a relay may have it.
                lock.withStateLock {
                    check(joined) { "This device has left the room" }
                    heldRekey = signed
                }
                signed.also { offerHeldRekey(it, first = true) }
            }
        }
        rekey.parts.forEach { onRekeyEvent(it) }
        onRekeyEvent(rekey.primary)
        epochMutex.withLock {
            check(followedInto(rekey)) { "This device could not follow the room's new key" }
            if (heldRekey === rekey) heldRekey = null
        }
        return rekey.epoch
    }

    /** Whether this device went into [rekey]'s epoch by it, not by another rekey. Under [epochMutex]. */
    private fun followedInto(rekey: HeldRekey): Boolean =
        followed[rekey.epoch] == rekey.primary.id || epochKeys().id == rekey.epochId

    /** Offer [rekey] unless a relay is known to have it. Returns only once one is. */
    private suspend fun offerHeldRekey(rekey: HeldRekey, first: Boolean) {
        if (rekey.confirmed || transport.relayAccepted(rekey.primary.id)) { rekey.confirmed = true; return }
        try {
            if (keptByRelay(rekey.primary) || rekey.confirmed) { rekey.confirmed = true; return }
        } catch (none: PublicationNotOfferedException) {
            if (first) heldRekey = null
            throw RekeyUnconfirmedException(none)
        }
        // A later refusal says nothing about where an earlier offer of the same event went.
        if (first && transport.refusedOutright(rekey.primary.id)) heldRekey = null
        throw RekeyUnconfirmedException()
    }

    /** Whether a relay is known to have kept [event]. No answer in time is a no, not a cancellation. */
    private suspend fun keptByRelay(event: NostrEvent): Boolean {
        val answered = try { transport.publishConfirmed(event) }
        catch (_: TimeoutCancellationException) { currentCoroutineContext().ensureActive(); false }
        catch (_: PublicationUnconfirmedException) { false }
        return answered || transport.relayAccepted(event.id)
    }

    /** Sign the next key for everybody here. Under [epochMutex]. */
    private fun signScheduledRekey(authoritySecretKey: ByteArray, members: Collection<String>, maxBytes: Int): HeldRekey {
        check(_epochState.value is RoomEpochState.Active) { "This device is still catching up with the room" }
        val current = epochKeys()
        val since = now() - HISTORY_WINDOW_SECONDS
        val (devices, listed) = lock.withStateLock {
            val removed = removedParticipants.map(String::lowercase).toSet()
            val present = roster.values.filter { !it.left && it.participant.lowercase() !in removed }
            // Every member device seen within the month, online or not, as the web's scheduled
            // rekey does: this device first, then the roster, then the rest newest first.
            val recent = devicesSeen.entries.filter { (_, seen) -> seen.second >= since && seen.first !in removed }
                .sortedByDescending { it.value.second }
            (listOf(identity.devicePubkey.lowercase()) + present.map { it.device.lowercase() } + recent.map { it.key }).distinct() to
                (members.map(String::lowercase) + present.map { it.participant.lowercase() } +
                    recent.map { it.value.first } + identity.participant.lowercase())
                    .filter { it !in removed }.distinct().sorted()
        }
        val next = RoomEpoch(current.epoch + 1, Entropy.bytes(32))
        val recipientSpecs = lock.withStateLock {
            devices.map { raw ->
                val d = raw.lowercase()
                if (d == identity.devicePubkey.lowercase()) {
                    RekeyRecipient(d, identity.credential, identity.activePqSealEk)
                } else {
                    RekeyRecipient(d, peerCredentials[d], peerPqSeals[d])
                }
            }
        }
        return try {
            val (primary, parts) = encodeRekeyEvents(room.roomId, authoritySecretKey, current, next, recipientSpecs, emptyList(), now(),
                commit = true, members = listed, scheduled = true, maxBytes = maxBytes)
            HeldRekey(next.epoch, deriveEpoch(next).id, primary, parts)
        } finally { next.secret.fill(0) }
    }

    @Volatile private var memberDeskOff = false

    /** Set by [stopMemberEpochDesk]: catch-up asks the room's authority alone. */
    @Volatile private var authorityOnlyCatchUp = authorityOnlyCatchUp

    /** This device hands the room's key to no member and asks the room's authority alone. */
    val followsAuthorityOnly: Boolean get() = memberDeskOff && authorityOnlyCatchUp
    private val memberDeskJobs = mutableListOf<Job>()

    private fun startMemberDesk(desk: MemberEpochDesk) {
        synchronized(memberDeskJobs) {
            if (memberDeskOff) return
            memberDeskJobs += startMemberDeskJobs(desk)
        }
    }

    private fun startMemberDeskJobs(desk: MemberEpochDesk): List<Job> {
        val started = mutableListOf<Job>()
        started += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.subscribe(listOf(memberGrantSeenFilter())).collect { desk.onGrant(it) }
        }
        started += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            coroutineScope {
                transport.subscribe(listOf(memberRequestFilter())).collect { event ->
                    val decision = desk.onRequest(event, inStepEpoch())
                    if (decision is MemberDeskDecision.Answer) launch {
                        if (decision.delayMs > 0) delay(decision.delayMs)
                        if (!memberDeskOff) desk.answer(decision.request, inStepEpoch())?.let(transport::publishRecovery)
                    }
                }
            }
        }
        jobs += started
        return started
    }

    private suspend fun requireRecovery(epoch: Int, reason: String, waitingToBeLetIn: Boolean = false) {
        blockForRekey()
        _epochState.value = RoomEpochState.RecoveryNeeded(epoch, reason, waitingToBeLetIn, askingOnItsOwn = waitingToBeLetIn)
        if (epoch > (_movedOn.value ?: 0)) _movedOn.value = epoch
        if (waitingToBeLetIn) startLetInWait()
    }

    /**
     * Waiting to be let in, ask again on its own: soon after the knock, then less often, for
     * [LET_IN_WAIT_SECONDS], so the device is in as soon as somebody lets it in. Once that has
     * passed with no answer, the room says so and Retry starts another wait. One wait at a time.
     */
    private fun startLetInWait() {
        synchronized(letInWaitLock) {
            if (letInWait?.isActive == true || !lock.withStateLock { joined }) return
            val until = now() + LET_IN_WAIT_SECONDS
            letInWait = scope.launch { askUntilLetIn(until) }.also { job -> jobs += job }
        }
    }

    private fun waitingToBeLetIn(): RoomEpochState.RecoveryNeeded? =
        (_epochState.value as? RoomEpochState.RecoveryNeeded)?.takeIf { it.waitingToBeLetIn }

    private suspend fun askUntilLetIn(until: Long) {
        var gapMs = LET_IN_FIRST_ASK_MS
        while (true) {
            delay(gapMs)
            val waiting = waitingToBeLetIn() ?: return
            if (now() >= until) {
                epochMutex.withLock { waitingToBeLetIn()?.let { _epochState.value = it.copy(askingOnItsOwn = false) } }
                return
            }
            val answer = try {
                askAuthority(gapMs, untilUnknown = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            if (answer != null) epochMutex.withLock {
                // Let in, or removed, or closed: the answer settles it, as a manual retry's would.
                val still = waitingToBeLetIn() ?: return
                answerFromAuthority(answer, maxOf(waiting.expectedEpoch, still.expectedEpoch), still.reason)
                if (waitingToBeLetIn() == null) return
            }
            gapMs = minOf(gapMs * 2, LET_IN_LAST_ASK_MS)
        }
    }

    private suspend fun blockForRekey() {
        lock.withStateLock {
            publicationAllowed = false
            clearOutgoingLiveRecordingLocked()
            responseJob?.cancel()
        }
        if (!transportBlocked) {
            onEpochBlocked()
            transport.beginRekey()
            transportBlocked = true
        }
    }

    /** [leftAt]: when each of [crossed], or the epoch being left, was left, where the answer said; otherwise the notice's time. */
    private suspend fun applyEpoch(notice: RekeyNotice, crossed: List<RoomEpoch> = emptyList(), leftAt: Map<Int, Long> = emptyMap()) {
        keeperTransitionFrom = null
        notice.sealedMode?.let { lastRekeyMode = it }
        pendingRekeyShards.headMap(notice.epoch, true).clear()
        val secret = requireNotNull(notice.secret)
        val next = deriveEpoch(RoomEpoch(notice.epoch, secret))
        stopTraffic()
        transport.rekey(next.key)
        onEpochApplied(notice, next)
        val gap = lock.withStateLock {
            val from = activeEpoch
            val between = crossed.filter { it.epoch > from.epoch && it.epoch < next.epoch }.distinctBy { it.epoch }
            for (left in listOf(from) + between.map(::deriveEpoch)) keepPastLocked(listOf(left), leftAt[left.epoch] ?: notice.at)
            notice.removed.forEach { removedParticipants += it.lowercase() }
            // Joins continue, and the old roster can still advertise live
            // microphones and presentations. A signed replacement uses new
            // private publications and new room references. Keep this local
            // to the forwarded adapter and never modify ordinary presence.
            val continuing = call?.id
            if (nodeRoom != null && continuing != null && notice.removed.isNotEmpty()) {
                retiredRtpReferences = roster.values.asSequence().filter {
                    !it.left && it.call?.id == continuing && it.participant !in removedParticipants
                }.associate { entry -> entry.device to entry.tracks.map { it.trackId }.toSet() }
            }
            activeEpoch = next
            notice.removed.forEach { removed ->
                roster.entries.removeAll { it.value.participant.equals(removed, ignoreCase = true) }
            }
            refreshRecordingCaptureStateLocked()
            respondedTo.clear()
            departed.clear()
            EpochGap(from.epoch, next.epoch, now()).takeIf { next.epoch > from.epoch + 1 + between.size }
        }
        handPastToTransport()
        if (gap != null) _epochGaps.value = _epochGaps.value + gap
        _epochState.value = RoomEpochState.Active(next.epoch, next.id, notice.scheduled)
        _movedOn.value = null
        recompute()
        if (settled && joined) {
            transport.completeRekey()
            transportBlocked = false
            startTrafficJobs()
            lock.withStateLock { publicationAllowed = true }
            announceIfPublishing(reply = true)
            onEpochReady(next)
        }
    }

    /** Tell the transport which left epochs are read, so a quiet room can open drops sealed under them. */
    private fun handPastToTransport() {
        transport.keepPast(lock.withStateLock { pastEpochs.descendingMap().values.map { it.keys.key } })
    }

    /** Keep [left] as epochs left at [leftAt], then drop the oldest past the age and count limits. */
    private fun keepPastLocked(left: List<EpochKeys>, leftAt: Long) {
        for (keys in left) pastEpochs[keys.epoch] = PastEpoch(keys, leftAt)
        val oldest = now() - CHAT_RETENTION_SECONDS
        pastEpochs.values.removeAll { it.leftAt < oldest }
        while (pastEpochs.size > MAX_PAST_EPOCHS) pastEpochs.pollFirstEntry()
    }

    private fun noteConflict(conflict: EpochConflict) {
        val seen = _epochConflicts.value
        if (seen.none { it.epoch == conflict.epoch && it.other == conflict.other }) _epochConflicts.value = seen + conflict
    }

    private fun stopTraffic() {
        trafficJobs.forEach(Job::cancel)
        trafficJobs.clear()
    }

    private fun <K, V> TreeMap<K, V>.lastKeyOrNull(): K? = if (isEmpty()) null else lastKey()

    private fun rekeyFilter() = Filter(
        kinds = listOf(KIND_ROOM_REKEY, KIND_ROOM_REKEY_SHARD),
        authors = listOfNotNull(authority),
        tags = mapOf("#d" to listOf(room.roomId)),
    )

    private fun epochRequestFilter() = Filter(
        kinds = listOf(KIND_EPOCH_REQUEST),
        tags = mapOf("#d" to listOf(room.roomId), "#p" to listOfNotNull(authority)),
    )

    private fun epochGrantFilter() = Filter(
        kinds = listOf(KIND_EPOCH_GRANT),
        authors = listOfNotNull(authority),
        tags = mapOf("#d" to listOf(room.roomId), "#p" to listOf(identity.devicePubkey)),
    )

    private fun memberGrantFilter() = Filter(
        kinds = listOf(KIND_MEMBER_EPOCH_GRANT),
        tags = mapOf("#d" to listOf(room.roomId), "#p" to listOf(identity.devicePubkey)),
    )

    private fun memberGrantSeenFilter() = Filter(
        kinds = listOf(KIND_MEMBER_EPOCH_GRANT),
        tags = mapOf("#d" to listOf(room.roomId)),
    )

    private fun memberRequestFilter() = Filter(
        kinds = listOf(KIND_MEMBER_EPOCH_REQUEST),
        tags = mapOf("#d" to listOf(room.roomId)),
    )

    private fun rosterFilter() = Filter(
        kinds = listOf(KIND_ROSTER),
        tags = mapOf("#d" to listOf(epochKeys().id)),
    )

    /**
     * Delivery receipts on every chat stream this session reads, from the
     * oldest worth asking for (`DeliveredLedger.since`), with a `limit` of
     * their own. Null when this session reads none.
     */
    private fun receiptFilter(): Filter? {
        val ledger = deliveredLedger ?: return null
        if (deliveryInDrops || policy?.quiet == true) return null
        val since = runCatching { ledger.since() }.getOrNull()?.coerceIn(0, now()) ?: now()
        return Filter(
            kinds = listOf(KIND_DELIVERY_RECEIPT),
            tags = mapOf("#d" to lock.withStateLock { listOf(activeEpoch.id) + pastEpochs.descendingMap().values.map { it.keys.id } }),
            since = since,
            limit = MAX_DELIVERY_RECEIPTS_FETCHED,
        )
    }

    /** The current epoch and every epoch left that is still read, newest first. */
    private fun chatEpochIds(): List<String> =
        lock.withStateLock { listOf(activeEpoch.id) + pastEpochs.descendingMap().values.map { it.keys.id } }

    /** Chat on [epochs], in one filter, as far back as chat is kept. */
    private fun chatFilter(epochs: List<String>) = Filter(
        kinds = listOf(KIND_CHAT),
        tags = mapOf("#d" to epochs),
        since = now() - CHAT_RETENTION_SECONDS,
    )

    private fun signalFilter() = Filter(
        kinds = listOf(KIND_SIGNAL_WRAP),
        tags = mapOf("#p" to listOf(identity.devicePubkey)),
    )
}
