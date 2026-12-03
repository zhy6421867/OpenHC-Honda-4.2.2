package io.github.gcbond.openhc.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.gcbond.openhc.BuildConfig
import io.github.gcbond.openhc.R
import io.github.gcbond.openhc.connection.DisplayPlan
import io.github.gcbond.openhc.connection.ScreenSpec
import io.github.gcbond.openhc.connection.UsbAutoConnect
import io.github.gcbond.openhc.connection.VideoClarity
import io.github.gcbond.openhc.platform.media.AudioPreview
import io.github.gcbond.openhc.platform.media.AudioStreamChoice
import io.github.gcbond.openhc.platform.media.AudioUsage
import io.github.gcbond.openhc.platform.net.VpnConsent
import io.github.gcbond.openhc.settings.AppSettings
import io.github.gcbond.openhc.settings.AudioPreferences
import io.github.gcbond.openhc.settings.ClarityPreferences
import io.github.gcbond.openhc.settings.DiagnosticLog
import io.github.gcbond.openhc.settings.DiagnosticLogStore
import io.github.gcbond.openhc.settings.LogExport
import io.github.gcbond.openhc.settings.MediaKeyPreferences
import io.github.gcbond.openhc.settings.PcmPhoneRecord
import io.github.gcbond.openhc.startup.BootOutcome
import io.github.gcbond.openhc.startup.BootRecord
import io.github.gcbond.openhc.startup.BootStart
import io.github.gcbond.openhc.startup.BootStartPolicy
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * 设置页：画面、方向盘按键、连接方式、启动、声音（实验）、诊断。
 *
 * android4-support 分支：从 Compose 改成原生 View。结构与原版一致：
 * 顶栏「设置」+ 生效说明 + 「返回」；宽屏两列（左：画面、方向盘按键；右：连接方式、启动、声音、诊断），窄屏一列。
 * 每次 [render] 重建整页 —— 设置项都是即时生效的，重建最简单可靠。
 */
/** 内容宽到这个值才在左边排分类目录（和 main 的 RAIL_MIN 一致）。 */
private const val RAIL_MIN = 700f

/** 设置的分类：左边目录的一项，对应一类设置。 */
private enum class SettingsCategory(val label: Int, val glyph: String) {
    PICTURE(R.string.settings_group_picture, Glyphs.Monitor),
    CONNECTION(R.string.settings_group_connection, Glyphs.Plug),
    STARTUP(R.string.settings_boot_title, Glyphs.Power),
    AUDIO(R.string.settings_audio, Glyphs.Speaker),
    KEYS(R.string.settings_media_keys, Glyphs.Wheel),
    DIAGNOSTICS(R.string.settings_group_diagnostic, Glyphs.Document),
}

internal class SettingsView(context: Context) : ScrollView(context) {

    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var onBackAction: () -> Unit = {}
    private var renderFn: (() -> Unit)? = null

    /** 宽屏目录里选中的那一类（页面重建时保留，不跟着 render 重置）。 */
    private var selectedCategory = SettingsCategory.PICTURE

    /** 现在是不是「左边有目录」的排法：有目录时组名不重复写（目录已经写了分类名）。 */
    private var railMode = false


