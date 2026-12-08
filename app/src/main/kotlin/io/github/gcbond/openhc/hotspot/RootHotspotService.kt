package io.github.gcbond.openhc.hotspot

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.gcbond.openhc.AppIntents
import io.github.gcbond.openhc.R

/** 手动开启时保活；启动应用时只处理未完成的回滚，不自动开热点。 */
class RootHotspotService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = RootHotspotPreferences(this)
        if (Build.VERSION.SDK_INT !in 16..19 || (!prefs.recoveryPending && !prefs.manualEnabled)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        startForeground(3, NotificationCompat.Builder(this, "civic-hotspot")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("车机热点管理；点击打开 OpenHC")
            .setContentIntent(AppIntents.openApp(this))
            .setOngoing(true).setOnlyAlertOnce(true).build())
        RootHotspotOwner.get(this)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        fun sync(context: Context) {
            if (Build.VERSION.SDK_INT !in 16..19) return
            val prefs = RootHotspotPreferences(context)
            val intent = Intent(context, RootHotspotService::class.java)
            if (prefs.recoveryPending || (prefs.backendEnabled && prefs.manualEnabled)) {
                context.startService(intent)
            } else {
                context.stopService(intent)
            }
        }
    }
}
