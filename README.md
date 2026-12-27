# Willson 待办（Pixel 真桌面小组件）

极简 Android App + Jetpack Glance 桌面小组件，连 brain.db 同源 API
`https://calendar.arm.202237.xyz/auth/todo/api/*`（与 PWA 同一套）。

## 功能
- 小组件：今日待办（含逾期）列表、点行一键勾选完成、⟳ 刷新、＋ 打开 App 新建
- App：手机确认登录、今日列表点选完成、新建今日待办
- 小组件系统刷新周期 30 分钟（Android 下限）；勾选/新建后立即刷新

## 鉴权
复用 auth-gate 现有手机确认登录：App 发起 `/api/auth/qr/start`，
微信/Telegram 收到确认链接，核对确认码批准后 App 拿到 `arm_gate_session`
会话令牌，用 Android Keystore AES-GCM 加密存本地（明文不落盘、allowBackup=false）。
会话 7 天滑动 / 30 天封顶，过期后小组件显示「点此登录」。
不新增服务器令牌、不改服务器。

## 安装
装 APK 后打开 App 登录，再桌面长按 → 小组件 → Willson 待办 → 今日待办。

## 构建
本地：JDK 17 + Android SDK 34，`gradle assembleDebug --offline`
（依赖走 CenShare 的本地 Maven 镜像 `.m2repo`，settings.gradle.kts 里指向它；
换机器构建时删掉那两行 maven 镜像即可在线解析）。
或 GitHub Actions：`.github/workflows/build.yml`，产物 artifact `willson-todo-apk`。

华为服务卡片为第二阶段，单独做。