    init {
        setBackgroundColor(Palette.Background)
        isFillViewport = true
        addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun render(
        settings: AppSettings,
        onBack: () -> Unit,
        onToggleTheme: (Boolean) -> Unit = {},
    ) {
        onBackAction = onBack
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val heightDp = resources.displayMetrics.heightPixels / resources.displayMetrics.density
        compactPage = heightDp < Dimens.CompactHeight
        val compact = compactPage
        val side = context.dp(if (widthDp >= Dimens.WIDE_PAGE_MIN) Dimens.PageSide else Dimens.PageSideNarrow)
        // 内容够宽才在左边排分类目录（和 main 的 RAIL_MIN 一致）。
        val rail = widthDp - 2 * (if (widthDp >= Dimens.WIDE_PAGE_MIN) Dimens.PageSide else Dimens.PageSideNarrow) >= RAIL_MIN
        railMode = rail

        // 重画用同一个入口：设置项改完调 rebuild() 刷新界面。
        val rebuild = {
            render(settings, onBack, onToggleTheme)
        }
        renderFn = rebuild

        root.removeAllViews()
        setBackgroundColor(Palette.Background)
        root.setPadding(side, 0, side, 0)
        root.addView(
            topBar(rail, onToggleTheme),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(if (compact) 10f else 18f)
            },
        )

        if (rail) {
            // 宽屏：左边分类目录，右边只显示选中的那一类。
            root.addView(
                railLayout(settings, rebuild, compact),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(if (compact) 12f else 20f)
                },
            )
            return
        }

