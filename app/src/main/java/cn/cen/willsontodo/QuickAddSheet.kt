package cn.cen.willsontodo

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** v9 提醒时间选择：先选日期再选时间，回调 ISO 本地时间（yyyy-MM-ddTHH:mm）。 */
fun pickRemindDateTime(
    activity: Activity,
    palette: TodoPalette,
    current: String,
    onPicked: (String) -> Unit
) {
    val base = ReminderScheduler.parseRemindAt(current)
        ?: LocalDateTime.of(TodoDates.today(), LocalTime.of(9, 0))
    DatePickerDialog(
        activity,
        palette.dialogThemeRes,
        { _, y, m, d ->
            TimePickerDialog(
                activity,
                palette.dialogThemeRes,
                { _, hh, mm ->
                    val picked = LocalDateTime.of(y, m + 1, d, hh, mm)
                    onPicked(picked.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")))
                },
                base.hour,
                base.minute,
                true
            ).show()
        },
        base.year,
        base.monthValue - 1,
        base.dayOfMonth
    ).show()
}

/** v9 重复规则选择：不重复 / 每天 / 每周 / 每月。 */
fun pickRepeatRule(
    activity: Activity,
    palette: TodoPalette,
    current: String,
    onPicked: (String) -> Unit
) {
    val options = listOf("" to "不重复", "daily" to "每天", "weekly" to "每周", "monthly" to "每月")
    val labels = options.map { (key, label) -> if (key == current) "✓ $label" else label }.toTypedArray()
    AlertDialog.Builder(activity, palette.dialogThemeRes)
        .setTitle("重复")
        .setItems(labels) { _, which -> onPicked(options[which].first) }
        .show()
}

/** 已设提醒时点 chip：改时间 / 清除提醒。 */
fun editOrClearRemind(
    activity: Activity,
    palette: TodoPalette,
    current: String,
    onChanged: (String) -> Unit
) {
    AlertDialog.Builder(activity, palette.dialogThemeRes)
        .setTitle("提醒 · ${ReminderScheduler.formatRemindLabel(current)}")
        .setItems(arrayOf("修改提醒时间", "清除提醒")) { _, which ->
            if (which == 0) pickRemindDateTime(activity, palette, current, onChanged)
            else onChanged("")
        }
        .show()
}

/**
 * Todoist 风格底部速记弹窗：
 * 自动弹起键盘，支持「今天 / 明天 / 选日期」和「生活 · 工作 · 学习」快捷 Chip。
 */
fun showQuickAddSheet(
    activity: Activity,
    palette: TodoPalette,
    defaultDue: String,
    defaultDomain: String,
    onSubmit: (title: String, due: String, domain: String, remindAt: String, repeatRule: String) -> Unit
): Dialog {
    val dialog = Dialog(activity, R.style.Theme_WillsonTodo_BottomSheet)
    val today = TodoDates.today()
    val todayStr = today.toString()
    val tomorrowStr = today.plusDays(1).toString()

    var selectedDue = defaultDue
    var selectedDomain = defaultDomain.ifBlank { "inbox" }
    var selectedRemindAt = ""
    var selectedRepeatRule = ""

    val overlay = FrameLayout(activity).apply {
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { dialog.dismiss() }
    }

    val sheet = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = topRoundedDrawable(palette.surfaceElevated, activity.dpF(20f))
        elevation = activity.dpF(12f)
        setOnClickListener { /* 阻止点击穿透到遮罩层 */ }
    }

    // 顶部拖拽指示条
    val handle = View(activity).apply {
        background = roundedDrawable(withAlpha(palette.textMuted, 0.35f), activity.dpF(2f))
    }
    sheet.addView(
        handle,
        LinearLayout.LayoutParams(activity.dp(36f), activity.dp(4f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = activity.dp(10f)
            bottomMargin = activity.dp(6f)
        }
    )

    // 标题输入框
    val titleInput = EditText(activity).apply {
        hint = "例如：明天给爸妈打电话"
        textSize = 18f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        setTextColor(palette.textPrimary)
        setHintTextColor(palette.textMuted)
        background = null
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_SEND
        maxLines = 4
        setPadding(activity.dp(20f), activity.dp(8f), activity.dp(20f), activity.dp(10f))
    }
    sheet.addView(titleInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

    // 快捷 Chip 行：今天 / 明天 / 选日期 | 生活 / 工作 / 学习
    val chipScroll = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        setPadding(activity.dp(16f), activity.dp(2f), activity.dp(16f), activity.dp(12f))
    }
    val chipRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    chipScroll.addView(chipRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    sheet.addView(chipScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

    // 分隔线
    val divider = View(activity).apply { setBackgroundColor(palette.divider) }
    sheet.addView(divider, LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(1f)))

    // 底栏：目标摘要 + 红色发送按钮
    val footer = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(18f), activity.dp(10f), activity.dp(16f), activity.dp(14f))
    }

    val targetBadge = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val targetIcon = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }
    val targetText = TextView(activity).apply {
        textSize = 13f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(activity.dp(5f), 0, 0, 0)
    }
    val targetDueText = TextView(activity).apply {
        textSize = 12.5f
        setPadding(activity.dp(8f), 0, 0, 0)
    }
    targetBadge.addView(targetIcon, LinearLayout.LayoutParams(activity.dp(15f), activity.dp(15f)))
    targetBadge.addView(targetText, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    targetBadge.addView(targetDueText, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    footer.addView(targetBadge, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

    val sendBtn = FrameLayout(activity).apply {
        val sz = activity.dp(38f)
        minimumWidth = sz
        minimumHeight = sz
        isClickable = true
        isFocusable = true
    }
    val sendIcon = ImageView(activity).apply {
        setImageDrawable(tintedDrawable(activity, R.drawable.ic_send, Color.WHITE))
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }
    sendBtn.addView(
        sendIcon,
        FrameLayout.LayoutParams(activity.dp(20f), activity.dp(20f)).apply {
            gravity = Gravity.CENTER
        }
    )
    footer.addView(sendBtn, LinearLayout.LayoutParams(activity.dp(38f), activity.dp(38f)))
    sheet.addView(footer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

    fun updateSendState() {
        val hasText = titleInput.text.toString().trim().isNotEmpty()
        sendBtn.isEnabled = hasText
        sendBtn.background = if (hasText) {
            rippleRoundedDrawable(palette.accent, Color.parseColor("#33FFFFFF"), activity.dpF(11f))
        } else {
            roundedDrawable(withAlpha(palette.accent, 0.32f), activity.dpF(11f))
        }
    }

    fun buildChip(
        label: String,
        iconRes: Int,
        active: Boolean,
        activeColor: Int,
        activeBg: Int,
        onClick: () -> Unit
    ): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(11f), activity.dp(7f), activity.dp(12f), activity.dp(7f))
            val strokeColor = if (active) withAlpha(activeColor, 0.45f) else palette.divider
            val bgColor = if (active) activeBg else palette.chipBg
            background = rippleRoundedDrawable(bgColor, palette.ripple, activity.dpF(10f), strokeColor, activity.dp(1f))

            val iv = ImageView(activity).apply {
                setImageDrawable(
                    tintedDrawable(activity, iconRes, if (active) activeColor else palette.textSecondary)
                )
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            addView(iv, LinearLayout.LayoutParams(activity.dp(15f), activity.dp(15f)).apply {
                marginEnd = activity.dp(5f)
            })
            val tv = TextView(activity).apply {
                text = label
                textSize = 13f
                typeface = Typeface.create(
                    Typeface.DEFAULT,
                    if (active) Typeface.BOLD else Typeface.NORMAL
                )
                setTextColor(if (active) activeColor else palette.textPrimary)
            }
            addView(tv, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            setOnClickListener {
                performTodoHaptic(this, strong = false)
                onClick()
            }
        }
    }

    fun renderChipsAndFooter() {
        chipRow.removeAllViews()
        val gap = activity.dp(8f)

        val isToday = selectedDue == todayStr
        val isTomorrow = selectedDue == tomorrowStr
        val isCustomDate = selectedDue.isNotEmpty() && !isToday && !isTomorrow

        // 今天
        chipRow.addView(
            buildChip(
                label = "今天",
                iconRes = R.drawable.ic_calendar,
                active = isToday,
                activeColor = palette.todayGreen,
                activeBg = palette.todayGreenSoft
            ) {
                selectedDue = if (isToday) "" else todayStr
                renderChipsAndFooter()
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = gap }
        )

        // 明天
        chipRow.addView(
            buildChip(
                label = "明天",
                iconRes = R.drawable.ic_sun,
                active = isTomorrow,
                activeColor = palette.tomorrowOrange,
                activeBg = palette.tomorrowOrangeSoft
            ) {
                selectedDue = if (isTomorrow) "" else tomorrowStr
                renderChipsAndFooter()
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = gap }
        )

        // 自定义日期
        val customLabel = if (isCustomDate) TodoDates.formatDueChip(selectedDue, today) else "日期"
        chipRow.addView(
            buildChip(
                label = customLabel,
                iconRes = R.drawable.ic_calendar,
                active = isCustomDate,
                activeColor = palette.upcomingPurple,
                activeBg = withAlpha(palette.upcomingPurple, 0.14f)
            ) {
                if (isCustomDate) {
                    selectedDue = ""
                    renderChipsAndFooter()
                } else {
                    val base = TodoDates.parse(selectedDue) ?: today
                    DatePickerDialog(
                        activity,
                        palette.dialogThemeRes,
                        { _, year, month, dayOfMonth ->
                            selectedDue = LocalDate.of(year, month + 1, dayOfMonth).toString()
                            renderChipsAndFooter()
                        },
                        base.year,
                        base.monthValue - 1,
                        base.dayOfMonth
                    ).show()
                }
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = gap }
        )

        // 竖向微分割线
        val sep = View(activity).apply { setBackgroundColor(palette.divider) }
        chipRow.addView(
            sep,
            LinearLayout.LayoutParams(activity.dp(1f), activity.dp(18f)).apply {
                marginEnd = gap
            }
        )

        // 生活 · 工作 · 学习
        val domains = listOf("life", "work", "learning")
        for (domKey in domains) {
            val spec = domainSpec(domKey, palette)
            val active = selectedDomain == domKey
            chipRow.addView(
                buildChip(
                    label = spec.label,
                    iconRes = R.drawable.ic_hash,
                    active = active,
                    activeColor = spec.color,
                    activeBg = spec.softBg
                ) {
                    selectedDomain = if (active) "inbox" else domKey
                    renderChipsAndFooter()
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = gap }
            )
        }

        // 提醒 + 重复（v9）
        val sep2 = View(activity).apply { setBackgroundColor(palette.divider) }
        chipRow.addView(
            sep2,
            LinearLayout.LayoutParams(activity.dp(1f), activity.dp(18f)).apply { marginEnd = gap }
        )
        val remindLabel = ReminderScheduler.formatRemindLabel(selectedRemindAt)
        chipRow.addView(
            buildChip(
                label = if (remindLabel.isEmpty()) "提醒" else remindLabel,
                iconRes = R.drawable.ic_bell,
                active = selectedRemindAt.isNotEmpty(),
                activeColor = palette.tomorrowOrange,
                activeBg = palette.tomorrowOrangeSoft
            ) {
                if (selectedRemindAt.isEmpty()) {
                    pickRemindDateTime(activity, palette, selectedRemindAt) {
                        selectedRemindAt = it; renderChipsAndFooter()
                    }
                } else {
                    editOrClearRemind(activity, palette, selectedRemindAt) {
                        selectedRemindAt = it; renderChipsAndFooter()
                    }
                }
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = gap }
        )
        val repeatLabel = ReminderScheduler.repeatLabel(selectedRepeatRule)
        chipRow.addView(
            buildChip(
                label = if (repeatLabel.isEmpty()) "重复" else repeatLabel,
                iconRes = R.drawable.ic_repeat,
                active = selectedRepeatRule.isNotEmpty(),
                activeColor = palette.upcomingPurple,
                activeBg = withAlpha(palette.upcomingPurple, 0.14f)
            ) {
                pickRepeatRule(activity, palette, selectedRepeatRule) {
                    selectedRepeatRule = it; renderChipsAndFooter()
                }
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = gap }
        )

        // 底栏摘要
        val domSpec = domainSpec(selectedDomain, palette)
        val iconRes = if (domSpec.key == "inbox") R.drawable.ic_nav_inbox else R.drawable.ic_hash
        targetIcon.setImageDrawable(tintedDrawable(activity, iconRes, domSpec.color))
        targetText.text = domSpec.label
        targetText.setTextColor(domSpec.color)

        if (selectedDue.isNotEmpty()) {
            targetDueText.visibility = View.VISIBLE
            targetDueText.text = "· ${TodoDates.formatDueChip(selectedDue, today)}"
            targetDueText.setTextColor(TodoDates.dueColor(selectedDue, today, palette))
        } else {
            targetDueText.visibility = View.VISIBLE
            targetDueText.text = "· 无日期"
            targetDueText.setTextColor(palette.textMuted)
        }
    }

    fun submit() {
        val text = titleInput.text.toString().trim()
        if (text.isEmpty()) return
        performTodoHaptic(sendBtn, strong = true)
        dialog.dismiss()
        onSubmit(text, selectedDue, selectedDomain, selectedRemindAt, selectedRepeatRule)
    }

    sendBtn.setOnClickListener { submit() }
    titleInput.setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
            submit()
            true
        } else {
            false
        }
    }
    titleInput.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            updateSendState()
        }
        override fun afterTextChanged(s: Editable?) {}
    })

    renderChipsAndFooter()
    updateSendState()

    overlay.addView(
        sheet,
        FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM
        }
    )

    dialog.setContentView(overlay)
    dialog.window?.apply {
        setLayout(MATCH_PARENT, MATCH_PARENT)
        setGravity(Gravity.BOTTOM)
        @Suppress("DEPRECATION")
        setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
    }

    sheet.translationY = activity.dpF(100f)
    sheet.alpha = 0f
    dialog.setOnShowListener {
        sheet.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        titleInput.requestFocus()
    }
    dialog.show()
    return dialog
}

