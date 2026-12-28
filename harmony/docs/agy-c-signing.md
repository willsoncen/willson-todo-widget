# 鸿蒙待办卡片探针 C 路：签名安装 + 工程骨架 + HTTPS 回写验证

> 对象：cen，nova 14 Pro + MatePad（HarmonyOS 7），自用不上架。探针只证伪一件事：双机桌面卡片点击 → HTTPS 回写服务端 → 3 秒内回显，杀进程/锁屏后仍成立。
> 方法：Antigravity CLI（gemini-4-neon-xhigh）出方案，Edison 用华为官方文档逐项核实后收敛；与原调研 `agy-neon-xhigh-raw.md` 冲突处以本文裁决为准。官方链接见文末。

## 0. 裁决先行（质疑原调研三处）

| 存疑点 | 原调研 | 核实结论 | 探针做法 |
|---|---|---|---|
| 自动签名有效期 | 约 180 天 | **错。**华为官方：实名开发者调试证书 **1 年**，未实名 **14 天**；证书过期不能延期，依赖它的 Profile 同步失效。180 天无官方出处，疑旧帖/混淆。 | 先实名，再申请，拿到 `.cer` 当天记到期日（AGC 页面/DevEco 签名详情悬停可见）。 |
| 双机 Profile / 自动签名 | 默认只签单机、切双机覆盖、月度 150 次上限 | **半对半错。**官方明确：跨设备/多台调试设备、断网调试、多人共享密钥、Kit 指纹场景**须手动签名**；单台设备才建议自动签名。但官方也写：多台同时连接时自动签名会把多台设备信息写入（Profile），26.0.0 起 AGC 已注册设备也可开始自动签名。所以双机自动签名**有条件可行、但不稳**：日后只插一台触发重签，另一台 UDID 是否被挤出、密钥指纹是否漂移，均无官方保证。**月度 150 次：查无官方依据，不采信**（官方公开配额是数量类：每账号调试证书 ≤3 个、每年注册设备 ≤100 台、单应用 Profile ≤100 个）。 | **直接手动签名**：一份调试 Profile 同时勾双机 UDID，本地 `.p12` 自管。一次多花约 15 分钟，换双机同装同一份 HAP、指纹稳定、离线可复现。自动签名只作单机冒烟兜底。 |
| API / DevEco 版本 | HarmonyOS 7 = API 26 / DevEco 26.x | **方向对，细节补全。**官方版本表：26.0.1（2026-11-30）标 "Use as required"，26.0.0 Release 标 **"Recommended for use"**；6.1.1(24) 是上一代。API 26 起版本号改语义化字符串 `"26.0.0"`（旧版如 `"6.0.0(20)"`，写错格式报构建错误 00306042）。**26.0.1 起新增签名配置默认存工程 `.sign/sign-config.json5`**，`build-profile.json5` 里旧 `signingConfigs` 仍生效，同名时 `.sign/` 优先——手改 build-profile 不生效的坑就来自这里。 | **装 DevEco Studio 26.0.0 Release（Win/Mac）**，签名只维护 `build-profile.json5` 一处。若下载页只有 26.0.1 也能用，但记住签名可能落在 `.sign/sign-config.json5`，两处不要同名并存，`.sign/` 加 `.gitignore`。 |

`compatibleSdkVersion` 定法：先实测双机（设置→关于本机看系统/API 版本，DevEco 设备管理交叉确认；`hdc shell param get const.ohos.apiversion` 可作辅助，键名以真机输出为准）。
- 双机都是 HarmonyOS 7：`compatibleSdkVersion` 与 `targetSdkVersion` 都写 `"26.0.0"`，零兼容包袱。
- 一台更低（如 HarmonyOS 6）：`compatibleSdkVersion` 按**较低那台**写（如 `"6.0.0(20)"`），否则低版本机装不上（9568297）；代码只用低版本已有 API，新 API 加能力判断。能 OTA 升到 7 就先升，成本最低。

## 1. 一步一步：从零到双机装上同一 HAP

约定：包名全程逐字一致，示例 `com.cen.todoprobe`（不要用 `com.example.*`；至少三段、字母开头）。签名材料放工程内 `signing/` 并立刻写进 `.gitignore`；密码只进密码管理器。

