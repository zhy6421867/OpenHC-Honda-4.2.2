package io.github.gcbond.openhc.hotspot

import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/** API 16 兼容、有界输出、有限等待。调用方负责脱敏明确标记的诊断输出。 */
internal class RootShell {
    class Result(
        val ok: Boolean,
        val output: String,
        val exitCode: Int? = null,
        val timedOut: Boolean = false,
        val diagnostics: List<String> = emptyList(),
    )
    private var command: List<String>? = null

    fun executeUnprivileged(script: String, timeoutMillis: Long, outputLimit: Int): Result =
        run(listOf("sh"), "$script\nexit\n", timeoutMillis, keepTail = true, outputLimit = outputLimit)

    fun execute(script: String, timeoutMillis: Long = 25_000, keepTail: Boolean = false,
                outputLimit: Int = 16_384): Result {
        var selected = command
        if (selected == null) {
            for (candidate in listOf(listOf("su", "-c", "sh"), listOf("su", "0", "sh"))) {
                val check = run(candidate, "id\nexit\n", 15_000)
                if (check.ok && Regex("""(?:^|\s)uid=0(?:\(|\s)""").containsMatchIn(check.output)) {
                    selected = candidate
                    command = candidate
                    break
                }
            }
        }
        return selected?.let { run(it, "$script\nexit\n", timeoutMillis, keepTail, outputLimit) }
            ?: Result(false, "OHC_ROOT_DENIED")
    }

    private fun run(args: List<String>, script: String, timeoutMillis: Long,
                    keepTail: Boolean = false, outputLimit: Int = 16_384): Result {
        var process: Process? = null
        return try {
            val child = ProcessBuilder(args).redirectErrorStream(true).start()
            process = child
            val bytes = BoundedRootOutput(outputLimit, keepTail)
            val done = AtomicBoolean(false)
            val reader = Thread({
                try { drain(child.inputStream, bytes) } catch (_: Exception) { }
                finally { done.set(true) }
            }, "OpenHC-RootOutput").apply { isDaemon = true; start() }
            val deadline = System.nanoTime() + timeoutMillis * 1_000_000
            // stdin 另起线程，防 root 授权框未处理时大脚本写满管道卡死。
            val input = Thread({
                try { child.outputStream.use { it.write(script.toByteArray(Charsets.UTF_8)) } } catch (_: Exception) { }
            }, "OpenHC-RootInput").apply { isDaemon = true; start() }
            var code: Int? = null
            while (System.nanoTime() < deadline) {
                code = try { child.exitValue() } catch (_: IllegalThreadStateException) { null }
                if (code != null) break
                Thread.sleep(50)
            }
            if (code == null) child.destroy()
            input.join(200)
            reader.join(300)
            val text = synchronized(bytes) { String(bytes.toByteArray(), Charsets.UTF_8) }
            val (diagnostics, status) = RootHotspotDiagnostics.split(text)
            Result(code == 0 && done.get(), status, code, timedOut = code == null, diagnostics = diagnostics)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            Result(false, "")
        } catch (_: Exception) {
            Result(false, "")
        } finally {
            process?.let {
                try { it.outputStream.close() } catch (_: Exception) { }
                try { it.inputStream.close() } catch (_: Exception) { }
                try { it.errorStream.close() } catch (_: Exception) { }
                it.destroy()
            }
        }
    }

    private fun drain(input: InputStream, bytes: BoundedRootOutput) {
        val buffer = ByteArray(1024)
        input.use {
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                synchronized(bytes) { bytes.write(buffer, count) }
            }
        }
    }
}

/** Root 热点命令保留输出头部的状态码；系统日志快照改保留更接近失败的新记录。 */
internal class BoundedRootOutput(private val capacity: Int, private val keepTail: Boolean) {
    private val buffer = ByteArray(capacity)
    private var size = 0
    private var start = 0

    fun write(from: ByteArray, count: Int) {
        if (!keepTail) {
            val copied = minOf(count, capacity - size)
            System.arraycopy(from, 0, buffer, size, copied)
            size += copied
            return
        }
        val copied = minOf(count, capacity)
        val dropped = (size + copied - capacity).coerceAtLeast(0)
        start = (start + dropped) % capacity
        size -= dropped
        val end = (start + size) % capacity
        val first = minOf(copied, capacity - end)
        System.arraycopy(from, count - copied, buffer, end, first)
        System.arraycopy(from, count - copied + first, buffer, 0, copied - first)
        size += copied
    }

    fun toByteArray(): ByteArray {
        val result = ByteArray(size)
        val first = minOf(size, capacity - start)
        System.arraycopy(buffer, start, result, 0, first)
        System.arraycopy(buffer, 0, result, first, size - first)
        return result
    }
}
