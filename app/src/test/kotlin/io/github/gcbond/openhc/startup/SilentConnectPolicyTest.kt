package io.github.gcbond.openhc.startup

import io.github.gcbond.openhc.connection.Phase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SilentConnectPolicyTest {
    @Test
    fun keepsFirstRunInTheUiUntilIdentityAndVpnAreReady() {
        assertEquals(BootRoute.OPEN_UI, SilentConnectPolicy.route(false, true, true))
        assertEquals(BootRoute.UI_FOR_IDENTITY, SilentConnectPolicy.route(true, false, false))
        assertEquals(BootRoute.UI_FOR_VPN, SilentConnectPolicy.route(true, true, false))
        assertEquals(BootRoute.SILENT_WIRED, SilentConnectPolicy.route(true, true, true))
    }

    @Test
    fun failedOrStalledWiredBootFallsBackToOpeningTheUi() {
        assertEquals(SilentCheck.PENDING, SilentConnectPolicy.check(SilentSnapshot(false, false), false))
        assertEquals(SilentCheck.OPEN_UI, SilentConnectPolicy.check(SilentSnapshot(false, false), true))
        assertEquals(SilentCheck.OPEN_UI, SilentConnectPolicy.check(SilentSnapshot(false, true), false))
        assertEquals(SilentCheck.WAITING, SilentConnectPolicy.check(SilentSnapshot(true, false), true))
    }

    @Test
    fun foregroundsPairingAndProjectionAtMostOncePerAttempt() {
        val tracker = SilentSurfaceTracker()
        assertNull(tracker.observe(true, Phase.PAIRING, 1) { true })
        assertNull(tracker.observe(false, Phase.PAIRING, 1) { true })
        assertEquals(SilentSurfaceTracker.What.PROJECTION, tracker.observe(false, Phase.PROJECTING, 1) { true }?.what)
        assertNull(tracker.observe(false, Phase.PROJECTING, 1) { true })
        assertEquals(SilentSurfaceTracker.What.USB_DEBUGGING,
            tracker.observe(false, Phase.USB_DEBUGGING_ON, 2) { true }?.what)
    }
}
