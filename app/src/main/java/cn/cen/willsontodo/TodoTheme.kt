package cn.cen.willsontodo

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsetsController
import java.time.DayOfWeek
import java.time.LocalDate

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

data class TodoPalette(
    val isDark: Boolean,
    val bg: Int,
    val bgSubtle: Int,
    val surface: Int,
    val surfaceElevated: Int,
    val chipBg: Int,
    val navBg: Int,
    val divider: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val textMuted: Int,
    val accent: Int,
    val accentPressed: Int,
    val accentSoft: Int,
    val checkboxDefault: Int,
    val overdue: Int,
    val overdueSoft: Int,
    val todayGreen: Int,
    val todayGreenSoft: Int,
    val tomorrowOrange: Int,
    val tomorrowOrangeSoft: Int,
    val upcomingPurple: Int,
    val lifeColor: Int,
    val lifeSoft: Int,
    val workColor: Int,
    val workSoft: Int,
    val learningColor: Int,
    val learningSoft: Int,
    val ripple: Int,
    val snackbarBg: Int,
    val snackbarText: Int,
    val snackbarAction: Int,
    val danger: Int,
    val dangerSoft: Int,
    val dialogThemeRes: Int
)

object TodoTheme {
    private const val PREFS = "ui_prefs"
    private const val KEY_THEME_MODE = "theme_mode"