### 第 1 步 实名
1. 登录华为开发者联盟 / AppGallery Connect（AGC），完成**个人实名认证**。没实名就先停——14 天证书不值得开工。

### 第 2 步 装 DevEco 并建/导入工程
1. Win/Mac 装 **DevEco Studio 26.0.0 Release**，首次启动按向导下 HarmonyOS SDK 26.0.0 等组件；本机系统时间与北京时间一致（官方提醒：不一致自动签名会失败，手动也别给自己埋雷）。
2. 新建：`File > New > Create Project` → 选 **Application** → **Empty Ability** → Next → Project name 自定、**Bundle name 填 `com.cen.todoprobe`**、Save location 用纯英文路径、**Compatible SDK 选 26.0.0**（或按上面低版本规则）→ Finish。Stage 模型、单 `entry` 模块即可。
3. 导入已有工程：`File > Open` 选工程根目录（含 `build-profile.json5` 的那层），等 Sync 完成；若提示 SDK/工具链版本不符，先对齐到 26.0.0 再改代码。

### 第 3 步 双机开调试、拿 UDID
两台分别做：
1. 设置→关于本机，连续点「软件版本」开启开发者模式（按提示输锁屏密码）。
2. 设置→系统和更新→开发人员选项，打开 **USB 调试**（菜单文案以 HarmonyOS 7 实机为准）。
3. 数据线连电脑，弹窗选传输文件/始终允许。`hdc` 在 DevEco SDK 的 `sdk/default/openharmony/toolchains` 下，把该目录加进 PATH 后：
```bash
hdc list targets            # 记下两台各自的 connect-key；[Empty] 就是没连上
hdc -t <手机key> shell bm get --udid
hdc -t <平板key> shell bm get --udid
```
4. UDID 是 64 位字母数字串，标注好哪条是 nova 14 Pro、哪条是 MatePad。单台连接时可省略 `-t`，双机同时连必须带 `-t`。

### 第 4 步 AGC 建应用（同 bundleName）
1. AGC→我的项目→新建项目（如 TodoProbe）→添加应用：平台 HarmonyOS，包名 **`com.cen.todoprobe`**，设备类型勾手机+平板。
2. 自用探针不填上架信息、不提审。包名建后不可改，填错只能重建应用。

### 第 5 步 DevEco 生成密钥和 CSR
1. `Build > Generate Key and CSR`。
2. 新建 keystore：保存为 `signing/todoprobe.p12`，设 Store password（≥8 位、至少两类字符）、Alias（如 `todoprobe_debug`）；高级设置 Validity 建议 ≥25 年（这是本地密钥有效期，不是 `.cer` 的 1 年，别混）。
3. 下一步生成 CSR，保存 `signing/todoprobe.csr`。
4. **立刻备份** `.p12` + 两个密码 + Alias 到密码管理器。`.p12` 丢了 = 身份换人，后面只能卸载重装。

### 第 6 步 AGC 申请调试证书
1. AGC→「证书、APP ID 和 Profile」→证书→新增：类型**调试证书**，上传 `todoprobe.csr`。
2. 下载 `.cer` 存 `signing/debug.cer`，记下到期日（实名应为约 1 年后），日历设到期前 30 天、7 天两个提醒。

### 第 7 步 AGC 注册双机
1. 同入口→设备→添加设备，分别填两条 UDID，类型手机/平板，名称写清机型。

### 第 8 步 AGC 申请调试 Profile（关键：双机同勾）
1. 同入口→Profile→添加：应用选 `com.cen.todoprobe`，类型**调试**，证书选第 6 步的调试证书。
2. **设备列表同时勾选 nova 14 Pro 和 MatePad**。本探针只有普通网络权限，不勾受限 ACL。
3. 下载 `.p7b` 存 `signing/todoprobe_dual_debug.p7b`。Profile 里写死了包名+证书+设备白名单，任一对不上都装不上。

