package io.github.gcbond.openhc.settings

import io.github.gcbond.openhc.hotspot.RootShell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VehicleLogFormatTest {
    @Test fun bootEventsAreRetainedButUnrelatedAndPrivateLinesAreNotExported() {
        val input = """
            12-05 22:57:23.661 I/RecoverySystem(  17): reboot request
            2026-12-05 22:57:23.662 W/ActivityManager(  19): unrelated app warning
            12-05 22:57:23.663 I/WifiService(  18): ssid=test wifi password=example
            12-05 22:57:23.664 I/UsbHostManager(  18): network from 10.2.3.4 and 01:23:45:67:89:ab
            unrelated stdout
        """.trimIndent()
        val lines = VehicleLogFormat.systemLines(input).joinToString("\n")
        assertTrue("reboot request" in lines)
        assertTrue("[IP] and [MAC]" in lines)
        assertFalse(listOf("unrelated", "password=", "example", "10.2.3.4", "01:23:45:67:89:ab").any { it in lines })
    }

    @Test fun deniedMissingEmptyAndIncompleteAreDifferentFromARead() {
        assertTrue("权限" in VehicleLogFormat.recoveryLines(RootShell.Result(false, "OHC_ROOT_DENIED")).single())
        assertTrue("超时" in VehicleLogFormat.recoveryLines(RootShell.Result(false, "", timedOut = true)).single())
        assertTrue("未发现" in VehicleLogFormat.recoveryLines(RootShell.Result(true, "OHC_VEHICLE_MISSING\n")).single())
        assertTrue("为空" in VehicleLogFormat.recoveryLines(RootShell.Result(true, "OHC_VEHICLE_EMPTY\n")).single())
        assertTrue("不可读" in VehicleLogFormat.recoveryLines(RootShell.Result(true, "OHC_VEHICLE_UNREADABLE\n")).single())
        assertTrue("未收到完整" in VehicleLogFormat.recoveryLines(RootShell.Result(true, "a partial response")).single())
    }

    @Test fun recoveryTailIsBoundedAndPreservesBootFlagsWithoutCredentials() {
        val content = ((1..230).map { "line $it" } + listOf(
            "Got arguments from boot message",
            "serial: example_serial\nset MyNet to secret-value",
            "OHC_VEHICLE_READ",
        )).joinToString("\n")
        val lines = VehicleLogFormat.recoveryLines(RootShell.Result(true, content), listOf("MyNet", "secret-value"))
        assertEquals(180, lines.size)
        assertTrue(lines.any { "Got arguments from boot message" in it })
        assertFalse(lines.any { "example_serial" in it || "MyNet" in it || "secret-value" in it })
    }
}
