package io.github.gcbond.openhc.hotspot

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HotspotSystemLogTest {
    private val zone = TimeZone.getTimeZone("GMT+08:00")
    private val config = RootHotspotConfig("PrivateHonda", "sample-secret")

    @Test fun exportsOnlyRecentRelevantLinesAndRedactsPrivateValues() {
        val logcat = """
            --------- beginning of /dev/log/main
            01-01 17:52:05.123 E/hostapd ( 1422): stale failure
            01-01 17:52:13.910 E/hostapd ( 1422): nl80211: Failed to initialize driver
            01-01 17:52:14.415 D/OpenHC  ( 2223): hostapd test
            01-01 17:52:14.540 E/WifiStateMachine(  872): printing unrelated device data
            01-01 17:52:14.550 W/WifiStateMachine(  872): wlan0 failed with 7c:14:22:ea:17:bc at 192.168.0.18
            01-01 17:52:14.650 E/hostapd ( 1422): invalid SSID 'other-network'
            01-01 17:52:14.651 E/hostapd ( 1422): PrivateHonda sample-secret
            01-01 17:52:15.000 E/hostapd ( 1422): AP setup failed
            01-01 17:52:18.001 E/hostapd ( 1422): later attempt
        """.trimIndent()
        val result = HotspotSystemLog.relevantLines(logcat, millis("2015-01-01 17:52:14"), millis("2015-01-01 17:52:15"), config, zone)
        assertEquals(5, result.size)
        val all = result.joinToString("\n")
        assertTrue("nl80211: Failed to initialize driver" in all)
        assertTrue("[MAC]" in all && "[IP]" in all && "[含无线凭据字段，已隐去]" in all)
        for (secret in listOf("stale failure", "later attempt", "OpenHC", "unrelated", "other-network", "PrivateHonda", "sample-secret", "7c:14", "192.168")) {
            assertFalse(secret in all, secret)
        }
    }

    @Test fun acceptsHondaYearPrefixAndFiltersAcrossNewYear() {
        val logcat = """
            2014-12-31 23:59:59.900 E/hostapd ( 1): stale same month and day
            2015-12-31 23:59:58.499 E/hostapd ( 1): before window
            2015-12-31 23:59:58.500 E/hostapd ( 1): driver rejected sample-secret
            01-01 00:00:00.000 W/netd ( 2): wlan0 192.168.42.1
            2016-01-01 00:00:03.000 E/hostapd ( 1): PrivateHonda
            2016-01-01 00:00:03.001 E/hostapd ( 1): after window
            2017-01-01 00:00:00.000 E/hostapd ( 1): wrong year
        """.trimIndent()
        assertEquals(listOf(
            "2015-12-31 23:59:58.500 E/hostapd: [含无线凭据字段，已隐去]",
            "01-01 00:00:00.000 W/netd: wlan0 [IP]",
            "2016-01-01 00:00:03.000 E/hostapd: [热点名称]",
        ), HotspotSystemLog.relevantLines(logcat, millis("2015-12-31 23:59:59"), millis("2016-01-01 00:00:01"), config, zone))
    }

    @Test fun retainsDaemonFailureWhenOtherLogsAreNoisy() {
        val logcat = buildString {
            appendLine("12-31 23:59:59.900 E/hostapd ( 1): AP setup failed")
            repeat(50) { appendLine("01-01 00:00:00.000 W/netd ( 2): wlan0 failure $it") }
            appendLine("01-01 00:00:10.000 E/hostapd ( 1): later attempt")
        }
        val result = HotspotSystemLog.relevantLines(logcat, millis("2015-12-31 23:59:59"), millis("2016-01-01 00:00:01"), config, zone)
        assertEquals(24, result.size)
        assertTrue(result.first().endsWith("AP setup failed"))
        assertFalse(result.any { "later attempt" in it })
    }

    @Test fun rootBufferCanKeepTheTailWithoutChangingDefaultHeadCapture() {
        for ((keepTail, expected) in listOf(false to "ABCDE", true to "HIJKL")) {
            val out = BoundedRootOutput(5, keepTail)
            for (chunk in listOf("ABC", "DEFG", "HIJKL")) out.write(chunk.toByteArray(), chunk.length)
            assertContentEquals(expected.toByteArray(), out.toByteArray())
        }
        val out = BoundedRootOutput(5, true)
        out.write("abc".toByteArray(), 3)
        out.write("01234567".toByteArray(), 8)
        out.write("89".toByteArray(), 2)
        assertContentEquals("56789".toByteArray(), out.toByteArray())
    }

    private fun millis(time: String): Long = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        .apply { timeZone = zone }.parse(time)!!.time
}
