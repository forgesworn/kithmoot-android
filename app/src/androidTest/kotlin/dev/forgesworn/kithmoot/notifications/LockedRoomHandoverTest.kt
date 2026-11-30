package dev.forgesworn.kithmoot.notifications

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.projects.ProjectTestRelay
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.protocol.encodeJoinUrl
import dev.forgesworn.kithmoot.service.BackgroundCallListenerService
import dev.forgesworn.kithmoot.session.KIND_CHAT
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import dev.forgesworn.kithmoot.session.encodeChatEvent
import dev.forgesworn.kithmoot.storage.BackgroundInboxVault
import dev.forgesworn.kithmoot.storage.SavedRoom
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LockedRoomHandoverTest {
    private val device = InstrumentationRegistry.getInstrumentation().uiAutomation
    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(device.executeShellCommand(command)).use { it.readBytes().decodeToString().trim() }

    private suspend fun await(label: String, check: () -> Boolean) {
        assertTrue(label, withTimeoutOrNull(20_000) { while (!check()) delay(100); true } == true)
    }

    @Test fun aMessageMissedOnWifiNotifiesOnMobileWhileThePhoneStaysLocked() = runBlocking {
        assumeTrue("Requires a disposable emulator with Wi-Fi and mobile data", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val app = ApplicationProvider.getApplicationContext<KithMootApplication>()
        val network = app.getSystemService(ConnectivityManager::class.java)
        fun validated(transport: Int) = network.getNetworkCapabilities(network.activeNetwork)?.let {
            it.hasTransport(transport) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } == true
        await("Start on validated Wi-Fi") { validated(NetworkCapabilities.TRANSPORT_WIFI) }
        assertTrue("Use a fresh emulator", app.savedRooms.list().isEmpty() && app.accounts.load() == null)
        device.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        val power = app.getSystemService(PowerManager::class.java)
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        ProjectTestRelay().use { relay ->
            val secret = Entropy.bytes(32)
            val room = deriveRoom(secret)
            val now = System.currentTimeMillis() / 1000
            val me = PrimaryIdentity.create(room.roomId, now + 3600, now)
            val peer = PrimaryIdentity.create(room.roomId, now + 3600, now)
            val urls = listOf(relay.url)
            val saved = SavedRoom.create(secret, me, encodeJoinUrl("https://fixture.invalid/j/", secret, urls), urls, "Handover", now, null, null)
            val inbox = BackgroundInboxVault(app, saved.id, saved.participant, saved.devicePubkey).inbox
            fun notice() = manager.activeNotifications.firstOrNull { it.tag == saved.id && it.id == MessageNotices.ID }?.notification
            val lockDisabled = shell("locksettings get-disabled") == "true"
            try {
                if (lockDisabled) shell("locksettings set-disabled false")
                app.savedRooms.save(saved)
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { BackgroundCallListenerService.start(it) }
                    await("Saved room subscribed on Wi-Fi") {
                        relay.requests.any { it["kinds"]?.jsonArray?.contains(JsonPrimitive(KIND_CHAT)) == true }
                    }
                }
                shell("input keyevent KEYCODE_SLEEP")
                await("Phone locked") { !power.isInteractive && keyguard.isKeyguardLocked }
                val event = encodeChatEvent("Message during handover", peer.participant, peer.credential,
                    room.roomId, room.roomKey, peer.deviceSecretKey, System.currentTimeMillis() / 1000)
                // Stored but missed on the old stream. Loopback keeps the old socket alive
                // across radio changes, so only a new subscription can recover this event.
                relay.events.add(event)
                shell("svc wifi disable")
                await("Mobile data became the validated default") { validated(NetworkCapabilities.TRANSPORT_CELLULAR) }
                await("Retained chat notified on the replacement connection") { notice() != null }
                assertFalse(power.isInteractive)
                assertTrue(keyguard.isKeyguardLocked)
                val alert = requireNotNull(notice())
                assertEquals("New message", alert.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
                relay.publish(event)
                // A later distinct message proves that the replay and its duplicate were both processed.
                relay.publish(encodeChatEvent("Still connected", peer.participant, peer.credential,
                    room.roomId, room.roomKey, peer.deviceSecretKey, System.currentTimeMillis() / 1000))
                await("Two unread messages, each counted once") { notice()?.number == 2 }
                assertEquals(2, inbox.state().unread.size)
            } finally {
                BackgroundCallListenerService.stop(app)
                shell("svc wifi enable")
                shell("input keyevent KEYCODE_WAKEUP")
                shell("wm dismiss-keyguard")
                if (lockDisabled) shell("locksettings set-disabled true")
                await("Background listener stopped") { !BackgroundCallListenerService.alive }
                manager.cancel(saved.id, MessageNotices.ID)
                inbox.clear()
                app.savedRooms.forget(saved.id)
                await("Wi-Fi restored") { validated(NetworkCapabilities.TRANSPORT_WIFI) }
            }
        }
    }
}