### 第 9 步 DevEco 配置手动签名
1. `File > Project Structure > Project > Signing Configs`，**取消勾选** Automatically generate signature（及 Associate with registered application）。
2. 填：Store file=`signing/todoprobe.p12`、Store password、Key alias=`todoprobe_debug`、Key password、Sign alg=`SHA256withECDSA`（固定值）、Profile file=`.p7b`、Certpath file=`.cer` → Apply。
3. 密码由 IDE 加密回填进配置，**不要手写明文密码**；路径支持相对工程根目录。五件套（p12/密码/别名/p7b/cer）必须配套，错一即签名失败。

### 第 10 步 构建 signed HAP
- IDE：`Build > Build Hap(s)/APP(s) > Build Hap(s)`；或工程根目录 `./hvigorw assembleHap --mode module -p product=default -p buildMode=debug`。
- 产物认准 **`entry/build/default/outputs/default/entry-default-signed.hap`**（带 `-signed`）。只有 unsigned 说明签名没配上，先查 `products[].signingConfig` 是否指向 `default`。

### 第 11 步 hdc 双机安装同一份 HAP
```bash
hdc list targets
hdc -t <手机key> install -r entry/build/default/outputs/default/entry-default-signed.hap
hdc -t <平板key> install -r entry/build/default/outputs/default/entry-default-signed.hap
```
两台都回 `install bundle successfully.` 才算过。装完各手动点开一次主 App（首启初始化，也确认不闪退）。

### 第 12 步 双机添加卡片
每台任选一种：长按应用图标→服务卡片→选 `2*4`（平板可 `4*4`）→添加到桌面；或桌面双指捏合→服务卡片→找本应用→添加。添加后 ≤3 秒应刷出真实待办（或探针的测试行+服务端时间戳），无白屏。

## 2. 工程骨架配置（完整示例）

原则：以 DevEco 26.0.0 新建工程模板为底，只改下面字段；模板自带字段（如图标资源名、入口 action）不要凭示例覆盖。`$string:*` 引用的词条要在对应 `string.json` 里补齐。

### 2.1 `build-profile.json5`（工程根）
```json5
{
  "app": {
    "signingConfigs": [
      {
        "name": "default",
        "type": "HarmonyOS",
        "material": {
          "certpath": "./signing/debug.cer",
          "keyAlias": "todoprobe_debug",
          "keyPassword": "<由DevEco界面填入的加密串，勿手写明文>",
          "profile": "./signing/todoprobe_dual_debug.p7b",
          "signAlg": "SHA256withECDSA",
          "storeFile": "./signing/todoprobe.p12",
          "storePassword": "<由DevEco界面填入的加密串，勿手写明文>"
        }
      }
    ],
    "products": [
      {
        "name": "default",
        "signingConfig": "default",
        "compatibleSdkVersion": "26.0.0",
        "targetSdkVersion": "26.0.0",
        "runtimeOS": "HarmonyOS",
        "buildOption": {
          "strictMode": {
            "caseSensitiveCheck": true,
            "useNormalizedOHMUrl": true
          }
        }
      }
    ],
    "buildModeSet": [{ "name": "debug" }, { "name": "release" }]
  },
  "modules": [
    {
      "name": "entry",
      "srcPath": "./entry",
      "targets": [{ "name": "default", "applyToProducts": ["default"] }]
    }
  ]
}
```
- `products[].signingConfig` 缺失会静默出未签名包（装时报 9568320），这是最坑的一行。
- 若模板自带 `compileSdkVersion`，保持模板的 `"26.0.0"`；三者关系 compatible ≤ target ≤ compile。
- 加密串也不是可公开信息：含签名配置的文件不要推公开仓库；`signing/`、`.sign/` 都进 `.gitignore`。

### 2.2 `AppScope/app.json5`
```json5
{
  "app": {
    "bundleName": "com.cen.todoprobe",
    "vendor": "cen",
    "versionCode": 1000000,
    "versionName": "1.0.0",
    "icon": "$media:layered_image",
    "label": "$string:app_name"
  }
}
```
`icon` 以模板实际资源名为准（常见 `layered_image`/`app_icon`）；`versionCode` 每次覆盖安装只增不减。

