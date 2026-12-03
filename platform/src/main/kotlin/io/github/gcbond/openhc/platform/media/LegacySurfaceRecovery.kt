package io.github.gcbond.openhc.platform.media

/** Android 4.x 的 Surface 没了就要释放解码器。用原来的帧缓存暂存一条短而完整的解码链。 */
internal class LegacySurfaceRecovery(private val cache: FrameCache) {
    private var detachedAtMs: Long? = null
    private var syncAtMs: Long? = null
    private var syncRevision = -1L

    val suspended: Boolean get() = detachedAtMs != null

    fun suspend(nowMs: Long) {
        if (detachedAtMs == null) detachedAtMs = nowMs
    }

    fun endSuspension() {
        detachedAtMs = null
    }

    fun keyFrame(nowMs: Long, revision: Long) {
        syncAtMs = nowMs
        syncRevision = revision
    }

    fun invalidate() {
        syncAtMs = null
        syncRevision = -1L
    }

    fun reset() {
        endSuspension()
        invalidate()
    }

    fun expired(nowMs: Long): Boolean =
        detachedAtMs?.let { nowMs - it > MAX_SUSPEND_MS } ?: true

    /** 判断能否继续保留或重放这段。上限只作用于恢复，不影响正常解码队列。 */
    fun rejection(nowMs: Long, revision: Long, appendBytes: Int? = null): String? {
        if (expired(nowMs)) return "surface_timeout"
        val sync = syncAtMs ?: return "no_sync_frame"
        if (nowMs - sync > MAX_CHAIN_AGE_MS) return "old_sync_frame"
        if (syncRevision != revision) return "parameter_change"
        if (!cache.active || !cache.historyComplete) return "incomplete"
        val extraEntry = if (appendBytes != null) 1 else 0
        if (cache.keptEntries + extraEntry > MAX_ENTRIES ||
            cache.keptBytes.toLong() + (appendBytes ?: 0) > MAX_BYTES
        ) return "cache_limit"
        return null
    }

    companion object {
        const val MAX_SUSPEND_MS = 8_000L
        const val MAX_CHAIN_AGE_MS = 12_000L
        const val MAX_ENTRIES = 300
        const val MAX_BYTES = 4 * 1024 * 1024
    }
}
