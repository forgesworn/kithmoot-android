package dev.forgesworn.kithmoot.media

import android.os.PowerManager.THERMAL_STATUS_CRITICAL as critical
import android.os.PowerManager.THERMAL_STATUS_LIGHT as light
import android.os.PowerManager.THERMAL_STATUS_MODERATE as moderate
import android.os.PowerManager.THERMAL_STATUS_NONE as cool
import android.os.PowerManager.THERMAL_STATUS_SEVERE as severe
import kotlin.test.Test
import kotlin.test.assertEquals

class CameraCoolingTest {
    private val camera = CameraCooling()

    @Test fun `a warm first frame is limited and a hotter sample takes effect immediately`() {
        assertEquals(light, camera.update(light, 100_000))
        assertEquals(light, camera.update(moderate, 102_000))
        assertEquals(severe, camera.update(critical, 104_000))
        assertEquals(severe, camera.update(null, 106_000))
        assertEquals(cool, CameraCooling().update(null, 106_000))
    }

    @Test fun `a brief improvement cannot flap quality or shorten the next recovery`() {
        assertEquals(light, camera.update(light, 0))
        for (t in 2_000L..90_000L step 2_000) assertEquals(light, camera.update(cool, t))
        assertEquals(light, camera.update(light, 90_500))
        for (t in 92_000L..180_000L step 2_000) assertEquals(light, camera.update(cool, t))
        assertEquals(light, camera.update(cool, 181_999))
        assertEquals(cool, camera.update(cool, 182_000))
        assertEquals(severe, camera.update(severe, 182_001))
    }

    @Test fun `each ceiling needs sustained relief but they can recover together`() {
        assertEquals(severe, camera.update(severe, 0))
        for (t in 2_000L..90_000L step 2_000) assertEquals(severe, camera.update(light, t))
        assertEquals(light, camera.update(moderate, 92_000))
        assertEquals(severe, camera.update(severe, 93_000))
        for (t in 94_000L..182_000L step 2_000) assertEquals(severe, camera.update(cool, t))
        assertEquals(cool, camera.update(cool, 184_000))
    }

    @Test fun `unavailable samples and time spent off camera cannot restore quality`() {
        assertEquals(severe, camera.update(severe, 0))
        for (t in 2_000L..90_000L step 2_000) assertEquals(severe, camera.update(cool, t))
        assertEquals(severe, camera.update(null, 91_000))
        assertEquals(severe, camera.update(cool, 92_000))
        assertEquals(severe, camera.update(cool, 300_000))
        for (t in 302_000L..388_000L step 2_000) assertEquals(severe, camera.update(cool, t))
        assertEquals(severe, camera.update(-1, 389_000))
        assertEquals(severe, camera.update(cool, 390_000))
        assertEquals(severe, camera.update(cool, 1_000))
        for (t in 3_000L..89_000L step 2_000) assertEquals(severe, camera.update(cool, t))
        assertEquals(cool, camera.update(cool, 91_000))
    }
}
