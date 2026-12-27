package cn.cen.willsontodo

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : Activity() {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private var refreshJob: Job? = null
    private var loginPollJob: Job? = null
    private var pollingLoginId: String? = null
    private val pollWakeup = Channel<Unit>(Channel.CONFLATED)
    private var isActivityStarted = false
    private var startingLogin = false
    private var deviceLoginInProgress = false
    private var lastLoginError: String? = null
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
    // redeem 授权进行中标记：同一时刻只处理一个，防弹窗堆叠/重复签名
    private var redeemInProgress = false
    // Keyguard 回落认证（API 26/27 或无生物识别硬件）等待结果时的回调
    private var pendingAuthSuccess: (() -> Unit)? = null
    private var pendingAuthAbort: ((String) -> Unit)? = null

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
        checkUpdate(manual = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent); handleRedeemIntent(intent)
    }

    /**
     * 浏览器 Deep Link redeem 授权。严禁静默签名：严格校验链接 →
     * 拉服务端发起方信息 → 弹窗展示来源并经用户确认 → 指纹/锁屏认证
     * 通过后才用设备私钥签名。任意网页都能触发此链接，故每一步都不可省。
     */
    private fun handleRedeemIntent(intent: Intent?) {
        val data = intent?.data ?: return // 普通启动，无链接
        // 先消费掉链接：旋转重建/重复投递都不会重放同一 nonce
        intent.data = null
        val nonce = data.getQueryParameter("nonce")
        val valid = intent.action == Intent.ACTION_VIEW &&
            data.scheme == "willsontodo" &&
            data.host == "auth" &&
            data.path == "/redeem" &&
            nonce != null && NONCE_REGEX.matches(nonce)
        if (!valid || nonce == null) {
            status.text = "已忽略无效的设备认证链接"
            return
        }
        if (redeemInProgress) {
            toast("已有一个待确认的认证请求，先处理完它")
            return
        }
        val devId = DeviceKey.deviceId(this)
        if (devId == null) { status.text = "本机未登记设备，先登录并登记本机"; return }
        redeemInProgress = true
        status.text = "收到浏览器登录授权请求，正在核对请求来源…"
        scope.launch {
            // 接口未就绪/网络失败时 info=null：弹窗照常弹，但明确警告来源未知
            val info = try {
                withContext(Dispatchers.IO) { TodoApi.redeemInfo(nonce) }
            } catch (e: Exception) { null }
            if (isFinishing || isDestroyed) { redeemInProgress = false; return@launch }
            showRedeemConfirmDialog(devId, nonce, info)
        }
    }

    private fun showRedeemConfirmDialog(devId: String, nonce: String, info: TodoApi.RedeemInfo?) {
        val msg = StringBuilder()
        msg.append("有浏览器请求用本机设备密钥登录，批准后它将获得长期登录态。\n")
        if (info == null) {
            msg.append("\n⚠ 无法获取请求来源（服务端信息接口未就绪或网络失败），来源未知。")
            msg.append("\n不是你本人刚刚在浏览器发起的登录，就点「取消」。")
        } else {
            msg.append("\n请求浏览器：${info.ua.ifBlank { "未知" }}")
            msg.append("\n请求 IP：${info.ip.ifBlank { "未知" }}")
            when (info.stranger) {
                true -> msg.append("\n⚠ 陌生网络：该 IP 不是你的常用网络，务必确认是你本人操作。")
                false -> msg.append("\n网络：常用网络")
                null -> msg.append("\n⚠ 无法判断是否为常用网络。")
            }
            if (info.code.isNotBlank()) {
                msg.append("\n确认码：${info.code}（与浏览器页面上显示的一致才批准）")
            }
            msg.append("\n\n不是你本人刚刚发起的登录，就点「取消」。")
        }
        AlertDialog.Builder(this)
            .setTitle("授权浏览器登录？")
            .setMessage(msg.toString())
            .setCancelable(false)
            .setNegativeButton("取消") { _, _ ->
                redeemInProgress = false
                status.text = "已取消浏览器登录授权，未签名"
            }
            .setPositiveButton("确认授权") { _, _ ->
                authenticateUser(
                    onSuccess = { signRedeem(devId, nonce) },
                    onAbort = { reason ->
                        redeemInProgress = false
                        status.text = reason
                    }
                )
            }
            .show()
    }

    private fun signRedeem(devId: String, nonce: String) {
        status.text = "认证通过，正在用本机安全芯片认证浏览器…"
        scope.launch {
            try {
                withContext(Dispatchers.IO) { TodoApi.redeemBrowser(devId, nonce) }
                status.text = "✅ 已认证，回到浏览器即可进入"
            } catch (e: Exception) {
                status.text = "设备认证失败：${e.message}"
            } finally {
                redeemInProgress = false
            }
        }
    }

    /**
     * 用户认证门：API 28+ 用 framework BiometricPrompt（强生物识别或锁屏凭据），
     * API 26/27 或无生物识别硬件时回落 Keyguard 锁屏确认。无锁屏直接拒绝——
     * redeem 签发的是长期登录态，不允许无任何认证就签名。
     * 不引入 androidx.biometric：它要求 FragmentActivity，本 App 是普通 Activity，
     * 且 framework API 已足够，少一个依赖少一份供应链面。
     */
    @SuppressLint("NewApi")
    private fun authenticateUser(onSuccess: () -> Unit, onAbort: (String) -> Unit) {
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!keyguard.isDeviceSecure) {
            onAbort("本机未设置锁屏（指纹/PIN/图案），拒绝签名。请先设置锁屏再重试。")
            return
        }
        if (Build.VERSION.SDK_INT < 28) {
            confirmViaKeyguard(keyguard, onSuccess, onAbort)
            return
        }
        val prompt = BiometricPrompt.Builder(this)
            .setTitle("确认授权浏览器登录")
            .setSubtitle("验证指纹或锁屏凭据后，才会用设备密钥签名")
            .apply {
                if (Build.VERSION.SDK_INT >= 30) {
                    setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_STRONG or
                            BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    )
                } else {
                    @Suppress("DEPRECATION")
                    setDeviceCredentialAllowed(true)
                }
            }
            .build()
        prompt.authenticate(
            CancellationSignal(), mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    // 无硬件/未录入/锁死等：回落锁屏凭据确认；用户主动取消则直接中止
                    if (errorCode in BIOMETRIC_FALLBACK_ERRORS) {
                        confirmViaKeyguard(keyguard, onSuccess, onAbort)
                    } else {
                        onAbort("已取消认证，未签名")
                    }
                }
                // onAuthenticationFailed：单次识别失败，系统弹窗仍在，等用户重试，不处理
            }
        )
    }

    private fun confirmViaKeyguard(
        keyguard: KeyguardManager,
        onSuccess: () -> Unit,
        onAbort: (String) -> Unit
    ) {
        val intent = keyguard.createConfirmDeviceCredentialIntent(
            "确认授权浏览器登录", "输入锁屏凭据后，才会用设备密钥签名"
        )
        if (intent == null) {
            onAbort("本机未设置锁屏凭据，拒绝签名")
            return
        }
        pendingAuthSuccess = onSuccess
        pendingAuthAbort = onAbort
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_CONFIRM_CREDENTIAL)
    }

    @Deprecated("framework Keyguard 回落用")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CONFIRM_CREDENTIAL) return
        val onSuccess = pendingAuthSuccess
        val onAbort = pendingAuthAbort
        pendingAuthSuccess = null
        pendingAuthAbort = null
        if (resultCode == RESULT_OK) onSuccess?.invoke()
        else onAbort?.invoke("已取消认证，未签名")
    }

    private companion object {
        val NONCE_REGEX = Regex("^[A-Za-z0-9_-]{20,64}$")
        const val REQ_CONFIRM_CREDENTIAL = 4101
        // BiometricPrompt 错误码中可回落锁屏确认的：HW_UNAVAILABLE=1、
        // LOCKOUT=7、LOCKOUT_PERMANENT=9、NO_BIOMETRICS=11、HW_NOT_PRESENT=12
        val BIOMETRIC_FALLBACK_ERRORS = setOf(1, 7, 9, 11, 12)
    }
    override fun onStart() {
        super.onStart()
        isActivityStarted = true
    }

    override fun onStop() {
        isActivityStarted = false
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        job.cancel()
        pollWakeup.close()
    }

    override fun onResume() {
        super.onResume()
        isActivityStarted = true
        syncStateOnResume()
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

    private fun syncStateOnResume() {
        if (SecureStore.token(this) != null) {
            lastLoginError = null
            if (SecureStore.pendingLogin(this) != null) {
                SecureStore.clearPendingLogin(this)
            }
            if (redeemInProgress) {
                updateDeviceUi()
            } else {
                refresh()
            }
            return
        }
        if (startingLogin || deviceLoginInProgress || redeemInProgress) {
            updateDeviceUi()
            return
        }
        val pendingLogin = SecureStore.pendingLogin(this)
        if (pendingLogin != null) {
            if (pendingLogin.expiresAtMs > 0L && System.currentTimeMillis() > pendingLogin.expiresAtMs + 30_000L) {
                SecureStore.clearPendingLogin(this, pendingLogin.id)
            } else {
                resumeLoginPolling(pendingLogin, immediate = true)
                return
            }
        }
        if (lastLoginError != null) {
            updateDeviceUi()
            loginBtn.visibility = View.VISIBLE
            loginBtn.isEnabled = true
            loginBtn.text = "手机确认登录"
            status.text = lastLoginError
            listBox.removeAllViews()
            return
        }
        refresh()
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
            loginBtn.isEnabled = true
            loginBtn.text = "手机确认登录"
            listBox.removeAllViews()
            return
        }
        loginBtn.visibility = View.GONE
        status.text = "加载中…"
        refreshJob?.cancel()
        refreshJob = scope.launch {
            try {
                val tasks = withContext(Dispatchers.IO) { TodoApi.todayTasks(this@MainActivity) }
                status.text = if (tasks.isEmpty()) "今天没有待办" else "今日 ${tasks.size} 条，点一条即完成"
                render(tasks)
                updateWidgets()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthExpiredException) {
                if (SecureStore.token(this@MainActivity) != null) {
                    refresh()
                    return@launch
                }
                status.text = "登录已过期，请重新登录"
                loginBtn.visibility = View.VISIBLE
                loginBtn.isEnabled = true
                loginBtn.text = "手机确认登录"
                listBox.removeAllViews()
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

    private fun formatPendingStatus(req: TodoApi.LoginRequest, retrying: Boolean = false): String {
        val remainSec = ((req.expiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
        return if (retrying) {
            "确认码 ${req.code}\n网络波动，正在自动重试检查登录状态（剩余 ${remainSec} 秒）…"
        } else {
            "确认码 ${req.code}\n已推送确认链接到微信/Telegram，核对确认码一致后点确认（剩余 ${remainSec} 秒）。"
        }
    }

    private fun startLogin() {
        if (startingLogin || loginPollJob?.isActive == true) return
        val existing = SecureStore.pendingLogin(this)
        if (existing != null && (existing.expiresAtMs <= 0L || System.currentTimeMillis() < existing.expiresAtMs)) {
            resumeLoginPolling(existing, immediate = true)
            return
        }
        startingLogin = true
        lastLoginError = null
        loginBtn.isEnabled = false
        loginBtn.text = "发起登录中…"
        status.text = "正在发起登录…"
        scope.launch {
            try {
                val req = withContext(Dispatchers.IO) { TodoApi.startAndSaveLogin(applicationContext) }
                startingLogin = false
                resumeLoginPolling(req, immediate = false)
            } catch (e: CancellationException) {
                startingLogin = false
                throw e
            } catch (e: Exception) {
                startingLogin = false
                lastLoginError = "登录失败：${e.message}"
                status.text = lastLoginError
                loginBtn.isEnabled = true
                loginBtn.text = "手机确认登录"
            }
        }
    }

    private fun resumeLoginPolling(req: TodoApi.LoginRequest, immediate: Boolean) {
        lastLoginError = null
        updateDeviceUi()
        loginBtn.visibility = View.VISIBLE
        loginBtn.isEnabled = false
        loginBtn.text = "等待确认中…"
        status.text = if (immediate) {
            "确认码 ${req.code}\n正在检查登录确认状态…"
        } else {
            formatPendingStatus(req)
        }
        if (loginPollJob?.isActive == true && pollingLoginId == req.id) {
            if (immediate) pollWakeup.trySend(Unit)
            return
        }
        loginPollJob?.cancel()
        pollingLoginId = req.id
        loginPollJob = scope.launch {
            var firstRound = true
            try {
                while (true) {
                    if (!isActivityStarted) {
                        // 切到微信等后台时暂停发起新请求，防后台断网/冻结打断或消耗一次性 qr/status；
                        // 回到 App 时 onResume 立刻唤醒并 0 延迟查询。
                        pollWakeup.receive()
                        if (!isActivityStarted) continue
                    }
                    while (pollWakeup.tryReceive().isSuccess) {}

                    if (firstRound && !immediate) {
                        firstRound = false
                        withTimeoutOrNull(2000L) { pollWakeup.receive() }
                        if (!isActivityStarted) continue
                        while (pollWakeup.tryReceive().isSuccess) {}
                    } else {
                        firstRound = false
                    }

                    if (SecureStore.token(this@MainActivity) != null) {
                        SecureStore.clearPendingLogin(this@MainActivity)
                        lastLoginError = null
                        toast("登录成功")
                        refresh()
                        return@launch
                    }

                    val result = try {
                        withContext(Dispatchers.IO) {
                            TodoApi.pollAndSaveLogin(applicationContext, req)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IllegalStateException) {
                        SecureStore.clearPendingLogin(this@MainActivity, req.id)
                        lastLoginError = "登录失败：${e.message}"
                        status.text = lastLoginError
                        return@launch
                    } catch (e: Exception) {
                        val now = System.currentTimeMillis()
                        if (req.expiresAtMs > 0L && now >= req.expiresAtMs + 15_000L) {
                            SecureStore.clearPendingLogin(this@MainActivity, req.id)
                            lastLoginError = "登录失败：${e.message ?: "网络异常，请重新发起"}"
                            status.text = lastLoginError
                            return@launch
                        }
                        if (isActivityStarted) {
                            status.text = formatPendingStatus(req, retrying = true)
                        }
                        withTimeoutOrNull(2000L) { pollWakeup.receive() }
                        continue
                    }

                    when (result) {
                        is TodoApi.PollResult.Approved,
                        TodoApi.PollResult.AlreadyLoggedIn -> {
                            lastLoginError = null
                            toast("登录成功")
                            refresh()
                            return@launch
                        }
                        TodoApi.PollResult.Expired -> {
                            SecureStore.clearPendingLogin(this@MainActivity, req.id)
                            lastLoginError = "登录请求已过期，请重新发起"
                            status.text = lastLoginError
                            return@launch
                        }
                        TodoApi.PollResult.Pending -> {
                            val now = System.currentTimeMillis()
                            if (req.expiresAtMs > 0L && now >= req.expiresAtMs + 15_000L) {
                                SecureStore.clearPendingLogin(this@MainActivity, req.id)
                                lastLoginError = "等待确认超时，请重新发起"
                                status.text = lastLoginError
                                return@launch
                            }
                            if (isActivityStarted) {
                                status.text = formatPendingStatus(req)
                            }
                            withTimeoutOrNull(2000L) { pollWakeup.receive() }
                        }
                    }
                }
            } finally {
                if (pollingLoginId == req.id) {
                    loginPollJob = null
                    pollingLoginId = null
                    loginBtn.isEnabled = true
                    loginBtn.text = "手机确认登录"
                    updateDeviceUi()
                }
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
        if (deviceLoginInProgress) return
        deviceLoginInProgress = true
        lastLoginError = null
        deviceLoginBtn.isEnabled = false
        status.text = "正在使用设备私钥签名登录…"
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val token = TodoApi.deviceLogin(devId)
                    SecureStore.saveTokenAndClearPending(applicationContext, token)
                }
                loginPollJob?.cancel()
                toast("设备签名登录成功")
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastLoginError = "设备签名登录失败：${e.message}"
                status.text = lastLoginError
            } finally {
                deviceLoginInProgress = false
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
