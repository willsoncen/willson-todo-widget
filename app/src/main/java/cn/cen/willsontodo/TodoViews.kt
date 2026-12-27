package cn.cen.willsontodo

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate

/**
 * Todoist 风格圆形勾选框：
 * - 44dp 舒适点击热区，居中绘制 22dp 圆形框
 * - 勾选时带圆心填充 + 轻微弹簧缩放 + 路径绘制白色对勾动画
 */
class TodoCheckboxView(context: Context) : View(context) {
    private var ringColor: Int = Color.parseColor("#8A8A8A")
    private var fillColor: Int = Color.parseColor("#DC4C3E")
    private var tintInside: Boolean = false

    private var checked: Boolean = false
    private var fillProgress: Float = 0f
    private var checkProgress: Float = 0f
    private var bounceScale: Float = 1f
    private var animator: AnimatorSet? = null

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dpF(1.75f)
    }
    private val tintFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val solidFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = context.dpF(2.15f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fullCheckPath = Path()
    private val drawCheckPath = Path()
    private val pathMeasure = PathMeasure()

    init {
        isClickable = true
        isFocusable = true
        val size = context.dp(44f)
        minimumWidth = size
        minimumHeight = size
    }

    fun configure(ringColor: Int, fillColor: Int, tintInside: Boolean, checked: Boolean) {
        animator?.cancel()
        this.ringColor = ringColor
        this.fillColor = fillColor
        this.tintInside = tintInside
        this.checked = checked
        this.fillProgress = if (checked) 1f else 0f
        this.checkProgress = if (checked) 1f else 0f
        this.bounceScale = 1f
        invalidate()
    }

    fun isChecked(): Boolean = checked

    fun animateToggle(toChecked: Boolean, onAnimationEnd: (() -> Unit)? = null) {
        animator?.cancel()
        checked = toChecked
        if (toChecked) {
            val fillAnim = ValueAnimator.ofFloat(fillProgress, 1f).apply {
                duration = 130L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    fillProgress = it.animatedValue as Float
                    invalidate()
                }
            }
            val scaleAnim = ValueAnimator.ofFloat(1f, 1.18f, 1f).apply {
                duration = 250L
                interpolator = OvershootInterpolator(1.5f)
                addUpdateListener {
                    bounceScale = it.animatedValue as Float
                    invalidate()
                }
            }
            val checkAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = 70L
                duration = 190L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    checkProgress = it.animatedValue as Float
                    invalidate()
                }
            }
            animator = AnimatorSet().apply {
                playTogether(fillAnim, scaleAnim, checkAnim)
                addListener(object : AnimatorListenerAdapter() {
                    private var canceled = false
                    override fun onAnimationCancel(animation: Animator) { canceled = true }
                    override fun onAnimationEnd(animation: Animator) {
                        if (!canceled) onAnimationEnd?.invoke()
                    }
                })
                start()
            }
        } else {
            val uncheckAnim = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 170L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val v = it.animatedValue as Float
                    fillProgress = v
                    checkProgress = v
                    bounceScale = 1f
                    invalidate()
                }
            }
            animator = AnimatorSet().apply {
                play(uncheckAnim)
                addListener(object : AnimatorListenerAdapter() {
                    private var canceled = false
                    override fun onAnimationCancel(animation: Animator) { canceled = true }
                    override fun onAnimationEnd(animation: Animator) {
                        if (!canceled) onAnimationEnd?.invoke()
                    }
                })
                start()
            }
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = context.dp(44f)
        setMeasuredDimension(
            resolveSize(desired, widthMeasureSpec),
            resolveSize(desired, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val baseRadius = context.dpF(10.5f)
        val r = baseRadius * bounceScale

        canvas.save()

        // 高优先级未勾选时淡淡底色，贴近 Todoist P1 质感
        if (tintInside && fillProgress < 1f) {
            tintFillPaint.color = withAlpha(ringColor, 0.11f * (1f - fillProgress))
            canvas.drawCircle(cx, cy, r, tintFillPaint)
        }

        // 外圆描边
        strokePaint.color = if (fillProgress > 0.35f) fillColor else ringColor
        canvas.drawCircle(cx, cy, r, strokePaint)

        // 勾选态填充圆
        if (fillProgress > 0.01f) {
            solidFillPaint.color = fillColor
            solidFillPaint.alpha = (fillProgress * 255).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, r * (0.55f + 0.45f * fillProgress), solidFillPaint)
        }

        // 白色对勾路径逐帧描出
        if (checkProgress > 0.01f) {
            fullCheckPath.reset()
            fullCheckPath.moveTo(cx - r * 0.44f, cy + r * 0.02f)
            fullCheckPath.lineTo(cx - r * 0.11f, cy + r * 0.36f)
            fullCheckPath.lineTo(cx + r * 0.48f, cy - r * 0.30f)

            drawCheckPath.reset()
            pathMeasure.setPath(fullCheckPath, false)
            pathMeasure.getSegment(0f, pathMeasure.length * checkProgress, drawCheckPath, true)
            canvas.drawPath(drawCheckPath, checkPaint)
        }

        canvas.restore()
    }
}

