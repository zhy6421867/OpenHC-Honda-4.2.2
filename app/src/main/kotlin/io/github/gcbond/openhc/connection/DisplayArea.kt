package io.github.gcbond.openhc.connection

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.view.View

/**
 * 投屏画面区域：「全屏显示」开时是整块屏幕；关时保留系统底部导航栏，画面让出它的位置（比如车机装了常驻
 * 悬浮底栏，全屏时会被它挡住）。声明给手机的屏幕尺寸必须和画面区域一致，手机才按它编码、不拉伸。
 */
internal object DisplayArea {
    /**
     * 这次连接开始时用的全屏设置。投屏页按它藏栏，保证画面区域和这次声明给手机的尺寸一致：
     * 连接中途改设置不影响本次（手机中途不理会尺寸变化）。
     */
    @Volatile
    var activeFullScreen: Boolean = true

    /** 非全屏窗口的实测区域，以及测量时的物理屏幕尺寸。 */
    @Volatile
    private var visibleArea: VisibleArea? = null

    private data class VisibleArea(val screenWidth: Int, val screenHeight: Int, val width: Int, val height: Int)

    /** v104：实际测量非全屏窗口，避免原车状态栏或导航栏遮挡。仅在首页有焦点且无键盘时调用。 */
    fun measureVisibleArea(context: Context, root: View) {
        if (root.width <= 0 || root.height <= 0) return
        val frame = Rect()
        root.getWindowVisibleDisplayFrame(frame)
        val width = minOf(root.width, frame.width())
        val height = minOf(root.height, frame.height())
        if (width < 2 || height < 2) return
        val screen = DeviceInfo.screen(context)
        visibleArea = VisibleArea(screen.width, screen.height, width, height)
    }

    /** 全屏时声明整屏；非全屏时声明实际窗口区域，宽高均对齐到偶数。 */
    fun screenFor(context: Context, fullScreen: Boolean): ScreenSpec {
        val screen = DeviceInfo.screen(context)
        if (fullScreen) return screen
        val measured = visibleArea?.takeIf { it.screenWidth == screen.width && it.screenHeight == screen.height }
        val width = (measured?.width ?: screen.width).coerceIn(2, screen.width.coerceAtLeast(2)) and 1.inv()
        val maxHeight = screen.height.coerceAtLeast(2)
        val height = (measured?.height ?: (maxHeight - statusBarHeight(context))).coerceIn(2, maxHeight) and 1.inv()
        return screen.copy(width = width, height = height)
    }

    /** 静默连接还没创建窗口时，至少按系统状态栏资源预留高度。 */
    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun statusBarHeight(context: Context): Int {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id != 0) context.resources.getDimensionPixelSize(id) else 0
    }
}