        // 窄屏：不排目录，各组从上到下排一列。
        root.addView(
            context.textView(context.getString(R.string.settings_apply_hint), sizeSp = UiType.footer(compact), color = Palette.Muted),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(8f)
            },
        )
        val column = context.column()
        SettingsCategory.entries.forEachIndexed { index, category ->
            column.addView(
                categoryContent(category, settings, rebuild, compact),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (index > 0) topMargin = context.dp(if (compact) 12f else 20f)
                },
            )
        }
        column.addView(footer(compact), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(20f)
            bottomMargin = context.dp(16f)
        })
        root.addView(column, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(12f)
        })
    }

    private fun rebuild() {
        renderFn?.invoke()
    }

    /**
     * 宽屏：左边分类目录（画面、连接方式、启动、声音、方向盘按键、诊断），右边只显示选中的那一类。
     * 目录单独滚动，内容单独滚动（各自一个 ScrollView），车机屏幕矮时也能一屏看到。
     */
    private fun railLayout(
        settings: AppSettings,
        rebuild: () -> Unit,
        compact: Boolean,
    ): View {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val nav = context.column().apply {
            setPadding(0, 0, context.dp(if (compact) 16f else 24f), 0)
        }
        SettingsCategory.entries.forEach { category ->
            nav.addView(navItem(category, category == selectedCategory, compact), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = context.dp(4f) })
        }
        row.addView(
            ScrollView(context).apply { addView(nav) },
            LinearLayout.LayoutParams(context.dp(if (compact) 180f else 220f), ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        val content = context.column()
        content.addView(categoryContent(selectedCategory, settings, rebuild, compact))
        content.addView(footer(compact), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(20f)
            bottomMargin = context.dp(16f)
        })
        row.addView(
            ScrollView(context).apply { addView(content) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        return row
    }

    /** 目录里的一项：图标和名称，选中的那项底色高亮。 */
    private fun navItem(category: SettingsCategory, selected: Boolean, compact: Boolean): LinearLayout {
        val item = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = context.roundedBackground(if (selected) Palette.NavSelected else 0x00000000, 14f)
            val v = context.dp(if (compact) 12f else 15f)
            setPadding(context.dp(16f), v, context.dp(16f), v)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                selectedCategory = category
                rebuild()
            }
        }
        item.addView(
            IconView(context, category.glyph, if (selected) Palette.Accent else Palette.Muted, context.dp(22f)),
            LinearLayout.LayoutParams(context.dp(22f), context.dp(22f)).apply { rightMargin = context.dp(12f) },
        )
        item.addView(
            context.textView(
                context.getString(category.label),
                sizeSp = UiType.nav(compact),
                color = if (selected) Palette.NavSelectedText else Palette.Text2,
                bold = selected,
            ).apply { maxLines = 1 },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        return item
    }

    /** 一类设置的内容（和 main 的 CategoryContent 一一对应）。 */
    private fun categoryContent(
        category: SettingsCategory,
        settings: AppSettings,
        rebuild: () -> Unit,
        compact: Boolean,
    ): View = when (category) {
        SettingsCategory.PICTURE -> pictureGroup(settings, rebuild, compact)
        SettingsCategory.CONNECTION -> connectionGroup(rebuild)
        SettingsCategory.STARTUP -> bootGroup(settings, rebuild, compact)
        SettingsCategory.AUDIO -> audioGroup(rebuild, compact)
        SettingsCategory.KEYS -> mediaKeyGroup(rebuild)
        SettingsCategory.DIAGNOSTICS -> diagnosticGroup()
    }

    /**
     * 顶栏：左边「返回」和「设置」，正中深浅色切换，右边一句生效说明（窄屏放到顶栏下面）。
     */
    private fun topBar(showHint: Boolean, onToggleTheme: (Boolean) -> Unit): View {
        val back = topBarButton(context, context.getString(R.string.action_back), glyph = Glyphs.Back, onClick = { onBackAction() })
        val title = pageTitle(context, context.getString(R.string.settings_title))
        val hint = context.textView(context.getString(R.string.settings_apply_hint), sizeSp = UiType.footer(compactPage), color = Palette.Muted).apply {
            gravity = Gravity.RIGHT
            maxLines = 2
        }
        return topBar(
            context,
            start = listOf(back, title),
            end = if (showHint) listOf(hint) else emptyList(),
            onToggleTheme = onToggleTheme,
        ).apply {
            // 左边「返回」和标题之间留 16dp。
            ((getChildAt(0) as? LinearLayout)?.getChildAt(1))?.let { t ->
                (t.layoutParams as? LinearLayout.LayoutParams)?.leftMargin = context.dp(16f)
            }
        }
    }

    private fun spacer(heightDp: Int, horizontal: Boolean = false): View = View(context).apply {
        layoutParams = if (horizontal) {
            LinearLayout.LayoutParams(context.dp(heightDp.toFloat()), 1)
        } else {
            LinearLayout.LayoutParams(1, context.dp(heightDp.toFloat()))
        }
    }

    private fun footer(compact: Boolean): View =
        context.textView(
            context.getString(R.string.home_version, BuildConfig.VERSION_NAME) + "\n" + context.getString(R.string.home_tagline),
            sizeSp = if (compact) 11f else 12f,
            color = Palette.Muted,
        ).apply { gravity = Gravity.CENTER_HORIZONTAL }

    // ---------- 画面 ----------

    private fun pictureGroup(settings: AppSettings, rebuild: () -> Unit, compact: Boolean): View {
        val rows = mutableListOf<View>()

        // 帧率：自动 + 固定几档。
        val fpsValues = listOf(0) + DisplayPlan.FPS_CHOICES
        val fpsLabels = fpsValues.map {
            if (it == 0) context.getString(R.string.settings_choice_auto) else context.getString(R.string.settings_fps_fixed, it)
        }
        rows += choiceRow(
            title = context.getString(R.string.settings_fps),
            options = fpsLabels,
            selected = fpsValues.indexOf(settings.fps).coerceAtLeast(0),
            description = null,
        ) { index ->
            settings.fps = fpsValues[index]
            rebuild()
        }

        // 清晰度。
        val clarityPrefs = ClarityPreferences(context)
        val clarities = VideoClarity.entries
        rows += choiceRow(
            title = context.getString(R.string.settings_clarity),
            options = clarities.map { context.getString(clarityShort(it)) },
            selected = clarities.indexOf(clarityPrefs.clarity).coerceAtLeast(0),
            description = clarityLabel(clarityPrefs.clarity),
        ) { index ->
            clarityPrefs.clarity = clarities[index]
            rebuild()
        }

        // 界面大小：只缩小（100 / 85 / 75 / 65%）。
        val scaleValues = DisplayPlan.UI_SCALE_CHOICES
        rows += choiceRow(
            title = context.getString(R.string.settings_ui_scale),
            options = scaleValues.map { context.getString(R.string.settings_ui_scale_value, it) },
            selected = scaleValues.indexOf(settings.uiScalePercent).coerceAtLeast(0),
            description = context.getString(R.string.settings_ui_scale_hint),
        ) { index ->
            settings.uiScalePercent = scaleValues[index]
            rebuild()
        }

        // 全屏显示。
        rows += switchRow(
            context = context,
            title = context.getString(R.string.settings_full_screen),
            description = context.getString(R.string.settings_full_screen_hint),
            checked = settings.fullScreen,
        ) {
            settings.fullScreen = it
            rebuild()
        }

        return settingsGroup(context, context.getString(R.string.settings_group_picture), showTitle = !railMode, rows = rows)
    }

    private fun clarityShort(clarity: VideoClarity): Int = when (clarity) {
        VideoClarity.STANDARD -> R.string.settings_clarity_standard_short
        VideoClarity.HIGH -> R.string.settings_clarity_high_short
        VideoClarity.HIGHEST -> R.string.settings_clarity_highest_short
    }

    private fun clarityLabel(clarity: VideoClarity): String {
        val mbps = (clarity.bitrate ?: 0) / 1_000_000
        return when (clarity) {
            VideoClarity.STANDARD -> context.getString(R.string.settings_clarity_standard)
            VideoClarity.HIGH -> context.getString(R.string.settings_clarity_high, mbps)
            VideoClarity.HIGHEST -> context.getString(R.string.settings_clarity_highest, mbps)
        }
    }

    /** 一行标题 + 说明 + 一排分段选项。 */
    private fun choiceRow(
        title: String,
        options: List<String>,
        selected: Int,
        description: String?,
        onSelect: (Int) -> Unit,
    ): View {
        val inner = context.column()
        inner.addView(context.textView(title, sizeSp = 15f))
        if (description != null) {
            inner.addView(context.textView(description, sizeSp = 13f, color = Palette.Muted).apply {
                setPadding(0, context.dp(3f), 0, 0)
            })
        }
        inner.addView(segmented(context, options, selected, onSelect), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = context.dp(8f) })
        // 行内边距和 settingsRow 一致：自绘的行（分段选择、地址、声道等）文字左边界才对得上。
        return inner.apply { rowPadding(context) }
    }

    // ---------- 方向盘按键 ----------

    private fun mediaKeyGroup(rebuild: () -> Unit): View {
        val prefs = MediaKeyPreferences(context)
        val row = switchRow(
            context = context,
            title = context.getString(R.string.settings_media_keys_enabled),
            description = context.getString(R.string.settings_media_keys_hint),
            checked = prefs.enabled,
        ) {
            prefs.enabled = it
            rebuild()
        }
        return settingsGroup(context, context.getString(R.string.settings_media_keys), showTitle = !railMode, rows = listOf(row))
    }

    // ---------- 连接方式 ----------

    private fun connectionGroup(rebuild: () -> Unit): View {
        val rows = mutableListOf<View>()
        // 插线时不再弹窗。
        rows += switchRow(
            context = context,
            title = context.getString(R.string.settings_usb_auto),
            description = context.getString(
                if (UsbAutoConnect.isEnabled(context)) R.string.settings_usb_auto_hint_on else R.string.settings_usb_auto_hint_off,
            ),
            checked = UsbAutoConnect.isEnabled(context),
        ) { value ->
            UsbAutoConnect.setEnabled(context, value)
            rebuild()
        }

        return settingsGroup(context, context.getString(R.string.settings_group_connection), showTitle = !railMode, rows = rows)
    }

    // ---------- 启动 ----------

    private fun bootGroup(settings: AppSettings, rebuild: () -> Unit, compact: Boolean): View {
        val rows = mutableListOf<View>()

        val enabled = BootStart.isEnabled(context)
        val silent = BootStart.isSilent(context)

        rows += switchRow(
            context = context,
            title = context.getString(R.string.settings_boot),
            description = context.getString(R.string.settings_boot_hint),
            checked = enabled,
        ) { value ->
            BootStart.setEnabled(context, value)
            rebuild()
        }

        // 开机静默连接。
        rows += switchRow(
            context = context,
            title = context.getString(R.string.settings_boot_silent),
            description = context.getString(R.string.settings_boot_silent_hint),
            checked = silent,
        ) { value ->
            BootStart.setSilent(context, value)
            rebuild()
        }

        // 悬浮窗权限状态。
        if (BootStartPolicy.overlayRequired(Build.VERSION.SDK_INT)) {
            if (BootStart.canDrawOverlays(context)) {
                rows += rowDescription(context, context.getString(R.string.settings_boot_overlay_granted))
            } else {
                rows += settingsRow(
                    context,
                    context.getString(R.string.settings_boot_overlay_missing),
                    null,
                    actionButton(context, context.getString(R.string.settings_boot_open_app_settings)) {
                        openFirstAvailable(listOf(BootStart.overlaySettingsIntent(context), BootStart.appDetailsIntent(context)))
                    },
                )
            }
        } else {
            rows += rowDescription(context, context.getString(R.string.settings_boot_overlay_not_needed, Build.VERSION.RELEASE))
        }

        // 自启动管理。
        val byd = BootStart.bydAutostartIntent(context)
        if (byd != null) {
            rows += settingsRow(
                context,
                context.getString(R.string.settings_boot_byd_title),
                context.getString(R.string.settings_boot_byd_note),
                actionButton(context, context.getString(R.string.settings_boot_open_byd)) {
                    openFirstAvailable(listOf(byd, BootStart.appDetailsIntent(context)))
                },
            )
        } else {
            rows += settingsRow(
                context,
                context.getString(R.string.settings_boot_autostart_title),
                context.getString(R.string.settings_boot_autostart_note),
                actionButton(context, context.getString(R.string.settings_boot_open_app_settings)) {
                    openFirstAvailable(listOf(BootStart.appDetailsIntent(context)))
                },
            )
        }

        // 上次开机的结果。
        val record = BootStart.lastRecord(context)
        if (enabled && record != null) {
            rows += rowDescription(context, lastBootText(record))
        }

        return settingsGroup(context, context.getString(R.string.settings_boot_title), showTitle = !railMode, rows = rows)
    }

    private fun lastBootText(record: BootRecord): String {
        val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(record.atMillis))
        val kind = if (BootStartPolicy.isFreshBoot(record.sinceBootMillis)) {
            context.getString(R.string.settings_boot_fresh)
        } else {
            context.getString(R.string.settings_boot_resent, record.sinceBootMillis / 60_000)
        }
        val outcome = context.getString(
            when (record.outcome) {
                BootOutcome.PENDING -> R.string.settings_boot_outcome_pending
                BootOutcome.OPENED -> R.string.settings_boot_outcome_opened
                BootOutcome.COVERED -> R.string.settings_boot_outcome_covered
                BootOutcome.BLOCKED_NO_OVERLAY -> R.string.settings_boot_outcome_no_overlay
                BootOutcome.NOT_SHOWN -> R.string.settings_boot_outcome_not_shown
                BootOutcome.FAILED -> R.string.settings_boot_outcome_failed
                BootOutcome.SILENT_WIRED -> R.string.settings_boot_outcome_silent_wired
            },
        )
        return context.getString(R.string.settings_boot_last, time, kind, outcome)
    }

    /** 依次尝试打开几个系统页，都打不开就提示。 */
    private fun openFirstAvailable(intents: List<Intent>) {
        for (intent in intents) {
            try {
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                // 换下一个。
            } catch (e: SecurityException) {
                // 同上。
            }
        }
        Toast.makeText(context, R.string.settings_boot_no_settings_page, Toast.LENGTH_LONG).show()
    }

    // ---------- 声音（实验） ----------

    private fun audioGroup(rebuild: () -> Unit, compact: Boolean): View {
        val prefs = AudioPreferences(context)
        val rows = mutableListOf<View>()

        rows += switchRow(
            context = context,
            title = context.getString(R.string.settings_audio_enabled),
            description = context.getString(R.string.settings_audio_hint),
            checked = prefs.enabled,
        ) { value ->
            prefs.enabled = value
            rebuild()
        }

        // 声音延后。
        val delays = AudioPreferences.DELAY_CHOICES
        rows += choiceRow(
            title = context.getString(R.string.settings_audio_delay),
            options = delays.map {
                if (it == 0) context.getString(R.string.settings_audio_delay_min) else context.getString(R.string.settings_audio_delay_plus, it)
            },
            selected = delays.indexOf(prefs.delayMillis).coerceAtLeast(0),
            description = context.getString(R.string.settings_audio_delay_hint),
        ) { index ->
            prefs.delayMillis = delays[index]
            rebuild()
        }

        // 导航声道、音乐声道（带试听）。
        rows += streamRow(
            title = context.getString(R.string.settings_audio_navigation_stream),
            description = context.getString(R.string.settings_audio_navigation_stream_hint),
            usage = AudioUsage.NAVIGATION,
            selected = prefs.navigationStream,
            lowLatency = prefs.lowLatency,
        ) { prefs.navigationStream = it; rebuild() }

        rows += streamRow(
            title = context.getString(R.string.settings_audio_media_stream),
            description = context.getString(R.string.settings_audio_media_stream_hint),
            usage = AudioUsage.MEDIA,
            selected = prefs.mediaStream,
            lowLatency = prefs.lowLatency,
        ) { prefs.mediaStream = it; rebuild() }

        // 已自动改用 AAC 的手机。
        val fallbacks = prefs.pcmFallbacks().records.filter { it.useAac }
        if (fallbacks.isEmpty()) {
            rows += rowDescription(context, context.getString(R.string.settings_audio_fallback_none))
        } else {
            fallbacks.forEach { record ->
                rows += settingsRow(
                    context,
                    context.getString(R.string.settings_audio_fallback_title),
                    fallbackText(record),
                    actionButton(context, context.getString(R.string.settings_audio_fallback_reset)) {
                        prefs.forgetPcmFallback(record.key)
                        rebuild()
                    },
                )
            }
        }

        return settingsGroup(context, context.getString(R.string.settings_audio), showTitle = !railMode, rows = rows)
    }

    private fun fallbackText(record: PcmPhoneRecord): String {
        val name = record.name ?: context.getString(R.string.settings_audio_fallback_unnamed)
        val date = DateFormat.getDateInstance(DateFormat.SHORT).format(Date(record.updatedAtMillis))
        return context.getString(
            R.string.settings_audio_fallback_item,
            name,
            record.key.take(6),
            record.lastFailure ?: "",
            date,
        )
    }

    /** 一路声音放到哪个声道：标题/说明/「试听」+ 一排能左右滑的声道。 */
    private fun streamRow(
        title: String,
        description: String,
        usage: AudioUsage,
        selected: Int,
        lowLatency: Boolean,
        onSelect: (Int) -> Unit,
    ): View {
        val inner = context.column()
        val head = context.row()
        head.addView(
            context.column().apply {
                addView(context.textView(title, sizeSp = 15f))
                addView(context.textView(description, sizeSp = 12f, color = Palette.Muted).apply {
                    setPadding(0, context.dp(2f), 0, 0)
                })
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val note = context.textView("", sizeSp = 12f, color = Palette.Muted)
        note.visibility = View.GONE
        head.addView(actionButton(context, context.getString(R.string.settings_audio_preview)) {
            AudioPreview.play(usage, selected, lowLatency) { result ->
                Log.i("OpenHC-Audio", "试听${usage.label}：声道 ${AudioStreamChoice.label(result.stream)}")
                Handler(Looper.getMainLooper()).post {
                    note.text = previewText(result)
                    note.visibility = View.VISIBLE
                }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.dp(12f)
        })
        inner.addView(head)
        inner.addView(note)

        // 声道：自动 + 1..20，横向可滑。
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            background = context.roundedBackground(Palette.SegmentBackground, 8f)
        }
        val chips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
        }
        val choices = listOf(AudioStreamChoice.AUTO) + (AudioStreamChoice.MIN..AudioStreamChoice.MAX)
        choices.forEach { value ->
            val on = value == selected
            chips.addView(
                context.textView(
                    if (value == AudioStreamChoice.AUTO) context.getString(R.string.settings_audio_stream_auto) else value.toString(),
                    sizeSp = 13f,
                    color = if (on) Palette.Text else Palette.Muted,
                    bold = on,
                ).apply {
                    gravity = Gravity.CENTER
                    setPadding(context.dp(14f), context.dp(7f), context.dp(14f), context.dp(7f))
                    if (on) background = context.roundedBackground(Palette.On, 6f)
                    isClickable = true
                    setOnClickListener { onSelect(value) }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = context.dp(2f)
                },
            )
        }
        scroll.addView(chips)
        inner.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(8f)
        })
        // 行内边距和 settingsRow 一致：自绘的行（分段选择、地址、声道等）文字左边界才对得上。
        return inner.apply { rowPadding(context) }
    }

    private fun previewText(result: AudioPreview.Result): String = when {
        result.error != null -> context.getString(R.string.settings_audio_preview_failed, result.error)
        result.streamRejected -> context.getString(R.string.settings_audio_preview_rejected, result.stream)
        result.stream == AudioStreamChoice.AUTO -> context.getString(R.string.settings_audio_preview_auto)
        else -> context.getString(R.string.settings_audio_preview_stream, result.stream)
    }

    // ---------- 诊断 ----------

    private fun diagnosticGroup(): View {
        val view = settingsRow(
            context,
            context.getString(R.string.settings_log_open),
            context.getString(R.string.settings_log_summary),
            actionButton(context, context.getString(R.string.settings_log_open)) { openDiagnosticLog() },
        )
        val location = settingsRow(
            context,
            context.getString(R.string.settings_log_location),
            LogExport.preferredPath(context) ?: context.getString(R.string.settings_log_volume_internal),
            actionButton(context, context.getString(R.string.settings_log_pick_location)) { chooseVolume(preferred = true) },
        )
        val export = settingsRow(
            context,
            context.getString(R.string.settings_log_export),
            context.getString(R.string.settings_log_export_summary),
            actionButton(context, context.getString(R.string.settings_log_export)) { exportDiagnosticLog() },
        )
        val saveAs = settingsRow(
            context,
            context.getString(R.string.settings_log_save_as),
            context.getString(R.string.settings_log_save_as_summary),
            actionButton(context, context.getString(R.string.settings_log_save_as)) { saveLogToChosenFolder() },
        )
        val mark = settingsRow(
            context,
            context.getString(R.string.settings_log_mark),
            context.getString(R.string.settings_log_mark_summary),
            actionButton(context, context.getString(R.string.settings_log_mark)) { markDiagnosticEvent() },
        )
        val clear = settingsRow(
            context,
            context.getString(R.string.settings_log_clear),
            context.getString(R.string.settings_log_clear_summary),
            actionButton(context, context.getString(R.string.settings_log_clear)) { clearDiagnosticLog() },
        )
        return settingsGroup(
            context,
            context.getString(R.string.settings_group_diagnostic),
            showTitle = !railMode,
            rows = listOf(mark, view, location, export, saveAs, clear),
        )
    }

    private fun markDiagnosticEvent() {
        val app = context.applicationContext as io.github.gcbond.openhc.OpenHcApp
        val tags = arrayOf("baseline", "phone_camera", "car_camera", "projection_return", "disconnect", "other")
        android.app.AlertDialog.Builder(context)
            .setTitle(R.string.settings_log_mark)
            .setItems(R.array.settings_log_mark_options) { _, index ->
                val state = app.connection.state.value
                DiagnosticLog.log("OpenHC-Marker", "[${state.attempt}] user_marker=${tags[index]} phase=${state.phase}")
                Toast.makeText(context, R.string.settings_log_mark_saved, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun clearDiagnosticLog() {
        val message = when (val result = DiagnosticLog.clear()) {
            is DiagnosticLogStore.ClearResult.Cleared ->
                context.getString(if (result.hadEntries) R.string.log_cleared else R.string.settings_log_clear_empty)
            is DiagnosticLogStore.ClearResult.Failed ->
                context.getString(R.string.settings_log_clear_failed, result.reason)
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    private fun exportDiagnosticLog() {
        val message = LogExport.saveToPreferred(context)
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    private fun saveLogToChosenFolder() = chooseVolume(preferred = false)

    private fun chooseVolume(preferred: Boolean) {
        val volumes = LogExport.writableVolumes(context)
        val activity = context as? Activity
        val canUsePicker = !preferred && activity != null && LogExport.canSaveToChosenFolder(context)
        val labels = volumes.map { it.label + "\n" + it.exportDir.absolutePath }
        val dialog = android.app.AlertDialog.Builder(context)
            .setTitle(if (preferred) R.string.settings_log_location else R.string.settings_log_save_as)
            .setNegativeButton(android.R.string.cancel, null)
        if (volumes.isEmpty()) {
            dialog.setMessage(R.string.settings_log_save_as_unavailable)
        } else {
            dialog.setItems(labels.toTypedArray()) { _, which ->
                val volume = volumes[which]
                if (preferred) {
                    LogExport.setPreferred(context, volume)
                    rebuild()
                } else {
                    Toast.makeText(context, LogExport.saveToVolume(context, volume), Toast.LENGTH_LONG).show()
                }
            }
            if (volumes.all { it.internal }) {
                dialog.setPositiveButton(R.string.settings_log_usb_help) { _, _ ->
                    Toast.makeText(context, R.string.settings_log_volume_missing, Toast.LENGTH_LONG).show()
                }
            }
        }
        if (canUsePicker) {
            dialog.setNeutralButton(R.string.settings_log_system_picker) { _, _ ->
                LogExport.launchSave(requireNotNull(activity))?.let { message ->
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }

    private fun openDiagnosticLog() {
        val snapshot = DiagnosticLog.snapshot()
        val warning = snapshot.problem?.let { context.getString(R.string.log_source_failed, it) }
        val text = buildString {
            if (warning != null) append(warning).append('\n')
            when {
                snapshot.content.isBlank() -> if (warning == null) append(context.getString(R.string.log_export_empty)) else Unit
                snapshot.content.length <= 48_000 -> append(snapshot.content)
                else -> {
                    append(context.getString(R.string.settings_log_recent_only)).append('\n')
                    val start = snapshot.content.indexOf('\n', snapshot.content.length - 48_000)
                    append(snapshot.content, (start + 1).takeIf { it > 0 } ?: (snapshot.content.length - 48_000), snapshot.content.length)
                }
            }
        }
        val scroll = ScrollView(context).apply {
            setPadding(context.dp(12f), context.dp(8f), context.dp(12f), context.dp(8f))
        }
        scroll.addView(
            context.textView(text, sizeSp = 11f, color = Palette.Text).apply {
                typeface = android.graphics.Typeface.MONOSPACE
                setTextIsSelectable(true)
            },
        )
        android.app.AlertDialog.Builder(context)
            .setTitle(R.string.settings_log_open)
            .setMessage(context.getString(R.string.settings_log_path, DiagnosticLog.location()
                ?: context.getString(R.string.settings_log_source_unavailable)))
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.log_export) { _, _ -> exportDiagnosticLog() }
            .show()
    }
}
