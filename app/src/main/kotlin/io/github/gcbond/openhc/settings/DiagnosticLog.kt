package io.github.gcbond.openhc.settings

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 关键连接事件同时进 logcat 和应用私有日志；导出时只复制一份快照。 */
internal object DiagnosticLog {
    const val TAG = "OpenHC-Diag"
    private const val FILE_NAME = "openhc-diagnostic.log"
    private const val QUEUE_LIMIT = 256
    private const val MAX_TEXT = 1200
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val store = DiagnosticLogStore { Log.w(TAG, "写诊断日志失败：$it") }
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "OpenHC-Diagnostic").apply { isDaemon = true }
    }
    private val queueLock = Any()
    private val queue = ArrayDeque<String>()
    private var scheduled = false
    private var sequence = 0L
    private var dropped = 0
    @Volatile private var configuredLocation: String? = null

    fun init(context: Context) {
        val file = try {
            context.applicationContext.filesDir?.let { File(it, FILE_NAME) }
        } catch (_: RuntimeException) {
            null
        }
        configuredLocation = file?.absolutePath
        writer.execute { store.init(file) }
    }

    fun location(): String? = configuredLocation

    fun refreshWallTimeZone() = synchronized(queueLock) {
        timeFormat.timeZone = TimeZone.getDefault()
    }

    fun exportName(): String =
        "openhc-diagnostic-${SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())}.log"

    fun log(tag: String, message: String) {
        val singleLine = message.take(MAX_TEXT).replace('\n', ' ').replace('\r', ' ') +
            if (message.length > MAX_TEXT) "…" else ""
        synchronized(queueLock) {
            val wall = Date()
            val uptime = SystemClock.elapsedRealtime()
            if (queue.size >= QUEUE_LIMIT) {
                queue.removeFirst()
                dropped++
            }
            queue.addLast("${timeFormat.format(wall)} $tag/[pid=${Process.myPid()} #${++sequence} mono=${uptime}ms] $singleLine\n")
            if (!scheduled) {
                scheduled = true
                writer.execute { drain(writerTask = true) }
            }
        }
        Log.i(tag, singleLine)
    }

    private fun takePending(writerTask: Boolean): List<String> = synchronized(queueLock) {
        if (writerTask) scheduled = false
        if (queue.isEmpty()) return@synchronized emptyList()
        val lines = ArrayList<String>(queue.size + 1)
        if (dropped > 0) lines.add("$TAG/写入队列已满，丢失 $dropped 条旧日志\n")
        dropped = 0
        lines.addAll(queue)
        queue.clear()
        lines
    }

    private fun drain(writerTask: Boolean = false) {
        val lines = takePending(writerTask)
        if (lines.isNotEmpty()) store.appendBatch(lines)
    }

    private fun <T> readOnWriter(fallback: T, work: () -> T): T {
        val task = writer.submit(Callable { work() })
        return try {
            task.get(3, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            task.cancel(false)
            Thread.currentThread().interrupt()
            fallback
        } catch (e: Exception) {
            task.cancel(false)
            Log.w(TAG, "等待日志完成失败：${e.javaClass.simpleName}")
            fallback
        }
    }

    // 导出前把已排队的事件纳入快照，避免故障发生后立刻导出漏掉收尾。
    fun snapshot(): DiagnosticLogStore.Snapshot = readOnWriter(
        DiagnosticLogStore.Snapshot("", "日志存储暂未响应，请稍后重试"),
    ) {
        drain()
        store.snapshot()
    }

    fun clear(): DiagnosticLogStore.ClearResult = readOnWriter(
        DiagnosticLogStore.ClearResult.Failed("日志存储暂未响应，请稍后重试"),
    ) {
        drain()
        store.clear()
    }
}