### 2.3 `entry/src/main/module.json5`
```json5
{
  "module": {
    "name": "entry",
    "type": "entry",
    "description": "$string:module_desc",
    "mainElement": "EntryAbility",
    "deviceTypes": ["phone", "tablet"],
    "deliveryWithInstall": true,
    "installationFree": false,
    "pages": "$profile:main_pages",
    "abilities": [
      {
        "name": "EntryAbility",
        "srcEntry": "./ets/entryability/EntryAbility.ets",
        "description": "$string:EntryAbility_desc",
        "icon": "$media:layered_image",
        "label": "$string:EntryAbility_label",
        "startWindowIcon": "$media:startIcon",
        "startWindowBackground": "$color:start_window_background",
        "exported": true,
        "skills": [
          {
            "entities": ["entity.system.home"],
            "actions": ["action.system.home"]
          }
        ]
      }
    ],
    "extensionAbilities": [
      {
        "name": "EntryFormAbility",
        "srcEntry": "./ets/entryformability/EntryFormAbility.ets",
        "label": "$string:EntryFormAbility_label",
        "description": "$string:EntryFormAbility_desc",
        "type": "form",
        "metadata": [
          { "name": "ohos.extension.form", "resource": "$profile:form_config" }
        ]
      }
    ],
    "requestPermissions": [
      { "name": "ohos.permission.INTERNET" },
      { "name": "ohos.permission.GET_NETWORK_INFO" }
    ]
  }
}
```
- `deviceTypes` **必须同时有 phone 和 tablet**，漏 tablet 平板装不上/卡片不可选。
- `skills.actions` 以新建模板生成的为准，别照示例改。
- 两个网络权限都是普通权限、无弹窗；不要顺手加受限权限，会触发 9568289。

### 2.4 `entry/src/main/resources/base/profile/form_config.json`
严格 JSON：无注释、无尾逗号。
```json
{
  "forms": [
    {
      "name": "todo_widget",
      "displayName": "$string:todo_widget_display_name",
      "description": "$string:todo_widget_desc",
      "src": "./ets/widget/pages/TodoCard.ets",
      "uiSyntax": "arkts",
      "window": { "designWidth": 720, "autoDesignWidth": true },
      "colorMode": "auto",
      "isDynamic": true,
      "isDefault": true,
      "updateEnabled": true,
      "updateDuration": 1,
      "defaultDimension": "2*4",
      "supportDimensions": ["2*4", "4*4"]
    }
  ]
}
```
- `isDynamic: true` 是点击回写（`postCardAction` message → `onFormEvent`）的前提，静态卡片做不了。
- `updateDuration: 1` = 每 30 分钟定时刷新；它与 `scheduledUpdateTime` 互斥（前者 >0 时后者失效），所以示例不写后者。定时刷新有每日配额且息屏/不可见会延迟，手动刷新按钮要当一等交互。
- 不做 `2*2`：塞不下标题+勾选热区，易误触。

## 3. HTTPS 回写验证清单（探针证伪标准）

防假通过：**不许只看卡片变色**。每项同时核三处——服务端日志收到请求、服务端数据已落库、卡片按服务端响应回显。日志：`hdc -t <key> hilog | grep -iE "TodoCard|EntryFormAbility|Form"`，与服务端时间戳对齐。回写协议须提交显式目标状态+请求 ID（如 `{taskId, targetDone, requestId, expectedVersion}`），禁止裸 `toggle`；单次 POST 直接返回最新列表（卡片进程约 10 秒被回收，超时压到连接 3s/读取 4s，不许 POST 后再串行 GET）。

