package org.autojs.feature.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HidConnectionSettingsTest {

    private val preset = HidConnectionSettings(
        transport = "network",
        centerUrl = "ws://preset:8765",
        token = "preset-token",
        deviceName = "preset-ble",
    )
    private val user = HidConnectionSettings(
        transport = "ble",
        centerUrl = "ws://user:8765",
        token = "user-token",
        deviceName = "user-ble",
    )

    @Test
    fun `script arguments win over user settings and preset`() {
        val resolved = HidSettingsResolver.resolve(
            mapOf("transport" to "usb", "centerUrl" to "ws://script:8765"),
            user,
            preset,
        )
        assertEquals("usb", resolved["transport"])
        assertEquals("ws://script:8765", resolved["centerUrl"])
        // Keys the script did not pass fall back to user settings.
        assertEquals("user-token", resolved["token"])
        assertEquals("user-ble", resolved["deviceName"])
    }

    @Test
    fun `no script arguments uses user settings over preset`() {
        val resolved = HidSettingsResolver.resolve(emptyMap(), user, preset)
        assertEquals("ble", resolved["transport"])
        assertEquals("ws://user:8765", resolved["centerUrl"])
    }

    @Test
    fun `no user settings falls back to packaging preset`() {
        val resolved = HidSettingsResolver.resolve(emptyMap(), null, preset)
        assertEquals("network", resolved["transport"])
        assertEquals("ws://preset:8765", resolved["centerUrl"])
        assertEquals("preset-token", resolved["token"])
    }

    @Test
    fun `nothing set falls back to usb default`() {
        val resolved = HidSettingsResolver.resolve(emptyMap(), null, null)
        assertEquals("usb", resolved["transport"])
    }

    @Test
    fun `blank script strings do not erase saved settings`() {
        val resolved = HidSettingsResolver.resolve(
            mapOf("transport" to "network", "centerUrl" to ""),
            user,
            preset,
        )
        assertEquals("network", resolved["transport"])
        assertEquals("ws://user:8765", resolved["centerUrl"])
    }

    @Test
    fun `blank user fields do not erase preset and centerUrl derives from cloud`() {
        val blankUser = HidConnectionSettings(transport = "network")
        val resolved = HidSettingsResolver.resolve(emptyMap(), blankUser, preset)
        assertEquals("ws://preset:8765", resolved["centerUrl"])
        val derived = HidSettingsResolver.resolve(
            mapOf("transport" to "network"), blankUser, null,
            cloudServerUrl = "ws://192.168.1.10:8766",
        )
        assertEquals("ws://192.168.1.10:8765", derived["centerUrl"])
        assertEquals(
            "wss://center.example:8765",
            HidSettingsResolver.deriveCenterUrl("wss://center.example:8766/cloud?x=1"),
        )
        assertEquals(null, HidSettingsResolver.deriveCenterUrl(""))
        assertEquals(null, HidSettingsResolver.deriveCenterUrl("http://host:8766"))
    }

    @Test
    fun `preset parses from project json and serializes back`() {
        val result = ProjectFeaturesParser.parseProjectJson(
            """
            {"features":{"hid":{"enabled":true,"transports":["usb","network"],
              "preset":{"transport":"network","centerUrl":"ws://172.16.100.211:8765",
                        "token":"abc","deviceName":"box","timeout":20000}}}}
            """.trimIndent(),
        )
        assertTrue(result.isClean)
        assertEquals(
            HidConnectionSettings("network", "ws://172.16.100.211:8765", "abc", "box", 20_000),
            result.features.hid.preset,
        )
        val roundTrip = ProjectFeaturesParser.parseFeaturesJson(result.features.toJson())
        assertEquals(result.features.hid.preset, roundTrip.features.hid.preset)
    }

    @Test
    fun `missing preset stays null and bad transport falls back to usb`() {
        val none = ProjectFeaturesParser.parseProjectJson(
            """{"features":{"hid":{"enabled":true}}}""",
        )
        assertNull(none.features.hid.preset)
        val bad = ProjectFeaturesParser.parseProjectJson(
            """{"features":{"hid":{"enabled":true,"preset":{"transport":"wifi"}}}}""",
        )
        assertEquals("usb", bad.features.hid.preset?.transport)
        assertTrue(bad.issues.isNotEmpty())
    }
}
