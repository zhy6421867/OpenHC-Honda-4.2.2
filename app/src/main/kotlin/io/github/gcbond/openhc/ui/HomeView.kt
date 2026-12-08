package io.github.gcbond.openhc.ui

import android.app.AlertDialog
import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.gcbond.openhc.BuildConfig
import io.github.gcbond.openhc.IdentityLoader
import io.github.gcbond.openhc.R
import io.github.gcbond.openhc.connection.ConnectionUiState
import io.github.gcbond.openhc.connection.Notice
import io.github.gcbond.openhc.connection.Phase
import io.github.gcbond.openhc.connection.Step
import io.github.gcbond.openhc.settings.AutoConnectMode
import io.github.gcbond.openhc.settings.WiredNetworkMode
import io.github.gcbond.openhc.settings.WiredNetworkPreferences
import io.github.gcbond.openhc.settings.WirelessPreferences
import io.github.gcbond.openhc.wireless.AutoHold
import io.github.gcbond.openhc.wireless.PhoneLabel
import io.github.gcbond.openhc.wireless.WirelessNotice
import io.github.gcbond.openhc.wireless.WirelessPhase
import io.github.gcbond.openhc.wireless.WirelessUiState

/** 首页上和有线连接有关的操作。 */
internal class HomeActions(
    val onStart: () -> Unit,
    val onStop: () -> Unit,
    val onRetryNow: () -> Unit,
    val onGrantVpn: () -> Unit,
    val onResetTrustStore: () -> Unit,
    /** 车机上插着手机没在连（点过停止、还没同意 VPN 授权）：给出「连接插着的手机」。 */
    val phonePlugged: () -> Boolean = { false },
)

/** 首页「连接手机」卡片上的无线操作。 */
internal class WirelessActions(
    val onStart: () -> Unit,
    val onStop: () -> Unit,
    val onShowProjection: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenAppSettings: () -> Unit,
    /** 去系统里的「修改系统设置」页（安卓 6～7 用旧接口开热点时）。 */
    val onOpenWriteSettings: () -> Unit = {},
    val onEnableBluetooth: () -> Unit,
    val onResetTrustStore: () -> Unit,
    /** 扫码卡片右上角的快捷切换：在「车机开热点」和「5 GHz 直连」之间换（改设置并重画）。 */
    val onSwitchWirelessMode: (Boolean) -> Unit = {},
    /**
     * 「快速回连」：不弹选手机，直接拨上次连成功的那台（和设置页「让车机连这台手机」同一套动作）。
     * 还没连成功过手机时由调用方提示一句，这里不做判断。
     */
    val onQuickConnect: () -> Unit = {},
)

/**
 * 空闲时将无线和插线操作分开；连接中只显示当前连接。按应用窗口而非整屏大小排版，放不下才滚动。
 */
internal class HomeView(context: Context) : ScrollView(context) {

    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var updateContent: (() -> Unit)? = null
    private var contentDirty = true
    private var lastViewport: HomeViewport? = null
    private lateinit var viewport: HomeViewport
    private var resetScroll = false
    private var lastPhases: Pair<Phase, WirelessPhase>? = null

