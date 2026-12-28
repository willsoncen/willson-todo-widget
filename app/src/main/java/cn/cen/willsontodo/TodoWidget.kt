package cn.cen.willsontodo

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider as GlanceColorProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

private val taskIdKey = ActionParameters.Key<String>("task_id")
private val quickAddKey = ActionParameters.Key<Boolean>("open_quick_add")

class TodoWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TodoWidget()
}

class CompleteTaskAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val id = parameters[taskIdKey] ?: return
        withContext(Dispatchers.IO) {
            try { TodoApi.complete(context, id) } catch (e: Exception) { /* 下次刷新对账 */ }
        }
        TodoWidget().update(context, glanceId)
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        TodoWidget().update(context, glanceId)
    }
}

/**
 * 小组件配色与 App 本体 TodoTheme 同源（Todoist 白底 / 深灰底 + 红色点缀），
 * 明暗跟随 App 内的主题设置（跟随系统/浅色/深色），而不是写死一种底色。
 */
private data class WidgetPalette(
    val isDark: Boolean,
    val bg: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val divider: Color,
    val accent: Color,
    val overdue: Color,
    val todayGreen: Color,
    val lifeColor: Color,
    val workColor: Color,
    val learningColor: Color
)

private val WIDGET_LIGHT = WidgetPalette(
    isDark = false,
    bg = Color(0xFFFFFFFF),
    textPrimary = Color(0xFF202020),
    textSecondary = Color(0xFF666666),
    textMuted = Color(0xFF9A9A9A),
    divider = Color(0xFFECEBE9),
    accent = Color(0xFFDC4C3E),
    overdue = Color(0xFFD1453B),
    todayGreen = Color(0xFF058527),
    lifeColor = Color(0xFF15803D),
    workColor = Color(0xFF246FE0),
    learningColor = Color(0xFF7C3AED)
)

private val WIDGET_DARK = WidgetPalette(
    isDark = true,
    bg = Color(0xFF1E1E1E),
    textPrimary = Color(0xFFF0F0F0),
    textSecondary = Color(0xFFA3A3A8),
    textMuted = Color(0xFF737378),
    divider = Color(0xFF333335),
    accent = Color(0xFFDE4C4A),
    overdue = Color(0xFFFF7066),
    todayGreen = Color(0xFF30C45A),
    lifeColor = Color(0xFF34D399),
    workColor = Color(0xFF5C9EFF),
    learningColor = Color(0xFFB182FF)
)

class TodoWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val palette = if (TodoTheme.isDarkActive(context)) WIDGET_DARK else WIDGET_LIGHT
        val state: WidgetState = withContext(Dispatchers.IO) {
            when {
                SecureStore.token(context) == null -> WidgetState.LoggedOut
                else -> try {
                    // 逾期在前、同日高优先级在前，与 App 今日页的阅读顺序一致
                    val tasks = TodoApi.todayTasks(context).sortedWith(
                        compareBy<TodoTask> { it.due }
                            .thenBy {
                                when (it.priority) {
                                    "high" -> 0
                                    "low" -> 2
                                    else -> 1
                                }
                            }
                    )
                    WidgetState.Loaded(tasks)
                } catch (e: AuthExpiredException) {
                    WidgetState.LoggedOut
                } catch (e: Exception) {
                    WidgetState.Error(e.message ?: "加载失败")
                }
            }
        }
        provideContent { WidgetContent(state, palette) }
    }
}

private sealed interface WidgetState {
    data object LoggedOut : WidgetState
    data class Loaded(val tasks: List<TodoTask>) : WidgetState
    data class Error(val message: String) : WidgetState
}

