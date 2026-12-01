package io.github.gcbond.openhc.startup

import io.github.gcbond.openhc.connection.Phase

enum class BootRoute {
    OPEN_UI, UI_FOR_IDENTITY, UI_FOR_VPN, SILENT_WIRED;

    val opensUi: Boolean get() = this != SILENT_WIRED
}

enum class SilentCheck { PENDING, WAITING, OPEN_UI }

class SilentSnapshot(val wiredWaiting: Boolean, val wiredBlocked: Boolean)

object SilentConnectPolicy {
    const val SETTLE_LIMIT_MS = 5_000L
    const val POLL_MS = 250L

    fun route(silent: Boolean, identityLoaded: Boolean, vpnGranted: Boolean): BootRoute = when {
        !silent -> BootRoute.OPEN_UI
        !identityLoaded -> BootRoute.UI_FOR_IDENTITY
        !vpnGranted -> BootRoute.UI_FOR_VPN
        else -> BootRoute.SILENT_WIRED
    }

    fun check(s: SilentSnapshot, deadlineReached: Boolean): SilentCheck = when {
        s.wiredWaiting -> SilentCheck.WAITING
        s.wiredBlocked || deadlineReached -> SilentCheck.OPEN_UI
        else -> SilentCheck.PENDING
    }
}

/** 有线投屏、首次配对和 USB 调试提示，每次连接各自最多带到前台一次。 */
class SilentSurfaceTracker {
    enum class What { PROJECTION, PIN, USB_DEBUGGING }
    data class Surface(val attempt: Int, val what: What)

    private val seen = HashSet<What>()
    private var lastAttempt = 0

    fun observe(uiVisible: Boolean, wiredPhase: Phase, wiredAttempt: Int, silent: () -> Boolean): Surface? {
        if (wiredAttempt != lastAttempt) {
            seen.clear()
            lastAttempt = wiredAttempt
        }
        val what = when (wiredPhase) {
            Phase.PROJECTING -> What.PROJECTION
            Phase.PAIRING -> What.PIN
            Phase.USB_DEBUGGING_ON -> What.USB_DEBUGGING
            else -> return null
        }
        if (!seen.add(what) || uiVisible || !silent()) return null
        return Surface(wiredAttempt, what)
    }
}
