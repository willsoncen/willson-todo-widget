package cn.cen.willsontodo

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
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
    private val job = Job()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private lateinit var status: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var input: EditText
    private lateinit var loginBtn: Button
    private lateinit var deviceLoginBtn: Button
    private lateinit var deviceInfo: TextView
    private lateinit var deviceNameInput: EditText
    private lateinit var registerDeviceBtn: Button
    private lateinit var registerRow: LinearLayout
    private lateinit var approveRow: LinearLayout
    private lateinit var approveCodeInput: EditText
    private lateinit var approveBtn: Button
    private lateinit var updateBtn: Button
    private lateinit var versionInfo: TextView
    private var checkingUpdate = false
    private var downloadingUpdate = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val halfPad = pad / 2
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
            setPadding(0, halfPad, 0, halfPad)
        }
        root.addView(status)
        val updateRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        versionInfo = TextView(this).apply {
            text = "版本 ${AppUpdater.currentVersionName(this@MainActivity)}" +
                " (v${AppUpdater.currentVersionCode(this@MainActivity)})"
            textSize = 13f
            setTextColor(Color.parseColor("#80868B"))
            gravity = Gravity.CENTER_VERTICAL
        }
        updateRow.addView(versionInfo, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        updateBtn = Button(this).apply {
            text = "检查更新"
            setOnClickListener { checkUpdate(manual = true) }
        }
        updateRow.addView(updateBtn)
        root.addView(updateRow)
        loginBtn = Button(this).apply {
            text = "手机确认登录"
            setOnClickListener { startLogin() }
        }
        root.addView(loginBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        deviceLoginBtn = Button(this).apply {
            text = "设备签名登录"
            setOnClickListener { startDeviceLogin() }
        }
        root.addView(deviceLoginBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // 设备身份卡片：登记可信设备 & 签名批准浏览器登录
        val deviceCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1B1E26"))
            setPadding(pad * 3 / 4, halfPad, pad * 3 / 4, halfPad)
        }
        deviceInfo = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#9AA0A6"))
        }
        deviceCard.addView(deviceInfo)

        registerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        deviceNameInput = EditText(this).apply {
            hint = "设备名称"
            setText(DeviceKey.deviceName(this@MainActivity) ?: Build.MODEL)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#80868B"))
            inputType = InputType.TYPE_CLASS_TEXT
            filters = arrayOf(InputFilter.LengthFilter(40))
        }
        registerRow.addView(deviceNameInput, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        registerDeviceBtn = Button(this).apply {
            text = "登记本机为可信设备"
            setOnClickListener { registerCurrentDevice() }
        }
        registerRow.addView(registerDeviceBtn)
        deviceCard.addView(registerRow)

        approveRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        approveCodeInput = EditText(this).apply {
            hint = "浏览器 6 位确认码"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#80868B"))
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(6))
        }
        approveRow.addView(approveCodeInput, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        approveBtn = Button(this).apply {
            text = "签名批准浏览器登录"
            setOnClickListener { approveBrowser() }
        }
        approveRow.addView(approveBtn)
        deviceCard.addView(approveRow)

        root.addView(deviceCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = halfPad
            bottomMargin = halfPad
        })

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
        updateDeviceUi()
        handleRedeemIntent(intent)
        refresh()
        checkUpdate(manual = false)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent); setIntent(intent); handleRedeemIntent(intent)
    }
    private fun handleRedeemIntent(intent: android.content.Intent?) {
        val nonce = intent?.data?.getQueryParameter("nonce") ?: return
        val devId = DeviceKey.deviceId(this)
        if (devId == null) { status.text = "本机未登记设备，先登录并登记本机"; return }
        status.text = "正在用本机安全芯片认证浏览器…"
        scope.launch {
            try {
                withContext(Dispatchers.IO) { TodoApi.redeemBrowser(devId, nonce) }
                status.text = "✅ 已认证，回到浏览器即可进入"
            } catch (e: Exception) { status.text = "设备认证失败：${e.message}" }
        }
    }
    override fun onDestroy() {
        super.onDestroy()
        job.cancel()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // 从「安装未知应用」授权页回来：已下载好的新版直接拉起安装
        val pending = getSharedPreferences("update", MODE_PRIVATE)
            .getString("pending_apk", null)
        if (pending != null && AppUpdater.canInstall(this)) {
            val f = java.io.File(pending)
            getSharedPreferences("update", MODE_PRIVATE).edit()
                .remove("pending_apk").apply()
            if (f.exists()) {
                try { AppUpdater.install(this, f) }
                catch (e: Exception) { toast("拉起安装失败：${e.message}") }
            }
        }
    }

    // ---- App 内自更新（GitHub Releases）----
    private fun checkUpdate(manual: Boolean) {
        if (checkingUpdate || downloadingUpdate) return
        checkingUpdate = true
        if (manual) { updateBtn.isEnabled = false; updateBtn.text = "检查中…" }
        scope.launch {
            try {
                val info = withContext(Dispatchers.IO) { AppUpdater.checkLatest() }
                val current = AppUpdater.currentVersionCode(this@MainActivity)
                if (AppUpdater.isNewer(info.versionCode, current)) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("发现新版 ${info.tag}")
                        .setMessage("当前版本 v$current，新版 ${info.tag}。\n" +
                            "点「立即更新」在 App 内下载并覆盖安装，数据和登录保留。")
                        .setPositiveButton("立即更新") { _, _ -> downloadAndInstall(info) }
                        .setNegativeButton("稍后", null)
                        .show()
                } else if (manual) {
                    toast("已是最新版 v$current")
                }
            } catch (e: Exception) {
                if (manual) toast(e.message ?: "检查更新失败")
            } finally {
                checkingUpdate = false
                updateBtn.isEnabled = true
                updateBtn.text = "检查更新"
            }
        }
    }

    private fun downloadAndInstall(info: AppUpdater.ReleaseInfo) {
        if (downloadingUpdate) return
        downloadingUpdate = true
        updateBtn.isEnabled = false
        updateBtn.text = "下载中 0%"
        scope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    AppUpdater.download(this@MainActivity, info) { pct ->
                        runOnUiThread { updateBtn.text = "下载中 $pct%" }
                    }
                }
                if (AppUpdater.canInstall(this@MainActivity)) {
                    toast("下载完成，正在拉起安装")
                    AppUpdater.install(this@MainActivity, apk)
                } else {
                    // 首次自更新：先去系统设置授权一次，回来自动继续安装
                    getSharedPreferences("update", MODE_PRIVATE).edit()
                        .putString("pending_apk", apk.absolutePath).apply()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("首次更新需授权一次")
                        .setMessage("新版已下载好。点「去授权」，在系统设置里允许" +
                            "「Willson 待办」安装未知应用，返回 App 后会自动继续安装。" +
                            "授权一次后，以后更新不用再授权。")
                        .setPositiveButton("去授权") { _, _ ->
                            try { AppUpdater.openInstallPermissionSettings(this@MainActivity) }
                            catch (e: Exception) { toast("打开设置失败：${e.message}") }
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            } catch (e: Exception) {
                toast("更新失败：${e.message}")
            } finally {
                downloadingUpdate = false
                updateBtn.isEnabled = true
                updateBtn.text = "检查更新"
            }
        }
    }

    private fun updateDeviceUi() {
        val loggedIn = SecureStore.token(this) != null
        val devId = DeviceKey.deviceId(this)
        val devName = DeviceKey.deviceName(this)
        val fp = DeviceKey.fingerprint(this)?.take(8)
        deviceLoginBtn.visibility = if (!loggedIn && devId != null) View.VISIBLE else View.GONE
        deviceLoginBtn.text = if (!devName.isNullOrBlank()) "设备签名登录（$devName）" else "设备签名登录"
        registerRow.visibility = if (loggedIn) View.VISIBLE else View.GONE
        approveRow.visibility = if (devId != null) View.VISIBLE else View.GONE
        deviceInfo.text = when {
            devId != null -> "已登记可信设备：${devName ?: Build.MODEL}" + (if (!fp.isNullOrBlank()) " · 指纹 $fp" else "")
            loggedIn -> "本机尚未登记为可信设备（登记后可私钥签名重登及批准浏览器）"
            else -> "登录后可将本机登记为可信设备"
        }
    }

    private fun refresh() {
        updateDeviceUi()
        if (SecureStore.token(this) == null) {
            val hasDevice = DeviceKey.deviceId(this) != null
            status.text = if (hasDevice) {
                "未登录。可点「设备签名登录」直接重登，或走手机确认登录。"
            } else {
                "未登录。点下面按钮，微信/Telegram 会收到确认链接，核对确认码后批准。"
            }
            loginBtn.visibility = View.VISIBLE
            listBox.removeAllViews()
            return
        }
        loginBtn.visibility = View.GONE
        status.text = "加载中…"
        scope.launch {
            try {
                val tasks = withContext(Dispatchers.IO) { TodoApi.todayTasks(this@MainActivity) }
                status.text = if (tasks.isEmpty()) "今天没有待办" else "今日 ${tasks.size} 条，点一条即完成"
                render(tasks)
                updateWidgets()
            } catch (e: AuthExpiredException) {
                status.text = "登录已过期，请重新登录"
                loginBtn.visibility = View.VISIBLE
                updateDeviceUi()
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
                var attempts = 0
                while (attempts < 60) {
                    attempts++
                    delay(2000)
                    token = withContext(Dispatchers.IO) { TodoApi.pollLogin(req) }
                    if (token != null) break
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

    private fun registerCurrentDevice() {
        if (SecureStore.token(this) == null) { toast("请先登录"); return }
        val name = deviceNameInput.text.toString().trim().ifEmpty { Build.MODEL }
        registerDeviceBtn.isEnabled = false
        scope.launch {
            try {
                val reg = withContext(Dispatchers.IO) {
                    val pubB64 = DeviceKey.publicKeySpkiBase64()
                    TodoApi.registerDevice(this@MainActivity, name, pubB64)
                }
                DeviceKey.saveDevice(this@MainActivity, reg.deviceId, reg.name, reg.fingerprint)
                deviceNameInput.setText(reg.name)
                updateDeviceUi()
                toast("已登记设备「${reg.name}」")
            } catch (e: AuthExpiredException) {
                toast("登录已过期，请重新登录")
                refresh()
            } catch (e: Exception) {
                toast("登记失败：${e.message}")
            } finally {
                registerDeviceBtn.isEnabled = true
            }
        }
    }

    private fun startDeviceLogin() {
        val devId = DeviceKey.deviceId(this)
        if (devId.isNullOrBlank()) { toast("本机尚未登记"); return }
        deviceLoginBtn.isEnabled = false
        status.text = "正在使用设备私钥签名登录…"
        scope.launch {
            try {
                val token = withContext(Dispatchers.IO) { TodoApi.deviceLogin(devId) }
                SecureStore.saveToken(this@MainActivity, token)
                toast("设备签名登录成功")
                refresh()
            } catch (e: Exception) {
                status.text = "设备签名登录失败：${e.message}"
            } finally {
                deviceLoginBtn.isEnabled = true
            }
        }
    }

    private fun approveBrowser() {
        val devId = DeviceKey.deviceId(this)
        if (devId.isNullOrBlank()) { toast("请先登记本机为可信设备"); return }
        val code = approveCodeInput.text.toString().trim()
        if (!Regex("^\\d{6}$").matches(code)) { toast("请输入 6 位确认码"); return }
        approveBtn.isEnabled = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) { TodoApi.approveBrowserLogin(devId, code) }
                approveCodeInput.text.clear()
                toast("已签名批准浏览器登录")
            } catch (e: Exception) {
                toast("批准失败：${e.message}")
            } finally {
                approveBtn.isEnabled = true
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
