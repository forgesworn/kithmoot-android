package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.session.Roles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CallLayoutTest {

    @Test
    fun `a narrow mixed gallery fits both portraits and the landscape camera`() {
        val portrait = 9f / 16f
        val landscape = 16f / 9f
        val rows = requireNotNull(fittedGalleryRows(322, 380, 8, FITTED_GALLERY_MIN_CARD_WIDTH,
            listOf(portrait, landscape, portrait)))
        assertEquals(2, rows.size)
        assertTrue(rows.sumOf { it.height } + 8 <= 380)
        val boxes = rows.flatMap { row ->
            assertTrue(row.widths.sum() + (row.widths.size - 1) * 8 <= 322)
            row.widths.map { width ->
                assertTrue(width >= FITTED_GALLERY_MIN_CARD_WIDTH)
                width.toFloat() / row.height
            }
        }
        assertEquals(5f / 8f, boxes[0], .01f)
        assertEquals(1.5f, boxes[1], .01f)
        assertEquals(5f / 8f, boxes[2], .01f)
    }

    @Test
    fun `a gallery of portrait cameras fits the full pictures`() {
        val aspects = listOf(null, 9f / 20f, 9f / 16f, 9f / 20f)
        for ((width, height) in listOf(360 to 520, 720 to 360)) {
            val rows = requireNotNull(fittedGalleryRows(width, height, 8, FITTED_GALLERY_MIN_CARD_WIDTH, aspects))
            assertEquals(aspects.size, rows.sumOf { it.widths.size })
            assertTrue(rows.sumOf { it.height } + (rows.size - 1) * 8 <= height)
            assertTrue(rows.all { row -> row.widths.sum() + (row.widths.size - 1) * 8 <= width })
            for ((aspect, tile) in aspects.zip(rows.flatMap { row -> row.widths.map { it to row.height } })) {
                if (aspect != null) {
                    assertTrue(tile.first >= 88)
                    assertEquals(aspect, tile.first.toFloat() / tile.second, .01f)
                }
            }
        }
    }

    private fun person(id: String, self: Boolean = false, vararg roles: String) =
        ParticipantTile(id, self, 1, roles.map { TileTrack("$id-device", "$it-$id", it) }, null, false)

    private val me = person("me", self = true, Roles.CAMERA)
    private fun others(count: Int) = (1..count).map { person("p$it", false, Roles.CAMERA) }

    @Test
    fun `32 cameras can all be visited while the screen remains independent`() {
        val tiles = listOf(me) + others(30) + person("share", false, Roles.SCREEN)
            .copy(videos = listOf(TileTrack("share-camera", "cam", Roles.CAMERA), TileTrack("display", "s", Roles.SCREEN)))
        val ids = tiles.map { it.participant }
        val pages = CallGalleryPages()
        val seen = mutableSetOf<String>()
        for (i in 0..3) {
            val page = pages.update(ids, 9, i, emptyList())
            val hidden = offPageCameraDevices(tiles, ids.toSet() - page.visible.toSet())
            assertEquals(32 - page.visible.size, hidden.size)
            assertFalse("display" in hidden)
            assertEquals("share" !in page.visible, "share-camera" in hidden)
            seen.addAll(page.visible)
        }
        assertEquals(ids.toSet(), seen)
    }

    // --- choosing a layout by head count -------------------------------------

    @Test
    fun `alone puts your own picture on the stage`() {
        val arrangement = arrangeCall(listOf(me))
        assertEquals(CallLayoutMode.ALONE, arrangement.mode)
        assertEquals("me", arrangement.stage?.participant)
        assertNull(arrangement.floating)
    }

    @Test
    fun `one other person fills the screen and you float`() {
        val arrangement = arrangeCall(listOf(me) + others(1))
        assertEquals(CallLayoutMode.ONE_TO_ONE, arrangement.mode)
        assertEquals("p1", arrangement.stage?.participant)
        assertEquals("me", arrangement.floating?.participant)
    }

    @Test
    fun `tapping your picture swaps the two`() {
        val arrangement = arrangeCall(listOf(me) + others(1), swapped = true)
        assertEquals("me", arrangement.stage?.participant)
        assertEquals("p1", arrangement.floating?.participant)
    }

    @Test
    fun `hiding your picture leaves the other person alone on screen`() {
        val arrangement = arrangeCall(listOf(me) + others(1), hideSelf = true)
        assertEquals("p1", arrangement.stage?.participant)
        assertNull(arrangement.floating)
    }

    @Test
    fun `three and four people are an equal grid including your own tile`() {
        for (count in 2..3) {
            val arrangement = arrangeCall(listOf(me) + others(count))
            assertEquals(CallLayoutMode.GRID, arrangement.mode, "$count others")
            assertEquals(count + 1, arrangement.grid.size)
            assertEquals("me", arrangement.grid.first().participant)
            assertNull(arrangement.floating)
        }
    }

    @Test
    fun `five or more people put the active speaker on the stage`() {
        val arrangement = arrangeCall(listOf(me) + others(4), activeSpeaker = "p3")
        assertEquals(CallLayoutMode.SPEAKER, arrangement.mode)
        assertEquals("p3", arrangement.stage?.participant)
        assertEquals(listOf("p1", "p2", "p4", "me"), arrangement.strip.map { it.participant })
        assertNull(arrangement.floating)
    }

    @Test
    fun `a large call without a speaker yet leads with the first person`() {
        assertEquals("p1", arrangeCall(listOf(me) + others(5)).stage?.participant)
    }

    @Test
    fun `a large call can ask for the grid instead`() {
        val arrangement = arrangeCall(listOf(me) + others(6), activeSpeaker = "p2", layout = CallLayoutChoice.GALLERY)
        assertEquals(CallLayoutMode.GRID, arrangement.mode)
        assertEquals(7, arrangement.grid.size)
        val hidden = arrangeCall(listOf(me) + others(6), layout = CallLayoutChoice.GALLERY, hideSelf = true)
        assertEquals(6, hidden.grid.size)
        assertTrue(hidden.grid.none { it.participant == "me" })
    }

    @Test
    fun `somebody's shared screen takes the stage and people go to the strip`() {
        val sharer = person("p2", false, Roles.CAMERA, Roles.SCREEN)
        val arrangement = arrangeCall(listOf(me, person("p1", false, Roles.CAMERA), sharer))
        assertEquals(CallLayoutMode.SHARE, arrangement.mode)
        assertEquals("p2", arrangement.stage?.participant)
        assertTrue(arrangement.stage!!.isScreen)
        assertEquals(listOf("p1", "p2", "me"), arrangement.strip.map { it.participant })
        assertNull(arrangement.floating)
    }

    @Test
    fun `your own share from this device is not put on your own stage`() {
        val sharingMe = person("me", true, Roles.CAMERA, Roles.SCREEN)
        val arrangement = arrangeCall(listOf(sharingMe) + others(1), selfDevice = "me-device")
        assertEquals(CallLayoutMode.ONE_TO_ONE, arrangement.mode)
        assertNull(stageableShare(listOf(sharingMe) + others(1), "me-device"))
    }

    @Test
    fun `a share from your other device is staged`() {
        val tiles = listOf(person("me", true, Roles.CAMERA, Roles.SCREEN)) + others(1)
        val arrangement = arrangeCall(tiles, selfDevice = "my-phone")
        assertEquals(CallLayoutMode.SHARE, arrangement.mode)
        assertEquals("me", arrangement.stage?.participant)
        assertEquals("me-device", arrangement.stage?.screen?.device)
        assertTrue(arrangement.stage!!.isScreen)
        assertEquals("me-device", stageableShare(tiles, "my-phone")?.screen?.device)
    }

    @Test
    fun `a share from your other device is staged when you are alone`() {
        val arrangement = arrangeCall(listOf(person("me", true, Roles.CAMERA, Roles.SCREEN)), selfDevice = "my-phone")
        assertEquals(CallLayoutMode.SHARE, arrangement.mode)
    }

    @Test
    fun `with two shares, this device's own is skipped and the other is staged`() {
        val mine = ParticipantTile("me", true, 2, listOf(
            TileTrack("here", "screen-here", Roles.SCREEN), TileTrack("there", "screen-there", Roles.SCREEN)),
            null, false)
        assertEquals("there", stageableShare(listOf(mine), "here")?.screen?.device)
    }

    @Test
    fun `another person's share is staged whatever this device is`() {
        val tiles = listOf(me, person("p1", false, Roles.SCREEN))
        val arrangement = arrangeCall(tiles, selfDevice = "me-device")
        assertEquals(CallLayoutMode.SHARE, arrangement.mode)
        assertEquals("p1", arrangement.stage?.participant)
    }

    @Test
    fun `another person's share wins over one from your other device`() {
        val tiles = listOf(person("me", true, Roles.SCREEN), person("p1", false, Roles.SCREEN))
        assertEquals("p1", stageableShare(tiles, "my-phone")?.participant)
    }

    @Test
    fun `every gallery fits its page and keeps natural card proportions`() {
        for ((width, height) in listOf(320f to 510f, 390f to 680f, 710f to 300f, 1280f to 710f)) {
            for (count in 1..32) {
                val grid = callGalleryGrid(width, height, count)
                val rows = (grid.capacity + grid.columns - 1) / grid.columns
                val pager = if (count > grid.capacity) CALL_GALLERY_PAGER_HEIGHT else 0
                assertTrue(grid.capacity in 1..minOf(9, count))
                assertTrue(grid.width * grid.columns + CALL_GALLERY_GAP * (grid.columns - 1) <= width + .01f)
                assertTrue(grid.height * rows + CALL_GALLERY_GAP * (rows - 1) + pager <= height + .01f)
                assertEquals(if (width > height) 1.5f else .8f, grid.width / grid.height, .01f)
                assertTrue(grid.width >= if (width > height) 128 else 118)
            }
        }
        assertEquals(2, callGalleryGrid(390f, 680f, 3).columns)
        assertEquals(2, callGalleryGrid(710f, 300f, 4).columns)
        val crowdedPhone = callGalleryGrid(390f, 650f, 32)
        assertEquals(6, crowdedPhone.capacity)
        assertTrue(crowdedPhone.width >= 152f)
        val largeText = callGalleryGrid(390f, 650f, 32, pagerHeight = 72f)
        assertEquals(4, largeText.capacity)
        assertTrue(largeText.width >= crowdedPhone.width)
    }

    @Test
    fun `every layout keeps all people reachable at every size from one to 32`() {
        for (count in 1..32) {
            val tiles = listOf(me) + others(count - 1)
            for (layout in CallLayoutChoice.entries) {
                val active = tiles.last().participant
                val result = arrangeCall(tiles, activeSpeaker = active, layout = layout)
                val shown = result.grid + result.strip + listOfNotNull(result.stage, result.floating)
                assertEquals(tiles.size, shown.size, "$count people in $layout")
                assertEquals(tiles.map { it.participant }.toSet(), shown.map { it.participant }.toSet())
                if (count >= 3 && layout == CallLayoutChoice.SPEAKER) {
                    assertEquals(active, result.stage?.participant, "$count people in Speaker")
                }
                if (count >= 3 && layout == CallLayoutChoice.GALLERY) {
                    assertEquals(CallLayoutMode.GRID, result.mode)
                    assertEquals(tiles.map { it.participant }, result.grid.map { it.participant })
                }
            }
        }
    }

    @Test
    fun `the speaker gets the first thumbnail while the presentation keeps the stage`() {
        val tiles = listOf(me, person("presenter", false, Roles.SCREEN)) + others(30)
        val result = arrangeCall(tiles, activeSpeaker = "p30", layout = CallLayoutChoice.GALLERY)

        assertEquals(CallLayoutMode.SHARE, result.mode)
        assertEquals("presenter", result.stage?.participant)
        assertEquals("p30", result.strip.first().participant)
        assertEquals(32, result.strip.map { it.participant }.distinct().size)
    }

    @Test
    fun `gallery pages keep every person reachable and bring the active speaker onto page one`() {
        val roster = (1..32).map { "p$it" }
        for ((width, height) in listOf(320f to 510f, 710f to 300f)) {
            val capacity = callGalleryGrid(width, height, roster.size).capacity
            val pages = CallGalleryPages()
            val first = pages.update(roster, capacity, 0, emptyList())
            val last = pages.update(roster, capacity, first.count - 1, listOf("p32"))
            assertTrue("p32" in last.visible)
            assertTrue("p32" in pages.update(roster, capacity, 0, listOf("p32")).visible)
            val shown = (0 until first.count).flatMap { pages.update(roster, capacity, it, listOf("p32")).visible }
            assertEquals(32, shown.size)
            assertEquals(roster.toSet(), shown.toSet())
        }
    }

    @Test
    fun `the gallery promotes sustained overlapping speakers and remembers recent turns`() {
        val roster = (1..32).map { "p$it" }
        val talkers = GallerySpeakerPriority()
        val pages = CallGalleryPages()
        val first = pages.update(roster, 6, 0, emptyList())
        val second = pages.update(roster, 6, 1, emptyList())
        val speaking = setOf("p31", "p32")

        assertEquals(emptyList<String>(), talkers.update(speaking, roster, 0))
        assertEquals(1_500L, talkers.recheckAt)
        assertEquals(emptyList<String>(), talkers.update(speaking + "p30", roster, 1_499))
        val priority = talkers.update(speaking, roster, 1_500)
        assertEquals(listOf("p31", "p32"), priority)
        assertNull(talkers.recheckAt)
        assertEquals(second, pages.update(roster, 6, 1, priority))
        val promoted = pages.update(roster, 6, 0, priority)
        assertEquals(first.visible.take(4), promoted.visible.take(4))
        assertEquals(speaking, promoted.visible.takeLast(2).toSet())

        assertEquals(listOf("p32", "p31"), talkers.update(setOf("p32"), roster, 2_000))
        assertEquals(listOf("p32"), talkers.update(emptySet(), roster - "p31", 3_000))
    }

    @Test
    fun `rotation and departures keep a visible tile on a deliberately selected page`() {
        val roster = (1..32).map { "p$it" }
        val pages = CallGalleryPages()
        val upright = pages.update(roster, 6, 3, emptyList())
        assertEquals("p19", upright.visible.first())
        val wide = pages.update(roster - "p19", 4, upright.index, listOf("p32"))
        assertTrue("p20" in wide.visible)
        assertFalse("p32" in wide.visible)
        val chosen = pages.update(roster - "p19", 4, 0, listOf("p32"))
        assertTrue("p32" in chosen.visible)
    }

    // --- active speaker ------------------------------------------------------

    @Test
    fun `the stage goes to the first talker and stays through a short interjection`() {
        val speaker = ActiveSpeaker(holdMs = 1_500)
        val present = listOf("a", "b", "c")
        assertEquals("b", speaker.update(setOf("b"), present, 0))
        // b pauses; c says "yes" for a second.
        assertEquals("b", speaker.update(setOf("c"), present, 1_000))
        assertEquals("b", speaker.update(setOf("c"), present, 2_000))
        assertEquals("b", speaker.update(emptySet(), present, 2_200))
    }

    @Test
    fun `somebody who keeps talking takes the stage after the hold`() {
        val speaker = ActiveSpeaker(holdMs = 1_500)
        val present = listOf("a", "b")
        speaker.update(setOf("a"), present, 0)
        assertEquals("a", speaker.update(setOf("b"), present, 1_000))
        assertEquals("a", speaker.update(setOf("b"), present, 2_400))
        assertEquals("b", speaker.update(setOf("b"), present, 2_500))
    }

    @Test
    fun `crosstalk leaves the stage where it is`() {
        val speaker = ActiveSpeaker(holdMs = 1_500)
        val present = listOf("a", "b")
        speaker.update(setOf("a"), present, 0)
        assertEquals("a", speaker.update(setOf("a", "b"), present, 100))
        assertEquals("a", speaker.update(setOf("a", "b"), present, 5_000))
    }

    @Test
    fun `only a waiting challenger needs the clock`() {
        val speaker = ActiveSpeaker(holdMs = 1_500)
        val present = listOf("a", "b")
        speaker.update(setOf("a"), present, 0)
        assertFalse(speaker.pending, "a settled stage needs no ticking")
        speaker.update(setOf("b"), present, 100)
        assertTrue(speaker.pending)
        speaker.update(setOf("b"), present, 1_600)
        assertFalse(speaker.pending, "the challenger took the stage")
        speaker.update(emptySet(), present, 1_700)
        assertFalse(speaker.pending)
    }

    @Test
    fun `a departing speaker hands the stage on at once`() {
        val speaker = ActiveSpeaker()
        speaker.update(setOf("a"), listOf("a", "b", "c"), 0)
        assertEquals("c", speaker.update(setOf("c"), listOf("b", "c"), 10))
        assertNull(speaker.update(emptySet(), emptyList(), 20))
    }

    // --- controls ------------------------------------------------------------

    @Test
    fun `controls hide only over video, with the window and without accessibility`() {
        assertTrue(controlsMayAutoHide(videoShowing = true, windowFocused = true, accessibilityOn = false))
        assertFalse(controlsMayAutoHide(videoShowing = false, windowFocused = true, accessibilityOn = false), "audio-only")
        assertFalse(controlsMayAutoHide(videoShowing = true, windowFocused = false, accessibilityOn = false), "a sheet is open")
        assertFalse(controlsMayAutoHide(videoShowing = true, windowFocused = true, accessibilityOn = true), "TalkBack")
    }

    // --- the floating picture ------------------------------------------------

    @Test
    fun `a dropped picture snaps to the corner of its half`() {
        val w = 1080f; val h = 2000f; val tw = 300f; val th = 400f
        assertEquals(Corner.TOP_LEFT, nearestCorner(100f, 100f, tw, th, w, h))
        assertEquals(Corner.TOP_RIGHT, nearestCorner(700f, 300f, tw, th, w, h))
        assertEquals(Corner.BOTTOM_LEFT, nearestCorner(0f, 1500f, tw, th, w, h))
        assertEquals(Corner.BOTTOM_RIGHT, nearestCorner(700f, 1500f, tw, th, w, h))
    }

    @Test
    fun `a flick carries the picture past the middle`() {
        val w = 1080f; val h = 2000f
        // Released just left of centre but flung right.
        assertEquals(Corner.TOP_RIGHT, nearestCorner(350f, 100f, 300f, 400f, w, h, velocityX = 3_000f))
        assertEquals(Corner.BOTTOM_LEFT, nearestCorner(100f, 700f, 300f, 400f, w, h, velocityY = 3_000f))
    }

    @Test
    fun `corner positions keep the margin and never go off screen`() {
        assertEquals(16f to 16f, cornerPosition(Corner.TOP_LEFT, 300f, 400f, 1080f, 2000f, 16f))
        assertEquals(764f to 1584f, cornerPosition(Corner.BOTTOM_RIGHT, 300f, 400f, 1080f, 2000f, 16f))
        assertEquals(0f to 0f, cornerPosition(Corner.BOTTOM_RIGHT, 300f, 400f, 200f, 300f, 16f))
    }

    @Test
    fun `a saved corner survives a round trip and junk falls back`() {
        for (corner in Corner.entries) assertEquals(corner, Corner.parse(corner.name))
        assertEquals(Corner.BOTTOM_RIGHT, Corner.parse(null))
        assertEquals(Corner.BOTTOM_RIGHT, Corner.parse("sideways"))
    }

    // --- the speaking cue ----------------------------------------------------

    @Test
    fun `speaking is thicker and solid, never colour alone`() {
        val quiet = speakingCue(false)
        val talking = speakingCue(true)
        assertTrue(talking.borderWidth > quiet.borderWidth)
        assertTrue(talking.solidLabel)
        assertFalse(quiet.solidLabel)
        assertEquals("Speaking", talking.stateDescription)
        assertNull(quiet.stateDescription)
    }

    @Test
    fun `the cue can be inverted in one place`() {
        assertTrue(speakingCue(false, inverted = true).solidLabel)
        assertFalse(speakingCue(true, inverted = true).solidLabel)
        assertEquals("Speaking", speakingCue(true, inverted = true).stateDescription)
    }
}
