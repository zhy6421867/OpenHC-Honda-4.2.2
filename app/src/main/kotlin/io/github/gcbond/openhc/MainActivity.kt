package io.github.gcbond.openhc

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import io.github.gcbond.openhc.audio.MicPermission
import io.github.gcbond.openhc.connection.ConnectionController
import io.github.gcbond.openhc.connection.DisplayArea
import io.github.gcbond.openhc.connection.Notice
import io.github.gcbond.openhc.connection.Phase
import io.github.gcbond.openhc.platform.net.VpnConsent
import io.github.gcbond.openhc.projection.ProjectionView
import io.github.gcbond.openhc.projection.SystemBars
import io.github.gcbond.openhc.settings.AppSettings
import io.github.gcbond.openhc.settings.AudioPreferences
import io.github.gcbond.openhc.settings.ClarityPreferences
import io.github.gcbond.openhc.settings.DiagnosticLog
import io.github.gcbond.openhc.settings.LogExport
import io.github.gcbond.openhc.settings.MediaKeyPreferences
import io.github.gcbond.openhc.settings.PendingSetting
import io.github.gcbond.openhc.settings.ReconnectReminder
import io.github.gcbond.openhc.startup.BootStart
import io.github.gcbond.openhc.startup.BootStartPolicy
import io.github.gcbond.openhc.ui.HomeActions
import io.github.gcbond.openhc.ui.HomeView
import io.github.gcbond.openhc.ui.SettingsView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 唯一的界面：首页、设置、全屏投屏页。连接本身在 [ConnectionController] 和前台服务里，界面关掉不影响。
 *
 * android4-support 分支：从 ComponentActivity + Compose 改成系统 [Activity] + 原生 View。
 * 状态仍由 StateFlow 推过来，这里订阅后在主线程重画当前页面。
 * 权限申请从 registerForActivityResult 改成 requestPermissions / startActivityForResult（兼容安卓 4.1）。
 *
 * 插线拉起、开机自动打开、开机静默连接的逻辑与原版一致，见各方法上的说明。
 */
class MainActivity : Activity() {

    /**
     * 开始有线的来由。START：点了按钮；BOOT：开机等插线；USB_ATTACHED：系统按「设备接入」拉起（闸门关着的重新枚举也会来）；
     * PLUGGED：确认真插上了手机（界面开着时的设备接入、或回到前台时手机插着），插线优先。
     */
    private enum class StartKind { START, USB_ATTACHED, BOOT, PLUGGED }

    private enum class Screen { HOME, SETTINGS, PROJECTION }

    private lateinit var settings: AppSettings
    private var pendingStart: StartKind? = null

    /** 进设置页时「下次连接才生效」各项的值；回首页时对比，正在进行的连接用不上的改动弹框提醒。 */
    private var settingsOnEntry: Map<PendingSetting, String>? = null

    private val controller: ConnectionController get() = (application as OpenHcApp).connection


    private lateinit var root: FrameLayout
    private var homeView: HomeView? = null
    private var settingsView: SettingsView? = null
    private var projectionView: ProjectionView? = null
    private var projectionFrame: FrameLayout? = null
    private var projectionMessage: TextView? = null

    private var screen = Screen.HOME
    private var loggedScreen: Screen? = null
    private var autoShownAttempt = 0

    private lateinit var identity: IdentityLoader.Result
    private var scope: CoroutineScope? = null
    private var job: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = AppSettings(this)
        // 深浅色：设置里存着的那套（默认深色），页面重画时才读 Palette。
        io.github.gcbond.openhc.ui.Palette.dark = settings.darkTheme
        identity = IdentityLoader.load(this)

        root = FrameLayout(this).apply { setBackgroundColor(io.github.gcbond.openhc.ui.Palette.Background) }
        setContentView(root)
        SystemBars.show(window, root)
        root.viewTreeObserver.addOnGlobalLayoutListener {
            if (screen == Screen.HOME && hasWindowFocus()) DisplayArea.measureVisibleArea(this, root)
        }

