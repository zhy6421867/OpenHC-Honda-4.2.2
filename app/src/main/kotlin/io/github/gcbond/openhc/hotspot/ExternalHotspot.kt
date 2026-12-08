package io.github.gcbond.openhc.hotspot

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import io.github.gcbond.openhc.platform.compat.PlatformCompat
import io.github.gcbond.openhc.platform.wifi.CivicHotspotNetwork
import io.github.gcbond.openhc.platform.wifi.HotspotFrequencySource
import io.github.gcbond.openhc.platform.wifi.HotspotMacSource
import io.github.gcbond.openhc.platform.wifi.HotspotSecurity
import io.github.gcbond.openhc.platform.wifi.LocalHotspot
import io.github.gcbond.openhc.platform.wifi.LocalHotspotEvents
import io.github.gcbond.openhc.platform.wifi.LocalHotspotHandle
import java.util.concurrent.atomic.AtomicBoolean

internal class ExternalHotspotConfig(val ssid: String, val password: String, val channel: Int) {
    fun problem(): String? = when {
        ssid.isBlank() || ssid.toByteArray(Charsets.UTF_8).size > 32 -> "请填写外置热点名称（1–32 个 UTF-8 字节）"
        ssid.any { it.isISOControl() } || "##" in ssid -> "热点名称不能含控制字符或 ##"
        password.isBlank() || password.length !in 8..63 || password.any { it.code !in 32..126 } || "##" in password ->
            "请填写外置热点的 WPA2 密码（8–63 位可打印 ASCII，不能含 ##）"
        channel !in 1..13 -> "请填写与外置热点一致的 2.4 GHz 信道（1–13）"
        else -> null
    }

    val frequencyMhz: Int get() = 2407 + channel * 5
}

/** 只通过附件公开的 Activity 让车主管理热点；不读对方的私有设置，也不代替它控制网卡。 */
internal object ExternalHotspotApp {
    private const val PACKAGE = "com.shilapi.roothotspot"
    private val component = ComponentName(PACKAGE, "$PACKAGE.MainActivity")

    fun available(context: Context): Boolean = Build.VERSION.SDK_INT in 17..19 && try {
        @Suppress("DEPRECATION")
        context.packageManager.getActivityInfo(component, 0).let { it.exported && it.enabled && it.applicationInfo.enabled }
    } catch (_: Exception) { false }

    fun open(context: Context): Boolean {
        if (!available(context)) return false
        return try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: RuntimeException) { false }
    }
}

/** 借用外置热点的固定网关和真实 BSSID；释放无线会话时只停止监听。 */
internal class ExternalHotspot(
    private val config: ExternalHotspotConfig,
    private val events: LocalHotspotEvents,
    private val log: (String) -> Unit,
) : LocalHotspotHandle {
    private val thread = HandlerThread("OpenHC-ExternalHotspot").also { it.start() }
    private val handler = Handler(thread.looper)
    private val stopped = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private var deadline = 0L
    private var bssid: String? = null
    private val poll = Runnable { poll() }

    override fun start() {
        if (!started.compareAndSet(false, true) || stopped.get()) return
        handler.post {
            deadline = SystemClock.elapsedRealtime() + 5_000L
            poll()
        }
    }

    private fun poll() {
        if (stopped.get()) return
        val current = CivicHotspotNetwork.bssid()
        val ready = bssid
        if (ready != null) {
            if (current != ready) {
                events.onLost("外置热点已关闭或 wlan0 地址发生变化")
                stop()
            } else handler.postDelayed(poll, 2_000L)
            return
        }
        if (current != null) {
            bssid = current
            val hotspot = LocalHotspot(CivicHotspotNetwork.IP, config.ssid, current, config.password,
                config.frequencyMhz, CivicHotspotNetwork.INTERFACE, HotspotMacSource.INTERFACE,
                HotspotFrequencySource.CONFIGURED, HotspotSecurity.OK)
            log("外置热点网卡就绪：$hotspot；信道来自用户设置")
            events.onReady(hotspot)
            handler.postDelayed(poll, 2_000L)
        } else if (SystemClock.elapsedRealtime() < deadline) {
            handler.postDelayed(poll, 500L)
        } else {
            events.onFailed(if (CivicHotspotNetwork.hasAddress()) "外置热点 wlan0 的 BSSID 读不到"
                else "外置热点未就绪（wlan0 没有 ${CivicHotspotNetwork.IP}）；请打开「热点」应用并开启")
            stop()
        }
    }

    override fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        handler.removeCallbacks(poll)
        PlatformCompat.quitThread(thread)
    }
}
