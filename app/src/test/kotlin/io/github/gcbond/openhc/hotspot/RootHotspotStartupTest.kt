package io.github.gcbond.openhc.hotspot

import io.github.gcbond.openhc.hotspot.RootHotspotStartup.Stage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RootHotspotStartupTest {
    private fun ok(stage: Stage) = RootShell.Result(true, "${stage.expected}\n", exitCode = 0)

    @Test fun allStagesMustBeConfirmedInOrder() {
        val calls = mutableListOf<Stage>()
        val reports = mutableListOf<Stage>()
        assertNull(RootHotspotStartup.run({ true }, { calls += it; ok(it) }, { stage, _ -> reports += stage }))
        assertEquals(listOf(Stage.AP, Stage.ADDRESS, Stage.DHCP, Stage.HEALTH), calls)
        assertEquals(calls, reports)
    }

    @Test fun v206MissingApMarkerRequiresIndependentReadOnlyVerification() {
        val calls = mutableListOf<Stage>()
        val result = RootHotspotStartup.run({ true }, {
            calls += it
            if (it == Stage.AP) RootShell.Result(true, "", exitCode = 0) else ok(it)
        }, { _, _ -> })
        assertNull(result)
        assertEquals(listOf(Stage.AP, Stage.AP_VERIFY, Stage.ADDRESS, Stage.DHCP, Stage.HEALTH), calls)
    }

    @Test fun noIpOrDhcpWithoutVerifiedAp() {
        val calls = mutableListOf<Stage>()
        val failure = RootHotspotStartup.run({ true }, {
            calls += it
            if (it == Stage.AP) RootShell.Result(true, "", exitCode = 0)
            else RootShell.Result(false, "OHC_AP_NOT_RUNNING", exitCode = 27)
        }, { _, _ -> })
        assertTrue(assertNotNull(failure).contains(Stage.AP_VERIFY.label))
        assertEquals(listOf(Stage.AP, Stage.AP_VERIFY), calls)
    }

    @Test fun knownFailedOrTimedOutApDoesNotRetryOrAdvance() {
        for (bad in listOf(
            RootShell.Result(false, "", exitCode = 127),
            RootShell.Result(false, "OHC_HOSTAPD_FAILED", exitCode = 23),
            RootShell.Result(false, "", timedOut = true),
        )) {
            val calls = mutableListOf<Stage>()
            assertNotNull(RootHotspotStartup.run({ true }, { calls += it; bad }, { _, _ -> }))
            assertEquals(listOf(Stage.AP), calls)
        }
    }

    @Test fun missingAddressOrDhcpOrHealthMarkerCannotReportSuccess() {
        for (target in listOf(Stage.ADDRESS, Stage.DHCP, Stage.HEALTH)) {
            val calls = mutableListOf<Stage>()
            val failure = RootHotspotStartup.run({ true }, {
                calls += it
                if (it == target) RootShell.Result(true, "", exitCode = 0) else ok(it)
            }, { _, _ -> })
            assertTrue(assertNotNull(failure).contains(target.label))
            assertEquals(target, calls.last())
        }
    }

    @Test fun stoppedLeaseDoesNotStartAdditionalStages() {
        var stopped = false
        val calls = mutableListOf<Stage>()
        val result = RootHotspotStartup.run({ !stopped }, {
            calls += it
            stopped = true
            ok(it)
        }, { _, _ -> })
        assertEquals("已取消热点启动", result)
        assertEquals(listOf(Stage.AP), calls)
    }

    @Test fun exactMarkerAndSuccessfulExitAreRequired() {
        assertTrue(RootHotspotDiagnostics.confirms(RootShell.Result(true, "OHC_RUNNING\r\n", exitCode = 0), "OHC_RUNNING"))
        assertFalse(RootHotspotDiagnostics.confirms(RootShell.Result(true, "some OHC_RUNNING", exitCode = 0), "OHC_RUNNING"))
        assertFalse(RootHotspotDiagnostics.confirms(RootShell.Result(false, "OHC_RUNNING", exitCode = 127), "OHC_RUNNING"))
        assertFalse(RootHotspotDiagnostics.confirms(RootShell.Result(true, "", exitCode = 0, diagnostics = listOf("OHC_RUNNING")), "OHC_RUNNING"))
    }
}
