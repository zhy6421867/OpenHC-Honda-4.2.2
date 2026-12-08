package io.github.gcbond.openhc.hotspot

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.HandlerThread
import io.github.gcbond.openhc.platform.wifi.CivicHotspotNetwork
import io.github.gcbond.openhc.platform.wifi.HotspotFrequencySource
import io.github.gcbond.openhc.platform.wifi.HotspotMacSource
import io.github.gcbond.openhc.platform.wifi.HotspotSecurity
import io.github.gcbond.openhc.platform.wifi.LocalHotspot
import io.github.gcbond.openhc.platform.wifi.LocalHotspotEvents
import io.github.gcbond.openhc.platform.wifi.LocalHotspotHandle
import io.github.gcbond.openhc.platform.wifi.LocalHotspotOwner
import io.github.gcbond.openhc.platform.wifi.LegacyWifiControl
import io.github.gcbond.openhc.settings.DiagnosticLog
import java.util.concurrent.atomic.AtomicBoolean

/** 设置页和无线会话共享一个所有者；所有 root I/O 串行发生在专用工作线程上。 */
@android.annotation.SuppressLint("WifiManagerPotentialLeak") // app 始终是 Application Context。
internal class RootHotspotOwner private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = RootHotspotPreferences(app)
    private val worker = HandlerThread("OpenHC-RootHotspot").apply { start() }
    private val handler = Handler(worker.looper)
    private val root = RootShell()
    private val sessions = LinkedHashSet<Lease>()
    private var manual = false // 只响应本进程的明确操作，重启不接管 Wi-Fi。
    private var running: LocalHotspot? = null
    @Volatile var status: String = "未开启"
        private set
    @Volatile var busy: Boolean = false
        private set
    private val monitor = Runnable { checkHealth() }

    init {
        handler.post {
            // 上次进程中途退出：先安全清理属于自己的进程，再恢复原 Wi-Fi 状态。
            if (prefs.recoveryPending) {
                manual = false
                try { prefs.manualEnabled = false } catch (_: Exception) { }
                if (!cleanup()) return@post
            }
            reconcile()
        }
    }

    fun setManual(value: Boolean, callback: (String) -> Unit = {}) {
        handler.post {
            if (value && !prefs.backendEnabled) {
                callback("请先启用「无线连接使用内置热点」")
                return@post
            }
            if (!value && sessions.any { !it.failed && !it.stopped.get() }) {
                callback("无线会话正在使用热点，请先停止无线连接")
                return@post
            }
            try {
                prefs.manualEnabled = value
                manual = value
                reconcile()
            } catch (_: Exception) {
                publish("热点设置保存失败")
            }
            callback(status)
        }
    }

    fun repairWifi(callback: (String) -> Unit) {
        handler.post {
            fun complete(message: String) {
                publish(message)
                callback(message)
            }
            val wifi = wifiManager()
            if (wifi == null) {
                complete("读不到车机 Wi-Fi 服务")
                return@post
            }
            if (running != null || sessions.any { !it.failed && !it.stopped.get() }) {
                callback("请先停止无线连接并关闭内置热点")
                return@post
            }
            val local = LocalHotspotOwner.existing()
            if (local?.busy == true) {
                local.retryLegacyRecovery { ok ->
                    if (ok) repairWifi(callback) else callback("系统本地热点仍未释放，请停止无线连接后重试")
                }
                return@post
            }
            if (!LegacyWifiControl.apQuiescent(wifi) || (!prefs.recoveryPending && CivicHotspotNetwork.hasAddress())) {
                complete("请先在车机设置或「热点」应用关闭其他热点，再点 Wi-Fi 修复")
                return@post
            }
            manual = false
            busy = true
            try {
                if (prefs.recoveryPending) {
                    // 仅在有 OpenHC 自己的恢复记录时才走 Root 清理；第三方热点仍由其所有者关闭。
                    if (!prefs.noteRecovery(true)) {
                        complete("无法保存 Wi-Fi 恢复记录")
                        return@post
                    }
                    if (!cleanup()) {
                        callback(status)
                        return@post
                    }
                }
                if (!LegacyWifiControl.apQuiescent(wifi) || CivicHotspotNetwork.hasAddress()) {
                    complete("热点仍占用网卡，请先关闭热点")
                    return@post
                }
                if (!LegacyWifiControl.stationHasAddress(wifi)) {
                    // 常规修复只走系统接口，不需要 Root，也不改已保存的网络。
                    if (!LegacyWifiControl.setStation(wifi, false)) {
                        LegacyWifiControl.setStation(wifi, true)
                        complete("Wi-Fi 网卡未能重新初始化，请在车机系统设置检查")
                        return@post
                    }
                    if (!LegacyWifiControl.setStation(wifi, true)) {
                        complete("Wi-Fi 未能开启，请在车机系统设置检查")
                        return@post
                    }
                }
                complete(if (LegacyWifiControl.awaitStationAddress(wifi)) "Wi-Fi 修复成功：已连接并取得 IP"
                    else "Wi-Fi 已开启，但未连接并取得 IP；请在系统设置选择已保存的网络后重试")
            } finally {
                busy = prefs.recoveryPending
            }
        }
    }

    /** Explicit action for a reinstalled app that no longer has its recovery record. */
    fun recoverOrphan(callback: (String) -> Unit) {
        handler.post {
            val wifi = wifiManager()
            if (wifi == null || !LegacyWifiControl.apQuiescent(wifi) || LocalHotspotOwner.existing()?.busy == true) {
                callback("请先在系统设置关闭车机热点")
                return@post
            }
            if (running != null || sessions.any { !it.failed && !it.stopped.get() }) {
                callback("请先停止无线连接并关闭内置热点")
                return@post
            }
            try {
                if (!cleanup(requireOwned = !prefs.recoveryPending, enableWifi = true)) {
                    callback(status)
                    return@post
                }
                manual = false
                runCatching { prefs.manualEnabled = false }
                val result = if (LegacyWifiControl.awaitStationAddress(wifi))
                    "遗留热点已清理，普通 Wi-Fi 已连接并取得 IP"
                else "遗留热点已清理，普通 Wi-Fi 已开启，但未取得 IP"
                publish(result)
                callback(result)
            } finally {
                busy = prefs.recoveryPending
            }
        }
    }

    fun inspect(callback: (String) -> Unit) {
        handler.post {
            if (running != null) {
                checkHealth()
            } else if (prefs.recoveryPending) {
                cleanup()
            } else {
                val result = root.execute(RootHotspotScripts.probe())
                publish(if (result.ok && "OHC_CHECK_OK" in result.output) "环境检查通过，尚未开启" else RootHotspotScripts.message(result.output))
            }
            callback(status)
        }
    }

    fun create(events: LocalHotspotEvents): LocalHotspotHandle = Lease(events)

    private inner class Lease(val events: LocalHotspotEvents) : LocalHotspotHandle {
        val stopped = AtomicBoolean(false)
        val started = AtomicBoolean(false)
        var delivered = false
        var failed = false
        override fun start() {
            if (!started.compareAndSet(false, true) || stopped.get()) return
            handler.post {
                if (!stopped.get()) { sessions.add(this); reconcile() }
            }
        }
        override fun stop() {
            if (!stopped.compareAndSet(false, true)) return
            handler.post { sessions.remove(this); reconcile() }
        }
        fun ready(info: LocalHotspot) {
            if (!stopped.get() && !delivered && !failed) {
                delivered = true
                events.onReady(info)
            }
        }
        fun fail(message: String) {
            if (!stopped.get() && !failed) {
                failed = true
                if (delivered) events.onLost(message) else events.onFailed(message)
            }
        }
    }

    private fun reconcile() {
        val wanted = prefs.backendEnabled && (manual || sessions.any { !it.failed && !it.stopped.get() })
        if (!wanted) {
            handler.removeCallbacks(monitor)
            if (running != null || prefs.recoveryPending) cleanup()
            return
        }
        if (running == null) {
            if (prefs.recoveryPending && !cleanup()) {
                sessions.toList().forEach { it.fail(status) }
                return
            }
            start()
        }
        running?.let { info -> sessions.toList().forEach { it.ready(info) } }
    }

    private fun start() {
        busy = true
        if (android.os.Build.VERSION.SDK_INT !in 16..19) {
            failed("Root 热点仅针对 Android 4.x 车机，请使用系统热点后端")
            return
        }
        publish("正在申请 root 并开启热点…")
        val config = try { prefs.config() } catch (_: Exception) {
            failed("热点参数读取失败")
            return
        }
        config.problem()?.let { failed(it); return }
        if (LocalHotspotOwner.existing()?.busy == true) {
            failed("系统本地热点正在使用，请先停止无线连接")
            return
        }
        val check = root.execute(RootHotspotScripts.probe())
        traceRoot("预检", check)
        if (!check.ok || "OHC_CHECK_OK" !in check.output) {
            if (DiagnosticLog.isEnabled()) {
                val wifi = wifiManager()
                tracePreflight(wifi, wifi?.let(LegacyWifiControl::apState), CivicHotspotNetwork.hasAddress())
            }
            failed(RootHotspotScripts.message(check.output))
            return
        }
        val wifi = wifiManager()
        val apState = wifi?.let(LegacyWifiControl::apState)
        val wlanHasHotspotAddress = CivicHotspotNetwork.hasAddress()
        tracePreflight(wifi, apState, wlanHasHotspotAddress)
        if (wifi == null || apState == null || !LegacyWifiControl.apQuiescent(apState) || wlanHasHotspotAddress) {
            failed("车机热点占用 wlan0；请先关闭其他热点，或使用外置热点模式")
            return
        }
        val wifiState = LegacyWifiControl.state(wifi)
        if (wifiState != WifiManager.WIFI_STATE_ENABLED && wifiState != WifiManager.WIFI_STATE_DISABLED) {
            failed("Wi-Fi 正在切换或状态未知，请稍后重试")
            return
        }
        val prepared = try {
            RootHotspotConfigFile.use(app.cacheDir, config) { file ->
                root.execute(RootHotspotScripts.prepare(file.absolutePath))
            }
        } catch (_: Exception) {
            failed("OpenHC 无法生成私有热点配置，未更改 Wi-Fi")
            return
        }
        traceRoot("准备配置", prepared)
        if (!prepared.ok || "OHC_PREPARED" !in prepared.output) {
            root.execute(RootHotspotScripts.discardPrepared(), 4_000)
            failed(RootHotspotScripts.message(prepared.output))
            return
        }
        if (!prefs.noteRecovery(wifiState == WifiManager.WIFI_STATE_ENABLED)) {
            root.execute(RootHotspotScripts.discardPrepared(), 4_000)
            failed("无法保存恢复记录，未更改 Wi-Fi")
            return
        }
        if (!LegacyWifiControl.setStation(wifi, false)) {
            trace("请求关闭普通 Wi-Fi 未完成：station=${LegacyWifiControl.state(wifi)}")
            val restored = cleanup()
            failed("车机 Wi-Fi 未完全关闭，已取消开热点" + if (restored) "；已恢复" else "；$status")
            return
        }
        if (DiagnosticLog.isEnabled()) trace("启动前：station=${LegacyWifiControl.state(wifi)}，channel=${config.channel}")
        val startLogWindow = if (DiagnosticLog.isEnabled()) System.currentTimeMillis() else null
        val failure = RootHotspotStartup.run(
            stillNeeded = { prefs.backendEnabled && (manual || sessions.any { !it.failed && !it.stopped.get() }) },
            execute = { stage -> root.execute(stage.script(), stage.timeoutMillis) },
            report = { stage, result -> traceRoot("启动/${stage.label}", result, config) },
        )
        if (failure != null) {
            val failedAt = System.currentTimeMillis()
            trace("启动流程未完成：$failure")
            val restored = cleanup()
            if (startLogWindow != null && DiagnosticLog.isEnabled()) {
                captureSystemLog(startLogWindow, failedAt, config)
            }
            failed(failure + if (restored) "；已回滚" else "；$status")
            return
        }
        val mac = CivicHotspotNetwork.bssid()
        if (mac == null) {
            val restored = cleanup()
            failed("读不到 wlan0 实际硬件地址" + if (restored) "；已回滚" else "；$status")
            return
        }
        running = LocalHotspot(
            "192.168.42.1", config.ssid,
            mac,
            config.password, 2407 + 5 * config.channel, "wlan0",
            HotspotMacSource.INTERFACE, HotspotFrequencySource.CONFIGURED, HotspotSecurity.OK,
        )
        publish("热点与 DHCP 已就绪（192.168.42.1）；手机是否连入请看无线连接状态")
        handler.removeCallbacks(monitor)
        handler.postDelayed(monitor, 5_000)
    }

    private fun failed(reason: String) {
        manual = false
        try { prefs.manualEnabled = false } catch (_: Exception) { }
        busy = prefs.recoveryPending
        publish(reason)
        sessions.toList().forEach { it.fail(reason) }
    }

    private fun cleanup(requireOwned: Boolean = false, enableWifi: Boolean = prefs.originalWifi): Boolean {
        handler.removeCallbacks(monitor)
        busy = true
        val wifi = wifiManager()
        if (wifi == null || !LegacyWifiControl.apQuiescent(wifi)) {
            publish("请先关闭车机系统热点，再恢复 Wi-Fi")
            return false
        }
        val wifiState = LegacyWifiControl.state(wifi)
        val resetInterface = wifiState == WifiManager.WIFI_STATE_DISABLED
        val result = root.execute(RootHotspotScripts.stop(resetInterface, requireOwned))
        traceRoot("清理（恢复普通 Wi-Fi=$enableWifi，station=$wifiState，要求有归属=$requireOwned）", result)
        running = null
        if (result.ok && "OHC_STOPPED" in result.output) {
            // 原来关闭时不再强制关一次：用户可能已在系统设置打开了 Wi-Fi。
            if (enableWifi && !LegacyWifiControl.setStation(wifi, true)) {
                publish("热点已清理，但 Wi-Fi 未能开启；请用设置里的「Wi-Fi 修复」重试")
                return false
            }
            val hasAddress = enableWifi && LegacyWifiControl.stationHasAddress(wifi)
            val reconnectRequested = enableWifi && !hasAddress && LegacyWifiControl.reconnectIfNeeded(wifi)
            if (!prefs.clearRecovery()) {
                busy = true
                publish("Wi-Fi 已恢复，但恢复记录保存失败，请点击检查重试")
                return false
            }
            busy = false
            publish(when {
                hasAddress -> "热点已关闭，车机 Wi-Fi 已连接并取得地址"
                reconnectRequested -> "热点已关闭，Wi-Fi 已开启，已请求连接保存的网络"
                enableWifi -> "热点已关闭，Wi-Fi 已开启，请在系统设置选择已保存的网络"
                else -> "热点已关闭"
            })
            return true
        }
        busy = true
        publish(RootHotspotScripts.message(result.output))
        return false
    }

    private fun wifiManager() = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private fun tracePreflight(wifi: WifiManager?, apState: Int?, hasHotspotAddress: Boolean) {
        if (!DiagnosticLog.isEnabled()) return
        val apQuiescent = apState?.let(LegacyWifiControl::apQuiescent)
        trace("预检状态：入口=${if (manual) "手动" else "无线会话"}，WifiManager=${wifi != null}，" +
            "station=${LegacyWifiControl.state(wifi)}，framework_ap=${apState ?: "不可读"}，" +
            "ap_check_passed=${apQuiescent ?: "不可读"}，wlan0_has_192.168.42.1=$hasHotspotAddress")
    }

    private fun traceRoot(phase: String, result: RootShell.Result, config: RootHotspotConfig? = null) {
        if (!DiagnosticLog.isEnabled()) return
        trace("$phase：ok=${result.ok}，shell_exit=${result.exitCode ?: "无"}，" +
            "timeout=${result.timedOut}，状态码=${RootHotspotDiagnostics.code(result)}")
        RootHotspotDiagnostics.messages(result, config).forEach { trace("$phase：$it") }
    }

    private fun trace(message: String) = DiagnosticLog.log("OpenHC-RootHotspot-Diag", message)

    private fun captureSystemLog(startedAt: Long, failedAt: Long, config: RootHotspotConfig) {
        val result = root.execute(HotspotSystemLog.readScript, timeoutMillis = 4_000, keepTail = true)
        if (!result.ok) {
            trace("系统日志：读取失败（shell_exit=${result.exitCode ?: "无"}，timeout=${result.timedOut}）")
            return
        }
        val lines = HotspotSystemLog.relevantLines(result.output, startedAt, failedAt, config)
        trace("系统日志：main/system，热点启动失败时间窗内 ${lines.size} 条相关记录" +
            if (lines.isEmpty()) "；车机未返回符合条件的系统日志" else "（脱敏）")
        for (line in lines) trace("系统日志：$line")
    }

    private fun checkHealth() {
        if (running == null) return
        val result = root.execute(RootHotspotScripts.health(), 8_000)
        if (!RootHotspotDiagnostics.confirms(result, "OHC_RUNNING")) {
            traceRoot("运行中健康检查", result)
            val reason = RootHotspotStartup.failure(RootHotspotStartup.Stage.HEALTH, result)
            val restored = cleanup()
            failed(reason + if (restored) "；已回滚" else "；$status")
        } else {
            handler.removeCallbacks(monitor)
            handler.postDelayed(monitor, 5_000)
        }
    }

    private fun publish(message: String) {
        if (status == message) return
        status = message
        DiagnosticLog.log("OpenHC-RootHotspot", message)
    }

    companion object {
        @android.annotation.SuppressLint("StaticFieldLeak") // 仅持有 Application，生命周期与进程一致。
        @Volatile private var instance: RootHotspotOwner? = null
        fun get(context: Context): RootHotspotOwner = instance ?: synchronized(this) {
            instance ?: RootHotspotOwner(context).also { instance = it }
        }
        fun existing(): RootHotspotOwner? = instance
    }
}
