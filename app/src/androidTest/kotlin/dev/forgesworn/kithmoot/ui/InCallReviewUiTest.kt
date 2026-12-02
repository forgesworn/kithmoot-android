package dev.forgesworn.kithmoot.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.media.AudioReading
import dev.forgesworn.kithmoot.media.CallAudioActivity
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.ui.room.ParticipantTile
import dev.forgesworn.kithmoot.ui.room.RoomScreen
import dev.forgesworn.kithmoot.ui.room.TileTrack
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.webrtc.EglBase
import org.webrtc.JavaI420Buffer
import org.webrtc.PeerConnectionFactory
import org.webrtc.VideoFrame
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class InCallReviewUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun capture_voice_five_cameras_and_sharing_in_chat() {
        val people = listOf("Ada", "Bob", "Kit", "Rowan", "Sam").mapIndexed { index, name ->
            ParticipantTile("${index + 1}".repeat(64), index == 0, 1, emptyList(), "device-$index", index == 0, micMuted = index == 4, name = name)
        }
        val room = "review"
        val trace = listOf(0f, 0.1f, -0.08f, 0.2f, -0.16f, 0f)
        val levels = MutableStateFlow(CallAudioActivity(0.2, trace, people.drop(1).mapIndexed { index, person ->
            person.micDevice!! to AudioReading(if (index < 2) 0.2 else 0.0, trace)
        }.toMap(), room))
        val callerIds = people.map { it.participant }
        var state by mutableStateOf(RoomState(roomId = room, name = "Call review", selfParticipant = people[0].participant,
            selfDevice = "device-0", onCall = true, micOn = true, tiles = people, speaking = callerIds.take(3).toSet(),
            currentCall = CallSummary("Ada", callerIds.size, System.currentTimeMillis() / 1000, callerIds),
            relaysUp = 1, relaysTotal = 1))
        val context = ApplicationProvider.getApplicationContext<Context>()
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val cameras = people.mapIndexed { index, person ->
            TileTrack(person.micDevice!!, "camera-$index", Roles.CAMERA)
        }
        val share = TileTrack("device-1", "document", Roles.SCREEN)
        val sources = (cameras + share).associateWith { factory.createVideoSource(it.role == Roles.SCREEN) }
        val tracks = sources.map { (tile, source) -> "${tile.device}|${tile.role}" to factory.createVideoTrack(tile.trackId, source) }.toMap()
        val frames = Executors.newSingleThreadScheduledExecutor()
        val buffers = sources.keys.mapIndexed { index, tile ->
            val screen = tile.role == Roles.SCREEN
            val width = if (screen) 640 else if (index == 1) 180 else 320
            val height = if (screen) 360 else if (index == 1) 320 else 240
            val buffer = JavaI420Buffer.allocate(width, height)
            for (row in 0 until height) for (column in 0 until width) {
                val y = if (screen) {
                    if (column in 54..520 && row in 42..306 && row % 28 in 0..3) 79 else 228
                } else if ((row / 36 + column / 48) % 2 == 0) 150 else 112
                buffer.dataY.put(row * buffer.strideY + column, y.toByte())
            }
            for (i in 0 until buffer.dataU.capacity()) buffer.dataU.put(i, (if (screen) 128 else 90 + index * 17).toByte())
            for (i in 0 until buffer.dataV.capacity()) buffer.dataV.put(i, (if (screen) 128 else 165 - index * 13).toByte())
            tile to buffer
        }.toMap()
        frames.scheduleAtFixedRate({
            for ((tile, buffer) in buffers) {
                buffer.retain()
                val frame = VideoFrame(buffer, 0, System.nanoTime())
                sources.getValue(tile).capturerObserver.onFrameCaptured(frame)
                frame.release()
            }
        }, 0, 150, TimeUnit.MILLISECONDS)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    KithMootTheme {
                        RoomScreen(state, tracks, egl, {}, {}, {}, {},
                            { state = state.copy(screenOn = false) }, {}, {}, {}, modifier = Modifier.fillMaxSize(),
                            chat = { Text("Chat alongside the active call") }, audioActivity = levels)
                    }
                } }
                ui.onNodeWithText("Return").performClick()
                for (name in listOf("Ada (you)", "Bob", "Kit", "Rowan", "Sam")) ui.onNodeWithText(name).assertIsDisplayed()
                capture("review-voice")
                ui.runOnIdle {
                    state = state.copy(cameraOn = true, tiles = people.zip(cameras).map { (person, camera) ->
                        person.copy(videos = listOf(camera))
                    })
                }
                ui.waitUntil(20_000) { hasPicture() }
                capture("review-five-video")
                ui.runOnIdle {
                    state = state.copy(tiles = state.tiles.map { person ->
                        if (person.participant == people[1].participant) person.copy(videos = person.videos + share) else person
                    })
                }
                ui.onNodeWithText("Expand screen share").assertIsDisplayed()
                ui.waitUntil(20_000) { hasPicture(sharedScreen = true) }
                capture("review-share-stage")
                ui.onNodeWithText("Chat").performClick()
                ui.onNodeWithText("Chat alongside the active call").assertIsDisplayed()
                ui.onNodeWithText("Bob is sharing their screen").assertIsDisplayed()
                // Compose semantics settle before the compositor presents the
                // replacement for the old video surface.
                ui.waitUntil(20_000) { hasChatPicture() }
                capture("review-share-chat")
                ui.runOnIdle { state = state.copy(screenOn = true, micMuted = true) }
                ui.onNodeWithText("Unmute").assertIsDisplayed()
                ui.onNodeWithText("Stop sharing").assertIsDisplayed().performClick()
                ui.onNodeWithText("Stop sharing").assertDoesNotExist()
            }
        } finally {
            frames.shutdownNow()
            frames.awaitTermination(5, TimeUnit.SECONDS)
            tracks.values.forEach { it.dispose() }
            sources.values.forEach { it.dispose() }
            buffers.values.forEach { it.release() }
            factory.dispose()
            egl.release()
        }
    }

    private fun hasPicture(sharedScreen: Boolean = false): Boolean {
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return false
        return try {
            val colour = image.getPixel(image.width / 3, image.height / 3)
            val green = android.graphics.Color.green(colour)
            val red = android.graphics.Color.red(colour)
            val blue = android.graphics.Color.blue(colour)
            if (sharedScreen) green in 225..250 && green == red && green == blue
            else green in 65..190 && red > green + 20
        } finally { image.recycle() }
    }

    private fun hasChatPicture(): Boolean {
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return false
        return try {
            val background = image.getPixel(image.width * 3 / 4, image.height * 2 / 3)
            android.graphics.Color.red(background) > 230 && android.graphics.Color.green(background) > 230
        } finally { image.recycle() }
    }

    private fun capture(name: String) {
        ui.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(instrumentation.targetContext.cacheDir, "$name.png").outputStream().use {
                image.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally { image.recycle() }
    }
}
