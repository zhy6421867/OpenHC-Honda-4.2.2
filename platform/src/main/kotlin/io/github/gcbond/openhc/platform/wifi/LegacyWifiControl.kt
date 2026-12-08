package io.github.gcbond.openhc.platform.wifi

import android.net.wifi.WifiManager
import android.net.wifi.SupplicantState
import android.os.SystemClock

/** 旧车机上的 Wi-Fi 框架切换。调用者负责确认热点由谁管理、在工作线程运行。 */
@Suppress("DEPRECATION")
object LegacyWifiControl {
    fun state(manager: WifiManager?): Int = try {
        manager?.wifiState ?: WifiManager.WIFI_STATE_UNKNOWN
    } catch (_: RuntimeException) { WifiManager.WIFI_STATE_UNKNOWN }

    fun apState(manager: WifiManager): Int = LegacyHotspot.state(manager)

    fun apQuiescent(manager: WifiManager): Boolean = apQuiescent(apState(manager))

    fun apQuiescent(state: Int): Boolean = when (state) {
        -1, 11, 14 -> true // 未知、关闭、失败（旧版框架状态）
        else -> false
    }

    fun awaitApStopped(manager: WifiManager): Boolean = await { apQuiescent(manager) }

    /** 调用方已经确认没有外置热点；撤销系统框架里未释放的旧 AP 请求。 */
    fun stopFrameworkAp(manager: WifiManager): Boolean {
        try { LegacyHotspot.enable(manager, null, false) } catch (_: RuntimeException) { }
        return awaitApStopped(manager)
    }

    fun setStation(manager: WifiManager, enabled: Boolean): Boolean {
        val expected = if (enabled) WifiManager.WIFI_STATE_ENABLED else WifiManager.WIFI_STATE_DISABLED
        if (state(manager) == expected) return true
        val accepted = try { manager.setWifiEnabled(enabled) } catch (_: RuntimeException) { false }
        return accepted && await { state(manager) == expected }
    }

    /** 让系统尝试连回已保存的网络。未连上时也不删除、改写任何 Wi-Fi 配置。 */
    fun stationHasAddress(manager: WifiManager): Boolean = try {
        val info = manager.connectionInfo
        state(manager) == WifiManager.WIFI_STATE_ENABLED && info != null &&
            info.supplicantState == SupplicantState.COMPLETED && info.ipAddress != 0 && info.networkId >= 0 &&
            !CivicHotspotNetwork.hasAddress()
    } catch (_: RuntimeException) { false }

    fun reconnectIfNeeded(manager: WifiManager): Boolean = try {
        stationHasAddress(manager) || manager.reconnect()
    } catch (_: RuntimeException) { false }

    fun awaitStationAddress(manager: WifiManager): Boolean {
        if (stationHasAddress(manager)) return true
        reconnectIfNeeded(manager)
        return await(15_000L) { stationHasAddress(manager) }
    }

    private inline fun await(timeoutMs: Long = 8_000L, check: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!check()) {
            if (SystemClock.elapsedRealtime() >= deadline) return false
            SystemClock.sleep(200)
        }
        return true
    }
}
