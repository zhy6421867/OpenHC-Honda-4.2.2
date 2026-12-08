package io.github.gcbond.openhc.hotspot

import android.content.Context
import android.os.Build

internal class RootHotspotPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("civic-root-hotspot", Context.MODE_PRIVATE)
    val externalEnabled: Boolean get() = prefs.getBoolean("external", false)
    val backendEnabled: Boolean
        // The Civic backend only runs on Android 4.x. A saved choice still takes precedence.
        get() = !externalEnabled && prefs.getBoolean("backend", Build.VERSION.SDK_INT in 16..19)

    fun selectBackend(root: Boolean = false, external: Boolean = false): Boolean {
        require(!root || !external)
        return prefs.edit().putBoolean("backend", root).putBoolean("external", external)
            .putBoolean("manual", false).putBoolean("auto", false).commit()
    }

    // 升级后不自动重启旧版留下的手动/亮屏热点。保留恢复记录，先归还网卡。
    fun migrateV202() {
        if (!prefs.getBoolean("v202", false)) {
            prefs.edit().remove("manual").remove("auto").putBoolean("v202", true).commit()
        }
    }

    fun externalConfig() = ExternalHotspotConfig(
        prefs.getString("externalSsid", null).orEmpty(), prefs.getString("externalPassword", null).orEmpty(),
        prefs.getInt("externalChannel", 6),
    )

    fun saveExternal(config: ExternalHotspotConfig): Boolean = config.problem() == null && prefs.edit()
        .putString("externalSsid", config.ssid).putString("externalPassword", config.password)
        .putInt("externalChannel", config.channel).commit()

    var manualEnabled: Boolean
        get() = prefs.getBoolean("manual", false)
        set(value) { check(prefs.edit().putBoolean("manual", value).commit()) { "热点设置保存失败" } }
    val recoveryPending: Boolean get() = prefs.getBoolean("recovery", false)
    val originalWifi: Boolean get() = prefs.getBoolean("originalWifi", false)

    fun noteRecovery(originalWifi: Boolean): Boolean =
        prefs.edit().putBoolean("recovery", true).putBoolean("originalWifi", originalWifi).commit()

    fun clearRecovery(): Boolean = prefs.edit().putBoolean("recovery", false).commit()

    fun config(): RootHotspotConfig {
        // 批量读取同一个快照，避免与正在保存名称和密码的设置页交错。
        val saved = prefs.all
        return RootHotspotDefaults.resolve(saved["ssid"] as? String, saved["password"] as? String,
            saved["channel"] as? Int ?: RootHotspotDefaults.CHANNEL, saved["apple"] as? Boolean ?: false)
    }

    fun resetConfig(): Boolean = save(RootHotspotDefaults.fresh())

    fun save(config: RootHotspotConfig): Boolean {
        require(config.problem() == null) { config.problem() ?: "参数错误" }
        return prefs.edit().putString("ssid", config.ssid).putString("password", config.password)
            .putInt("channel", config.channel).putBoolean("apple", config.appleMarker).commit()
    }
}

internal object RootHotspotDefaults {
    const val SSID = "Honda"
    const val PASSWORD = "12345678"
    const val CHANNEL = 6

    fun fresh(): RootHotspotConfig = resolve(null, null)

    fun resolve(
        savedSsid: String?,
        savedPassword: String?,
        channel: Int = CHANNEL,
        appleMarker: Boolean = false,
    ): RootHotspotConfig = RootHotspotConfig(
        // v207 及以前可能只存下自动生成的密码，名称隐式为 Honda-OpenHC。继续使用原来的整组凭据。
        savedSsid ?: if (savedPassword == null) SSID else "Honda-OpenHC",
        savedPassword ?: PASSWORD,
        channel,
        appleMarker,
    )
}