/**
 * 任务详情与编辑弹窗：点选任务条目可改标题、改日期、完成/恢复或删除。
 */
fun showTaskDetailSheet(
    activity: Activity,
    palette: TodoPalette,
    task: TodoTask,
    onSave: (newTitle: String, newDue: String, newRemindAt: String, newRepeatRule: String) -> Unit,
    onToggleDone: () -> Unit,
    onDelete: () -> Unit
): Dialog {
    val dialog = Dialog(activity, R.style.Theme_WillsonTodo_BottomSheet)
    val today = TodoDates.today()
    val todayStr = today.toString()
    val tomorrowStr = today.plusDays(1).toString()
    var selectedDue = task.due
    var selectedRemindAt = task.remindAt
    var selectedRepeatRule = task.normalizedRepeat

    val overlay = FrameLayout(activity).apply {
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { dialog.dismiss() }
    }

    val sheet = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = topRoundedDrawable(palette.surfaceElevated, activity.dpF(20f))
        elevation = activity.dpF(12f)
        setOnClickListener {}
    }

    val handle = View(activity).apply {
        background = roundedDrawable(withAlpha(palette.textMuted, 0.35f), activity.dpF(2f))
    }
    sheet.addView(
        handle,
        LinearLayout.LayoutParams(activity.dp(36f), activity.dp(4f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = activity.dp(10f)
            bottomMargin = activity.dp(8f)
        }
    )

    // 顶栏：所属分类标签 + 删除按钮
    val topBar = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(20f), activity.dp(2f), activity.dp(12f), activity.dp(6f))
    }
    val domSpec = domainSpec(task.normalizedDomain(), palette)
    val domPill = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedDrawable(domSpec.softBg, activity.dpF(8f))
        setPadding(activity.dp(9f), activity.dp(5f), activity.dp(10f), activity.dp(5f))
    }
    val domIconRes = if (domSpec.key == "inbox") R.drawable.ic_nav_inbox else R.drawable.ic_hash
    domPill.addView(
        ImageView(activity).apply {
            setImageDrawable(tintedDrawable(activity, domIconRes, domSpec.color))
        },
        LinearLayout.LayoutParams(activity.dp(14f), activity.dp(14f)).apply { marginEnd = activity.dp(5f) }
    )
    domPill.addView(
        TextView(activity).apply {
            text = domSpec.label
            textSize = 12.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(domSpec.color)
        },
        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
    )
    topBar.addView(domPill, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    topBar.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))

    val deleteBtn = FrameLayout(activity).apply {
        background = circleRippleDrawable(Color.TRANSPARENT, palette.ripple)
        setOnClickListener {
            AlertDialog.Builder(activity, palette.dialogThemeRes)
                .setTitle("移到回收站？")
                .setMessage("「${task.title}」将移到回收站，可随时恢复。")
                .setNegativeButton("取消", null)
                .setPositiveButton("移到回收站") { _, _ ->
                    dialog.dismiss()
                    onDelete()
                }
                .show()
        }
    }
    deleteBtn.addView(
        ImageView(activity).apply {
            setImageDrawable(tintedDrawable(activity, R.drawable.ic_delete, palette.danger))
        },
        FrameLayout.LayoutParams(activity.dp(20f), activity.dp(20f)).apply { gravity = Gravity.CENTER }
    )
    topBar.addView(deleteBtn, LinearLayout.LayoutParams(activity.dp(40f), activity.dp(40f)))
    sheet.addView(topBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

    // 编辑标题
    val titleInput = EditText(activity).apply {
        setText(task.title)
        setSelection(task.title.length)
        textSize = 18f
        setTextColor(palette.textPrimary)
        setHintTextColor(palette.textMuted)
        hint = "待办内容"
        background = null
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        maxLines = 4
        setPadding(activity.dp(20f), activity.dp(6f), activity.dp(20f), activity.dp(12f))
    }
    sheet.addView(titleInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

    // 日期调整 Chips
    val dateRowScroll = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        setPadding(activity.dp(18f), 0, activity.dp(18f), activity.dp(14f))
    }
    val dateRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    dateRowScroll.addView(dateRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    sheet.addView(dateRowScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

    fun renderDateChips() {
        dateRow.removeAllViews()
        val gap = activity.dp(8f)
        fun addDateChip(label: String, active: Boolean, activeColor: Int, activeBg: Int, onClick: () -> Unit) {
            val tv = TextView(activity).apply {
                text = label
                textSize = 13f
                typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (active) activeColor else palette.textPrimary)
                setPadding(activity.dp(12f), activity.dp(7f), activity.dp(12f), activity.dp(7f))
                val stroke = if (active) withAlpha(activeColor, 0.45f) else palette.divider
                background = rippleRoundedDrawable(
                    if (active) activeBg else palette.chipBg,
                    palette.ripple,
                    activity.dpF(10f),
                    stroke,
                    activity.dp(1f)
                )
                setOnClickListener {
                    performTodoHaptic(this, strong = false)
                    onClick()
                }
            }
            dateRow.addView(tv, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = gap })
        }

        val isToday = selectedDue == todayStr
        val isTomorrow = selectedDue == tomorrowStr
        val isCustom = selectedDue.isNotEmpty() && !isToday && !isTomorrow

        addDateChip("今天", isToday, palette.todayGreen, palette.todayGreenSoft) {
            selectedDue = todayStr; renderDateChips()
        }
        addDateChip("明天", isTomorrow, palette.tomorrowOrange, palette.tomorrowOrangeSoft) {
            selectedDue = tomorrowStr; renderDateChips()
        }
        addDateChip(
            if (isCustom) TodoDates.formatDueChip(selectedDue, today) else "选日期",
            isCustom,
            palette.upcomingPurple,
            withAlpha(palette.upcomingPurple, 0.14f)
        ) {
            val base = TodoDates.parse(selectedDue) ?: today
            DatePickerDialog(
                activity,
                palette.dialogThemeRes,
                { _, y, m, d ->
                    selectedDue = LocalDate.of(y, m + 1, d).toString()
                    renderDateChips()
                },
                base.year,
                base.monthValue - 1,
                base.dayOfMonth
            ).show()
        }
        if (selectedDue.isNotEmpty()) {
            addDateChip("无日期", false, palette.textSecondary, palette.chipBg) {
                selectedDue = ""; renderDateChips()
            }
        }

        // 提醒 + 重复（v9）
        val remindLabel = ReminderScheduler.formatRemindLabel(selectedRemindAt)
        addDateChip(
            if (remindLabel.isEmpty()) "🔔 提醒" else "🔔 $remindLabel",
            selectedRemindAt.isNotEmpty(),
            palette.tomorrowOrange,
            palette.tomorrowOrangeSoft
        ) {
            if (selectedRemindAt.isEmpty()) {
                pickRemindDateTime(activity, palette, selectedRemindAt) {
                    selectedRemindAt = it; renderDateChips()
                }
            } else {
                editOrClearRemind(activity, palette, selectedRemindAt) {
                    selectedRemindAt = it; renderDateChips()
                }
            }
        }
        val repeatLabel = ReminderScheduler.repeatLabel(selectedRepeatRule)
        addDateChip(
            if (repeatLabel.isEmpty()) "🔁 重复" else "🔁 $repeatLabel",
            selectedRepeatRule.isNotEmpty(),
            palette.upcomingPurple,
            withAlpha(palette.upcomingPurple, 0.14f)
        ) {
            pickRepeatRule(activity, palette, selectedRepeatRule) {
                selectedRepeatRule = it; renderDateChips()
            }
        }
    }
    renderDateChips()

    sheet.addView(
        View(activity).apply { setBackgroundColor(palette.divider) },
        LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(1f))
    )

    // 底部操作按钮：完成/恢复 + 保存
    val actions = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(16f), activity.dp(12f), activity.dp(16f), activity.dp(16f))
    }

    val toggleBtn = TextView(activity).apply {
        text = if (task.done) "重新打开" else "标记完成"
        textSize = 14f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(if (task.done) palette.workColor else palette.todayGreen)
        background = rippleRoundedDrawable(
            if (task.done) palette.workSoft else palette.todayGreenSoft,
            palette.ripple,
            activity.dpF(10f)
        )
        setPadding(activity.dp(16f), activity.dp(10f), activity.dp(16f), activity.dp(10f))
        setOnClickListener {
            performTodoHaptic(this, strong = true)
            dialog.dismiss()
            onToggleDone()
        }
    }
    actions.addView(toggleBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    actions.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))

    val saveBtn = TextView(activity).apply {
        text = "保存修改"
        textSize = 14f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = rippleRoundedDrawable(palette.accent, Color.parseColor("#33FFFFFF"), activity.dpF(10f))
        setPadding(activity.dp(18f), activity.dp(10f), activity.dp(18f), activity.dp(10f))
        setOnClickListener {
            val newTitle = titleInput.text.toString().trim()
            if (newTitle.isEmpty()) return@setOnClickListener
            dialog.dismiss()
            if (newTitle != task.title || selectedDue != task.due ||
                selectedRemindAt != task.remindAt || selectedRepeatRule != task.normalizedRepeat
            ) {
                onSave(newTitle, selectedDue, selectedRemindAt, selectedRepeatRule)
            }
        }
    }
    actions.addView(saveBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    sheet.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

    overlay.addView(
        sheet,
        FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { gravity = Gravity.BOTTOM }
    )

    dialog.setContentView(overlay)
    dialog.window?.apply {
        setLayout(MATCH_PARENT, MATCH_PARENT)
        setGravity(Gravity.BOTTOM)
        @Suppress("DEPRECATION")
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    sheet.translationY = activity.dpF(90f)
    sheet.alpha = 0f
    dialog.setOnShowListener {
        sheet.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(190L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }
    dialog.show()
    return dialog
}
