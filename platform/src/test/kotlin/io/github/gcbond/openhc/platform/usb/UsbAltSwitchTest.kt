package io.github.gcbond.openhc.platform.usb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UsbAltSwitchTest {
    @Test fun ioctlSuccessNeverRepeatsControlTransfer() {
        var fallback = 0
        val messages = ArrayList<String>()
        assertTrue(UsbAltSwitch.switch(7, 3, { 0 }, { fallback++; true }, messages::add))
        assertEquals(0, fallback)
        assertTrue(messages.single().contains("errno=0"))
    }

    @Test fun ioctlFailureIsNotMaskedByControlTransfer() {
        val messages = ArrayList<String>()
        assertFalse(UsbAltSwitch.switch(7, 1, { -16 }, { error("must not fallback after ioctl failure") }, messages::add))
        assertTrue(messages.single().contains("errno=16"))
    }

    @Test fun unavailableJniFallsBackWithExplicitWarning() {
        var fallback = 0
        val messages = ArrayList<String>()
        assertTrue(UsbAltSwitch.switch(7, 1, { null }, { fallback++; true }, messages::add))
        assertEquals(1, fallback)
        assertTrue(messages.any { it.contains("内核端点表可能未更新") })
    }

    @Test fun fallbackFailurePropagates() {
        assertFalse(UsbAltSwitch.switch(7, 1, { null }, { false }, {}))
    }
}