    init {
        setBackgroundColor(Palette.Background)
        isFillViewport = true
        addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun render(
        wired: ConnectionUiState,
        wireless: WirelessUiState,
        identity: IdentityLoader.Result,
        actions: HomeActions,
        wirelessActions: WirelessActions,
        onShowProjection: () -> Unit,
        onOpenSettings: () -> Unit,
        onToggleTheme: (Boolean) -> Unit = {},
    ) {
        val phases = wired.phase to wireless.phase
        if (phases != lastPhases) resetScroll = true
        lastPhases = phases
        updateContent = {
            buildContent(wired, wireless, identity, actions, wirelessActions, onShowProjection, onOpenSettings, onToggleTheme)
        }
        contentDirty = true
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val pixelsPerDp = resources.displayMetrics.density
        fun available(spec: Int, padding: Int): Float =
            ((MeasureSpec.getSize(spec) - padding).coerceAtLeast(0) / pixelsPerDp)
        val preferred = HomeViewport(
            available(widthMeasureSpec, paddingLeft + paddingRight),
            available(heightMeasureSpec, paddingTop + paddingBottom),
            resources.configuration.fontScale,
        )
        val update = updateContent
        if (update != null && (contentDirty || preferred != lastViewport)) {
            // The child is WRAP_CONTENT: ScrollView measures its natural height before applying fillViewport.
            // Try at most three densities, and leave full content scrollable if even the tight layout is too tall.
            if (preferred != lastViewport) resetScroll = true
            lastViewport = preferred
            contentDirty = false
            viewport = preferred
            val bounded = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED
            val availableHeight = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
            val priorCompact = compactPage
            try {
                while (true) {
                    compactPage = viewport.compact // Used by shared widget factories during this render only.
                    update()
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    if (!bounded || root.measuredHeight <= availableHeight) break
                    viewport = viewport.denser() ?: break
                }
            } finally {
                compactPage = priorCompact
            }
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (resetScroll) {
            resetScroll = false
            scrollTo(0, 0)
        }
    }

    private fun buildContent(
        wired: ConnectionUiState,
        wireless: WirelessUiState,
        identity: IdentityLoader.Result,
        actions: HomeActions,
        wirelessActions: WirelessActions,
        onShowProjection: () -> Unit,
        onOpenSettings: () -> Unit,
        onToggleTheme: (Boolean) -> Unit,
    ) {
        val prefs = WirelessPreferences(context)
        val identityLoaded = identity is IdentityLoader.Result.Loaded
        // 设置是在设置页里改的，回到首页时重新读，拿到的都是新值。
        val wiredOnly = prefs.wiredOnly
        val hotspot = io.github.gcbond.openhc.hotspot.RootHotspotPreferences(context)
        val customHotspot = hotspot.externalEnabled || hotspot.backendEnabled
        val carHotspot = prefs.carHotspot || customHotspot
        val wifiDirect = !customHotspot && prefs.usesWifiDirect
        val side = context.dp(viewport.side)
        val gap = context.dp(viewport.gap)
        val wiredState = wired.withoutIdentityNotice()

        root.removeAllViews()
        setBackgroundColor(Palette.Background)
        root.setPadding(side, gap, side, gap)
        root.addView(homeHeader(onOpenSettings, onToggleTheme), contentParams())
        identityNotice(identity)?.let { root.addView(it) }
        homeBanners(wiredState, wireless, wiredOnly, wirelessActions)?.let {
            root.addView(it, contentParams(viewport.gap))
        }
        val idle = wiredState.phase == Phase.IDLE && wireless.phase == WirelessPhase.IDLE
        val idleDetails = if (idle) idleDetails(wireless, wiredOnly, carHotspot, wifiDirect, prefs.lastPhone, prefs.quickConnect)
            else emptyList()
        root.addView(
            connectCard(
                wiredState, wireless, identityLoaded, wiredOnly, carHotspot, wifiDirect, actions, wirelessActions, onShowProjection,
                prefs.quickConnect, idleDetails,
            ),
            contentParams(viewport.gap),
        )
        root.addView(footer(prefs, idleDetails.takeIf { viewport.compact }.orEmpty()), contentParams(viewport.gap))
    }

    private fun homeHeader(onOpenSettings: () -> Unit, onToggleTheme: (Boolean) -> Unit): View = context.row().apply {
        val settings = context.getString(R.string.action_settings)
        addView(topBarButton(context, settings, glyph = Glyphs.Gear, onClick = onOpenSettings).apply {
            minimumHeight = context.dp(48f)
            contentDescription = settings
            if (viewport.cardWidth < 320f * viewport.fontScale) {
                getChildAt(childCount - 1).visibility = View.GONE
                (getChildAt(0).layoutParams as LinearLayout.LayoutParams).rightMargin = 0
            }
            if (viewport.compact) setPadding(context.dp(12f), 0, context.dp(12f), 0)
        })
        val title = context.row().apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            if (viewport.twoColumns) addView(appMark(context))
            val label = pageTitle(context, context.getString(R.string.app_name)).apply {
                maxLines = 2
                if (viewport.compact) textSize = if (viewport.tight) 15f else 18f
            }
            addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (viewport.twoColumns) leftMargin = context.dp(viewport.gap)
            })
        }
        addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = context.dp(viewport.gap)
            rightMargin = context.dp(viewport.gap)
        })
        addView(themeToggle(context, onToggleTheme))
    }

    /** 缺连接参数时的提示卡片：醒目的提醒色底，正常时不显示。 */
    private fun identityNotice(identity: IdentityLoader.Result): View? {
        val text = when (identity) {
            IdentityLoader.Result.Missing -> context.getString(R.string.home_identity_missing)
            is IdentityLoader.Result.Invalid -> context.getString(R.string.home_identity_invalid, identity.reason)
            is IdentityLoader.Result.Loaded -> return null
        }
        val inner = context.column()
        inner.addView(
            context.textView(context.getString(R.string.home_identity_title), sizeSp = UiType.status, color = Palette.Warn, bold = true),
        )
        inner.addView(
            context.textView(text, sizeSp = noteSize, color = Palette.Text).apply {
                setPadding(0, context.dp(4f), 0, 0)
                if (viewport.compact) {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    isFocusable = true
                    setOnClickListener { showDetails(R.string.home_identity_title, listOf(text)) }
                }
            },
        )
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.roundedBackground(Palette.WarnBackground, 14f, Palette.WarnBorder)
            val pad = context.dp(viewport.cardPad)
            setPadding(pad, pad, pad, pad)
            addView(inner)
            layoutParams = contentParams(viewport.gap)
        }
    }

    /**
     * 空闲时要车主注意的事，放在卡片上方的琥珀色提示条里：上次连接为什么结束、为什么开始不了、自动连接缺什么
     * （缺的能直接去处理时带一个按钮）。连接进行中这些写在卡片里。
     */
    private fun homeBanners(
        wired: ConnectionUiState,
        wireless: WirelessUiState,
        wiredOnly: Boolean,
        actions: WirelessActions,
    ): View? {
        if (wired.phase != Phase.IDLE || wireless.phase != WirelessPhase.IDLE) return null
        val wiredNotice = wired.notice?.let { noticeText(context, it) }
        val wirelessNotice = wireless.notice?.takeUnless { wiredOnly || it == WirelessNotice.WiredOnly }
            ?.let { wirelessNoticeText(context, it) }
        // 缺身份参数由上面的身份提示卡片说，不重复。
        val hold = wireless.autoHold?.takeIf { !wiredOnly && it.needsAction() && it != AutoHold.IDENTITY_MISSING }
        val holdText = hold?.let { wirelessAutoHoldText(context, it) }
        if (wiredNotice == null && wirelessNotice == null && holdText == null) return null
        val messages = listOfNotNull(wiredNotice, wirelessNotice, holdText).distinct()
        var action: Pair<String?, (() -> Unit)?> = null to null
        if (hold != null && holdText != null) {
            action = when (hold) {
                AutoHold.OVERLAY_MISSING, AutoHold.UI_NOT_SHOWN, AutoHold.BLUETOOTH_ADDRESS_MISSING ->
                    context.getString(R.string.home_banner_open_settings) to actions.onOpenSettings
                AutoHold.BLUETOOTH_OFF -> context.getString(R.string.wireless_action_enable_bt) to actions.onEnableBluetooth
                AutoHold.PERMISSIONS_MISSING -> context.getString(R.string.wireless_action_grant) to actions.onStart
                else -> null to null
            }
        }
        return warnBanner(messages, action.first, action.second)
    }

    /** 琥珀色细框的一条：左边提醒图标，右边可以带一个按钮。 */
    private fun warnBanner(messages: List<String>, action: String?, onAction: (() -> Unit)?): LinearLayout {
        val pad = context.dp(viewport.cardPad)
        val container = context.column().apply {
            background = context.roundedBackground(Palette.WarnBackground, 14f, Palette.WarnBorder)
            setPadding(pad, context.dp(viewport.gap), pad, context.dp(viewport.gap))
        }
        val row = context.row()
        container.addView(row, contentParams())
        row.addView(
            IconView(context, Glyphs.Alert, Palette.Warn, context.dp(20f)),
            LinearLayout.LayoutParams(context.dp(20f), context.dp(20f)).apply { rightMargin = context.dp(12f) },
        )
        row.addView(
            context.textView(messages.joinToString("\n"), sizeSp = noteSize, color = Palette.Text).apply {
                if (viewport.compact) {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    minHeight = context.dp(32f)
                    gravity = Gravity.CENTER_VERTICAL
                    isFocusable = true
                    setOnClickListener { showDetails(R.string.home_notice_details, messages) }
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (action != null && onAction != null) {
            val button = context.textView(action, sizeSp = noteSize, color = Palette.Warn).apply {
                    gravity = Gravity.CENTER
                    background = context.roundedBackground(0x00000000, 12f, Palette.Warn)
                    setPadding(context.dp(10f), context.dp(4f), context.dp(10f), context.dp(4f))
                    minHeight = context.dp(48f)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onAction() }
            }
            if (viewport.parallelActions) {
                row.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = context.dp(viewport.gap)
                })
            } else {
                container.addView(button, contentParams(viewport.gap))
            }
        }
        return container
    }

    /**
     * 首页的卡片：有线在进行就显示有线的状态，无线在进行就显示无线的（等扫码时是二维码），都没有就是两种连法和「开始连接」。
     * 除了等扫码，都是居中排：大图标、状态、一两句说明、按钮。
     */
    private fun connectCard(
        wired: ConnectionUiState,
        wireless: WirelessUiState,
        identityLoaded: Boolean,
        wiredOnly: Boolean,
        carHotspot: Boolean,
        wifiDirect: Boolean,
        actions: HomeActions,
        wirelessActions: WirelessActions,
        onShowProjection: () -> Unit,
        quickConnect: Boolean,
        idleDetails: List<Pair<String, Int>>,
    ): View {
        val inner = context.column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        when {
            wired.phase != Phase.IDLE -> {
                // 要用户动手处理的状态（关 USB 调试、拔线重插、手机迟迟不响应）用提醒色。
                val warning = wired.phase == Phase.USB_DEBUGGING_ON || wired.phase == Phase.REPLUG_REQUIRED ||
                    wired.step == Step.PHONE_SWITCH_SLOW
                inner.addView(statusHead(Glyphs.Plug, phaseTitle(context, wired.phase), if (warning) Palette.Warn else Palette.Text))
                inner.addView(spacerV(viewport.gap))
                wiredBody(inner, wired, warning)
                inner.addView(spacerV(viewport.gap))
                inner.addView(buttonRow(wiredButtons(wired, actions, onShowProjection)))
            }
            wireless.phase != WirelessPhase.IDLE -> {
                val qr = wireless.qrCode.takeIf { wireless.phase == WirelessPhase.WAITING_FOR_SCAN }
                if (qr != null) {
                    wirelessScanContent(inner, wireless, qr, wirelessActions)
                } else {
                    inner.addView(statusHead(Glyphs.Wifi, wirelessPhaseTitle(context, wireless), Palette.Text))
                    inner.addView(spacerV(viewport.gap))
                    centered { wirelessStatusBody(inner, wireless) }
                    inner.addView(spacerV(viewport.gap))
                    inner.addView(buttonRow(wirelessActiveButtons(wireless, wirelessActions)))
                }
            }
            else -> {
                val wiredControl = wiredIdleButton(wired, actions)
                val wiredBlocking = wired.notice == Notice.VpnConsentRequired || wired.notice is Notice.TrustStoreCorrupt
                val wirelessControls = if (wiredOnly || wiredBlocking) emptyList()
                    else wirelessIdleButtons(wireless, identityLoaded, wirelessActions, quickConnect)
                inner.addView(ways(wiredOnly, carHotspot, wifiDirect, wirelessActions, wiredControl, wirelessControls))
                if (!viewport.compact) centered {
                    idleDetails.forEach { (text, color) -> inner.addView(line(text, color)) }
                }
            }
        }
        return context.column().apply {
            background = context.roundedBackground(Palette.Card, Dimens.CardRadius, Palette.CardBorder)
            val pad = context.dp(viewport.cardPad)
            setPadding(pad, pad, pad, pad)
            addView(inner, contentParams())
        }
    }

    /** 把后面往卡片里加的内容整体按居中排（状态页居中，宽屏等扫码时右栏靠左）。 */
    private fun centered(block: () -> Unit) {
        centeredText = true
        try {
            block()
        } finally {
            centeredText = false
        }
    }

    /** 状态页的文字是否居中。 */
    private var centeredText = false

    /** 进行中的状态：大图标，下面状态（「等待插线」「正在连接」「投屏中」……）。 */
    private fun statusHead(glyph: String, title: String, titleColor: Int): LinearLayout {
        if (viewport.compact) return context.row().apply {
            gravity = Gravity.CENTER
            addView(IconView(context, glyph, Palette.Accent, context.dp(26f)))
            addView(context.textView(title, sizeSp = if (viewport.tight) 18f else 20f, color = titleColor, bold = true).apply {
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = context.dp(viewport.gap)
            })
        }
        val column = context.column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        column.addView(iconTile(context, glyph, large = true))
        column.addView(
            context.textView(title, sizeSp = UiType.cardTitle(compactPage), color = titleColor, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, context.dp(if (compactPage) 10f else 16f), 0, 0)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        return column
    }

    /** 把动作放在对应的卡片里，避免把无线按钮误认成插线操作。 */
    private fun ways(
        wiredOnly: Boolean,
        carHotspot: Boolean,
        wifiDirect: Boolean,
        actions: WirelessActions,
        wiredControl: View?,
        wirelessControls: List<View>,
    ): View {
        val showSwitch = !wiredOnly && !carHotspot
        fun scanTile(width: Float) = wayTile(
            Glyphs.Wifi,
            context.getString(if (wifiDirect) R.string.home_scan_title_direct else R.string.home_scan_title_hotspot),
            context.getString(R.string.home_scan_text),
            wirelessControls, width,
            switch = if (showSwitch) ({ actions.onSwitchWirelessMode(!wifiDirect) }) else null,
            switchLabel = if (wifiDirect) R.string.home_scan_switch_to_hotspot else R.string.home_scan_switch_to_direct,
        )
        fun cableTile(width: Float) = wayTile(
            Glyphs.Plug,
            context.getString(R.string.home_way_cable_title),
            context.getString(if (wiredOnly) R.string.home_way_cable_text_only else R.string.home_way_cable_text),
            listOfNotNull(wiredControl), width,
        )
        val content = ViewGroup.LayoutParams.WRAP_CONTENT
        val width = context.dp(viewport.rowWidth)
        return when {
            wiredOnly -> minOf(viewport.rowWidth, 480f).let { single ->
                cableTile(single).apply { layoutParams = LinearLayout.LayoutParams(context.dp(single), content) }
            }
            viewport.twoColumns -> context.row().apply {
                gravity = Gravity.TOP
                layoutParams = LinearLayout.LayoutParams(width, content)
                addView(scanTile(viewport.tileWidth), LinearLayout.LayoutParams(0, content, 1f))
                addView(cableTile(viewport.tileWidth), LinearLayout.LayoutParams(0, content, 1f).apply {
                    leftMargin = context.dp(viewport.gap)
                })
            }
            else -> context.column().apply {
                layoutParams = LinearLayout.LayoutParams(width, content)
                addView(scanTile(viewport.rowWidth), contentParams())
                addView(cableTile(viewport.rowWidth), contentParams(viewport.gap))
            }
        }
    }

    private fun wayTile(
        glyph: String,
        title: String,
        text: String,
        controls: List<View>,
        width: Float,
        switch: (() -> Unit)? = null,
        switchLabel: Int = 0,
    ): View = context.column().apply {
        background = context.roundedBackground(Palette.SegmentBackground, 18f)
        val pad = context.dp(viewport.tilePad)
        setPadding(pad, pad, pad, pad)
        val head = context.row().apply {
            minimumHeight = context.dp(48f)
            val icon = if (viewport.compact) 24f else 34f
            addView(IconView(context, glyph, Palette.Accent, context.dp(icon)))
            addView(
                context.textView(title, sizeSp = if (viewport.tight) 15f else UiType.rowTitle(compactPage), bold = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = context.dp(viewport.gap)
                },
            )
            if (switch != null) {
                addView(context.row().apply {
                    gravity = Gravity.CENTER
                    background = context.roundedBackground(Palette.Tint, 24f)
                    contentDescription = context.getString(switchLabel)
                    isFocusable = true
                    setOnClickListener { switch() }
                    addView(IconView(context, Glyphs.Swap, Palette.Accent, context.dp(22f)))
                }, LinearLayout.LayoutParams(context.dp(48f), context.dp(48f)))
            }
        }
        addView(head, contentParams())
        addView(context.textView(text, sizeSp = noteSize, color = Palette.Text2), contentParams(viewport.gap / 2))
        if (controls.isNotEmpty()) addView(buttonRow(controls, width - 2 * viewport.tilePad), contentParams(viewport.gap))
    }

    private fun idleDetails(
        wireless: WirelessUiState,
        wiredOnly: Boolean,
        carHotspot: Boolean,
        wifiDirect: Boolean,
        lastPhone: String?,
        quickConnect: Boolean,
    ): List<Pair<String, Int>> = buildList {
        if (wiredOnly) {
            add(context.getString(R.string.home_connect_wired_only_note) to Palette.Muted)
        } else {
            add((context.getString(R.string.wireless_tagline) + " " + wirelessNetworkText(context, wireless, wifiDirect)) to Palette.Muted)
            if (quickConnect) {
                val note = if (lastPhone != null) {
                    context.getString(R.string.home_quick_connect_note, PhoneLabel.of(context, lastPhone))
                } else {
                    context.getString(R.string.home_quick_connect_none)
                }
                add(note to Palette.Muted)
            }
            if (!carHotspot) {
                val note = context.getString(if (wifiDirect) R.string.home_scan_direct_note else R.string.home_scan_hotspot_note)
                add(note to (if (wifiDirect) Palette.Muted else Palette.Warn))
            }
            wireless.autoHold?.takeUnless { it.needsAction() }?.let { wirelessAutoHoldText(context, it) }
                ?.let { add(it to Palette.Muted) }
        }
    }

    /** 横向空间足够的矮屏：二维码在左，操作和网络状态在右。窄屏则上下排。 */
    private fun wirelessScanContent(inner: LinearLayout, state: WirelessUiState, qr: String, actions: WirelessActions) {
        inner.addView(statusHead(Glyphs.Wifi, wirelessPhaseTitle(context, state), Palette.Text))
        val qrPx = context.dp(viewport.qrSize).coerceAtLeast(1)
        val beside = viewport.qrBesideInstructions
        val infoWidth = if (beside) viewport.rowWidth - viewport.qrColumnWidth - viewport.gap else viewport.rowWidth
        val qrHolder = context.column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(context).apply {
                setImageBitmap(QrCodes.bitmap(qr, qrPx))
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(android.graphics.Color.WHITE)
                contentDescription = context.getString(R.string.home_qr_label)
                (drawable as? android.graphics.drawable.BitmapDrawable)?.paint?.isFilterBitmap = false
            }, LinearLayout.LayoutParams(qrPx, qrPx))
            if (!beside) state.pinCode?.let { addView(pinRow(it, viewport.qrColumnWidth), contentParams(viewport.gap)) }
        }

        val instructions = context.column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            val populate = {
                addView(bodyText(wirelessHint(context, state), Palette.Text2))
                if (beside) state.pinCode?.let { addView(pinRow(it, infoWidth), contentParams(viewport.gap)) }
                if (!viewport.compact) addView(line(context.getString(R.string.home_connect_or_cable), Palette.Muted))
                if (state.addressMismatch) addView(line(context.getString(R.string.wireless_warning_manual_address), Palette.Warn))
                state.notice?.let { addView(line(wirelessNoticeText(context, it), Palette.Warn)) }
                addView(line(wirelessNetworkText(context, state), Palette.Muted))
                state.beacon?.let { wirelessBeaconText(context, it) }?.let { addView(line(it, Palette.Muted)) }
                addView(buttonRow(listOf(stopButton(state, actions)), infoWidth), contentParams(viewport.gap))
            }
            if (beside) populate() else centered(populate)
        }
        val scan = (if (beside) context.row() else context.column()).apply {
            gravity = if (beside) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
            val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
            addView(qrHolder, LinearLayout.LayoutParams(context.dp(viewport.qrColumnWidth), wrap))
            addView(instructions, LinearLayout.LayoutParams(context.dp(infoWidth), wrap).apply {
                if (beside) leftMargin = context.dp(viewport.gap) else topMargin = context.dp(viewport.gap)
            })
        }
        inner.addView(scan, LinearLayout.LayoutParams(context.dp(viewport.rowWidth), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(viewport.gap)
        })
    }

    private fun pinRow(pin: String, width: Float): View {
        val (box, gap) = QrPinLayout.pinRow(width, pin.length, if (viewport.compact) 36f else 56f)
        if (box >= QrPinLayout.MIN_PIN && viewport.fontScale <= 1.15f) return pinBoxes(context, pin, box, gap)
        // Enlarged fonts/narrow screens: keep the full code readable instead of silently dropping it.
        return context.textView(pin, sizeSp = if (viewport.compact) 20f else 24f, bold = true).apply {
            gravity = Gravity.CENTER
        }
    }

    /** 无线连接中（没有二维码时）的正文：现在在做什么，连接码，要注意的事。 */
    private fun wirelessStatusBody(inner: LinearLayout, state: WirelessUiState) {
        inner.addView(bodyText(wirelessHint(context, state), Palette.Text2))
        inner.addView(line(wirelessNetworkText(context, state), Palette.Muted))
        state.pinCode?.let { pin ->
            inner.addView(pinRow(pin, viewport.rowWidth), contentParams(viewport.gap))
        }
        if (state.addressMismatch) inner.addView(line(context.getString(R.string.wireless_warning_manual_address), Palette.Warn))
        state.notice?.let { inner.addView(line(wirelessNoticeText(context, it), Palette.Warn)) }
        state.beacon?.let { wirelessBeaconText(context, it) }?.let { inner.addView(line(it, Palette.Muted)) }
    }

    /** 有线连接中的正文：现在在做什么，配对时一排连接码，要注意的事。 */
    private fun wiredBody(inner: LinearLayout, state: ConnectionUiState, warning: Boolean) {
        inner.addView(bodyText(phaseHint(context, state), if (warning) Palette.Warn else Palette.Text2))
        val pin = state.pinCode
        if (state.phase == Phase.PAIRING && pin != null) {
            inner.addView(pinRow(pin, viewport.rowWidth), contentParams(viewport.gap))
        }
        state.notice?.let { inner.addView(line(noticeText(context, it), Palette.Warn)) }
    }

    private fun stopButton(state: WirelessUiState, actions: WirelessActions): View =
        pillButton(context, context.getString(R.string.action_stop), primary = false, enabled = state.phase != WirelessPhase.STOPPING, onClick = actions.onStop)

    private fun wirelessActiveButtons(state: WirelessUiState, actions: WirelessActions): List<View> {
        val buttons = mutableListOf<View>()
        if (state.phase == WirelessPhase.PROJECTING) {
            buttons += pillButton(context, context.getString(R.string.action_show_projection), onClick = actions.onShowProjection)
        }
        buttons += stopButton(state, actions)
        return buttons
    }

    private fun wiredButtons(state: ConnectionUiState, actions: HomeActions, onShowProjection: () -> Unit): List<View> {
        val buttons = mutableListOf<View>()
        if (state.phase == Phase.PROJECTING) {
            buttons += pillButton(context, context.getString(R.string.action_show_projection), onClick = onShowProjection)
        }
        if (state.phase == Phase.REPLUG_REQUIRED) {
            buttons += pillButton(context, context.getString(R.string.action_retry_now), primary = false, onClick = actions.onRetryNow)
        }
        buttons += pillButton(
            context,
            context.getString(R.string.action_stop),
            primary = false,
            enabled = state.phase != Phase.STOPPING,
            onClick = actions.onStop,
        )
        return buttons
    }

    /** 插线操作和有线权限/配对修复只出现在有线卡片里。 */
    private fun wiredIdleButton(wired: ConnectionUiState, actions: HomeActions): View? = when {
        wired.notice == Notice.VpnConsentRequired -> {
            val tunOnly = WiredNetworkPreferences(context).mode == WiredNetworkMode.TUN
            val label = context.getString(if (tunOnly) R.string.action_grant_vpn_required else R.string.action_grant_vpn)
            pillButton(context, label, onClick = actions.onGrantVpn)
        }
        wired.notice is Notice.TrustStoreCorrupt ->
            pillButton(context, context.getString(R.string.action_reset_trust), onClick = actions.onResetTrustStore)
        actions.phonePlugged() ->
            pillButton(context, context.getString(R.string.action_connect_plugged), onClick = actions.onStart)
        else -> null
    }

    private fun wirelessIdleButtons(
        state: WirelessUiState,
        identityLoaded: Boolean,
        actions: WirelessActions,
        quickConnect: Boolean,
    ): List<View> {
        val start = context.getString(R.string.home_connect_start)
        // 「快速回连」：直接拨上次连成功的那台，不弹选手机。还没有连成功过的手机时按钮也在，点了一行提示怎么先连一次。
        val quick = pillButton(
            context,
            context.getString(R.string.home_quick_connect),
            primary = false,
            onClick = actions.onQuickConnect,
        )
        return when (val notice = state.notice) {
            is WirelessNotice.PermissionsDenied -> if (notice.permanently) {
                listOf(
                    pillButton(context, context.getString(R.string.wireless_action_app_settings), onClick = actions.onOpenAppSettings),
                    pillButton(context, start, primary = false, onClick = actions.onStart),
                )
            } else {
                listOf(pillButton(context, context.getString(R.string.wireless_action_grant), onClick = actions.onStart))
            }
            // 「修改系统设置」只能去系统设置页打开：给它自己的按钮，别让车主以为只能干看着。
            WirelessNotice.WriteSettingsRequired -> listOf(
                pillButton(context, context.getString(R.string.wireless_action_app_settings), onClick = actions.onOpenWriteSettings),
                pillButton(context, start, primary = false, onClick = actions.onStart),
            )
            WirelessNotice.BluetoothOff -> listOf(
                pillButton(context, context.getString(R.string.wireless_action_enable_bt), onClick = actions.onEnableBluetooth),
                pillButton(context, start, primary = false, onClick = actions.onStart),
            )
            WirelessNotice.BluetoothAddressMissing ->
                listOf(pillButton(context, context.getString(R.string.wireless_action_fill_bt), onClick = actions.onOpenSettings))
            is WirelessNotice.TrustStoreCorrupt ->
                listOf(pillButton(context, context.getString(R.string.action_reset_trust), onClick = actions.onResetTrustStore))
            else -> buildList {
                add(pillButton(context, start, enabled = identityLoaded, onClick = actions.onStart))
                if (quickConnect) add(quick)
            }
        }
    }

    private fun footer(prefs: WirelessPreferences, details: List<Pair<String, Int>>): View = context.column().apply {
        val size = if (viewport.tight) 11f else UiType.footer(compactPage)
        val mode = context.textView(context.getString(R.string.home_mode, modeSummary(context, prefs)), sizeSp = size, color = Palette.Muted)
        val version = context.textView(context.getString(R.string.home_version, BuildConfig.VERSION_NAME), sizeSp = size, color = Palette.Muted)
        val help = if (details.isEmpty()) null else
            context.textView(context.getString(R.string.home_connection_help), sizeSp = noteSize, color = Palette.Accent, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                minHeight = context.dp(48f)
                isFocusable = true
                setOnClickListener { showDetails(R.string.home_connection_help, details.map { it.first }) }
            }
        val gap = context.dp(viewport.gap)
        val row = context.row()
        val items = listOfNotNull(mode, help, version)
        val textWidth = items.sumOf { kotlin.math.ceil(it.paint.measureText(it.text.toString()).toDouble()).toInt() }
        val available = context.dp(viewport.width) - 2 * context.dp(viewport.side)
        if (textWidth + gap * 2 * (items.size - 1) <= available) {
            row.addView(mode, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            help?.let { row.addView(it, footerParams(gap)) }
            row.addView(version, footerParams(gap))
            addView(row, contentParams())
        } else {
            // Wrap the mode/long version rather than squeezing any label into a few pixels.
            addView(mode, contentParams())
            addView(version, contentParams(viewport.gap / 2))
            help?.let { addView(it, contentParams()) }
        }
    }

    private fun footerParams(gap: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { leftMargin = gap * 2 }

    private fun showDetails(title: Int, messages: List<String>) {
        AlertDialog.Builder(context).setTitle(title).setMessage(messages.joinToString("\n\n"))
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private val noteSize get() = if (viewport.tight) 12f else if (viewport.compact) 13f else UiType.hint

    private fun contentParams(topDp: Float = 0f) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(topDp)
        }

    private fun spacerV(heightDp: Float): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, context.dp(heightDp))
    }

    /** Measure button labels before choosing equal-width columns. If needed, stack the whole group. */
    private fun buttonRow(buttons: List<View>, widthDp: Float = viewport.rowWidth): LinearLayout = context.column().apply {
        val gap = context.dp(viewport.gap)
        val width = context.dp(widthDp.coerceAtLeast(0f))
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        buttons.forEach { button ->
            button.minimumWidth = 0
            button.minimumHeight = context.dp(48f)
            if (button is TextView) {
                button.textSize = if (viewport.tight) 14f else if (viewport.compact) 16f else 18f
                button.setPadding(context.dp(10f), context.dp(5f), context.dp(10f), context.dp(5f))
            }
        }
        val across = buttons.size > 1 && buttons.all { button ->
            button is TextView && button.paint.measureText(button.text.toString()) + button.paddingLeft + button.paddingRight <=
                (width - gap * (buttons.size - 1)) / buttons.size
        }
        orientation = if (across) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        buttons.forEachIndexed { index, button ->
            val params = if (across) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { if (index > 0) leftMargin = gap }
            else contentParams(if (index > 0) viewport.gap else 0f)
            addView(button, params)
        }
    }

    private fun bodyText(text: String, color: Int): View =
        context.textView(text, sizeSp = if (viewport.tight) 14f else UiType.cardText(compactPage), color = color).apply {
            gravity = if (centeredText) Gravity.CENTER else Gravity.START
            layoutParams = contentParams()
        }

    private fun line(text: String, color: Int): View =
        context.textView(text, sizeSp = noteSize, color = color).apply {
            gravity = if (centeredText) Gravity.CENTER else Gravity.START
            layoutParams = contentParams(viewport.gap / 2)
        }
}

/** 当前模式一句话：「无线 + 有线」或「只用数据线」，后面接自动连接手机的模式。首页页脚和设置页底部共用。 */
internal fun modeSummary(context: Context, prefs: WirelessPreferences): String {
    if (prefs.wiredOnly) return context.getString(R.string.home_mode_wired_only)
    val parts = mutableListOf(context.getString(R.string.home_mode_both))
    when (prefs.autoConnectMode) {
        AutoConnectMode.CLIENT -> parts += context.getString(R.string.home_mode_auto_client)
        AutoConnectMode.BEACON -> parts += context.getString(R.string.home_mode_auto_beacon)
        AutoConnectMode.AUTO -> parts += context.getString(R.string.home_mode_auto_auto)
        AutoConnectMode.OFF -> Unit
    }
    return parts.joinToString(" · ")
}
