package io.github.gcbond.openhc.platform.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DecoderStatsCadenceTest {
    @Test fun legacyEightMillisecondPumpPublishesOneSnapshotPerSecond() {
        val cadence = DecoderStatsCadence(1000L, 0L)
        val samples = (0L..6000L step 8).filter(cadence::take)
        assertEquals(listOf(1000L, 2000L, 3000L, 4000L, 5000L, 6000L), samples)
    }

    @Test fun delayedTickDoesNotBurstSnapshotsOrResetTheWindowOnEveryPoll() {
        val cadence = DecoderStatsCadence(1000L, 500L)
        assertFalse(cadence.take(1499L))
        assertTrue(cadence.take(4500L))
        assertFalse(cadence.take(4508L))
        assertFalse(cadence.take(5499L))
        assertTrue(cadence.take(5500L))
    }
}
