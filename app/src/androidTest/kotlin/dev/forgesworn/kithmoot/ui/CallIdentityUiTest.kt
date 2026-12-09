package dev.forgesworn.kithmoot.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.account.npubOf
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.session.BroadcastGuestNotice
import dev.forgesworn.kithmoot.ui.room.*
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.webrtc.EglBase
import org.webrtc.JavaI420Buffer
import org.webrtc.PeerConnectionFactory
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

class CallIdentityUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun broadcastReviewNamesTheDestinationAndLeavesWithdrawalReachable() {
        val destination = "https://x.com/i/spaces/Example"
        var notice by mutableStateOf(BroadcastGuestNotice("offer", "Ada", destination, true,
            live = false, choice = BroadcastGuestNotice.Choice.ASK))
        val answers = mutableListOf<Pair<String, Boolean>>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    BroadcastNotice(notice) { offer, allow ->
                        answers += offer to allow
                        notice = notice.copy(live = true, choice = if (allow) BroadcastGuestNotice.Choice.ALLOWED
                            else BroadcastGuestNotice.Choice.PRIVATE)
                    }
                    Text("Call still connected")
                }
            } } }
            ui.onNodeWithText("Broadcast request for X Spaces").performClick()
            ui.onNodeWithText(destination).assertIsDisplayed()
            ui.onNodeWithText("Allow your microphone audio", substring = true).assertIsDisplayed()
            ui.onNodeWithText("Stay private").assertIsDisplayed()
            ui.onNodeWithText("Allow this broadcast").performClick()
            ui.onNodeWithText("X Spaces broadcast · permission active").performClick()
            ui.onNodeWithText("Withdraw permission").performClick()
            ui.onNodeWithText("X Spaces broadcast · you're private").assertIsDisplayed()
            ui.onNodeWithText("Call still connected").assertIsDisplayed()
            ui.runOnIdle { assertEquals(listOf("offer" to true, "offer" to false), answers) }
        }
    }

    @Test fun cameraPlaceholderWaitsForTheTextureAndTrackReplacementKeepsThePicture() {
        checkTrackPresentation(Roles.CAMERA)
    }

    @Test fun screenPlaceholderWaitsForTheTextureAndTrackReplacementKeepsThePicture() {
        checkTrackPresentation(Roles.SCREEN)
    }

    private fun checkTrackPresentation(role: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(instrumentation.targetContext).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val source = factory.createVideoSource(false)
        val spare = factory.createVideoSource(false)
        val original = factory.createVideoTrack("original-picture", source)
        val replacement = factory.createVideoTrack("reconnected-picture", spare)
        val participant = "22".repeat(32)
        val device = "33".repeat(32)
        var active by mutableStateOf(original)
        val pane = TileTrack(device, original.id(), role)
        val tile = ParticipantTile(participant, false, 1, listOf(pane), null, false, name = "Ada")
        val item = CallItem(participant, screen = pane.takeIf { role == Roles.SCREEN })
        source.capturerObserver.onCapturerStarted(true)
        spare.capturerObserver.onCapturerStarted(true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                    CallTile(tile, item, CallTileContext(
                        mapOf("$device|$role" to active), egl, emptyMap(), emptyMap(),
                        false, "self", emptySet(), emptyMap(),
                    ), Modifier.fillMaxSize().testTag("presentation-tile"), large = true)
                } } }
                val connecting = ui.onNodeWithText("Connecting video…").assertIsDisplayed()
                lateinit var renderer: TextureView
                lateinit var texture: SurfaceTexture
                scenario.onActivity { activity ->
                    renderer = videoTextures(activity.window.decorView).single()
                    texture = checkNotNull(renderer.surfaceTexture)
                    // Stop only EGL delivery. Decoded frames can still reach
                    // the tile while its texture holds no rendered picture.
                    renderer.surfaceTextureListener!!.onSurfaceTextureDestroyed(texture)
                }
                pushCameraFrame(source, rotation = 0)
                ui.waitForIdle()
                connecting.assertIsDisplayed()

                scenario.onActivity {
                    renderer.surfaceTextureListener!!.onSurfaceTextureAvailable(texture, renderer.width, renderer.height)
                }
                val bounds = ui.onNodeWithTag("presentation-tile").fetchSemanticsNode().boundsInWindow
                // Sample inside the picture and clear of the centred avatar.
                val sampleX = (bounds.left + bounds.width * .28f).roundToInt()
                val sampleY = bounds.center.y.roundToInt()
                fun pictureLuma(): Int {
                    val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    return try { Color.red(image.getPixel(sampleX, sampleY)) }
                    finally { image.recycle() }
                }
                ui.waitUntil(5_000) {
                    pushCameraFrame(source, rotation = 0)
                    pictureLuma() > 175 && ui.onAllNodesWithText("Connecting video…").fetchSemanticsNodes().isEmpty()
                }
                ui.runOnIdle { active = replacement }
                connecting.assertDoesNotExist()
                assertTrue("The previous picture is still drawn while the replacement has no frame", pictureLuma() > 175)
                ui.waitUntil(5_000) {
                    pushCameraFrame(spare, rotation = 0, luminance = 120)
                    pictureLuma() in 95..155 && ui.onAllNodesWithText("Connecting video…").fetchSemanticsNodes().isEmpty()
                }
                ui.mainClock.advanceTimeBy(1_500)
                connecting.assertDoesNotExist()
                scenario.onActivity { assertSame(renderer, videoTextures(it.window.decorView).single()) }
            }
        } finally {
            source.capturerObserver.onCapturerStopped()
            spare.capturerObserver.onCapturerStopped()
            original.dispose()
            replacement.dispose()
            source.dispose()
            spare.dispose()
            factory.dispose()
            egl.release()
        }
    }

    @Test fun cameraTileKeepsWideContextAndFillsAfterAQuarterTurn() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(instrumentation.targetContext).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val source = factory.createVideoSource(false)
        val track = factory.createVideoTrack("synthetic-frame", source)
        val participant = "22".repeat(32)
        val device = "33".repeat(32)
        val pane = TileTrack(device, track.id(), Roles.CAMERA)
        val tile = ParticipantTile(participant, false, 1, listOf(pane), null, false, name = "Ada")
        val wideSlot = mutableStateOf(false)
        val tallSlot = mutableStateOf(false)
        source.capturerObserver.onCapturerStarted(true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xff005c31)), contentAlignment = Alignment.Center) {
                        val size = when {
                            tallSlot.value -> DpSize(160.dp, 340.dp)
                            wideSlot.value -> DpSize(240.dp, 160.dp)
                            else -> DpSize(160.dp, 240.dp)
                        }
                        CallTile(tile, CallItem(participant), CallTileContext(
                            mapOf("$device|${Roles.CAMERA}" to track), egl, emptyMap(), emptyMap(),
                            false, "self", emptySet(), emptyMap(),
                        ), Modifier.size(size).testTag("framing-tile"), showLabel = wideSlot.value || tallSlot.value, showExpand = false,
                            galleryCamera = wideSlot.value)
                    }
                } } }
                val tile = ui.onNodeWithTag("framing-tile").fetchSemanticsNode().boundsInWindow
                val left = tile.left.roundToInt()
                val top = tile.top.roundToInt()
                val width = tile.width.roundToInt()
                val height = tile.height.roundToInt()

                fun checkPicture(rotation: Int, expectedHeight: Float, proof: String) {
                    ui.waitUntil(8_000) {
                        pushCameraFrame(source, rotation)
                        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                        try {
                            val lit = (0 until height).count { row ->
                                Color.red(screenshot.getPixel(left + width / 2, top + row)) > 175
                            }
                            val upperCorner = screenshot.getPixel(left + 2, top + 2)
                            val rounded = rotation != 90 || Color.red(upperCorner) < 60
                            val matched = rounded && abs(lit.toFloat() / height - expectedHeight) < 0.04f
                            if (matched) {
                                File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), proof)
                                    .outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            }
                            matched
                        } finally { screenshot.recycle() }
                    }
                }

                // These are composed pixels from a native video surface. The
                // wide camera keeps 60% of its width and the upright camera
                // fills the card immediately after the same source turns.
                checkPicture(rotation = 0, expectedHeight = 0.625f, proof = "wide-camera-framing.png")
                checkPicture(rotation = 90, expectedHeight = 1f, proof = "upright-camera-framing.png")
                lateinit var original: TextureView
                scenario.onActivity { original = videoTextures(it.window.decorView).single() }

                ui.runOnIdle { wideSlot.value = true }
                val wideTile = ui.onNodeWithTag("framing-tile").fetchSemanticsNode().boundsInWindow
                ui.waitUntil(8_000) {
                    pushCameraFrame(source, rotation = 90)
                    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val x = wideTile.left.roundToInt()
                        val y = wideTile.center.y.roundToInt()
                        val gutter = screenshot.getPixel(x + 8, y)
                        val wideWidth = wideTile.width.roundToInt()
                        val lit = (0 until wideWidth).count { column -> Color.red(screenshot.getPixel(x + column, y)) > 175 }
                        val label = ui.onNodeWithText("Ada").fetchSemanticsNode().boundsInWindow
                        val labelOnPicture = label.left > wideTile.left + wideTile.width * .25f
                        val matched = Color.green(gutter) > 75 && Color.red(gutter) < 20 && labelOnPicture &&
                            abs(lit.toFloat() / wideWidth - 0.5f) < 0.03f
                        if (matched) {
                            File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), "upright-camera-wide-slot.png")
                                .outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }
                        matched
                    } finally { screenshot.recycle() }
                }

                // A nearly square portrait feed in a very tall pane leaves
                // space above and below the video. The frame and name follow the picture.
                ui.runOnIdle { tallSlot.value = true; wideSlot.value = false }
                val tallTile = ui.onNodeWithTag("framing-tile").fetchSemanticsNode().boundsInWindow
                ui.waitUntil(8_000) {
                    pushCameraFrame(source, rotation = 90, shortSide = 280)
                    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val x = tallTile.center.x.roundToInt()
                        val gutter = screenshot.getPixel(x, (tallTile.top + tallTile.height * .025f).roundToInt())
                        val pictureX = (tallTile.left + tallTile.width * .75f).roundToInt()
                        val filled = listOf(.09f, .5f, .91f).all { fraction ->
                            Color.red(screenshot.getPixel(pictureX, (tallTile.top + tallTile.height * fraction).roundToInt())) > 175
                        }
                        val label = ui.onNodeWithText("Ada").fetchSemanticsNode().boundsInWindow
                        val matched = Color.green(gutter) > 75 && Color.red(gutter) < 20 && filled &&
                            label.bottom < tallTile.bottom - tallTile.height * .045f
                        if (matched) File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), "upright-camera-tall-slot.png")
                            .outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        matched
                    } finally { screenshot.recycle() }
                }
                scenario.onActivity { assertSame(original, videoTextures(it.window.decorView).single()) }
            }
        } finally {
            source.capturerObserver.onCapturerStopped()
            track.dispose()
            source.dispose()
            factory.dispose()
            egl.release()
        }
    }

    @Test fun uprightGalleryCameraKeepsAnEvenGapWhenItTurns() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(instrumentation.targetContext).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val source = factory.createVideoSource(false)
        val track = factory.createVideoTrack("gallery-camera", source)
        val self = "11".repeat(32)
        val camera = "22".repeat(32)
        val third = "33".repeat(32)
        val cameraPane = TileTrack("camera-device", track.id(), Roles.CAMERA)
        val state = RoomState(roomId = "call", onCall = true, tiles = listOf(
            ParticipantTile(self, true, 1, emptyList(), null, false, name = "You"),
            ParticipantTile(camera, false, 1, listOf(cameraPane), null, false, name = "Ada"),
            ParticipantTile(third, false, 1, emptyList(), null, false, name = "Rowan"),
        ))
        var galleryHeight by mutableStateOf(295.dp)
        source.capturerObserver.onCapturerStarted(true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black),
                        contentAlignment = Alignment.Center) {
                        CallView(state, mapOf("${cameraPane.device}|${cameraPane.role}" to track), egl,
                            remember { CallChrome() }, CallLayoutChoice.GALLERY, swapped = false, onSwap = {}, hideSelf = false,
                            onExpandScreen = {}, onSetVolume = { _, _ -> }, alone = {},
                            modifier = Modifier.size(360.dp, galleryHeight))
                    }
                } } }
                fun bounds(participant: String) = ui.onNodeWithTag("gallery-$participant").fetchSemanticsNode().boundsInWindow
                val microphone = ui.onNodeWithTag("audio-Ada microphone", useUnmergedTree = true)
                val wide = bounds(camera)
                val wideMeterHeight = microphone.fetchSemanticsNode().boundsInWindow.height
                val neighbour = bounds(self)
                val otherRow = bounds(third)
                assertEquals(neighbour.top, wide.top, 1f)
                ui.waitUntil(8_000) {
                    pushCameraFrame(source, rotation = 90)
                    bounds(camera).width < wide.width * 0.7f
                }
                val upright = bounds(camera)
                assertEquals(wide.height, upright.height, 1f)
                assertEquals(wide.left - neighbour.right, upright.left - bounds(self).right, 1f)
                assertEquals(otherRow, bounds(third))
                ui.onNodeWithText("Ada").assertIsDisplayed()
                ui.waitUntil(8_000) {
                    pushCameraFrame(source, rotation = 90)
                    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val x = upright.left.roundToInt() + 3
                        val y = upright.center.y.roundToInt()
                        val filled = Color.red(screenshot.getPixel(x, y)) > 175
                        if (filled) {
                            val top = (upright.top - 24).roundToInt()
                            val height = (otherRow.bottom + 24).roundToInt() - top
                            val stage = Bitmap.createBitmap(screenshot, 0, top, screenshot.width, height)
                            try {
                                File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), "packed-upright-gallery.png")
                                    .outputStream().use { stage.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            } finally { stage.recycle() }
                        }
                        filled
                    } finally { screenshot.recycle() }
                }
                assertTrue("The upright camera keeps the meter alongside its status",
                    microphone.fetchSemanticsNode().boundsInWindow.height < wideMeterHeight * .75f)
                ui.onNodeWithText("Ada").performClick()
                ui.onNodeWithText("Done").assertIsDisplayed().performClick()
                ui.waitUntil(8_000) {
                    pushCameraFrame(source, rotation = 0)
                    bounds(camera) == wide
                }
                assertEquals(wideMeterHeight, microphone.fetchSemanticsNode().boundsInWindow.height, 1f)

                // In an upright gallery the wider feed keeps its useful crop
                // and has a shorter, centred card, including its name.
                ui.runOnIdle { galleryHeight = 520.dp }
                ui.waitUntil(8_000) {
                    pushCameraFrame(source, rotation = 0)
                    bounds(camera).height < bounds(self).height * .85f
                }
                val framed = bounds(camera)
                val uprightNeighbour = bounds(self)
                assertEquals(uprightNeighbour.center.y, framed.center.y, 1f)
                val label = ui.onNodeWithText("Ada").fetchSemanticsNode().boundsInWindow
                assertTrue(label.top >= framed.top && label.bottom <= framed.bottom)
                ui.waitUntil(8_000) {
                    pushCameraFrame(source, rotation = 0)
                    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val x = framed.center.x.roundToInt()
                        val y = framed.top.roundToInt() + 6
                        val filled = Color.red(screenshot.getPixel(x, y)) > 175
                        if (filled) {
                            File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), "wide-camera-upright-gallery.png")
                                .outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }
                        filled
                    } finally { screenshot.recycle() }
                }

                // With one decoded camera the gallery uses its regular rows.
                // The 9:20 phone can keep its full frame when the card is wide enough.
                ui.runOnIdle { galleryHeight = 660.dp }
                ui.waitUntil(8_000) {
                    pushCameraFrame(source, rotation = 90, shortSide = 144)
                    val tall = bounds(camera)
                    if (abs(tall.width / tall.height - 9f / 20f) > .01f) return@waitUntil false
                    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        // The name badge occupies the bottom of this narrow card.
                        val filled = listOf(.5f to .1f, .1f to .5f, .9f to .5f, .5f to .78f).all { (x, y) ->
                            Color.red(screenshot.getPixel((tall.left + tall.width * x).roundToInt(),
                                (tall.top + tall.height * y).roundToInt())) > 175
                        }
                        if (filled) File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), "extra-tall-gallery.png")
                            .outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        filled
                    } finally { screenshot.recycle() }
                }
                ui.onNodeWithText("Ada").assertIsDisplayed()
            }
        } finally {
            source.capturerObserver.onCapturerStopped()
            track.dispose()
            source.dispose()
            factory.dispose()
            egl.release()
        }
    }

    @Test fun mixedGalleryFitsTheWholeCameraPicturesAsTheStageWidens() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val names = listOf("Ada", "Bob", "Cleo")
        val sources = names.map { factory.createVideoSource(false) }
        val tracks = names.zip(sources) { name, source -> factory.createVideoTrack(name, source) }
        val panes = tracks.map { TileTrack("${it.id()}-device", it.id(), Roles.CAMERA) }
        val tiles = names.mapIndexed { index, name ->
            ParticipantTile("${index + 1}0".repeat(32), index == 0, 1, listOf(panes[index]), null, false, name = name)
        }
        val state = RoomState(roomId = "mixed-gallery", onCall = true, tiles = tiles)
        val videos = panes.zip(tracks).associate { (pane, track) -> "${pane.device}|${pane.role}" to track }
        val dee = ParticipantTile("40".repeat(32), false, 1, emptyList(), null, false, name = "Dee")
        var showDee by mutableStateOf(false)
        var showEli by mutableStateOf(false)
        val eli = ParticipantTile("50".repeat(32), false, 1, emptyList(), null, false, name = "Eli")
        var wide by mutableStateOf(false)
        sources.forEach { it.capturerObserver.onCapturerStarted(true) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black), contentAlignment = Alignment.Center) {
                        val visible = tiles + listOfNotNull(dee.takeIf { showDee }, eli.takeIf { showEli })
                        CallView(state.copy(tiles = visible), videos, egl,
                            remember { CallChrome() }, CallLayoutChoice.GALLERY,
                            swapped = false, onSwap = {}, hideSelf = false, onExpandScreen = {}, onSetVolume = { _, _ -> }, alone = {},
                            modifier = Modifier.size(if (wide) DpSize(720.dp, if (showEli) 440.dp else 320.dp) else DpSize(360.dp, 520.dp)))
                    }
                } } }
                fun cards() = tiles.map { ui.onNodeWithTag("gallery-${it.participant}").fetchSemanticsNode().boundsInWindow }
                val waitingCards = cards()
                fun framedPictures(proof: String, fractions: List<Float>, feed: Boolean = false) = ui.waitUntil(8_000) {
                    if (feed) sources.forEachIndexed { index, source ->
                        pushCameraFrame(source, if (index == 0) 0 else 90)
                    }
                    val boxes = cards()
                    if (feed && boxes.zip(waitingCards).any { (box, waiting) -> box.size == waiting.size }) return@waitUntil false
                    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val lit = Color.red(screenshot.getPixel(0, screenshot.height / 2)) < 20 && boxes.all { box ->
                            fractions.all { fraction ->
                                val x = (box.left + box.width * fraction).roundToInt()
                                Color.red(screenshot.getPixel(x, box.center.y.roundToInt())) > 175
                            }
                        }
                        if (lit) File(context.getExternalFilesDir("ui-proof"), proof).outputStream().use {
                            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        lit
                    } finally { screenshot.recycle() }
                }
                // Produce frames without resizing, then withhold them during the reflow.
                // Wait for each feed before checking its shape. The original layout
                // can have dark gutters, so start by sampling the picture centres.
                framedPictures("mixed-gallery-stacked.png", listOf(.5f), feed = true)
                val (ada, bob, cleo) = cards()
                assertEquals(16f / 9f, ada.width / ada.height, .02f)
                assertEquals(9f / 16f, bob.width / bob.height, .02f)
                assertEquals(bob.width, cleo.width, 1f)
                assertEquals(bob.top, cleo.top, 1f)
                assertTrue(bob.top > ada.bottom && bob.height > ada.height)
                assertEquals(ada.center.x, (bob.left + cleo.right) / 2f, 1f)
                val pictureFractions = listOf(.12f, .5f, .88f)
                framedPictures("mixed-gallery-stacked.png", pictureFractions, feed = true)
                var renderers = emptyList<TextureView>()
                var surfaces = emptyList<SurfaceTexture>()
                scenario.onActivity {
                    renderers = videoTextures(it.window.decorView)
                    assertEquals(3, renderers.size)
                    surfaces = renderers.map { view -> checkNotNull(view.surfaceTexture) }
                }
                ui.runOnIdle { wide = true }
                val spread = cards()
                assertTrue(spread.all { abs(it.top - spread.first().top) <= 1f })
                assertEquals(16f / 9f, spread.first().width / spread.first().height, .02f)
                assertEquals(9f / 16f, spread.last().width / spread.last().height, .02f)
                scenario.onActivity {
                    assertEquals(renderers, videoRenderers(it.window.decorView))
                    renderers.forEachIndexed { index, view -> assertSame(surfaces[index], view.surfaceTexture) }
                }
                framedPictures("mixed-gallery-side-by-side.png", pictureFractions)

                ui.runOnIdle { wide = false; showDee = true }
                ui.waitUntil(8_000) {
                    val (landscape, firstPhone, secondPhone) = cards()
                    abs(landscape.width / landscape.height - 16f / 9f) < .02f &&
                        listOf(firstPhone, secondPhone).all { abs(it.width / it.height - 9f / 16f) < .02f }
                }
                val placeholder = ui.onNodeWithTag("gallery-${dee.participant}").fetchSemanticsNode().boundsInWindow
                assertEquals(.8f, placeholder.width / placeholder.height, .02f)
                scenario.onActivity {
                    assertEquals(renderers, videoRenderers(it.window.decorView))
                }
                framedPictures("mixed-gallery-one-camera-off.png", pictureFractions)

                ui.runOnIdle { wide = true; showEli = true }
                ui.onNodeWithTag("gallery-${eli.participant}").assertIsDisplayed()
                ui.waitUntil(8_000) {
                    sources.forEachIndexed { index, source -> pushCameraFrame(source, if (index == 0) 0 else 90) }
                    val (landscape, firstPhone, secondPhone) = cards()
                    abs(landscape.width / landscape.height - 16f / 9f) < .02f &&
                        listOf(firstPhone, secondPhone).all { abs(it.width / it.height - 9f / 16f) < .02f }
                }
                framedPictures("mixed-gallery-five-people.png", pictureFractions)
                scenario.onActivity {
                    assertEquals(renderers, videoRenderers(it.window.decorView))
                }

                // With every camera upright, the two extra-tall feeds should
                // still use their actual aspect, even beside camera-off cards.
                val portraitAspects = listOf(9f / 20f, 9f / 16f, 9f / 20f)
                ui.waitUntil(8_000) {
                    sources.forEachIndexed { index, source ->
                        pushCameraFrame(source, rotation = 90, shortSide = if (index == 1) 180 else 144)
                    }
                    cards().zip(portraitAspects).all { (box, aspect) -> abs(box.width / box.height - aspect) < .01f }
                }
                framedPictures("portrait-gallery-five-people.png", pictureFractions)
                scenario.onActivity {
                    assertEquals(renderers, videoRenderers(it.window.decorView))
                    renderers.forEachIndexed { index, view -> assertSame(surfaces[index], view.surfaceTexture) }
                }
            }
        } finally {
            sources.forEach { it.capturerObserver.onCapturerStopped() }
            tracks.forEach { it.dispose() }
            sources.forEach { it.dispose() }
            factory.dispose()
            egl.release()
        }
    }

    @Test fun narrowMixedGalleryKeepsThePicturesWhenTheTilesReflow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val names = listOf("Bea", "Ada", "Cy")
        val sources = names.map { factory.createVideoSource(false) }
        val tracks = names.zip(sources) { name, source -> factory.createVideoTrack(name, source) }
        val panes = tracks.map { TileTrack("${it.id()}-device", it.id(), Roles.CAMERA) }
        val tiles = names.mapIndexed { index, name ->
            ParticipantTile("${index + 1}0".repeat(32), index == 0, 1, listOf(panes[index]), null, false, name = name)
        }
        val state = RoomState(roomId = "narrow-mixed-gallery", onCall = true, tiles = tiles)
        val videos = panes.zip(tracks).associate { (pane, track) -> "${pane.device}|${pane.role}" to track }
        val wide = DpSize(760.dp, 360.dp)
        var size by mutableStateOf(wide)
        sources.forEach { it.capturerObserver.onCapturerStarted(true) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black), contentAlignment = Alignment.Center) {
                        CallView(state, videos, egl, remember { CallChrome() }, CallLayoutChoice.GALLERY,
                            swapped = false, onSwap = {}, hideSelf = false, onExpandScreen = {}, onSetVolume = { _, _ -> }, alone = {},
                            modifier = Modifier.size(size))
                    }
                } } }
                fun cards() = tiles.map { ui.onNodeWithTag("gallery-${it.participant}").fetchSemanticsNode().boundsInWindow }
                val naturalAspects = listOf(9f / 16f, 16f / 9f, 9f / 16f)
                fun feedFrames() {
                    sources.forEachIndexed { index, source -> pushCameraFrame(source, if (index == 1) 0 else 90) }
                }
                ui.waitUntil(8_000) {
                    feedFrames()
                    cards().zip(naturalAspects).all { (box, aspect) -> abs(box.width / box.height - aspect) < .02f }
                }
                fun captureFilledCards(boxes: List<Rect>, proof: String, feed: Boolean = false) = ui.waitUntil(8_000) {
                    if (feed) feedFrames()
                    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val filled = boxes.all { box -> listOf(.15f, .5f, .85f).all { fraction ->
                            Color.red(screenshot.getPixel((box.left + box.width * fraction).roundToInt(),
                                (box.top + box.height * .4f).roundToInt())) > 175
                        } }
                        if (filled) File(context.getExternalFilesDir("ui-proof"), proof).outputStream().use {
                            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        filled
                    } finally { screenshot.recycle() }
                }
                captureFilledCards(cards(), "mixed-gallery-before-narrow-resize.png", feed = true)
                var surfaces = emptyMap<TextureView, SurfaceTexture>()
                scenario.onActivity { activity ->
                    surfaces = videoTextures(activity.window.decorView).associateWith { checkNotNull(it.surfaceTexture) }
                    assertEquals(3, surfaces.size)
                }

                // The 8 dp inset leaves a 322 × 380 dp gallery. Stop feeding
                // frames so a replacement renderer cannot hide an interruption.
                ui.runOnIdle { size = DpSize(338.dp, 396.dp) }
                val narrow = cards()
                narrow.zip(listOf(.625f, 1.5f, .625f)).forEach { (box, aspect) ->
                    assertEquals(aspect, box.width / box.height, .02f)
                }
                assertEquals(2, narrow.map { it.center.y }.distinct().size)
                for ((box, name) in narrow.zip(listOf("Bea (you)", "Ada", "Cy"))) {
                    val label = ui.onNodeWithText(name).assertIsDisplayed().fetchSemanticsNode().boundsInWindow
                    assertTrue("$name stays within the picture", label.left >= box.left && label.right <= box.right)
                }
                captureFilledCards(narrow, "mixed-gallery-narrow-resize.png")
                scenario.onActivity { activity ->
                    assertEquals(surfaces.keys, videoTextures(activity.window.decorView).toSet())
                    surfaces.forEach { (view, surface) -> assertSame(surface, view.surfaceTexture) }
                }

                ui.runOnIdle { size = wide }
                val restored = cards()
                restored.zip(naturalAspects).forEach { (box, aspect) ->
                    assertEquals(aspect, box.width / box.height, .02f)
                }
                captureFilledCards(restored, "mixed-gallery-after-narrow-resize.png")
                scenario.onActivity { activity ->
                    assertEquals(surfaces.keys, videoTextures(activity.window.decorView).toSet())
                    surfaces.forEach { (view, surface) -> assertSame(surface, view.surfaceTexture) }
                }
            }
        } finally {
            sources.forEach { it.capturerObserver.onCapturerStopped() }
            tracks.forEach { it.dispose() }
            sources.forEach { it.dispose() }
            factory.dispose()
            egl.release()
        }
    }

    @Test fun floatingCameraFillsItsCardWhenTheSourceTurns() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val source = factory.createVideoSource(false)
        val track = factory.createVideoTrack("self-camera", source)
        val self = "11".repeat(32)
        val other = "22".repeat(32)
        val pane = TileTrack("phone", track.id(), Roles.CAMERA)
        val state = RoomState(roomId = "call", onCall = true, selfParticipant = self, selfDevice = pane.device,
            tiles = listOf(ParticipantTile(self, true, 1, listOf(pane), null, false, name = "Alex"),
                ParticipantTile(other, false, 1, emptyList(), null, false, name = "Ada")))
        source.capturerObserver.onCapturerStarted(true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val videos = mapOf("${pane.device}|${pane.role}" to track)
                scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CallView(state, videos, egl, remember { CallChrome() }, CallLayoutChoice.AUTOMATIC,
                            swapped = false, onSwap = {}, hideSelf = false, onExpandScreen = {}, onSetVolume = { _, _ -> },
                            alone = {}, modifier = Modifier.size(360.dp, 560.dp))
                    }
                } } }
                val preview = ui.onNodeWithTag("call-floating-picture").assertIsDisplayed()
                fun check(rotation: Int, aspect: Float, proof: String) {
                    ui.waitUntil(8_000) {
                        pushCameraFrame(source, rotation)
                        val card = preview.fetchSemanticsNode().boundsInWindow
                        abs(card.width / card.height - aspect) <= .02f
                    }
                    val card = preview.fetchSemanticsNode().boundsInWindow
                    scenario.onActivity { activity ->
                        val picture = videoTextures(activity.window.decorView).single()
                        assertEquals(card.width, picture.width.toFloat(), 2f)
                        assertEquals(card.height, picture.height.toFloat(), 2f)
                    }
                    ui.waitUntil(8_000) {
                        pushCameraFrame(source, rotation)
                        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                        try {
                            // The bottom contains the name and mic status.
                            val y = (card.top + card.height * .12f).roundToInt()
                            val filled = listOf(.25f, .5f, .75f).all { fraction ->
                                Color.red(screenshot.getPixel((card.left + card.width * fraction).roundToInt(), y)) > 175
                            }
                            if (filled) File(context.getExternalFilesDir("ui-proof"), proof).outputStream().use {
                                screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                            filled
                        } finally { screenshot.recycle() }
                    }
                }
                check(0, 16f / 9f, "self-preview-wide.png")
                var renderer: TextureView? = null
                scenario.onActivity { renderer = videoTextures(it.window.decorView).single() }
                check(90, 9f / 16f, "self-preview-upright.png")
                scenario.onActivity { assertSame(renderer, videoTextures(it.window.decorView).single()) }
                ui.onNodeWithText("Ada").assertIsDisplayed()
                check(0, 16f / 9f, "self-preview-wide-again.png")
            }
        } finally {
            source.capturerObserver.onCapturerStopped()
            track.dispose()
            source.dispose()
            factory.dispose()
            egl.release()
        }
    }

    @Test fun twoCamerasUseTheSpaceBesideEachOtherWhenTheSelfViewRotates() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val sources = List(2) { factory.createVideoSource(false) }
        val tracks = sources.mapIndexed { index, source -> factory.createVideoTrack("paired-camera-$index", source) }
        val panes = tracks.mapIndexed { index, track -> TileTrack("camera-$index", track.id(), Roles.CAMERA) }
        val self = "11".repeat(32)
        val other = "22".repeat(32)
        val state = RoomState(roomId = "call", onCall = true, selfParticipant = self, selfDevice = panes[1].device,
            tiles = listOf(ParticipantTile(other, false, 1, listOf(panes[0]), null, false, name = "Ada"),
                ParticipantTile(self, true, 1, listOf(panes[1]), null, false, name = "Alex")))
        val videos = panes.zip(tracks).associate { (pane, track) -> "${pane.device}|${pane.role}" to track }
        sources.forEach { it.capturerObserver.onCapturerStarted(true) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CallView(state, videos, egl, remember { CallChrome() }, CallLayoutChoice.AUTOMATIC,
                            swapped = false, onSwap = {}, hideSelf = false, onExpandScreen = {}, onSetVolume = { _, _ -> },
                            alone = {}, modifier = Modifier.size(740.dp, 420.dp).testTag("wide-call"))
                    }
                } } }
                val preview = ui.onNodeWithTag("call-floating-picture").assertIsDisplayed()
                fun emit(selfRotation: Int = 90) {
                    pushCameraFrame(sources[0], rotation = 90, shortSide = 144)
                    pushCameraFrame(sources[1], rotation = selfRotation)
                }
                fun pictureBounds(): List<Rect> {
                    var result = emptyList<Rect>()
                    scenario.onActivity { activity ->
                        result = videoTextures(activity.window.decorView).map { picture ->
                            val origin = IntArray(2)
                            picture.getLocationInWindow(origin)
                            Rect(origin[0].toFloat(), origin[1].toFloat(),
                                (origin[0] + picture.width).toFloat(), (origin[1] + picture.height).toFloat())
                        }
                    }
                    return result
                }
                ui.waitUntil(8_000) {
                    emit()
                    val boxes = pictureBounds()
                    boxes.size == 2 && abs(boxes[1].width / boxes[1].height - 9f / 16f) < .025f
                }
                var renderers = emptyList<TextureView>()
                scenario.onActivity { renderers = videoTextures(it.window.decorView) }
                val stage = ui.onNodeWithTag("wide-call").fetchSemanticsNode().boundsInWindow
                fun checkSide(left: Boolean, file: String) {
                    val moves = preview.fetchSemanticsNode().config[SemanticsActions.CustomActions]
                    val corner = if (left) "bottom left" else "bottom right"
                    ui.runOnIdle { moves.single { it.label.endsWith(corner) }.action() }
                    ui.waitUntil(8_000) {
                        emit()
                        val (ada, mine) = pictureBounds()
                        val gap = if (left) ada.left - mine.right else mine.left - ada.right
                        val centre = (minOf(ada.left, mine.left) + maxOf(ada.right, mine.right)) / 2
                        abs(ada.width / ada.height - 9f / 20f) < .01f && gap in (stage.width / 110f)..(stage.width / 45f) &&
                            abs(centre - stage.center.x) <= 2f && abs(ada.top - mine.top) <= 2f && abs(ada.height - mine.height) <= 2f
                    }
                    val (ada, mine) = pictureBounds()
                    assertTrue("Full portrait stage: $ada in $stage", ada.height >= stage.height * .85f)
                    assertEquals(stage.center.x, (minOf(ada.left, mine.left) + maxOf(ada.right, mine.right)) / 2, 2f)
                    val name = ui.onNodeWithText("Ada").fetchSemanticsNode().boundsInWindow
                    assertTrue("Ada's label sits on the portrait picture: $name / $ada", name.left >= ada.left && name.right <= ada.right)
                    ui.waitUntil(8_000) {
                        emit()
                        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                        try {
                            val filled = listOf(ada, mine).all { picture ->
                                listOf(.1f, .5f, .9f).all { x ->
                                    Color.red(screenshot.getPixel((picture.left + picture.width * x).roundToInt(),
                                        (picture.top + picture.height * .21f).roundToInt())) > 175
                                }
                            }
                            if (filled) File(context.getExternalFilesDir("ui-proof"), file).outputStream().use {
                                screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                            filled
                        } finally { screenshot.recycle() }
                    }
                }
                checkSide(false, "paired-portrait-right.png")
                checkSide(true, "paired-portrait-left.png")
                ui.waitUntil(8_000) {
                    emit(0)
                    val (ada, mine) = pictureBounds()
                    val gap = ada.left - mine.right
                    val centre = (mine.left + ada.right) / 2
                    val centreOffset = mine.center.y - ada.center.y
                    abs(mine.width / mine.height - 16f / 9f) < .02f &&
                        mine.width >= stage.width * .39f && ada.height >= stage.height * .85f &&
                        gap in (stage.width / 110f)..(stage.width / 45f) && abs(centre - stage.center.x) <= 2f &&
                        centreOffset > 0f && centreOffset < (ada.height - mine.height) / 4f
                }
                val (ada, mine) = pictureBounds()
                ui.waitUntil(8_000) {
                    emit(0)
                    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val filled = listOf(ada, mine).all { picture ->
                            Color.red(screenshot.getPixel(picture.center.x.roundToInt(), picture.center.y.roundToInt())) > 175
                        }
                        if (filled) File(context.getExternalFilesDir("ui-proof"), "paired-mixed-left.png").outputStream().use {
                            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        filled
                    } finally { screenshot.recycle() }
                }
                scenario.onActivity { assertEquals(renderers, videoTextures(it.window.decorView)) }
            }
        } finally {
            sources.forEach { it.capturerObserver.onCapturerStopped() }
            tracks.forEach { it.dispose() }
            sources.forEach { it.dispose() }
            factory.dispose()
            egl.release()
        }
    }

    @Test fun portraitThumbnailGivesTheScreenShareTheSameStage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val source = factory.createVideoSource(false)
        val track = factory.createVideoTrack("camera", source)
        val selfSource = factory.createVideoSource(false)
        val selfTrack = factory.createVideoTrack("self-camera", selfSource)
        val shareSource = factory.createVideoSource(true)
        val shareTrack = factory.createVideoTrack("presentation", shareSource)
        val camera = "22".repeat(32)
        val presenter = "33".repeat(32)
        val self = "44".repeat(32)
        val cameraPane = TileTrack("camera-device", track.id(), Roles.CAMERA)
        val selfPane = TileTrack("self-device", selfTrack.id(), Roles.CAMERA)
        val sharePane = TileTrack("presenter-device", shareTrack.id(), Roles.SCREEN)
        val state = RoomState(roomId = "call", onCall = true, selfParticipant = self, selfDevice = selfPane.device,
            micOn = true, micMuted = true, tiles = listOf(
            ParticipantTile(camera, false, 1, listOf(cameraPane), null, false, name = "Mac Portrait"),
            ParticipantTile(presenter, false, 1, listOf(sharePane), null, false, name = "Rowan"),
            ParticipantTile(self, true, 1, listOf(selfPane), selfPane.device, true, name = "Alex"),
        ))
        val videos = listOf(cameraPane to track, selfPane to selfTrack, sharePane to shareTrack)
            .associate { (pane, video) -> "${pane.device}|${pane.role}" to video }
        val sources = listOf(source, selfSource, shareSource)
        sources.forEach { it.capturerObserver.onCapturerStarted(true) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CallView(state, videos, egl, remember { CallChrome() },
                            CallLayoutChoice.AUTOMATIC, swapped = false, onSwap = {}, hideSelf = false,
                            onExpandScreen = {}, onSetVolume = { _, _ -> }, alone = {},
                            modifier = Modifier.size(360.dp, 520.dp))
                    }
                } } }
                val thumbnail = ui.onNodeWithTag("call-thumbnail-$camera")
                val selfThumbnail = ui.onNodeWithTag("call-thumbnail-$self")
                val wide = thumbnail.fetchSemanticsNode().boundsInRoot.size
                val label = ui.onNodeWithText("Rowan’s screen")
                val stageLabel = label.fetchSemanticsNode().boundsInRoot
                lateinit var stage: TextureView
                scenario.onActivity { activity ->
                    stage = videoTextures(activity.window.decorView).maxBy { it.width * it.height }
                }
                fun assertStageUnchanged() {
                    assertEquals(stageLabel, label.fetchSemanticsNode().boundsInRoot)
                    scenario.onActivity { activity ->
                        assertSame(stage, videoTextures(activity.window.decorView).maxBy { it.width * it.height })
                    }
                }
                fun pushPortraits(shortSide: Int = 180) {
                    pushCameraFrame(source, rotation = 90, shortSide = shortSide, luminance = 110)
                    pushCameraFrame(selfSource, rotation = 90, shortSide = 144, luminance = 180)
                    pushCameraFrame(shareSource, rotation = 0)
                }
                ui.waitUntil(8_000) {
                    pushPortraits()
                    thumbnail.fetchSemanticsNode().boundsInRoot.width <= wide.width * 0.65f &&
                        selfThumbnail.fetchSemanticsNode().boundsInRoot.width <= wide.width * 0.5f
                }
                assertEquals(wide.height, thumbnail.fetchSemanticsNode().boundsInRoot.height)
                assertStageUnchanged()
                fun assertReadable(name: String, card: SemanticsNodeInteraction) {
                    val node = ui.onNodeWithText(name, useUnmergedTree = true).assertIsDisplayed()
                    val layouts = mutableListOf<TextLayoutResult>()
                    node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                    val picture = card.fetchSemanticsNode().boundsInRoot
                    val label = node.fetchSemanticsNode().boundsInRoot
                    val layout = layouts.single()
                    val lastLine = layout.lineCount - 1
                    assertTrue("$name fits without clipping in $picture. Label $label, layout ${layout.size}, ${layout.lineCount} lines",
                        !layout.isLineEllipsized(lastLine) && layout.getLineEnd(lastLine, visibleEnd = true) == name.length)
                    assertTrue("$name stays with its thumbnail", label.left >= picture.left && label.right <= picture.right && label.bottom <= picture.bottom)
                }
                assertReadable("Mac Portrait", thumbnail)
                assertReadable("You", selfThumbnail)
                ui.onNodeWithTag("audio-Mac Portrait microphone", useUnmergedTree = true)
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
                ui.onNodeWithTag("audio-Alex microphone", useUnmergedTree = true)
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Muted"))
                // A taller phone still keeps 75% of its source height and reserves its visible width.
                ui.waitUntil(8_000) {
                    pushPortraits(shortSide = 144)
                    val card = thumbnail.fetchSemanticsNode().boundsInRoot
                    abs(card.width / card.height - .60f) < .02f
                }
                assertEquals(wide.height, thumbnail.fetchSemanticsNode().boundsInRoot.height)
                assertStageUnchanged()
                assertReadable("Mac Portrait", thumbnail)
                assertReadable("You", selfThumbnail)
                ui.waitUntil(8_000) {
                    pushCameraFrame(source, rotation = 0)
                    thumbnail.fetchSemanticsNode().boundsInRoot.size == wide
                }
                assertStageUnchanged()
            }
        } finally {
            sources.forEach { it.capturerObserver.onCapturerStopped() }
            videos.values.forEach { it.dispose() }
            sources.forEach { it.dispose() }
            factory.dispose()
            egl.release()
        }
    }

    @Test fun turningTheCallKeepsTheScreenAndSpeakerStageSurfaces() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        try {
            for (role in listOf(Roles.SCREEN, Roles.CAMERA)) {
                val source = factory.createVideoSource(role == Roles.SCREEN)
                val track = factory.createVideoTrack(role, source)
                val pane = TileTrack("presenter-device", track.id(), role)
                val state = RoomState(roomId = "call", onCall = true, tiles = listOf(
                    ParticipantTile("22".repeat(32), false, 1, listOf(pane), null, false, name = "Rowan"),
                    ParticipantTile("33".repeat(32), false, 1, emptyList(), null, false, name = "Ada"),
                ))
                source.capturerObserver.onCapturerStarted(true)
                try {
                    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                        val upright = DpSize(320.dp, 470.dp)
                        val wide = DpSize(400.dp, 270.dp)
                        var size by mutableStateOf(upright)
                        scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                            CallView(state, mapOf("${pane.device}|${pane.role}" to track), egl, remember { CallChrome() },
                                CallLayoutChoice.SPEAKER, swapped = false, onSwap = {}, hideSelf = false,
                                onExpandScreen = {}, onSetVolume = { _, _ -> }, alone = {},
                                modifier = Modifier.size(size).testTag("resizable-call"))
                        } } }
                        ui.waitUntil(8_000) {
                            pushCameraFrame(source, rotation = 0)
                            !ui.onAllNodesWithText("Connecting video…").fetchSemanticsNodes().any() &&
                                ui.onAllNodesWithTag("resizable-call").fetchSemanticsNodes().isNotEmpty()
                        }

                        lateinit var original: TextureView
                        lateinit var surface: SurfaceTexture
                        scenario.onActivity { activity ->
                            original = videoTextures(activity.window.decorView).single()
                            surface = checkNotNull(original.surfaceTexture) { "The $role surface has drawn before turning" }
                        }
                        for (next in listOf(wide, upright)) {
                            ui.runOnIdle { size = next }
                            val bounds = ui.onNodeWithTag("resizable-call").fetchSemanticsNode().boundsInRoot
                            assertEquals(next.width > next.height, bounds.width > bounds.height)
                            scenario.onActivity { activity ->
                                assertSame("$role keeps the same native renderer", original, videoTextures(activity.window.decorView).single())
                                assertSame("$role keeps its live surface", surface, original.surfaceTexture)
                            }
                        }
                    }
                } finally {
                    source.capturerObserver.onCapturerStopped()
                    track.dispose()
                    source.dispose()
                }
            }
        } finally {
            factory.dispose()
            egl.release()
        }
    }

    @Test fun galleryKeepsTheLiveCameraWhenItMovesToAnotherRow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val source = factory.createVideoSource(false)
        val track = factory.createVideoTrack("gallery-resize-camera", source)
        val self = "11".repeat(32)
        val guest = "22".repeat(32)
        val camera = "33".repeat(32)
        val pane = TileTrack("camera-device", track.id(), Roles.CAMERA)
        val state = RoomState(roomId = "call", onCall = true, tiles = listOf(
            ParticipantTile(self, true, 1, emptyList(), null, false, name = "You"),
            ParticipantTile(guest, false, 1, emptyList(), null, false, name = "Rowan"),
            ParticipantTile(camera, false, 1, listOf(pane), null, false, name = "Ada"),
        ))
        val narrow = DpSize(205.dp, 625.dp)
        val wide = DpSize(370.dp, 270.dp)
        var size by mutableStateOf(narrow)
        source.capturerObserver.onCapturerStarted(true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                    CallView(state, mapOf("${pane.device}|${pane.role}" to track), egl, remember { CallChrome() },
                        CallLayoutChoice.GALLERY, swapped = false, onSwap = {}, hideSelf = false,
                        onExpandScreen = {}, onSetVolume = { _, _ -> }, alone = {}, modifier = Modifier.size(size))
                } } }
                fun bounds(id: String) = ui.onNodeWithTag("gallery-$id").fetchSemanticsNode().boundsInWindow
                fun rowOrder() = listOf(self, guest, camera).map { bounds(it).top }.distinct().size
                fun cameraIsVisible(): Boolean {
                    val tile = bounds(camera)
                    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val pixel = screenshot.getPixel(
                            (tile.left + tile.width * .25f).roundToInt(),
                            (tile.top + tile.height * .25f).roundToInt(),
                        )
                        return Color.red(pixel) > 175 && abs(Color.red(pixel) - Color.blue(pixel)) < 5
                    } finally { screenshot.recycle() }
                }
                fun surface(view: View): Any? = when (view) {
                    is TextureView -> view.surfaceTexture
                    is SurfaceViewRenderer -> view.holder.surface.takeIf { it.isValid }
                    else -> null
                }
                assertEquals(3, rowOrder())
                ui.waitUntil(8_000) {
                    pushCameraFrame(source, rotation = 0)
                    cameraIsVisible()
                }
                lateinit var original: View
                lateinit var originalSurface: Any
                scenario.onActivity { activity ->
                    original = videoRenderers(activity.window.decorView).single()
                    originalSurface = checkNotNull(surface(original))
                }
                // Withhold new frames so a newly mounted renderer cannot hide the interruption.
                for ((next, rows) in listOf(wide to 2, narrow to 3)) {
                    ui.runOnIdle { size = next }
                    assertEquals(rows, rowOrder())
                    scenario.onActivity { activity ->
                        assertSame("Ada keeps her renderer across rows", original, videoRenderers(activity.window.decorView).single())
                        assertSame("Ada keeps her drawn surface across rows", originalSurface, surface(original))
                    }
                    ui.waitUntil(3_000) { cameraIsVisible() }
                }
            }
        } finally {
            source.capturerObserver.onCapturerStopped()
            track.dispose()
            source.dispose()
            factory.dispose()
            egl.release()
        }
    }

    private fun videoTextures(view: View): List<TextureView> = videoRenderers(view).filterIsInstance<TextureView>()

    private fun videoRenderers(view: View): List<View> = when (view) {
        is TextureView, is SurfaceViewRenderer -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { videoRenderers(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun pushCameraFrame(source: VideoSource, rotation: Int, shortSide: Int = 180, luminance: Int = 220) {
        val buffer = JavaI420Buffer.allocate(320, shortSide)
        for (i in 0 until buffer.dataY.capacity()) buffer.dataY.put(i, luminance.toByte())
        for (plane in listOf(buffer.dataU, buffer.dataV)) {
            for (i in 0 until plane.capacity()) plane.put(i, 128.toByte())
        }
        val frame = VideoFrame(buffer, rotation, System.nanoTime())
        try { source.capturerObserver.onFrameCaptured(frame) } finally { frame.release() }
    }

    @Test fun profileIdentityAndExplicitAudioHandoffAppearInPrivateCall() {
        val self = "11".repeat(32); val other = "22".repeat(32); val device = "33".repeat(32)
        var handoffs = 0
        var state by mutableStateOf(RoomState(roomId = "44".repeat(32), name = "Alex and Rowan", selfParticipant = self,
            selfDevice = device, relaysUp = 2, relaysTotal = 2, privateConversation = true, profilesEnabled = true, listeningHere = false, onCall = true,
            profiles = mapOf(other to PublicProfile("Rowan", null, 1, "55".repeat(32))),
            tiles = listOf(ParticipantTile(self, true, 2, emptyList(), null, false), ParticipantTile(other, false, 1, listOf(TileTrack("66".repeat(32), "remote-camera", Roles.CAMERA)), "66".repeat(32), false))))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                    modifier = Modifier.fillMaxSize(), chat = { Text("Private chat") },
                    onUseHere = { choice -> if (choice == CallRoleChoice.MIC_AND_SOUND) { handoffs++; state = state.copy(listeningHere = true) } })
            } } }
            ui.onNodeWithText("Return").performClick()
            // One other person: they fill the call, name and short key on
            // the stage, and nothing needs scrolling to.
            ui.onNodeWithText("Rowan").assertIsDisplayed()
            // No key on the call itself: it is in the person's sheet.
            ui.onNodeWithText(shortNpub(other)).assertDoesNotExist()
            ui.onNodeWithText("Connecting video…").assertIsDisplayed()
            ui.onNodeWithText("Rowan").performClick()
            ui.onNodeWithText(npubOf(other)).assertIsDisplayed()
            ui.onNodeWithText("Done").performClick()
            ui.mainClock.advanceTimeBy(500)
            ui.waitForIdle()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val screenshot = instrumentation.uiAutomation.takeScreenshot()
            File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), "private-call-identity.png")
                .outputStream().use { screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            screenshot.recycle()
            // Splitting the two is offered, but second to moving both.
            ui.onNodeWithText("Mic only").assertIsDisplayed()
            ui.onNodeWithText("Sound only").assertIsDisplayed()
            ui.onNodeWithText("Use mic and sound here").performClick()
            ui.runOnIdle { assertEquals(1, handoffs) }
            ui.onNodeWithText("Call audio is on another of your devices").assertDoesNotExist()
        }
    }
    @Test fun leaveCallIsReachableFromCallAndChatWithoutLeavingTheRoom() {
        var left = 0; var joined = 0; var roomLeft = 0
        // On the call and declared, with somebody else's device on it too, so
        // leaving offers to rejoin rather than to start a fresh one. "On the
        // call" is membership now, never "the engine is running" - see
        // ui/room/CallStance.kt.
        var state by mutableStateOf(
            RoomState(
                roomId = "77".repeat(32), selfParticipant = "11".repeat(32), name = "Call controls",
                micOn = true, onCall = true, callOtherDevices = 1,
            ),
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, { roomLeft++ },
                    modifier = Modifier.fillMaxSize(), chat = { Text("Chat is still here") },
                    onLeaveCall = { left++; state = state.copy(onCall = false, mediaRunning = false, micOn = false) },
                    onJoinCall = { joined++; state = state.copy(onCall = true, mediaRunning = true) })
            } } }
            // Reading the chat on the call: the bar says so and carries Leave.
            ui.onNodeWithText("Leave").assertIsDisplayed()
            ui.onNodeWithText("Return").performClick()
            ui.onNodeWithContentDescription("Leave call").assertIsDisplayed().performClick()
            ui.onNodeWithText("Chat is still here").assertIsDisplayed()
            ui.onNodeWithText("Return").assertDoesNotExist()
            // Somebody else is still on it, so the banner offers to join again.
            ui.onNodeWithText("Join").assertIsDisplayed().performClick()
            ui.onNodeWithContentDescription("Leave call").assertIsDisplayed()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val screenshot = instrumentation.uiAutomation.takeScreenshot()
            File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), "leave-call-visible.png")
                .outputStream().use { screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            screenshot.recycle()
            ui.onAllNodesWithText("Chat").onFirst().performClick()
            ui.onNodeWithText("Leave").assertIsDisplayed().performClick()
            ui.runOnIdle { assertEquals(2, left); assertEquals(1, joined); assertEquals(0, roomLeft) }
        }
    }

}
