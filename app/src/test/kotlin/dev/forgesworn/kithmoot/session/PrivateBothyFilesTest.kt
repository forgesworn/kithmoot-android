package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.board.boardChatFile
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.relay.LinkConsent
import dev.forgesworn.kithmoot.relay.LinkConsentState
import dev.forgesworn.kithmoot.relay.LinkJsonResponse
import dev.forgesworn.kithmoot.relay.LinkJsonTransport
import dev.forgesworn.kithmoot.relay.LinkPathState
import dev.forgesworn.kithmoot.relay.LinkRelayAddress
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.storage.PrivateBothyFileVault
import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.Base64
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrivateBothyFilesTest {
    private val identity = "da".repeat(32)
    private val nodeKey = "04".repeat(32)
    private val address = LinkRelayAddress.canonicalForNode(nodeKey)
    private val node = address.removePrefix("ws://").removeSuffix("/events")
    private val body = ByteArray(80) { it.toByte() }
    private val hash = Digests.sha256(body).toHex()
    private val key = "ab".repeat(32)
    private val attachment = ChatAttachment("fsl://$node/$hash", hash, key, size = body.size.toLong())
    private val consent = LinkConsent(identity, "bc".repeat(32), nodeKey, "paired-route",
        address, listOf("wss://relay.example"), LinkConsentState.ACTIVE)
    private val path = LinkPathState("relay", null, null, "test")

    @Test fun privateChatAndBoardReferencesUseTheSameCanonicalHash() {
        assertEquals(attachment, parseAttachment(attachment.toJson()))
        assertEquals(AttachmentPresentation.FILE, attachmentPresentation(attachment.copy(type = "image/png")))
        assertNull(parseAttachment(attachment.copy(url = attachment.url + "?x").toJson()))
        assertNull(parseAttachment(attachment.copy(sha256 = "bb".repeat(32)).toJson()))
        assertNull(parseAttachment(attachment.copy(url = attachment.url.replace(node, node.uppercase())).toJson()))
        fun card(vararg servers: String) = buildJsonObject {
            put("hash", hash)
            put("key", key)
            put("encryptedSize", body.size)
            put("servers", buildJsonArray { servers.forEach { add(it) } })
        }
        val server = "fsl://$node/"
        assertEquals(attachment, assertNotNull(boardChatFile(card(server), null)).first)
        assertNull(boardChatFile(card(server, server), null))
        assertNull(boardChatFile(card(server), emptyList()))
    }

    @Test fun onlyTheSelectedPairCanReadAndItsReplyMustMatch() = runTest {
        val target = File.createTempFile("bothy-reader", ".part")
        try {
            var calls = 0
            var allowed = true
            var sent = body.copyOf()
            var revoke = false
            val link = LinkJsonTransport { request ->
                calls++
                assertEquals("paired-route", request.routeId)
                assertEquals("GET", request.method)
                assertEquals("/$hash", request.path)
                assertEquals("", request.authorization)
                assertTrue(request.body.isEmpty() && request.stillAllowed())
                if (revoke) allowed = false
                CompletableFuture.completedFuture(LinkJsonResponse(200, sent, path))
            }
            fun current() = allowed
            assertFails { fetchBothyAttachment(attachment, consent.copy(state = LinkConsentState.WITHDRAWING), target, 100, link, ::current) }
            assertFails { fetchBothyAttachment(attachment, consent.copy(bothyNodeId = "ff".repeat(32)), target, 100, link, ::current) }
            assertFails { fetchBothyAttachment(attachment, consent, target, 79, link, ::current) }
            assertEquals(0, calls)
            fetchBothyAttachment(attachment, consent, target, 100, link, ::current)
            assertContentEquals(body, target.readBytes())
            assertTrue(sent.all { it == 0.toByte() })
            target.writeBytes(byteArrayOf())
            sent = ByteArray(80) { 42 }
            assertFails { fetchBothyAttachment(attachment, consent, target, 100, link, ::current) }
            assertEquals(0L, target.length())
            sent = body.copyOf()
            revoke = true
            assertFails { fetchBothyAttachment(attachment, consent, target, 100, link, ::current) }
            assertEquals(0L, target.length())
            assertTrue(sent.all { it == 0.toByte() })
            assertEquals(3, calls)
        } finally {
            target.delete()
        }
    }

    @Test fun signedUploadIsJournalledBeforeDispatchAndUnknownOutcomesSurviveReopen() = runTest {
        val signer = LocalSigner(ByteArray(32).apply { this[31] = 1 })
        val consent = consent.copy(accountPubkey = signer.pubkey)
        val storage = MemoryStorage()
        val vault = PrivateBothyFileVault(storage)
        val scope = PrivateBothyFileVault.Scope(consent)
        val ticket = vault.allow(scope, 1030)
        val second = ByteArray(80) { 5 }
        val secondHash = Digests.sha256(second).toHex()
        var expectedHash = hash
        var available = true
        val link = LinkJsonTransport { request ->
            assertEquals("PUT", request.method)
            assertEquals("/upload", request.path)
            assertEquals(consent.routeId, request.routeId)
            assertTrue(request.stillAllowed())
            val intent = PrivateBothyFileVault(storage).uploads(scope).single { it.hash == expectedHash }
            assertTrue(!intent.stored)
            val signed = decodeAuth(request.authorization)
            assertTrue(Events.verify(signed))
            assertEquals(signer.pubkey, signed.pubkey)
            assertEquals(24242, signed.kind)
            assertEquals(999L, signed.createdAt)
            assertEquals(listOf(listOf("t", "upload"), listOf("expiration", "1030"), listOf("server", node),
                listOf("x", expectedHash)), signed.tags)
            assertEquals("Upload blob $expectedHash", signed.content)
            assertEquals(expectedHash, Digests.sha256(request.body).toHex())
            if (available) CompletableFuture.completedFuture(LinkJsonResponse(201,
                """{"sha256":"$expectedHash","size":80,"url":"https://ignored.invalid/"}""".encodeToByteArray(), path))
            else CompletableFuture.failedFuture(IllegalStateException("lost response"))
        }
        assertEquals(attachment.url, uploadBothyAttachment(hash, body, consent, signer, ticket, vault, link, { 1000 }) { true })
        assertTrue(PrivateBothyFileVault(storage).uploads(scope).single().stored)
        expectedHash = secondHash
        available = false
        assertFails { uploadBothyAttachment(secondHash, second, consent, signer, ticket, vault, link, { 1000 }) { true } }
        val reopened = PrivateBothyFileVault(storage)
        assertTrue(!reopened.uploads(scope).single { it.hash == secondHash }.stored)
        reopened.revoke(signer.pubkey, consent.roomId)
        assertNull(vault.permission(scope, 1000))
        assertEquals(2, vault.uploads(scope).size)
        assertNull(vault.permission(scope.copy(route = "new-pair"), 1000))
    }

    @Test fun aDeleteRefusalKeepsTheReceiptAndAnAbsentReplyNeedsASecondRead() = runTest {
        val signer = LocalSigner(ByteArray(32).apply { this[31] = 1 })
        val consent = consent.copy(accountPubkey = signer.pubkey)
        val vault = PrivateBothyFileVault(MemoryStorage())
        val scope = PrivateBothyFileVault.Scope(consent)
        val ticket = vault.allow(scope, 1030)
        val upload = vault.intent(ticket, hash, 1000)
        var readStatus = 403
        var calls = 0
        val link = LinkJsonTransport { request ->
            calls++
            assertEquals("/$hash", request.path)
            assertEquals(consent.routeId, request.routeId)
            if (request.method == "DELETE") {
                assertEquals("delete", decodeAuth(request.authorization).tagValue("t"))
                CompletableFuture.completedFuture(LinkJsonResponse(404, byteArrayOf(), path))
            } else {
                assertEquals("GET", request.method)
                CompletableFuture.completedFuture(LinkJsonResponse(readStatus, byteArrayOf(), path))
            }
        }
        assertFails { deleteBothyAttachment(upload, consent, signer, vault, link, { 1000 }) { true } }
        assertEquals(listOf(upload), vault.uploads(scope))
        readStatus = 404
        assertEquals("absent", deleteBothyAttachment(upload, consent, signer, vault, link, { 1000 }) { true })
        assertTrue(vault.uploads(scope).isEmpty())
        assertEquals(4, calls)
    }

    private fun decodeAuth(header: String): NostrEvent {
        require(header.startsWith("Nostr "))
        return NostrEvent.fromJson(Json.parseToJsonElement(Base64.getDecoder().decode(header.removePrefix("Nostr ")).decodeToString()))
    }

    private class MemoryStorage : RoomStorage {
        private var bytes: ByteArray? = null
        override fun read() = bytes?.copyOf()
        override fun write(value: ByteArray) { bytes = value.copyOf() }
        override fun reset() { bytes = null }
    }
}
