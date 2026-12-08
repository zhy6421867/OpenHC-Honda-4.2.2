package io.github.gcbond.openhc.hotspot

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Failure-only logcat snapshot. Raw system logs never reach the diagnostic file. */
internal object HotspotSystemLog {
    private val daemonTags = setOf("hostapd", "wpa_supplicant", "wifi_hw", "wifihw", "softapcontroller")
    private val frameworkTags = setOf("wifistatemachine", "wifiservice", "networkmanagementservice", "netd", "tethering", "libnetd")
    private val tagFilter = listOf("hostapd", "Hostapd", "wpa_supplicant", "wifi_hw", "WifiHW", "SoftapController",
        "WifiStateMachine", "WifiService", "NetworkManagementService", "Netd", "netd", "Tethering", "libnetd")

    // Android 4.2.2 logcat supports -t <count>, multiple -b options, and tag:priority filters.
    val readScript = "logcat -d -t 1600 -v time -b main -b system " +
        tagFilter.joinToString(" ") { "$it:V" } + " '*:S'"

    private val timeLine = Regex(
        """^((?:\d{4}-)?\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})\s+([VDIWEAF])/([A-Za-z0-9_]+)\s*\(\s*\d+\s*\):\s*(.*)$""",
    )
    private val related = Regex("""\b(?:wlan0|softap|hostapd|nl80211|beacon|ap[-_ ]mode|driver|firmware|s_context|avc)\b""",
        RegexOption.IGNORE_CASE)
    private val privateField = Regex(
        """\b(?:ssid2?|bssid|passphrase|password|psk|secret|wifi[-_ ]key|wpa[-_]?(?:passphrase|psk)|hexdump|identity|credential)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val mac = Regex("""\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b""", RegexOption.IGNORE_CASE)
    private val ipv4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")

    fun relevantLines(
        raw: String,
        startedAt: Long,
        failedAt: Long,
        config: RootHotspotConfig,
        zone: TimeZone = TimeZone.getDefault(),
    ): List<String> {
        if (failedAt < startedAt) return emptyList()
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply { timeZone = zone }
        val from = format.format(Date(startedAt - 500L))
        val until = format.format(Date(failedAt + 2_000L))
        val fromWithoutYear = from.drop(5)
        val untilWithoutYear = until.drop(5)
        val selected = LinkedHashMap<String, Boolean>()
        for (line in raw.lineSequence()) {
            val match = timeLine.matchEntire(line) ?: continue
            val (timestamp, priority, tag, message) = match.destructured
            val withinWindow = when {
                timestamp.length == from.length -> timestamp in from..until
                fromWithoutYear <= untilWithoutYear -> timestamp in fromWithoutYear..untilWithoutYear
                else -> timestamp >= fromWithoutYear || timestamp <= untilWithoutYear
            }
            if (!withinWindow) continue
            val normalizedTag = tag.lowercase(Locale.ROOT)
            val daemon = normalizedTag in daemonTags
            if (!daemon && (normalizedTag !in frameworkTags || !related.containsMatchIn(message))) continue
            val clean = message.filterNot { it.isISOControl() }
            val safe = if (privateField.containsMatchIn(clean)) "[含无线凭据字段，已隐去]" else {
                ipv4.replace(mac.replace(clean, "[MAC]"), "[IP]")
                    .replace(config.password, "[密码]").replace(config.ssid, "[热点名称]", ignoreCase = true).take(360)
            }
            selected["$timestamp $priority/$tag: $safe"] = daemon
        }
        // Prioritize daemon lines if framework retries are noisy. Preserve capture order in the export.
        val daemonKeys = selected.filterValues { it }.keys.toList().takeLast(20).toSet()
        val others = selected.filterValues { !it }.keys.toList().takeLast(24 - daemonKeys.size).toSet()
        return selected.keys.filter { it in daemonKeys || it in others }
    }
}