@Composable
private fun WidgetContent(state: WidgetState, p: WidgetPalette) {
    val today = LocalDate.now()
    val tasks = (state as? WidgetState.Loaded)?.tasks.orEmpty()
    val overdueCount = tasks.count { it.due < today.toString() }

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceColorProvider(p.bg))
            .cornerRadius(24.dp)
            .padding(top = 16.dp, bottom = 6.dp)
    ) {
        // ---- 头部：今日 + 日期/计数，右侧刷新与红色圆形添加钮（Todoist 标志） ----
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    "今日",
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceColorProvider(p.textPrimary),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                Spacer(GlanceModifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${today.monthValue}月${today.dayOfMonth}日 · ${TodoDates.weekdayShort(today)}",
                        maxLines = 1,
                        style = TextStyle(
                            color = GlanceColorProvider(p.textSecondary),
                            fontSize = 12.sp
                        )
                    )
                    if (state is WidgetState.Loaded && tasks.isNotEmpty()) {
                        Text(
                            " · 共 ${tasks.size} 项",
                            maxLines = 1,
                            style = TextStyle(
                                color = GlanceColorProvider(p.textSecondary),
                                fontSize = 12.sp
                            )
                        )
                    }
                    if (overdueCount > 0) {
                        Text(
                            " · $overdueCount 项逾期",
                            maxLines = 1,
                            style = TextStyle(
                                color = GlanceColorProvider(p.overdue),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        )
                    }
                }
            }
            Box(
                modifier = GlanceModifier
                    .size(34.dp)
                    .cornerRadius(17.dp)
                    .clickable(actionRunCallback<RefreshAction>()),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    provider = ImageProvider(
                        if (p.isDark) R.drawable.ic_widget_refresh_dark
                        else R.drawable.ic_widget_refresh_light
                    ),
                    contentDescription = "刷新",
                    modifier = GlanceModifier.size(19.dp)
                )
            }
            Spacer(GlanceModifier.width(2.dp))
            Box(
                modifier = GlanceModifier
                    .size(34.dp)
                    .cornerRadius(17.dp)
                    .background(GlanceColorProvider(p.accent))
                    .clickable(
                        actionStartActivity<MainActivity>(
                            actionParametersOf(quickAddKey to true)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_add),
                    contentDescription = "添加任务",
                    modifier = GlanceModifier.size(18.dp)
                )
            }
        }

        Spacer(GlanceModifier.height(12.dp))
        Row(modifier = GlanceModifier.fillMaxWidth()) {
            Spacer(GlanceModifier.width(18.dp))
            Box(
                modifier = GlanceModifier
                    .defaultWeight()
                    .height(1.dp)
                    .background(GlanceColorProvider(p.divider))
            ) {}
            Spacer(GlanceModifier.width(18.dp))
        }

        // ---- 主体 ----
        when (state) {
            is WidgetState.LoggedOut -> CenterMessage(p) {
                Text(
                    "登录后查看今日待办",
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceColorProvider(p.textPrimary),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
                Spacer(GlanceModifier.height(6.dp))
                Text(
                    "与 App 同一份数据，点圆圈即可完成",
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceColorProvider(p.textMuted),
                        fontSize = 12.sp
                    )
                )
                Spacer(GlanceModifier.height(14.dp))
                Box(
                    modifier = GlanceModifier
                        .cornerRadius(18.dp)
                        .background(GlanceColorProvider(p.accent))
                        .clickable(actionStartActivity<MainActivity>())
                        .padding(horizontal = 20.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "打开 App 登录",
                        maxLines = 1,
                        style = TextStyle(
                            color = GlanceColorProvider(Color.White),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    )
                }
            }

            is WidgetState.Error -> CenterMessage(p) {
                Text(
                    "暂时加载不了",
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceColorProvider(p.textPrimary),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
                Spacer(GlanceModifier.height(6.dp))
                Text(
                    "检查网络后点此重试",
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceColorProvider(p.accent),
                        fontSize = 13.sp
                    ),
                    modifier = GlanceModifier
                        .clickable(actionRunCallback<RefreshAction>())
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }

            is WidgetState.Loaded -> {
                if (tasks.isEmpty()) {
                    CenterMessage(p) {
                        Image(
                            provider = ImageProvider(
                                if (p.isDark) R.drawable.ic_widget_done_dark
                                else R.drawable.ic_widget_done_light
                            ),
                            contentDescription = null,
                            modifier = GlanceModifier.size(40.dp)
                        )
                        Spacer(GlanceModifier.height(10.dp))
                        Text(
                            "今天的事都做完了",
                            maxLines = 1,
                            style = TextStyle(
                                color = GlanceColorProvider(p.textPrimary),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                        )
                        Spacer(GlanceModifier.height(4.dp))
                        Text(
                            "享受这一刻，或点右上角添加新任务",
                            maxLines = 1,
                            style = TextStyle(
                                color = GlanceColorProvider(p.textMuted),
                                fontSize = 12.sp
                            )
                        )
                    }
                } else {
                    LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                        items(tasks, itemId = { it.id.hashCode().toLong() }) { task ->
                            TaskRow(task, today, p)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CenterMessage(p: WidgetPalette, content: @Composable () -> Unit) {
    Box(
        modifier = GlanceModifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            content()
        }
    }
}

/**
 * Todoist 式扁平任务行：无卡片底色、发丝分隔线对齐标题，
 * 左侧圆形勾选圈（颜色随优先级/逾期，与 App 内一致）点按完成，
 * 点标题区打开 App，避免误触整行完成。
 */
@Composable
private fun TaskRow(task: TodoTask, today: LocalDate, p: WidgetPalette) {
    val isOverdue = task.due.isNotEmpty() && task.due < today.toString()
    val circleRes = when {
        task.priority == "high" ->
            if (p.isDark) R.drawable.ic_widget_circle_high_dark
            else R.drawable.ic_widget_circle_high_light
        task.priority == "low" ->
            if (p.isDark) R.drawable.ic_widget_circle_low_dark
            else R.drawable.ic_widget_circle_low_light
        isOverdue ->
            if (p.isDark) R.drawable.ic_widget_circle_overdue_dark
            else R.drawable.ic_widget_circle_overdue_light
        else -> R.drawable.ic_widget_circle_default
    }
    val dueLabel = if (isOverdue) {
        "逾期 · ${TodoDates.formatTaskDueMeta(task.due, today)}"
    } else {
        "今天"
    }
    val dueColor = if (isOverdue) p.overdue else p.todayGreen
    val domainKey = task.normalizedDomain()
    val domainLabel = when (domainKey) {
        "life" -> "生活"
        "work" -> "工作"
        "learning" -> "学习"
        else -> ""
    }
    val domainColor = when (domainKey) {
        "life" -> p.lifeColor
        "work" -> p.workColor
        "learning" -> p.learningColor
        else -> p.textMuted
    }
    val remindLabel = ReminderScheduler.formatRemindLabel(task.remindAt)
    val repeatLabel = ReminderScheduler.repeatLabel(task.normalizedRepeat)

    Column(modifier = GlanceModifier.fillMaxWidth()) {
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 18.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = GlanceModifier
                    .size(36.dp)
                    .cornerRadius(18.dp)
                    .clickable(
                        actionRunCallback<CompleteTaskAction>(
                            actionParametersOf(taskIdKey to task.id)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    provider = ImageProvider(circleRes),
                    contentDescription = "完成任务",
                    modifier = GlanceModifier.size(22.dp)
                )
            }
            Spacer(GlanceModifier.width(2.dp))
            Column(
                modifier = GlanceModifier
                    .defaultWeight()
                    .clickable(actionStartActivity<MainActivity>())
                    .padding(top = 1.dp, bottom = 1.dp)
            ) {
                Text(
                    task.title,
                    maxLines = 2,
                    style = TextStyle(
                        color = GlanceColorProvider(p.textPrimary),
                        fontSize = 15.sp
                    )
                )
                Spacer(GlanceModifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        dueLabel,
                        maxLines = 1,
                        style = TextStyle(
                            color = GlanceColorProvider(dueColor),
                            fontSize = 12.sp
                        )
                    )
                    if (domainLabel.isNotEmpty()) {
                        Spacer(GlanceModifier.width(10.dp))
                        Box(
                            modifier = GlanceModifier
                                .size(7.dp)
                                .cornerRadius(4.dp)
                                .background(GlanceColorProvider(domainColor))
                        ) {}
                        Spacer(GlanceModifier.width(4.dp))
                        Text(
                            domainLabel,
                            maxLines = 1,
                            style = TextStyle(
                                color = GlanceColorProvider(p.textSecondary),
                                fontSize = 12.sp
                            )
                        )
                    }
                    if (remindLabel.isNotEmpty()) {
                        Spacer(GlanceModifier.width(10.dp))
                        Text(
                            "提醒 $remindLabel",
                            maxLines = 1,
                            style = TextStyle(
                                color = GlanceColorProvider(p.textMuted),
                                fontSize = 12.sp
                            )
                        )
                    }
                    if (repeatLabel.isNotEmpty()) {
                        Spacer(GlanceModifier.width(10.dp))
                        Text(
                            repeatLabel,
                            maxLines = 1,
                            style = TextStyle(
                                color = GlanceColorProvider(p.textMuted),
                                fontSize = 12.sp
                            )
                        )
                    }
                }
            }
        }
        // 发丝分隔线与标题左对齐（10 + 36 + 2 = 48dp）
        Row(modifier = GlanceModifier.fillMaxWidth()) {
            Spacer(GlanceModifier.width(48.dp))
            Box(
                modifier = GlanceModifier
                    .defaultWeight()
                    .height(1.dp)
                    .background(GlanceColorProvider(p.divider))
            ) {}
            Spacer(GlanceModifier.width(18.dp))
        }
    }
}
