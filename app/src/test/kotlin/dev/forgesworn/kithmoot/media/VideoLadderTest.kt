package dev.forgesworn.kithmoot.media

import android.os.PowerManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoLadderTest {
    @Test fun `effect frames are limited before processing and raw video restores audience quality`() {
        val cool = PowerManager.THERMAL_STATUS_NONE
        for (rung in listOf(VideoLadder.FULL, VideoLadder.MEDIUM, VideoLadder.SMALL)) {
            assertEquals(CameraFormat(640, 360, 15), rung.cameraFormat(true, false, cool))
            assertEquals(CameraFormat(rung.width, rung.height, rung.fps), rung.cameraFormat(false, false, cool))
        }
    }

    @Test fun `battery saver and rising heat cap raw video and severe heat reduces effects too`() {
        val full = VideoLadder.FULL
        assertEquals(CameraFormat(640, 360, 15), full.cameraFormat(false, true, PowerManager.THERMAL_STATUS_NONE))
        assertEquals(CameraFormat(480, 270, 12), full.cameraFormat(false, false, PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(CameraFormat(480, 270, 10), full.cameraFormat(true, false, PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(CameraFormat(480, 270, 10), full.cameraFormat(false, true, PowerManager.THERMAL_STATUS_CRITICAL))
    }

    @Test fun `light throttling cuts work even with effects without increasing smaller cameras`() {
        val light = PowerManager.THERMAL_STATUS_LIGHT
        for (effects in listOf(true, false)) for (saver in listOf(true, false)) {
            for (rung in listOf(VideoLadder.FULL, VideoLadder.MEDIUM, VideoLadder.SMALL, VideoLadder.CONFERENCE)) {
                assertEquals(CameraFormat(480, 270, 12), rung.cameraFormat(effects, saver, light))
            }
            assertEquals(CameraFormat(320, 180, 10), VideoLadder.LARGE.cameraFormat(effects, saver, light))
        }
    }

    @Test fun `a one-to-one call keeps the camera as captured`() {
        assertEquals(VideoLadder.FULL, VideoLadder.rungFor(0))
        assertEquals(VideoLadder.FULL, VideoLadder.rungFor(1))
        assertEquals(VideoRung(1280, 720, 30, 1_200_000), VideoLadder.FULL)
    }

    @Test fun `a small group steps down once and a larger one again`() {
        assertEquals(VideoLadder.MEDIUM, VideoLadder.rungFor(2))
        assertEquals(VideoLadder.MEDIUM, VideoLadder.rungFor(3))
        assertEquals(VideoLadder.SMALL, VideoLadder.rungFor(4))
        assertEquals(VideoLadder.SMALL, VideoLadder.rungFor(7))
        assertEquals(VideoRung(480, 270, 12, 240_000), VideoLadder.rungFor(8))
        assertEquals(VideoRung(320, 180, 10, 120_000), VideoLadder.rungFor(16))
        for (n in 1..31) assertTrue(VideoLadder.rungFor(n).maxBitrateBps * n < 4_000_000)
    }

    @Test fun `every rung costs less than the one above it`() {
        val rungs = listOf(VideoLadder.FULL, VideoLadder.MEDIUM, VideoLadder.SMALL, VideoLadder.CONFERENCE, VideoLadder.LARGE)
        for ((above, below) in rungs.zipWithNext()) {
            assertTrue(below.width * below.height < above.width * above.height)
            assertTrue(below.fps <= above.fps)
            assertTrue(below.maxBitrateBps < above.maxBitrateBps)
        }
    }

    @Test fun `only the camera is capped`() {
        assertTrue(isCameraTrackId("camera-1f2e3d"))
        assertFalse(isCameraTrackId("screen-1f2e3d"))
        assertFalse(isCameraTrackId("mic-1f2e3d"))
        assertFalse(isCameraTrackId("camera"))
    }
}
