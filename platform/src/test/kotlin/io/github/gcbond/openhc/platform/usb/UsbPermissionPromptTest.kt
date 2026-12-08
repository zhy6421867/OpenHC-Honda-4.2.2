package io.github.gcbond.openhc.platform.usb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UsbPermissionPromptTest {
    @Test fun foregroundCannotBypassGraceOrDuplicateInFlightRequest() {
        val prompt = UsbPermissionPrompt(1500)
        prompt.begin(100, 800)
        assertFalse(prompt.tryRequest(100))
        assertEquals(1L, prompt.delayMs(899))
        assertTrue(prompt.tryRequest(900))
        assertFalse(prompt.tryRequest(950))
        assertFalse(prompt.tryRequest(6000))
    }

    @Test fun secondEnumerationDoesNotInheritFirstDialogCooldown() {
        val prompt = UsbPermissionPrompt(1500)
        prompt.begin(100, 0)
        assertTrue(prompt.tryRequest(100))
        prompt.begin(200, 800)
        assertTrue(prompt.tryRequest(1000))
    }

    @Test fun explicitRetrySchedulesNextRequestWhenCooldownEnds() {
        val prompt = UsbPermissionPrompt(1500)
        prompt.begin(100, 0)
        assertTrue(prompt.tryRequest(100))
        assertEquals(1400L, prompt.retry(200))
        assertFalse(prompt.isPending)
        assertFalse(prompt.tryRequest(1599))
        assertTrue(prompt.tryRequest(1600))
        assertFalse(prompt.tryRequest(1601))
        assertEquals(0L, prompt.retry(5000))
        assertTrue(prompt.tryRequest(5000))
    }
}
