package io.github.gcbond.openhc.hotspot

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RootHotspotDiagnosticsTest {
    @Test fun outputPreservesActionableErrorsWithoutLeakingCredentialsOrChangingFailureCode() {
        val (diagnostics, output) = RootHotspotDiagnostics.split("""
            OHC_HOSTAPD_FAILED
            OHC_DIAG_hostapd_exit=1, log_opened=1
            OHC_DIAG_hostapd: invalid option -- P
            OHC_DIAG_hostapd: config parse failed near wpa_passphrase=sample-secret
            OHC_DIAG_hostapd: unable to enable PrivateHonda for 10:20:30:40:50:60, sample-secret
            OHC_DIAG_hostapd: OHC_OTHER_HOTSPOT
        """.trimIndent())
        val result = RootShell.Result(false, output, exitCode = 23, diagnostics = diagnostics)
        assertEquals("OHC_HOSTAPD_FAILED", RootHotspotDiagnostics.code(result))
        assertEquals("hostapd 启动失败，可能是驱动或配置不兼容", RootHotspotScripts.message(result.output))
        val message = RootHotspotDiagnostics.messages(result, RootHotspotConfig("PrivateHonda", "sample-secret"))
            .joinToString("\n")
        assertTrue("invalid option -- P" in message)
        assertTrue("已隐去" in message)
        assertFalse("PrivateHonda" in message)
        assertFalse("sample-secret" in message)
        assertFalse("10:20:30:40:50:60" in message)
    }

    @Test fun failedCommandIncludesExitCodeAndFinalLineWithoutNewline() = inScratchDir { dir ->
        val (exit, text) = runStub(dir, "printf '%s' 'nl80211: Failed to initialize driver'; return 57")
        assertEquals(23, exit)
        assertTrue("OHC_DIAG_hostapd_exit=57, log_opened=1" in text, text)
        assertTrue("OHC_DIAG_hostapd: nl80211: Failed to initialize driver" in text, text)
    }

    @Test fun failedRedirectionDoesNotReadOldLog() = inScratchDir { dir ->
        assertTrue(File(dir, "hostapd.log").mkdir())
        val (exit, text) = runStub(dir, "echo unexpected; return 57")
        assertEquals(23, exit)
        assertTrue("log_opened=0" in text, text)
        assertFalse("OHC_DIAG_hostapd:" in text, text)
        assertFalse("unexpected" in text, text)
    }

    @Test fun successfulCommandKeepsArgumentsAndDoesNotReadDaemonLog() = inScratchDir { dir ->
        val (exit, text) = runStub(dir, "echo \"\$*\"; return 0")
        assertEquals(0, exit)
        assertEquals("-B ./hostapd.conf", File(dir, "hostapd.log").readText().trim())
        assertFalse("OHC_DIAG_" in text, text)
    }

    @Test fun bothDaemonsReceiveEofAndCannotConsumeFollowingShellCommands() {
        for (dhcp in listOf(false, true)) inScratchDir { dir ->
            val (exit, text) = runStub(dir, "cat > daemon.stdin; return 0", dhcp = dhcp, tail = "echo OHC_AFTER_DAEMON\n")
            assertEquals(0, exit)
            assertTrue("OHC_AFTER_DAEMON" in text, text)
            assertTrue(File(dir, "daemon.stdin").isFile)
            assertEquals(0L, File(dir, "daemon.stdin").length())
        }
    }

    @Test fun dhcpFailureReportsExitAndCategoryWithoutExportingRawClientDetails() = inScratchDir { dir ->
        val (exit, text) = runStub(dir, "echo 'dnsmasq: bad command line option private-data'; return 51", dhcp = true)
        assertEquals(25, exit)
        assertTrue("OHC_DHCP_FAILED" in text)
        assertTrue("OHC_DIAG_dnsmasq_exit=51, log_opened=1" in text)
        assertTrue("OHC_DIAG_dnsmasq_problem=invalid_option" in text)
        assertFalse("private-data" in text)
    }

    private fun runStub(dir: File, body: String, dhcp: Boolean = false, tail: String = ""): Pair<Int, String> {
        val shell = System.getenv("OPENHC_TEST_SHELL") ?: "/bin/sh"
        val process = ProcessBuilder(shell).directory(dir).redirectErrorStream(true).start()
        val script = "W=.\nC=./hostapd.conf\nH=fake_daemon\nD=fake_daemon\nfake_daemon() { $body; }\n" +
            (if (dhcp) RootHotspotScripts.startDnsmasq else RootHotspotScripts.startHostapd) + tail
        process.outputStream.use { it.write(script.toByteArray(Charsets.UTF_8)) }
        assertTrue(process.waitFor(5, TimeUnit.SECONDS), "测试 shell 未结束")
        return process.exitValue() to process.inputStream.bufferedReader().readText()
    }

    private fun inScratchDir(test: (File) -> Unit) {
        val dir = createTempDirectory("openhc-hotspot-diag-test-").toFile()
        try { test(dir) } finally { dir.deleteRecursively() }
    }
}