/**
 * 底部导航「今日」动态日历图标：框内直接显示当天日期数字（Todoist 标志性细节）。
 */
class TodayNavIconView(context: Context) : View(context) {
    private var iconColor: Int = Color.GRAY
    private var active: Boolean = false
    private var dayText: String = LocalDate.now().dayOfMonth.toString()

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dpF(1.75f)
    }
    private val headerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val boxRect = RectF()
    private val topBandRect = RectF()

    fun setIconState(color: Int, isActive: Boolean) {
        this.iconColor = color
        this.active = isActive
        this.dayText = LocalDate.now().dayOfMonth.toString()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = context.dp(24f)
        setMeasuredDimension(resolveSize(s, widthMeasureSpec), resolveSize(s, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = context.dpF(3.5f)
        val corner = context.dpF(3.5f)
        boxRect.set(inset, inset + context.dpF(0.8f), w - inset, h - inset + context.dpF(0.8f))

        borderPaint.color = iconColor
        headerFillPaint.color = iconColor

        if (active) {
            // 顶部细色带填充
            topBandRect.set(boxRect.left, boxRect.top, boxRect.right, boxRect.top + context.dpF(4.6f))
            canvas.drawRoundRect(topBandRect, corner, corner, headerFillPaint)
            canvas.drawRect(
                boxRect.left,
                boxRect.top + context.dpF(2.2f),
                boxRect.right,
                boxRect.top + context.dpF(4.6f),
                headerFillPaint
            )
        } else {
            val lineY = boxRect.top + context.dpF(4.4f)
            canvas.drawLine(boxRect.left, lineY, boxRect.right, lineY, borderPaint)
        }

        // 日历外框
        canvas.drawRoundRect(boxRect, corner, corner, borderPaint)

        // 顶部两个小挂耳
        val earTop = boxRect.top - context.dpF(2.1f)
        val earBottom = boxRect.top + context.dpF(1.2f)
        val leftEarX = boxRect.left + boxRect.width() * 0.27f
        val rightEarX = boxRect.right - boxRect.width() * 0.27f
        canvas.drawLine(leftEarX, earTop, leftEarX, earBottom, borderPaint)
        canvas.drawLine(rightEarX, earTop, rightEarX, earBottom, borderPaint)

        // 日期数字居中绘制在日历主体区域
        textPaint.color = iconColor
        textPaint.textSize = context.dpF(if (dayText.length > 1) 8.6f else 9.4f)
        val bodyCenterY = (boxRect.top + context.dpF(4.6f) + boxRect.bottom) / 2f
        val fm = textPaint.fontMetrics
        val baseline = bodyCenterY - (fm.ascent + fm.descent) / 2f
        canvas.drawText(dayText, w / 2f, baseline, textPaint)
    }
}

enum class EmptyKind {
    TODAY, UPCOMING, INBOX, CATEGORY, ALL, COMPLETED, LOGGED_OUT
}

/**
 * 精致几何插画空状态视图：矢量 Canvas 自适应浅/深色主题，无额外位图负担。
 */
class EmptyStateView(context: Context) : LinearLayout(context) {
    private val illustration: EmptyIllustrationCanvas
    private val titleView: TextView
    private val subtitleView: TextView
    val actionSlot: LinearLayout

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val padH = context.dp(32f)
        setPadding(padH, context.dp(44f), padH, context.dp(36f))

        illustration = EmptyIllustrationCanvas(context)
        addView(illustration, LayoutParams(context.dp(156f), context.dp(136f)))

        titleView = TextView(context).apply {
            textSize = 18f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, context.dp(14f), 0, context.dp(6f))
        }
        addView(titleView, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        subtitleView = TextView(context).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setLineSpacing(context.dpF(3f), 1f)
        }
        addView(subtitleView, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        actionSlot = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, context.dp(20f), 0, 0)
        }
        addView(actionSlot, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun bind(
        kind: EmptyKind,
        palette: TodoPalette,
        title: String,
        subtitle: String,
        accentColor: Int = palette.accent
    ) {
        illustration.configure(kind, palette, accentColor)
        titleView.text = title
        titleView.setTextColor(palette.textPrimary)
        subtitleView.text = subtitle
        subtitleView.setTextColor(palette.textSecondary)
        actionSlot.removeAllViews()
    }
}

