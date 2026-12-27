package cn.cen.willsontodo

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.glance.appwidget.GlanceAppWidgetManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : Activity() {
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private lateinit var status: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var input: EditText
    private lateinit var loginBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111318"))
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "Willson 待办"
            textSize = 24f
            setTextColor(Color.WHITE)
        })
        status = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#9AA0A6"))
            setPadding(0, pad / 2, 0, pad / 2)
        }
        root.addView(status)
        loginBtn = Button(this).apply {
            text = "手机确认登录"
            setOnClickListener { startLogin() }
        }
        root.addView(loginBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val addRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        input = EditText(this).apply {
            hint = "新建今日待办"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#80868B"))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        addRow.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addRow.addView(Button(this).apply {
            text = "添加"
            setOnClickListener { addTask() }
        })
        root.addView(addRow)

        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(listBox) },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(TextView(this).apply {
            text = "桌面长按 → 小组件 → Willson 待办，即可添加真桌面小组件"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#80868B"))
        })
        setContentView(root)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        if (SecureStore.token(this) == null) {
            status.text = "未登录。点下面按钮，微信/Telegram 会收到确认链接，核对确认码后批准。"
            loginBtn.visibility = android.view.View.VISIBLE
            listBox.removeAllViews()
            return
        }
        loginBtn.visibility = android.view.View.GONE
        status.text = "加载中…"
        scope.launch {
            try {
                val tasks = withContext(Dispatchers.IO) { TodoApi.todayTasks(this@MainActivity) }
                status.text = if (tasks.isEmpty()) "今天没有待办" else "今日 ${tasks.size} 条，点一条即完成"
                render(tasks)
                updateWidgets()
            } catch (e: AuthExpiredException) {
                status.text = "登录已过期，请重新登录"
                loginBtn.visibility = android.view.View.VISIBLE
            } catch (e: Exception) {
                status.text = "加载失败：${e.message}"
            }
        }
    }

    private fun render(tasks: List<TodoTask>) {
        listBox.removeAllViews()
        val pad = (12 * resources.displayMetrics.density).toInt()
        for (t in tasks) {
            listBox.addView(TextView(this).apply {
                text = "☐  ${t.title}" + if (t.due.isNotEmpty()) "\n     ${t.due}" else ""
                textSize = 16f
                setTextColor(Color.parseColor("#E8EAED"))
                setBackgroundColor(Color.parseColor("#1B1E26"))
                setPadding(pad, pad, pad, pad)
                setOnClickListener {
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { TodoApi.complete(this@MainActivity, t.id) }
                            refresh()
                        } catch (e: Exception) {
                            toast("完成失败：${e.message}")
                        }
                    }
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = pad / 2
            })
        }
    }

    private fun addTask() {
        val title = input.text.toString().trim()
        if (title.isEmpty()) return
        if (SecureStore.token(this) == null) { toast("先登录"); return }
        input.text.clear()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { TodoApi.addToday(this@MainActivity, title) }
                refresh()
            } catch (e: Exception) {
                toast("添加失败：${e.message}")
            }
        }
    }

    private fun startLogin() {
        loginBtn.isEnabled = false
        status.text = "正在发起登录…"
        scope.launch {
            try {
                val req = withContext(Dispatchers.IO) { TodoApi.startLogin() }
                status.text = "确认码 ${req.code}\n已推送确认链接到微信/Telegram，核对确认码一致后点确认（2 分钟内）。"
                var token: String? = null
                repeat(60) {
                    delay(2000)
                    token = withContext(Dispatchers.IO) { TodoApi.pollLogin(req) }
                    if (token != null) return@repeat
                }
                if (token == null) throw Exception("等待确认超时，请重新发起")
                SecureStore.saveToken(this@MainActivity, token!!)
                toast("登录成功")
                refresh()
            } catch (e: Exception) {
                status.text = "登录失败：${e.message}"
            } finally {
                loginBtn.isEnabled = true
            }
        }
    }

    private suspend fun updateWidgets() {
        try {
            val manager = GlanceAppWidgetManager(this)
            val ids = manager.getGlanceIds(TodoWidget::class.java)
            ids.forEach { TodoWidget().update(this, it) }
        } catch (e: Exception) { /* 无小组件时忽略 */ }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
