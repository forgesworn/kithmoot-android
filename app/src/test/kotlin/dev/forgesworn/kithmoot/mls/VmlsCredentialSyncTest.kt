package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.vmls.LeafBinding
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.test.*

class VmlsCredentialSyncTest {
    @Test fun signedAndSealedIssuerBinding() = runBlocking<Unit> {
        val resource = requireNotNull(javaClass.getResourceAsStream("/vmls/credential-sync.json"))
        val suite = Json.parseToJsonElement(resource.bufferedReader().use { it.readText() }).jsonObject
        val keeper = LocalSigner(suite.getValue("testKeeperSecret").jsonPrimitive.content.hexToBytes())
        val root = LocalSigner(ByteArray(32) { 1 })
        val at = suite.getValue("now").jsonPrimitive.long
        val known = LeafBinding.verifyPersonCredential(NostrEvent.fromJson(suite.getValue("credential")), at, root.pubkey)
        val cases = suite.getValue("cases").jsonArray
        assertEquals(7, cases.size)
        for (item in cases.map { it.jsonObject }) {
            val wrap = NostrEvent.fromJson(item.getValue("event"))
            val event = VmlsCredentialSync.open(wrap, keeper, known, at) { true }
            assertEquals(item.getValue("ok").jsonPrimitive.boolean, event != null, item.getValue("name").jsonPrimitive.content)
        }
        val signed = root.sign(5, at, listOf(listOf("e", known.id)), "")
        val wrap = VmlsCredentialSync.seal(root, keeper.pubkey, known, signed, at) { true }
        assertFalse(wrap.toCompactJson().contains(known.id))
        assertEquals(signed, VmlsCredentialSync.open(wrap, keeper, known, at) { true })
        assertNull(VmlsCredentialSync.open(wrap, keeper, known, at) { false })
        assertNull(VmlsCredentialSync.open(wrap, keeper, known.copy(id = "0".repeat(64)), at) { true })
    }

    /** Synthetic client interop only. The harness requires a fresh response,
     * so a cached Gradle result cannot silently stand in for this exchange. */
    @Test fun exchangeFreshWebAndAndroidWraps() = runBlocking<Unit> {
        val dir = System.getenv("VMLS_TEST_WRAP_EXCHANGE")?.let { Path.of(it) } ?: return@runBlocking
        val resource = requireNotNull(javaClass.getResourceAsStream("/vmls/credential-sync.json"))
        val suite = Json.parseToJsonElement(resource.bufferedReader().use { it.readText() }).jsonObject
        val keeper = LocalSigner(suite.getValue("testKeeperSecret").jsonPrimitive.content.hexToBytes())
        val root = LocalSigner(ByteArray(32) { 1 })
        val at = suite.getValue("now").jsonPrimitive.long
        val known = LeafBinding.verifyPersonCredential(NostrEvent.fromJson(suite.getValue("credential")), at, root.pubkey)
        val input = dir.resolve("web.json")
        require(Files.size(input) in 1L..65536L)
        val web = NostrEvent.fromJson(Json.parseToJsonElement(Files.readAllBytes(input).decodeToString()))
        val opened = assertNotNull(VmlsCredentialSync.open(web, keeper, known, at) { true })
        assertEquals("device revoked", opened.content)
        assertEquals(at, opened.createdAt)
        val reply = root.sign(5, at - 1, listOf(listOf("e", known.id)), "")
        val android = VmlsCredentialSync.seal(root, keeper.pubkey, known, reply, at) { true }
        assertNotEquals(web.id, android.id)
        Files.write(dir.resolve("android.json"), android.toCompactJson().encodeToByteArray(), StandardOpenOption.CREATE_NEW)
    }
}
