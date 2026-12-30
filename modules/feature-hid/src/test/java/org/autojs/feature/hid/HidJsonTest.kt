package org.autojs.feature.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hello/screen auto-calibration geometry on the wire. */
class HidJsonTest {

    @Test
    fun helloCarriesRealSizeDensityInsetsAndRotation() {
        val json = HidJson.hello(
            7,
            HidScreenInfo(
                width = 1080,
                height = 2400,
                densityDpi = 480,
                statusBarHeight = 80,
                navigationBarHeight = 132,
                rotation = 0,
            ),
            "phone-1",
        )
        assertTrue(json.contains("\"cmd\":\"hello\""))
        assertTrue(json.contains("\"screenWidth\":1080"))
        assertTrue(json.contains("\"screenHeight\":2400"))
        assertTrue(json.contains("\"screenReal\":true"))
        assertTrue(json.contains("\"densityDpi\":480"))
        assertTrue(json.contains("\"statusBarHeight\":80"))
        assertTrue(json.contains("\"navigationBarHeight\":132"))
        assertTrue(json.contains("\"rotation\":0"))
    }

    @Test
    fun landscapeRotationSwapsAxes() {
        val info = HidScreenInfo(1080, 2400, rotation = 1).oriented()
        assertEquals(2400, info.width)
        assertEquals(1080, info.height)
        val json = HidJson.screen(8, HidScreenInfo(1080, 2400, rotation = 3))
        assertTrue(json.contains("\"screenWidth\":2400"))
        assertTrue(json.contains("\"screenHeight\":1080"))
    }

    @Test
    fun portraitRotationKeepsAxes() {
        val info = HidScreenInfo(1080, 2400, rotation = 0).oriented()
        assertEquals(1080, info.width)
        assertEquals(2400, info.height)
    }
}