private class EmptyIllustrationCanvas(context: Context) : View(context) {
    private var kind: EmptyKind = EmptyKind.TODAY
    private var palette: TodoPalette = TodoTheme.LIGHT
    private var accentColor: Int = TodoTheme.LIGHT.accent

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    fun configure(kind: EmptyKind, palette: TodoPalette, accentColor: Int) {
        this.kind = kind
        this.palette = palette
        this.accentColor = accentColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f + context.dpF(2f)
        val d = context.dpF(1f)

        // 柔和双层光环底纹
        fillPaint.color = withAlpha(accentColor, if (palette.isDark) 0.12f else 0.08f)
        canvas.drawCircle(cx, cy, 56f * d, fillPaint)
        fillPaint.color = withAlpha(accentColor, if (palette.isDark) 0.18f else 0.13f)
        canvas.drawCircle(cx, cy, 40f * d, fillPaint)

        // 点缀星点
        drawSparkle(canvas, cx - 44f * d, cy - 26f * d, 4.5f * d, withAlpha(accentColor, 0.55f))
        drawSparkle(canvas, cx + 46f * d, cy - 18f * d, 3.6f * d, withAlpha(palette.tomorrowOrange, 0.65f))
        fillPaint.color = withAlpha(palette.todayGreen, 0.55f)
        canvas.drawCircle(cx + 38f * d, cy + 28f * d, 3.2f * d, fillPaint)
        fillPaint.color = withAlpha(palette.workColor, 0.45f)
        canvas.drawCircle(cx - 42f * d, cy + 22f * d, 2.8f * d, fillPaint)

        when (kind) {
            EmptyKind.TODAY, EmptyKind.COMPLETED -> {
                // 中心徽章 + 精致对勾
                fillPaint.color = palette.surfaceElevated
                canvas.drawCircle(cx, cy, 29f * d, fillPaint)
                strokePaint.color = withAlpha(accentColor, 0.3f)
                strokePaint.strokeWidth = 1.6f * d
                canvas.drawCircle(cx, cy, 29f * d, strokePaint)

                fillPaint.color = accentColor
                canvas.drawCircle(cx, cy, 20f * d, fillPaint)

                path.reset()
                path.moveTo(cx - 8f * d, cy + 0.5f * d)
                path.lineTo(cx - 2f * d, cy + 6.5f * d)
                path.lineTo(cx + 9.5f * d, cy - 6f * d)
                strokePaint.color = Color.WHITE
                strokePaint.strokeWidth = 3.2f * d
                canvas.drawPath(path, strokePaint)
            }

            EmptyKind.UPCOMING -> {
                // 叠层日历卡片
                rect.set(cx - 26f * d, cy - 22f * d, cx + 26f * d, cy + 24f * d)
                fillPaint.color = palette.surfaceElevated
                canvas.drawRoundRect(rect, 11f * d, 11f * d, fillPaint)
                strokePaint.color = withAlpha(accentColor, 0.55f)
                strokePaint.strokeWidth = 2f * d
                canvas.drawRoundRect(rect, 11f * d, 11f * d, strokePaint)

                // 日历顶栏
                rect.set(cx - 26f * d, cy - 22f * d, cx + 26f * d, cy - 8f * d)
                fillPaint.color = accentColor
                canvas.drawRoundRect(rect, 11f * d, 11f * d, fillPaint)
                canvas.drawRect(cx - 26f * d, cy - 14f * d, cx + 26f * d, cy - 8f * d, fillPaint)

                // 网格圆点
                fillPaint.color = withAlpha(palette.textMuted, 0.55f)
                for (row in 0..1) {
                    for (col in -1..1) {
                        val px = cx + col * 12f * d
                        val py = cy + 2f * d + row * 11f * d
                        canvas.drawCircle(px, py, 2.5f * d, fillPaint)
                    }
                }
            }

            EmptyKind.INBOX -> {
                // 极简托盘
                rect.set(cx - 28f * d, cy - 18f * d, cx + 28f * d, cy + 22f * d)
                fillPaint.color = palette.surfaceElevated
                canvas.drawRoundRect(rect, 12f * d, 12f * d, fillPaint)
                strokePaint.color = accentColor
                strokePaint.strokeWidth = 2.2f * d
                canvas.drawRoundRect(rect, 12f * d, 12f * d, strokePaint)

                path.reset()
                path.moveTo(cx - 27f * d, cy + 3f * d)
                path.lineTo(cx - 10f * d, cy + 3f * d)
                path.lineTo(cx - 6f * d, cy + 10f * d)
                path.lineTo(cx + 6f * d, cy + 10f * d)
                path.lineTo(cx + 10f * d, cy + 3f * d)
                path.lineTo(cx + 27f * d, cy + 3f * d)
                canvas.drawPath(path, strokePaint)

                // 上方小对勾
                path.reset()
                path.moveTo(cx - 6f * d, cy - 7f * d)
                path.lineTo(cx - 1.5f * d, cy - 2.5f * d)
                path.lineTo(cx + 7f * d, cy - 11f * d)
                strokePaint.color = palette.todayGreen
                strokePaint.strokeWidth = 2.4f * d
                canvas.drawPath(path, strokePaint)
            }

            EmptyKind.CATEGORY, EmptyKind.ALL -> {
                // 分类 # 徽章
                rect.set(cx - 26f * d, cy - 26f * d, cx + 26f * d, cy + 26f * d)
                fillPaint.color = palette.surfaceElevated
                canvas.drawRoundRect(rect, 16f * d, 16f * d, fillPaint)
                strokePaint.color = withAlpha(accentColor, 0.55f)
                strokePaint.strokeWidth = 2f * d
                canvas.drawRoundRect(rect, 16f * d, 16f * d, strokePaint)

                strokePaint.color = accentColor
                strokePaint.strokeWidth = 3f * d
                canvas.drawLine(cx - 5f * d, cy - 12f * d, cx - 8f * d, cy + 12f * d, strokePaint)
                canvas.drawLine(cx + 8f * d, cy - 12f * d, cx + 5f * d, cy + 12f * d, strokePaint)
                canvas.drawLine(cx - 13f * d, cy - 4.5f * d, cx + 13f * d, cy - 4.5f * d, strokePaint)
                canvas.drawLine(cx - 13f * d, cy + 4.5f * d, cx + 13f * d, cy + 4.5f * d, strokePaint)
            }

            EmptyKind.LOGGED_OUT -> {
                // 品牌圆角方标
                rect.set(cx - 28f * d, cy - 28f * d, cx + 28f * d, cy + 28f * d)
                fillPaint.color = accentColor
                canvas.drawRoundRect(rect, 16f * d, 16f * d, fillPaint)

                path.reset()
                path.moveTo(cx - 12f * d, cy + 1f * d)
                path.lineTo(cx - 3f * d, cy + 10f * d)
                path.lineTo(cx + 13f * d, cy - 9f * d)
                strokePaint.color = Color.WHITE
                strokePaint.strokeWidth = 4f * d
                canvas.drawPath(path, strokePaint)
            }
        }
    }

