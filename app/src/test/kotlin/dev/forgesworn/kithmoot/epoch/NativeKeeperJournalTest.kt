package dev.forgesworn.kithmoot.epoch

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.RoomRoute
import dev.forgesworn.kithmoot.session.*
import dev.forgesworn.kithmoot.storage.RoomStorage
import dev.forgesworn.kithmoot.storage.RoomRepository
import dev.forgesworn.kithmoot.storage.SavedRoom
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Test
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class NativeKeeperJournalTest {
    private class Store : RoomStorage {
        var bytes: ByteArray? = null
        var fail = false
        var ambiguous = false
        var beforeWrite: (() -> Unit)? = null
        override fun read() = bytes?.clone()
        override fun write(value: ByteArray) {
            beforeWrite?.invoke()
            if (fail) error("disk full")
            bytes = value.clone()
            if (ambiguous) error("atomic commit outcome unknown")
        }
        override fun reset() = error("Authority state cannot be reset for fresh credit")
    }
    private class Rig(val route: RoomRoute = RoomRoute.MIXED, val ends: Long? = null, destruct: Boolean = false) {
        var at = 1000L
        val creation = NativeKeeperCreation.fresh(at, ends = ends, destruct = destruct)
        val secret = creation.roomSecret()
        val invitation = creation.invitation()
        val room = deriveRoom(secret)
        val owner = Fixtures.primary(room, 5, 6)
        val member = Fixtures.primary(room, 1, 2)
        val store = Store()
        val binding = binding()
        fun binding(route: RoomRoute = this.route, device: String = owner.devicePubkey,
            relays: List<String> = if (route.internet) listOf("wss://fixture.invalid/") else emptyList()) =
            NativeKeeperBinding(room.roomId, creation.authority, owner.participant, device, route, relays)
        fun create() = NativeKeeperJournal.create(store, binding, creation, owner.credential) { at }
        fun open(binding: NativeKeeperBinding = this.binding) = NativeKeeperJournal.open(store, binding) { at }
        fun request(seed: Int = 31, pqEk: ByteArray? = null) =
            encodeLivePersistentRequest(LivePersistentContext(invitation, room.roomId), Fixtures.key(seed), at, pqEk = pqEk)
        fun credentials() = listOf(owner.credential, member.credential)
        fun epochRequest(identity: RoomIdentity = member) = encodeEpochRequest(room.roomId, binding.authority,
            room.roomKey, identity.deviceSecretKey, identity.credential, at)
    }
    private fun NativeKeeperJournal.select() = bind { true }

    /** Observe the private minting boundary without adding an application API
     * that could reconstruct authority from supplied signing/base material. */
    private fun observedCreation(now: Long, relays: List<String>?, ends: Long?, destruct: Boolean,
        createHost: () -> RoomInvitationHost, createSecret: () -> ByteArray): NativeKeeperCreation {
        val method = NativeKeeperCreation.Companion.javaClass.declaredMethods.single {
            it.name == "freshChecked" && it.parameterCount == 6
        }
        assertTrue(java.lang.reflect.Modifier.isPrivate(method.modifiers))
        method.isAccessible = true
        return try { method.invoke(NativeKeeperCreation.Companion, now, relays, ends, destruct,
            createHost, createSecret) as NativeKeeperCreation }
        catch (error: InvocationTargetException) { throw error.targetException }
    }

    @Test fun invalidCreationPoliciesRefuseBeforeEitherMintingSourceRuns() {
        data class Policy(val at: Long = 1000, val ends: Long? = null, val relays: List<String>? = null)
        val policies = listOf(Policy(at = -1), Policy(at = Long.MAX_VALUE),
            Policy(ends = 999), Policy(ends = 1000), Policy(ends = Long.MAX_VALUE),
            Policy(relays = emptyList()), Policy(relays = listOf("ws://remote.invalid/")),
            Policy(relays = (0..8).map { "wss://r$it.invalid/" }),
            Policy(relays = listOf("wss://fixture.invalid/" + "a".repeat(256))))
        for (policy in policies) {
            var hosts = 0; var secrets = 0
            assertFailsWith<IllegalArgumentException> {
                observedCreation(policy.at, policy.relays, policy.ends, true,
                    { hosts++; error("Host minting must not run") },
                    { secrets++; error("Secret entropy must not run") })
            }
            assertEquals(0, hosts); assertEquals(0, secrets)
        }
    }

    @Test fun validCreationUsesTheSamePolicyGateAndCanonicalSignedLayout() {
        var hosts = 0; var secrets = 0
        val host = createRoomInvitation(persistent = true)
        val secret = Fixtures.key(41)
        observedCreation(1000, listOf("WSS://FIXTURE.invalid", "wss://fixture.invalid/"), 1100, true,
            { hosts++; host }, { secrets++; secret }).use { creation ->
            assertEquals(1, hosts); assertEquals(1, secrets)
            val invitation = creation.invitation()
            try {
                val welcome = creation.welcome()
                val admission = assertNotNull(decodePersistentInvitation(welcome, invitation))
                try {
                    assertContentEquals(secret, admission.secret)
                    assertEquals(1100L, admission.endsAt); assertTrue(admission.destruct)
                    assertEquals(listOf("wss://fixture.invalid/"), admission.relays)
                    assertEquals(persistentInvitationEventBytes(1000, 1100, admission.relays, true), keeperTestBytes(welcome))
                } finally { admission.secret.fill(0) }
            } finally { invitation.bearer.fill(0) }
        }
        assertTrue(secret.all { it == 0.toByte() })
        assertTrue(host.inviterSecretKey.all { it == 0.toByte() })
        assertTrue(host.invitation.bearer.all { it == 0.toByte() })
    }

    @Test fun failedBaseMintingAndInvalidCandidateBuffersWipeTheAlreadyMintedHost() {
        for (fail in listOf(false, true)) {
            val host = createRoomInvitation(persistent = true)
            val invalid = ByteArray(31) { 7 }
            assertFails {
                observedCreation(1000, null, null, false, { host }, {
                    if (fail) error("Base entropy failed") else invalid
                })
            }
            assertTrue(host.inviterSecretKey.all { it == 0.toByte() })
            assertTrue(host.invitation.bearer.all { it == 0.toByte() })
            if (!fail) assertTrue(invalid.all { it == 0.toByte() })
        }
    }

    private fun keeperTestBytes(event: NostrEvent) = event.toCompactJson().toByteArray(Charsets.UTF_8).size

    private fun replacementIndex(r: Rig, source: NativeKeeperJournal): RoomRepository {
        val rooms = RoomRepository(Store())
        rooms.save(SavedRoom.create(r.secret, r.owner, encodeInvitationUrl("https://fixture.invalid/join", r.invitation, r.binding.relays),
            r.binding.relays, "Replacement fixture", r.at, ends = r.ends, host = null, authority = r.binding.authority, route = r.route)
            .withNativeAuthority(source))
        val q = RoomRekeyBinding(r.binding.room, r.binding.authority, r.binding.device, r.binding.meshScope, r.binding.relays, r.route)
        RoomRekeyLedger(Store(), q, { r.at * 1000 }, true).use { source.recordCourierCreated(it) }
        source.select()
        return rooms
    }

    private fun observedReplacement(source: NativeKeeperJournal, proposal: NativeKeeperJournal.ReplacementProposal,
        current: SavedRoom, onMint: () -> Unit) {
        val method = NativeKeeperJournal::class.java.declaredMethods.single {
            it.name == "prepareReplacementChecked" && it.parameterCount == 5
        }
        assertTrue(java.lang.reflect.Modifier.isPrivate(method.modifiers))
        method.isAccessible = true
        val bearer: () -> ByteArray = { onMint(); error("Refusal must precede bearer entropy") }
        val welcome: (RoomInvitation, RoomAdmission, Long) -> NostrEvent = { _, _, _ -> onMint(); error("Refusal must precede welcome signing") }
        val notice: (Long) -> NostrEvent = { onMint(); error("Refusal must precede notice signing") }
        try { method.invoke(source, proposal, current, bearer, welcome, notice) }
        catch (error: InvocationTargetException) { throw error.targetException }
    }

    private class ReplacementFactoryCounts {
        var bearer = 0; var welcome = 0; var retirement = 0
    }

    /** Counts the three private factory entries, not auxiliary cryptographic entropy. */
    private fun measuredReplacement(r: Rig, source: NativeKeeperJournal,
        proposal: NativeKeeperJournal.ReplacementProposal, saved: SavedRoom, counts: ReplacementFactoryCounts) {
        val method = NativeKeeperJournal::class.java.declaredMethods.single {
            it.name == "prepareReplacementChecked" && it.parameterCount == 5
        }
        assertTrue(java.lang.reflect.Modifier.isPrivate(method.modifiers))
        method.isAccessible = true
        val record = Json.parseToJsonElement(r.store.bytes!!.decodeToString()).jsonObject
        val signer = record.getValue("signer").jsonPrimitive.content.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val bearer: () -> ByteArray = { counts.bearer++; dev.forgesworn.kithmoot.crypto.Entropy.bytes(32) }
        val welcome: (RoomInvitation, RoomAdmission, Long) -> NostrEvent = { invitation, policy, at ->
            counts.welcome++
            encodePersistentInvitation(RoomInvitationHost(invitation, signer), r.secret, at,
                ends = policy.endsAt, relays = policy.relays, destruct = policy.destruct)
        }
        val notice: (Long) -> NostrEvent = { at ->
            counts.retirement++
            Events.sign(signer, KIND_INVITATION_RETIREMENT, at,
                listOf(listOf("d", deriveInvitationId(r.invitation))), "{\"v\":1}")
        }
        try { method.invoke(source, proposal, saved, bearer, welcome, notice) }
        catch (error: InvocationTargetException) { throw error.targetException }
        finally { signer.fill(0) }
    }

    @Test fun replacement_fresh_signature_capacity_and_inclusive_window_use_valid_cold_records() = runTest {
        for (route in RoomRoute.entries) for (phase in listOf(KeeperPhase.ACTIVE, KeeperPhase.RETIRED)) {
            val scenarios = (13..16).map { it to 0L } +
                listOf(16 to 59L, 16 to 60L, 16 to 61L, 16 to 3719L, 16 to 3720L, 16 to 3721L)
            for ((fresh, age) in scenarios) {
                val r = Rig(route)
                val indexStore = Store(); val rooms = RoomRepository(indexStore)
                val vaultStore = Store(); val vault = EpochVault(vaultStore)
                val relay = FakeRelay()
                val live = session(r.room, r.owner, relay, authority = r.binding.authority)
                val snapshots = mutableListOf<ByteArray>()
                var measured: JsonObject? = null
                try {
                    vault.initialise(r.room.roomId, r.binding.authority, r.secret, r.at)
                    live.join(); runCurrent()
                    r.create().use { source ->
                        val q = RoomRekeyBinding(r.binding.room, r.binding.authority, r.binding.device,
                            r.binding.meshScope, r.binding.relays, route)
                        RoomRekeyLedger(Store(), q, { r.at * 1000 }, true).use { source.recordCourierCreated(it) }
                        rooms.save(SavedRoom.create(r.secret, r.owner,
                            encodeInvitationUrl("https://fixture.invalid/join", r.invitation, r.binding.relays),
                            r.binding.relays, "Capacity fixture", r.at, host = null, authority = r.binding.authority, route = route)
                            .withNativeAuthority(source))
                        source.select()
                        if (phase == KeeperPhase.RETIRED) {
                            val original = source.prepareRetirement()
                            val offer = assertNotNull(source.reservePending(original.id,
                                if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET))
                            relay.publish(original); source.offered(offer)
                            assertTrue(source.completePending(vault, live))
                        }
                        repeat(fresh) { i ->
                            val key = Fixtures.key(40 + i)
                            try {
                                val device = dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(key)
                                val credential = r.owner.enrol(device, r.room.roomId, r.at + 3600, r.at)
                                val request = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                                    key, credential, r.at)
                                assertTrue(Events.verify(request))
                                // A full lane can refuse handoff after durably signing/caching.
                                source.answerEpoch(request, if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET)
                            } finally { key.fill(0) }
                        }
                    }
                    val encoded = r.store.bytes!!.clone().also(snapshots::add)
                    val starting = Json.parseToJsonElement(encoded.decodeToString()).jsonObject
                    assertEquals(fresh, starting.getValue("spends").jsonArray.count { it.jsonObject.getValue("fresh").jsonPrimitive.boolean })
                    assertEquals(fresh, starting.getValue("answers").jsonArray.size)
                    assertTrue(starting.getValue("answers").jsonArray.all {
                        Events.verify(NostrEvent.fromJson(it.jsonObject.getValue("answer")))
                    })
                    r.at += age
                    r.open().use { source ->
                        assertTrue(encoded.contentEquals(r.store.bytes), "Cold open must retain exact source bytes")
                        source.select()
                        assertEquals(phase, source.verifyReceiver(vault, live))
                        val saved = assertNotNull(rooms.get(r.room.roomId)); saved.verifyNativeAuthority(source)
                        val before = r.store.bytes!!.clone().also(snapshots::add)
                        val indexBefore = indexStore.bytes!!.clone().also(snapshots::add)
                        val offersBefore = relay.published.size
                        val spends = starting.getValue("spends").jsonArray
                        val retained = spends.filter {
                            val row = it.jsonObject
                            r.at - row.getValue("at").jsonPrimitive.long <=
                                if (row["lane"] == JsonPrimitive("NEARBY")) 62 * 60L else 60L
                        }
                        val freshAtGate = retained.count { it.jsonObject.getValue("fresh").jsonPrimitive.boolean &&
                            r.at - it.jsonObject.getValue("at").jsonPrimitive.long <= 60 }
                        val cost = if (phase == KeeperPhase.ACTIVE) 2 else 1
                        assertTrue(retained.size + cost < 256, "This measures signing capacity independently of spending capacity")
                        val eligible = freshAtGate + cost <= 16
                        var sourceWrites = 0; var indexWrites = 0
                        r.store.beforeWrite = { sourceWrites++ }; indexStore.beforeWrite = { indexWrites++ }
                        val counts = ReplacementFactoryCounts()
                        val newOriginals = mutableListOf<NostrEvent>()
                        if (eligible) {
                            val proposal = source.preflightReplacement(rooms)
                            assertEquals(0, sourceWrites); assertEquals(0, indexWrites)
                            assertTrue(before.contentEquals(r.store.bytes), "Preflight must retain exact source bytes")
                            assertTrue(indexBefore.contentEquals(indexStore.bytes), "Preflight must retain exact index bytes")
                            measuredReplacement(r, source, proposal, saved, counts)
                            assertEquals(1, counts.bearer); assertEquals(1, counts.welcome)
                            assertEquals(if (phase == KeeperPhase.ACTIVE) 1 else 0, counts.retirement)
                            assertEquals(1, sourceWrites)
                            val after = Json.parseToJsonElement(r.store.bytes!!.decodeToString()).jsonObject
                            val pending = after.getValue("replacement").jsonObject
                            val notice = NostrEvent.fromJson(pending.getValue("retirement"))
                            val welcome = NostrEvent.fromJson(pending.getValue("proposed").jsonObject.getValue("welcome"))
                            assertTrue(Events.verify(notice)); assertTrue(Events.verify(welcome))
                            newOriginals += listOf(notice, welcome)
                            val policy = assertNotNull(decodePersistentInvitation(source.welcome(), r.invitation))
                            try {
                                assertEquals(persistentInvitationEventBytes(r.at, policy.endsAt,
                                    policy.relays, policy.destruct), keeperTestBytes(welcome))
                            } finally { policy.secret.fill(0) }
                            assertEquals(retained.size + cost, after.getValue("spends").jsonArray.size)
                            assertEquals(retained, after.getValue("spends").jsonArray.dropLast(cost))
                            // Replacement upgrades schema 5 to 6. The only cache layout
                            // addition is generation zero for these epoch requests.
                            val expectedAnswers = starting.getValue("answers").jsonArray.map {
                                JsonObject(it.jsonObject + ("generation" to JsonPrimitive(0)))
                            }
                            assertTrue(expectedAnswers == after.getValue("answers").jsonArray,
                                "Exact request/answer/counter cache must survive the schema upgrade")
                            assertEquals(starting.getValue("retirements"), after.getValue("retirements"))
                            if (phase == KeeperPhase.RETIRED)
                                assertEquals(starting.getValue("retirements").jsonArray.single().jsonObject.getValue("event"), notice.toJson())
                        } else {
                            val error = assertFailsWith<IllegalArgumentException> { source.preflightReplacement(rooms) }
                            assertEquals("Replacement exceeds source signing/spending budget", error.message)
                            assertEquals(0, counts.bearer); assertEquals(0, counts.welcome); assertEquals(0, counts.retirement)
                            assertEquals(0, sourceWrites)
                            assertTrue(before.contentEquals(r.store.bytes), "Capacity refusal must retain exact source bytes")
                        }
                        assertEquals(0, indexWrites)
                        assertTrue(indexBefore.contentEquals(indexStore.bytes), "Measurement must retain exact index bytes")
                        assertEquals(offersBefore, relay.published.size)
                        assertEquals(0, source.snapshot().epoch); assertEquals(0, live.epochKeys().epoch)
                        measured = buildJsonObject {
                            put("route", route.stored); put("phase", phase.name); put("freshEncoded", fresh)
                            put("ageSeconds", age); put("freshAtGate", freshAtGate); put("replacementCost", cost)
                            put("encodedSpends", spends.size); put("unexpiredSpends", retained.size)
                            put("eligible", eligible); put("bearerFactoryEntries", counts.bearer)
                            put("welcomeFactoryEntries", counts.welcome); put("retirementFactoryEntries", counts.retirement)
                            put("sourceWrites", sourceWrites); put("indexWrites", indexWrites); put("newOffers", 0)
                            put("sourceBytesBefore", before.size); put("sourceBytesAfter", r.store.bytes!!.size)
                            put("cachedAnswers", starting.getValue("answers").jsonArray.size)
                            put("archiveCount", starting.getValue("retirements").jsonArray.size)
                            put("nearbyDebt", retained.filter { it.jsonObject["lane"] == JsonPrimitive("NEARBY") }
                                .sumOf { it.jsonObject.getValue("bytes").jsonPrimitive.int })
                            put("internetDebt", retained.filter { it.jsonObject["lane"] == JsonPrimitive("INTERNET") }
                                .sumOf { it.jsonObject.getValue("bytes").jsonPrimitive.int })
                            put("retainedOriginals", buildJsonArray {
                                starting.getValue("answers").jsonArray.forEach { cached ->
                                    val original = NostrEvent.fromJson(cached.jsonObject.getValue("answer"))
                                    add(buildJsonObject { put("id", original.id); put("createdAt", original.createdAt)
                                        put("bytes", keeperTestBytes(original)); put("attempts", cached.jsonObject.getValue("offers"))
                                        put("handed", cached.jsonObject.getValue("handed")) })
                                }
                            })
                            put("replacementOriginals", buildJsonArray { newOriginals.forEach { original ->
                                add(buildJsonObject { put("id", original.id); put("createdAt", original.createdAt)
                                    put("bytes", keeperTestBytes(original)); put("kind", original.kind) })
                            } })
                            put("coldReaderVerified", true); put("indexUnchanged", true); put("epoch", 0)
                            put("participantReceipt", false); put("processDeath", false); put("totalAuxiliaryEntropyMeasured", false)
                        }
                    }
                    val committed = r.store.bytes!!.clone().also(snapshots::add)
                    r.open().use { reopened ->
                        assertEquals(phase, reopened.snapshot().phase)
                        assertEquals(0, reopened.snapshot().epoch)
                        assertTrue(committed.contentEquals(r.store.bytes), "Final strict reader must not change the journal")
                        assertEquals(measured!!.getValue("eligible").jsonPrimitive.boolean, reopened.snapshot().replacement != null)
                    }
                    measured = JsonObject(measured!! + ("finalReaderVerified" to JsonPrimitive(true)))
                } finally {
                    live.leave(); r.creation.close(); r.secret.fill(0); r.invitation.bearer.fill(0); r.room.roomKey.fill(0)
                    snapshots.forEach { it.fill(0) }
                    for (store in listOf(r.store, indexStore, vaultStore)) { store.beforeWrite = null; store.bytes?.fill(0) }
                }
                assertTrue(snapshots.all { bytes -> bytes.all { it == 0.toByte() } })
                assertTrue(listOf(r.store, indexStore, vaultStore).all { store -> store.bytes?.all { it == 0.toByte() } != false })
                assertFalse(NativeKeeperJournal.hasActiveOwners())
                println("NATIVE_REPLACEMENT_CAPACITY " + JsonObject(assertNotNull(measured) + ("cleanupVerified" to JsonPrimitive(true))))
            }
        }
    }

    @Test fun envelope_nearby_ascii() = envelopePolicyCases(RoomRoute.NEARBY, false)
    @Test fun envelope_nearby_unicode() = envelopePolicyCases(RoomRoute.NEARBY, true)
    @Test fun envelope_internet_ascii() = envelopePolicyCases(RoomRoute.INTERNET, false)
    @Test fun envelope_internet_unicode() = envelopePolicyCases(RoomRoute.INTERNET, true)
    @Test fun envelope_mixed_ascii() = envelopePolicyCases(RoomRoute.MIXED, false)
    @Test fun envelope_mixed_unicode() = envelopePolicyCases(RoomRoute.MIXED, true)

    private fun envelopeRelays(unicode: Boolean) = (0 until 8).map { index ->
        // Minimum canonical wss prefix; every remaining UTF-16 unit is a
        // three-byte BMP character for the larger UTF-8 policy measurement.
        "wss://a/" + (if (unicode) (0x0800 + index).toChar() else ('a'.code + index).toChar()).toString().repeat(248)
    }

    private fun envelopePolicyCases(route: RoomRoute, unicode: Boolean) {
        val ends = (1L shl 53) - 1
        for (at in listOf(1000L, 9_007_199_254_740_000L)) {
            val relays = envelopeRelays(unicode)
            assertEquals(relays, canonicalRoomRelays(relays))
            assertTrue(relays.all { it.length == 256 })
            assertTrue(relays.all { it.toByteArray(Charsets.UTF_8).size == if (unicode) 752 else 256 })
            val buffers = mutableListOf<ByteArray>()
            val store = Store()
            var report: JsonObject? = null
            var hosts = 0; var secrets = 0
            val creation = observedCreation(at, relays, ends, true,
                { hosts++; createRoomInvitation(persistent = true).also {
                    buffers += it.inviterSecretKey; buffers += it.invitation.bearer
                } },
                { secrets++; dev.forgesworn.kithmoot.crypto.Entropy.bytes(32).also(buffers::add) })
            try {
                assertEquals(1, hosts); assertEquals(1, secrets)
                val base = creation.roomSecret().also(buffers::add)
                val invitation = creation.invitation().also { buffers += it.bearer }
                val room = deriveRoom(base).also { buffers += it.roomKey }
                val participant = Fixtures.key(5).also(buffers::add)
                val device = Fixtures.key(6).also(buffers::add)
                val owner = PrimaryIdentity.create(room.roomId, ends, at, participant, device)
                val binding = NativeKeeperBinding(room.roomId, creation.authority, owner.participant,
                    owner.devicePubkey, route, if (route.internet) relays else emptyList())
                val original = creation.welcome()
                assertTrue(Events.verify(original))
                val policy = assertNotNull(decodePersistentInvitation(original, invitation))
                try {
                    assertContentEquals(base, policy.secret); assertEquals(relays, policy.relays)
                    assertEquals(ends, policy.endsAt); assertTrue(policy.destruct)
                } finally { policy.secret.fill(0) }
                val actualBytes = original.toCompactJson().toByteArray(Charsets.UTF_8).size
                val plannedBytes = persistentInvitationEventBytes(at, ends, relays, true)
                assertEquals(plannedBytes, actualBytes)
                // Conservative: all 256 units in each URL could be three-byte
                // BMP values. Real URIs need their smaller ASCII scheme/host.
                val fixedBody = buildJsonObject {
                    put("v", 3); put("room", "0".repeat(64)); put("secret", "A".repeat(43))
                    put("ends", ends); put("destruct", true); put("relays", JsonArray(relays.map(::JsonPrimitive)))
                }.toString().toByteArray(Charsets.UTF_8).size - relays.sumOf { it.toByteArray(Charsets.UTF_8).size }
                val plaintextUpperBound = fixedBody + 8 * 256 * 3
                val envelope = NostrEvent(KIND_GROUP_INVITATION, at,
                    withRoomExpiration(listOf(listOf("d", "0".repeat(64))), ends),
                    "A".repeat(dev.forgesworn.kithmoot.crypto.Nip44.encodedLength(plaintextUpperBound)),
                    "0".repeat(64), "0".repeat(64), "0".repeat(128))
                val eventUpperBound = envelope.toCompactJson().toByteArray(Charsets.UTF_8).size
                assertTrue(actualBytes <= eventUpperBound && eventUpperBound < NativeKeeperJournal.MAX_EVENT_BYTES)
                NativeKeeperJournal.create(store, binding, creation, owner.credential) { at }.use { source ->
                    assertEquals(original, source.welcome()); assertEquals(0, source.snapshot().epoch)
                }
                val committed = store.bytes!!.also(buffers::add)
                val cold = committed.clone().also(buffers::add)
                NativeKeeperJournal.open(store, binding) { at }.use { source ->
                    assertEquals(original, source.welcome()); assertEquals(KeeperPhase.ACTIVE, source.snapshot().phase)
                    assertEquals(0, source.snapshot().epoch); assertContentEquals(cold, store.bytes)
                    val epoch = source.epoch()
                    try { assertContentEquals(base, epoch.secret) } finally { epoch.secret.fill(0) }
                }
                report = buildJsonObject {
                    put("route", route.stored); put("unicode", unicode); put("at", at); put("ends", ends)
                    put("relayCount", relays.size); put("relayUnits", 256); put("relayUtf8Bytes", if (unicode) 752 else 256)
                    put("plannedEventBytes", plannedBytes); put("actualEventBytes", actualBytes)
                    put("plaintextUpperBound", plaintextUpperBound); put("eventUpperBound", eventUpperBound)
                    put("sourceBytes", committed.size); put("authorityFactoryEntries", hosts); put("baseFactoryEntries", secrets)
                    put("coldReaderVerified", true); put("coldBytesUnchanged", true); put("epoch", 0)
                    put("direct16KiBCaseMeasured", false); put("replacementMeasured", false)
                    put("allEventKindsQualified", false); put("participantReceipt", false); put("processDeath", false)
                    put("totalAuxiliaryEntropyMeasured", false)
                }
            } finally {
                creation.close(); store.beforeWrite = null; store.bytes?.fill(0); buffers.forEach { it.fill(0) }
            }
            assertTrue(buffers.all { bytes -> bytes.all { it == 0.toByte() } })
            assertFalse(NativeKeeperJournal.hasActiveOwners())
            println("NATIVE_ENVELOPE_SIZE " + JsonObject(assertNotNull(report) + ("cleanupVerified" to JsonPrimitive(true))))
        }
    }

    @Test fun envelope_policy_overlimits_refuse_before_creation_factories() {
        val valid = envelopeRelays(true)
        val cases = listOf("nine-relays" to (valid + "wss://b/"),
            "ascii-257-units" to listOf("wss://a/" + "a".repeat(249)),
            "unicode-257-units" to listOf("wss://a/" + "\u0800".repeat(249)))
        for ((name, relays) in cases) {
            var hosts = 0; var secrets = 0
            assertFailsWith<IllegalArgumentException> {
                observedCreation(1000, relays, (1L shl 53) - 1, true,
                    { hosts++; error("Authority factory must not enter") },
                    { secrets++; error("Base factory must not enter") })
            }
            assertEquals(0, hosts); assertEquals(0, secrets)
            assertFalse(NativeKeeperJournal.hasActiveOwners())
            println("NATIVE_ENVELOPE_POLICY_REFUSAL " + buildJsonObject {
                put("case", name); put("authorityFactoryEntries", hosts); put("baseFactoryEntries", secrets)
                put("policyRefusal", true); put("eventSizeRefusal", false); put("cleanupVerified", true)
            })
        }
    }

    @Test fun replacement_private_gate_refuses_foreign_stale_expired_and_changed_index_before_any_minting_or_write() {
        for (fault in listOf("foreign", "stale", "expired", "index")) {
            val r = Rig(RoomRoute.NEARBY, ends = 2000)
            r.create().use { source ->
                val rooms = replacementIndex(r, source)
                val proposal = source.preflightReplacement(rooms)
                val saved = rooms.get(r.binding.room)!!
                when (fault) {
                    "stale" -> assertNotNull(source.answer(r.request(), RekeyLane.NEARBY))
                    "expired" -> r.at = 2000
                }
                val candidate = if (fault == "index") SavedRoom.decode(JsonObject(saved.json +
                    ("joinUrl" to JsonPrimitive(saved.joinUrl.replace("https://fixture.invalid", "https://other.invalid"))))) else saved
                val handle = if (fault == "foreign") NativeKeeperJournal.ReplacementProposal() else proposal
                val bytes = r.store.bytes!!.clone(); var minting = 0; var writes = 0
                r.store.beforeWrite = { writes++ }
                assertFails { observedReplacement(source, handle, candidate) { minting++ } }
                assertEquals(0, minting); assertEquals(0, writes)
                assertContentEquals(bytes, r.store.bytes)
                println("NATIVE_REPLACEMENT_REFUSAL fault=$fault entropyAndSigningCalls=0 writes=0 retainedBytesUnchanged=true")
            }
        }
    }

    @Test fun replacement_unsigned_preflight_preserves_source_and_one_use_handle_then_ambiguous_prepare_reopens_the_same_originals() {
        val r = Rig(RoomRoute.NEARBY)
        val rooms: RoomRepository
        r.create().use { source ->
            rooms = replacementIndex(r, source)
            val before = r.store.bytes!!.clone()
            var writes = 0; r.store.beforeWrite = { writes++ }
            val proposal = source.preflightReplacement(rooms)
            assertEquals(0, writes); assertContentEquals(before, r.store.bytes)
            r.store.ambiguous = true
            assertFails { source.prepareReplacement(proposal, rooms) }
            assertTrue(source.persistenceFailed())
            assertFails { source.invitation() }
            assertEquals(1, writes)
        }
        r.store.ambiguous = false; r.store.beforeWrite = null
        val retained = r.store.bytes!!.clone()
        val pending = Json.parseToJsonElement(retained.toString(Charsets.UTF_8)).jsonObject.getValue("replacement")
        r.open().use { source ->
            assertContentEquals(retained, r.store.bytes)
            assertEquals(0, source.snapshot().invitationGeneration)
            assertEquals(1, source.snapshot().replacement!!.proposedGeneration)
            assertFalse(source.canReadStoredInvitation())
            source.requirePendingIndex(rooms.get(r.binding.room)!!)
        }
        assertEquals(pending, Json.parseToJsonElement(r.store.bytes!!.toString(Charsets.UTF_8)).jsonObject.getValue("replacement"))
        println("NATIVE_REPLACEMENT_MEASUREMENT case=ambiguous-prepare-return generation=0 proposedGeneration=1 exactOriginalsReopened=true preflightWrites=0 ownerWithdrawn=true participantReceipt=false")
    }

    @Test fun strict_pending_generation_reader_refuses_conflicting_material_maps_reference_and_stage_without_writing() {
        val r = Rig(RoomRoute.NEARBY)
        r.create().use { source ->
            val rooms = replacementIndex(r, source)
            source.prepareReplacement(source.preflightReplacement(rooms), rooms)
        }
        val original = r.store.bytes!!.clone()
        val root = Json.parseToJsonElement(original.toString(Charsets.UTF_8)).jsonObject
        val held = root.getValue("replacement").jsonObject
        val proposed = held.getValue("proposed").jsonObject
        val active = root.getValue("activeInvitation").jsonObject
        val faults = listOf(
            JsonObject(root + ("activeInvitation" to JsonObject(active + ("generation" to JsonPrimitive(1))))),
            JsonObject(root + ("invitationHistory" to JsonArray(listOf(buildJsonObject { put("invitation", active); put("retirement", "11".repeat(32)) })))),
            JsonObject(root + ("replacement" to JsonObject(held + ("proposed" to JsonObject(proposed + ("bearer" to active.getValue("bearer"))))))),
            JsonObject(root + ("replacement" to JsonObject(held + ("proposed" to JsonObject(proposed + ("generation" to JsonPrimitive(2))))))),
            JsonObject(root + ("replacement" to JsonObject(held + ("stage" to JsonPrimitive("INDEX_VERIFIED"))))),
            JsonObject(root + ("replacement" to JsonObject(held + ("offered" to buildJsonObject { put("NEARBY:${"11".repeat(32)}", 1) })))),
            JsonObject(root + ("replacement" to JsonObject(held + ("proposedReference" to held.getValue("previousReference"))))),
            JsonObject(root + ("unexpected" to JsonPrimitive(true))),
        )
        for ((index, fault) in faults.withIndex()) {
            r.store.bytes = fault.toString().toByteArray(Charsets.UTF_8)
            val malformed = r.store.bytes!!.clone(); var writes = 0; r.store.beforeWrite = { writes++ }
            assertFails { r.open() }; assertEquals(0, writes); assertContentEquals(malformed, r.store.bytes)
            r.store.bytes = original.clone(); r.open().use { assertContentEquals(original, r.store.bytes) }
            println("NATIVE_REPLACEMENT_REFUSAL fault=pending-schema-$index writes=0 retainedBytesUnchanged=true failedOwnerReleased=true")
        }
    }

    @Test fun committedInvitationAndWelcomeDeliveryKeepTheLegacyBytesAcrossColdReopen() {
        val r = Rig(RoomRoute.INTERNET)
        lateinit var original: NativeKeeperJournal.Handoff
        r.create().use { source ->
            source.select()
            original = assertNotNull(source.reserveWelcome())
            assertEquals(1, original.attempt)
            source.invitation().bearer.fill(0) // The caller owns this exported copy.
            val restored = source.invitation()
            try { assertEquals(deriveInvitationId(r.invitation), deriveInvitationId(restored)) }
            finally { restored.bearer.fill(0) }
        }
        val retained = r.store.bytes!!.clone()
        val old = Json.parseToJsonElement(retained.toString(Charsets.UTF_8)).jsonObject
        assertEquals(5, old.getValue("v").jsonPrimitive.int)
        assertFalse("activeInvitation" in old)
        assertFalse("invitationHistory" in old)
        assertFalse("replacement" in old)
        assertEquals(original.event.toJson(), old.getValue("welcome"))
        assertEquals(original.event.toJson(), old.getValue("welcomeDelivery").jsonObject.getValue("event"))
        r.at += 6
        r.open().use { source ->
            assertContentEquals(retained, r.store.bytes) // Opening alone cannot migrate or rewrite.
            source.select()
            val retry = assertNotNull(source.reserveWelcome())
            assertEquals(original.event, retry.event); assertEquals(2, retry.attempt)
            assertEquals(0, source.snapshot().epoch); assertEquals(KeeperPhase.ACTIVE, source.snapshot().phase)
            val next = Json.parseToJsonElement(r.store.bytes!!.toString(Charsets.UTF_8)).jsonObject
            assertEquals(old.keys.toList(), next.keys.toList())
            assertEquals(old.getValue("bearer"), next.getValue("bearer"))
            assertEquals(old.getValue("welcome"), next.getValue("welcome"))
            assertTrue(old.getValue("spends").jsonArray.all { it in next.getValue("spends").jsonArray })
            assertEquals(2, next.getValue("welcomeDelivery").jsonObject.getValue("attempts").jsonPrimitive.int)
        }
    }

    @Test fun malformedTerminalPredecessorRefusesWithoutWritingAndReleasesTheFailedOwner() {
        val r = Rig()
        r.create().close()
        val retained = r.store.bytes!!.clone()
        val root = Json.parseToJsonElement(retained.toString(Charsets.UTF_8)).jsonObject
        for (number in listOf(-1, MAX_EPOCH + 1)) {
            val predecessor = buildJsonObject {
                put("epoch", number); put("secret", root.getValue("secret"))
            }
            r.store.bytes = JsonObject(root + ("terminalPredecessor" to predecessor)).toString().toByteArray(Charsets.UTF_8)
            val refused = r.store.bytes!!.clone()
            assertFailsWith<IllegalArgumentException> { r.open() }
            assertContentEquals(refused, r.store.bytes)
            r.store.bytes = retained.clone()
            r.open().use { source ->
                assertEquals(KeeperPhase.ACTIVE, source.snapshot().phase)
                assertEquals(0, source.snapshot().epoch)
                assertContentEquals(retained, r.store.bytes)
            }
        }
    }

    @Test fun invitationReadUsesActualPhaseClockOwnerAndRevisionWithoutWritingOrWaiting() {
        val r = Rig(ends = 1100)
        val q = RoomRekeyBinding(r.room.roomId, r.binding.authority, r.owner.devicePubkey,
            r.binding.meshScope, r.binding.relays, r.binding.route)
        r.create().use { source ->
            RoomRekeyLedger(Store(), q, { r.at * 1000 }, true).use { source.recordCourierCreated(it) }
            val before = r.store.bytes!!.clone()
            assertTrue(source.canReadStoredInvitation())
            assertContentEquals(before, r.store.bytes)
            var selected = true; source.bind { selected }
            val expected = source.snapshot()
            assertTrue(source.canShareInvitation(expected.revision, expected.epoch))
            assertFalse(source.canReadStoredInvitation())
            assertFalse(source.canShareInvitation(expected.revision + 1, expected.epoch))
            assertFalse(source.canShareInvitation(expected.revision, expected.epoch + 1))
            selected = false; assertFalse(source.canShareInvitation(expected.revision, expected.epoch)); selected = true
            r.at = 999; assertFalse(source.canShareInvitation(expected.revision, expected.epoch))
            r.at = 1100; assertFalse(source.canShareInvitation(expected.revision, expected.epoch)); r.at = 1000
            assertContentEquals(before, r.store.bytes)
            val writing = CountDownLatch(1); val release = CountDownLatch(1)
            val threads = Executors.newFixedThreadPool(2)
            try {
                r.store.beforeWrite = { writing.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
                val writer = threads.submit<NativeKeeperJournal.Handoff?> { source.reserveWelcome() }
                assertTrue(writing.await(5, TimeUnit.SECONDS))
                assertFalse(threads.submit<Boolean> { source.canShareInvitation(expected.revision, expected.epoch) }.get(2, TimeUnit.SECONDS))
                release.countDown(); assertNotNull(writer.get(5, TimeUnit.SECONDS)); r.store.beforeWrite = null
                assertFalse(source.canShareInvitation(expected.revision, expected.epoch))
                val fresh = source.snapshot()
                assertTrue(source.canShareInvitation(fresh.revision, fresh.epoch))
                source.prepareRetirement()
                val retired = r.store.bytes!!.clone()
                assertFalse(source.canShareInvitation(source.snapshot().revision, source.snapshot().epoch))
                assertContentEquals(retired, r.store.bytes)
            } finally { release.countDown(); r.store.beforeWrite = null; threads.shutdownNow() }
        }
        val retired = r.store.bytes!!.clone()
        r.open().use { source -> assertFalse(source.canReadStoredInvitation()) }
        assertContentEquals(retired, r.store.bytes)
    }

    @Test fun welcomeLostOkReopensTheOriginalWithDebtBackoffAndAcceptance() {
        val r = Rig(); lateinit var first: NativeKeeperJournal.Handoff
        r.create().use { source ->
            source.select(); first = assertNotNull(source.reserveWelcome())
            assertEquals(KIND_GROUP_INVITATION, first.event.kind)
            assertEquals(1, first.attempt); assertTrue(source.canHandoff(first))
            assertNull(source.reserveWelcome())
        }
        r.at += 5
        r.open().use { source ->
            val debt = source.snapshot().internetBytes; source.select()
            val retry = assertNotNull(source.reserveWelcome())
            assertEquals(first.event, retry.event); assertEquals(2, retry.attempt)
            assertEquals(debt * 2, source.snapshot().internetBytes)
            assertFalse(source.canHandoff(first)); assertTrue(source.canHandoff(retry))
            source.offered(retry); assertFalse(source.canHandoff(retry)); assertNull(source.reserveWelcome())
            println("NATIVE_KEEPER_ENTRY_MEASUREMENT welcome-original-bytes=$debt lost-ok-debt=${source.snapshot().internetBytes}")
        }
        r.open().use { source -> source.select(); assertNull(source.reserveWelcome()) }
    }

    @Test fun welcomeRefreshKeepsBaseLifetimeAndRefusesPendingRetiredNearbyAndRollback() {
        val r = Rig(ends = 100_000L, destruct = true)
        r.create().use { source ->
            source.select(); val first = assertNotNull(source.reserveWelcome()); source.offered(first)
            r.at += 6 * 60 * 60
            val fresh = assertNotNull(source.reserveWelcome())
            assertNotEquals(first.event.id, fresh.event.id)
            val body = assertNotNull(decodePersistentInvitation(fresh.event, r.invitation))
            assertContentEquals(r.secret, body.secret); assertEquals(r.ends, body.endsAt); assertTrue(body.destruct)
            val renewedOwner = PrimaryIdentity.create(r.room.roomId, r.at + 3600, r.at,
                participantSecretKey = Fixtures.key(5), deviceSecretKey = Fixtures.key(6))
            assertNotNull(source.answerEpoch(encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                renewedOwner.deviceSecretKey, renewedOwner.credential, r.at), RekeyLane.INTERNET))
            source.prepareRekey(listOf(renewedOwner.credential)); assertFalse(source.canHandoff(fresh)); assertNull(source.reserveWelcome())
        }
        r.open().use { source -> source.select(); assertNull(source.reserveWelcome()) }
        val retired = Rig()
        retired.create().use { source -> source.select(); source.prepareRetirement(); assertNull(source.reserveWelcome()) }
        val nearby = Rig(RoomRoute.NEARBY)
        nearby.create().use { source -> source.select(); assertNull(source.reserveWelcome()); assertEquals(0, source.snapshot().internetBytes) }
        val rollback = Rig()
        rollback.create().use { source -> source.select(); val original = assertNotNull(source.reserveWelcome())
            rollback.at--; assertFalse(source.canHandoff(original)); assertFails { source.reserveWelcome() } }
    }

    @Test fun courierMarkerRequiresAnActualEmptyPinnedLedgerAndSurvivesLostWriteReturn() {
        val r = Rig(); val queue = Store()
        val binding = RoomRekeyBinding(r.binding.room, r.binding.authority, r.binding.device, r.binding.meshScope, r.binding.relays, r.route)
        RoomRekeyLedger(queue, binding, { r.at * 1000 }, true).use { ledger ->
            r.create().use { source ->
                assertTrue(source.mayInitialiseReceiver()); r.store.ambiguous = true
                assertFails { source.recordCourierCreated(ledger) }; assertTrue(source.persistenceFailed())
            }
            r.store.ambiguous = false
            r.open().use { source -> assertTrue(source.courierReady()); assertFalse(source.mayInitialiseReceiver()) }
        }
        val root = Json.parseToJsonElement(r.store.bytes!!.toString(Charsets.UTF_8)).jsonObject
        r.store.bytes = JsonObject(root + ("v" to JsonPrimitive(2))).toString().toByteArray()
        val bytes = r.store.bytes!!.clone()
        assertFailsWith<NativeKeeperMigrationRequiredException> { r.open() }
        assertContentEquals(bytes, r.store.bytes)
    }

    @Test fun approvalCardsAreOnlyVerifiedCurrentRequestsAndPersistedApprovalClearsThem() {
        val r = Rig()
        r.create().use { source ->
            source.select(); assertTrue(source.unknownParticipants().isEmpty())
            assertNotNull(source.answerEpoch(r.epochRequest(), RekeyLane.NEARBY))
            assertEquals(listOf(r.member.participant), source.unknownParticipants())
        }
        r.open().use { source ->
            assertEquals(listOf(r.member.participant), source.unknownParticipants()); source.select()
            source.approve(r.member.participant); assertTrue(source.unknownParticipants().isEmpty())
        }
        r.open().use { source -> assertTrue(source.unknownParticipants().isEmpty()); assertTrue(r.member.participant in source.snapshot().members) }
    }

    @Test fun creationTransfersNewAuthorityOnceAndOpenCannotReconstructMissingOrCorruptState() {
        val r = Rig()
        assertFails { r.open() }
        r.create().use { journal ->
            assertTrue(journal.snapshot().suspended)
            assertEquals(listOf(r.owner.participant), journal.snapshot().members)
            assertFails { r.creation.roomSecret() }
            assertFails { r.creation.invitation() }
            assertFails { r.create() }
            assertFails { NativeKeeperJournal.withInactiveOwner(r.binding.owner) { error("must not enter") } }
        }
        r.open().use { journal -> assertTrue(journal.snapshot().suspended); assertEquals(0, journal.epoch().epoch) }
        val original = r.store.bytes!!.clone()
        r.store.bytes = "corrupt".toByteArray()
        assertFails { r.open() }
        assertEquals("corrupt", r.store.bytes!!.toString(Charsets.UTF_8))
        r.store.bytes = original
        r.open().close()
        assertEquals("released", NativeKeeperJournal.withInactiveOwner(r.binding.owner) { "released" })
    }

    @Test fun wrongOwnerCredentialAndPolicyChangesCannotAcquireTheAuthorityOrResetCredit() {
        val r = Rig()
        assertFails { NativeKeeperJournal.create(r.store, r.binding, r.creation, r.member.credential) { r.at } }
        // Rejection before transfer leaves the genuinely fresh creation usable.
        r.create().use { it.select(); it.answer(r.request(), RekeyLane.NEARBY) }
        val bytes = r.store.bytes!!.clone()
        for (changed in listOf(r.binding(device = r.member.devicePubkey), r.binding(route = RoomRoute.NEARBY),
            r.binding(relays = listOf("wss://other.invalid/")))) {
            assertEquals(r.binding.owner, changed.owner)
            assertFails { r.open(changed) }
            assertContentEquals(bytes, r.store.bytes)
        }
        r.open().close()
    }

    @Test fun cachedChallengeSurvivesLostHandoffAndReopenWithOriginalSignatureExpiryAndDebt() {
        val r = Rig(); val request = r.request(); lateinit var first: NativeKeeperJournal.Handoff
        lateinit var before: NativeKeeperJournal.Snapshot
        r.create().use { journal ->
            journal.select(); first = assertNotNull(journal.answer(request, RekeyLane.NEARBY))
            assertTrue(journal.canHandoff(first)); before = journal.snapshot()
        }
        r.at += 5
        r.open().use { journal ->
            assertEquals(before.copy(suspended = true), journal.snapshot())
            assertNull(journal.answer(request, RekeyLane.NEARBY))
            journal.select()
            val retry = assertNotNull(journal.answer(request, RekeyLane.NEARBY))
            assertEquals(first.event, retry.event); assertEquals(2, retry.attempt)
            assertEquals(before.nearbyBytes * 2, journal.snapshot().nearbyBytes)
            assertFalse(journal.canHandoff(first)); assertTrue(journal.canHandoff(retry))
            val decoded = assertNotNull(decodeLivePersistentAnswer(retry.event,
                LivePersistentContext(r.invitation, r.room.roomId), request, Fixtures.key(31), r.at))
            assertEquals(0L, decoded.epochHint)
            journal.offered(retry); assertFalse(journal.canHandoff(retry))
        }
    }

    @Test fun challengeAttemptsCannotBeResetByLaneSwitchOrAnExpiredAnswer() {
        val r = Rig(); val request = r.request(); lateinit var first: NativeKeeperJournal.Handoff
        r.create().use { journal ->
            journal.select(); first = assertNotNull(journal.answer(request, RekeyLane.INTERNET))
            assertFalse(journal.canHandoff(first.copy(lane = RekeyLane.NEARBY)))
            assertNotNull(journal.answer(request, RekeyLane.NEARBY))
            assertNotNull(journal.answer(request, RekeyLane.INTERNET))
            assertNull(journal.answer(request, RekeyLane.NEARBY))
        }
        r.at += 31
        r.open().use { journal ->
            journal.select(); assertNull(journal.answer(request, RekeyLane.INTERNET))
            assertFalse(journal.canHandoff(first))
            assertNotNull(journal.answer(r.request(seed = 32), RekeyLane.INTERNET))
        }
    }

    @Test fun ambiguousAnswerReservationSuspendsSigningAndReopenRetainsOriginalAnswerAndCharge() {
        val r = Rig(); val request = r.request()
        r.create().use { journal ->
            journal.select(); var writes = 0
            r.store.beforeWrite = { writes++; if (writes == 3) r.store.ambiguous = true }
            assertFails { journal.answer(request, RekeyLane.NEARBY) }
            assertTrue(journal.persistenceFailed()); assertFails { journal.prepareRekey(listOf(r.owner.credential)) }
        }
        val original = Json.parseToJsonElement(r.store.bytes!!.toString(Charsets.UTF_8)).jsonObject
            .getValue("answers").jsonArray.single().jsonObject.getValue("answer").jsonObject.let(NostrEvent::fromJson)
        r.store.ambiguous = false; r.store.beforeWrite = null
        r.open().use { journal ->
            val debt = journal.snapshot().nearbyBytes
            assertTrue(debt > 0); journal.select()
            val retry = assertNotNull(journal.answer(request, RekeyLane.NEARBY))
            assertEquals(original, retry.event); assertEquals(2, retry.attempt)
            assertEquals(debt * 2, journal.snapshot().nearbyBytes)
        }
    }

    @Test fun pendingTransitionCommitsBeforeReturnAndAmbiguousCommitNeverSignsAReplacement() {
        val r = Rig(); val request = r.request()
        r.create().use { journal ->
            journal.select(); r.store.ambiguous = true
            assertFails { journal.prepareRekey(listOf(r.owner.credential)) }
            assertTrue(journal.persistenceFailed()); assertFails { journal.answer(request, RekeyLane.INTERNET) }
        }
        val persisted = Json.parseToJsonElement(r.store.bytes!!.toString(Charsets.UTF_8)).jsonObject
        val original = persisted.getValue("pending").jsonObject.getValue("events").jsonArray.single().jsonObject.let(NostrEvent::fromJson)
        r.store.ambiguous = false
        r.open().use { journal ->
            assertEquals(listOf(original), journal.snapshot().pending)
            assertEquals(0, journal.epoch().epoch); journal.select()
            assertFails { journal.prepareRekey(listOf(r.owner.credential)) }
            assertNull(journal.answer(request, RekeyLane.NEARBY))
            val send = assertNotNull(journal.reservePending(original.id, RekeyLane.NEARBY))
            assertEquals(original, send.event); assertTrue(journal.canHandoff(send))
            journal.offered(send); assertFalse(journal.canHandoff(send))
        }
    }

    @Test fun preCommitFailureCannotReturnANoticeOrAlterTheDurableCurrentEpoch() {
        val r = Rig()
        r.create().use { journal ->
            journal.select(); val bytes = r.store.bytes!!.clone(); r.store.fail = true
            assertFails { journal.prepareRekey(listOf(r.owner.credential)) }
            assertContentEquals(bytes, r.store.bytes); assertTrue(journal.persistenceFailed())
        }
        r.store.fail = false
        r.open().use { journal ->
            assertEquals(0, journal.epoch().epoch); assertTrue(journal.snapshot().pending.isEmpty())
            journal.select(); assertEquals(1, journal.prepareRekey(listOf(r.owner.credential)).size)
        }
    }

    @Test fun credentialsNeedPersistedApprovalAndTheOwnerMustHaveASuccessorSeal() {
        val r = Rig()
        r.create().use { journal ->
            journal.select()
            assertFails { journal.prepareRekey(r.credentials()) }
            assertNotNull(journal.answerEpoch(r.epochRequest(), RekeyLane.NEARBY))
            journal.approve(r.member.participant)
            assertFails { journal.prepareRekey(listOf(r.member.credential)) }
            assertFails { journal.prepareRekey(r.credentials(), removed = listOf(r.owner.participant)) }
        }
        r.open().use { journal ->
            assertTrue(r.member.participant in journal.snapshot().members); journal.select()
            val original = journal.prepareRekey(listOf(r.owner.credential), removed = listOf(r.member.participant)).single()
            assertTrue(Events.verify(original)); assertFails { journal.approve(r.member.participant) }
        }
    }

    @Test fun withdrawalClockRollbackAndNearbyOnlySelectionDenyHandoffWithoutRefund() {
        val r = Rig(RoomRoute.NEARBY); var selected = true; lateinit var send: NativeKeeperJournal.Handoff
        lateinit var before: NativeKeeperJournal.Snapshot
        r.create().use { journal ->
            journal.bind { selected }; assertNull(journal.answer(r.request(), RekeyLane.INTERNET))
            send = assertNotNull(journal.answer(r.request(), RekeyLane.NEARBY)); before = journal.snapshot()
            selected = false; assertFalse(journal.canHandoff(send)); assertTrue(journal.snapshot().suspended)
            selected = true; assertTrue(journal.canHandoff(send))
            r.at--; assertFalse(journal.canHandoff(send)); assertFails { journal.answer(r.request(), RekeyLane.NEARBY) }
        }
        assertFails { r.open() }
        r.at++
        r.open().use { journal -> assertEquals(before.copy(suspended = true), journal.snapshot()) }
    }

    @Test fun budgetAndEightNoticeAttemptsSurviveOwnerReopenAndTheRollingWindow() {
        val r = Rig(RoomRoute.NEARBY); lateinit var original: NostrEvent
        r.create().use { journal ->
            journal.select(); original = journal.prepareRekey(listOf(r.owner.credential)).single()
            repeat(8) { index ->
                val send = assertNotNull(journal.reservePending(original.id, RekeyLane.NEARBY))
                assertEquals(index + 1, send.attempt); journal.offered(send)
            }
            assertNull(journal.reservePending(original.id, RekeyLane.NEARBY))
        }
        r.at += 62 * 60 + 1
        r.open().use { journal ->
            journal.select(); assertNull(journal.reservePending(original.id, RekeyLane.NEARBY))
            // Snapshot records charged debt at its persisted high-water time, not a refund on read.
            assertTrue(journal.snapshot().nearbyBytes > 0)
        }
    }

    @Test fun freshAnswerAndInvalidRequestBudgetsAreSharedAndPersisted() {
        val r = Rig()
        r.create().use { journal ->
            journal.select()
            repeat(16) { assertNotNull(journal.answer(r.request(seed = it + 20), RekeyLane.INTERNET)) }
            assertNull(journal.answer(r.request(seed = 50), RekeyLane.INTERNET))
        }
        r.open().use { journal ->
            journal.select(); assertNull(journal.answer(r.request(seed = 51), RekeyLane.INTERNET))
            r.at += 61; assertNotNull(journal.answer(r.request(seed = 52), RekeyLane.INTERNET))
            // Bad requests cost durable verification reservations too.
            val invalid = r.request(seed = 53).copy(sig = "00".repeat(64))
            repeat(64) { assertNull(journal.answer(invalid, RekeyLane.INTERNET)) }
            val revision = journal.snapshot().revision
            assertNull(journal.answer(r.request(seed = 54), RekeyLane.INTERNET))
            assertEquals(revision, journal.snapshot().revision)
        }
    }

    @Test fun handoffGuardDoesNotWaitForAnAtomicWriteAndOnlyOneDispatcherCanBind() {
        val r = Rig(); val executor = Executors.newSingleThreadExecutor()
        try {
            r.create().use { journal ->
                journal.select(); assertFails { journal.bind { true } }
                val send = assertNotNull(journal.answer(r.request(), RekeyLane.NEARBY))
                assertNotNull(journal.answerEpoch(r.epochRequest(), RekeyLane.NEARBY))
                val entered = CountDownLatch(1); val release = CountDownLatch(1)
                r.store.beforeWrite = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
                val write = executor.submit { journal.approve(r.member.participant) }
                try { assertTrue(entered.await(5, TimeUnit.SECONDS)); assertFalse(journal.canHandoff(send)) }
                finally { release.countDown(); write.get(5, TimeUnit.SECONDS); r.store.beforeWrite = null }
                journal.suspendExports(); assertFalse(journal.canHandoff(send)); assertFails { journal.bind { true } }
            }
        } finally { executor.shutdownNow() }
    }

    @Test fun strictRestoreRejectsUnknownFieldsStringNumbersAndMismatchedPendingSecrets() {
        val r = Rig()
        r.create().use { journal -> journal.select(); journal.prepareRekey(listOf(r.owner.credential)) }
        val original = r.store.bytes!!.clone()
        val root = Json.parseToJsonElement(original.toString(Charsets.UTF_8)).jsonObject
        val mutations = listOf(
            JsonObject(root + ("surprise" to JsonPrimitive(true))),
            JsonObject(root + ("epoch" to JsonPrimitive("0"))),
            JsonObject(root + ("pending" to JsonObject(root.getValue("pending").jsonObject + ("secret" to JsonPrimitive("11".repeat(32)))))),
            JsonObject(root + ("pending" to JsonObject(root.getValue("pending").jsonObject + ("offered" to buildJsonObject { put("NEARBY:${"11".repeat(32)}", 1) })))),
        )
        for (mutation in mutations) {
            r.store.bytes = mutation.toString().toByteArray(Charsets.UTF_8); assertFails { r.open() }
            assertContentEquals(mutation.toString().toByteArray(Charsets.UTF_8), r.store.bytes)
        }
        r.store.bytes = original; r.open().close()
    }

    @Test fun restoredRetirementAndClosureCannotAnswerNewChallengesOrReviveAuthority() {
        for (closed in listOf(false, true)) {
            val r = Rig()
            r.create().use { journal ->
                journal.select()
                if (closed) {
                    val events = journal.prepareRekey(emptyList(), closed = true, destruct = true)
                    assertEquals(2, events.size)
                    assertEquals("{\"v\":1,\"ended\":true,\"destruct\":true}", events.first().content)
                } else journal.prepareRetirement()
            }
            r.open().use { journal ->
                assertEquals(if (closed) KeeperPhase.CLOSED else KeeperPhase.RETIRED, journal.snapshot().phase)
                journal.select(); assertNull(journal.answer(r.request(), RekeyLane.NEARBY))
                assertFails { journal.prepareRekey(listOf(r.owner.credential)) }
                journal.snapshot().pending.forEach { assertNotNull(journal.reservePending(it.id, RekeyLane.NEARBY)) }
            }
        }
    }

    @Test fun anExpiredRoomAndClosedCreationCannotExposeOrExportItsKeys() {
        val r = Rig(ends = 1002)
        val journal = r.create(); journal.select()
        val send = assertNotNull(journal.answer(r.request(), RekeyLane.NEARBY))
        r.at = 1002; assertFalse(journal.canHandoff(send)); assertNull(journal.answer(r.request(), RekeyLane.NEARBY))
        assertFails { journal.prepareRekey(listOf(r.owner.credential)) }
        journal.close(); assertFails { journal.invitation() }; assertFails { journal.epoch() }
        val fresh = NativeKeeperCreation.fresh(1000); fresh.close(); assertFails { fresh.roomSecret() }; assertFails { fresh.invitation() }
    }

    @Test fun verificationReservationFailureCreatesNoAnswerButKeepsItsCharge() {
        val r = Rig(); val request = r.request()
        r.create().use { journal ->
            journal.select(); r.store.ambiguous = true
            assertFails { journal.answer(request, RekeyLane.NEARBY) }
            assertTrue(journal.persistenceFailed())
        }
        val root = Json.parseToJsonElement(r.store.bytes!!.toString(Charsets.UTF_8)).jsonObject
        assertTrue(root.getValue("answers").jsonArray.isEmpty())
        assertEquals(1, root.getValue("spends").jsonArray.size)
        r.store.ambiguous = false
        r.open().use { journal -> journal.select(); assertNotNull(journal.answer(request, RekeyLane.NEARBY)) }
    }

    /** As fold-kit's `hostRoomEpoch` does: "unknown" is not final, and a question
     * still waiting is answered again once the person who asked it is known. */
    @Test fun epochDeskRefusesUnknownMembersUntilPersistedApprovalThenAnswersTheSameQuestion() {
        val r = Rig(); val request = r.epochRequest(); lateinit var refused: NativeKeeperJournal.Handoff
        fun decoded(event: NostrEvent, asked: NostrEvent) = decodeEpochGrant(event, r.room.roomId, r.binding.authority,
            r.member.deviceSecretKey, asked.id, r.at, sealSks = r.member.sealKeys, pqSealKeys = r.member.pqSealKeys)
        r.create().use { journal ->
            journal.select(); refused = assertNotNull(journal.answerEpoch(request, RekeyLane.INTERNET))
            assertEquals("unknown", (decoded(refused.event, request) as EpochGrant.Refused).reason)
            // Until somebody decides, asking again gets the same signed refusal and no more.
            assertEquals(refused.event, assertNotNull(journal.answerEpoch(request, RekeyLane.INTERNET)).event)
            assertTrue(journal.overtakenRequests(r.member.participant).isEmpty())
            journal.approve(r.member.participant)
            assertEquals(listOf(request to RekeyLane.INTERNET), journal.overtakenRequests(r.member.participant))
        }
        r.open().use { journal ->
            journal.select()
            val grant = assertNotNull(journal.answerEpoch(request, RekeyLane.INTERNET))
            val current = decoded(grant.event, request) as EpochGrant.Current
            assertEquals(0, current.epoch); assertNull(current.secret)
            assertEquals(listOf(r.member.participant, r.owner.participant).sorted(), current.members)
            // One answer stands for a question: the refusal can no longer be sent, and the grant repeats exactly.
            assertFalse(journal.canHandoff(refused)); assertTrue(journal.canHandoff(grant))
            assertTrue(journal.overtakenRequests(r.member.participant).isEmpty())
            val again = assertNotNull(journal.answerEpoch(request, RekeyLane.INTERNET))
            assertEquals(grant.event, again.event); assertEquals(2, again.attempt)
        }
        // The replaced answer is a valid record to reopen from.
        r.open().use { journal -> journal.select(); assertTrue(journal.unknownParticipants().isEmpty()) }
    }

    @Test fun anOvertakenRefusalIsNotAnsweredOnceTheQuestionLapsesOrTheRoomMovesOn() {
        val lapsed = Rig(); val question = lapsed.epochRequest()
        lapsed.create().use { journal ->
            journal.select(); assertNotNull(journal.answerEpoch(question, RekeyLane.NEARBY)); journal.approve(lapsed.member.participant)
            lapsed.at += EPOCH_MAX_AGE_SECONDS
            assertTrue(journal.overtakenRequests(lapsed.member.participant).isEmpty())
            assertNull(journal.answerEpoch(question, RekeyLane.NEARBY))
        }
        val r = Rig(); val old = r.epochRequest()
        r.create().use { journal ->
            journal.select(); assertNotNull(journal.answerEpoch(old, RekeyLane.NEARBY)); r.at += 5
            val newer = r.epochRequest(); assertNotNull(journal.answerEpoch(newer, RekeyLane.NEARBY))
            journal.approve(r.member.participant)
            // One device waits on its newest question only.
            assertEquals(listOf(newer to RekeyLane.NEARBY), journal.overtakenRequests(r.member.participant))
            assertTrue(journal.overtakenRequests(r.owner.participant).isEmpty())
        }
    }

    @Test fun epochAnswerRetriesExactBytesAcrossReopenAndExpiresWithTheOriginalRequest() {
        val r = Rig(); val request = r.epochRequest(r.owner); lateinit var send: NativeKeeperJournal.Handoff
        lateinit var before: NativeKeeperJournal.Snapshot
        r.create().use { journal -> journal.select(); send = assertNotNull(journal.answerEpoch(request, RekeyLane.NEARBY)); before = journal.snapshot() }
        r.at += 10
        r.open().use { journal ->
            assertNull(journal.answerEpoch(request, RekeyLane.NEARBY)); journal.select()
            val retry = assertNotNull(journal.answerEpoch(request, RekeyLane.INTERNET))
            assertEquals(send.event, retry.event); assertEquals(2, retry.attempt)
            assertEquals(before.nearbyBytes, journal.snapshot().nearbyBytes)
            assertEquals(before.nearbyBytes, journal.snapshot().internetBytes)
            assertFalse(journal.canHandoff(send)); assertTrue(journal.canHandoff(retry))
            r.at = 1090; assertFalse(journal.canHandoff(retry)); assertNull(journal.answerEpoch(request, RekeyLane.INTERNET))
        }
    }

    @Test fun epochDeskChargesInvalidCredentialsAndAdmissionMacAndCannotAnswerDuringPendingWork() {
        val r = Rig()
        r.create().use { journal ->
            journal.select()
            val wrongMac = encodeEpochRequest(r.room.roomId, r.binding.authority, ByteArray(32),
                r.member.deviceSecretKey, r.member.credential, r.at)
            val foreign = Fixtures.primary(Fixtures.room(9), 1, 2)
            val wrongCredential = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                foreign.deviceSecretKey, foreign.credential, r.at)
            assertNull(journal.answerEpoch(wrongMac, RekeyLane.INTERNET))
            assertNull(journal.answerEpoch(wrongCredential, RekeyLane.INTERNET))
            assertEquals(2L, journal.snapshot().revision)
            journal.prepareRekey(listOf(r.owner.credential))
            assertNull(journal.answerEpoch(r.epochRequest(r.owner), RekeyLane.INTERNET))
        }
    }

    @Test fun invitationAndEpochDeskShareTheFreshSignatureAndVerificationBudgets() {
        val r = Rig()
        r.create().use { journal ->
            journal.select()
            repeat(8) { index ->
                assertNotNull(journal.answer(r.request(seed = 20 + index), RekeyLane.INTERNET))
                assertNotNull(journal.answerEpoch(r.epochRequest(r.owner), RekeyLane.INTERNET))
            }
            assertNull(journal.answer(r.request(seed = 30), RekeyLane.INTERNET))
            assertNull(journal.answerEpoch(r.epochRequest(r.owner), RekeyLane.INTERNET))
        }
    }

    @Test fun aFullNearbyByteBudgetCannotCauseUnboundedFreshSigningOrLeaveInternetFreshCredit() {
        val r = Rig()
        val pqKey = generatePqSealKey()
        try {
            r.create().use { journal ->
                journal.select(); var refused = 0
                repeat(16) { if (journal.answer(r.request(seed = 20 + it, pqEk = pqKey.ek), RekeyLane.NEARBY) == null) refused++ }
                assertTrue(refused > 0, "At least one valid request hits the control-byte ceiling")
                assertNull(journal.answerEpoch(r.epochRequest(r.owner), RekeyLane.INTERNET),
                    "Even unoffered signatures consume the shared durable signing quota")
            }
            r.open().use { journal ->
                journal.select(); assertNull(journal.answerEpoch(r.epochRequest(r.owner), RekeyLane.INTERNET))
                r.at += 61; assertNotNull(journal.answerEpoch(r.epochRequest(r.owner), RekeyLane.INTERNET))
            }
        } finally {
            pqKey.seed.fill(0)
        }
    }

    @Test fun pqEpochGrantsRespectSealTagsAndNearbyControlBudget() = runTest {
        val r = Rig(route = RoomRoute.NEARBY)
        val offlineKey = Fixtures.key(77)
        try {
            val offlineCred = r.member.enrol(Schnorr.publicKeyHex(offlineKey), r.room.roomId, r.at + 3600, r.at)
            r.create().use { journal ->
                journal.select()
                // Primary member with a committed seal tag (even when no PQ ek is sent) seals to member.sealKeys.
                val classicalAsk = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                    r.member.deviceSecretKey, r.member.credential, r.at)
                assertEquals(EpochGrant.Refused("unknown"),
                    decodeEpochGrant(assertNotNull(journal.answerEpoch(classicalAsk, RekeyLane.NEARBY)).event,
                        r.room.roomId, r.binding.authority, r.member.deviceSecretKey, classicalAsk.id, r.at,
                        sealSks = r.member.sealKeys, pqSealKeys = r.member.pqSealKeys))
                assertNull(decodeEpochGrant(assertNotNull(journal.answerEpoch(classicalAsk, RekeyLane.NEARBY)).event,
                    r.room.roomId, r.binding.authority, r.member.deviceSecretKey, classicalAsk.id, r.at))
                journal.approve(r.member.participant)

                // PQ-enabled member request seals as pq1: and opens with member.pqSealKeys.
                val pqAsk = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                    r.member.deviceSecretKey, r.member.credential, r.at, pqSeal = r.member.activePqSealEk)
                val pqGrant = assertNotNull(journal.answerEpoch(pqAsk, RekeyLane.NEARBY)).event
                assertTrue(pqGrant.content.startsWith(PQ_SEAL_PREFIX))
                assertIs<EpochGrant.Current>(decodeEpochGrant(pqGrant, r.room.roomId, r.binding.authority,
                    r.member.deviceSecretKey, pqAsk.id, r.at, sealSks = r.member.sealKeys, pqSealKeys = r.member.pqSealKeys))

                // Additional PQ admission + offline grant fits comfortably within NEARBY_BUDGET_BYTES.
                repeat(4) { i ->
                    val eph = generatePqSealKey()
                    try {
                        assertNotNull(journal.answer(r.request(seed = 30 + i, pqEk = eph.ek), RekeyLane.NEARBY))
                    } finally {
                        eph.seed.fill(0)
                    }
                }
                val offlineAsk = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                    offlineKey, offlineCred, r.at)
                assertIs<EpochGrant.Current>(decodeEpochGrant(
                    assertNotNull(journal.answerEpoch(offlineAsk, RekeyLane.NEARBY)).event,
                    r.room.roomId, r.binding.authority, offlineKey, offlineAsk.id, r.at))
            }
        } finally {
            offlineKey.fill(0)
        }
    }

    @Test fun protocolPermittedFiveSecondFutureRequestsKeepTheirExactCachedAnswersAfterReopen() {
        val r = Rig()
        val live = encodeLivePersistentRequest(LivePersistentContext(r.invitation, r.room.roomId), Fixtures.key(31), r.at + 5)
        val epoch = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
            r.owner.deviceSecretKey, r.owner.credential, r.at + 5)
        lateinit var liveAnswer: NativeKeeperJournal.Handoff; lateinit var epochAnswer: NativeKeeperJournal.Handoff
        r.create().use { journal ->
            journal.select(); liveAnswer = assertNotNull(journal.answer(live, RekeyLane.INTERNET))
            epochAnswer = assertNotNull(journal.answerEpoch(epoch, RekeyLane.INTERNET))
        }
        r.open().use { journal ->
            journal.select(); assertEquals(liveAnswer.event, assertNotNull(journal.answer(live, RekeyLane.INTERNET)).event)
            assertEquals(epochAnswer.event, assertNotNull(journal.answerEpoch(epoch, RekeyLane.INTERNET)).event)
        }
    }

    @Test fun ambiguousSigningBudgetCommitCannotReturnAnAnswerOrRefundTheSignatureReservation() {
        val r = Rig(); val request = r.request()
        r.create().use { journal ->
            journal.select(); var writes = 0
            r.store.beforeWrite = { writes++; if (writes == 2) r.store.ambiguous = true }
            assertFails { journal.answer(request, RekeyLane.NEARBY) }; assertTrue(journal.persistenceFailed())
        }
        val root = Json.parseToJsonElement(r.store.bytes!!.decodeToString()).jsonObject
        assertTrue(root.getValue("answers").jsonArray.isEmpty())
        assertEquals(1, root.getValue("spends").jsonArray.count { it.jsonObject.getValue("fresh").jsonPrimitive.boolean })
        r.store.beforeWrite = null; r.store.ambiguous = false
        r.open().use { journal -> journal.select(); assertNotNull(journal.answer(request, RekeyLane.NEARBY)) }
    }

    @Test fun selfDestructRoomClosureCarriesTheSameTerminalPolicyInBothOriginalNotices() {
        val r = Rig(destruct = true)
        r.create().use { journal ->
            journal.select(); val events = journal.prepareRekey(emptyList(), closed = true)
            assertEquals("{\"v\":1,\"ended\":true,\"destruct\":true}", events.first().content)
            val notice = assertNotNull(decodeRekeyEvent(events.last(), r.room.roomId, r.binding.authority, deriveEpoch(RoomEpoch(0, r.secret)),
                r.owner.deviceSecretKey))
            assertTrue(notice.closed); assertTrue(notice.destruct)
        }
        r.open().use { journal -> assertEquals(KeeperPhase.CLOSED, journal.snapshot().phase) }
    }

    @Test fun realReceiverAndLiveSessionMustApplyTheExactOriginalBeforeTheSourceFloorCanAdvance() = runTest {
        val creation = NativeKeeperCreation.fresh(0)
        val secret = creation.roomSecret(); val invitation = creation.invitation(); val room = deriveRoom(secret)
        val owner = Fixtures.primary(room, 5, 6); val member = Fixtures.primary(room, 1, 2)
        val binding = NativeKeeperBinding(room.roomId, creation.authority, owner.participant, owner.devicePubkey,
            RoomRoute.INTERNET, listOf("wss://fixture.invalid/"))
        val store = Store(); val vault = EpochVault(Store()); vault.initialise(room.roomId, binding.authority, secret, 0)
        val relay = FakeRelay()
        val receiver = session(room, owner, relay, authority = binding.authority, epochGate = { event, notice ->
            assertNotNull(vault.follow(room.roomId, notice, event.id, currentTime / 1000)); EpochGateResult.COMMITTED
        })
        val peer = session(room, member, relay, authority = binding.authority, epochGate = { _, _ -> EpochGateResult.COMMITTED })
        var journal = NativeKeeperJournal.create(store, binding, creation, owner.credential) { currentTime / 1000 }
        try {
            receiver.join(); peer.join(); runCurrent(); journal.select()
            assertNotNull(journal.answerEpoch(encodeEpochRequest(room.roomId, binding.authority, room.roomKey,
                member.deviceSecretKey, member.credential, currentTime / 1000), RekeyLane.INTERNET))
            journal.approve(member.participant)
            val challenge = encodeLivePersistentRequest(LivePersistentContext(invitation, room.roomId), Fixtures.key(31), 0)
            assertNotNull(journal.answer(challenge, RekeyLane.INTERNET))
            val original = journal.prepareRekey(listOf(owner.credential, member.credential)).single()
            assertFails { journal.completePending(vault, receiver) }
            journal.close(); journal = NativeKeeperJournal.open(store, binding) { currentTime / 1000 }
            assertTrue(journal.snapshot().suspended); assertEquals(listOf(original), journal.snapshot().pending)
            journal.select(); assertNull(journal.answer(challenge, RekeyLane.INTERNET))
            val send = assertNotNull(journal.reservePending(original.id, RekeyLane.INTERNET))
            assertTrue(journal.canHandoff(send)); relay.publish(send.event); runCurrent()
            assertEquals(1, receiver.epochKeys().epoch); assertEquals(1, peer.epochKeys().epoch)
            assertFails { journal.completePending(vault, receiver) } // Live success cannot invent a recorded source handoff.
            journal.offered(send)
            val before = journal.snapshot(); journal.close()
            journal = NativeKeeperJournal.open(store, binding) { currentTime / 1000 }
            assertEquals(before.copy(suspended = true), journal.snapshot()); journal.select()
            assertTrue(journal.completePending(vault, receiver)); assertEquals(1, journal.epoch().epoch)
            assertEquals(original.id, journal.snapshot().cause); assertTrue(journal.snapshot().pending.isEmpty())
            val epochRequest = encodeEpochRequest(room.roomId, binding.authority, room.roomKey,
                member.deviceSecretKey, member.credential, 0)
            val epochAnswer = assertNotNull(journal.answerEpoch(epochRequest, RekeyLane.INTERNET))
            val granted = decodeEpochGrant(epochAnswer.event, room.roomId, binding.authority,
                member.deviceSecretKey, epochRequest.id, 0,
                sealSks = member.sealKeys, pqSealKeys = member.pqSealKeys) as EpochGrant.Current
            assertEquals(1, granted.epoch); assertContentEquals(journal.epoch().secret, granted.secret)
            assertNull(journal.answer(challenge, RekeyLane.INTERNET), "An old challenge must not acquire a new signature/hint")
            val fresh = encodeLivePersistentRequest(LivePersistentContext(invitation, room.roomId), Fixtures.key(32), 0)
            val answer = assertNotNull(journal.answer(fresh, RekeyLane.INTERNET))
            assertEquals(1L, assertNotNull(decodeLivePersistentAnswer(answer.event,
                LivePersistentContext(invitation, room.roomId), fresh, Fixtures.key(32), 0)).epochHint)
            receiver.sendChat("Keeper after durable transition"); runCurrent()
            peer.sendChat("Original member replies without rejoin"); runCurrent()
            val bodies = listOf("Keeper after durable transition", "Original member replies without rejoin")
            assertEquals(bodies, receiver.chat.value.map { it.body }); assertEquals(bodies, peer.chat.value.map { it.body })
            println("NATIVE_KEEPER_MEASUREMENT " + buildJsonObject {
                put("case", "original-transition-journal-reopen"); put("noticeId", original.id)
                put("noticeBytes", original.toCompactJson().toByteArray(Charsets.UTF_8).size)
                put("sourceEpochBefore", before.epoch); put("sourceEpochAfter", journal.epoch().epoch)
                put("receiverEpoch", receiver.epochKeys().epoch); put("memberEpoch", peer.epochKeys().epoch)
                put("memberRejoined", false); put("originalInternetOffers", relay.published.count { it.id == original.id })
                put("internetDebtPreserved", before.internetBytes == journal.snapshot().internetBytes - answer.event.toCompactJson().toByteArray(Charsets.UTF_8).size - epochAnswer.event.toCompactJson().toByteArray(Charsets.UTF_8).size)
                put("freshRowsEach", peer.chat.value.size); put("processDeath", false)
            })
            // A real committed removal leaves the old binding as a tombstone,
            // and an independently signed new participant cannot remap it.
            val removal = journal.prepareRekey(listOf(owner.credential), removed = listOf(member.participant)).single()
            val removing = assertNotNull(journal.reservePending(removal.id, RekeyLane.INTERNET))
            relay.publish(removing.event); runCurrent(); journal.offered(removing)
            assertTrue(journal.completePending(vault, receiver)); assertEquals(2, journal.epoch().epoch)
            assertFalse(journal.canHandoff(epochAnswer))
            journal.close(); journal = NativeKeeperJournal.open(store, binding) { currentTime / 1000 }; journal.select()
            val devices = Json.parseToJsonElement(store.bytes!!.toString(Charsets.UTF_8)).jsonObject.getValue("devices").jsonArray
            val tombstone = devices.single { it.jsonObject.getValue("device").jsonPrimitive.content == member.devicePubkey }.jsonObject
            assertEquals(member.participant, tombstone.getValue("participant").jsonPrimitive.content)
            assertTrue(tombstone.getValue("removed").jsonPrimitive.boolean)
            val trying = encodeEpochRequest(room.roomId, binding.authority, room.roomKey, member.deviceSecretKey, member.credential, 0)
            val rejection = assertNotNull(journal.answerEpoch(trying, RekeyLane.INTERNET))
            assertEquals(EpochGrant.Refused("removed"), decodeEpochGrant(rejection.event, room.roomId, binding.authority,
                member.deviceSecretKey, trying.id, 0,
                sealSks = member.sealKeys, pqSealKeys = member.pqSealKeys))
            val remapped = createDeviceCredential(Fixtures.key(13), member.devicePubkey, room.roomId, 10_000, 0)
            val attempt = encodeEpochRequest(room.roomId, binding.authority, room.roomKey, member.deviceSecretKey, remapped, 0)
            assertNotNull(journal.answerEpoch(attempt, RekeyLane.INTERNET))
            val beforeRemap = store.bytes!!.clone()
            assertFails { journal.approve(remapped.pubkey) }; assertTrue(beforeRemap.contentEquals(store.bytes))
            assertTrue(journal.snapshot().pending.isEmpty()); assertFalse(journal.persistenceFailed())
        } finally { journal.close(); receiver.leave(); peer.leave(); secret.fill(0) }
    }

    @Test fun replacingTheActualKeeperSessionAfterReceiverActivationResolvesTheOriginalPendingSource() = runTest {
        val creation = NativeKeeperCreation.fresh(0); val secret = creation.roomSecret(); val room = deriveRoom(secret)
        val owner = Fixtures.primary(room, 5, 6); val member = Fixtures.primary(room, 1, 2)
        val binding = NativeKeeperBinding(room.roomId, creation.authority, owner.participant, owner.devicePubkey,
            RoomRoute.INTERNET, listOf("wss://fixture.invalid/"))
        val store = Store(); val receiverStore = Store(); var vault = EpochVault(receiverStore)
        vault.initialise(room.roomId, binding.authority, secret, 0)
        val relay = FakeRelay()
        var keeper = session(room, owner, relay, authority = binding.authority, epochGate = { event, notice ->
            assertNotNull(vault.follow(room.roomId, notice, event.id, 0)); EpochGateResult.COMMITTED
        })
        val peer = session(room, member, relay, authority = binding.authority, epochGate = { _, _ -> EpochGateResult.COMMITTED })
        var journal = NativeKeeperJournal.create(store, binding, creation, owner.credential) { 0 }
        try {
            keeper.join(); peer.join(); runCurrent(); journal.select()
            assertNotNull(journal.answerEpoch(encodeEpochRequest(room.roomId, binding.authority, room.roomKey,
                member.deviceSecretKey, member.credential, 0), RekeyLane.INTERNET))
            journal.approve(member.participant)
            val original = journal.prepareRekey(listOf(owner.credential, member.credential)).single()
            val send = assertNotNull(journal.reservePending(original.id, RekeyLane.INTERNET))
            relay.publish(original); runCurrent(); journal.offered(send)
            assertEquals(original.id, vault.get(room.roomId)!!.activationCause)
            journal.close(); keeper.leave(); runCurrent()
            // Replace both actual receiver owners. The peer session stays alive and never rejoins.
            vault = EpochVault(receiverStore)
            val committed = vault.get(room.roomId)!!
            keeper = session(room, owner, relay, authority = binding.authority,
                initialEpoch = deriveEpoch(RoomEpoch(committed.currentEpoch, committed.currentSecret)),
                epochGate = { _, _ -> error("A cold owner already at the successor must not invent another receiver commit") })
            keeper.join(); runCurrent()
            journal = NativeKeeperJournal.open(store, binding) { 0 }
            assertTrue(journal.snapshot().suspended); assertEquals(listOf(original), journal.snapshot().pending)
            journal.select()
            // Legacy and mismatched causes cannot be substituted even when the live key agrees.
            val bytes = receiverStore.bytes!!.clone()
            val root = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
            for (cause in listOf(JsonNull, JsonPrimitive("11".repeat(32)))) {
                receiverStore.bytes = JsonObject(root + ("rooms" to JsonArray(root.getValue("rooms").jsonArray.map {
                    JsonObject(it.jsonObject + ("activationCause" to cause))
                }))).toString().toByteArray()
                assertFails { journal.completePending(vault, keeper) }
                assertEquals(listOf(original), journal.snapshot().pending)
            }
            receiverStore.bytes = bytes
            assertTrue(journal.completePending(vault, keeper)); assertEquals(1, journal.epoch().epoch)
            keeper.sendChat("New keeper session at the committed epoch"); runCurrent()
            peer.sendChat("Same member answers after keeper recovery"); runCurrent()
            assertEquals(2, keeper.chat.value.size); assertEquals(2, peer.chat.value.size)
            println("NATIVE_KEEPER_MEASUREMENT " + buildJsonObject {
                put("case", "source-and-actual-session-reopen"); put("noticeId", original.id)
                put("sourceEpochAfter", journal.epoch().epoch); put("receiverCause", committed.activationCause)
                put("memberRejoined", false); put("freshRowsEach", peer.chat.value.size); put("processDeath", false)
            })
        } finally { journal.close(); keeper.leave(); peer.leave(); secret.fill(0) }
    }

    private fun schemaFour(store: Store) {
        val root = Json.parseToJsonElement(requireNotNull(store.bytes).decodeToString()).jsonObject
        store.bytes = JsonObject(root - "retirements" - "legacyRetirementSlots" + ("v" to JsonPrimitive(4))).toString().toByteArray()
    }

    @Test fun retirementOriginalAndLifetimeAttemptsSurviveCompletionAndColdReopenOnEveryRoute() = runTest {
        for (route in RoomRoute.entries) {
            val r = Rig(route); val receiverStore = Store(); val vault = EpochVault(receiverStore)
            vault.initialise(r.room.roomId, r.binding.authority, r.secret, r.at)
            val relay = FakeRelay(); val live = session(r.room, r.owner, relay, authority = r.binding.authority)
            val peer = session(r.room, r.member, relay, authority = r.binding.authority)
            var journal = r.create()
            try {
                live.join(); peer.join(); runCurrent(); journal.select()
                journal.answerEpoch(r.epochRequest(), if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET)
                journal.approve(r.member.participant)
                val original = journal.prepareRetirement()
                val lanes = RekeyLane.entries.filter(r.binding::permits)
                lanes.forEach { lane -> val send = assertNotNull(journal.reservePending(original.id, lane)); journal.offered(send) }
                assertTrue(journal.completePending(vault, live))
                assertEquals(listOf(original.id), journal.snapshot().retirementOriginals)
                assertTrue(journal.unknownParticipants().isEmpty())
                assertFails { journal.approve(r.member.participant) }
                live.sendChat("Owner after retirement"); peer.sendChat("Approved member after retirement"); runCurrent()
                assertEquals(2, live.chat.value.size); assertEquals(2, peer.chat.value.size)
                for (attempt in 2..8) {
                    journal.close(); r.at += 62 * 60 + 1; journal = r.open(); journal.select()
                    assertEquals(KeeperPhase.RETIRED, journal.verifyReceiver(vault, live))
                    lanes.forEach { lane ->
                        val send = assertNotNull(journal.reserveRetirement(original.id, lane))
                        assertEquals(original, send.event); assertEquals(attempt, send.attempt)
                        assertTrue(send.archived); assertTrue(journal.canHandoff(send))
                        journal.offered(send); assertFalse(journal.canHandoff(send))
                    }
                }
                journal.close(); r.at += 62 * 60 + 1; journal = r.open(); journal.select()
                val before = r.store.bytes!!.clone()
                lanes.forEach { assertNull(journal.reserveRetirement(original.id, it)) }
                assertContentEquals(before, r.store.bytes)
                assertEquals(0, journal.snapshot().missingRetirementSlots)
            } finally { journal.close(); live.leave(); peer.leave(); r.secret.fill(0); r.invitation.bearer.fill(0) }
        }
    }

    @Test fun oldSchemaActiveAndPendingRetirementKeepExactBytesUntilAnAuthorisedWrite() = runTest {
        val active = Rig()
        active.create().close(); schemaFour(active.store)
        val bytes = active.store.bytes!!.clone()
        active.open().use { source ->
            assertEquals(0, source.snapshot().missingRetirementSlots)
            source.select(); assertContentEquals(bytes, active.store.bytes)
            assertNotNull(source.reserveWelcome())
        }
        val upgraded = Json.parseToJsonElement(active.store.bytes!!.decodeToString()).jsonObject
        assertEquals(5, upgraded.getValue("v").jsonPrimitive.int)
        val r = Rig(); val vault = EpochVault(Store()); vault.initialise(r.room.roomId, r.binding.authority, r.secret, r.at)
        val live = session(r.room, r.owner, FakeRelay(), authority = r.binding.authority)
        var source = r.create()
        try {
            live.join(); runCurrent(); source.select()
            val original = source.prepareRetirement()
            val reserved = assertNotNull(source.reservePending(original.id, RekeyLane.NEARBY))
            source.offered(reserved); source.close(); schemaFour(r.store)
            val oldBytes = r.store.bytes!!.clone(); source = r.open(); source.select()
            assertContentEquals(oldBytes, r.store.bytes)
            assertEquals(0, source.snapshot().missingRetirementSlots)
            assertEquals(listOf(original), source.snapshot().pending)
            assertTrue(source.completePending(vault, live))
            source.close(); source = r.open(); source.select()
            val retry = assertNotNull(source.reserveRetirement(original.id, RekeyLane.NEARBY))
            assertEquals(2, retry.attempt); assertEquals(original, retry.event)
        } finally { source.close(); live.leave(); r.secret.fill(0) }
    }

    @Test fun completedSchemaFourRetirementPreservesMissingHistoryAndCannotInventAnOriginal() = runTest {
        val r = Rig(); val vault = EpochVault(Store()); vault.initialise(r.room.roomId, r.binding.authority, r.secret, r.at)
        val live = session(r.room, r.owner, FakeRelay(), authority = r.binding.authority)
        var source = r.create()
        try {
            live.join(); runCurrent(); source.select()
            val original = source.prepareRetirement()
            source.offered(assertNotNull(source.reservePending(original.id, RekeyLane.NEARBY)))
            assertTrue(source.completePending(vault, live)); source.close(); schemaFour(r.store)
            val oldBytes = r.store.bytes!!.clone(); source = r.open(); source.select()
            assertEquals(KeeperPhase.RETIRED, source.verifyReceiver(vault, live))
            assertContentEquals(oldBytes, r.store.bytes)
            assertEquals(1, source.snapshot().missingRetirementSlots)
            assertTrue(source.snapshot().retirementOriginals.isEmpty())
            assertNull(source.reserveRetirement(original.id, RekeyLane.NEARBY))
            assertNotNull(source.answerEpoch(r.epochRequest(r.owner), RekeyLane.INTERNET))
            source.close(); source = r.open()
            assertEquals(1, source.snapshot().missingRetirementSlots)
            val newRoot = Json.parseToJsonElement(r.store.bytes!!.decodeToString()).jsonObject
            val oldRoot = Json.parseToJsonElement(oldBytes.decodeToString()).jsonObject
            assertEquals(oldRoot["devices"], newRoot["devices"])
            assertEquals(oldRoot["secret"], newRoot["secret"])
            assertEquals(oldRoot["cause"], newRoot["cause"])
            assertTrue(oldRoot.getValue("spends").jsonArray.all { it in newRoot.getValue("spends").jsonArray })
        } finally { source.close(); live.leave(); r.secret.fill(0) }
    }

    @Test fun retirementPreflightRefusesForeignStaleAndWithdrawnProposalsWithoutAWrite() {
        val r = Rig(); val foreign = Rig()
        r.create().use { source -> foreign.create().use { other ->
            source.select(); other.select()
            val proposal = source.preflightRetirement(); val otherProposal = other.preflightRetirement()
            val before = r.store.bytes!!.clone()
            assertFails { source.prepareRetirement(otherProposal) }; assertContentEquals(before, r.store.bytes)
            assertNotNull(source.reserveWelcome())
            val changed = r.store.bytes!!.clone()
            assertFails { source.prepareRetirement(proposal) }; assertContentEquals(changed, r.store.bytes)
            val withdrawn = source.preflightRetirement(); source.suspendExports()
            assertFails { source.prepareRetirement(withdrawn) }; assertContentEquals(changed, r.store.bytes)
            assertFalse(source.persistenceFailed())
        } }
    }

    @Test fun ambiguousRetirementCompletionReopensExactOriginalCountersAndStrictlyValidatesArchive() = runTest {
        val r = Rig(); val vault = EpochVault(Store()); vault.initialise(r.room.roomId, r.binding.authority, r.secret, r.at)
        val live = session(r.room, r.owner, FakeRelay(), authority = r.binding.authority)
        var source = r.create()
        try {
            live.join(); runCurrent(); source.select(); val original = source.prepareRetirement()
            source.offered(assertNotNull(source.reservePending(original.id, RekeyLane.NEARBY)))
            r.store.ambiguous = true
            assertFails { source.completePending(vault, live) }; assertTrue(source.persistenceFailed())
            source.close(); r.store.ambiguous = false; source = r.open(); source.select()
            assertEquals(listOf(original.id), source.snapshot().retirementOriginals)
            val second = assertNotNull(source.reserveRetirement(original.id, RekeyLane.NEARBY))
            assertEquals(2, second.attempt); assertEquals(original, second.event)
            assertTrue(source.canHandoff(second), "Historical offer does not acknowledge a new reserved attempt")
            val reservedBytes = r.store.bytes!!.clone(); r.at--
            assertFalse(source.canHandoff(second)); assertFails { source.reserveRetirement(original.id, RekeyLane.NEARBY) }
            assertContentEquals(reservedBytes, r.store.bytes); r.at++
            source.suspendExports(); source.offered(second); assertContentEquals(reservedBytes, r.store.bytes)
            source.close()
            val root = Json.parseToJsonElement(reservedBytes.decodeToString()).jsonObject
            val kept = root.getValue("retirements").jsonArray.single().jsonObject
            val invalid = listOf(
                JsonObject(kept + ("invitation" to JsonPrimitive("ab".repeat(32)))),
                JsonObject(kept + ("epoch" to JsonPrimitive(1))),
                JsonObject(kept + ("extra" to JsonPrimitive(true))),
                JsonObject(kept + ("attempts" to buildJsonObject { put("NEARBY:${original.id}", 9) })),
                JsonObject(kept + ("offered" to buildJsonObject { put("NEARBY:${original.id}", 3) })),
                JsonObject(kept + ("offered" to buildJsonObject { })),
                JsonObject(kept + ("attempts" to buildJsonObject { put("NEARBY:${original.id}:extra", 2) }))
            )
            for (bad in invalid) {
                r.store.bytes = JsonObject(root + ("retirements" to JsonArray(listOf(bad)))).toString().toByteArray()
                val corrupted = r.store.bytes!!.clone()
                assertFails { r.open() }; assertContentEquals(corrupted, r.store.bytes)
            }
            r.store.bytes = JsonObject(root + ("retirements" to JsonArray(List(17) { kept }))).toString().toByteArray()
            assertFails { r.open() }
            r.store.bytes = reservedBytes; source = r.open()
        } finally { source.close(); live.leave(); r.secret.fill(0) }
    }

    @Test fun expiredArchivedRetirementCannotReserveOrAcknowledgeAnotherOffer() = runTest {
        val r = Rig(ends = 1100); val vault = EpochVault(Store())
        vault.initialise(r.room.roomId, r.binding.authority, r.secret, r.at)
        val live = session(r.room, r.owner, FakeRelay(), authority = r.binding.authority)
        var source = r.create()
        try {
            live.join(); runCurrent(); source.select(); val original = source.prepareRetirement()
            source.offered(assertNotNull(source.reservePending(original.id, RekeyLane.NEARBY)))
            assertTrue(source.completePending(vault, live))
            val reserved = assertNotNull(source.reserveRetirement(original.id, RekeyLane.NEARBY))
            r.at = 1100
            val before = r.store.bytes!!.clone()
            assertFalse(source.canHandoff(reserved)); source.offered(reserved)
            assertNull(source.reserveRetirement(original.id, RekeyLane.NEARBY))
            assertContentEquals(before, r.store.bytes)
            source.close(); source = r.open(); source.select()
            assertNull(source.reserveRetirement(original.id, RekeyLane.INTERNET))
            assertContentEquals(before, r.store.bytes)
        } finally { source.close(); live.leave(); r.secret.fill(0) }
    }

    @Test fun closureCompletesOnlyAgainstTheActualTerminalCauseAndSuccessorClosedSession() = runTest {
        val creation = NativeKeeperCreation.fresh(0); val secret = creation.roomSecret(); val room = deriveRoom(secret)
        val owner = Fixtures.primary(room, 5, 6)
        val binding = NativeKeeperBinding(room.roomId, creation.authority, owner.participant, owner.devicePubkey,
            RoomRoute.INTERNET, listOf("wss://fixture.invalid/"))
        val store = Store(); val vault = EpochVault(Store()); vault.initialise(room.roomId, binding.authority, secret, 0)
        val relay = FakeRelay()
        val receiver = session(room, owner, relay, authority = binding.authority, epochGate = { event, notice ->
            vault.terminal(room.roomId, 0, notice, event.id, currentTime / 1000); EpochGateResult.COMMITTED
        })
        var journal = NativeKeeperJournal.create(store, binding, creation, owner.credential) { currentTime / 1000 }
        try {
            receiver.join(); runCurrent(); journal.select()
            val events = journal.prepareRekey(emptyList(), closed = true)
            events.forEach { original ->
                val send = assertNotNull(journal.reservePending(original.id, RekeyLane.INTERNET))
                relay.publish(send.event); journal.offered(send); runCurrent()
            }
            assertEquals(RoomEpochState.Closed(1), receiver.epochState.value)
            journal.close(); schemaFour(store)
            val oldPending = store.bytes!!.clone()
            journal = NativeKeeperJournal.open(store, binding) { currentTime / 1000 }; journal.select()
            assertContentEquals(oldPending, store.bytes)
            assertEquals(1, journal.snapshot().missingRetirementSlots)
            assertTrue(journal.completePending(vault, receiver)); journal.close()
            journal = NativeKeeperJournal.open(store, binding) { currentTime / 1000 }; journal.select()
            assertEquals(KeeperPhase.CLOSED, journal.snapshot().phase); assertTrue(journal.snapshot().pending.isEmpty())
            val retirement = events.single { it.kind == KIND_INVITATION_RETIREMENT }
            assertEquals(listOf(retirement.id), journal.snapshot().retirementOriginals)
            val retry = assertNotNull(journal.reserveRetirement(retirement.id, RekeyLane.INTERNET))
            assertEquals(retirement, retry.event); assertEquals(2, retry.attempt)
            assertFails { journal.prepareRekey(listOf(owner.credential)) }
            journal.close(); schemaFour(store)
            val completedLegacy = store.bytes!!.clone()
            journal = NativeKeeperJournal.open(store, binding) { currentTime / 1000 }; journal.select()
            assertEquals(KeeperPhase.CLOSED, journal.verifyReceiver(vault))
            assertEquals(2, journal.snapshot().missingRetirementSlots)
            assertTrue(journal.snapshot().retirementOriginals.isEmpty())
            assertNull(journal.reserveRetirement(retirement.id, RekeyLane.INTERNET))
            assertContentEquals(completedLegacy, store.bytes)
        } finally { journal.close(); receiver.leave(); secret.fill(0) }
    }

    @Test fun aNoticePastItsEndIsNotOwedAndANearbyOnlyRoomOwesTheRelaysNothing() {
        val r = Rig(ends = 5_000L)
        r.create().use { journal -> journal.select(); journal.prepareRekey(emptyList(), closed = true) }
        r.open().use { journal ->
            val owed = journal.owedToRelays()
            assertTrue(owed.ended); assertEquals(listOf(KIND_INVITATION_RETIREMENT, KIND_ROOM_REKEY), owed.notices.map { it.kind })
        }
        r.at = 5_000L
        r.open().use { journal -> assertEquals(emptyList(), journal.owedToRelays().notices.filter { it.kind == KIND_INVITATION_RETIREMENT }) }
        val nearby = Rig(RoomRoute.NEARBY)
        nearby.create().use { journal -> journal.select(); journal.prepareRekey(emptyList(), closed = true) }
        nearby.open().use { journal -> assertEquals(emptyList(), journal.owedToRelays().notices) }
    }
}