| # | 场景 | 操作 | 通过标准 | 失败先查 |
|---|---|---|---|---|
| 1 | 双机点击回写 | 手机、平板各点一条勾选，记点击/服务端收包/卡片回显三时刻 | 双机均 ≤3 秒：HTTPS 2xx、落库、回显正确；另一台手动刷新可见变更 | `onFormEvent` 进没进；TLS 证书是否公网可信（自签必挂）；`updateForm` 的 formId 与卡片数据键名是否一致 |
| 2 | 杀进程 | 划掉后台+设置里强制停止，不打开 App 直接点卡片 | 系统冷拉卡片扩展进程，≤3 秒落库回显，Token 不丢 | Token/地址是否只存内存；初始化是否只写在主 Ability（卡片冷启不走它）；异步请求是否未完就被回收 |
| 3 | 锁屏/息屏 | 短锁 1 分钟、长息屏 ≥15 分钟各一次，解锁直接点 | 解锁后点击一次成功（≤3 秒或网络恢复后成功），无永久假死 | HTTP 超时设置；是否复用息屏前旧连接；解锁瞬间 Wi-Fi 重连的首次失败能否重试恢复 |
| 4 | 重启首解锁 | 重启→首次解锁→不打开主 App，先看卡片再点 | 卡片不空白，点击冷拉成功回写 | 凭据存储在首解锁后可读（AssetStore 用 DEVICE_FIRST_UNLOCKED，别用 DEVICE_UNLOCKED）；formId 是否持久化；解锁前读失败是否把空值写回 |
| 5 | 断网 | 飞行模式点勾选等 5 秒，再关飞行重试 | 断网不误标完成（乐观 UI 必须回滚）+明确失败提示不崩；恢复后再点成功 | 漏 catch；失败分支没调 `updateForm` 回滚；无超时卡 loading |
| 6 | 401 | 服务端吊销该机 Token 后点击 | 不误标、不死循环重试，提示认证失效可跳主界面重配 | 只捕网络异常没判状态码；自动无限重发 |
| 7 | 409 | 双机停在同一旧版本，手机先改成功，平板带旧版本提交 | 平板不覆盖手机结果，按响应附带最新列表纠正回显 | 服务端版本校验；客户端把 409 当崩溃 |
| 8 | 500 | 服务端模拟 500（含非 JSON 错误页） | 保持原状态/回滚+提示，不崩，恢复后重试成功 | 未判 2xx 就解析 JSON |
| 9 | 重复点击幂等 | 服务端加 1.5–2 秒延迟，1 秒内连点同一条 3–5 次；同请求重放一次 | 只生效一次目标状态，不来回翻转；重放返回成功不报错 | 客户端 in-flight 防重锁；服务端 requestId 去重 |

**证伪线（半天探针）**：双机任一台无法稳定跑通「点击→3 秒落库回显」或「杀进程/锁屏解锁后再点仍成功」，先停，不投入正式开发；先分清是签名、卡片生命周期还是网络问题再决定。

## 4. 常见错误排查（官方码表核实版）

先看 `hdc install` 输出的完整 `code:` + 英文 `error:` 原文，再对表：

| 现象/码 | 含义（官方） | 处理 |
|---|---|---|
| `hdc list targets` = `[Empty]` / Unauthorized | 没连上/未授权 | 数据线（非纯充电）、USB 调试开、解锁点始终允许；`hdc kill -r` 后重查；关模拟器避免抢设备 |
| 9568320 `no signature file` | 装的是未签名 HAP | 装 `-signed.hap`；查 `products[].signingConfig` 是否缺失 |
| 9568322 `signature verification failed due to not trusted app source` | 三选一：用了发布 Profile / Profile 与 `.cer` 不配套 / **签名里没有该机 UDID** | 换调试 Profile；AGC 核 Profile 关联证书与本地 `.cer` 一致；核双机 UDID 已勾进 Profile，重下 `.p7b` 后 Clean 重编 |
| 9568286 `install provision type not same` | 新包 Profile 类型与已装包不同（如调试↔发布混装） | 统一调试签名；或先卸载旧包再装 |
| 9568332 `install sign info inconsistent` | 新旧包签名不一致（换了密钥/APP ID） | 先卸载旧包（注意隐私空间也要卸）再装；本地数据与桌面卡片会丢，Token 重填 |
| 9568289 `grant request permissions failed` | 申请了高于 normal 的权限（API 18+ 会打印权限名） | 探针只留 INTERNET/GET_NETWORK_INFO；确需受限权限须走 AGC ACL 并重下 Profile |
| 9568297 `older sdk version in the device` | 设备系统低于包的 compatible | 按低版本机下调 `compatibleSdkVersion` 或升级设备；确认 `runtimeOS: HarmonyOS` |
| 构建期 BundleName not match | `app.json5` 包名与签名 Profile 包名不一致 | 三处逐字对齐：AGC 应用、`app.json5`、Profile；改包名=重申请 Profile |
| 手机能装、平板不能 | 多半 `deviceTypes` 漏 `tablet` 或 AGC 设备类型没勾平板 | 补 `tablet` 重编；核 AGC 应用与设备注册类型 |
| 装成功但桌面找不到卡片 | form 注册/配置问题 | 查 `extensionAbilities` 的 `type:"form"` 与 `$profile:form_config`；form_config 是否合法 JSON、`src` 路径与 `.ets` 一致、`$string` 词条齐；先打开一次 App；看 hilog 的 FormMgr |
| 应用提示过期/装不上且临近到期日 | 调试证书过期（Profile 同步失效） | 按第 5 节续签，不要反复重装旧包 |

