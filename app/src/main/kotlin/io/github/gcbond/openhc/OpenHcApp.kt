package io.github.gcbond.openhc

import android.app.Application
import android.content.Context
import android.os.Build
import io.github.gcbond.openhc.connection.ConnectionController
import io.github.gcbond.openhc.settings.DiagnosticEnvironment
import io.github.gcbond.openhc.settings.DiagnosticLog
import io.github.gcbond.openhc.startup.ProjectionSurfacer

class OpenHcApp : Application() {

    /**
     * 安卓 4.1～4.4 要先装 MultiDex 才能加载第二个 dex（方法数超过 64K）。
     * 5.0 起系统自带多 dex，[MultiDex.install] 内部会自己跳过。
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        androidx.multidex.MultiDex.install(this)
    }

    /** 有线投屏的总调度，进程内唯一。 */
    val connection: ConnectionController by lazy { ConnectionController(this) }

    /** 本应用有没有界面在前台。 */
    internal val uiVisibility = UiVisibility()

    /** 开机静默连接：手机连上时把界面带到前台（静默关着时什么都不做）。 */
    private val surfacer by lazy { ProjectionSurfacer(this) }

    override fun onCreate() {
        super.onCreate()
        // 诊断日志要尽早初始化：后面各层的连接日志都往这个文件里写。
        DiagnosticLog.init(this)
        val now = System.currentTimeMillis()
        DiagnosticLog.log(
            DiagnosticLog.TAG,
            "应用启动 ${BuildConfig.VERSION_NAME} API=${Build.VERSION.SDK_INT} timeline=2 " +
                "epoch_ms=$now offset_ms=${java.util.TimeZone.getDefault().getOffset(now)} mono=elapsedRealtime",
        )
        DiagnosticEnvironment.register(this)
        registerActivityLifecycleCallbacks(uiVisibility)
        connection.addHostListener { surfacer.onStateChanged() }
    }
}
