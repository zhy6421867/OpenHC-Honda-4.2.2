package io.github.gcbond.openhc.platform.media

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LegacySurfaceRecoveryTest {
    private val cache = FrameCache(maxBytes = 8 * 1024 * 1024, maxFrames = 600)
    private val recovery = LegacySurfaceRecovery(cache)

    private fun startKey(nowMs: Long, revision: Long) {
        cache.startChain()
        recovery.keyFrame(nowMs, revision)
        check(cache.append(byteArrayOf(1), 0, 1, false, nowMs) == FrameCache.APPENDED)
    }

    @Test
    fun acceptsAKeyFromBeforeLeavingAndAReplacementKeyWhileHidden() {
        startKey(100, revision = 2)
        recovery.suspend(1000)
        assertNull(recovery.rejection(1800, revision = 2, appendBytes = 20))
        startKey(2000, revision = 3)
        assertNull(recovery.rejection(3000, revision = 3))
        recovery.endSuspension()
        recovery.suspend(4000)
        assertNull(recovery.rejection(4500, revision = 3))
    }

    @Test
    fun gapOrDifferentParameterSetsDisqualifyAnOldKey() {
        startKey(100, revision = 2)
        recovery.suspend(700)
        assertEquals("parameter_change", recovery.rejection(1000, revision = 3))
        recovery.invalidate()
        assertEquals("no_sync_frame", recovery.rejection(1001, revision = 2))
        startKey(1100, revision = 3)
        assertNull(recovery.rejection(1300, revision = 3))
    }

    @Test
    fun byteAndEntryLimitsApplyBeforeAppendingToHiddenChain() {
        startKey(10, revision = 1)
        recovery.suspend(100)
        assertEquals("cache_limit", recovery.rejection(120, revision = 1, appendBytes = LegacySurfaceRecovery.MAX_BYTES))
        repeat(LegacySurfaceRecovery.MAX_ENTRIES - 1) {
            check(cache.append(byteArrayOf(1), 0, 1, false, 120) == FrameCache.APPENDED)
        }
        assertNull(recovery.rejection(125, revision = 1))
        assertEquals("cache_limit", recovery.rejection(130, revision = 1, appendBytes = 1))
    }

    @Test
    fun oldKeyAndOverlongBackgroundIntervalFallBackEvenWithCompleteData() {
        startKey(100, revision = 1)
        recovery.suspend(11_000)
        assertEquals("old_sync_frame", recovery.rejection(12_101, revision = 1))
        startKey(18_000, revision = 1)
        recovery.suspend(18_500) // Rapid surface loss must not extend the original window.
        assertEquals("surface_timeout", recovery.rejection(19_001, revision = 1))
    }
}