    private fun drawSparkle(canvas: Canvas, x: Float, y: Float, size: Float, color: Int) {
        strokePaint.color = color
        strokePaint.strokeWidth = context.dpF(1.7f)
        canvas.drawLine(x - size, y, x + size, y, strokePaint)
        canvas.drawLine(x, y - size, x, y + size, strokePaint)
    }
}

/**
 * Todoist 风格悬浮撤销条（Snackbar）：带滑入动效与底部倒计时细进度条。
 */
class TodoSnackbar(context: Context) : FrameLayout(context) {
    private val card: LinearLayout
    private val msgText: TextView
    private val actionBtn: TextView
    private val progressBar: View
    private var progressAnim: ValueAnimator? = null
    private var dismissRunnable: Runnable? = null
    private var onActionCallback: (() -> Unit)? = null

    init {
        visibility = GONE
        val outer = FrameLayout(context)
        card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(16f), context.dp(13f), context.dp(10f), context.dp(14f))
        }
        msgText = TextView(context).apply {
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        card.addView(msgText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        actionBtn = TextView(context).apply {
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(context.dp(12f), context.dp(6f), context.dp(10f), context.dp(6f))
            setOnClickListener {
                val cb = onActionCallback
                dismiss()
                cb?.invoke()
            }
        }
        card.addView(actionBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

        outer.addView(card, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        progressBar = View(context)
        outer.addView(
            progressBar,
            LayoutParams(MATCH_PARENT, context.dp(2.5f)).apply {
                gravity = Gravity.BOTTOM or Gravity.START
            }
        )

        outer.elevation = context.dpF(6f)
        outer.clipToOutline = true
        addView(outer, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun applyPalette(p: TodoPalette) {
        val outer = getChildAt(0)
        outer.background = roundedDrawable(p.snackbarBg, context.dpF(12f))
        msgText.setTextColor(p.snackbarText)
        actionBtn.setTextColor(p.snackbarAction)
        actionBtn.background = rippleRoundedDrawable(Color.TRANSPARENT, p.ripple, context.dpF(8f))
        progressBar.setBackgroundColor(withAlpha(p.snackbarAction, 0.75f))
    }

    fun show(
        message: String,
        palette: TodoPalette,
        actionLabel: String? = "撤销",
        durationMs: Long = 4500L,
        onAction: (() -> Unit)? = null
    ) {
        cancelTimers()
        applyPalette(palette)
        msgText.text = message
        onActionCallback = onAction
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            actionBtn.text = actionLabel
            actionBtn.visibility = VISIBLE
        } else {
            actionBtn.visibility = GONE
        }

        visibility = VISIBLE
        animate().cancel()
        alpha = 0f
        translationY = context.dpF(24f)
        animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        progressBar.pivotX = 0f
        progressBar.scaleX = 1f
        progressAnim = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = durationMs
            addUpdateListener { progressBar.scaleX = it.animatedValue as Float }
            start()
        }

        val r = Runnable { dismiss() }
        dismissRunnable = r
        postDelayed(r, durationMs)
    }

    fun dismiss() {
        cancelTimers()
        onActionCallback = null
        if (visibility != VISIBLE) return
        animate().cancel()
        animate()
            .alpha(0f)
            .translationY(context.dpF(18f))
            .setDuration(150L)
            .withEndAction { visibility = GONE }
            .start()
    }

    private fun cancelTimers() {
        progressAnim?.cancel()
        progressAnim = null
        dismissRunnable?.let { removeCallbacks(it) }
        dismissRunnable = null
    }
}
