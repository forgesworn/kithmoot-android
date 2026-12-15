package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.Room
import dev.forgesworn.kithmoot.protocol.RoomPolicy
import dev.forgesworn.kithmoot.protocol.KindredProof
import dev.forgesworn.kithmoot.protocol.EpochKeys
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RekeyNotice
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlin.random.Random

/** Shared setup for the session tests. Keys are fixed so failures are reproducible. */
object Fixtures {

    const val CREDENTIAL_EXPIRY: Long = 100_000

    /** A quiet room: no heartbeat, no sweep, so a test counts only the traffic it caused. */
    val QUIET = SessionTiming(heartbeatIntervalMs = 600_000, sweepIntervalMs = 600_000)

    fun room(seed: Byte = 7): Room = deriveRoom(ByteArray(32) { seed })

    fun key(seed: Int): ByteArray = ByteArray(32) { (seed + it).toByte() }

    fun primary(room: Room, participantSeed: Int, deviceSeed: Int): PrimaryIdentity =
        PrimaryIdentity.create(
            roomId = room.roomId,
            expiresAt = CREDENTIAL_EXPIRY,
            createdAt = 0,
            participantSecretKey = key(participantSeed),
            deviceSecretKey = key(deviceSeed),
        )

    /**
     * A second device for a person who already has one. The participant key is
     * used to sign the credential and then goes nowhere near the new device.
     */
    fun secondary(room: Room, owner: PrimaryIdentity, deviceSeed: Int): SecondaryIdentity {
        val deviceSecretKey = key(deviceSeed)
        val credential = owner.enrolNow(
            devicePubkey = Schnorr.publicKeyHex(deviceSecretKey),
            roomId = room.roomId,
            expiresAt = CREDENTIAL_EXPIRY,
            createdAt = 0,
        )
        return SecondaryIdentity.adopt(credential, deviceSecretKey, room.roomId, now = 0)
            ?: error("the credential we just minted should be adoptable")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.session(
    room: Room,
    identity: RoomIdentity,
    relay: FakeRelay,
    timing: SessionTiming = Fixtures.QUIET,
    seed: Int = 7,
    policy: RoomPolicy? = null,
    proof: KindredProof? = null,
    authority: String? = null,
    initialEpoch: EpochKeys = EpochKeys(0, room.roomId, room.roomKey),
    epochSettleMs: Long = 0,
    epochGate: (suspend (NostrEvent, RekeyNotice) -> EpochGateResult)? = null,
    onEpochApplied: suspend (RekeyNotice, EpochKeys) -> Unit = { _, _ -> },
    epochResponder: (suspend (NostrEvent) -> NostrEvent?)? = null,
    expectedEpoch: Int? = null,
    epochProbe: Boolean = false,
    authorityOnlyCatchUp: Boolean = false,
    onEpochBlocked: () -> Unit = {},
    onEpochReady: (EpochKeys) -> Unit = {},
    onVerifiedOwnEvent: (NostrEvent) -> Unit = {},
    chatOutbox: PendingChatOutbox? = null,
    ends: Long? = null,
    memberEpochDesk: dev.forgesworn.kithmoot.epoch.MemberEpochDesk? = null,
    onEpochHistory: suspend (List<dev.forgesworn.kithmoot.protocol.RoomEpoch>, List<NostrEvent>, Map<Int, Long>) -> Unit = { _, _, _ -> },
    transport: dev.forgesworn.kithmoot.relay.RoomTransport = relay.transport(),
    initialPastEpochs: List<PastEpoch> = emptyList(),
    initialRemoved: Collection<String> = emptyList(),
    requireFreshEpoch: Boolean = false,
    freshEpochTimeoutMs: Long = 20_000,
    receiptWriter: DeliveryReceiptWriter? = null,
    deliveredLedger: DeliveredLedger? = null,
    blockedParticipant: (String) -> Boolean = { false },
    onMembers: suspend (List<String>) -> Unit = {},
): RoomSession = RoomSession(
    room = room,
    identity = identity,
    transport = transport,
    scope = backgroundScope,
    timing = timing,
    now = { currentTime / 1000 },
    random = Random(seed),
    policy = policy,
    proof = proof,
    authority = authority,
    initialEpoch = initialEpoch,
    epochSettleMs = epochSettleMs,
    epochGate = epochGate,
    onEpochApplied = onEpochApplied,
    epochResponder = epochResponder,
    expectedEpoch = expectedEpoch,
    requireFreshEpoch = requireFreshEpoch,
    freshEpochTimeoutMs = freshEpochTimeoutMs,
    epochProbe = epochProbe,
    authorityOnlyCatchUp = authorityOnlyCatchUp,
    onEpochBlocked = onEpochBlocked,
    onEpochReady = onEpochReady,
    onVerifiedOwnEvent = onVerifiedOwnEvent,
    chatOutbox = chatOutbox,
    ends = ends,
    memberEpochDesk = memberEpochDesk,
    onEpochHistory = onEpochHistory,
    initialPastEpochs = initialPastEpochs,
    initialRemoved = initialRemoved,
    receiptWriter = receiptWriter,
    deliveredLedger = deliveredLedger,
    blockedParticipant = blockedParticipant,
    onMembers = onMembers,
)
