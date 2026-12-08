package io.github.gcbond.openhc.hotspot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ExternalHotspotConfigTest {
    @Test fun preservesNonDefaultChannelAndPhrases() {
        val config = ExternalHotspotConfig("思域 hotspot", "test phrase", 11)
        assertNull(config.problem())
        assertEquals(2462, config.frequencyMhz)
    }

    @Test fun rejectsParametersThatCannotBeSentOverTheProtocol() {
        assertNotNull(ExternalHotspotConfig("a##b", "pass1234", 6).problem())
        assertNotNull(ExternalHotspotConfig("test", "pass##1234", 6).problem())
        assertNotNull(ExternalHotspotConfig("test", "pass1234", 14).problem())
    }
}
