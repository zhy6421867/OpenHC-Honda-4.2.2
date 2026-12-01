package io.github.gcbond.openhc.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.gcbond.openhc.BuildConfig
import io.github.gcbond.openhc.IdentityLoader
import io.github.gcbond.openhc.R
import io.github.gcbond.openhc.connection.ConnectionUiState
import io.github.gcbond.openhc.connection.Notice
import io.github.gcbond.openhc.connection.Phase
import io.github.gcbond.openhc.connection.Step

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

/** 首页：设置、USB 连接状态与操作。 */
internal class HomeView(context: Context) : ScrollView(context) {

    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    init {
        setBackgroundColor(Palette.Background)
        isFillViewport = true
        addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun render(
        wired: ConnectionUiState,
        identity: IdentityLoader.Result,
        actions: HomeActions,
        onShowProjection: () -> Unit,
        onOpenSettings: () -> Unit,
        onToggleTheme: (Boolean) -> Unit = {},
    ) {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val heightDp = resources.displayMetrics.heightPixels / resources.displayMetrics.density
        compactPage = heightDp < Dimens.CompactHeight
        val compact = compactPage
        val sideDp = if (widthDp >= Dimens.WIDE_PAGE_MIN) Dimens.PageSide else Dimens.PageSideNarrow
        val side = context.dp(sideDp)
        // 和 main 一样：内容够宽、或者竖屏够高时，连接卡片撑满剩下的高度（内容在卡片里上下居中）；
        // 否则（窄横屏）整页滚动。不撑满的话首页下半屏全是空的，看着比 main 局促。
        val fill = widthDp - sideDp * 2 >= 520f || heightDp >= widthDp
        val wiredState = wired.withoutIdentityNotice()

        root.removeAllViews()
        setBackgroundColor(Palette.Background)
        root.setPadding(side, 0, side, 0)
        root.layoutParams = (root.layoutParams as? ViewGroup.LayoutParams)?.apply {
            height = if (fill) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        } ?: ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        root.addView(
            topBar(
                context,
                start = listOf(
                    topBarButton(context, context.getString(R.string.action_settings), glyph = Glyphs.Gear, onClick = onOpenSettings),
                ),
                end = listOf(
                    appMark(context),
                    pageTitle(context, context.getString(R.string.app_name)),
                ),
                onToggleTheme = onToggleTheme,
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(if (compact) 10f else 18f)
            },
        )
        identityNotice(identity)?.let { root.addView(it) }
        homeBanner(wiredState)?.let {
            root.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(if (compact) 12f else 20f)
            })
        }
        root.addView(
            connectCard(wiredState, identity is IdentityLoader.Result.Loaded, actions, onShowProjection, fill),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (fill) 0 else ViewGroup.LayoutParams.WRAP_CONTENT,
                if (fill) 1f else 0f,
            ).apply {
                topMargin = context.dp(if (compact) 12f else 20f)
                bottomMargin = context.dp(if (compact) 8f else 12f)
            },
        )
        root.addView(
            footer(),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(if (compact) 8f else 14f)
            },
        )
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
            context.textView(text, sizeSp = UiType.hint, color = Palette.Text).apply {
                setPadding(0, context.dp(4f), 0, 0)
            },
        )
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.roundedBackground(Palette.WarnBackground, 14f, Palette.WarnBorder)
            setPadding(context.dp(16f), context.dp(10f), context.dp(16f), context.dp(10f))
            addView(inner)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(if (compactPage) 12f else 20f)
            }
        }
    }

    private fun homeBanner(wired: ConnectionUiState): View? =
        wired.notice?.takeIf { wired.phase == Phase.IDLE }?.let {
            warnBanner(noticeText(context, it), null, null)
        }

    /** 琥珀色细框的一条：左边提醒图标，右边可以带一个按钮。 */
    private fun warnBanner(text: String, action: String?, onAction: (() -> Unit)?): LinearLayout {
        val row = context.row().apply {
            background = context.roundedBackground(Palette.WarnBackground, 14f, Palette.WarnBorder)
            setPadding(context.dp(16f), context.dp(if (compactPage) 8f else 10f), context.dp(16f), context.dp(if (compactPage) 8f else 10f))
        }
        row.addView(
            IconView(context, Glyphs.Alert, Palette.Warn, context.dp(20f)),
            LinearLayout.LayoutParams(context.dp(20f), context.dp(20f)).apply { rightMargin = context.dp(12f) },
        )
        row.addView(
            context.textView(text, sizeSp = if (compactPage) 14f else 15f, color = Palette.Text),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (action != null && onAction != null) {
            row.addView(
                context.textView(action, sizeSp = UiType.action(compactPage), color = Palette.Warn).apply {
                    gravity = Gravity.CENTER
                    background = context.roundedBackground(0x00000000, 12f, Palette.Warn)
                    setPadding(context.dp(16f), context.dp(9f), context.dp(16f), context.dp(9f))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onAction() }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = context.dp(12f)
                },
            )
        }
        return row
    }

    private fun connectCard(
        wired: ConnectionUiState,
        identityLoaded: Boolean,
        actions: HomeActions,
        onShowProjection: () -> Unit,
        fill: Boolean,
    ): View {
        val inner = context.column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        val gap = if (compactPage) 14f else 24f
        if (wired.phase == Phase.IDLE) {
            inner.addView(statusHead(Glyphs.Plug, context.getString(R.string.home_usb_title), Palette.Text))
            inner.addView(spacerV(gap))
            centered { inner.addView(bodyText(context.getString(R.string.home_usb_hint), Palette.Text2)) }
            if (identityLoaded) {
                inner.addView(spacerV(gap))
                inner.addView(buttonRow(idleButtons(wired, actions)))
            }
        } else {
            val warning = wired.phase == Phase.USB_DEBUGGING_ON || wired.phase == Phase.REPLUG_REQUIRED ||
                wired.step == Step.PHONE_SWITCH_SLOW
            inner.addView(statusHead(Glyphs.Plug, phaseTitle(context, wired.phase), if (warning) Palette.Warn else Palette.Text))
            inner.addView(spacerV(gap))
            wiredBody(inner, wired, warning)
            inner.addView(spacerV(gap))
            inner.addView(buttonRow(wiredButtons(wired, actions, onShowProjection)))
        }
        return cardBox(context, inner, centerVertically = fill)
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

    private fun wiredBody(inner: LinearLayout, state: ConnectionUiState, warning: Boolean) {
        inner.addView(bodyText(phaseHint(context, state), if (warning) Palette.Warn else Palette.Text2))
        val pin = state.pinCode
        if (state.phase == Phase.PAIRING && pin != null) {
            val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density - 64f
            val (box, gap) = QrPinLayout.pinRow(
                widthDp,
                pin.length,
                if (compactPage) QrPinLayout.PIN_BOX_COMPACT else QrPinLayout.PIN_BOX,
            )
            if (box > 0f) {
                inner.addView(pinBoxes(context, pin, box, gap), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(14f) })
            }
        }
        state.notice?.let { inner.addView(line(noticeText(context, it), Palette.Warn)) }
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

    private fun idleButtons(wired: ConnectionUiState, actions: HomeActions): List<View> {
        val label: Int
        val action: () -> Unit
        when {
            wired.notice == Notice.VpnConsentRequired -> {
                label = R.string.action_grant_vpn
                action = actions.onGrantVpn
            }
            wired.notice is Notice.TrustStoreCorrupt -> {
                label = R.string.action_reset_trust
                action = actions.onResetTrustStore
            }
            else -> {
                label = if (actions.phonePlugged()) R.string.action_connect_plugged else R.string.home_usb_start
                action = actions.onStart
            }
        }
        return listOf(pillButton(context, context.getString(label), wide = true, onClick = action))
    }

    private fun footer(): View {
        val row = context.row().apply {
            gravity = Gravity.BOTTOM
        }
        row.addView(
            context.textView(
                context.getString(R.string.home_mode, context.getString(R.string.home_mode_wired_only)),
                sizeSp = UiType.footer(compactPage),
                color = Palette.Muted,
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        row.addView(
            context.textView(
                context.getString(R.string.home_version, BuildConfig.VERSION_NAME),
                sizeSp = UiType.footer(compactPage),
                color = Palette.Muted,
            ),
        )
        return row
    }

    // ---------- 小工具 ----------

    private fun spacerV(heightDp: Float): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, context.dp(heightDp))
    }

    private fun spacerH(widthDp: Float): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(context.dp(widthDp), 1)
    }

    /** 一排按钮，居中，按钮之间 12dp。按钮自己要满宽时（窄屏上竖着排的两个按钮）尊重它自己的宽度。 */
    private fun buttonRow(buttons: List<View>): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            buttons.forEachIndexed { index, view ->
                val wantFill = (view.layoutParams as? LinearLayout.LayoutParams)?.width == ViewGroup.LayoutParams.MATCH_PARENT
                addView(
                    view,
                    LinearLayout.LayoutParams(
                        if (wantFill) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { if (index > 0) leftMargin = context.dp(12f) },
                )
            }
        }

    /** 卡片里的一两句正文。 */
    private fun bodyText(text: String, color: Int): View =
        context.textView(text, sizeSp = UiType.cardText(compactPage), color = color).apply {
            gravity = if (centeredText) Gravity.CENTER else Gravity.START
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    /** 卡片里的一行小字（说明、提醒）。 */
    private fun line(text: String, color: Int): View =
        context.textView(text, sizeSp = UiType.hint, color = color).apply {
            gravity = if (centeredText) Gravity.CENTER else Gravity.START
            setPadding(0, context.dp(8f), 0, 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

}