## 5. 签名过期续签 SOP

1. **不能延期**：到期前 30 天动手。复用原 `.p12`+同一 Alias 重新导出 CSR（或复用原 CSR）→ AGC 申请新调试证书 → **必须同步新建调试 Profile**（关联新证书+重新勾双机）→ 下载新 `.cer`/`.p7b` 替换 `signing/` 同名文件 → DevEco 签名配置确认指向新文件 → Clean 重编。
2. 先试覆盖安装 `hdc -t <key> install -r ...-signed.hap`：同密钥续签通常可覆盖，数据与桌面卡片保留。
3. 若报 9568332（签名不一致，多因 `.p12` 丢失换了密钥）：卸载重装，代价是本地 Token/缓存清空、桌面卡片重添（formId 变化）。所以服务端地址/Token 重配要做得省事（粘贴配置串），最坏 1 分钟恢复。
4. 证书配额注意：每账号调试证书 ≤3 个，过期证书可能仍占名额，申请新证前先在 AGC 清理无用旧证。
5. 续签后把新到期日更新进日历提醒，并双机各点一次卡片验证回写仍通。

## 6. 官方出处（2026-12-28 核实）

- 版本表（26.0.1 / 26.0.0 Recommended）：https://developer.huawei.com/consumer/en/doc/doccenter-release-notes/overview-allversion
- 配置调试签名（自动/手动分工、26.0.1 签名落盘变更）：https://developer.huawei.com/consumer/cn/doc/doccenter-deveco-studio/ide-signing
- 自动签名（多机同时连接、26.0.0 已注册设备）：https://developer.huawei.com/consumer/en/doc/HarmonyOS-Guides/ide-signing-auto
- 手动签名（Generate Key and CSR、配置字段）：https://developer.huawei.com/consumer/en/doc/HarmonyOS-Guides/ide-signing-manual
- 调试证书有效期（实名 1 年/未实名 14 天）：https://developer.huawei.com/consumer/cn/doc/App/agc-help-debug-cert-0000002283256797
- 注册设备与 UDID 获取（100 台/年、`bm get --udid`、`-t`）：https://developer.huawei.com/consumer/en/doc/app/agc-help-add-device-0000002283189937
- hdc 命令（install/-r/uninstall）：https://developer.huawei.com/consumer/en/doc/doccenter-capabilities/hdc
- bm 错误码（9568286/9568289/9568297/9568320/9568322/9568332）：https://developer.huawei.com/consumer/en/doc/doccenter-capabilities/bm-tool
- 创建工程：https://developer.huawei.com/consumer/en/doc/harmonyos-guides/ide-create-new-project
- app.json5 / module.json5 配置：https://developer.huawei.com/consumer/cn/doc/harmonyOS-guides/app-configuration-file/ ；https://developer.huawei.com/consumer/en/doc/harmonyos-guides-V2/module-configuration-file-0000001427744540-V2
- 添加服务卡片到桌面：https://consumer.huawei.com/cn/support/content/zh-cn15964958/

未核实/待真机确认：双机自动签名重签是否挤出另一台 UDID（故不采用）；`const.ohos.apiversion` 在 HarmonyOS 7 的实际输出；AGC 控制台中文菜单文案以页面为准。
