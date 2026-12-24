package dev.forgesworn.kithmoot.node

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.media.WebRtcEngine
import dev.forgesworn.kithmoot.ui.RoomViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The whole app, opened by an invitation and used through its own buttons,
 * in a call that a disposable local node forwards. The computer that runs the
 * emulator points `node.example` at that node and lets the phone reach nothing
 * else. It says which button to press and judges what is on the screen. */
class ForwardedRoomAppTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation

    @Test fun theAppTakesPartInAForwardedCall() {
        val path = InstrumentationRegistry.getArguments().getString("nodeConfig")
        assumeTrue("The local node trial was not requested", path != null)
        assertTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val config = File(requireNotNull(path)).let { file -> Json.parseToJsonElement(file.readText()).jsonObject.also { file.delete() } }
        val context = instrumentation.targetContext
        for (permission in listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_CONNECT))
            automation.grantRuntimePermission(context.packageName, permission)
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        val orders = File(context.filesDir, "forwarded-phone-order")
        fun tell(row: JsonObject) = instrumentation.sendStatus(2, Bundle().apply { putString("phone", row.toString()) })
        fun tell(stage: String) = tell(buildJsonObject { put("stage", stage) })
        fun labels() = tell(buildJsonObject { putJsonArray("labels") { screen().forEach { add(JsonPrimitive(it)) } } })
        val held = RoomViewModel::class.java.getDeclaredField("engine").apply { isAccessible = true }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val received = ConcurrentHashMap<String, Received>()
        val link = Intent(Intent.ACTION_VIEW, Uri.parse(config.getValue("browserLink").jsonPrimitive.content)).setClass(context, MainActivity::class.java)
        var stage = "reaching the node"
        try {
            // The app says only that a room could not be opened. Say why here,
            // if it is the emulator that was not set up as it should be.
            okhttp3.OkHttpClient().newCall(okhttp3.Request.Builder().url("https://node.example/").build()).execute().use { tell("reached the node ${it.code}") }
            stage = "opening"
            // Closed below: the scenario cannot close an activity that is the only one of its task.
            ActivityScenario.launch<MainActivity>(link).let { activity ->
                lateinit var model: RoomViewModel
                activity.onActivity { model = ViewModelProvider(it)[RoomViewModel::class.java] }
                tell("open")
                var engine: WebRtcEngine? = null
                var told = 0L
                while (true) {
                    Thread.sleep(50)
                    val now = held.get(model) as? WebRtcEngine
                    // The app replaces its call engine when it has to.
                    if (now != null && now !== engine) { engine = now; speak(now); countArriving(now, scope, received) }
                    if (SystemClock.elapsedRealtime() - told >= 500) {
                        told = SystemClock.elapsedRealtime()
                        now?.let { tell(runBlocking { phoneRow(it, false, received) }) }
                    }
                    val order = runCatching { orders.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: continue
                    orders.delete()
                    stage = order
                    when {
                        order == "look" -> labels()
                        // The background effect's own engine cannot run on this emulated processor.
                        order == "plain camera" -> instrumentation.runOnMainSync { model.chooseBackground(null, false) }
                        order.startsWith("press ") -> { val label = order.removePrefix("press "); if (!press(label)) { labels(); error("There is no $label button") } }
                        order == "finish" -> { activity.onActivity { it.finishAndRemoveTask() }; break }
                        else -> error("Unknown order")
                    }
                    tell("did $order")
                }
            }
        } catch (error: Throwable) { throw AssertionError("The app stopped at: $stage", error) }
        finally { scope.cancel(); orders.delete() }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val all = mutableListOf<AccessibilityNodeInfo>()
        fun add(node: AccessibilityNodeInfo?) { node ?: return; all += node; for (i in 0 until node.childCount) add(node.getChild(i)) }
        // Otherwise this may read a copy of the screen that is many seconds old.
        automation.serviceInfo = automation.serviceInfo
        // Android's own questions too: they cover the app until they are answered.
        for (window in automation.windows) add(window.root)
        return all
    }

    private fun words(node: AccessibilityNodeInfo) = listOfNotNull(node.text, node.contentDescription).map { it.toString() }.filter { it.isNotBlank() }

    /** With what a screen reader adds, such as whether somebody is speaking.
     * Compose gives the words to a node of their own, inside the one with the state. */
    private fun said(node: AccessibilityNodeInfo): List<String> {
        val state = node.stateDescription ?: node.parent?.takeIf { node.className == "android.view.View" }?.stateDescription
        return words(node).map { word -> state?.let { "$word: $it" } ?: word }
    }

    /** What a person could read, and what a screen reader would say. */
    private fun screen() = nodes().filter { it.isVisibleToUser && it.packageName != "com.android.systemui" }.flatMap(::said).distinct()

    private fun press(label: String): Boolean {
        val until = SystemClock.elapsedRealtime() + 15_000
        var tap = SystemClock.elapsedRealtime() + 1000
        while (SystemClock.elapsedRealtime() < until) {
            for (found in nodes().filter { it.isVisibleToUser && words(it).any { word -> word.equals(label, ignoreCase = true) } }) {
                val button = generateSequence(found) { it.parent }.firstOrNull { it.isClickable } ?: continue
                if (button.isEnabled && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            // During a call the buttons hide until somebody touches the screen.
            if (SystemClock.elapsedRealtime() >= tap) { touch(); tap = SystemClock.elapsedRealtime() + 3000 }
            Thread.sleep(200)
        }
        return false
    }

    private fun touch() {
        val screen = instrumentation.targetContext.resources.displayMetrics
        val at = SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to at, MotionEvent.ACTION_UP to at + 60)) {
            val event = MotionEvent.obtain(at, time, action, screen.widthPixels / 2f, screen.heightPixels / 2f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            automation.injectInputEvent(event, true); event.recycle()
        }
    }
}
