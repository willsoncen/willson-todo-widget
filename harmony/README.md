# Willson 待办鸿蒙卡片探针（ArkTS）

目标：半天证伪——双机（nova14 Pro + MatePad）桌面 2x4 卡片点击勾选，
3 秒内经 HTTPS 回写 brain.db 并回显；杀进程/锁屏解锁后再点依然成功。
任一台跑不通就止损，保留 CalDAV 只读，不投入正式版。

工程：`project/`（Stage 模型，单 entry HAP，bundleName `cn.cen.willsontodo.harmony`）
- 主界面：手机确认登录（微信/Telegram 批准）、今日列表勾选、快速添加、刷新
- 服务卡片：2x4（兼 4x4）动态卡片，点圆圈勾选完成、点标题打开 App、⟳ 手动刷新
- 数据：复用现有 API，不改服务端
  - 登录 `POST https://auth.arm.202237.xyz/api/auth/qr/start` → 轮询 `/api/auth/qr/status` 拿 `arm_gate_session` Cookie
  - 列表 `GET https://calendar.arm.202237.xyz/auth/todo/api/tasks?include_done=1`
  - 完成 `POST /auth/todo/api/tasks/{id}/complete`
  - Cookie 存 preferences，主/卡片进程共享；服务端轮换 Cookie 自动保存

## cen 操作步骤

1. 电脑装 DevEco Studio 26.0.0 Release（Win/Mac），登录华为账号，
   确认开发者实名已完成（实名调试证书 1 年，未实名只有 14 天）。
2. DevEco 打开 `project/` 目录，等同步完成；工程已按 HarmonyOS 7 / API 26.0.0 配置。
   若一台系统更低，先 OTA 升到 7，或把 compatibleSdkVersion 改按较低那台。
3. 双机开开发者模式 + USB 调试，USB 连电脑，DevEco 设备列表能看到两台。
   查 API 版本（可选）：`hdc shell param get const.ohos.apiversion`
4. 签名：双机直接走手动签名（自动签名双机不稳）。按 agy-c-signing.md 第 3-9 步：
   双机拿 UDID → AGC 建应用（包名逐字填 cn.cen.willsontodo.harmony）→
   DevEco 生成 .p12/CSR → AGC 调试证书 → 注册双机 →
   调试 Profile 同时勾双机 UDID → DevEco 取消自动签名、填手动签名五件套。
   单机冒烟可先自动签名，正式双机同装一份 signed HAP 用手动。
5. 选设备点 Run，分别装到 nova14 Pro 和 MatePad，桌面出现「Willson待办」。
6. 两台分别打开 App → 点「手机确认登录」→ 微信/Telegram 点批准 →
   显示今日待办即登录通。先在 Pixel/OS 建一条今日测试待办。
7. 桌面长按 → 服务卡片 → 找到「今日待办」→ 添加 2x4（MatePad 可试 4x4）。
8. 探针验证（双机各做一遍）：
   - 卡片点测试待办的圆圈 → 3 秒内该条消失；Pixel/OS 刷新确认已完成。
   - 划掉 App 主进程 → 卡片点刷新/再勾一条 → 依然成功。
   - 锁屏 → 解锁 → 卡片勾选 → 依然成功。
   - 飞行模式点勾选 → 卡片回滚显示离线；关飞行模式点 ⟳ 恢复。
9. 结果告诉 Edison：哪台、哪步、报错原文/截图。日志：`hdc hilog | grep -E "WillsonTodo|FormMgr"`

## 已验证（Edison 侧，2026-12-28）

- 未登录 `GET /auth/todo/api/tasks` → 302 跳 auth-gate 登录（接口在、需 Cookie）。
- 未登录 `POST .../tasks/probe/complete` → 302（回写口需登录，不裸奔）。
- `POST /api/auth/qr/status` 假 id → `{"ok":true,"status":"expired"}`，
  与 App 轮询过期处理一致。未触发 qr/start，避免给 cen 发推送。
- 工程全部 json/json5 配置可解析；ArkTS 代码未编译验证（本机无 DevEco），
  首次编译报错把原文发 Edison 修。

## 已知取舍

- 不做新建分类/编辑/删除/提醒/重复（探针只验卡片回写闭环；主界面快速添加仅今日）。
- 卡片定时刷新 30 分钟一档（updateDuration=1），手动 ⟳ 是一等交互。
- Cookie 明文存应用沙箱 preferences（个人自用；正式版再评估 AssetStoreKit）。
- 图标暂借 CenShare 图标占位。
