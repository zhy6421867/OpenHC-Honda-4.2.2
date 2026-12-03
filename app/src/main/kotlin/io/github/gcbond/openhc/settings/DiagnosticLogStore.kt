package io.github.gcbond.openhc.settings

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.ArrayDeque

/** 应用私有目录中的两代日志，以及磁盘暂时写不了时的内存缓冲。 */
internal class DiagnosticLogStore(
    private val segmentBytes: Int = 512 * 1024,
    private val pendingLimit: Int = 128 * 1024,
    private val onWriteFailure: (String) -> Unit = {},
) {
    data class Snapshot(val content: String, val problem: String?)

    sealed interface ClearResult {
        data class Cleared(val hadEntries: Boolean) : ClearResult
        data class Failed(val reason: String) : ClearResult
    }

    private val lock = Any()
    private var active: File? = null
    private val pending = ArrayDeque<ByteArray>()
    private var pendingBytes = 0
    private var dropped = 0
    private var writeFailure: String? = null

    fun init(file: File?) = synchronized(lock) {
        active = file
        if (pending.isNotEmpty() || dropped > 0) persist()
    }

    fun location(): String? = synchronized(lock) { active?.absolutePath }

    fun append(line: String) = appendBatch(listOf(line))

    fun appendBatch(lines: List<String>) = synchronized(lock) {
        for (line in lines) {
            val bytes = line.toByteArray(Charsets.UTF_8)
            if (bytes.size <= minOf(segmentBytes, pendingLimit)) {
                pending.addLast(bytes)
                pendingBytes += bytes.size
                // 健康磁盘先落盘，再应用异常情况下的缓冲上限，避免大批量正常事件被丢。
                if (pendingBytes > pendingLimit && writeFailure == null) persist()
                while (pendingBytes > pendingLimit) {
                    pendingBytes -= pending.removeFirst().size
                    dropped++
                }
            } else {
                dropped++
            }
        }
        persist()
    }

    private fun persist() {
        val error = ioProblem {
            val file = active ?: throw IOException("应用日志目录不可用")
            if (dropped > 0) {
                appendToFile(file, lossNotice().toByteArray(Charsets.UTF_8))
                dropped = 0
            }
            while (pending.isNotEmpty()) {
                val line = pending.first
                appendToFile(file, line)
                pending.removeFirst()
                pendingBytes -= line.size
            }
        }
        if (error != null && error != writeFailure) onWriteFailure(error)
        writeFailure = error
    }

    private fun appendToFile(file: File, bytes: ByteArray) {
        // 先轮换，保留原来的文件，不原地截断。一次只轮换一个旧段。
        if (file.length() > 0 && file.length() + bytes.size > segmentBytes) {
            deleteIfPresent(archive(file))
            if (!file.renameTo(archive(file))) throw IOException("无法轮换日志")
        }
        RandomAccessFile(file, "rw").use { out ->
            val length = out.length()
            out.seek(length)
            try {
                out.write(bytes)
            } catch (e: IOException) {
                // 空间不足时尽量移除未写完的一行，保留内存原件以便重试。
                ioProblem { out.setLength(length) }
                throw e
            }
        }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        val sources = active
        val problems = mutableListOf<String>()
        val content = buildString {
            if (sources == null) {
                problems += "应用日志目录不可用"
            } else {
                ioProblem {
                    if (sources.parentFile?.isDirectory != true) throw IOException("应用日志目录不可用")
                }?.let { problems += it }
                for (source in listOf(archive(sources), sources)) {
                    ioProblem {
                        if (source.exists()) {
                            val contents = source.readText(Charsets.UTF_8)
                            if (contents.isNotEmpty()) {
                                append(contents)
                                if (!contents.endsWith('\n')) append('\n')
                            }
                        }
                    }?.let { problems += "读取日志失败：$it" }
                }
            }
            if (sources != null) writeFailure?.let { problems += "写入日志失败：$it" }
            if (dropped > 0) append(lossNotice())
            pending.forEach { append(String(it, Charsets.UTF_8)) }
        }
        Snapshot(content, problems.distinct().joinToString("；").ifEmpty { null })
    }

    fun clear(): ClearResult = synchronized(lock) {
        var hadEntries = pending.isNotEmpty() || dropped > 0
        val sources = active
        val problems = mutableListOf<String>()
        if (sources == null) {
            problems += "应用日志目录不可用"
        } else {
            for (source in listOf(sources, archive(sources))) {
                ioProblem {
                    hadEntries = source.length() > 0 || hadEntries
                    deleteIfPresent(source)
                }?.let { problems += it }
            }
        }
        pending.clear()
        pendingBytes = 0
        dropped = 0
        writeFailure = null
        if (problems.isEmpty()) ClearResult.Cleared(hadEntries) else ClearResult.Failed(problems.joinToString("；"))
    }

    private fun lossNotice() = "OpenHC-Diag/有 $dropped 条日志超过内存缓冲限制，未能保留\n"

    private fun archive(file: File) = File(file.parentFile, file.name + ".previous")

    private fun deleteIfPresent(file: File) {
        if (file.exists() && !file.delete()) throw IOException("无法删除旧日志文件")
    }

    private inline fun ioProblem(block: () -> Unit): String? = try {
        block()
        null
    } catch (e: IOException) {
        e.message ?: e.javaClass.simpleName
    } catch (e: RuntimeException) {
        e.javaClass.simpleName
    }
}
