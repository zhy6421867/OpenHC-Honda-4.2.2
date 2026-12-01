package io.github.gcbond.openhc.connection

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.view.View

/** 声明的画布与投屏窗口保持同一比例。非全屏时用可见窗口，给原车状态栏和导航栏留位。 */
internal object DisplayArea {
    /** 每次连接开始时固定；中途修改设置在下次握手时生效。 */
    @Volatile
    var activeFullScreen: Boolean = true

    private data class VisibleArea(val screenWidth: Int, val screenHeight: Int, val width: Int, val height: Int)

    @Volatile
    private var visibleArea: VisibleArea? = null

    private val frame = Rect()

    /** 在首页窗口具有焦点且布局完成时调用，避免把全屏、授权框和键盘的尺寸记录为原车区域。 */
    fun measureVisibleArea(context: Context, root: View) {
        if (root.width <= 0 || root.height <= 0) return
        root.getWindowVisibleDisplayFrame(frame)
        val width = minOf(root.width, frame.width())
        val height = minOf(root.height, frame.height())
        if (width < 2 || height < 2) return
        val screen = DeviceInfo.screen(context)
        visibleArea = VisibleArea(screen.width, screen.height, width, height)
    }

    fun screenFor(context: Context, fullScreen: Boolean): ScreenSpec {
        val screen = DeviceInfo.screen(context)
        if (fullScreen) return screen
        val measured = visibleArea?.takeIf { it.screenWidth == screen.width && it.screenHeight == screen.height }
        val width = (measured?.width ?: screen.width).coerceIn(2, screen.width.coerceAtLeast(2)) and 1.inv()
        val maxHeight = screen.height.coerceAtLeast(2)
        val height = (measured?.height ?: (maxHeight - statusBarHeight(context))).coerceIn(2, maxHeight) and 1.inv()
        return screen.copy(width = width, height = height)
    }

    // 后台静默连接时还没有窗口，先按系统的状态栏资源预留；打开过首页后改用实际尺寸。
    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun statusBarHeight(context: Context): Int {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id != 0) context.resources.getDimensionPixelSize(id) else 0
    }
}
