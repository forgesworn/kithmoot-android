package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.protocol.SpryOffer
import dev.forgesworn.kithmoot.session.SpryRosterRow
import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ending Spry sharing the node has not confirmed: the common cases, by their shared names. */
class SpryWithdrawalTest {
    private val participant = "1".repeat(64)
    private val room = "2".repeat(64)
    private val secret = "3".repeat(64)
    private val pairing = "p".repeat(43)
    private val https = "https://mine.example.org"
    private val ownKey = "e".repeat(64)
    private val spry = "spry://${"c".repeat(64)}?relay=wss%3A%2F%2Frelay.example.org"
    private val t0 = 1_800_000_000_000L
    private val nowSeconds = System.currentTimeMillis() / 1000
    private fun token(c: Char) = c.toString().repeat(43)
    private fun offer(endpoint: String = https, c: Char = 'a') = SpryOffer(endpoint, token(c), nowSeconds + 3_600)
    private fun key(n: Int) = n.toString(16).padStart(64, '0')

    private fun record(
        endpoint: String = https, offer: SpryOffer? = offer(endpoint), state: SpryWithdrawalState = SpryWithdrawalState.PENDING,
        pairing: String = this.pairing, room: String = this.room, keys: List<String> = emptyList(), createdAt: Long = t0,
        reason: SpryWithdrawalReason = SpryWithdrawalReason.STOP,
    ) = SpryWithdrawal(participant, room, endpoint, pairing, if (state == SpryWithdrawalState.EXPIRED) null else secret, offer, reason,
        state = state, keys = keys, createdAt = createdAt)

    private class Memory : RoomStorage {
        var bytes: ByteArray? = null
        override fun read() = bytes?.copyOf()
        override fun write(value: ByteArray) { bytes = value.copyOf() }
        override fun reset() { bytes = null }
    }

    private fun refused(status: Int, error: String? = null, code: String? = null) = SpryRequestException(status, refusal = SpryRefusal.of(status,
        buildJsonObject { if (error != null) put("error", error); if (code != null) put("code", code) }))

    private val L1 = "Approval required."
    private val L2 = "Spry is no longer paired. Pair it again."
    private val L3 = "Spry is already helping too many calls."

    /** A node whose answers each test sets; it counts every request. */
    private class Node : SpryWithdrawalNode {
        val calls = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val changes = mutableListOf<SpryDevicesChange>()
        val revisions = mutableListOf<Long>()
        var grant: () -> SpryOffer = { throw SpryRequestException() }
        var remove: (SpryOffer) -> Unit = {}
        var devices: (SpryDevicesChange) -> SpryDevicesAnswer = { SpryDevicesAnswer(sealed = true, enforced = true, devices = 1) }
        var before: suspend (String) -> Unit = {}
        override suspend fun grant(record: SpryWithdrawal): SpryOffer { before("grant"); calls += "grant"; return grant() }
        override suspend fun remove(record: SpryWithdrawal, offer: SpryOffer) { before("remove"); calls += "remove"; removed += offer.token; remove(offer) }
        override suspend fun devices(record: SpryWithdrawal, offer: SpryOffer, change: SpryDevicesChange, revision: Long): SpryDevicesAnswer {
            before("devices"); calls += "devices"; changes += change; revisions += revision; return devices(change)
        }
    }

    private suspend fun settle(record: SpryWithdrawal, node: Node, store: SpryWithdrawalStore? = null, now: Long = t0) =
        spryWithdrawalSettle(record, node, { now }, null) { store?.update(it) ?: true }

    private fun worker(store: SpryWithdrawalStore, node: Node, clock: () -> Long = { t0 }, current: Boolean = true, scope: CoroutineScope) =
        SpryWithdrawals(store, node, allowsNostr = { true }, isCurrent = { current }, clock = clock, scope = scope)

    // --- the stop ordering ---

    private class Steps(private val full: Boolean = false) : SpryStopSteps {
        val order = mutableListOf<String>()
        override fun block() { order += "block" }
        override suspend fun write() { order += "write"; if (full) throw SpryWithdrawalFull() }
        override fun unblock() { order += "unblock" }
        override suspend fun saveChoiceOff() { order += "choice" }
        override fun moveOwn() { order += "move" }
        override fun wake() { order += "wake" }
    }

    @Test fun `record precedes choice`() = runBlocking<Unit> {
        val steps = Steps()
        assertEquals(SpryStopResult.Recorded, spryStop(steps))
        // The store write comes before the choice save, and both before own moves and the worker wakes.
        assertEquals(listOf("block", "write", "choice", "move", "wake"), steps.order)
    }

