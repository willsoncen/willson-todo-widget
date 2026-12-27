package cn.cen.willsontodo

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 系统设置页：收纳全部系统能力（登录状态、设备登记与浏览器批准、小组件引导、外观主题、版本与自更新），
 * 保持首页只剩待办。
 */
class SettingsPageView(
    private val context: Context,
    private val callbacks: Callbacks
) : ScrollView(context) {

    interface Callbacks {
        fun onStartLogin()
        fun onStartDeviceLogin()
        fun onLogout()
        fun onRegisterDevice(name: String)
        fun onApproveBrowser(code: String)
        fun onPinWidget()
        fun onRefreshWidget()
        fun onThemeModeSelected(mode: ThemeMode)
        fun onCheckUpdate()
    }

    data class State(
        val loggedIn: Boolean,
        val loginBusy: Boolean,
        val loginButtonText: String,
        val deviceLoginBusy: Boolean,
        val loginStatusMessage: String?,
        val deviceId: String?,
        val deviceName: String?,
        val fingerprint: String?,
        val registeringDevice: Boolean,
        val approvingBrowser: Boolean,
        val canPinWidget: Boolean,
        val themeMode: ThemeMode,
        val versionName: String,
        val versionCode: Int,
        val updateBusy: Boolean,
        val updateButtonText: String
    )

    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = context.dp(16f)
        setPadding(pad, context.dp(10f), pad, context.dp(40f))
    }

    // 账号卡片控件
    private lateinit var accountCard: LinearLayout
    private lateinit var accountDot: View
    private lateinit var accountTitle: TextView
    private lateinit var accountSubtitle: TextView
    private lateinit var loginStatusBanner: TextView
    private lateinit var deviceLoginBtn: TextView
    private lateinit var phoneLoginBtn: TextView
    private lateinit var logoutBtn: TextView

    // 可信设备卡片控件
    private lateinit var deviceCard: LinearLayout
    private lateinit var deviceStatusText: TextView
    private lateinit var registerBlock: LinearLayout
    private lateinit var deviceNameInput: EditText
    private lateinit var registerBtn: TextView
    private lateinit var approveBlock: LinearLayout
    private lateinit var approveCodeInput: EditText
    private lateinit var approveBtn: TextView
    private lateinit var redeemNote: TextView

    // 小组件卡片控件
    private lateinit var widgetCard: LinearLayout
    private lateinit var widgetHint: TextView
    private lateinit var pinWidgetBtn: TextView
    private lateinit var refreshWidgetBtn: TextView

    // 外观卡片控件
    private lateinit var themeCard: LinearLayout
    private lateinit var themeRow: LinearLayout

    // 版本与更新卡片控件
    private lateinit var updateCard: LinearLayout
    private lateinit var versionTitle: TextView
    private lateinit var versionSub: TextView
    private lateinit var checkUpdateBtn: TextView

    private val sectionHeaders = mutableListOf<TextView>()
    private var currentPalette: TodoPalette = TodoTheme.palette(context)
    private var lastStyledDark: Boolean? = null
    private var lastRenderedThemeMode: ThemeMode? = null

    init {
        isVerticalScrollBarEnabled = false
        addView(content, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        buildLayout()
    }

    private fun buildLayout() {
        // 1. 账号与登录
        addSectionHeader("账号与登录")
        accountCard = makeCard().apply {
            val statusRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            accountDot = View(context)
            statusRow.addView(accountDot, LinearLayout.LayoutParams(context.dp(9f), context.dp(9f)).apply {
                marginEnd = context.dp(9f)
            })
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            accountTitle = TextView(context).apply {
                textSize = 15.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            accountSubtitle = TextView(context).apply {
                textSize = 13f
                setPadding(0, context.dp(2f), 0, 0)
            }
            col.addView(accountTitle)
            col.addView(accountSubtitle)
            statusRow.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(statusRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            loginStatusBanner = TextView(context).apply {
                textSize = 13.5f
                setLineSpacing(context.dpF(3f), 1f)
                setPadding(context.dp(12f), context.dp(10f), context.dp(12f), context.dp(10f))
                visibility = View.GONE
            }
            addView(loginStatusBanner, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(10f)
            })

            deviceLoginBtn = makeActionButton("设备签名登录").apply {
                setOnClickListener { callbacks.onStartDeviceLogin() }
            }
            addView(deviceLoginBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(12f)
            })

            phoneLoginBtn = makeActionButton("手机确认登录").apply {
                setOnClickListener { callbacks.onStartLogin() }
            }
            addView(phoneLoginBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(8f)
            })

            logoutBtn = makeActionButton("退出登录").apply {
                setOnClickListener { callbacks.onLogout() }
            }
            addView(logoutBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(12f)
            })
        }
        content.addView(accountCard, cardLp())

        // 2. 可信设备与浏览器认证
        addSectionHeader("可信设备与浏览器认证")
        deviceCard = makeCard().apply {
            deviceStatusText = TextView(context).apply {
                textSize = 13.5f
                setLineSpacing(context.dpF(2f), 1f)
            }
            addView(deviceStatusText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            registerBlock = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            deviceNameInput = EditText(context).apply {
                hint = "设备名称"
                setText(DeviceKey.deviceName(context) ?: Build.MODEL)
                textSize = 14.5f
                inputType = InputType.TYPE_CLASS_TEXT
                filters = arrayOf(InputFilter.LengthFilter(40))
                setPadding(context.dp(12f), context.dp(10f), context.dp(12f), context.dp(10f))
                isSingleLine = true
            }
            registerBlock.addView(deviceNameInput, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(8f)
            })
            registerBtn = makeCompactButton("登记本机").apply {
                setOnClickListener {
                    callbacks.onRegisterDevice(deviceNameInput.text.toString().trim())
                }
            }
            registerBlock.addView(registerBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(registerBlock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(12f)
            })

            approveBlock = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            approveCodeInput = EditText(context).apply {
                hint = "浏览器 6 位确认码"
                textSize = 14.5f
                inputType = InputType.TYPE_CLASS_NUMBER
                filters = arrayOf(InputFilter.LengthFilter(6))
                setPadding(context.dp(12f), context.dp(10f), context.dp(12f), context.dp(10f))
                isSingleLine = true
            }
            approveBlock.addView(approveCodeInput, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(8f)
            })
            approveBtn = makeCompactButton("签名批准").apply {
                setOnClickListener {
                    callbacks.onApproveBrowser(approveCodeInput.text.toString().trim())
                }
            }
            approveBlock.addView(approveBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(approveBlock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(10f)
            })

            redeemNote = TextView(context).apply {
                text = "已登记设备支持从浏览器一键唤起生物识别认证（willsontodo://auth/redeem）。"
                textSize = 12f
                setLineSpacing(context.dpF(2f), 1f)
            }
            addView(redeemNote, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(10f)
            })
        }
        content.addView(deviceCard, cardLp())

        // 3. 桌面小组件
        addSectionHeader("桌面小组件")
        widgetCard = makeCard().apply {
            widgetHint = TextView(context).apply {
                text = "桌面长按 → 小组件 → Willson 待办，即可添加真桌面小组件。勾选和新建待办会自动同步小组件。"
                textSize = 13.5f
                setLineSpacing(context.dpF(3f), 1f)
            }
            addView(widgetHint, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            pinWidgetBtn = makeCompactButton("添加到桌面").apply {
                setOnClickListener { callbacks.onPinWidget() }
            }
            btnRow.addView(pinWidgetBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(8f)
            })
            refreshWidgetBtn = makeCompactButton("立即刷新小组件").apply {
                setOnClickListener { callbacks.onRefreshWidget() }
            }
            btnRow.addView(refreshWidgetBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(btnRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(12f)
            })
        }
        content.addView(widgetCard, cardLp())

        // 4. 外观主题
        addSectionHeader("外观主题")
        themeCard = makeCard().apply {
            themeRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            addView(themeRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        content.addView(themeCard, cardLp())

        // 5. 版本与更新
        addSectionHeader("版本与更新")
        updateCard = makeCard().apply {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            versionTitle = TextView(context).apply {
                text = "Willson 待办"
                textSize = 15.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            versionSub = TextView(context).apply {
                textSize = 13f
                setPadding(0, context.dp(2f), 0, 0)
            }
            infoCol.addView(versionTitle)
            infoCol.addView(versionSub)
            row.addView(infoCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

            checkUpdateBtn = makeCompactButton("检查更新").apply {
                setOnClickListener { callbacks.onCheckUpdate() }
            }
            row.addView(checkUpdateBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        content.addView(updateCard, cardLp())
    }

    fun setDeviceNameText(name: String) {
        if (deviceNameInput.text.toString() != name) {
            deviceNameInput.setText(name)
        }
    }

    fun clearApproveCode() {
        approveCodeInput.text.clear()
    }

    fun render(palette: TodoPalette, state: State) {
        currentPalette = palette
        val paletteChanged = lastStyledDark != palette.isDark
        if (paletteChanged) {
            lastStyledDark = palette.isDark
            setBackgroundColor(palette.bgSubtle)

            for (h in sectionHeaders) {
                h.setTextColor(palette.accent)
            }

            accountCard.background = roundedDrawable(palette.surface, context.dpF(14f), palette.divider, context.dp(0.8f))
            deviceCard.background = roundedDrawable(palette.surface, context.dpF(14f), palette.divider, context.dp(0.8f))
            widgetCard.background = roundedDrawable(palette.surface, context.dpF(14f), palette.divider, context.dp(0.8f))
            themeCard.background = roundedDrawable(palette.surface, context.dpF(14f), palette.divider, context.dp(0.8f))
            updateCard.background = roundedDrawable(palette.surface, context.dpF(14f), palette.divider, context.dp(0.8f))

            styleInput(deviceNameInput, palette)
            styleInput(approveCodeInput, palette)
            redeemNote.setTextColor(palette.textMuted)
            widgetHint.setTextColor(palette.textSecondary)
            versionTitle.setTextColor(palette.textPrimary)
            versionSub.setTextColor(palette.textSecondary)
        }

        // 账号与登录状态
        accountDot.background = roundedDrawable(
            if (state.loggedIn) palette.todayGreen else palette.tomorrowOrange,
            context.dpF(5f)
        )
        accountTitle.setTextColor(palette.textPrimary)
        accountSubtitle.setTextColor(palette.textSecondary)
        if (state.loggedIn) {
            accountTitle.text = "已登录"
            accountSubtitle.text = "与 brain.db 同源同步，会话自动续期"
        } else {
            accountTitle.text = "未登录"
            accountSubtitle.text = if (state.deviceId != null) {
                "可使用设备私钥一键重登，或走手机确认登录"
            } else {
                "点击下方按钮，在微信/Telegram 核对确认码批准"
            }
        }

        if (!state.loginStatusMessage.isNullOrBlank()) {
            loginStatusBanner.visibility = View.VISIBLE
            loginStatusBanner.text = state.loginStatusMessage
            loginStatusBanner.setTextColor(palette.textPrimary)
            loginStatusBanner.background = roundedDrawable(palette.accentSoft, context.dpF(10f))
        } else {
            loginStatusBanner.visibility = View.GONE
        }

        // 登录 / 退出按钮
        val showDeviceLogin = !state.loggedIn && state.deviceId != null
        deviceLoginBtn.visibility = if (showDeviceLogin) View.VISIBLE else View.GONE
        deviceLoginBtn.isEnabled = !state.deviceLoginBusy
        deviceLoginBtn.text = when {
            state.deviceLoginBusy -> "设备签名登录中…"
            !state.deviceName.isNullOrBlank() -> "设备签名登录（${state.deviceName}）"
            else -> "设备签名登录"
        }
        stylePrimaryButton(deviceLoginBtn, palette, enabled = !state.deviceLoginBusy)

        phoneLoginBtn.visibility = if (!state.loggedIn) View.VISIBLE else View.GONE
        phoneLoginBtn.isEnabled = !state.loginBusy
        phoneLoginBtn.text = state.loginButtonText
        if (showDeviceLogin) {
            styleSecondaryButton(phoneLoginBtn, palette, enabled = !state.loginBusy)
        } else {
            stylePrimaryButton(phoneLoginBtn, palette, enabled = !state.loginBusy)
        }

        logoutBtn.visibility = if (state.loggedIn) View.VISIBLE else View.GONE
        logoutBtn.setTextColor(palette.danger)
        logoutBtn.background = rippleRoundedDrawable(palette.dangerSoft, palette.ripple, context.dpF(10f))

        // 可信设备卡片
        deviceStatusText.setTextColor(palette.textSecondary)
        val fp = state.fingerprint?.take(8)
        deviceStatusText.text = when {
            state.deviceId != null ->
                "已登记可信设备：${state.deviceName ?: Build.MODEL}" +
                    if (!fp.isNullOrBlank()) " · 指纹 $fp" else ""
            state.loggedIn ->
                "本机尚未登记为可信设备（登记后可私钥签名重登及批准浏览器）"
            else ->
                "登录后可将本机登记为可信设备"
        }

        registerBlock.visibility = if (state.loggedIn) View.VISIBLE else View.GONE
        registerBtn.isEnabled = !state.registeringDevice
        registerBtn.text = if (state.registeringDevice) "登记中…" else "登记本机"
        stylePrimaryButton(registerBtn, palette, enabled = !state.registeringDevice)

        approveBlock.visibility = if (state.deviceId != null) View.VISIBLE else View.GONE
        approveBtn.isEnabled = !state.approvingBrowser
        approveBtn.text = if (state.approvingBrowser) "批准中…" else "签名批准"
        styleSecondaryButton(approveBtn, palette, enabled = !state.approvingBrowser)

        // 小组件卡片
        pinWidgetBtn.visibility = if (state.canPinWidget) View.VISIBLE else View.GONE
        stylePrimaryButton(pinWidgetBtn, palette, enabled = true)
        styleSecondaryButton(refreshWidgetBtn, palette, enabled = true)

        // 外观主题卡片（仅在主题选项或暗黑模式变化时重绘）
        if (paletteChanged || lastRenderedThemeMode != state.themeMode) {
            lastRenderedThemeMode = state.themeMode
            themeRow.removeAllViews()
            ThemeMode.entries.forEachIndexed { idx, mode ->
                val selected = mode == state.themeMode
                val chip = TextView(context).apply {
                    text = mode.label
                    textSize = 13.5f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create(
                        Typeface.DEFAULT,
                        if (selected) Typeface.BOLD else Typeface.NORMAL
                    )
                    setTextColor(if (selected) palette.accent else palette.textSecondary)
                    setPadding(context.dp(8f), context.dp(9f), context.dp(8f), context.dp(9f))
                    val stroke = if (selected) withAlpha(palette.accent, 0.55f) else palette.divider
                    background = rippleRoundedDrawable(
                        if (selected) palette.accentSoft else palette.chipBg,
                        palette.ripple,
                        context.dpF(10f),
                        stroke,
                        context.dp(1f)
                    )
                    setOnClickListener {
                        performTodoHaptic(this, strong = false)
                        callbacks.onThemeModeSelected(mode)
                    }
                }
                themeRow.addView(
                    chip,
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        if (idx < ThemeMode.entries.size - 1) marginEnd = context.dp(8f)
                    }
                )
            }
        }

        // 版本与更新
        versionSub.text = "版本 ${state.versionName} (v${state.versionCode})"
        checkUpdateBtn.isEnabled = !state.updateBusy
        checkUpdateBtn.text = state.updateButtonText
        styleSecondaryButton(checkUpdateBtn, palette, enabled = !state.updateBusy)
    }

    private fun addSectionHeader(title: String) {
        val tv = TextView(context).apply {
            text = title
            textSize = 12.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(context.dp(4f), context.dp(14f), 0, context.dp(6f))
        }
        sectionHeaders.add(tv)
        content.addView(tv, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun makeCard(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = context.dp(16f)
        setPadding(pad, pad, pad, pad)
    }

    private fun cardLp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = context.dp(4f)
        }

    private fun makeActionButton(label: String): TextView = TextView(context).apply {
        text = label
        textSize = 14.5f
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(context.dp(14f), context.dp(11f), context.dp(14f), context.dp(11f))
    }

    private fun makeCompactButton(label: String): TextView = TextView(context).apply {
        text = label
        textSize = 13.5f
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(context.dp(14f), context.dp(10f), context.dp(14f), context.dp(10f))
    }

    private fun stylePrimaryButton(btn: TextView, p: TodoPalette, enabled: Boolean) {
        btn.setTextColor(Color.WHITE)
        btn.background = if (enabled) {
            rippleRoundedDrawable(p.accent, Color.parseColor("#33FFFFFF"), context.dpF(10f))
        } else {
            roundedDrawable(withAlpha(p.accent, 0.45f), context.dpF(10f))
        }
    }

    private fun styleSecondaryButton(btn: TextView, p: TodoPalette, enabled: Boolean) {
        btn.setTextColor(if (enabled) p.textPrimary else p.textMuted)
        btn.background = rippleRoundedDrawable(
            p.chipBg,
            p.ripple,
            context.dpF(10f),
            p.divider,
            context.dp(1f)
        )
    }

    private fun styleInput(input: EditText, p: TodoPalette) {
        input.setTextColor(p.textPrimary)
        input.setHintTextColor(p.textMuted)
        input.background = roundedDrawable(p.chipBg, context.dpF(10f), p.divider, context.dp(1f))
    }
}
