package io.github.gcbond.openhc.settings

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.gcbond.openhc.BuildConfig
import io.github.gcbond.openhc.hotspot.RootHotspotPreferences
import io.github.gcbond.openhc.hotspot.RootShell
import java.util.concurrent.atomic.AtomicBoolean

/** User-initiated, read-only snapshot. No command file, partition, reboot, or update action. */
internal object VehicleLogExport {
    private val collecting = AtomicBoolean()

    fun start(context: Context, complete: (String) -> Unit): Boolean {
        if (!collecting.compareAndSet(false, true)) return false
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        Thread({
            val message = try {
                LogExport.saveVehicleReport(app, collect(app))
            } catch (_: Exception) {
                "车机日志采集或保存失败"
            } finally {
                collecting.set(false)
            }
            main.post { complete(message) }
        }, "OpenHC-VehicleLog").start()
        return true
    }

    internal fun collect(
        context: Context,
        includeSystem: Boolean = true,
        includeRecovery: Boolean = true,
    ): String {
        val shell = RootShell()
        val config = runCatching { RootHotspotPreferences(context).config() }.getOrNull()
        val secrets = listOfNotNull(config?.ssid, config?.password).filter { it.length >= 4 }
        val bootReason = shell.executeUnprivileged(
            "getprop ro.boot.bootreason; getprop sys.boot.reason", 2_500L, 2048
        ).let {
            if (!it.ok) emptyList() else it.output.lineSequence().map(String::trim)
                .filter { value -> value.matches(Regex("[A-Za-z0-9_,.:-]{1,80}")) }.distinct().toList()
        }
        val system = if (includeSystem) shell.execute(VehicleLogFormat.systemScript, 6_000L, keepTail = true, outputLimit = 65_536) else null
        val snapshot = system?.let { if (it.ok) it else shell.executeUnprivileged(VehicleLogFormat.systemScript, 6_000L, 65_536) }
        val systemLines = if (snapshot?.ok == true) VehicleLogFormat.systemLines(snapshot.output, secrets) else emptyList()
        return buildString {
            appendLine("OpenHC ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("采集时 Android API ${Build.VERSION.SDK_INT} · 时间戳 ${System.currentTimeMillis()} · 开机后 ${SystemClock.elapsedRealtime()} ms")
            appendLine("系统报告的启动原因：${bootReason.joinToString(" / ").ifEmpty { "未提供" }}")
            appendLine("以下是车机保留的记录，可能来自其他一次启动；系统未提供记录不能证明未进入 Recovery。")
            appendLine()
            if (snapshot != null) {
                appendLine("=== 车机系统日志：近期启动/重启、USB、Wi-Fi/热点相关记录 ===")
                if (system?.ok != true) appendLine("Root 系统日志不可用；以下仅为普通权限可见的内容。")
                if (systemLines.isNotEmpty()) systemLines.forEach { appendLine(it) }
                else appendLine(if (snapshot.ok) "未找到匹配记录（也可能受系统权限限制）。" else "无法读取或读取超时。")
            }
            for (file in if (includeRecovery) VehicleLogFormat.RecoveryFile.entries else emptyList()) {
                appendLine()
                appendLine("=== Recovery 日志：${file.path} ===")
                val result = if (system != null && system.output == "OHC_ROOT_DENIED") system
                    else shell.execute(file.readScript(), 5_000L, keepTail = true, outputLimit = 65_536)
                VehicleLogFormat.recoveryLines(result, secrets).forEach { appendLine(it) }
            }
        }
    }
}

internal object VehicleLogFormat {
    private val tags = "BootReceiver:I RecoverySystem:V ShutdownThread:V PowerManagerService:I Watchdog:W " +
        "AndroidRuntime:E ActivityManager:W PackageManager:W UsbHostManager:V UsbDeviceManager:V " +
        "WifiStateMachine:I WifiService:I hostapd:V wpa_supplicant:W SoftapController:V"
    internal val systemScript = "logcat -d -t 700 -v time -b main -b system $tags '*:S'"
    private val timeLine = Regex("""^(?:\d{4}-)?\d\d-\d\d \d\d:\d\d:\d\d\.\d+\s+[VDIWEAF]/([A-Za-z0-9_.-]+)\s*\(\s*\d+\s*\):""")
    private val keyEvent = Regex("""\b(?:recovery|reboot|boot(?:ing)?|shutdown|restart|watchdog|system_server|openhc|crash|usb|wifi|hotspot|hostapd)\b""",
        RegexOption.IGNORE_CASE)
    private val sensitive = Regex("""\b(?:ssid2?|bssid|psk|pass(?:word|phrase|wd)|credentials?|identity|hexdump|serial(?:no|number)?|token|secret|imei|imsi|authorization)\b""",
        RegexOption.IGNORE_CASE)
    private val mac = Regex("""\b(?:[\da-f]{2}[:-]){5}[\da-f]{2}\b""", RegexOption.IGNORE_CASE)
    private val ip = Regex("""(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?![\w.])""")
    private val url = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val email = Regex("""[\w.+-]+@[\w.-]+\.[a-z]{2,}""", RegexOption.IGNORE_CASE)