    @Test fun `store full refuses`() = runBlocking<Unit> {
        val store = SpryWithdrawalStore(Memory())
        repeat(3) { store.put(record(room = key(1000 + it), state = SpryWithdrawalState.EXPIRED)) }
        repeat(SPRY_WITHDRAWAL_LIVE_CAP) { store.put(record(room = key(it))) }
        // Expired records do not count; the 65th live one is refused, and nothing is evicted.
        assertFailsWith<SpryWithdrawalFull> { store.put(record(room = key(500))) }
        assertEquals(SPRY_WITHDRAWAL_LIVE_CAP + 3, store.all().size)
        // Replacing a live record is not a new one.
        store.put(record(room = key(0)).copy(share = true))
        assertTrue(store.get(record(room = key(0)).id)!!.share)
        // A refused write undoes the block and never saves the choice: sharing continues, with S7.
        val steps = Steps(full = true)
        assertEquals(SpryStopResult.Full, spryStop(steps))
        assertEquals(listOf("block", "write", "unblock"), steps.order)
        assertTrue(SpryWithdrawalWords.s7(SpryPairingKind.HAND).startsWith("KithMoot is already waiting for Spry to confirm 64 requests"))
        assertTrue(SpryWithdrawalWords.s7(SpryPairingKind.HAND).endsWith(SpryWithdrawalWords.R1))
        assertTrue(SpryWithdrawalWords.s7(SpryPairingKind.BUILT_IN).endsWith(SpryWithdrawalWords.R2))
    }

    @Test fun `expired records are capped apart, oldest first`() {
        var records = (0 until SPRY_WITHDRAWAL_EXPIRED_CAP).map { record(room = key(it), state = SpryWithdrawalState.EXPIRED, createdAt = t0 + it) }
        records = spryWithdrawalAdmit(records, record(room = key(9999), state = SpryWithdrawalState.EXPIRED, createdAt = t0 + 9999))
        assertEquals(SPRY_WITHDRAWAL_EXPIRED_CAP, records.size)
        assertTrue(records.none { it.room == key(0) })
    }

    // --- the room's gates ---

    @Test fun `reopen seeds before collectors`() {
        val store = SpryWithdrawalStore(Memory())
        val held = offer()
        store.put(record(offer = held))
        // The room reads its records first: an old descriptor carrying the token, arriving at once, is blocked.
        val gate = SpryRoomGate(store.forRoom(participant, room))
        assertTrue(gate.blocks(held.copy(relayed = true)))
        // ...and never vouched on, where it otherwise would be.
        val roster = listOf(SpryRosterRow("d1", participant, ownKey, false), SpryRosterRow("d2", "4".repeat(64), key(7), false))
        fun vouches(blocked: (SpryOffer) -> Boolean): Int {
            val voucher = SpryVoucher("d1", ownKey, clock = { 1_000_000 }, jitter = { 0 })
            voucher.redeemed(held)
            voucher.due(listOf(held), null, roster.take(1), blocked)
            return voucher.due(listOf(held), null, roster, blocked).size
        }
        assertEquals(1, vouches { false })
        assertEquals(0, vouches(gate::blocks))
    }

    @Test fun `pending keeps redeeming`() = runBlocking<Unit> {
        val held = offer()
        val gate = SpryRoomGate(listOf(record(offer = held)), currentPairing = pairing)
        // No /v1/grants in the room; the recorded token is still the one to redeem, but never published.
        assertFalse(gate.mayRequestGrant())
        assertEquals(held, gate.recorded())
        assertTrue(gate.blocks(held))
        // The worker asks only for the removal: zero /v1/grants while the token is known.
        val node = Node().apply { remove = { throw SpryRequestException() } }
        assertIs<SpryWithdrawalOutcome.Waiting>(settle(record(offer = held), node))
        assertEquals(listOf("remove"), node.calls)
    }

    @Test fun `null offer gates own endpoint`() = runBlocking<Unit> {
        val gate = SpryRoomGate(listOf(record(offer = null)))
        assertTrue(gate.blocks(offer(c = 'z')))
        assertFalse(gate.blocks(offer(endpoint = "https://theirs.example.org", c = 'z')))
        assertNull(gate.recorded())
        // Settling learns the token from /v1/grants, then removes it.
        val learned = offer(c = 'l')
        val node = Node().apply { grant = { learned } }
        assertEquals(SpryWithdrawalOutcome.Settled(setOf(learned.token)), settle(record(offer = null), node))
        assertEquals(listOf("grant", "remove"), node.calls)
    }

    @Test fun `an unreadable store gates as a tokenless record on the own endpoint`() {
        val gate = SpryRoomGate(emptyList(), unreadable = true, ownEndpoint = https)
        assertFalse(gate.mayRequestGrant())
        assertTrue(gate.blocks(offer()))
        // Other members' relays are untouched.
        assertFalse(gate.blocks(offer(endpoint = "https://theirs.example.org")))
    }

    @Test fun `foreign token never recorded`() {
        val saved = offer()
        // A saved offer from another pairing on the same endpoint, or with no pairing (v1), is not used.
        assertNull(spryRecordableOffer(null, saved, "q".repeat(43), pairing, https))
        assertNull(spryRecordableOffer(null, saved, null, pairing, https))
        assertNull(spryRecordableOffer(null, saved.copy(relayed = true), pairing, pairing, https))
        assertNull(spryRecordableOffer(offer(endpoint = "https://theirs.example.org"), null, null, pairing, https))
        assertEquals(saved, spryRecordableOffer(null, saved, pairing, pairing, https))
        val own = offer(c = 'o')
        assertEquals(own, spryRecordableOffer(own, saved, "q".repeat(43), pairing, https))
        // The offer store keeps the pairing id: v2 entries carry it, v1 entries read without one.
        val v2 = SpryOfferStore.encode(saved, pairing)
        assertEquals(SpryOfferEntry(saved, pairing), SpryOfferStore.entry(v2, nowSeconds))
        assertEquals(SpryOfferEntry(saved, null), SpryOfferStore.entry(saved.toJson(), nowSeconds))
        assertEquals(SpryOfferEntry(saved, null), SpryOfferStore.entry(SpryOfferStore.encode(saved, null), nowSeconds))
    }

