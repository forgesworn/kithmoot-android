package dev.forgesworn.kithmoot.ui

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.media.*
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.ui.room.*
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CallTileAudioUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val self = "11".repeat(32)
    private val other = "22".repeat(32)
    private val me = ParticipantTile(self, true, 1, emptyList(), "phone", true, name = "Alex")
    private val peer = ParticipantTile(other, false, 1, emptyList(), "laptop", false, name = "Rowan")
    private val trace = listOf(0f, -0.04f, 0.02f, -0.16f, 0.22f, -0.08f, 0.03f, 0f)
    private fun meter(name: String) = ui.onNodeWithTag("audio-$name microphone", useUnmergedTree = true)
    private fun audio(local: Double?, remote: Double?) = CallAudioActivity(local,
        if (local == null) emptyList() else trace,
        remote?.let { mapOf("laptop" to AudioReading(it, trace)) } ?: emptyMap(), "call")
    private fun screenshot(name: String) {
        val file = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, name)
        file.outputStream().use { ui.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun alternating_speakers_keep_their_audio_strip_and_picture_in_place() {
        val levels = MutableStateFlow(audio(0.0, 0.2))
        var state by mutableStateOf(RoomState(roomId = "call", selfParticipant = self, selfDevice = "phone",
            onCall = true, micOn = true, speaking = setOf(other), tiles = listOf(me, peer)))
        var dark by mutableStateOf(false)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme(darkTheme = dark) {
                RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {}, modifier = Modifier.fillMaxSize(),
                    chat = { Text("Chat here") }, audioActivity = levels)
            } } }
            ui.onNodeWithText("Return").performClick()
            val stage = ui.onNodeWithTag("call-video-stage").fetchSemanticsNode().boundsInRoot
            val bounds = listOf("Alex", "Rowan").associateWith { meter(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
            val names = listOf("Alex (you)", "Rowan").associateWith { ui.onNodeWithText(it).fetchSemanticsNode().boundsInRoot }
            for (speakers in listOf(setOf(self), setOf(self, other), emptySet(), setOf(other))) {
                ui.runOnIdle {
                    state = state.copy(speaking = speakers)
                    levels.value = audio(if (self in speakers) 0.2 else 0.0, if (other in speakers) 0.2 else 0.0)
                }
                assertEquals(stage, ui.onNodeWithTag("call-video-stage").fetchSemanticsNode().boundsInRoot)
                for ((name, before) in bounds) assertEquals("$name's mic moved", before, meter(name).fetchSemanticsNode().boundsInRoot)
                for ((name, before) in names) assertEquals("$name's label moved", before, ui.onNodeWithText(name).fetchSemanticsNode().boundsInRoot)
                meter("Alex").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, if (self in speakers) "Speaking" else "Quiet"))
                meter("Rowan").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, if (other in speakers) "Speaking" else "Quiet"))
                ui.onNodeWithContentDescription("Microphone").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"))
                ui.onAllNodesWithContentDescription("Muted", useUnmergedTree = true).assertCountEquals(0)
            }
            ui.onNodeWithTag("audio-Incoming audio").assertDoesNotExist()
            screenshot("call-tile-audio-portrait.png")
            ui.runOnIdle { dark = true }
            for ((name, before) in bounds) assertEquals(before, meter(name).fetchSemanticsNode().boundsInRoot)
            screenshot("call-tile-audio-dark.png")
            ui.runOnIdle { state = state.copy(tiles = listOf(me, peer.copy(micMuted = true))) }
            meter("Rowan").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Muted"))
            meter("Alex").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Quiet"))
            ui.onNodeWithContentDescription("Muted", useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test fun two_people_have_a_larger_floating_preview_that_clears_the_other_callers_label() {
        val withCamera = peer.copy(micMuted = true, videos = listOf(TileTrack("laptop", "camera", Roles.CAMERA)))
        val state = RoomState(roomId = "call", selfParticipant = self, selfDevice = "phone", onCall = true,
            tiles = listOf(me, withCamera))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {}, {}, modifier = Modifier.fillMaxSize(),
                    chat = { Text("Chat here") })
            } } }
            ui.onNodeWithText("Return").performClick()
            val stage = ui.onNodeWithTag("call-video-stage").fetchSemanticsNode().boundsInRoot
            val preview = ui.onNodeWithTag("call-floating-picture").assertIsDisplayed()
            val participantLabel = ui.onNode(hasText("Rowan") and hasClickAction())
            val muteBadge = ui.onNodeWithContentDescription("Muted", useUnmergedTree = true)
            fun assertClear(position: String) {
                val picture = preview.fetchSemanticsNode().boundsInRoot
                assertTrue(picture.width >= stage.width * .38f)
                assertTrue(picture.left >= stage.left && picture.right <= stage.right && picture.bottom <= stage.bottom)
                val label = participantLabel.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val muted = muteBadge.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertFalse("The preview $position covers the other caller's label", picture.overlaps(label))
                assertFalse("The preview $position covers the other caller's mute badge", picture.overlaps(muted))
            }
            for (corner in listOf("bottom right", "bottom left", "top left", "top right")) {
                val moves = preview.fetchSemanticsNode().config[SemanticsActions.CustomActions]
                val move = moves.single { it.label == "Move my picture to the $corner" }
                ui.runOnIdle { assertTrue(move.action()) }
                if (corner == "bottom left") screenshot("two-person-lower-left-preview.png")
                assertClear("in the $corner")
            }
            val topRight = preview.fetchSemanticsNode().boundsInRoot
            val towardLowerCentre = Offset(
                stage.center.x - topRight.center.x,
                stage.bottom - topRight.bottom - stage.height * .04f,
            )
            preview.performTouchInput {
                down(center)
                moveBy(towardLowerCentre * .25f)
                moveBy(towardLowerCentre * .75f)
            }
            val lowerCentre = preview.fetchSemanticsNode().boundsInRoot
            assertTrue(lowerCentre.left < stage.center.x && lowerCentre.right > stage.center.x &&
                lowerCentre.center.y > stage.center.y)
            assertClear("while dragging across the lower centre")
            preview.performTouchInput { moveBy(Offset(stage.left - lowerCentre.left + stage.width * .03f, 0f)) }
            val lowerLeft = preview.fetchSemanticsNode().boundsInRoot
            assertTrue(lowerLeft.center.x < lowerCentre.center.x && lowerLeft.center.y > stage.center.y)
            assertClear("while dragging to the lower left")
            preview.performTouchInput { up() }
            assertClear("after dragging")
            screenshot("two-person-larger-self-view.png")
        }
    }

    @Test fun three_people_can_switch_between_gallery_and_speaker() {
        val third = peer.copy(participant = "33".repeat(32), micDevice = "tablet", name = "Toni")
        val withCamera = peer.copy(videos = listOf(TileTrack("laptop", "camera", Roles.CAMERA)))
        val state = RoomState(roomId = "call", selfParticipant = self, selfDevice = "phone", onCall = true,
            speaking = setOf(other), tiles = listOf(me, withCamera, third))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {}, {}, modifier = Modifier.fillMaxSize(),
                    chat = { Text("Chat here") })
            } } }
            ui.onNodeWithText("Return").performClick()
            fun openLayout() {
                ui.onNodeWithText("More").performClick()
                ui.onNodeWithText("Layout").performClick()
            }
            fun dismissLayout() { androidx.test.espresso.Espresso.pressBack() }
            val pin = SemanticsMatcher("Pin a thumbnail on the stage") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == "Show large"
            }
            val nameLabel = SemanticsMatcher("Show person details") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == "Who this is and their volume"
            }

            openLayout()
            ui.onNodeWithText("Automatic").assertIsDisplayed()
            ui.onNodeWithText("Speaker").performClick()
            dismissLayout()
            ui.onNode(pin, useUnmergedTree = true).assertIsDisplayed().performClick()
            ui.onNode(nameLabel and hasText("Toni")).assertIsDisplayed()

            openLayout()
            ui.onNodeWithText("Gallery").performClick()
            dismissLayout()
            ui.onNode(pin, useUnmergedTree = true).assertDoesNotExist()
            ui.onNode(hasTestTag("gallery-$other")).assertIsDisplayed()
            ui.onNode(hasTestTag("gallery-${third.participant}")).assertIsDisplayed()
            val sizes = state.tiles.map { ui.onNodeWithTag("gallery-${it.participant}").fetchSemanticsNode().boundsInRoot.size }
            assertEquals(1, sizes.distinct().size)
            screenshot("three-person-gallery.png")
        }
    }

    @Test fun crowded_gallery_keeps_the_selected_page_and_prioritises_speakers_on_page_one() {
        val guests = (1..31).map { index ->
            peer.copy(participant = index.toString(16).padStart(64, '0'), micDevice = "guest-$index", name = "Guest $index")
        }
        var state by mutableStateOf(RoomState(roomId = "call", selfParticipant = self, selfDevice = "phone",
            onCall = true, speaking = setOf(guests.last().participant), tiles = listOf(me) + guests))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {}, {}, modifier = Modifier.fillMaxSize(),
                    chat = { Text("Chat here") })
            } } }
            ui.onNodeWithText("Return").performClick()
            ui.onNodeWithText("Page 1 of", substring = true).assertIsDisplayed()
            ui.waitUntil(timeoutMillis = 5_000) {
                ui.onAllNodesWithTag("gallery-${guests.last().participant}").fetchSemanticsNodes().isNotEmpty()
            }
            val firstSize = ui.onNodeWithTag("gallery-$self").fetchSemanticsNode().boundsInRoot.size

            ui.onNodeWithContentDescription("Next page").performClick()
            ui.onNodeWithText("Page 2 of", substring = true).assertIsDisplayed()
            val pageTwo = ui.onAllNodes(SemanticsMatcher("gallery cards") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("gallery-") == true
            })
            val pageTwoTags = pageTwo.fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }
            ui.runOnIdle { state = state.copy(speaking = state.speaking + guests[29].participant) }
            ui.onNodeWithText("Page 2 of", substring = true).assertIsDisplayed()
            assertEquals(pageTwoTags, pageTwo.fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] })
            ui.onNodeWithContentDescription("Previous page").performClick()
            ui.waitUntil(timeoutMillis = 5_000) {
                ui.onAllNodesWithTag("gallery-${guests[29].participant}").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("Guest 30").assertIsDisplayed()
            ui.onNodeWithText("Guest 31").assertIsDisplayed()
            screenshot("crowded-gallery-page-one.png")
            while (ui.onAllNodesWithContentDescription("Next page").fetchSemanticsNodes().single()
                    .config.getOrNull(SemanticsProperties.Disabled) == null) {
                ui.onNodeWithContentDescription("Next page").performClick()
            }
            val cards = ui.onAllNodes(SemanticsMatcher("gallery cards") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("gallery-") == true
            }).fetchSemanticsNodes()
            assertEquals(listOf(firstSize), cards.map { it.boundsInRoot.size }.distinct())
            screenshot("crowded-gallery-final-page.png")
        }
    }

    @Test fun large_text_gallery_names_an_off_page_speaker_without_moving_the_tiles() {
        val guests = (1..20).map { index ->
            peer.copy(participant = index.toString(16).padStart(64, '0'), micDevice = "guest-$index", name = "Guest $index")
        }
        var state by mutableStateOf(RoomState(roomId = "call", selfParticipant = self, selfDevice = "phone",
            onCall = true, tiles = listOf(me) + guests))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                val density = androidx.compose.ui.platform.LocalDensity.current
                CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 1.8f)) {
                    androidx.compose.foundation.layout.Box(Modifier.width(320.dp)) {
                        RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {}, {},
                            modifier = Modifier.fillMaxSize(), chat = { Text("Chat here") })
                    }
                }
            } } }
            ui.onNodeWithText("Return").performClick()
            ui.onNode(hasText("Next") or hasContentDescription("Next page")).performClick()
            val page = ui.onNodeWithText("Page 2 of", substring = true)
            val cards = ui.onAllNodes(SemanticsMatcher("gallery cards") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("gallery-") == true
            })
            val before = cards.fetchSemanticsNodes().map { it.boundsInRoot }
            val speaker = guests.last()
            ui.onNodeWithTag("gallery-${speaker.participant}").assertDoesNotExist()
            val hiddenSpeaker = ui.onNodeWithText("Speaking: ${speaker.name}")
            hiddenSpeaker.assertDoesNotExist()

            ui.runOnIdle { state = state.copy(speaking = setOf(speaker.participant)) }
            hiddenSpeaker.assertIsDisplayed()
            page.assertIsDisplayed()
            assertEquals(before, cards.fetchSemanticsNodes().map { it.boundsInRoot })
            screenshot("crowded-gallery-off-page-speaker.png")

            ui.runOnIdle { state = state.copy(speaking = emptySet()) }
            ui.waitUntil(timeoutMillis = 4_000) {
                ui.onAllNodesWithText("Speaking: ${speaker.name}").fetchSemanticsNodes().isEmpty()
            }
            page.assertIsDisplayed()
            assertEquals(before, cards.fetchSemanticsNodes().map { it.boundsInRoot })
        }
    }

    @Test fun narrow_phone_with_large_text_keeps_both_meters_inside_the_video_above_controls() {
        val levels = MutableStateFlow(audio(0.2, 0.0))
        val state = RoomState(roomId = "call", selfParticipant = self, selfDevice = "phone",
            onCall = true, micOn = true, speaking = setOf(self), tiles = listOf(me, peer))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                val density = androidx.compose.ui.platform.LocalDensity.current
                CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 1.8f)) {
                    androidx.compose.foundation.layout.Box(Modifier.width(320.dp)) {
                        RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {}, modifier = Modifier.fillMaxSize(),
                            chat = { Text("Chat here") }, audioActivity = levels)
                    }
                }
            } } }
            ui.onNodeWithText("Return").performClick()
            val stage = ui.onNodeWithTag("call-video-stage").fetchSemanticsNode().boundsInRoot
            for (name in listOf("Alex", "Rowan")) {
                val bounds = meter(name).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue("$name meter escaped its video area", bounds.left >= stage.left && bounds.right <= stage.right && bounds.bottom <= stage.bottom)
            }
            screenshot("call-tile-audio-large-text.png")
            for (label in listOf("Mute", "Camera", "Chat", "More", "Leave")) {
                val text = ui.onNodeWithText(label).assertIsDisplayed()
                assertTrue(text.fetchSemanticsNode().boundsInRoot.top >= stage.bottom)
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                assertEquals("$label must remain a readable single line", 1, layouts.single().lineCount)
                val layout = layouts.single()
                assertFalse("$label must not be ellipsised", layout.isLineEllipsized(0))
                assertFalse("$label must fit vertically", layout.didOverflowHeight)
                // Centre alignment can retain the wider cached paragraph's
                // origin. Compare glyph width with the displayed node width.
                val lineWidth = layout.getLineRight(0) - layout.getLineLeft(0)
                val nodeWidth = text.fetchSemanticsNode().boundsInRoot.width
                assertTrue("$label text width $lineWidth exceeds its $nodeWidth pixel node", lineWidth <= nodeWidth + 1f)
            }
        }
    }
}
