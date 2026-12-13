package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.account.*
import dev.forgesworn.kithmoot.crypto.*
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.vmls.LeafBinding
import java.io.File
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient

/** Opt-in local socket exchange with the web client and Bothy's lab door.
 * The lab forwards sockets to the selected door. Signers, storage and
 * the coordination witness are disposable test implementations. */
class VmlsKeeperInboxLabTest {
    @Test fun receiveWebDeletionAndReplyOverThePrivateDoor() = runBlocking<Unit> {
        val dir = System.getenv("VMLS_INBOX_LAB")?.let { File(it) } ?: return@runBlocking
        val port = requireNotNull(System.getenv("VMLS_INBOX_PORT")).toInt()
        require(port in 1024..65535)
        val client = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false).build()
        try {
            val root = LocalSigner(ByteArray(32) { 1 })
            val keeper = LocalSigner(ByteArray(32) { 4 })
            val sockets = OkHttpRelaySockets(client)
            val box = System.getenv("VMLS_INBOX_NODE") ?: "11".repeat(32)
            require(box.matches(Regex("[a-f0-9]{64}")))
            val route = VmlsBoxRoute(keeper.pubkey, box, "keeper-lab", "Synthetic local box")
            val url = LinkRelayAddress.canonicalForNode(route.box)
            val allowed = { address: String, routeId: String -> address == url && routeId == route.routeId }
            val open = { address: String, routeId: String, listener: RelaySocketListener, current: () -> Boolean ->
                check(allowed(address, routeId) && current())
                sockets.open("ws://127.0.0.1:$port/events", listener)
            }
            val clock = { System.currentTimeMillis() / 1000 }
            val at = clock()
            val known = LeafBinding.verifyPersonCredential(NostrEvent.fromJson(
                Json.parseToJsonElement(dir.resolve("credential.json").readText())), at, root.pubkey)
            val reader = VmlsPrivateInboxReader(open)
            val filter = Filter(kinds = listOf(1059), tags = mapOf("#p" to listOf(keeper.pubkey)),
                since = at - 9 * 86400, until = at, limit = 64)
            val received = assertNotNull(reader.page(route, keeper, filter) { true })
            assertEquals(2, received.size)
            val signed = received.mapNotNull { event ->
                VmlsCredentialSync.open(event, keeper, known, clock()) { true }
            }.single()
            assertEquals("device revoked", signed.content)
            assertEquals(listOf(listOf("e", known.id)), signed.tags)

            val witness = FakeWitnessServer(Digests.sha256("inbox-lab-witness".toByteArray()))
            val stores = MemoryCoordinatedStores()
            val verifier = FakeVaultWitness()
            fun reopen() = MlsVault.coordinated(VaultCoordination(stores,
                WitnessChannels { _, _, _ -> witness.channel }, verifier), now = clock)
            val vault = reopen()
            // Check through the keeper's normal consent, page budget and vault
            // promotion path. A direct signature check alone cannot prove this.
            val keeperCtx = vault.context("inbox-lab", keeper.pubkey)
            val keeperGenesis = assertIs<VaultResult.Ok<CoordinationGenesis>>(vault.beginCoordination(keeper.pubkey,
                Digests.sha256("inbox-lab-keeper".toByteArray()), witness.key)).value
            witness.enrol(keeperGenesis.subject, keeperGenesis.initialDigest)
            assertEquals(CoordinationStatus.Active, vault.coordinationStatus(keeper.pubkey, check = true))
            assertIs<VaultResult.Ok<EnrolledDevice>>(vault.enrol(keeperCtx, keeper, at + 86400))
            val before = (vault.engineIdentity(keeperCtx) as VaultResult.Ok).value
            assertTrue(before.revoked.isEmpty())
            val channel = VmlsRevocationChannel(vault, { _, _ -> error("Unexpected public carrier") },
                { error("Unexpected directory request") }, { true }, clock)
            val consent = VmlsPrivateInboxConsent(route) { allowed(url, route.routeId) }
            // A request from the verified sender enters the pending queue.
            // It cannot change the engine policy or bypass the shared page rate.
            val urgent = channel.pollPrivate(keeperCtx, keeper, consent, VmlsInboxMode.LATEST, reader) { request ->
                request.sender == known.identity && request.keeper == keeper.pubkey &&
                    request.device == known.device && request.boxes == listOf(box) &&
                    request.sessions == listOf("d1".repeat(32))
            }
            assertTrue(urgent.complete && !urgent.limited)
            assertEquals(RevocationDecision.PENDING, urgent.book.inbox.values.single().decision)
            assertEquals(before, (vault.engineIdentity(keeperCtx) as VaultResult.Ok).value)
            assertFalse(channel.observePrivately(keeperCtx, keeper, consent, reader, known))
            val remaining = urgent.book.nextPollAt - clock()
            assertTrue(remaining in 1L..60L)
            kotlinx.coroutines.delay(remaining * 1000L)
            assertTrue(channel.observePrivately(keeperCtx, keeper, consent, reader, known))
            val expected = before.copy(revoked = setOf(known.id))
            assertEquals(expected, (vault.engineIdentity(keeperCtx) as VaultResult.Ok).value)
            val reopened = reopen()
            assertEquals(CoordinationStatus.Active, reopened.coordinationStatus(keeper.pubkey, check = true))
            val next = reopened.context("inbox-lab", keeper.pubkey)
            assertEquals(expected, (reopened.engineIdentity(next) as VaultResult.Ok).value)
            val journal = assertNotNull((reopened.revocationRequests(next) as VaultResult.Ok).value)
            assertEquals(RevocationDecision.PENDING, RevocationBook.decode(journal).inbox.values.single().decision)

            // Keep the sender's device independent of the keeper's policy.
            val ctx = vault.context("inbox-lab", root.pubkey)
            val genesis = assertIs<VaultResult.Ok<CoordinationGenesis>>(vault.beginCoordination(root.pubkey,
                Digests.sha256("inbox-lab-subject".toByteArray()), witness.key)).value
            witness.enrol(genesis.subject, genesis.initialDigest)
            assertEquals(CoordinationStatus.Active, vault.coordinationStatus(root.pubkey, check = true))
            val device = assertIs<VaultResult.Ok<EnrolledDevice>>(vault.enrol(ctx, root, at + 86400)).value.device
            assertTrue((vault.engineIdentity(ctx) as VaultResult.Ok).value.revoked.isEmpty())
            suspend fun permission(status: String, time: Long) = keeper.sign(24242, time, listOf(
                listOf("t", "keeper-inbox-deposit"), listOf("server", url), listOf("device", device),
                listOf("grant", "02".repeat(16)), listOf("expiration", (at + 3600).toString()),
                listOf("status", status)), "")
            val active = permission("active", at)
            val revoked = permission("revoked", at + 1)
            val installer = VmlsKeeperPermissionPublisher(open, routeAllowed = allowed)
            assertTrue(installer.publish(route, keeper, active.toCompactJson()) { true })
            val reply = root.sign(5, clock(), listOf(listOf("e", known.id)), "")
            val wrap = VmlsCredentialSync.seal(root, keeper.pubkey, known, reply, clock()) { true }
            val destination = VmlsPrivateRequestDestination(route.routeId, url, route.box,
                keeper.pubkey, active.id, device)
            val publisher = VmlsPrivateInboxPublisher(open, routeAllowed = allowed)
            suspend fun deposit() = VmlsCredentialSync.deposit(ctx, vault, destination, active,
                KeeperInboxConsentPrompt { ConsentDecision.Approve }, wrap, publisher) { true }
            assertTrue(deposit())
            assertTrue(installer.publish(route, keeper, revoked.toCompactJson()) { true })
            assertFalse(deposit())
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