    // --- settle ---

    @Test fun `grant removal 403 verified`() = runBlocking<Unit> {
        val first = offer(c = 'a')
        val other = offer(c = 'b')
        // The code: ask /v1/grants, remove the different token it names.
        val store = SpryWithdrawalStore(Memory()).also { it.put(record(offer = first)) }
        val node = Node().apply {
            grant = { other }
            remove = { if (it.token == first.token) throw refused(403, L1, SPRY_CODE_GRANT_OTHER_PAIRING) }
        }
        assertEquals(SpryWithdrawalOutcome.Settled(setOf(first.token, other.token)), settle(record(offer = first), node, store))
        assertEquals(listOf("remove", "grant", "remove"), node.calls)
        assertEquals(other.token, store.all().single().offer?.token)
        // L1 with no code: the same token comes back, so it waits.
        val same = Node().apply { grant = { first }; remove = { throw refused(403, L1) } }
        assertIs<SpryWithdrawalOutcome.Waiting>(settle(record(offer = first), same))
        // L1, then L2 or L3 at /v1/grants: no grant is left, so it settles.
        for ((status, text) in listOf(403 to L2, 429 to L3)) {
            val gone = Node().apply { grant = { throw refused(status, text) }; remove = { throw refused(403, L1) } }
            assertIs<SpryWithdrawalOutcome.Settled>(settle(record(offer = first), gone))
        }
        // `pairing-unknown` at removal settles at once.
        val unknown = Node().apply { remove = { throw refused(403, L1, SPRY_CODE_PAIRING_UNKNOWN) } }
        assertIs<SpryWithdrawalOutcome.Settled>(settle(record(offer = first), unknown))
        assertEquals(listOf("remove"), unknown.calls)
        // A different token again after the one repeat waits.
        var n = 0
        val churn = Node().apply { grant = { offer(c = 'c' + n++) }; remove = { throw refused(403, L1) } }
        assertIs<SpryWithdrawalOutcome.Waiting>(settle(record(offer = first), churn))
        assertEquals(listOf("remove", "grant", "remove", "grant"), churn.calls)
    }

    @Test fun `grants full settles`() = runBlocking<Unit> {
        for (answer in listOf(refused(429, L3), refused(429, "Busy.", SPRY_CODE_GRANTS_FULL), refused(403, L2), refused(403, "x", SPRY_CODE_PAIRING_UNKNOWN))) {
            val node = Node().apply { grant = { throw answer } }
            assertEquals(SpryWithdrawalOutcome.Settled(emptySet()), settle(record(offer = null), node))
        }
        // "Too many requests" is a rate limit, not a full node; L1 at /v1/grants is not L2; L3 at the wrong status is nothing.
        for (answer in listOf(refused(429, "Too many requests. Try again shortly."), refused(403, L1), refused(403, L3), SpryRequestException())) {
            val node = Node().apply { grant = { throw answer } }
            assertIs<SpryWithdrawalOutcome.Waiting>(settle(record(offer = null), node))
        }
    }

