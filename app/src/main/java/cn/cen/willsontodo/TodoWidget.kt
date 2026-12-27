package cn.cen.willsontodo

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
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
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider as GlanceColorProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

private val taskIdKey = ActionParameters.Key<String>("task_id")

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

class TodoWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val state: WidgetState = withContext(Dispatchers.IO) {
            when {
                SecureStore.token(context) == null -> WidgetState.LoggedOut
                else -> try {
                    WidgetState.Loaded(TodoApi.todayTasks(context))
                } catch (e: AuthExpiredException) {
                    WidgetState.LoggedOut
                } catch (e: Exception) {
                    WidgetState.Error(e.message ?: "加载失败")
                }
            }
        }
        provideContent { WidgetContent(state) }
    }
}

private sealed interface WidgetState {
    data object LoggedOut : WidgetState
    data class Loaded(val tasks: List<TodoTask>) : WidgetState
    data class Error(val message: String) : WidgetState
}

@Composable
private fun WidgetContent(state: WidgetState) {
    val today = LocalDate.now().toString()
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ColorProvider(day = androidx.compose.ui.graphics.Color(0xFF111318), night = androidx.compose.ui.graphics.Color(0xFF111318)))
            .cornerRadius(20.dp)
            .padding(14.dp)
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "今日待办",
                style = TextStyle(
                    color = GlanceColorProvider(androidx.compose.ui.graphics.Color.White),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                ),
                modifier = GlanceModifier.defaultWeight()
            )
            Text(
                "⟳",
                style = TextStyle(
                    color = GlanceColorProvider(androidx.compose.ui.graphics.Color(0xFF9AA0A6)),
                    fontSize = 18.sp
                ),
                modifier = GlanceModifier
                    .clickable(actionRunCallback<RefreshAction>())
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            )
            Text(
                "＋",
                style = TextStyle(
                    color = GlanceColorProvider(androidx.compose.ui.graphics.Color(0xFF8AB4F8)),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                ),
                modifier = GlanceModifier
                    .clickable(actionStartActivity<MainActivity>())
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
        Spacer(GlanceModifier.height(8.dp))
        when (state) {
            is WidgetState.LoggedOut -> Box(
                modifier = GlanceModifier.fillMaxSize()
                    .clickable(actionStartActivity<MainActivity>()),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "点此登录",
                    style = TextStyle(
                        color = GlanceColorProvider(androidx.compose.ui.graphics.Color(0xFF8AB4F8)),
                        fontSize = 16.sp
                    )
                )
            }
            is WidgetState.Error -> Box(
                modifier = GlanceModifier.fillMaxSize()
                    .clickable(actionRunCallback<RefreshAction>()),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "加载失败，点此重试",
                    style = TextStyle(
                        color = GlanceColorProvider(androidx.compose.ui.graphics.Color(0xFFF5B14C)),
                        fontSize = 14.sp
                    )
                )
            }
            is WidgetState.Loaded -> {
                if (state.tasks.isEmpty()) {
                    Box(
                        modifier = GlanceModifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "今天没有待办 🎉",
                            style = TextStyle(
                                color = GlanceColorProvider(androidx.compose.ui.graphics.Color(0xFF9AA0A6)),
                                fontSize = 15.sp
                            )
                        )
                    }
                } else {
                    LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                        items(state.tasks, itemId = { it.id.hashCode().toLong() }) { task ->
                            Row(
                                modifier = GlanceModifier
                                    .fillMaxWidth()
                                    .cornerRadius(12.dp)
                                    .background(ColorProvider(day = androidx.compose.ui.graphics.Color(0xFF1B1E26), night = androidx.compose.ui.graphics.Color(0xFF1B1E26)))
                                    .clickable(
                                        actionRunCallback<CompleteTaskAction>(
                                            actionParametersOf(taskIdKey to task.id)
                                        )
                                    )
                                    .padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "☐",
                                    style = TextStyle(
                                        color = GlanceColorProvider(androidx.compose.ui.graphics.Color(0xFF8AB4F8)),
                                        fontSize = 19.sp
                                    )
                                )
                                Spacer(GlanceModifier.width(10.dp))
                                Column(modifier = GlanceModifier.defaultWeight()) {
                                    Text(
                                        task.title,
                                        maxLines = 2,
                                        style = TextStyle(
                                            color = GlanceColorProvider(androidx.compose.ui.graphics.Color(0xFFE8EAED)),
                                            fontSize = 15.sp
                                        )
                                    )
                                    if (task.due < today) {
                                        Text(
                                            "逾期 · ${task.due}",
                                            style = TextStyle(
                                                color = GlanceColorProvider(androidx.compose.ui.graphics.Color(0xFFF87171)),
                                                fontSize = 12.sp
                                            )
                                        )
                                    }
                                }
                            }
                            Spacer(GlanceModifier.height(7.dp))
                        }
                    }
                }
            }
        }
    }
}
