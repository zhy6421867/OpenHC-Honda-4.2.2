package io.github.gcbond.openhc.hotspot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RootHotspotDefaultsTest {
    @Test fun freshConfigMatchesTheV208DefaultsAndUsesWpa2() {
        val config = RootHotspotDefaults.fresh()
        assertEquals("Honda", config.ssid)
        assertEquals("12345678", config.password)
        assertEquals(6, config.channel)
        assertFalse(config.appleMarker)
        assertNull(config.problem())
        assertTrue("ssid=Honda\n" in config.hostapd())
        assertTrue("\nwpa=2\n" in config.hostapd())
        assertFalse(config.password in config.toString())
    }

    @Test fun keepsBothCredentialsForUsersWithTheOldGeneratedPassword() {
        val config = RootHotspotDefaults.resolve(null, "OldGenerated123")
        assertEquals("Honda-OpenHC", config.ssid)
        assertEquals("OldGenerated123", config.password)
    }

    @Test fun keepsSavedSettingsOnUpgrade() {
        val config = RootHotspotDefaults.resolve("MyHotspot", "CustomPassword", 11, appleMarker = true)
        assertEquals("MyHotspot", config.ssid)
        assertEquals("CustomPassword", config.password)
        assertEquals(11, config.channel)
        assertTrue(config.appleMarker)
    }
}
