package dev.forgesworn.kithmoot.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.relay.LinkConsent
import dev.forgesworn.kithmoot.relay.LinkConsentState
import dev.forgesworn.kithmoot.relay.LinkJsonRequest
import dev.forgesworn.kithmoot.session.ChatAttachment
import dev.forgesworn.kithmoot.session.GroupFileSource
import dev.forgesworn.kithmoot.session.deleteBothyAttachment
import dev.forgesworn.kithmoot.session.fetchBothyAttachment
import dev.forgesworn.kithmoot.session.fetchFileAttachment
import dev.forgesworn.kithmoot.session.sealMedia
import dev.forgesworn.kithmoot.session.uploadBothyAttachment
import java.io.File
import java.util.UUID
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Requires the same disposable Bothy fixture as [VmlsBoxLabTest]. */
@RunWith(AndroidJUnit4::class)
class PrivateBothyFileLabTest {
    @Test fun encryptedAttachmentRoundTripsAndIsRemovedOverTheFullPair() = runBlocking<Unit> {
        val arguments = InstrumentationRegistry.getArguments()
        val control = arguments.getString("fixture_control")?.removeSuffix("/")
        assumeTrue("Run with a disposable Bothy fixture", control != null)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KithMootApplication
        val lab = VmlsLab(app, checkNotNull(control), arguments.getString("persona") ?: "alice")
        fun now() = System.currentTimeMillis() / 1000
        lab.pair(now())
        val room = "fa".repeat(32)
        val link = app.linkEngine
        val consent = LinkConsent(lab.keeper.pubkey, room, lab.node.toHex(), lab.routeId,
            lab.server, listOf("wss://fixture.invalid"), LinkConsentState.ACTIVE)
        val vault = PrivateBothyFileVault(MemoryRoomStorage())
        val scope = PrivateBothyFileVault.Scope(consent)
        val permission = vault.allow(scope, now() + 300)
        val content = "Paired Bothy receipt ${UUID.randomUUID()}"
        val sealed = sealMedia(content.encodeToByteArray(), "example.txt", "text/plain")
        val destination = File(app.cacheDir, "bothy-opened-${UUID.randomUUID()}")
        val forbiddenHttp = OkHttpClient.Builder().addInterceptor { error("A private URL reached ordinary HTTP") }.build()
        fun paired() = link.privateInboxRouteCurrent(lab.server, lab.routeId)
        try {
            val url = uploadBothyAttachment(sealed.hash, sealed.envelope, consent, lab.keeper, permission, vault, link, ::now, ::paired)
            assertEquals("fsl://${lab.node32}/${sealed.hash}", url)
            val attachment = ChatAttachment(url, sealed.hash, sealed.key, sealed.name, sealed.type, sealed.envelope.size.toLong())
            val source = GroupFileSource { share, target, limit ->
                runBlocking { fetchBothyAttachment(share, consent, target, limit, link, ::paired) }
                true
            }
            val decrypted = fetchFileAttachment(attachment, destination, forbiddenHttp, source)
            assertEquals(content, decrypted.file.readText())
            assertEquals("example.txt", decrypted.name)
            val upload = vault.uploads(scope).single()
            assertTrue(upload.stored)
            vault.revoke(scope.account, scope.room)
            assertEquals("deleted", deleteBothyAttachment(upload, consent, lab.keeper, vault, link, ::now, ::paired))
            assertTrue(vault.uploads(scope).isEmpty())
            val gone = link.request(LinkJsonRequest(lab.routeId, "GET", "/${sealed.hash}", "", byteArrayOf(), ::paired)).await()
            assertEquals(404, gone.status)
        } finally {
            sealed.envelope.fill(0)
            destination.delete()
            link.remove(lab.routeId)
        }
    }
}
