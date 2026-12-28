package cn.cen.willsontodo

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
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
import java.time.LocalDate

class MainActivity : Activity() {
    private enum class MainTab { TODAY, UPCOMING, INBOX, BROWSE }

    private sealed interface SubPage {
        data object None : SubPage
        data class Category(val domain: String) : SubPage
        data object AllOpen : SubPage
        data object Completed : SubPage
        data object Trash : SubPage
        data object Settings : SubPage
    }

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private var refreshJob: Job? = null
    private var loginPollJob: Job? = null
    private var pollingLoginId: String? = null
    private val pollWakeup = Channel<Unit>(Channel.CONFLATED)

    private var isActivityStarted = false
    private var startingLogin = false
    private var deviceLoginInProgress = false
    private var registeringDevice = false
    private var approvingBrowser = false
    private var checkingUpdate = false
    private var downloadingUpdate = false
    private var updateButtonText = "检查更新"
    private var loginStatusMessage: String? = null
    private var lastLoginError: String? = null
    private var lastLoadError: String? = null
    private var isLoadingTasks = false
    private var hasLoadedOnce = false

    // redeem 授权进行中标记：同一时刻只处理一个，防弹窗堆叠/重复签名
    private var redeemInProgress = false
    // Keyguard 回落认证（API 26/27 或无生物识别硬件）等待结果时的回调
    private var pendingAuthSuccess: (() -> Unit)? = null
    private var pendingAuthAbort: ((String) -> Unit)? = null

    // 导航与数据状态
    private var currentTab: MainTab = MainTab.TODAY
    private var subPage: SubPage = SubPage.None
    private var selectedUpcomingDate: String? = null // null = 全部即将到来
    private var tasksCache: List<TodoTask> = emptyList()
    private var trashCache: List<TodoTask> = emptyList()
    private var trashLoading = false
    private val completingIds = mutableSetOf<String>()
    private val pendingTaskJobs = mutableMapOf<String, Job>()

    private lateinit var palette: TodoPalette

    // 主界面骨架视图
    private lateinit var rootFrame: FrameLayout
    private lateinit var mainColumn: LinearLayout
    private lateinit var headerBar: LinearLayout
    private lateinit var headerBackBtn: FrameLayout
    private lateinit var headerBackIcon: ImageView
    private lateinit var headerTitleCol: LinearLayout
    private lateinit var headerTitle: TextView
    private lateinit var headerSubtitle: TextView
    private lateinit var headerRefreshBtn: FrameLayout
    private lateinit var headerRefreshIcon: ImageView
    private lateinit var headerSettingsBtn: FrameLayout
    private lateinit var headerSettingsIcon: ImageView
    private lateinit var headerSettingsDot: View
    private lateinit var headerDivider: View
    private lateinit var contentHost: FrameLayout
    private lateinit var pageScroll: ScrollView
    private lateinit var pageContainer: LinearLayout
    private lateinit var settingsPage: SettingsPageView
    private lateinit var bottomNavDivider: View
    private lateinit var bottomNavBar: LinearLayout
    private lateinit var fabBtn: FrameLayout
    private lateinit var fabIcon: ImageView
    private lateinit var snackbar: TodoSnackbar

    private lateinit var navTodayIcon: TodayNavIconView
    private lateinit var navTodayLabel: TextView
    private lateinit var navUpcomingIcon: ImageView
    private lateinit var navUpcomingLabel: TextView
    private lateinit var navInboxIcon: ImageView
    private lateinit var navInboxLabel: TextView
    private lateinit var navBrowseIcon: ImageView
    private lateinit var navBrowseLabel: TextView

    private var refreshSpinner: ObjectAnimator? = null
    private var redeemLoadingDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = TodoTheme.palette(this)
        buildRootUi()
        setContentView(rootFrame)
        applyPaletteToChrome()
        renderAll()
        handleRedeemIntent(intent)
        handleWidgetIntent(intent)
        requestNotificationPermissionIfNeeded()
        checkUpdate(manual = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleRedeemIntent(intent)
        handleWidgetIntent(intent)
    }

    /** 小组件右上角红色添加钮：切到今日页并直接打开速记新建。 */
    private fun handleWidgetIntent(intent: Intent?) {
        if (intent?.getBooleanExtra("open_quick_add", false) != true) return
        intent.removeExtra("open_quick_add")
        currentTab = MainTab.TODAY
        subPage = SubPage.None
        renderAll()
        rootFrame.post { openQuickAdd() }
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
        refreshSpinner?.cancel()
        dismissRedeemLoading()
        job.cancel()
        pollWakeup.close()
    }

    @Deprecated("framework back navigation")
    override fun onBackPressed() {
        when {
            subPage != SubPage.None -> {
                subPage = SubPage.None
                renderAll()
            }
            currentTab != MainTab.TODAY -> {
                currentTab = MainTab.TODAY
                renderAll()
            }
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityStarted = true
        // 跟随系统明暗变化时自动刷新主题
        val nextPalette = TodoTheme.palette(this)
        if (nextPalette.isDark != palette.isDark) {
            palette = nextPalette
            applyPaletteToChrome()
        }
        syncStateOnResume()
        // 从「安装未知应用」授权页回来：已下载好的新版直接拉起安装
        val pending = getSharedPreferences("update", MODE_PRIVATE)
            .getString("pending_apk", null)
        if (pending != null && AppUpdater.canInstall(this)) {
            val f = java.io.File(pending)
            getSharedPreferences("update", MODE_PRIVATE).edit()
                .remove("pending_apk").apply()
            if (f.exists()) {
                try {
                    AppUpdater.install(this, f)
                } catch (e: Exception) {
                    toast("拉起安装失败：${e.message}")
                }
            }
        }
    }

    // ---- 构建 Todoist 主界面骨架 ----
    private fun buildRootUi() {
        rootFrame = FrameLayout(this)

        mainColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 顶栏
        headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(14f), dp(12f), dp(10f))
        }

        headerBackBtn = FrameLayout(this).apply {
            visibility = View.GONE
            setOnClickListener {
                subPage = SubPage.None
                renderAll()
            }
        }
        headerBackIcon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        headerBackBtn.addView(
            headerBackIcon,
            FrameLayout.LayoutParams(dp(22f), dp(22f)).apply { gravity = Gravity.CENTER }
        )
        headerBar.addView(
            headerBackBtn,
            LinearLayout.LayoutParams(dp(38f), dp(38f)).apply { marginEnd = dp(6f) }
        )

        headerTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        headerTitle = TextView(this).apply {
            textSize = 25f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        headerSubtitle = TextView(this).apply {
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2f), 0, 0)
        }
        headerTitleCol.addView(headerTitle)
        headerTitleCol.addView(headerSubtitle)
        headerBar.addView(headerTitleCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        headerRefreshBtn = FrameLayout(this).apply {
            setOnClickListener {
                performTodoHaptic(this, strong = false)
                refreshTasks(manual = true)
            }
        }
        headerRefreshIcon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        headerRefreshBtn.addView(
            headerRefreshIcon,
            FrameLayout.LayoutParams(dp(20f), dp(20f)).apply { gravity = Gravity.CENTER }
        )
        headerBar.addView(headerRefreshBtn, LinearLayout.LayoutParams(dp(40f), dp(40f)))

        headerSettingsBtn = FrameLayout(this).apply {
            visibility = View.GONE
            setOnClickListener {
                subPage = SubPage.Settings
                renderAll()
            }
        }
        headerSettingsIcon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        headerSettingsBtn.addView(
            headerSettingsIcon,
            FrameLayout.LayoutParams(dp(21f), dp(21f)).apply { gravity = Gravity.CENTER }
        )
        headerSettingsDot = View(this).apply { visibility = View.GONE }
        headerSettingsBtn.addView(
            headerSettingsDot,
            FrameLayout.LayoutParams(dp(8f), dp(8f)).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(8f)
                marginEnd = dp(8f)
            }
        )
        headerBar.addView(headerSettingsBtn, LinearLayout.LayoutParams(dp(40f), dp(40f)))

        mainColumn.addView(headerBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        headerDivider = View(this)
        mainColumn.addView(headerDivider, LinearLayout.LayoutParams(MATCH_PARENT, dp(0.8f)))

        // 主内容区
        contentHost = FrameLayout(this)

        pageContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 底部留白，避免最后一条待办被右下角 FAB 遮住
            setPadding(0, 0, 0, dp(96f))
        }
        pageScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = true
            addView(pageContainer, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        contentHost.addView(pageScroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        settingsPage = SettingsPageView(
            this,
            object : SettingsPageView.Callbacks {
                override fun onStartLogin() = startLogin()
                override fun onStartDeviceLogin() = startDeviceLogin()
                override fun onLogout() = confirmLogout()
                override fun onRegisterDevice(name: String) = registerCurrentDevice(name)
                override fun onApproveBrowser(code: String) = approveBrowser(code)
                override fun onPinWidget() = requestPinWidget()
                override fun onRefreshWidget() = refreshWidgetsManually()
                override fun onThemeModeSelected(mode: ThemeMode) {
                    TodoTheme.saveMode(this@MainActivity, mode)
                    palette = TodoTheme.palette(this@MainActivity)
                    applyPaletteToChrome()
                    renderAll()
                }
                override fun onCheckUpdate() = checkUpdate(manual = true)
            }
        ).apply { visibility = View.GONE }
        contentHost.addView(settingsPage, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        mainColumn.addView(contentHost, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // 底部导航栏
        bottomNavDivider = View(this)
        mainColumn.addView(bottomNavDivider, LinearLayout.LayoutParams(MATCH_PARENT, dp(0.8f)))

        bottomNavBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }
        buildBottomNavItems()
        mainColumn.addView(bottomNavBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(60f)))

        rootFrame.addView(mainColumn, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // 右下角 Todoist 经典红加号 FAB
        fabBtn = FrameLayout(this).apply {
            elevation = dpF(6f)
            isClickable = true
            isFocusable = true
            setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN ->
                        v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90L).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f).setDuration(130L).start()
                }
                false
            }
            setOnClickListener {
                performTodoHaptic(this, strong = false)
                openQuickAdd()
            }
        }
        fabIcon = ImageView(this).apply {
            setImageDrawable(tintedDrawable(this@MainActivity, R.drawable.ic_add, Color.WHITE))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        fabBtn.addView(
            fabIcon,
            FrameLayout.LayoutParams(dp(26f), dp(26f)).apply { gravity = Gravity.CENTER }
        )
        rootFrame.addView(
            fabBtn,
            FrameLayout.LayoutParams(dp(56f), dp(56f)).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                marginEnd = dp(18f)
                bottomMargin = dp(76f)
            }
        )

        // 悬浮撤销条 Snackbar
        snackbar = TodoSnackbar(this)
        rootFrame.addView(
            snackbar,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM
                marginStart = dp(14f)
                marginEnd = dp(14f)
                bottomMargin = dp(70f)
            }
        )
    }

    private fun buildBottomNavItems() {
        fun navCell(onClick: () -> Unit): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(4f), dp(5f), dp(4f), dp(4f))
            setOnClickListener {
                performTodoHaptic(this, strong = false)
                onClick()
            }
        }

        // 1. 今日
        val todayCell = navCell { selectTab(MainTab.TODAY) }
        navTodayIcon = TodayNavIconView(this)
        navTodayLabel = TextView(this).apply {
            text = "今日"
            textSize = 11f
            setPadding(0, dp(2f), 0, 0)
        }
        todayCell.addView(navTodayIcon, LinearLayout.LayoutParams(dp(24f), dp(24f)))
        todayCell.addView(navTodayLabel, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        bottomNavBar.addView(todayCell, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))

        // 2. 即将到来
        val upcomingCell = navCell { selectTab(MainTab.UPCOMING) }
        navUpcomingIcon = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_INSIDE }
        navUpcomingLabel = TextView(this).apply {
            text = "即将到来"
            textSize = 11f
            setPadding(0, dp(2f), 0, 0)
        }
        upcomingCell.addView(navUpcomingIcon, LinearLayout.LayoutParams(dp(24f), dp(24f)))
        upcomingCell.addView(navUpcomingLabel, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        bottomNavBar.addView(upcomingCell, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))

        // 3. 收件箱
        val inboxCell = navCell { selectTab(MainTab.INBOX) }
        navInboxIcon = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_INSIDE }
        navInboxLabel = TextView(this).apply {
            text = "收件箱"
            textSize = 11f
            setPadding(0, dp(2f), 0, 0)
        }
        inboxCell.addView(navInboxIcon, LinearLayout.LayoutParams(dp(24f), dp(24f)))
        inboxCell.addView(navInboxLabel, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        bottomNavBar.addView(inboxCell, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))

        // 4. 浏览
        val browseCell = navCell { selectTab(MainTab.BROWSE) }
        navBrowseIcon = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_INSIDE }
        navBrowseLabel = TextView(this).apply {
            text = "浏览"
            textSize = 11f
            setPadding(0, dp(2f), 0, 0)
        }
        browseCell.addView(navBrowseIcon, LinearLayout.LayoutParams(dp(24f), dp(24f)))
        browseCell.addView(navBrowseLabel, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        bottomNavBar.addView(browseCell, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
    }

    private fun selectTab(tab: MainTab) {
        if (currentTab == tab && subPage == SubPage.None) {
            pageScroll.smoothScrollTo(0, 0)
            return
        }
        currentTab = tab
        subPage = SubPage.None
        if (tab != MainTab.UPCOMING) {
            selectedUpcomingDate = null
        }
        renderAll()
    }

    private fun applyPaletteToChrome() {
        val isSubtlePage = subPage == SubPage.Settings ||
            (subPage == SubPage.None && currentTab == MainTab.BROWSE)
        val topBg = if (isSubtlePage) palette.bgSubtle else palette.bg
        TodoTheme.applySystemBars(this, palette, statusColor = topBg, navColor = palette.navBg)

        rootFrame.setBackgroundColor(topBg)
        headerBar.setBackgroundColor(topBg)
        headerDivider.setBackgroundColor(palette.divider)
        headerTitle.setTextColor(palette.textPrimary)
        headerSubtitle.setTextColor(palette.textSecondary)

        headerBackBtn.background = circleRippleDrawable(Color.TRANSPARENT, palette.ripple)
        headerBackIcon.setImageDrawable(tintedDrawable(this, R.drawable.ic_back, palette.textPrimary))

        headerRefreshBtn.background = circleRippleDrawable(Color.TRANSPARENT, palette.ripple)
        headerRefreshIcon.setImageDrawable(tintedDrawable(this, R.drawable.ic_refresh, palette.textSecondary))

        headerSettingsBtn.background = circleRippleDrawable(Color.TRANSPARENT, palette.ripple)
        headerSettingsIcon.setImageDrawable(tintedDrawable(this, R.drawable.ic_settings, palette.textPrimary))
        headerSettingsDot.background = roundedDrawable(palette.accent, dpF(4f))

        bottomNavDivider.setBackgroundColor(palette.divider)
        bottomNavBar.setBackgroundColor(palette.navBg)
        for (i in 0 until bottomNavBar.childCount) {
            bottomNavBar.getChildAt(i).background =
                rippleRoundedDrawable(Color.TRANSPARENT, palette.ripple, dpF(12f))
        }

        fabBtn.background = circleRippleDrawable(palette.accent, Color.parseColor("#33FFFFFF"))
        snackbar.applyPalette(palette)
    }

    // ---- 渲染当前页面 ----
    private fun renderAll() {
        applyPaletteToChrome()
        renderBottomNav()
        renderHeaderAndVisibility()
        if (subPage == SubPage.Settings) {
            pageScroll.visibility = View.GONE
            settingsPage.visibility = View.VISIBLE
            renderSettingsPage()
        } else {
            settingsPage.visibility = View.GONE
            pageScroll.visibility = View.VISIBLE
            renderMainContent()
        }
    }

    private fun renderBottomNav() {
        val showNav = subPage != SubPage.Settings
        bottomNavBar.visibility = if (showNav) View.VISIBLE else View.GONE
        bottomNavDivider.visibility = if (showNav) View.VISIBLE else View.GONE

        val sbLp = snackbar.layoutParams as FrameLayout.LayoutParams
        sbLp.bottomMargin = if (showNav) dp(70f) else dp(18f)
        snackbar.layoutParams = sbLp

        val activeTab = if (subPage is SubPage.Category || subPage == SubPage.AllOpen || subPage == SubPage.Completed || subPage == SubPage.Trash) {
            MainTab.BROWSE
        } else {
            currentTab
        }

        fun styleItem(icon: ImageView, resId: Int, label: TextView, active: Boolean) {
            val c = if (active) palette.accent else palette.textSecondary
            icon.setImageDrawable(tintedDrawable(this, resId, c))
            label.setTextColor(c)
            label.typeface = Typeface.create(
                Typeface.DEFAULT,
                if (active) Typeface.BOLD else Typeface.NORMAL
            )
        }

        val todayActive = activeTab == MainTab.TODAY
        navTodayIcon.setIconState(if (todayActive) palette.accent else palette.textSecondary, todayActive)
        navTodayLabel.setTextColor(if (todayActive) palette.accent else palette.textSecondary)
        navTodayLabel.typeface = Typeface.create(
            Typeface.DEFAULT,
            if (todayActive) Typeface.BOLD else Typeface.NORMAL
        )

        styleItem(navUpcomingIcon, R.drawable.ic_nav_upcoming, navUpcomingLabel, activeTab == MainTab.UPCOMING)
        styleItem(navInboxIcon, R.drawable.ic_nav_inbox, navInboxLabel, activeTab == MainTab.INBOX)
        styleItem(navBrowseIcon, R.drawable.ic_nav_browse, navBrowseLabel, activeTab == MainTab.BROWSE)
    }

    private fun renderHeaderAndVisibility() {
        val loggedIn = SecureStore.token(this) != null
        val today = TodoDates.today()
        val todayStr = today.toString()

        val isSub = subPage != SubPage.None
        headerBackBtn.visibility = if (isSub) View.VISIBLE else View.GONE
        headerTitle.textSize = if (isSub) 20f else 25f

        when (val sp = subPage) {
            SubPage.Settings -> {
                headerTitle.text = "设置"
                headerSubtitle.visibility = View.GONE
                headerRefreshBtn.visibility = View.GONE
                headerSettingsBtn.visibility = View.GONE
                headerDivider.visibility = View.VISIBLE
            }
            is SubPage.Category -> {
                val spec = domainSpec(sp.domain, palette)
                val count = tasksCache.count { !it.done && it.normalizedDomain() == spec.key }
                headerTitle.text = "# ${spec.label}"
                headerTitle.setTextColor(spec.color)
                headerSubtitle.visibility = View.VISIBLE
                headerSubtitle.text = if (count > 0) "$count 项未完成" else "暂无待办"
                headerRefreshBtn.visibility = if (loggedIn) View.VISIBLE else View.GONE
                headerSettingsBtn.visibility = View.GONE
                headerDivider.visibility = View.VISIBLE
            }
            SubPage.AllOpen -> {
                val count = tasksCache.count { !it.done }
                headerTitle.text = "全部未完成"
                headerSubtitle.visibility = View.VISIBLE
                headerSubtitle.text = "$count 项待办"
                headerRefreshBtn.visibility = if (loggedIn) View.VISIBLE else View.GONE
                headerSettingsBtn.visibility = View.GONE
                headerDivider.visibility = View.VISIBLE
            }
            SubPage.Completed -> {
                val count = tasksCache.count { it.done }
                headerTitle.text = "已完成"
                headerSubtitle.visibility = View.VISIBLE
                headerSubtitle.text = "共 $count 项 · 点勾选框可恢复"
                headerRefreshBtn.visibility = if (loggedIn) View.VISIBLE else View.GONE
                headerSettingsBtn.visibility = View.GONE
                headerDivider.visibility = View.VISIBLE
            }
            SubPage.Trash -> {
                headerTitle.text = "回收站"
                headerSubtitle.visibility = View.VISIBLE
                headerSubtitle.text = if (trashCache.isNotEmpty()) "共 ${trashCache.size} 项 · 可恢复或彻底删除" else "删除的待办会先到这里"
                headerRefreshBtn.visibility = if (loggedIn) View.VISIBLE else View.GONE
                headerSettingsBtn.visibility = View.GONE
                headerDivider.visibility = View.VISIBLE
            }
            SubPage.None -> {
                headerDivider.visibility = View.GONE
                when (currentTab) {
                    MainTab.TODAY -> {
                        val todayCount = tasksCache.count { !it.done && it.due.isNotEmpty() && it.due <= todayStr }
                        headerTitle.text = "今日"
                        headerSubtitle.visibility = View.VISIBLE
                        val datePart = "${today.monthValue}月${today.dayOfMonth}日 · ${TodoDates.weekdayShort(today)}"
                        headerSubtitle.text = when {
                            !loggedIn -> datePart
                            todayCount > 0 -> "$datePart · $todayCount 项待办"
                            else -> datePart
                        }
                        headerRefreshBtn.visibility = if (loggedIn) View.VISIBLE else View.GONE
                        headerSettingsBtn.visibility = View.GONE
                    }
                    MainTab.UPCOMING -> {
                        val upcomingCount = tasksCache.count { !it.done && it.due.isNotEmpty() }
                        headerTitle.text = "即将到来"
                        headerSubtitle.visibility = View.VISIBLE
                        headerSubtitle.text = "${today.year}年${today.monthValue}月" +
                            if (loggedIn && upcomingCount > 0) " · $upcomingCount 项已排期" else ""
                        headerRefreshBtn.visibility = if (loggedIn) View.VISIBLE else View.GONE
                        headerSettingsBtn.visibility = View.GONE
                    }
                    MainTab.INBOX -> {
                        val inboxCount = tasksCache.count { !it.done && it.normalizedDomain() == "inbox" }
                        headerTitle.text = "收件箱"
                        headerSubtitle.visibility = View.VISIBLE
                        headerSubtitle.text = if (loggedIn && inboxCount > 0) "$inboxCount 项待整理" else "快速收集灵感与临时事项"
                        headerRefreshBtn.visibility = if (loggedIn) View.VISIBLE else View.GONE
                        headerSettingsBtn.visibility = View.GONE
                    }
                    MainTab.BROWSE -> {
                        headerTitle.text = "浏览"
                        headerSubtitle.visibility = View.GONE
                        headerRefreshBtn.visibility = if (loggedIn) View.VISIBLE else View.GONE
                        headerSettingsBtn.visibility = View.VISIBLE
                        headerSettingsDot.visibility = if (!loggedIn) View.VISIBLE else View.GONE
                    }
                }
            }
        }

        // FAB 显隐：登录后在所有待办页和浏览页都可一键速记；设置页与已完成页隐藏
        val showFab = loggedIn && subPage != SubPage.Settings && subPage != SubPage.Completed && subPage != SubPage.Trash
        fabBtn.visibility = if (showFab) View.VISIBLE else View.GONE
    }

    private fun renderSettingsPage() {
        val loggedIn = SecureStore.token(this) != null
        val loginBtnText = when {
            startingLogin -> "发起登录中…"
            loginPollJob?.isActive == true -> "等待手机确认中…"
            else -> "手机确认登录"
        }
        val canPin = AppWidgetManager.getInstance(this).isRequestPinAppWidgetSupported
        settingsPage.render(
            palette,
            SettingsPageView.State(
                loggedIn = loggedIn,
                loginBusy = startingLogin || loginPollJob?.isActive == true,
                loginButtonText = loginBtnText,
                deviceLoginBusy = deviceLoginInProgress,
                loginStatusMessage = if (!loggedIn) (loginStatusMessage ?: lastLoginError) else null,
                deviceId = DeviceKey.deviceId(this),
                deviceName = DeviceKey.deviceName(this),
                fingerprint = DeviceKey.fingerprint(this),
                registeringDevice = registeringDevice,
                approvingBrowser = approvingBrowser,
                canPinWidget = canPin,
                themeMode = TodoTheme.savedMode(this),
                versionName = AppUpdater.currentVersionName(this),
                versionCode = AppUpdater.currentVersionCode(this),
                updateBusy = checkingUpdate || downloadingUpdate,
                updateButtonText = updateButtonText
            )
        )
    }

    private fun renderMainContent() {
        val isBrowse = subPage == SubPage.None && currentTab == MainTab.BROWSE
        pageScroll.setBackgroundColor(if (isBrowse) palette.bgSubtle else palette.bg)
        pageContainer.removeAllViews()

        val loggedIn = SecureStore.token(this) != null

        // 浏览页即使未登录也允许进入（可点「设置」检查更新/批准浏览器/登录）
        if (isBrowse) {
            renderBrowsePage(loggedIn)
            return
        }

        if (!loggedIn) {
            renderLoggedOutState()
            return
        }

        if (!lastLoadError.isNullOrBlank() && tasksCache.isEmpty() && !isLoadingTasks) {
            renderErrorBanner(lastLoadError!!)
            return
        }

        if (isLoadingTasks && !hasLoadedOnce) {
            renderLoadingState()
            return
        }

        if (!lastLoadError.isNullOrBlank()) {
            pageContainer.addView(buildInlineNotice(lastLoadError!!, isError = true))
        }

        when (val sp = subPage) {
            is SubPage.Category -> renderCategoryPage(sp.domain)
            SubPage.AllOpen -> renderAllOpenPage()
            SubPage.Completed -> renderCompletedPage()
            SubPage.Trash -> renderTrashPage()
            SubPage.Settings -> Unit
            SubPage.None -> when (currentTab) {
                MainTab.TODAY -> renderTodayPage()
                MainTab.UPCOMING -> renderUpcomingPage()
                MainTab.INBOX -> renderInboxPage()
                MainTab.BROWSE -> renderBrowsePage(loggedIn = true)
            }
        }
    }

    // ---- 1. 今日页 ----
    private fun renderTodayPage() {
        val today = TodoDates.today()
        val todayStr = today.toString()
        val openTodayAndOverdue = tasksCache.filter { !it.done && it.due.isNotEmpty() && it.due <= todayStr }
        val overdue = openTodayAndOverdue.filter { it.due < todayStr }.sortedBy { it.due }
        val todayList = openTodayAndOverdue.filter { it.due == todayStr }.sortedBy { it.createdAt }

        if (overdue.isEmpty() && todayList.isEmpty()) {
            val empty = EmptyStateView(this).apply {
                bind(
                    kind = EmptyKind.TODAY,
                    palette = palette,
                    title = "今天全部清空",
                    subtitle = "所有今日待办都已完成，好好享受余下的时光吧。\n点右下角 + 随时记下新计划。",
                    accentColor = palette.accent
                )
            }
            pageContainer.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }

        if (overdue.isNotEmpty()) {
            pageContainer.addView(buildSectionHeader("已逾期", overdue.size, isOverdue = true))
            for (t in overdue) {
                pageContainer.addView(buildTaskRow(t, showDue = true, showDomain = true))
            }
        }

        if (todayList.isNotEmpty()) {
            pageContainer.addView(
                buildSectionHeader(TodoDates.formatSectionHeader(today, today), todayList.size, isOverdue = false)
            )
            for (t in todayList) {
                // 今日分组下不重复显示"今天"日期标签，更贴近 Todoist 极简感
                pageContainer.addView(buildTaskRow(t, showDue = false, showDomain = true))
            }
        }
    }

    // ---- 2. 即将到来页 ----
    private fun renderUpcomingPage() {
        val today = TodoDates.today()
        val todayStr = today.toString()
        val datedOpen = tasksCache.filter { !it.done && it.due.isNotEmpty() }

        // 顶部 7 天快速日历条
        pageContainer.addView(buildWeekStrip(today, datedOpen))

        val filterDate = selectedUpcomingDate
        if (filterDate != null) {
            val parsed = TodoDates.parse(filterDate) ?: today
            val dayTasks = datedOpen.filter { it.due == filterDate }.sortedBy { it.createdAt }

            // 筛选状态条
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18f), dp(10f), dp(16f), dp(6f))
            }
            bar.addView(
                TextView(this).apply {
                    text = TodoDates.formatSectionHeader(parsed, today)
                    textSize = 14f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(palette.textPrimary)
                },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            )
            bar.addView(
                TextView(this).apply {
                    text = "查看全部"
                    textSize = 13f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(palette.accent)
                    setPadding(dp(10f), dp(4f), dp(6f), dp(4f))
                    background = rippleRoundedDrawable(Color.TRANSPARENT, palette.ripple, dpF(8f))
                    setOnClickListener {
                        selectedUpcomingDate = null
                        renderAll()
                    }
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            )
            pageContainer.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            if (dayTasks.isEmpty()) {
                val empty = EmptyStateView(this).apply {
                    bind(
                        kind = EmptyKind.UPCOMING,
                        palette = palette,
                        title = "${TodoDates.formatDueChip(filterDate, today)}暂无安排",
                        subtitle = "这一天还没有排期任务，点右下角 + 直接加到这一天。",
                        accentColor = palette.upcomingPurple
                    )
                }
                pageContainer.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            } else {
                for (t in dayTasks) {
                    pageContainer.addView(buildTaskRow(t, showDue = false, showDomain = true))
                }
            }
            return
        }

        // 全部即将到来：已逾期 + 今天 + 明天 + 未来各日
        val overdue = datedOpen.filter { it.due < todayStr }.sortedBy { it.due }
        val futureGrouped = datedOpen
            .filter { it.due >= todayStr }
            .sortedWith(compareBy<TodoTask> { it.due }.thenBy { it.createdAt })
            .groupBy { it.due }

        if (overdue.isEmpty() && futureGrouped.isEmpty()) {
            val empty = EmptyStateView(this).apply {
                bind(
                    kind = EmptyKind.UPCOMING,
                    palette = palette,
                    title = "近期暂无排期",
                    subtitle = "给待办加上「今天」或「明天」，它们会按时间顺序清晰地排布在这里。",
                    accentColor = palette.upcomingPurple
                )
            }
            pageContainer.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }

        if (overdue.isNotEmpty()) {
            pageContainer.addView(buildSectionHeader("已逾期", overdue.size, isOverdue = true))
            for (t in overdue) {
                pageContainer.addView(buildTaskRow(t, showDue = true, showDomain = true))
            }
        }

        for ((dueKey, groupTasks) in futureGrouped) {
            val d = TodoDates.parse(dueKey)
            val title = if (d != null) TodoDates.formatSectionHeader(d, today) else dueKey
            pageContainer.addView(buildSectionHeader(title, groupTasks.size, isOverdue = false))
            for (t in groupTasks) {
                pageContainer.addView(buildTaskRow(t, showDue = false, showDomain = true))
            }
        }
    }

    private fun buildWeekStrip(today: LocalDate, datedOpen: List<TodoTask>): LinearLayout {
        val countsByDate = datedOpen.groupingBy { it.due }.eachCount()
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10f), dp(6f), dp(10f), dp(10f))
        }
        for (offset in 0..6) {
            val d = today.plusDays(offset.toLong())
            val dateStr = d.toString()
            val isSelected = selectedUpcomingDate == dateStr
            val isToday = offset == 0
            val hasTasks = (countsByDate[dateStr] ?: 0) > 0

            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(2f), dp(4f), dp(2f), dp(4f))
                background = rippleRoundedDrawable(Color.TRANSPARENT, palette.ripple, dpF(10f))
                setOnClickListener {
                    performTodoHaptic(this, strong = false)
                    selectedUpcomingDate = if (isSelected) null else dateStr
                    renderAll()
                }
            }

            cell.addView(
                TextView(this).apply {
                    text = TodoDates.weekdayTiny(d)
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(if (isToday || isSelected) palette.accent else palette.textMuted)
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            )

            val numCircle = TextView(this).apply {
                text = d.dayOfMonth.toString()
                textSize = 14f
                gravity = Gravity.CENTER
                typeface = Typeface.create(
                    Typeface.DEFAULT,
                    if (isSelected || isToday) Typeface.BOLD else Typeface.NORMAL
                )
                setTextColor(
                    when {
                        isSelected -> Color.WHITE
                        isToday -> palette.accent
                        else -> palette.textPrimary
                    }
                )
                background = when {
                    isSelected -> roundedDrawable(palette.accent, dpF(16f))
                    isToday -> roundedDrawable(palette.accentSoft, dpF(16f))
                    else -> null
                }
            }
            cell.addView(
                numCircle,
                LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { topMargin = dp(4f) }
            )

            val dot = View(this).apply {
                visibility = if (hasTasks) View.VISIBLE else View.INVISIBLE
                background = roundedDrawable(
                    if (isSelected) palette.accent else withAlpha(palette.accent, 0.7f),
                    dpF(2.5f)
                )
            }
            cell.addView(
                dot,
                LinearLayout.LayoutParams(dp(5f), dp(5f)).apply { topMargin = dp(4f) }
            )

            row.addView(cell, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        wrapper.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        wrapper.addView(
            View(this).apply { setBackgroundColor(palette.divider) },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(0.8f))
        )
        return wrapper
    }

    // ---- 3. 收件箱页 ----
    private fun renderInboxPage() {
        val inboxTasks = tasksCache
            .filter { !it.done && it.normalizedDomain() == "inbox" }
            .sortedWith(
                compareBy<TodoTask> { if (it.due.isEmpty()) "9999-99-99" else it.due }
                    .thenByDescending { it.createdAt }
            )

        if (inboxTasks.isEmpty()) {
            val empty = EmptyStateView(this).apply {
                bind(
                    kind = EmptyKind.INBOX,
                    palette = palette,
                    title = "收件箱已清空",
                    subtitle = "脑海里的临时想法、随手记下的杂事都可以先扔进这里，空下来再归类。",
                    accentColor = palette.workColor
                )
            }
            pageContainer.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }

        for (t in inboxTasks) {
            pageContainer.addView(buildTaskRow(t, showDue = true, showDomain = false))
        }
    }

    // ---- 4. 浏览页（生活/工作/学习分类 + 视图 + 设置入口）----
    private fun renderBrowsePage(loggedIn: Boolean) {
        val pad = dp(16f)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8f), pad, dp(24f))
        }

        fun addGroupTitle(title: String) {
            container.addView(
                TextView(this).apply {
                    text = title
                    textSize = 12.5f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(palette.textSecondary)
                    setPadding(dp(4f), dp(14f), 0, dp(8f))
                },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            )
        }

        fun makeGroupCard(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(palette.surface, dpF(14f), palette.divider, dp(0.8f))
            clipToOutline = true
        }

        fun addCardDivider(card: LinearLayout) {
            card.addView(
                View(this).apply { setBackgroundColor(palette.divider) },
                LinearLayout.LayoutParams(MATCH_PARENT, dp(0.8f)).apply { marginStart = dp(52f) }
            )
        }

        fun buildBrowseRow(
            iconRes: Int,
            iconColor: Int,
            title: String,
            subtitle: String? = null,
            countText: String? = null,
            showDot: Boolean = false,
            onClick: () -> Unit
        ): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(14f), dp(14f), dp(14f))
                background = rippleRoundedDrawable(Color.TRANSPARENT, palette.ripple, dpF(12f))
                setOnClickListener {
                    performTodoHaptic(this, strong = false)
                    onClick()
                }

                val iconBg = FrameLayout(this@MainActivity).apply {
                    background = roundedDrawable(withAlpha(iconColor, if (palette.isDark) 0.18f else 0.12f), dpF(9f))
                }
                iconBg.addView(
                    ImageView(this@MainActivity).apply {
                        setImageDrawable(tintedDrawable(this@MainActivity, iconRes, iconColor))
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                    },
                    FrameLayout.LayoutParams(dp(18f), dp(18f)).apply { gravity = Gravity.CENTER }
                )
                addView(iconBg, LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { marginEnd = dp(12f) })

                val textCol = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                }
                textCol.addView(
                    TextView(this@MainActivity).apply {
                        text = title
                        textSize = 15.5f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                        setTextColor(palette.textPrimary)
                    }
                )
                if (!subtitle.isNullOrBlank()) {
                    textCol.addView(
                        TextView(this@MainActivity).apply {
                            text = subtitle
                            textSize = 12.5f
                            setTextColor(palette.textSecondary)
                            setPadding(0, dp(2f), 0, 0)
                        }
                    )
                }
                addView(textCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

                if (showDot) {
                    addView(
                        View(this@MainActivity).apply {
                            background = roundedDrawable(palette.accent, dpF(4f))
                        },
                        LinearLayout.LayoutParams(dp(8f), dp(8f)).apply { marginEnd = dp(8f) }
                    )
                }

                if (!countText.isNullOrBlank()) {
                    addView(
                        TextView(this@MainActivity).apply {
                            text = countText
                            textSize = 13.5f
                            setTextColor(palette.textMuted)
                            setPadding(0, 0, dp(4f), 0)
                        },
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                    )
                }

                addView(
                    ImageView(this@MainActivity).apply {
                        setImageDrawable(tintedDrawable(this@MainActivity, R.drawable.ic_chevron_right, palette.textMuted))
                    },
                    LinearLayout.LayoutParams(dp(18f), dp(18f))
                )
            }
        }

        // 分类卡片：生活 / 工作 / 学习
        addGroupTitle("分类")
        val catCard = makeGroupCard()
        val categories = listOf(
            Triple("life", "生活", "家庭、日常与个人事务"),
            Triple("work", "工作", "项目推进、会议与沟通"),
            Triple("learning", "学习", "阅读、课程与知识沉淀")
        )
        categories.forEachIndexed { idx, (key, _, desc) ->
            val spec = domainSpec(key, palette)
            val cnt = tasksCache.count { !it.done && it.normalizedDomain() == key }
            catCard.addView(
                buildBrowseRow(
                    iconRes = R.drawable.ic_hash,
                    iconColor = spec.color,
                    title = spec.label,
                    subtitle = desc,
                    countText = if (loggedIn && cnt > 0) cnt.toString() else null
                ) {
                    subPage = SubPage.Category(key)
                    renderAll()
                },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            )
            if (idx < categories.size - 1) addCardDivider(catCard)
        }
        container.addView(catCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // 视图卡片：全部未完成 / 已完成
        addGroupTitle("视图")
        val viewCard = makeGroupCard()
        val totalOpen = tasksCache.count { !it.done }
        val totalDone = tasksCache.count { it.done }
        viewCard.addView(
            buildBrowseRow(
                iconRes = R.drawable.ic_all_tasks,
                iconColor = palette.accent,
                title = "全部未完成",
                countText = if (loggedIn && totalOpen > 0) totalOpen.toString() else null
            ) {
                subPage = SubPage.AllOpen
                renderAll()
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        )
        addCardDivider(viewCard)
        viewCard.addView(
            buildBrowseRow(
                iconRes = R.drawable.ic_check_circle,
                iconColor = palette.todayGreen,
                title = "已完成",
                countText = if (loggedIn && totalDone > 0) totalDone.toString() else null
            ) {
                subPage = SubPage.Completed
                renderAll()
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        )
        addCardDivider(viewCard)
        viewCard.addView(
            buildBrowseRow(
                iconRes = R.drawable.ic_trash,
                iconColor = palette.textSecondary,
                title = "回收站",
                subtitle = "已删除待办，可恢复",
                countText = if (loggedIn && trashCache.isNotEmpty()) trashCache.size.toString() else null
            ) {
                subPage = SubPage.Trash
                renderAll()
                loadTrash()
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        )
        container.addView(viewCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // 系统与设置入口
        addGroupTitle("系统")
        val sysCard = makeGroupCard()
        val devName = DeviceKey.deviceName(this)
        val settingsSub = buildString {
            append(if (loggedIn) "已登录" else "未登录")
            if (!devName.isNullOrBlank()) append(" · $devName")
            append(" · 小组件 · 检查更新")
        }
        sysCard.addView(
            buildBrowseRow(
                iconRes = R.drawable.ic_settings,
                iconColor = palette.textSecondary,
                title = "设置",
                subtitle = settingsSub,
                countText = "v${AppUpdater.currentVersionName(this)}",
                showDot = !loggedIn
            ) {
                subPage = SubPage.Settings
                renderAll()
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        )
        container.addView(sysCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        pageContainer.addView(container, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    // ---- 分类详情页（生活 / 工作 / 学习）----
    private fun renderCategoryPage(domain: String) {
        val spec = domainSpec(domain, palette)
        val list = tasksCache
            .filter { !it.done && it.normalizedDomain() == spec.key }
            .sortedWith(
                compareBy<TodoTask> { if (it.due.isEmpty()) "9999-99-99" else it.due }
                    .thenByDescending { it.createdAt }
            )

        if (list.isEmpty()) {
            val empty = EmptyStateView(this).apply {
                bind(
                    kind = EmptyKind.CATEGORY,
                    palette = palette,
                    title = "「${spec.label}」暂无未完成待办",
                    subtitle = "点右下角 + 快速添加一条归属到「${spec.label}」的待办。",
                    accentColor = spec.color
                )
            }
            pageContainer.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }

        for (t in list) {
            pageContainer.addView(buildTaskRow(t, showDue = true, showDomain = false))
        }
    }

    // ---- 全部未完成页 ----
    private fun renderAllOpenPage() {
        val list = tasksCache
            .filter { !it.done }
            .sortedWith(
                compareBy<TodoTask> { if (it.due.isEmpty()) "9999-99-99" else it.due }
                    .thenByDescending { it.createdAt }
            )

        if (list.isEmpty()) {
            val empty = EmptyStateView(this).apply {
                bind(
                    kind = EmptyKind.ALL,
                    palette = palette,
                    title = "目前没有未完成待办",
                    subtitle = "所有任务都已清零，点右下角 + 开始新的计划。",
                    accentColor = palette.accent
                )
            }
            pageContainer.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }

        for (t in list) {
            pageContainer.addView(buildTaskRow(t, showDue = true, showDomain = true))
        }
    }

    // ---- 已完成页（点勾选框可重新打开）----
    private fun renderCompletedPage() {
        val list = tasksCache
            .filter { it.done }
            .sortedByDescending { it.completedAt.ifBlank { it.createdAt } }

        if (list.isEmpty()) {
            val empty = EmptyStateView(this).apply {
                bind(
                    kind = EmptyKind.COMPLETED,
                    palette = palette,
                    title = "还没有已完成记录",
                    subtitle = "勾掉的待办会留在这里，随时可以查看或重新打开。",
                    accentColor = palette.todayGreen
                )
            }
            pageContainer.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }

        for (t in list) {
            pageContainer.addView(buildTaskRow(t, showDue = true, showDomain = true))
        }
    }

    // ---- 未登录空状态（首页保持整洁，完整系统能力在设置页）----
    private fun renderLoggedOutState() {
        val devId = DeviceKey.deviceId(this)
        val devName = DeviceKey.deviceName(this)
        val msg = loginStatusMessage ?: lastLoginError ?: if (devId != null) {
            "登录状态已退出或过期，可使用已登记的本机密钥一键登录。"
        } else {
            "登录后即可与 brain.db 实时同步待办，桌面小组件也会同步更新。"
        }

        val empty = EmptyStateView(this).apply {
            bind(
                kind = EmptyKind.LOGGED_OUT,
                palette = palette,
                title = "登录 Willson 待办",
                subtitle = msg,
                accentColor = palette.accent
            )
        }

        if (devId != null) {
            val devBtn = TextView(this).apply {
                text = when {
                    deviceLoginInProgress -> "设备签名登录中…"
                    !devName.isNullOrBlank() -> "设备签名登录（$devName）"
                    else -> "设备签名登录"
                }
                textSize = 15f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                isEnabled = !deviceLoginInProgress
                background = rippleRoundedDrawable(
                    if (deviceLoginInProgress) withAlpha(palette.accent, 0.5f) else palette.accent,
                    Color.parseColor("#33FFFFFF"),
                    dpF(12f)
                )
                setPadding(dp(24f), dp(13f), dp(24f), dp(13f))
                setOnClickListener { startDeviceLogin() }
            }
            empty.actionSlot.addView(
                devBtn,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10f) }
            )
        }

        val phoneBusy = startingLogin || loginPollJob?.isActive == true
        val phoneBtn = TextView(this).apply {
            text = when {
                startingLogin -> "发起登录中…"
                loginPollJob?.isActive == true -> "等待手机确认中…"
                else -> "手机确认登录"
            }
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            isEnabled = !phoneBusy
            if (devId == null) {
                setTextColor(Color.WHITE)
                background = rippleRoundedDrawable(
                    if (phoneBusy) withAlpha(palette.accent, 0.5f) else palette.accent,
                    Color.parseColor("#33FFFFFF"),
                    dpF(12f)
                )
            } else {
                setTextColor(if (phoneBusy) palette.textMuted else palette.textPrimary)
                background = rippleRoundedDrawable(
                    palette.chipBg,
                    palette.ripple,
                    dpF(12f),
                    palette.divider,
                    dp(1f)
                )
            }
            setPadding(dp(24f), dp(13f), dp(24f), dp(13f))
            setOnClickListener { startLogin() }
        }
        empty.actionSlot.addView(phoneBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        pageContainer.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun renderLoadingState() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(14f), dp(18f), dp(16f))
        }
        // Todoist 风格柔和骨架占位条
        repeat(4) { i ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(14f), 0, dp(14f))
            }
            row.addView(
                View(this).apply {
                    background = roundedDrawable(palette.chipBg, dpF(11f))
                },
                LinearLayout.LayoutParams(dp(22f), dp(22f)).apply { marginEnd = dp(14f) }
            )
            val lines = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            lines.addView(
                View(this).apply { background = roundedDrawable(palette.chipBg, dpF(6f)) },
                LinearLayout.LayoutParams(dp(if (i % 2 == 0) 210f else 160f), dp(14f))
            )
            lines.addView(
                View(this).apply { background = roundedDrawable(withAlpha(palette.chipBg, 0.7f), dpF(5f)) },
                LinearLayout.LayoutParams(dp(90f), dp(10f)).apply { topMargin = dp(8f) }
            )
            row.addView(lines, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            box.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        pageContainer.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun renderErrorBanner(message: String) {
        val empty = EmptyStateView(this).apply {
            bind(
                kind = EmptyKind.ALL,
                palette = palette,
                title = "暂时无法加载待办",
                subtitle = message,
                accentColor = palette.tomorrowOrange
            )
        }
        val retryBtn = TextView(this).apply {
            text = "重新加载"
            textSize = 14.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rippleRoundedDrawable(palette.accent, Color.parseColor("#33FFFFFF"), dpF(12f))
            setPadding(dp(28f), dp(12f), dp(28f), dp(12f))
            setOnClickListener { refreshTasks(manual = true) }
        }
        empty.actionSlot.addView(retryBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        pageContainer.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun buildInlineNotice(text: String, isError: Boolean): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(if (isError) palette.overdue else palette.textSecondary)
        background = roundedDrawable(
            if (isError) palette.overdueSoft else palette.chipBg,
            dpF(10f)
        )
        setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = dp(16f)
            marginEnd = dp(16f)
            topMargin = dp(8f)
            bottomMargin = dp(4f)
        }
    }

    // ---- 分组标题与 Todoist 任务行 ----
    private fun buildSectionHeader(title: String, count: Int, isOverdue: Boolean): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18f), dp(14f), dp(18f), dp(7f))
            }
            row.addView(
                TextView(this@MainActivity).apply {
                    text = title
                    textSize = 13.5f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(if (isOverdue) palette.overdue else palette.textPrimary)
                },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            )
            row.addView(
                TextView(this@MainActivity).apply {
                    text = count.toString()
                    textSize = 12f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(if (isOverdue) palette.overdue else palette.textMuted)
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            )
            addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(
                View(this@MainActivity).apply { setBackgroundColor(palette.divider) },
                LinearLayout.LayoutParams(MATCH_PARENT, dp(0.7f)).apply {
                    marginStart = dp(18f)
                    marginEnd = dp(18f)
                }
            )
        }
    }

    private fun buildTaskRow(task: TodoTask, showDue: Boolean, showDomain: Boolean): LinearLayout {
        val today = TodoDates.today()
        val domKey = task.normalizedDomain()
        val domSpec = domainSpec(domKey, palette)
        val isOverdue = !task.done && task.due.isNotEmpty() && task.due < today.toString()

        val rowWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(8f), dp(10f), dp(16f), dp(10f))
            background = rippleRoundedDrawable(Color.TRANSPARENT, palette.ripple, 0f)
        }

        // 圆形勾选框（按优先级/逾期配色）
        val (ringColor, fillColor, tintInside) = when {
            task.done -> Triple(palette.todayGreen, palette.todayGreen, false)
            task.priority == "high" -> Triple(palette.overdue, palette.overdue, true)
            task.priority == "low" -> Triple(palette.workColor, palette.workColor, true)
            isOverdue -> Triple(palette.overdue, palette.accent, false)
            else -> Triple(palette.checkboxDefault, palette.accent, false)
        }

        val checkbox = TodoCheckboxView(this).apply {
            configure(ringColor, fillColor, tintInside, checked = task.done)
        }
        row.addView(
            checkbox,
            LinearLayout.LayoutParams(dp(44f), dp(44f)).apply {
                topMargin = dp(-7f)
                marginEnd = dp(4f)
            }
        )

        // 右侧文本与元信息区
        val bodyCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2f), 0, dp(2f))
        }

        val titleView = TextView(this).apply {
            text = task.title
            textSize = 15.5f
            setLineSpacing(dpF(3f), 1f)
            setTextColor(if (task.done) palette.textMuted else palette.textPrimary)
            if (task.done) {
                paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            }
        }
        bodyCol.addView(titleView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val displayDue = showDue && task.due.isNotEmpty()
        val displayDomain = showDomain && domKey != "inbox"
        val remindLabel = ReminderScheduler.formatRemindLabel(task.remindAt)
        val repeatLabel = ReminderScheduler.repeatLabel(task.normalizedRepeat)
        val displayRemind = remindLabel.isNotEmpty()
        val displayRepeat = repeatLabel.isNotEmpty()

        if (displayDue || displayDomain || displayRemind || displayRepeat) {
            val metaRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5f), 0, 0)
            }

            if (displayDue) {
                val dueColor = if (task.done) palette.textMuted else TodoDates.dueColor(task.due, today, palette)
                metaRow.addView(
                    ImageView(this).apply {
                        setImageDrawable(tintedDrawable(this@MainActivity, R.drawable.ic_calendar, dueColor))
                    },
                    LinearLayout.LayoutParams(dp(13f), dp(13f)).apply { marginEnd = dp(4f) }
                )
                metaRow.addView(
                    TextView(this).apply {
                        text = if (isOverdue) {
                            "逾期 · ${TodoDates.formatTaskDueMeta(task.due, today)}"
                        } else {
                            TodoDates.formatTaskDueMeta(task.due, today)
                        }
                        textSize = 12f
                        setTextColor(dueColor)
                    },
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                )
            }

            if (displayRemind) {
                val c = if (task.done) palette.textMuted else palette.tomorrowOrange
                metaRow.addView(
                    ImageView(this).apply {
                        setImageDrawable(tintedDrawable(this@MainActivity, R.drawable.ic_bell, c))
                    },
                    LinearLayout.LayoutParams(dp(13f), dp(13f)).apply {
                        marginEnd = dp(4f)
                        if (displayDue) marginStart = dp(10f)
                    }
                )
                metaRow.addView(
                    TextView(this).apply {
                        text = remindLabel
                        textSize = 12f
                        setTextColor(c)
                    },
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                )
            }
            if (displayRepeat) {
                val c = if (task.done) palette.textMuted else palette.upcomingPurple
                metaRow.addView(
                    ImageView(this).apply {
                        setImageDrawable(tintedDrawable(this@MainActivity, R.drawable.ic_repeat, c))
                    },
                    LinearLayout.LayoutParams(dp(13f), dp(13f)).apply {
                        marginEnd = dp(4f)
                        if (displayDue || displayRemind) marginStart = dp(10f)
                    }
                )
                metaRow.addView(
                    TextView(this).apply {
                        text = repeatLabel
                        textSize = 12f
                        setTextColor(c)
                    },
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                )
            }

            metaRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

            if (displayDomain) {
                val tagRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                tagRow.addView(
                    TextView(this).apply {
                        text = domSpec.label
                        textSize = 12f
                        setTextColor(palette.textSecondary)
                        setPadding(0, 0, dp(5f), 0)
                    },
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                )
                tagRow.addView(
                    View(this).apply {
                        background = roundedDrawable(domSpec.color, dpF(4f))
                    },
                    LinearLayout.LayoutParams(dp(7f), dp(7f))
                )
                metaRow.addView(tagRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }

            bodyCol.addView(metaRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        row.addView(bodyCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        // 勾选框点击：震动 + 打勾动画 + 柔和收起 + Snackbar 撤销
        checkbox.setOnClickListener {
            if (task.done) {
                reopenTaskWithAnimation(task, checkbox, titleView, rowWrapper)
            } else {
                completeTaskWithAnimation(task, checkbox, titleView, rowWrapper)
            }
        }

        // 点条目主体：打开编辑/详情弹窗
        row.setOnClickListener {
            if (completingIds.contains(task.id)) return@setOnClickListener
            showTaskDetailSheet(
                activity = this,
                palette = palette,
                task = task,
                onSave = { newTitle, newDue, newRemind, newRepeat -> editTask(task, newTitle, newDue, newRemind, newRepeat) },
                onToggleDone = {
                    if (task.done) {
                        reopenTaskWithAnimation(task, checkbox, titleView, rowWrapper)
                    } else {
                        completeTaskWithAnimation(task, checkbox, titleView, rowWrapper)
                    }
                },
                onDelete = { deleteTask(task) }
            )
        }

        rowWrapper.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        rowWrapper.addView(
            View(this).apply { setBackgroundColor(palette.divider) },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(0.7f)).apply { marginStart = dp(56f) }
        )
        return rowWrapper
    }

    // ---- 勾选完成 + 动画 + 震动 + 撤销 ----
    private fun completeTaskWithAnimation(
        task: TodoTask,
        checkbox: TodoCheckboxView,
        titleView: TextView,
        rowView: View
    ) {
        if (!completingIds.add(task.id)) return

        performTodoHaptic(checkbox, strong = true)
        ReminderScheduler.cancel(this, task.id)
        titleView.paintFlags = titleView.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        titleView.animate().alpha(0.42f).setDuration(180L).start()

        // 立即发起服务端请求，避免等待动画结束带来延迟
        val prevJob = pendingTaskJobs[task.id]
        val reqJob = scope.launch {
            prevJob?.join()
            try {
                withContext(Dispatchers.IO) { TodoApi.complete(this@MainActivity, task.id) }
                updateWidgets()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthExpiredException) {
                completingIds.remove(task.id)
                handleAuthExpired()
            } catch (e: Exception) {
                completingIds.remove(task.id)
                updateLocalTaskDone(task.id, done = false)
                renderAll()
                toast("完成失败：${e.message}")
            }
        }
        pendingTaskJobs[task.id] = reqJob

        val shortTitle = if (task.title.length > 14) task.title.take(14) + "…" else task.title
        showTodoSnackbar("已完成「$shortTitle」", "撤销") {
            undoCompleteTask(task)
        }

        checkbox.animateToggle(true) {
            // 如果用户在动画过程中已经点了撤销，不再收起行
            if (!completingIds.contains(task.id)) return@animateToggle
            collapseRowAndCommit(rowView) {
                completingIds.remove(task.id)
                updateLocalTaskDone(task.id, done = true)
                rowView.visibility = View.GONE
                if (completingIds.isEmpty()) renderAll() else renderHeaderAndVisibility()
            }
        }
    }

    private fun undoCompleteTask(task: TodoTask) {
        performTodoHaptic(rootFrame, strong = false)
        completingIds.remove(task.id)
        updateLocalTaskDone(task.id, done = false)
        ReminderScheduler.sync(this, tasksCache)
        renderAll()

        val prevJob = pendingTaskJobs[task.id]
        val undoJob = scope.launch {
            prevJob?.join()
            try {
                withContext(Dispatchers.IO) { TodoApi.reopen(this@MainActivity, task.id) }
                updateWidgets()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthExpiredException) {
                handleAuthExpired()
            } catch (e: Exception) {
                toast("撤销失败：${e.message}")
                refreshTasks(manual = false)
            }
        }
        pendingTaskJobs[task.id] = undoJob
    }

    private fun reopenTaskWithAnimation(
        task: TodoTask,
        checkbox: TodoCheckboxView,
        titleView: TextView,
        rowView: View
    ) {
        if (!completingIds.add(task.id)) return
        performTodoHaptic(checkbox, strong = true)
        titleView.paintFlags = titleView.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()

        val prevJob = pendingTaskJobs[task.id]
        val reqJob = scope.launch {
            prevJob?.join()
            try {
                withContext(Dispatchers.IO) { TodoApi.reopen(this@MainActivity, task.id) }
                updateWidgets()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthExpiredException) {
                completingIds.remove(task.id)
                handleAuthExpired()
            } catch (e: Exception) {
                completingIds.remove(task.id)
                updateLocalTaskDone(task.id, done = true)
                renderAll()
                toast("恢复失败：${e.message}")
            }
        }
        pendingTaskJobs[task.id] = reqJob

        val shortTitle = if (task.title.length > 14) task.title.take(14) + "…" else task.title
        showTodoSnackbar("已恢复「$shortTitle」", "撤销") {
            performTodoHaptic(rootFrame, strong = false)
            completingIds.remove(task.id)
            updateLocalTaskDone(task.id, done = true)
            renderAll()
            val p = pendingTaskJobs[task.id]
            pendingTaskJobs[task.id] = scope.launch {
                p?.join()
                try {
                    withContext(Dispatchers.IO) { TodoApi.complete(this@MainActivity, task.id) }
                    updateWidgets()
                } catch (_: Exception) {
                    refreshTasks(manual = false)
                }
            }
        }

        checkbox.animateToggle(false) {
            if (!completingIds.contains(task.id)) return@animateToggle
            collapseRowAndCommit(rowView) {
                completingIds.remove(task.id)
                updateLocalTaskDone(task.id, done = false)
                rowView.visibility = View.GONE
                if (completingIds.isEmpty()) renderAll() else renderHeaderAndVisibility()
            }
        }
    }

    private fun collapseRowAndCommit(rowView: View, onDone: () -> Unit) {
        val startHeight = rowView.height
        if (startHeight <= 0 || !rowView.isAttachedToWindow) {
            onDone()
            return
        }
        val lp = rowView.layoutParams
        ValueAnimator.ofInt(startHeight, 0).apply {
            duration = 175L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val h = anim.animatedValue as Int
                lp.height = h
                rowView.layoutParams = lp
                rowView.alpha = (h.toFloat() / startHeight.toFloat()).coerceIn(0f, 1f)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    onDone()
                }
            })
            start()
        }
    }

    private fun updateLocalTaskDone(id: String, done: Boolean) {
        tasksCache = tasksCache.map { if (it.id == id) it.copy(done = done) else it }
    }

    private fun showTodoSnackbar(message: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        // Snackbar 出现时轻微抬起 FAB，避免重叠
        if (fabBtn.visibility == View.VISIBLE) {
            fabBtn.animate().translationY(-dpF(64f)).setDuration(180L).start()
            fabBtn.removeCallbacks(resetFabRunnable)
            fabBtn.postDelayed(resetFabRunnable, 4650L)
        }
        snackbar.show(message, palette, actionLabel, 4500L) {
            fabBtn.removeCallbacks(resetFabRunnable)
            fabBtn.animate().translationY(0f).setDuration(160L).start()
            onAction?.invoke()
        }
    }

    private val resetFabRunnable = Runnable {
        fabBtn.animate().translationY(0f).setDuration(180L).start()
    }

    // ---- 速记新建 / 编辑 / 删除 ----
    private fun openQuickAdd() {
        if (SecureStore.token(this) == null) {
            toast("请先登录")
            return
        }
        val (defaultDue, defaultDomain) = when (val sp = subPage) {
            is SubPage.Category -> "" to sp.domain
            SubPage.AllOpen -> "" to "inbox"
            else -> when (currentTab) {
                MainTab.TODAY -> TodoDates.todayStr() to "inbox"
                MainTab.UPCOMING -> (selectedUpcomingDate ?: TodoDates.tomorrowStr()) to "inbox"
                MainTab.INBOX -> "" to "inbox"
                MainTab.BROWSE -> TodoDates.todayStr() to "inbox"
            }
        }
        showQuickAddSheet(this, palette, defaultDue, defaultDomain) { title, due, domain, remindAt, repeatRule ->
            addTask(title, due, domain, remindAt, repeatRule)
        }
    }

    private fun addTask(title: String, due: String, domain: String, remindAt: String = "", repeatRule: String = "") {
        if (SecureStore.token(this) == null) {
            toast("请先登录")
            return
        }
        val tempId = "tmp_${System.currentTimeMillis()}"
        val optimistic = TodoTask(
            id = tempId,
            title = title,
            due = due,
            done = false,
            domain = domain.ifBlank { "inbox" },
            priority = "normal",
            remindAt = remindAt,
            repeatRule = repeatRule
        )
        tasksCache = listOf(optimistic) + tasksCache
        renderAll()

        scope.launch {
            try {
                val created = withContext(Dispatchers.IO) {
                    TodoApi.addTask(this@MainActivity, title, due, domain, remindAt, repeatRule)
                }
                if (created != null) {
                    tasksCache = tasksCache.map { if (it.id == tempId) created else it }
                    renderAll()
                }
                refreshTasks(manual = false)
            } catch (e: AuthExpiredException) {
                tasksCache = tasksCache.filterNot { it.id == tempId }
                handleAuthExpired()
            } catch (e: Exception) {
                tasksCache = tasksCache.filterNot { it.id == tempId }
                renderAll()
                toast("添加失败：${e.message}")
            }
        }
    }

    private fun editTask(task: TodoTask, newTitle: String, newDue: String, newRemindAt: String = "", newRepeatRule: String = "") {
        tasksCache = tasksCache.map {
            if (it.id == task.id) it.copy(title = newTitle, due = newDue, remindAt = newRemindAt, repeatRule = newRepeatRule) else it
        }
        renderAll()
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    TodoApi.editTask(this@MainActivity, task.id, newTitle, newDue, newRemindAt, newRepeatRule)
                }
                updateWidgets()
                refreshTasks(manual = false)
            } catch (e: AuthExpiredException) {
                handleAuthExpired()
            } catch (e: Exception) {
                toast("保存失败：${e.message}")
                refreshTasks(manual = false)
            }
        }
    }

    private fun deleteTask(task: TodoTask) {
        val snapshot = tasksCache
        tasksCache = tasksCache.filterNot { it.id == task.id }
        ReminderScheduler.cancel(this, task.id)
        renderAll()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { TodoApi.deleteTask(this@MainActivity, task.id) }
                updateWidgets()
                trashCache = listOf(task.copy(deletedAt = "deleted")) +
                    trashCache.filterNot { it.id == task.id }
                showTodoSnackbar("已移到回收站「${task.title.take(14)}」", "撤销") {
                    restoreTask(task, fromUndo = true)
                }
            } catch (e: AuthExpiredException) {
                handleAuthExpired()
            } catch (e: Exception) {
                tasksCache = snapshot
                renderAll()
                toast("删除失败：${e.message}")
            }
        }
    }

    private fun restoreTask(task: TodoTask, fromUndo: Boolean = false) {
        val trashSnapshot = trashCache
        trashCache = trashCache.filterNot { it.id == task.id }
        if (tasksCache.none { it.id == task.id }) {
            tasksCache = listOf(task.copy(deletedAt = "")) + tasksCache
        }
        renderAll()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { TodoApi.restoreTask(this@MainActivity, task.id) }
                updateWidgets()
                if (!fromUndo) showTodoSnackbar("已恢复「${task.title.take(14)}」")
                refreshTasks(manual = false)
            } catch (e: AuthExpiredException) {
                handleAuthExpired()
            } catch (e: Exception) {
                trashCache = trashSnapshot
                renderAll()
                toast("恢复失败：${e.message}")
                refreshTasks(manual = false)
            }
        }
    }

    private fun purgeTask(task: TodoTask) {
        AlertDialog.Builder(this, palette.dialogThemeRes)
            .setTitle("彻底删除？")
            .setMessage("「${task.title}」将被彻底删除，无法恢复。确定吗？")
            .setNegativeButton("取消", null)
            .setPositiveButton("彻底删除") { _, _ ->
                val snapshot = trashCache
                trashCache = trashCache.filterNot { it.id == task.id }
                ReminderScheduler.cancel(this, task.id)
                renderAll()
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { TodoApi.purgeTask(this@MainActivity, task.id) }
                        showTodoSnackbar("已彻底删除「${task.title.take(14)}」")
                    } catch (e: AuthExpiredException) {
                        handleAuthExpired()
                    } catch (e: Exception) {
                        trashCache = snapshot
                        renderAll()
                        toast("彻底删除失败：${e.message}")
                    }
                }
            }
            .show()
    }

    private fun loadTrash() {
        if (SecureStore.token(this) == null || trashLoading) return
        trashLoading = true
        if (subPage == SubPage.Trash) renderAll()
        scope.launch {
            try {
                val items = withContext(Dispatchers.IO) { TodoApi.trashTasks(this@MainActivity) }
                trashCache = items
            } catch (e: AuthExpiredException) {
                handleAuthExpired()
            } catch (_: Exception) {
                // 回收站接口未上线时保持现有缓存，不打扰
            } finally {
                trashLoading = false
                renderAll()
            }
        }
    }

    // ---- 回收站页 ----
    private fun renderTrashPage() {
        if (trashLoading && trashCache.isEmpty()) {
            renderLoadingState()
            return
        }
        if (trashCache.isEmpty()) {
            val empty = EmptyStateView(this).apply {
                bind(
                    kind = EmptyKind.ALL,
                    palette = palette,
                    title = "回收站是空的",
                    subtitle = "删除的待办会先到这里，可恢复或彻底删除。",
                    accentColor = palette.textSecondary
                )
            }
            pageContainer.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        for (t in trashCache) {
            pageContainer.addView(buildTrashRow(t))
        }
    }

    private fun buildTrashRow(task: TodoTask): LinearLayout {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(12f), dp(14f), dp(12f))
        }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(
            TextView(this).apply {
                text = task.title
                textSize = 15.5f
                setTextColor(palette.textSecondary)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        )
        val meta = buildString {
            if (task.due.isNotEmpty()) append("原日期 ${TodoDates.formatTaskDueMeta(task.due, TodoDates.today())}")
            val rl = ReminderScheduler.repeatLabel(task.normalizedRepeat)
            if (rl.isNotEmpty()) {
                if (isNotEmpty()) append(" · ")
                append(rl)
            }
        }
        if (meta.isNotEmpty()) {
            body.addView(
                TextView(this).apply {
                    text = meta
                    textSize = 12f
                    setTextColor(palette.textMuted)
                    setPadding(0, dp(4f), 0, 0)
                },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            )
        }
        row.addView(body, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(
            TextView(this).apply {
                text = "恢复"
                textSize = 13.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(palette.todayGreen)
                background = rippleRoundedDrawable(palette.todayGreenSoft, palette.ripple, dpF(9f))
                setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
                setOnClickListener {
                    performTodoHaptic(this, strong = false)
                    restoreTask(task)
                }
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8f) }
        )
        row.addView(
            TextView(this).apply {
                text = "彻底删除"
                textSize = 13.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(palette.danger)
                background = rippleRoundedDrawable(palette.overdueSoft, palette.ripple, dpF(9f))
                setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
                setOnClickListener {
                    performTodoHaptic(this, strong = false)
                    purgeTask(task)
                }
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        )
        wrapper.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        wrapper.addView(
            View(this).apply { setBackgroundColor(palette.divider) },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(0.7f)).apply { marginStart = dp(18f) }
        )
        return wrapper
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
    }

    // ---- 数据同步与生命周期对账 ----
    private fun syncStateOnResume() {
        if (SecureStore.token(this) != null) {
            lastLoginError = null
            loginStatusMessage = null
            if (SecureStore.pendingLogin(this) != null) {
                SecureStore.clearPendingLogin(this)
            }
            if (redeemInProgress) {
                renderAll()
            } else {
                refreshTasks(manual = false)
            }
            return
        }
        if (startingLogin || deviceLoginInProgress || redeemInProgress) {
            renderAll()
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
            tasksCache = emptyList()
            renderAll()
            return
        }
        tasksCache = emptyList()
        renderAll()
    }

    private fun refreshTasks(manual: Boolean) {
        if (SecureStore.token(this) == null) {
            tasksCache = emptyList()
            setRefreshSpinning(false)
            renderAll()
            return
        }
        isLoadingTasks = true
        lastLoadError = null
        setRefreshSpinning(true)
        if (!hasLoadedOnce) renderAll()

        refreshJob?.cancel()
        refreshJob = scope.launch {
            try {
                val tasks = withContext(Dispatchers.IO) {
                    TodoApi.allTasks(this@MainActivity, includeDone = true)
                }
                tasksCache = tasks
                ReminderScheduler.sync(this@MainActivity, tasks)
                hasLoadedOnce = true
                lastLoadError = null
                isLoadingTasks = false
                setRefreshSpinning(false)
                renderAll()
                updateWidgets()
                if (manual) toast("已同步最新待办")
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthExpiredException) {
                isLoadingTasks = false
                setRefreshSpinning(false)
                if (SecureStore.token(this@MainActivity) != null) {
                    refreshTasks(manual = false)
                    return@launch
                }
                handleAuthExpired()
            } catch (e: Exception) {
                isLoadingTasks = false
                setRefreshSpinning(false)
                lastLoadError = "加载失败：${e.message}"
                renderAll()
                if (manual) toast(lastLoadError!!)
            }
        }
    }

    private fun handleAuthExpired() {
        tasksCache = emptyList()
        hasLoadedOnce = false
        lastLoginError = "登录已过期，请重新登录"
        loginStatusMessage = lastLoginError
        renderAll()
        scope.launch { updateWidgets() }
    }

    private fun setRefreshSpinning(spinning: Boolean) {
        if (spinning) {
            if (refreshSpinner == null) {
                refreshSpinner = ObjectAnimator.ofFloat(headerRefreshIcon, View.ROTATION, 0f, 360f).apply {
                    duration = 800L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                }
            }
            if (refreshSpinner?.isRunning != true) refreshSpinner?.start()
        } else {
            refreshSpinner?.cancel()
            headerRefreshIcon.rotation = 0f
        }
    }

    // ---- 浏览器 Deep Link redeem 授权（安全流程完整保留）----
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
            toast("已忽略无效的设备认证链接")
            return
        }
        if (redeemInProgress) {
            toast("已有一个待确认的认证请求，先处理完它")
            return
        }
        val devId = DeviceKey.deviceId(this)
        if (devId == null) {
            AlertDialog.Builder(this, palette.dialogThemeRes)
                .setTitle("本机未登记设备")
                .setMessage("请先登录并在「浏览 → 设置」中将本机登记为可信设备，再重试浏览器认证。")
                .setPositiveButton("去设置") { _, _ ->
                    subPage = SubPage.Settings
                    renderAll()
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        redeemInProgress = true
        showRedeemLoading("正在核对浏览器登录请求来源…")
        scope.launch {
            // 接口未就绪/网络失败时 info=null：弹窗照常弹，但明确警告来源未知
            val info = try {
                withContext(Dispatchers.IO) { TodoApi.redeemInfo(nonce) }
            } catch (e: Exception) {
                null
            }
            dismissRedeemLoading()
            if (isFinishing || isDestroyed) {
                redeemInProgress = false
                return@launch
            }
            showRedeemConfirmDialog(devId, nonce, info)
        }
    }

    private fun showRedeemLoading(msg: String) {
        dismissRedeemLoading()
        redeemLoadingDialog = AlertDialog.Builder(this, palette.dialogThemeRes)
            .setTitle("浏览器登录授权")
            .setMessage(msg)
            .setCancelable(false)
            .show()
    }

    private fun dismissRedeemLoading() {
        try {
            redeemLoadingDialog?.dismiss()
        } catch (_: Exception) {}
        redeemLoadingDialog = null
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
        AlertDialog.Builder(this, palette.dialogThemeRes)
            .setTitle("授权浏览器登录？")
            .setMessage(msg.toString())
            .setCancelable(false)
            .setNegativeButton("取消") { _, _ ->
                redeemInProgress = false
                toast("已取消浏览器登录授权，未签名")
            }
            .setPositiveButton("确认授权") { _, _ ->
                authenticateUser(
                    onSuccess = { signRedeem(devId, nonce) },
                    onAbort = { reason ->
                        redeemInProgress = false
                        toast(reason)
                    }
                )
            }
            .show()
    }

    private fun signRedeem(devId: String, nonce: String) {
        showRedeemLoading("认证通过，正在用本机安全芯片认证浏览器…")
        scope.launch {
            try {
                withContext(Dispatchers.IO) { TodoApi.redeemBrowser(devId, nonce) }
                dismissRedeemLoading()
                showTodoSnackbar("✅ 已认证，回到浏览器即可进入")
                toast("✅ 已认证，回到浏览器即可进入")
            } catch (e: Exception) {
                dismissRedeemLoading()
                toast("设备认证失败：${e.message}")
            } finally {
                redeemInProgress = false
            }
        }
    }

    /**
     * 用户认证门：API 28+ 用 framework BiometricPrompt（强生物识别或锁屏凭据），
     * API 26/27 或无生物识别硬件时回落 Keyguard 锁屏确认。无锁屏直接拒绝——
     * redeem 签发的是长期登录态，不允许无任何认证就签名。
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
            CancellationSignal(),
            mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    if (errorCode in BIOMETRIC_FALLBACK_ERRORS) {
                        confirmViaKeyguard(keyguard, onSuccess, onAbort)
                    } else {
                        onAbort("已取消认证，未签名")
                    }
                }
            }
        )
    }

    private fun confirmViaKeyguard(
        keyguard: KeyguardManager,
        onSuccess: () -> Unit,
        onAbort: (String) -> Unit
    ) {
        @Suppress("DEPRECATION")
        val intent = keyguard.createConfirmDeviceCredentialIntent(
            "确认授权浏览器登录",
            "输入锁屏凭据后，才会用设备密钥签名"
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

    // ---- App 内自更新（GitHub Releases）----
    private fun checkUpdate(manual: Boolean) {
        if (checkingUpdate || downloadingUpdate) return
        checkingUpdate = true
        if (manual) {
            updateButtonText = "检查中…"
            renderSettingsPageIfVisible()
        }
        scope.launch {
            try {
                val info = withContext(Dispatchers.IO) { AppUpdater.checkLatest() }
                val current = AppUpdater.currentVersionCode(this@MainActivity)
                if (AppUpdater.isNewer(info.versionCode, current)) {
                    AlertDialog.Builder(this@MainActivity, palette.dialogThemeRes)
                        .setTitle("发现新版 ${info.tag}")
                        .setMessage(
                            "当前版本 v$current，新版 ${info.tag}。\n" +
                                "点「立即更新」在 App 内下载并覆盖安装，数据和登录保留。"
                        )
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
                if (!downloadingUpdate) updateButtonText = "检查更新"
                renderSettingsPageIfVisible()
            }
        }
    }

    private fun downloadAndInstall(info: AppUpdater.ReleaseInfo) {
        if (downloadingUpdate) return
        downloadingUpdate = true
        updateButtonText = "下载中 0%"
        renderSettingsPageIfVisible()
        toast("开始下载新版 ${info.tag}…")
        scope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    AppUpdater.download(this@MainActivity, info) { pct ->
                        runOnUiThread {
                            updateButtonText = "下载中 $pct%"
                            renderSettingsPageIfVisible()
                        }
                    }
                }
                if (AppUpdater.canInstall(this@MainActivity)) {
                    toast("下载完成，正在拉起安装")
                    AppUpdater.install(this@MainActivity, apk)
                } else {
                    getSharedPreferences("update", MODE_PRIVATE).edit()
                        .putString("pending_apk", apk.absolutePath).apply()
                    AlertDialog.Builder(this@MainActivity, palette.dialogThemeRes)
                        .setTitle("首次更新需授权一次")
                        .setMessage(
                            "新版已下载好。点「去授权」，在系统设置里允许" +
                                "「Willson 待办」安装未知应用，返回 App 后会自动继续安装。" +
                                "授权一次后，以后更新不用再授权。"
                        )
                        .setPositiveButton("去授权") { _, _ ->
                            try {
                                AppUpdater.openInstallPermissionSettings(this@MainActivity)
                            } catch (e: Exception) {
                                toast("打开设置失败：${e.message}")
                            }
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            } catch (e: Exception) {
                toast("更新失败：${e.message}")
            } finally {
                downloadingUpdate = false
                updateButtonText = "检查更新"
                renderSettingsPageIfVisible()
            }
        }
    }

    private fun renderSettingsPageIfVisible() {
        if (subPage == SubPage.Settings) renderSettingsPage()
    }

    // ---- 手机确认登录 / 设备签名登录 / 登出 / 设备登记 / 批准浏览器 ----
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
        loginStatusMessage = "正在发起登录…"
        renderAll()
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
                loginStatusMessage = lastLoginError
                renderAll()
            }
        }
    }

    private fun resumeLoginPolling(req: TodoApi.LoginRequest, immediate: Boolean) {
        lastLoginError = null
        loginStatusMessage = if (immediate) {
            "确认码 ${req.code}\n正在检查登录确认状态…"
        } else {
            formatPendingStatus(req)
        }
        renderAll()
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
                        loginStatusMessage = null
                        toast("登录成功")
                        refreshTasks(manual = false)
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
                        loginStatusMessage = lastLoginError
                        renderAll()
                        return@launch
                    } catch (e: Exception) {
                        val now = System.currentTimeMillis()
                        if (req.expiresAtMs > 0L && now >= req.expiresAtMs + 15_000L) {
                            SecureStore.clearPendingLogin(this@MainActivity, req.id)
                            lastLoginError = "登录失败：${e.message ?: "网络异常，请重新发起"}"
                            loginStatusMessage = lastLoginError
                            renderAll()
                            return@launch
                        }
                        if (isActivityStarted) {
                            loginStatusMessage = formatPendingStatus(req, retrying = true)
                            renderAll()
                        }
                        withTimeoutOrNull(2000L) { pollWakeup.receive() }
                        continue
                    }

                    when (result) {
                        is TodoApi.PollResult.Approved,
                        TodoApi.PollResult.AlreadyLoggedIn -> {
                            lastLoginError = null
                            loginStatusMessage = null
                            toast("登录成功")
                            refreshTasks(manual = false)
                            return@launch
                        }
                        TodoApi.PollResult.Expired -> {
                            SecureStore.clearPendingLogin(this@MainActivity, req.id)
                            lastLoginError = "登录请求已过期，请重新发起"
                            loginStatusMessage = lastLoginError
                            renderAll()
                            return@launch
                        }
                        TodoApi.PollResult.Pending -> {
                            val now = System.currentTimeMillis()
                            if (req.expiresAtMs > 0L && now >= req.expiresAtMs + 15_000L) {
                                SecureStore.clearPendingLogin(this@MainActivity, req.id)
                                lastLoginError = "等待确认超时，请重新发起"
                                loginStatusMessage = lastLoginError
                                renderAll()
                                return@launch
                            }
                            if (isActivityStarted) {
                                loginStatusMessage = formatPendingStatus(req)
                                renderAll()
                            }
                            withTimeoutOrNull(2000L) { pollWakeup.receive() }
                        }
                    }
                }
            } finally {
                if (pollingLoginId == req.id) {
                    loginPollJob = null
                    pollingLoginId = null
                    renderAll()
                }
            }
        }
    }

    private fun startDeviceLogin() {
        val devId = DeviceKey.deviceId(this)
        if (devId.isNullOrBlank()) {
            toast("本机尚未登记")
            return
        }
        if (deviceLoginInProgress) return
        deviceLoginInProgress = true
        lastLoginError = null
        loginStatusMessage = "正在使用设备私钥签名登录…"
        renderAll()
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val token = TodoApi.deviceLogin(devId)
                    SecureStore.saveTokenAndClearPending(applicationContext, token)
                }
                loginPollJob?.cancel()
                loginStatusMessage = null
                toast("设备签名登录成功")
                refreshTasks(manual = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastLoginError = "设备签名登录失败：${e.message}"
                loginStatusMessage = lastLoginError
            } finally {
                deviceLoginInProgress = false
                renderAll()
            }
        }
    }

    private fun confirmLogout() {
        AlertDialog.Builder(this, palette.dialogThemeRes)
            .setTitle("退出登录？")
            .setMessage("退出后会清空本地会话令牌（已登记的可信设备密钥仍保留，下次可一键签名重登）。")
            .setNegativeButton("取消", null)
            .setPositiveButton("退出登录") { _, _ ->
                SecureStore.clear(this)
                SecureStore.clearPendingLogin(this)
                loginPollJob?.cancel()
                tasksCache = emptyList()
                hasLoadedOnce = false
                lastLoginError = null
                loginStatusMessage = null
                renderAll()
                scope.launch { updateWidgets() }
                toast("已退出登录")
            }
            .show()
    }

    private fun registerCurrentDevice(rawName: String) {
        if (SecureStore.token(this) == null) {
            toast("请先登录")
            return
        }
        if (registeringDevice) return
        val name = rawName.ifBlank { Build.MODEL }
        registeringDevice = true
        renderSettingsPageIfVisible()
        scope.launch {
            try {
                val reg = withContext(Dispatchers.IO) {
                    val pubB64 = DeviceKey.publicKeySpkiBase64()
                    TodoApi.registerDevice(this@MainActivity, name, pubB64)
                }
                DeviceKey.saveDevice(this@MainActivity, reg.deviceId, reg.name, reg.fingerprint)
                settingsPage.setDeviceNameText(reg.name)
                toast("已登记设备「${reg.name}」")
            } catch (e: AuthExpiredException) {
                toast("登录已过期，请重新登录")
                handleAuthExpired()
            } catch (e: Exception) {
                toast("登记失败：${e.message}")
            } finally {
                registeringDevice = false
                renderSettingsPageIfVisible()
            }
        }
    }

    private fun approveBrowser(rawCode: String) {
        val devId = DeviceKey.deviceId(this)
        if (devId.isNullOrBlank()) {
            toast("请先登记本机为可信设备")
            return
        }
        val code = rawCode.trim()
        if (!Regex("^\\d{6}$").matches(code)) {
            toast("请输入 6 位确认码")
            return
        }
        if (approvingBrowser) return
        approvingBrowser = true
        renderSettingsPageIfVisible()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { TodoApi.approveBrowserLogin(devId, code) }
                settingsPage.clearApproveCode()
                toast("已签名批准浏览器登录")
            } catch (e: Exception) {
                toast("批准失败：${e.message}")
            } finally {
                approvingBrowser = false
                renderSettingsPageIfVisible()
            }
        }
    }

    // ---- 桌面小组件：添加与刷新 ----
    private fun requestPinWidget() {
        val mgr = AppWidgetManager.getInstance(this)
        if (!mgr.isRequestPinAppWidgetSupported) {
            toast("当前桌面不支持一键添加，请在桌面长按 → 小组件 → Willson 待办")
            return
        }
        val provider = ComponentName(this, TodoWidgetReceiver::class.java)
        val ok = mgr.requestPinAppWidget(provider, null, null)
        if (!ok) {
            toast("请在桌面长按 → 小组件 → Willson 待办 添加")
        }
    }

    private fun refreshWidgetsManually() {
        scope.launch {
            updateWidgets()
            toast("已通知桌面小组件刷新")
        }
    }

    private suspend fun updateWidgets() {
        try {
            val manager = GlanceAppWidgetManager(this)
            val ids = manager.getGlanceIds(TodoWidget::class.java)
            ids.forEach { TodoWidget().update(this, it) }
        } catch (_: Exception) { /* 无小组件时忽略 */ }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private companion object {
        val NONCE_REGEX = Regex("^[A-Za-z0-9_-]{20,64}$")
        const val REQ_CONFIRM_CREDENTIAL = 4101
        // BiometricPrompt 错误码中可回落锁屏确认的：HW_UNAVAILABLE=1、
        // LOCKOUT=7、LOCKOUT_PERMANENT=9、NO_BIOMETRICS=11、HW_NOT_PRESENT=12
        val BIOMETRIC_FALLBACK_ERRORS = setOf(1, 7, 9, 11, 12)
    }
}
