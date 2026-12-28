# Willson 待办（Pixel 真桌面小组件）

极简 Android App + Jetpack Glance 桌面小组件，连 brain.db 同源 API
`https://calendar.arm.202237.xyz/auth/todo/api/*`（与 PWA 同一套）。

## 功能
- 小组件（v10 按 Todoist 质感重做）：白/深底跟随 App 主题、头部今日+日期+计数+逾期数、红色圆形添加钮直达速记、扁平列表+发丝分隔线、圆形勾选圈按优先级/逾期配色点按完成（点标题打开 App）、到期/领域/提醒/重复小字、空状态与未登录态
- App：手机确认登录、今日列表点选完成、新建今日待办
- v10（1.9）：小组件 Todoist 质感重做（见上），其余功能不变
- v9（1.8）：删除进回收站（浏览页入口，恢复/彻底删除，删除可撤销）；新建/编辑可设提醒时间（本地 AlarmManager 通知，开机重排）与重复规则（每天/每周/每月）；字段契约 deleted_at / remind_at / repeat_rule，服务端未上线时客户端容错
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

## App 内自更新（v1.4 / versionCode 5 起）
- 启动自动检查 + 首页「检查更新」按钮：查本仓库 GitHub Releases 最新版，
  tag 形如 `v<versionCode>`，比本机 versionCode 大才提示。
- 点「立即更新」App 内下载 APK 到 cache，校验包名/版本号/签名证书与本机
  一致后经 FileProvider 拉起系统安装器覆盖安装，数据与登录保留。
- 首次自更新需在系统设置里允许本 App「安装未知应用」一次，之后不用再授权。
- 签名固定：CI 从 Actions Secrets（WILLSON_KEYSTORE_B64 /
  WILLSON_KEYSTORE_PASSWORD）注入 keystore 构建 release 包；密钥不进仓库。
  注意：v5 之前的 build-N 包是 CI 临时 debug 签名，每次证书都不同、无法
  覆盖安装；装 v5 前需先卸载旧版（卸载会清登录与设备登记，装完重新登录
  并重新登记本机），v5 起同证书，之后全走 App 内自更新。
- 发版：递增 `app/build.gradle.kts` 的 versionCode/versionName，推 main，
  Actions 自动构建并发布 Release `v<versionCode>`。