        logUi("activity_created restored=${savedInstanceState != null}")
        if (savedInstanceState == null) handleLaunch(intent)
        observe()
    }

    /**
     * 订阅有线连接、解码器和触摸重置计数。
     * 每次变化都重画当前页面：页面结构简单，整体重建比做增量更新可靠，也不会有漏更新。
     */
    private fun observe() {
        val j = Job()
        job = j
        val s = CoroutineScope(Dispatchers.Main + j)
        scope = s
        s.launch { controller.state.collect { renderCurrent() } }
        s.launch { controller.decoder.collect { renderCurrent() } }
        s.launch { controller.touchResets.collect { renderCurrent() } }
        renderCurrent()
    }

    override fun onDestroy() {
        logUi("activity_destroy finishing=$isFinishing")
        job?.cancel()
        projectionView?.attachDecoder(null)
        super.onDestroy()
    }

    /**
     * 决定现在显示哪一页。
     *
     * 自动切投屏：进入投屏就切到投屏页；用户按返回回首页后，同一次连接不再强拉回去（用 attempt 记）。
     * 投屏结束回首页；要输连接码时也从设置页回首页。
     */
    private fun renderCurrent() {
        val wired = controller.state.value
        if (wired.phase == Phase.PROJECTING && autoShownAttempt != wired.attempt) {
            autoShownAttempt = wired.attempt
            screen = Screen.PROJECTION
        }
        if (screen == Screen.PROJECTION && wired.phase != Phase.PROJECTING) screen = Screen.HOME
        if (wired.phase == Phase.PAIRING && screen == Screen.SETTINGS) screen = Screen.HOME
        if (loggedScreen != screen) {
            logUi("page_change from=$loggedScreen")
            loggedScreen = screen
        }

        when (screen) {
            Screen.HOME -> showHome(wired)
            Screen.SETTINGS -> showSettings()
            Screen.PROJECTION -> showProjection()
        }
    }

    private fun showHome(
        wired: io.github.gcbond.openhc.connection.ConnectionUiState,
    ) {
        detachProjection()
        val view = homeView ?: HomeView(this).also { homeView = it }
        view.render(
            wired = wired,
            identity = identity,
            actions = HomeActions(
                onStart = { requestStart(StartKind.START) },
                onStop = { controller.stop() },
                onRetryNow = { controller.retryNow() },
                onGrantVpn = { requestStart(StartKind.START) },
                onResetTrustStore = { controller.resetTrustStoreAndStart() },
                phonePlugged = { controller.phonePlugged() },
            ),
            onShowProjection = {
                if (wired.phase == Phase.PROJECTING) {
                    logUi("user_open_projection")
                    screen = Screen.PROJECTION
                    renderCurrent()
                }
            },
            onOpenSettings = ::openSettings,
            onToggleTheme = ::applyTheme,
        )
        setContent(view)
    }

    /** 顶上太阳 / 月亮切换：设置里记下来，重画当前页（配色是 `get()` 属性，重画时才读）。 */
    private fun applyTheme(dark: Boolean) {
        settings.darkTheme = dark
        renderCurrent()
    }

    /** 打开设置页：先记下「下次连接才生效」各项此刻的值，回来时对比。 */
    private fun openSettings() {
        settingsOnEntry = pendingSettingsSnapshot()
        screen = Screen.SETTINGS
        renderCurrent()
    }

    /**
     * 从设置页回首页：有连接正用着旧设置（已经连上，或者已经开始、还在等手机）时，把改了、但要重新连接才生效的项列出来
     * 提醒一下；没在连接时下一次连接自然按新设置，不提醒。
     */
    private fun closeSettings() {
        val before = settingsOnEntry
        settingsOnEntry = null
        screen = Screen.HOME
        renderCurrent()
        if (before == null) return
        val app = application as OpenHcApp
        val wired = app.connection.state.value
        val changed = ReconnectReminder.changed(
            before,
            pendingSettingsSnapshot(),
            wiredActive = ReconnectReminder.wiredUsesOldSettings(wired.phase),
        )
        if (changed.isNotEmpty()) showReconnectReminder(changed, wired.phase == Phase.PROJECTING)
    }

    /** 「下次连接才生效」各项的当前值。键和设置页上显示的名字对得上。 */
    private fun pendingSettingsSnapshot(): Map<PendingSetting, String> {
        val audio = AudioPreferences(this)
        return PendingSetting.values().associateWith { key ->
            when (key) {
                PendingSetting.FPS -> settings.fps.toString()
                PendingSetting.UI_SCALE -> settings.uiScalePercent.toString()
                PendingSetting.CLARITY -> ClarityPreferences(this).clarity.name
                PendingSetting.FULL_SCREEN -> settings.fullScreen.toString()
                PendingSetting.MEDIA_KEYS -> MediaKeyPreferences(this).enabled.toString()
                PendingSetting.AUDIO_ENABLED -> audio.enabled.toString()
                PendingSetting.AUDIO_DELAY -> audio.delayMillis.toString()
                PendingSetting.NAVIGATION_STREAM -> audio.navigationStream.toString()
                PendingSetting.MEDIA_STREAM -> audio.mediaStream.toString()
            }
        }
    }

    /** 设置页上这一项的名字。 */
    private fun PendingSetting.label(): Int = when (this) {
        PendingSetting.FPS -> R.string.settings_fps
        PendingSetting.UI_SCALE -> R.string.settings_ui_scale
        PendingSetting.CLARITY -> R.string.settings_clarity
        PendingSetting.FULL_SCREEN -> R.string.settings_full_screen
        PendingSetting.MEDIA_KEYS -> R.string.settings_media_keys
        PendingSetting.AUDIO_ENABLED -> R.string.settings_audio_enabled
        PendingSetting.AUDIO_DELAY -> R.string.settings_audio_delay
        PendingSetting.NAVIGATION_STREAM -> R.string.settings_audio_navigation_stream
        PendingSetting.MEDIA_STREAM -> R.string.settings_audio_media_stream
    }

    /** 列出改了、但要重新连接才生效的项。 */
    private fun showReconnectReminder(changed: List<PendingSetting>, projecting: Boolean) {
        val names = changed.joinToString("\n") { "· " + getString(it.label()) }
        val message = getString(R.string.settings_reconnect_reminder_message, names) +
            if (projecting) "\n\n" + getString(R.string.settings_reconnect_reminder_projection) else ""
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.settings_reconnect_reminder_title)
            .setMessage(message)
            .setPositiveButton(R.string.settings_reconnect_reminder_ok, null)
            .show()
    }

    private fun showSettings() {
        detachProjection()
        val view = settingsView ?: SettingsView(this).also { settingsView = it }
        view.render(
            settings = settings,
            onBack = ::closeSettings,
            onToggleTheme = ::applyTheme,
        )
        setContent(view)
    }

    private fun showProjection() {
        val decoder = controller.decoder.value
        val state = controller.state.value
        val resets = controller.touchResets.value

        val view = projectionView ?: ProjectionView(this).also { projection ->
            projectionView = projection
            projection.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                    io.github.gcbond.openhc.settings.DiagnosticLog.log(
                        "OpenHC-Display",
                        "投屏窗口 " + (right - left) + "x" + (bottom - top) + "；全屏=" + projection.fullScreen,
                    )
                }
            }
        }
        view.diagnosticAttempt = state.attempt
        view.fullScreen = DisplayArea.activeFullScreen
        view.immersive = true
        view.setVideoSize(state.videoWidth, state.videoHeight)
        view.onInput = controller::sendInput
        view.attachDecoder(decoder)
        // touchResets 变了就重置一次触摸状态（发送端报告触摸对不上时）。
        if (view.tag != resets) {
            view.tag = resets
            view.resetTouches()
        }

        val frame = projectionFrame ?: FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val message = TextView(this@MainActivity).apply {
                setTextColor(android.graphics.Color.WHITE)
                textSize = 15f
                setBackgroundColor(0xAA000000.toInt())
                setPadding(dp(8), dp(6), dp(8), dp(6))
            }
            addView(message, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(12)
                topMargin = dp(12)
            })
            projectionMessage = message
            projectionFrame = this
        }
        val message = when {
            !state.firstFrame -> getString(R.string.projection_waiting_frame)
            state.decoderProblem != null -> getString(R.string.projection_decoder_problem, state.decoderProblem)
            else -> ""
        }
        projectionMessage?.apply {
            text = message
            visibility = if (message.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        }
        setContent(frame)
    }

    /** 换页时把投屏视图从窗口上摘下来（Surface 还给解码器前要先断开）。 */
    private fun detachProjection() {
        projectionView?.attachDecoder(null)
        if (projectionFrame?.parent === root) root.removeView(projectionFrame)
    }

    private fun setContent(view: android.view.View) {
        if (root.childCount == 1 && root.getChildAt(0) === view) return
        root.removeAllViews()
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun logUi(event: String) {
        val state = controller.state.value
        DiagnosticLog.log("OpenHC-UI", "[${state.attempt}] $event page=$screen phase=${state.phase} focus=${hasWindowFocus()}")
    }

    override fun onStart() {
        super.onStart()
        logUi("activity_start")
    }

    override fun onStop() {
        logUi("activity_stop")
        super.onStop()
    }

    override fun onUserLeaveHint() {
        logUi("user_leave_hint")
        super.onUserLeaveHint()
    }

    override fun onResume() {
        super.onResume()
        logUi("activity_resume")
        // 手机点「车机」图标暂停投屏时要回车机桌面，只在界面在前台时处理（见 CarHome）。
        io.github.gcbond.openhc.connection.CarHome.attach(this)
        // 回到前台时手机插着、没在连接、也没在这次插入上点过停止：当作刚插上（插线优先）。
        // 还没同意过 VPN 授权时不自动弹授权框（拒绝后每次回到前台都会弹），等用户点首页的按钮。
        controller.startIfPlugged { if (VpnConsent.isGranted(this)) requestStart(StartKind.PLUGGED) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        logUi("window_focus=$hasFocus")
        if (hasFocus && screen == Screen.HOME) {
            root.post {
                if (screen == Screen.HOME && hasWindowFocus()) DisplayArea.measureVisibleArea(this, root)
            }
        }
    }

    override fun onPause() {
        logUi("activity_pause")
        io.github.gcbond.openhc.connection.CarHome.detach(this)
        super.onPause()
    }

    /**
     * 界面没处理的方向盘、媒体键交给 [io.github.gcbond.openhc.input.MediaKeys]：有能发键的连接时转给手机并吃掉，
     * 系统就不再把它派给别的媒体应用；没有连接时照常交给系统。
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        io.github.gcbond.openhc.input.MediaKeys.onWindowKey(event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        io.github.gcbond.openhc.input.MediaKeys.onWindowKey(event) || super.onKeyUp(keyCode, event)

    /**
     * 返回键：设置页、投屏页都回首页；投屏时连接保持，可以再回到投屏画面。
     *
     * android4-support 分支：安卓 4.x 没有 OnBackPressedDispatcher / 预测性返回，只能走这个旧回调。
     * lint 的 GestureBackNavigation 是针对新系统的提醒，这里按设计忽略。
     */
    @Deprecated("安卓 4.x 上没有 OnBackPressedDispatcher")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        logUi("user_back")
        when (screen) {
            Screen.SETTINGS -> closeSettings()
            Screen.PROJECTION -> {
                screen = Screen.HOME
                renderCurrent()
            }
            Screen.HOME -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunch(intent)
    }

    private fun handleLaunch(intent: Intent?) {
        if (BootStart.isBootLaunch(intent)) {
            Log.i(TAG, "开机自动打开：开始等插线")
            requestStart(StartKind.BOOT)
        } else if (intent?.action == BootStartPolicy.ACTION_SHOW_PROJECTION) {
            Log.i(TAG, "开机静默连接：手机连上了，界面带到前台")
        } else {
            handleUsbAttach(intent)
        }
    }

    private fun handleUsbAttach(intent: Intent?) {
        if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        // 任务最初是插线拉起的话，从「最近任务」重开时系统会把那次的 Intent 再给一遍，那不是插线。
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        // 被「设备接入」拉起，说明用户在系统框里同意过用本应用打开手机：之后有线会话先等系统自动授权。
        settings.usbAttachAccepted = true
        logUi("activity_usb_attach")
        // 这次「接入」是不是真的插上了手机（不是手机切换模式时的重新枚举）：真插上了就直接走有线插入流程。
        controller.checkPlug { real ->
            if (real) requestStart(StartKind.PLUGGED) else requestStart(StartKind.USB_ATTACHED)
        }
    }

    private fun requestStart(kind: StartKind) {
        logUi("request_start trigger=$kind")
        pendingStart = kind
        askNextPermission()
    }

    /** 开始前的运行时权限按顺序问，每样只自动问一次；问完（同意与否）接着 [continueStart]。 */
    private fun askNextPermission() {
        if (pendingStart == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !settings.notificationPermissionAsked &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            settings.notificationPermissionAsked = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATION)
            return
        }
        val audio = AudioPreferences(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            audio.micEnabled && !audio.micPermissionAsked && !MicPermission.granted(this)
        ) {
            audio.micPermissionAsked = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        continueStart()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_NOTIFICATION -> askNextPermission()
            REQ_MIC -> {
                if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
                    Log.i(TAG, "用户没有给录音权限：这次不声明车机麦克风")
                    Toast.makeText(this, R.string.mic_permission_denied, Toast.LENGTH_LONG).show()
                }
                askNextPermission()
            }
        }
    }

    private fun continueStart() {
        val kind = pendingStart ?: return
        when (val consent = VpnConsent.check(this)) {
            VpnConsent.Status.Granted -> {
                pendingStart = null
                dispatch(kind)
            }
            is VpnConsent.Status.NeedsUserConsent -> try {
                @Suppress("DEPRECATION")
                startActivityForResult(consent.intent, REQ_VPN)
            } catch (e: ActivityNotFoundException) {
                pendingStart = null
                controller.reportBlocked(Notice.VpnUnavailable(getString(R.string.vpn_dialog_missing)))
            }
            is VpnConsent.Status.Unavailable -> {
                pendingStart = null
                controller.reportBlocked(Notice.VpnUnavailable(consent.reason))
            }
        }
    }

    @Deprecated("安卓 4.x 上没有 Activity Result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // 设置页「导出日志」：系统「另存为」界面选完目录回来，把日志写进去。
        if (requestCode == LogExport.REQ_SAVE) {
            val uri = if (resultCode == RESULT_OK) data?.data else null
            Toast.makeText(this, LogExport.finishSave(this, uri), Toast.LENGTH_LONG).show()
            return
        }
        if (requestCode != REQ_VPN) return
        val kind = pendingStart
        pendingStart = null
        if (kind == null) return
        if (resultCode == RESULT_OK && VpnConsent.isGranted(this)) {
            dispatch(kind)
        } else {
            Log.i(TAG, "用户没有同意 VPN 授权")
            controller.reportBlocked(Notice.VpnConsentRequired)
        }
    }

    private fun dispatch(kind: StartKind) {
        when (kind) {
            StartKind.START, StartKind.BOOT -> controller.start()
            StartKind.USB_ATTACHED, StartKind.PLUGGED -> controller.onUsbAttached()
        }
    }

    private companion object {
        const val TAG = "OpenHC-App"
        const val REQ_NOTIFICATION = 1001
        const val REQ_MIC = 1002
        const val REQ_VPN = 1003
    }
}