    fun savedMode(context: Context): ThemeMode {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_THEME_MODE, ThemeMode.SYSTEM.key)
        return ThemeMode.fromKey(raw)
    }

    fun saveMode(context: Context, mode: ThemeMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.key)
            .apply()
    }

    fun isDarkActive(context: Context): Boolean {
        return when (savedMode(context)) {
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
            ThemeMode.SYSTEM -> {
                val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                night == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    fun palette(context: Context): TodoPalette = if (isDarkActive(context)) DARK else LIGHT

    val LIGHT = TodoPalette(
        isDark = false,
        bg = Color.parseColor("#FFFFFF"),
        bgSubtle = Color.parseColor("#FAF9F7"),
        surface = Color.parseColor("#FFFFFF"),
        surfaceElevated = Color.parseColor("#FFFFFF"),
        chipBg = Color.parseColor("#F4F3F1"),
        navBg = Color.parseColor("#FFFFFF"),
        divider = Color.parseColor("#ECEBE9"),
        textPrimary = Color.parseColor("#202020"),
        textSecondary = Color.parseColor("#666666"),
        textMuted = Color.parseColor("#9A9A9A"),
        accent = Color.parseColor("#DC4C3E"),
        accentPressed = Color.parseColor("#C3392B"),
        accentSoft = Color.parseColor("#FEF1F0"),
        checkboxDefault = Color.parseColor("#8A8A8A"),
        overdue = Color.parseColor("#D1453B"),
        overdueSoft = Color.parseColor("#FDECEC"),
        todayGreen = Color.parseColor("#058527"),
        todayGreenSoft = Color.parseColor("#EAF7EE"),
        tomorrowOrange = Color.parseColor("#AD6200"),
        tomorrowOrangeSoft = Color.parseColor("#FFF4E5"),
        upcomingPurple = Color.parseColor("#692FC2"),
        lifeColor = Color.parseColor("#15803D"),
        lifeSoft = Color.parseColor("#E9F7EE"),
        workColor = Color.parseColor("#246FE0"),
        workSoft = Color.parseColor("#EBF3FE"),
        learningColor = Color.parseColor("#7C3AED"),
        learningSoft = Color.parseColor("#F2ECFE"),
        ripple = Color.parseColor("#1A000000"),
        snackbarBg = Color.parseColor("#282828"),
        snackbarText = Color.parseColor("#FFFFFF"),
        snackbarAction = Color.parseColor("#FF7A6B"),
        danger = Color.parseColor("#D1453B"),
        dangerSoft = Color.parseColor("#FDECEC"),
        dialogThemeRes = android.R.style.Theme_Material_Light_Dialog_Alert
    )

    val DARK = TodoPalette(
        isDark = true,
        bg = Color.parseColor("#1E1E1E"),
        bgSubtle = Color.parseColor("#181818"),
        surface = Color.parseColor("#262626"),
        surfaceElevated = Color.parseColor("#2C2C2E"),
        chipBg = Color.parseColor("#323234"),
        navBg = Color.parseColor("#242424"),
        divider = Color.parseColor("#333335"),
        textPrimary = Color.parseColor("#F0F0F0"),
        textSecondary = Color.parseColor("#A3A3A8"),
        textMuted = Color.parseColor("#737378"),
        accent = Color.parseColor("#DE4C4A"),
        accentPressed = Color.parseColor("#C43E3C"),
        accentSoft = Color.parseColor("#382222"),
        checkboxDefault = Color.parseColor("#8E8E93"),
        overdue = Color.parseColor("#FF7066"),
        overdueSoft = Color.parseColor("#3A2322"),
        todayGreen = Color.parseColor("#30C45A"),
        todayGreenSoft = Color.parseColor("#1D3324"),
        tomorrowOrange = Color.parseColor("#FFA028"),
        tomorrowOrangeSoft = Color.parseColor("#382B19"),
        upcomingPurple = Color.parseColor("#B182FF"),
        lifeColor = Color.parseColor("#34D399"),
        lifeSoft = Color.parseColor("#1B332A"),
        workColor = Color.parseColor("#5C9EFF"),
        workSoft = Color.parseColor("#1E2C42"),
        learningColor = Color.parseColor("#B182FF"),
        learningSoft = Color.parseColor("#2D2240"),
        ripple = Color.parseColor("#24FFFFFF"),
        snackbarBg = Color.parseColor("#353538"),
        snackbarText = Color.parseColor("#F5F5F5"),
        snackbarAction = Color.parseColor("#FF8577"),
        danger = Color.parseColor("#FF7066"),
        dangerSoft = Color.parseColor("#3A2322"),
        dialogThemeRes = android.R.style.Theme_Material_Dialog_Alert
    )

    fun applySystemBars(activity: Activity, palette: TodoPalette, statusColor: Int = palette.bg, navColor: Int = palette.navBg) {
        val window = activity.window
        window.statusBarColor = statusColor
        window.navigationBarColor = navColor
        if (Build.VERSION.SDK_INT >= 30) {
            val ctrl = window.insetsController
            val lightIcons = !palette.isDark
            ctrl?.setSystemBarsAppearance(
                if (lightIcons) {
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                } else {
                    0
                },
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        } else {
            @Suppress("DEPRECATION")
            var flags = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            flags = if (!palette.isDark) {
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            } else {
                flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
    }
}

data class DomainSpec(
    val key: String,
    val label: String,
    val color: Int,
    val softBg: Int
)

fun domainSpec(domain: String, p: TodoPalette): DomainSpec {
    return when (domain.trim().lowercase()) {
        "life", "family" -> DomainSpec("life", "生活", p.lifeColor, p.lifeSoft)
        "work", "career", "daily" -> DomainSpec("work", "工作", p.workColor, p.workSoft)
        "learning", "study" -> DomainSpec("learning", "学习", p.learningColor, p.learningSoft)
        else -> DomainSpec("inbox", "收件箱", p.textSecondary, p.chipBg)
    }
}

object TodoDates {
    fun today(): LocalDate = LocalDate.now()
    fun todayStr(): String = today().toString()
    fun tomorrowStr(): String = today().plusDays(1).toString()

    fun parse(raw: String): LocalDate? {
        if (raw.length < 10) return null
        return try {
            LocalDate.parse(raw.substring(0, 10))
        } catch (_: Exception) {
            null
        }
    }

    fun weekdayShort(date: LocalDate): String = when (date.dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
        null -> ""
    }

    fun weekdayTiny(date: LocalDate): String = when (date.dayOfWeek) {
        DayOfWeek.MONDAY -> "一"
        DayOfWeek.TUESDAY -> "二"
        DayOfWeek.WEDNESDAY -> "三"
        DayOfWeek.THURSDAY -> "四"
        DayOfWeek.FRIDAY -> "五"
        DayOfWeek.SATURDAY -> "六"
        DayOfWeek.SUNDAY -> "日"
        null -> ""
    }

    fun formatMonthDay(date: LocalDate, ref: LocalDate = today()): String {
        return if (date.year != ref.year) {
            "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
        } else {
            "${date.monthValue}月${date.dayOfMonth}日"
        }
    }

    fun formatDueChip(due: String, ref: LocalDate = today()): String {
        val d = parse(due) ?: return due
        return when (d) {
            ref -> "今天"
            ref.plusDays(1) -> "明天"
            ref.plusDays(2) -> "后天"
            ref.minusDays(1) -> "昨天"
            else -> formatMonthDay(d, ref)
        }
    }

    fun formatTaskDueMeta(due: String, ref: LocalDate = today()): String {
        val d = parse(due) ?: return due
        return when {
            d == ref -> "今天"
            d == ref.plusDays(1) -> "明天"
            d == ref.plusDays(2) -> "后天"
            d == ref.minusDays(1) -> "昨天"
            d.isBefore(ref) -> formatMonthDay(d, ref)
            d.isBefore(ref.plusDays(7)) -> "${weekdayShort(d)} · ${d.monthValue}月${d.dayOfMonth}日"
            else -> formatMonthDay(d, ref)
        }
    }

    fun formatSectionHeader(date: LocalDate, ref: LocalDate = today()): String {
        val md = formatMonthDay(date, ref)
        val wd = weekdayShort(date)
        return when (date) {
            ref -> "$md · 今天 · $wd"
            ref.plusDays(1) -> "$md · 明天 · $wd"
            ref.plusDays(2) -> "$md · 后天 · $wd"
            else -> "$md · $wd"
        }
    }

    fun dueColor(due: String, ref: LocalDate, p: TodoPalette): Int {
        val d = parse(due) ?: return p.textSecondary
        return when {
            d.isBefore(ref) -> p.overdue
            d == ref -> p.todayGreen
            d == ref.plusDays(1) -> p.tomorrowOrange
            d.isBefore(ref.plusDays(7)) -> p.upcomingPurple
            else -> p.textSecondary
        }
    }
}

fun Context.dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpF(v: Float): Float = v * resources.displayMetrics.density

fun roundedDrawable(
    fillColor: Int,
    radiusPx: Float,
    strokeColor: Int = Color.TRANSPARENT,
    strokeWidthPx: Int = 0
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = radiusPx
    setColor(fillColor)
    if (strokeWidthPx > 0 && strokeColor != Color.TRANSPARENT) {
        setStroke(strokeWidthPx, strokeColor)
    }
}

fun topRoundedDrawable(fillColor: Int, radiusPx: Float): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadii = floatArrayOf(radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f)
        setColor(fillColor)
    }

fun rippleRoundedDrawable(
    fillColor: Int,
    rippleColor: Int,
    radiusPx: Float,
    strokeColor: Int = Color.TRANSPARENT,
    strokeWidthPx: Int = 0
): Drawable {
    val content = roundedDrawable(fillColor, radiusPx, strokeColor, strokeWidthPx)
    val mask = roundedDrawable(Color.WHITE, radiusPx)
    return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
}

fun circleRippleDrawable(fillColor: Int, rippleColor: Int): Drawable {
    val content = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillColor)
    }
    val mask = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.WHITE)
    }
    return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
}

fun tintedDrawable(context: Context, resId: Int, color: Int): Drawable? {
    val d = context.getDrawable(resId)?.mutate() ?: return null
    d.setTint(color)
    return d
}

fun withAlpha(color: Int, alphaFraction: Float): Int {
    val a = (alphaFraction.coerceIn(0f, 1f) * 255).toInt()
    return (color and 0x00FFFFFF) or (a shl 24)
}

/** 勾选/撤销时的轻触反馈：同时兼容系统触觉反馈和 Vibrator 短震动。 */
fun performTodoHaptic(view: View, strong: Boolean = true) {
    try {
        val feedback = if (Build.VERSION.SDK_INT >= 30 && strong) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.CONTEXT_CLICK
        }
        view.performHapticFeedback(feedback)
    } catch (_: Exception) {}
    try {
        val ctx = view.context
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator != null && vibrator.hasVibrator()) {
            val effect = if (Build.VERSION.SDK_INT >= 29) {
                VibrationEffect.createPredefined(
                    if (strong) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK
                )
            } else {
                VibrationEffect.createOneShot(if (strong) 18L else 10L, if (strong) 120 else 80)
            }
            vibrator.vibrate(effect)
        }
    } catch (_: Exception) {}
}
