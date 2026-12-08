package io.github.gcbond.openhc.hotspot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RootHotspotConfigTest {
    private fun config(ssid: String = "Honda", password: String = "Test1234!", channel: Int = 6, apple: Boolean = false) =
        RootHotspotConfig(ssid, password, channel, apple)

    @Test fun utf8NameLimit() {
        assertNull(config("车".repeat(10)).problem())
        assertNotNull(config("车".repeat(11)).problem())
        assertNotNull(config("").problem())
    }
    @Test fun rejectsNewlineAndControls() {
        assertNotNull(config("Honda\nchannel=1").problem())
        assertNotNull(config("Honda\u0000").problem())
        assertNotNull(config(password = "goodpass\n").problem())
    }
    @Test fun passwordRules() {
        for (bad in listOf("short", "a".repeat(64), "some pass", "中文密码123456")) assertNotNull(config(password = bad).problem())
        for (good in listOf("a".repeat(8), "a".repeat(63), "x';\$#\\!9")) assertNull(config(password = good).problem())
    }
    @Test fun channelBounds() {
        assertNull(config(channel = 1).problem())
        assertNull(config(channel = 13).problem())
        assertNotNull(config(channel = 0).problem())
        assertNotNull(config(channel = 14).problem())
    }
    @Test fun usesLegacySsidDirectiveAndAppleIsOptional() {
        assertTrue("ssid=Honda\n" in config().hostapd())
        assertFalse("vendor_elements" in config().hostapd())
        assertTrue("vendor_elements=dd0800a0400000020022" in config(apple = true).hostapd())
    }
    @Test fun configToStringNeverContainsCredentials() {
        val value = config("PrivateName", "PrivateKey123")
        assertFalse("PrivateName" in value.toString())
        assertFalse("PrivateKey123" in value.toString())
    }
    @Test fun shellQuotesAreSingleArgument() {
        assertEquals("'a'\"'\"'b\$c'", RootHotspotScripts.quote("a'b\$c"))
    }
    @Test fun preparationDoesNotChangeWifi() {
        val script = RootHotspotScripts.prepare("/data/data/org.openhc.civic/cache/staged.conf")
        assertFalse("ifconfig wlan0 down" in script)
        assertTrue("OHC_PREPARED" in script)
        assertTrue("chmod 700" in script)
        assertTrue("chmod 600" in script)
        assertTrue("cache/staged.conf" in script)
        assertTrue("cat \"\$SRC\" > \"\$T\"" in script)
        assertFalse("wpa_passphrase" in script)
        assertFalse("mv -f" in script) // Android 4.2 toolbox mv has no options.
        assertTrue("chown wifi:wifi \"\$T\" && chmod 660 \"\$T\"" in script)
        assertTrue("C='/data/misc/wifi/openhc-civic.conf'" in script)
        assertTrue("T=\"\$C.new\"" in script)
        assertTrue(script.indexOf("chown wifi:wifi") < script.indexOf("mv \"\$T\" \"\$C\""))
        assertFalse("chmod 777" in script)
        assertFalse("chmod 666" in script)
        assertTrue("config_metadata" in script)
    }
    @Test fun javaWritesVerbatimAndRemovesTemporaryFileOnFailure() {
        val dir = java.nio.file.Files.createTempDirectory("openhc-config-test-").toFile()
        val config = config("测试§'", "verbatim\$123!")
        try {
            val path = RootHotspotConfigFile.use(dir, config) { file ->
                assertEquals(config.hostapd(), file.readText(Charsets.UTF_8))
                file
            }
            assertFalse(path.exists())
            assertFailsWith<IllegalStateException> {
                RootHotspotConfigFile.use(dir, config) { error("Root could not read the config") }
            }
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally { dir.delete() }
    }
    @Test fun startChecksApDhcpAndAddress() {
        val ap = RootHotspotScripts.launchAp()
        val verify = RootHotspotScripts.verifyAp()
        val address = RootHotspotScripts.configureAddress()
        val dhcp = RootHotspotScripts.launchDhcp()
        val health = RootHotspotScripts.health()
        val script = ap + verify + address + dhcp + health
        assertTrue("echo OHC_HOSTAPD_STARTED" in ap)
        assertTrue("wait_owned hostapd" in ap)
        assertTrue(" -B \"\$C\" </dev/null" in ap)
        assertFalse("--dhcp-range=" in ap)
        assertTrue("wait_owned hostapd" in verify)
        assertFalse("ifconfig wlan0 down" in verify)
        assertFalse(" -B \"\$C\"" in verify)
        assertFalse("--dhcp-range=" in verify)
        assertTrue("echo OHC_ADDRESS_READY" in address)
        assertTrue("owned hostapd ||" in address)
        assertTrue("192.168.42.10,192.168.42.50" in dhcp)
        assertTrue("--port=0" in dhcp)
        assertTrue("</dev/null; } > \"\$d_log\"" in dhcp)
        assertTrue("wait_owned dnsmasq" in dhcp)
        assertTrue("echo OHC_DHCP_STARTED" in dhcp)
        assertTrue("owned hostapd ||" in health)
        assertTrue("owned dnsmasq ||" in health)
        assertTrue("ifconfig wlan0 </dev/null | grep -Fq '192.168.42.1'" in health)
        assertTrue("echo OHC_RUNNING" in health)
        assertFalse("echo OHC_RUNNING" in ap + address + dhcp)
        assertFalse("iptables" in script)
        assertFalse("192.168.66." in script)
        assertTrue("OLD_C='/data/local/tmp/openhc-civic/hostapd.conf'" in script)
        assertTrue("config_metadata" in script)
    }
    @Test fun noBroadKillsOrOriginalConfigOverwrite() {
        val scripts = RootHotspotStartup.Stage.values().joinToString("") { it.script() } + RootHotspotScripts.stop(true) + RootHotspotScripts.prepare("/private/staged.conf") +
            RootHotspotScripts.discardPrepared()
        for (bad in listOf("killall", "pkill", "/data/misc/wifi/hostapd.conf", "kill -9", "setenforce", "chmod 777", "chmod 666")) assertFalse(bad in scripts)
        assertTrue("/proc/\$OPID/cmdline" in scripts)
        assertTrue("/proc/\$OPID/comm" in scripts)
        assertTrue("stop_owned dnsmasq && stop_owned hostapd" in scripts)
    }
    @Test fun discardingPreparedFileDoesNotTouchNetwork() {
        val script = RootHotspotScripts.discardPrepared()
        assertFalse("ifconfig wlan0" in script)
        assertFalse("stop_owned dnsmasq &&" in script)
        assertTrue("if owned hostapd; then exit" in script)
    }
    @Test fun recoveryChecksForOtherDaemonsBeforeResettingAddress() {
        val script = RootHotspotScripts.stop(true)
        val check = script.lastIndexOf("no_other_daemons || exit 16")
        val reset = script.lastIndexOf("ifconfig wlan0 0.0.0.0 down")
        assertTrue(check >= 0 && reset > check)
        assertFalse("WifiCtl" in script)
    }
    @Test fun errorsNeverEchoRawOutput() {
        val secret = "secret-from-system"
        assertFalse(secret in RootHotspotScripts.message("OHC_HOSTAPD_FAILED $secret"))
        assertFalse(secret in RootHotspotScripts.message(secret))
    }
}
