package io.github.gcbond.openhc.platform.usb

/**
 * A prompt belongs to a single device-enumeration phase. A foreground event cannot bypass
 * the auto-grant grace period or stack another dialog over one already requested.
 */
internal class UsbPermissionPrompt(private val minRequestGapMs: Long) {
    private var notBefore = 0L
    private var lastRequest: Long? = null
    private var pending = false
    val isPending: Boolean get() = pending

    fun begin(now: Long, graceMs: Long) {
        notBefore = now + graceMs
        lastRequest = null
        pending = false
    }

    fun delayMs(now: Long): Long = (notBefore - now).coerceAtLeast(0L)

    fun tryRequest(now: Long): Boolean {
        if (pending || now < notBefore) return false
        pending = true
        lastRequest = now
        return true
    }

    /** Explicit refusal/timeout may retry, but not immediately stack another dialog. */
    fun retry(now: Long): Long {
        notBefore = maxOf(now, lastRequest?.plus(minRequestGapMs) ?: now)
        pending = false
        return delayMs(now)
    }
}