    enum class RecoveryFile(val path: String) {
        LAST_LOG("/cache/recovery/last_log"),
        LOG("/cache/recovery/log");

        fun readScript() = """
            f='$path'
            if [ ! -x /cache/recovery ]; then
                if [ -d /cache/recovery ]; then echo OHC_VEHICLE_UNREADABLE; else echo OHC_VEHICLE_MISSING; fi
            elif [ -L "¶f" ]; then echo OHC_VEHICLE_UNREADABLE
            elif [ ! -e "¶f" ]; then echo OHC_VEHICLE_MISSING
            elif [ ! -f "¶f" ] || [ ! -r "¶f" ]; then echo OHC_VEHICLE_UNREADABLE
            elif [ ! -s "¶f" ]; then echo OHC_VEHICLE_EMPTY
            else
                if command -v tail >/dev/null 2>&1; then
                    tail -n 180 "¶f" 2>/dev/null || cat "¶f" 2>/dev/null
                else
                    cat "¶f" 2>/dev/null
                fi
                if [ "¶?" = 0 ]; then echo; echo OHC_VEHICLE_READ; else echo; echo OHC_VEHICLE_UNREADABLE; fi
            fi
        """.trimIndent().replace('¶', '$')
    }

    internal fun recoveryLines(result: RootShell.Result, secrets: List<String> = emptyList()): List<String> {
        if (!result.ok) return listOf(when {
            result.timedOut -> "读取超时。"
            result.output == "OHC_ROOT_DENIED" -> "未取得 Root 读取权限；车机是否保留该日志未知。"
            else -> "无法读取。"
        })
        val lines = result.output.lines().dropLastWhile(String::isBlank)
        return when (lines.lastOrNull()) {
            "OHC_VEHICLE_MISSING" -> listOf("未发现此文件。")
            "OHC_VEHICLE_EMPTY" -> listOf("文件为空。")
            "OHC_VEHICLE_UNREADABLE" -> listOf("文件存在但不可读，或不是普通文件。")
            "OHC_VEHICLE_READ" -> lines.dropLast(1).filter(String::isNotBlank).takeLast(180)
                .map { safeLine(it, secrets) }.ifEmpty { listOf("无可导出的内容。") }
            else -> listOf("未收到完整的读取结果。")
        }
    }

    internal fun systemLines(raw: String, secrets: List<String> = emptyList()): List<String> =
        raw.lineSequence().mapNotNull { value ->
            val m = timeLine.find(value) ?: return@mapNotNull null
            if (m.groupValues[1] in setOf("ActivityManager", "PackageManager", "AndroidRuntime") &&
                !keyEvent.containsMatchIn(value.substring(m.range.last + 1))) return@mapNotNull null
            safeLine(value, secrets)
        }.toList().takeLast(220)

    private fun safeLine(raw: String, secrets: List<String>): String {
        val clean = raw.filterNot(Char::isISOControl)
        if (sensitive.containsMatchIn(clean)) return "[含可能的身份或凭据字段，已隐去]"
        val text = secrets.fold(clean) { value, secret -> value.replace(secret, "[热点参数]", ignoreCase = true) }
        return email.replace(url.replace(ip.replace(mac.replace(text, "[MAC]"), "[IP]"), "[URL]"), "[邮箱]").take(420)
    }
}
