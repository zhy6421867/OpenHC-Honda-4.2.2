package io.github.gcbond.openhc.settings

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 关键连接事件同时进 logcat 和应用私有日志；导出时只复制一份快照。 */
internal object DiagnosticLog {
    const val TAG = "OpenHC-Diag"
    private const val FILE_NAME = "openhc-diagnostic.log"
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val store = DiagnosticLogStore { Log.w(TAG, "写诊断日志失败：$it") }

    fun init(context: Context) {
        val file = try {
            context.applicationContext.filesDir?.let { File(it, FILE_NAME) }
        } catch (_: RuntimeException) {
            null
        }
        store.init(file)
    }

    fun location(): String? = store.location()

    fun exportName(): String =
        "openhc-diagnostic-${SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())}.log"

    fun log(tag: String, message: String) {
        Log.i(tag, message)
        synchronized(timeFormat) {
            store.append("${timeFormat.format(Date())} $tag/$message\n")
        }
    }

    fun clear() = store.clear()

    fun snapshot(): DiagnosticLogStore.Snapshot = store.snapshot()
}