    @Test fun `proxy 403 is not node`() = runBlocking<Unit> {
        val client = OkHttpClient()
        fun answer(type: String, body: String): SpryRefusal = MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403).setHeader("Content-Type", type).setBody(body))
            client.newCall(Request.Builder().url(server.url("/v1/grants/remove")).post("{}".toRequestBody()).build()).execute().use { SpryClient.refusal(403, it) }
        }
        val l1 = """{"error":"Approval required."}"""
        assertEquals(SpryLegacyRefusal.APPROVAL_REQUIRED, answer("application/json", l1).legacy)
        // A proxy's page, a JSON body with other text, a charset or an oversized body say nothing.
        assertEquals(SpryRefusal.NONE, answer("text/html", l1))
        assertEquals(SpryRefusal.NONE, answer("application/json; charset=utf-8", l1))
        assertEquals(SpryRefusal(null, null), answer("application/json", """{"error":"Forbidden"}"""))
        assertEquals(SpryRefusal.NONE, answer("application/json", """{"error":"Approval required.","pad":"${"x".repeat(500)}"}"""))
        assertEquals(SPRY_CODE_PAIRING_UNKNOWN, answer("application/json", """{"error":"Approval required.","code":"pairing-unknown"}""").code)
        assertNull(answer("application/json", """{"error":"Approval required.","code":"Pairing Unknown"}""").code)
        // Untrusted 403s keep the record pending, with no verification or seal-out.
        for (refusal in listOf(SpryRefusal.NONE, SpryRefusal(null, null))) {
            val node = Node().apply { remove = { throw SpryRequestException(403, refusal = refusal) } }
            assertIs<SpryWithdrawalOutcome.Waiting>(settle(record(), node))
            assertEquals(listOf("remove"), node.calls)
        }
    }

    @Test fun `unpair 403 only for remove-self`() = runBlocking<Unit> {
        assertTrue(refused(403, L1).noPairingHeld())
        assertTrue(refused(403, "x", SPRY_CODE_PAIRING_UNKNOWN).noPairingHeld())
        assertFalse(refused(401, L1).noPairingHeld())
        assertFalse(refused(403, "This node is controlled by its keeper.").noPairingHeld())
        assertFalse(SpryRequestException(403).noPairingHeld())
        // On grant removal the same L1 never settles: the node still names this token as the pairing's.
        val node = Node().apply { grant = { offer() }; remove = { throw refused(403, L1) } }
        assertIs<SpryWithdrawalOutcome.Waiting>(settle(record(), node))
    }

    @Test fun `old node seal-out`() = runBlocking<Unit> {
        val keys = (1..40).map(::key)
        assertEquals(keys, spryWithdrawalKeys(spry, listOf(ownKey) + keys.take(10), keys + ownKey, ownKey))
        assertEquals(emptyList(), spryWithdrawalKeys(https, keys, keys, ownKey))
        assertEquals(SPRY_WITHDRAWAL_KEYS, spryWithdrawalKeys(spry, (1..100).map(::key), emptyList(), ownKey).size)
        for (status in listOf(0, 404)) for (enforced in listOf(true, false)) {
            val store = SpryWithdrawalStore(Memory())
            // A 404 seals out at once; no answer only after a pass that already went unanswered.
            val start = record(endpoint = spry, keys = keys).copy(attempts = if (status == 0) 1 else 0).also(store::put)
            val node = Node().apply {
                remove = { throw SpryRequestException(status) }
                devices = { SpryDevicesAnswer(sealed = true, enforced = enforced, devices = 1) }
            }
            val outcome = assertIs<SpryWithdrawalOutcome.Withheld>(settle(start, node, store))
            assertEquals(enforced, outcome.enforced)
            assertEquals(listOf(32, 8, 0), node.changes.map { it.remove.size })
            assertEquals(listOf(false, false, true), node.changes.map { it.seal })
            assertTrue(node.changes.flatMap { it.remove }.none { it == ownKey })
            assertEquals(node.revisions.sorted().distinct(), node.revisions)
            val kept = store.all().single()
            assertEquals(SpryWithdrawalState.WITHHELD, kept.state)
            assertEquals(emptyList(), kept.keys)
            assertEquals(node.revisions.last(), kept.revision)
            assertEquals(if (enforced) SpryWithdrawalWords.S3 else SpryWithdrawalWords.s2(SpryPairingKind.HAND),
                SpryWithdrawalWords.afterStop(outcome, SpryPairingKind.HAND))
            // A withheld retry repeats the removal only.
            val again = Node().apply { remove = { throw SpryRequestException(0) } }
            assertIs<SpryWithdrawalOutcome.Waiting>(settle(kept, again, store))
            assertEquals(listOf("remove"), again.calls)
        }
        // The first unanswered removal over spry: maybe a new node's passing failure, so no seal-out yet.
        val first = Node().apply { remove = { throw SpryRequestException(0) } }
        assertIs<SpryWithdrawalOutcome.Waiting>(settle(record(endpoint = spry, keys = keys), first))
        assertEquals(listOf("remove"), first.calls)
        // No answer to the seal: still pending, keys kept, asked again.
        val store = SpryWithdrawalStore(Memory())
        val start = record(endpoint = spry, keys = keys).copy(attempts = 1).also(store::put)
        val node = Node().apply { remove = { throw SpryRequestException(0) }; devices = { if (it.seal) throw SpryRequestException(0) else SpryDevicesAnswer(false, false, 1) } }
        assertIs<SpryWithdrawalOutcome.Waiting>(settle(start, node, store))
        assertEquals(SpryWithdrawalState.PENDING, store.all().single().state)
        assertEquals(keys, store.all().single().keys)
        // Over HTTPS no answer is only a retry.
        val plain = Node().apply { remove = { throw SpryRequestException(0) } }
        assertIs<SpryWithdrawalOutcome.Waiting>(settle(record(keys = emptyList()), plain))
        assertEquals(listOf("remove"), plain.calls)
    }

    @Test fun `new node removes over spry`() = runBlocking<Unit> {
        val node = Node()
        assertIs<SpryWithdrawalOutcome.Settled>(settle(record(endpoint = spry, keys = listOf(key(1))), node))
        assertEquals(listOf("remove"), node.calls)
    }

    private class Death : CancellationException("process died")

    @Test fun `death at each step converges`() = runBlocking<Unit> {
        val keys = (1..40).map(::key)
        // remove, then three /v1/grants/devices requests: die before each, then replay over the same store.
        for (dieAt in 0..3) {
            val store = SpryWithdrawalStore(Memory())
            store.put(record(endpoint = spry, keys = keys))
            var count = 0
            val dying = Node().apply { remove = { throw SpryRequestException(404) }; before = { if (count++ == dieAt) throw Death() } }
            assertFailsWith<Death> { settle(store.all().single(), dying, store) }
            val healthy = Node().apply { remove = { throw SpryRequestException(404) } }
            assertIs<SpryWithdrawalOutcome.Withheld>(settle(store.all().single(), healthy, store))
            val end = store.all().single()
            assertEquals(SpryWithdrawalState.WITHHELD, end.state)
            assertEquals(emptyList(), end.keys)
            // Revisions never repeat across the death.
            assertTrue(dying.revisions.all { it < healthy.revisions.first() })
        }
        // A tokenless record dying after learning its token replays with that token.
        val store = SpryWithdrawalStore(Memory())
        store.put(record(offer = null))
        val learned = offer(c = 'l')
        val dying = Node().apply { grant = { learned }; before = { if (it == "remove") throw Death() } }
        assertFailsWith<Death> { settle(store.all().single(), dying, store) }
        assertEquals(learned.token, store.all().single().offer?.token)
        val healthy = Node()
        assertEquals(SpryWithdrawalOutcome.Settled(setOf(learned.token)), settle(store.all().single(), healthy, store))
        assertEquals(listOf("remove"), healthy.calls)
    }

    // --- expiry ---

    @Test fun `expiry deletes`() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val late = t0 + SPRY_WITHDRAWAL_LIFETIME_MS + 1_000
            // The pairing is gone: the record and its secret go.
            val store = SpryWithdrawalStore(Memory()).also { it.put(record()) }
            val node = Node()
            assertEquals(SpryWithdrawalOutcome.Expired, worker(store, node, { late }, current = false, scope = scope).settle(record().id))
            assertEquals(emptyList(), store.all())
            assertEquals(emptyList(), node.calls)
            // A second short of thirty days it is still asked.
            val young = SpryWithdrawalStore(Memory()).also { it.put(record()) }
            assertIs<SpryWithdrawalOutcome.Settled>(worker(young, Node(), { late - 2_000 }, current = false, scope = scope).settle(record().id))
        } finally { scope.cancel() }
    }

    @Test fun `expiry does not renew old token`() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val late = t0 + SPRY_WITHDRAWAL_LIFETIME_MS + 1_000
            val held = offer()
            val store = SpryWithdrawalStore(Memory()).also { it.put(record(offer = held)) }
            val node = Node()
            val withdrawals = worker(store, node, { late }, current = true, scope = scope)
            assertEquals(SpryWithdrawalOutcome.Expired, withdrawals.settle(record().id))
            val expired = store.all().single()
            assertEquals(SpryWithdrawalState.EXPIRED, expired.state)
            assertNull(expired.secret)
            assertEquals(emptyList(), expired.keys)
            // Its gates stay: no /v1/grants from refresh or prepare, nothing published, and the token still redeemed.
            val gate = SpryRoomGate(store.forRoom(participant, room), currentPairing = pairing)
            assertFalse(gate.mayRequestGrant())
            assertTrue(gate.blocks(held))
            assertEquals(held, gate.recorded())
            assertEquals(SpryWithdrawalWords.S6, SpryWithdrawalWords.shareNote(gate.state()))
            // prepare() and later passes never ask the node about it again.
            assertEquals(emptyMap(), withdrawals.settleNow(participant, room))
            assertEquals(SpryWithdrawalOutcome.Gone, withdrawals.settle(record().id))
            assertEquals(emptyList(), node.calls)
            // It survives the codec without a secret.
            assertEquals(expired, SpryWithdrawal.decode(SpryWithdrawal.encode(listOf(expired))).single())
        } finally { scope.cancel() }
    }

    // --- the worker ---

    @Test fun `prepare settles pending only`() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = SpryWithdrawalStore(Memory())
            val pending = record().copy(nextAt = t0 + 3_600_000, attempts = 7)
            val withheld = record(pairing = "w".repeat(43), state = SpryWithdrawalState.WITHHELD)
            store.put(pending); store.put(withheld)
            val node = Node()
            val outcomes = worker(store, node, scope = scope).settleNow(participant, room)
            // The pending removal runs at once despite its backoff; the withheld one is not waited for.
            assertEquals(setOf(pending.id), outcomes.keys)
            assertIs<SpryWithdrawalOutcome.Settled>(outcomes[pending.id])
            assertEquals(listOf("remove"), node.calls)
            assertEquals(listOf(withheld.id), store.all().map { it.id })
        } finally { scope.cancel() }
    }

    @Test fun `a failed pass backs off`() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = SpryWithdrawalStore(Memory()).also { it.put(record()) }
            val node = Node().apply { remove = { throw SpryRequestException() } }
            val withdrawals = worker(store, node, scope = scope)
            withdrawals.settle(record().id); withdrawals.settle(record().id)
            val kept = store.all().single()
            assertEquals(2, kept.attempts)
            assertEquals(t0 + 60_000, kept.nextAt)
            assertEquals(listOf(30_000L, 60_000L, 120_000L, 300_000L, 600_000L, 1_800_000L), (0..5).map { spryWithdrawalBackoff(it, SpryWithdrawalState.PENDING) })
            assertEquals(SPRY_WITHDRAWAL_WITHHELD_MS, spryWithdrawalBackoff(0, SpryWithdrawalState.WITHHELD))
        } finally { scope.cancel() }
    }

    @Test fun `caller cancelled settles`() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = SpryWithdrawalStore(Memory()).also { it.put(record()) }
            val asked = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val node = Node().apply { before = { asked.complete(Unit); answer.await() } }
            val withdrawals = worker(store, node, scope = scope)
            val caller = launch(Dispatchers.Default) { withdrawals.settle(record().id) }
            withTimeout(5_000) { asked.await() }
            caller.cancel()
            answer.complete(Unit)
            // The request belonged to the worker: it still reaches its end.
            withTimeout(5_000) { withdrawals.outcomes.first { it.outcomes[record().id] is SpryWithdrawalOutcome.Settled } }
            assertEquals(emptyList(), store.all())
        } finally { scope.cancel() }
    }

    // --- review fixes ---

    @Test fun `a stop whose choice save failed is not undone by its settle`() = runBlocking<Unit> {
        // The choice save fails: the stop still counts, as the record governs.
        val failing = object : SpryStopSteps by Steps() {
            override suspend fun saveChoiceOff() { throw IllegalStateException("storage") }
        }
        assertEquals(SpryStopResult.Recorded, spryStop(failing))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = SpryWithdrawalStore(Memory()).also { it.put(record()) }
            val choiceOff = mutableListOf<String>()
            val withdrawals = SpryWithdrawals(store, Node(), allowsNostr = { true }, isCurrent = { true }, clock = { t0 },
                onSettled = { if (!it.share) choiceOff += it.id }, scope = scope)
            val outcome = assertIs<SpryWithdrawalOutcome.Settled>(withdrawals.settle(record().id))
            // Settled says share:false, whatever the stored choice says, and the worker saves the choice off again.
            assertFalse(outcome.share)
            assertFalse(spryReshareAfterSettle(listOf(outcome)))
            assertEquals(listOf(record().id), choiceOff)
            // Death between the write and the choice save: the reopened room finds share:false and saves it off first.
            assertTrue(spryChoiceMustBeOff(listOf(record())))
            // Share turned on while pending: that record, and only that, re-shares once settled.
            val marked = SpryWithdrawalStore(Memory()).also { it.put(record().copy(share = true)) }
            val again = assertIs<SpryWithdrawalOutcome.Settled>(worker(marked, Node(), scope = scope).settle(record().id))
            assertTrue(again.share)
            assertTrue(spryReshareAfterSettle(listOf(outcome, again)))
            assertFalse(spryChoiceMustBeOff(listOf(record().copy(share = true))))
        } finally { scope.cancel() }
    }

    @Test fun `the share choice is the room's across pairings`() {
        val old = record(pairing = "o".repeat(43))
        // Share turned on with the new pairing: the old pairing's pending record is marked to share too.
        val on = spryShareOn(listOf(old), pairing)
        assertEquals(listOf(old.copy(share = true)), on.marked)
        // A later stop with the new pairing marks it share:false again, so its settle never re-shares.
        assertEquals(on.marked, spryStopMarks(on.marked))
        assertFalse(spryReshareAfterSettle(listOf(SpryWithdrawalOutcome.Settled(emptySet(), share = spryStopMarks(on.marked).single().copy(share = false).share))))
        // Expired records are not marked; unmarked ones need nothing.
        assertEquals(emptyList(), spryStopMarks(listOf(old, old.copy(share = true, state = SpryWithdrawalState.EXPIRED))))
        // Stopped first, then turned on: the old record shares with the room again.
        assertTrue(spryShareOn(listOf(old), pairing).marked.all { it.share })
    }

    @Test fun `a share change during a settle is kept`() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val start = record(endpoint = spry, keys = (1..40).map(::key))
            val store = SpryWithdrawalStore(Memory()).also { it.put(start) }
            // A seal-out writes after each request; share is turned on, and the reason changed, in between.
            val node = Node().apply {
                remove = { throw SpryRequestException(404) }
                before = { if (it == "devices") store.change(start.id) { r -> r.copy(share = true, reason = SpryWithdrawalReason.LEAVE) } }
            }
            assertIs<SpryWithdrawalOutcome.Withheld>(worker(store, node, scope = scope).settle(start.id))
            val kept = store.all().single()
            assertEquals(SpryWithdrawalState.WITHHELD, kept.state)
            assertTrue(kept.share)
            assertEquals(SpryWithdrawalReason.LEAVE, kept.reason)
        } finally { scope.cancel() }
    }

    @Test fun `another pairing's tokenless record never blocks this pairing's grant`() {
        val other = "o".repeat(43)
        // Re-paired on the same node: the old pairing's record never learned its token.
        val gate = SpryRoomGate(listOf(record(offer = null, pairing = other)), ownEndpoint = https, currentPairing = pairing)
        val mine = offer(c = 'n')
        assertTrue(gate.mayRequestGrant())
        assertFalse(gate.blocks(mine, ownToken = mine.token))
        // Any other offer on that endpoint, which may be the old pairing's grant, stays blocked.
        assertTrue(gate.blocks(offer(c = 'x'), ownToken = mine.token))
        assertTrue(gate.blocks(mine))
        // The current pairing's own tokenless record, an unreadable store or a damaged entry block it whatever the token.
        assertTrue(SpryRoomGate(listOf(record(offer = null)), ownEndpoint = https, currentPairing = pairing).blocks(mine, ownToken = mine.token))
        assertTrue(SpryRoomGate(emptyList(), unreadable = true, ownEndpoint = https, currentPairing = pairing).blocks(mine, ownToken = mine.token))
    }

    @Test fun `gates are per pairing`() {
        val held = offer()
        val other = "o".repeat(43)
        // Another pairing's record blocks its token and endpoint, never this pairing's /v1/grants.
        val gate = SpryRoomGate(listOf(record(offer = held, pairing = other)), ownEndpoint = https, currentPairing = pairing)
        assertTrue(gate.mayRequestGrant())
        assertTrue(gate.blocks(held))
        assertNull(gate.recorded())
        // The current pairing's record does stop it.
        assertFalse(SpryRoomGate(listOf(record(offer = held)), currentPairing = pairing).mayRequestGrant())
        // An expired built-in record, outranked by a hand pairing now, does not gate the hand pairing's grants either.
        val builtIn = record(offer = held, pairing = other, state = SpryWithdrawalState.EXPIRED)
        assertTrue(SpryRoomGate(listOf(builtIn), currentPairing = pairing).mayRequestGrant())
        // Unreadable still stops it.
        assertFalse(SpryRoomGate(emptyList(), unreadable = true, ownEndpoint = https, currentPairing = pairing).mayRequestGrant())
    }

    @Test fun `a damaged record fails closed`() {
        val storage = Memory()
        val store = SpryWithdrawalStore(storage)
        store.put(record())
        // Corrupt one entry in place: one naming this room, one naming nothing readable.
        fun damage(entry: String) {
            val text = storage.bytes!!.toString(Charsets.UTF_8)
            storage.bytes = text.replaceFirst("\"records\":[", "\"records\":[$entry,").toByteArray()
        }
        damage("""{"v":1,"participant":"$participant","room":"$room"}""")
        assertEquals(listOf(record()), store.all())
        assertTrue(store.room(participant, room).second)
        assertFalse(store.room(participant, key(9)).second)
        // Writes keep it, never overwrite it.
        store.put(record(room = key(1)))
        store.remove(record().id)
        assertTrue(store.room(participant, room).second)
        assertTrue(storage.bytes!!.toString(Charsets.UTF_8).contains("\"room\":\"$room\"}"))
        // A gate over it acts as an unreadable store on the own endpoint.
        val gate = SpryRoomGate(emptyList(), unreadable = store.room(participant, room).second, ownEndpoint = https, currentPairing = pairing)
        assertFalse(gate.mayRequestGrant())
        assertTrue(gate.blocks(offer()))
        // With no room to read, it may be any room's.
        damage("""{"v":1,"broken":true}""")
        assertTrue(store.room(participant, key(9)).second)
        // Share turned on in its room clears the readable one only; the unreadable one still gates every room.
        assertTrue(store.clearDamaged(participant, room))
        assertFalse(storage.bytes!!.toString(Charsets.UTF_8).contains("\"room\":\"$room\"}"))
        assertTrue(store.room(participant, room).second)
        assertFalse(store.clearDamaged(participant, room))
        // A confirmed unpair or Forget, or a pairing change, clears every one; the records stay.
        assertTrue(store.clearAllDamaged())
        assertFalse(store.room(participant, room).second)
        assertFalse(store.room(participant, key(9)).second)
        assertEquals(listOf(record(room = key(1))), store.all())
    }

    @Test fun `damaged entries sit under the expired cap`() {
        val storage = Memory()
        val store = SpryWithdrawalStore(storage)
        store.put(record(room = key(5000), state = SpryWithdrawalState.EXPIRED, createdAt = t0))
        val text = storage.bytes!!.toString(Charsets.UTF_8)
        val broken = (0 until SPRY_WITHDRAWAL_EXPIRED_CAP).joinToString(",") { """{"v":1,"n":$it}""" }
        storage.bytes = text.replaceFirst("\"records\":[", "\"records\":[$broken,").toByteArray()
        // They do not count against the live cap: 64 live records still fit.
        repeat(SPRY_WITHDRAWAL_LIVE_CAP) { store.put(record(room = key(it))) }
        assertFailsWith<SpryWithdrawalFull> { store.put(record(room = key(900))) }
        // Together with expired records they stay within the expired cap, damaged ones kept first.
        assertEquals(SPRY_WITHDRAWAL_LIVE_CAP, store.all().size)
        assertTrue(store.all().all { it.live })
        assertTrue(store.room(participant, key(9)).second)
    }

    @Test fun `stop words follow what the node did`() {
        val withheld = record(endpoint = spry, state = SpryWithdrawalState.WITHHELD)
        // S3 names removed devices: only when keys were sent.
        assertEquals(SpryWithdrawalWords.S3, SpryWithdrawalWords.afterStop(SpryWithdrawalOutcome.Withheld(withheld, true, 2), SpryPairingKind.HAND))
        assertEquals(SpryWithdrawalWords.s4(SpryPairingKind.HAND),
            SpryWithdrawalWords.afterStop(SpryWithdrawalOutcome.Withheld(withheld, true, 0), SpryPairingKind.HAND))
    }

    // --- leave, forget and clearing ---

    @Test fun `leave queues`() {
        val own = offer(c = 'o')
        val queued = spryLeaveRecord(participant, room, https, pairing, secret, sharedHere = true, own = own, saved = null, savedPairing = null,
            keys = emptyList(), revision = 5, now = t0)!!
        assertEquals(SpryWithdrawalReason.LEAVE, queued.reason)
        assertEquals(own, queued.offer)
        assertFalse(queued.share)
        assertNull(spryLeaveRecord(participant, room, https, pairing, secret, sharedHere = false, own = own, saved = null, savedPairing = null,
            keys = emptyList(), revision = 0, now = t0))
    }

    @Test fun `forget room queues`() {
        val saved = offer(c = 's')
        val store = SpryWithdrawalStore(Memory())
        // A closed room: its saved offer, when it is this pairing's own, and no keys.
        val queued = spryLeaveRecord(participant, room, https, pairing, secret, sharedHere = true, own = null, saved = saved, savedPairing = pairing,
            keys = emptyList(), revision = 0, now = t0)!!
        store.put(queued)
        assertEquals(listOf(queued), store.forRoom(participant, room))
        assertEquals(saved.token, store.all().single().offer?.token)
        val foreign = spryLeaveRecord(participant, room, https, pairing, secret, sharedHere = true, own = null, saved = saved, savedPairing = "q".repeat(43),
            keys = emptyList(), revision = 0, now = t0)!!
        assertNull(foreign.offer)
    }

    @Test fun `confirmed unpair clears`() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val other = "q".repeat(43)
            val store = SpryWithdrawalStore(Memory())
            store.put(record(room = key(1)))
            store.put(record(room = key(2), state = SpryWithdrawalState.WITHHELD))
            store.put(record(room = key(3), state = SpryWithdrawalState.EXPIRED))
            store.put(record(room = key(4), pairing = other))
            assertEquals(3, worker(store, Node(), scope = scope).forgetPairing(pairing))
            assertEquals(listOf(other), store.all().map { it.pairing })
        } finally { scope.cancel() }
    }

    @Test fun `sync clear deletes`() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = SpryWithdrawalStore(Memory())
            store.put(record(room = key(1)))
            store.put(record(room = key(2), state = SpryWithdrawalState.EXPIRED))
            val withdrawals = worker(store, Node(), scope = scope)
            // The pairing changed: only expired records go, since pending ones keep their own secret.
            assertEquals(1, withdrawals.forgetPairing(pairing, expiredOnly = true))
            assertEquals(listOf(key(1)), store.all().map { it.room })
            // Another device cleared it (adopt(null)): everything for it goes.
            assertEquals(1, withdrawals.forgetPairing(pairing))
            assertEquals(emptyList(), store.all())
        } finally { scope.cancel() }
    }

    @Test fun `reopen made room re-shares`() {
        val held = offer()
        val withheld = record(offer = held, state = SpryWithdrawalState.WITHHELD, reason = SpryWithdrawalReason.LEAVE)
        val plan = spryShareOn(listOf(withheld), pairing)
        assertEquals(listOf(withheld), plan.deleted)
        assertEquals(held, plan.reshare)
        // Pending: kept and marked, nothing shared until it settles.
        val pending = spryShareOn(listOf(record(reason = SpryWithdrawalReason.LEAVE)), pairing)
        assertEquals(listOf(true), pending.marked.map { it.share })
        assertNull(pending.reshare)
        // Another pairing's token is never shared again.
        assertNull(spryShareOn(listOf(withheld), "q".repeat(43)).reshare)
        // Expired records go the same way.
        assertEquals(held, spryShareOn(listOf(record(offer = held, state = SpryWithdrawalState.EXPIRED)), pairing).reshare)
    }

    // --- the record ---

    @Test fun `the record round-trips and refuses what it cannot be`() {
        val full = record(endpoint = spry, offer = offer(endpoint = spry), keys = listOf(key(1), key(2)))
        assertEquals(listOf(full), SpryWithdrawal.decode(SpryWithdrawal.encode(listOf(full))))
        assertEquals("SpryWithdrawal(redacted)", full.toString())
        for (bad in listOf(full.copy(secret = null), full.copy(keys = listOf("XY")), full.copy(participant = "nope"), full.copy(offer = offer()),
            full.copy(state = SpryWithdrawalState.EXPIRED), full.copy(state = SpryWithdrawalState.WITHHELD))) {
            assertNull(SpryWithdrawal.parse(bad.toJson()))
        }
        // A recorded offer past its own expiry still reads.
        val lapsed = full.copy(offer = SpryOffer(spry, token('a'), 1_000))
        assertEquals(1_000, SpryWithdrawal.parse(lapsed.toJson())?.offer?.expiresAt)
        assertFailsWith<Exception> { SpryWithdrawal.decode("not json".toByteArray()) }
    }

    @Test fun `the wording is the agreed text`() {
        assertTrue(SpryWithdrawalWords.s2(SpryPairingKind.HAND).endsWith("for up to 30 days, then stops. " + SpryWithdrawalWords.R1))
        assertEquals(SpryWithdrawalWords.s2(SpryPairingKind.BUILT_IN), SpryWithdrawalWords.s4(SpryPairingKind.BUILT_IN))
        assertTrue(SpryWithdrawalWords.s8(SpryPairingKind.BUILT_IN).endsWith("can keep using it. " + SpryWithdrawalWords.R2))
        assertEquals(SpryWithdrawalWords.S1, SpryWithdrawalWords.afterStop(SpryWithdrawalOutcome.Settled(emptySet()), SpryPairingKind.HAND))
        assertEquals(SpryWithdrawalWords.S5, SpryWithdrawalWords.shareNote(SpryWithdrawalState.PENDING))
        assertNull(SpryWithdrawalWords.shareNote(null))
    }
}
