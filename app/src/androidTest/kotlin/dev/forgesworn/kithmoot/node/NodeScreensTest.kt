package dev.forgesworn.kithmoot.node

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.NodeJoinRequest
import dev.forgesworn.kithmoot.protocol.VeilDeviceRequest
import dev.forgesworn.kithmoot.ui.room.NodeAdmissionPanel
import dev.forgesworn.kithmoot.ui.room.NodeJoinDialog
import dev.forgesworn.kithmoot.ui.room.NodeRoomPanel
import dev.forgesworn.kithmoot.ui.room.NodeVeilDialog
import dev.forgesworn.kithmoot.ui.settings.NodePage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Public synthetic states for layout/confirmation evidence, separate from
 * NodeNativeMediaTest's actual-service integration journey. */
class NodeScreensTest {
    @get:Rule val compose = createComposeRule()

    @Test fun roomLinksOpenInAndroidAndBallotPagesStayInTheBrowser() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun appHandles(host: String, path: String): Boolean {
            val link = Intent(Intent.ACTION_VIEW, Uri.parse("https://$host$path#synthetic"))
                .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
            return context.packageManager.queryIntentActivities(link, PackageManager.ResolveInfoFlags.of(
                PackageManager.MATCH_DEFAULT_ONLY.toLong(),
            )).isNotEmpty()
        }
        for (host in listOf("kithmoot.app", "kithmoot.forgesworn.dev")) {
            for (path in listOf("/j", "/j/", "/j/index.html", "/n/", "/n/index.html")) {
                assertTrue("$host$path should open KithMoot", appHandles(host, path))
            }
            for (path in listOf("/j/poll.html", "/j/poll-result.html")) {
                assertFalse("$host$path should open in a browser", appHandles(host, path))
            }
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.waitForIdle(500, 5000)
        val directory = File(instrumentation.targetContext.filesDir, "node-ui-evidence").apply { mkdirs() }
        requireNotNull(instrumentation.uiAutomation.takeScreenshot()).let { bitmap ->
            val colours = mutableSetOf<Int>()
            for (y in bitmap.height / 8 until bitmap.height * 7 / 8 step 8)
                for (x in bitmap.width / 8 until bitmap.width * 7 / 8 step 8) colours += bitmap.getPixel(x, y)
            assertTrue("UI evidence must contain rendered content", colours.size > 20)
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    private fun veilRequest(at: Long): VeilDeviceRequest {
        val room = "37".repeat(32); val key = ByteArray(32) { 0x11 }
        val body = buildJsonObject {
            put("applicantPubkey", Schnorr.publicKeyHex(key)); put("audience", "wok-room:$room"); put("expiresAt", at + 120)
            put("issuedAt", at); put("nonce", "51".repeat(32)); put("type", "nostr-veil-admission-challenge"); put("version", 1)
        }
        val id = Digests.sha256("nostr-veil-admission-challenge:v1\n$body".encodeToByteArray()).toHex()
        return VeilDeviceRequest.prepare(JsonObject(body + ("id" to JsonPrimitive(id))), room, at + 300, key, at)
    }
    @Test fun veil_dialog_requires_a_pasted_proof_before_checking() {
        val view = NodeVeilView(veilRequest(System.currentTimeMillis() / 1000))
        var submitted: String? = null
        compose.setContent { MaterialTheme { NodeVeilDialog(view, { submitted = it }, { error("A current request refreshed") }, {}) } }
        compose.onNodeWithText("Veil membership").assertIsDisplayed()
        compose.onNodeWithText("Check proof").assertIsNotEnabled()
        compose.onNodeWithText("Copy signed request").performClick()
        compose.onNodeWithText("Request copied").assertIsDisplayed()
        capture("android-node-veil-membership")
        compose.onNodeWithText("Membership proof").performTextInput("synthetic proof")
        compose.onNodeWithText("Check proof").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("synthetic proof", submitted) }
    }
    @Test fun expired_veil_dialog_offers_refresh_and_cancel_at_large_text() {
        val view = NodeVeilView(veilRequest(System.currentTimeMillis() / 1000 - 180))
        var refreshed = false
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                MaterialTheme { NodeVeilDialog(view, { error("An expired proof was sent") }, { refreshed = true }, {}) }
            }
        }
        compose.onNodeWithText("Veil membership").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Get a new request").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(refreshed) }
    }
    @Test fun waiting_dialog_keeps_a_clear_title_and_cancel_action_with_large_text() {
        var stopped = false
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                MaterialTheme {
                    NodeJoinDialog(waiting = true, busy = true, host = "node.example",
                        message = "The keeper's other device is currently offline. ".repeat(16),
                        onAsk = { error("A waiting request cannot be sent again") }, onCancel = { stopped = true })
                }
            }
        }
        val title = compose.onNodeWithText("Waiting for the room host").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("Hosted on node.example.").assertIsDisplayed()
        val help = compose.onNodeWithText("Ask the host to open this room in KithMoot and look for your request.")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val stop = compose.onNodeWithText("Stop asking").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("The title, host instructions and action must occupy separate rows", title.bottom <= help.top && help.bottom <= stop.top)
        compose.onNodeWithText("Stop asking").performClick()
        compose.runOnIdle { assertTrue(stopped) }
    }
    @Test fun pairedStatusAndLocalUnpairNeedExplicitConfirmation() {
        var unpaired = 0
        val pair = NodePair("https://node.example", "1".repeat(64), "2".repeat(64))
        val view = NodeSettingsView(account = pair.owner, pair = pair,
            status = NodeStatus("0.1.0-rc.1", true, true, 1, 2, 0, true, true, 1048576))
        compose.setContent { MaterialTheme { Surface { Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("Your KithMoot node", style = MaterialTheme.typography.headlineSmall)
            NodePage(view, {}, { unpaired++ }, {}, {})
        } } } }
        compose.onNodeWithText("Ready").assertIsDisplayed()
        compose.onNodeWithText("1 rooms · 2 devices · 0 pending closures").assertIsDisplayed()
        capture("android-node-settings")
        compose.onNodeWithText("Unpair on this device").performScrollTo().performClick()
        assertEquals(0, unpaired)
        capture("android-node-unpair-confirmation")
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, unpaired)
        compose.onNodeWithText("Unpair on this device").performScrollTo().performClick()
        compose.onNodeWithText("Unpair").performClick()
        assertEquals(1, unpaired)
    }
    @Test fun keeperAdmissionRemovalAndClosureAreExplicit() {
        val answers = mutableListOf<Pair<String, Boolean>>()
        val removed = mutableListOf<String>()
        var closes = 0
        val request = NodeJoinRequest("a".repeat(64), "b".repeat(64), "c".repeat(64), JsonObject(emptyMap()), "Guest", 1900000600)
        val view = NodeHostedRoomView("node.example", true, members = listOf("d".repeat(64) to "Admitted guest"), requests = listOf(request))
        compose.setContent { MaterialTheme { Surface { Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("Room details", style = MaterialTheme.typography.headlineSmall)
            NodeAdmissionPanel(view, onAnswer = { id, allow -> answers += id to allow }, introductionHints = mapOf(request.id to true))
            NodeRoomPanel(view, { removed += it }, { closes++ })
        } } } }
        compose.onNodeWithText("Hosted on").assertIsDisplayed()
        capture("android-node-hosted-room")
        compose.onNodeWithText("Admit").performClick()
        assertEquals(listOf(request.id to true), answers)
        compose.onNodeWithText("Remove").performClick()
        assertTrue(removed.isEmpty())
        capture("android-node-removal-confirmation")
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(removed.isEmpty())
        compose.onNodeWithText("Remove").performClick()
        compose.onAllNodesWithText("Remove").onLast().performClick()
        assertEquals(listOf("d".repeat(64)), removed)
        compose.onNodeWithText("Close room and delete everything").performScrollTo().performClick()
        assertEquals(0, closes)
        capture("android-node-close-confirmation")
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, closes)
        compose.onNodeWithText("Close room and delete everything").performScrollTo().performClick()
        compose.onNodeWithText("Close and delete").performClick()
        assertEquals(1, closes)
    }
}
