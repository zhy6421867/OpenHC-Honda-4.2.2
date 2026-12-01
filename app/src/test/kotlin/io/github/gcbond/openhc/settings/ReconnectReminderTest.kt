package io.github.gcbond.openhc.settings

import io.github.gcbond.openhc.connection.Phase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReconnectReminderTest {
    @Test
    fun onlyRemindsWhenTheExistingConnectionStillUsesTheOldValues() {
        val before = mapOf(PendingSetting.FULL_SCREEN to "true", PendingSetting.FPS to "30")
        val after = before + (PendingSetting.FULL_SCREEN to "false")
        assertEquals(listOf(PendingSetting.FULL_SCREEN), ReconnectReminder.changed(before, after, true))
        assertEquals(emptyList(), ReconnectReminder.changed(before, after, false))
        assertTrue(ReconnectReminder.wiredUsesOldSettings(Phase.WAITING_FOR_PHONE))
        assertFalse(ReconnectReminder.wiredUsesOldSettings(Phase.REPLUG_REQUIRED))
    }
}
