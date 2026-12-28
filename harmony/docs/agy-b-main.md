# B 路：极简主界面 + ApiClient / AuthStore（agy 生成，Edison 质疑收敛版）

> 来源：`agy --model gemini-4-neon-xhigh --effort xhigh` 生成后经 Edison 逐文件审阅修订。**未在 DevEco 编译、未真机验证**，首次 Build Hap 是第一道门，不要把本文当已验证代码。

## Edison 裁决（与原稿不同处 / 必须知道的边界）

1. **先前调研的静态 Scoped Token 方案已被现有 QR + `arm_gate_session` 全权 cookie 取代**，安全口径随之变差：这枚 cookie 等价全网关权限。探针可接受，正式版优先考虑服务端发最小权限 token（只读今日+勾选完成），那能同时消掉 1024B 分流、轮换竞态、跨子域手动带 cookie 三个复杂度源。
2. **GSKV 明文兜底只许探针**：cookie >1024B 时原稿把全权凭据明文落 GSKV 沙箱文件。真机若测出超长，正式版必须 HUKS 加密后落 GSKV 或改服务端 token，不许明文长期跑。状态行会显示后端与字节数，探针第一件事就是看这个数。
3. **XML 降级路径等于探针不通过**：HarmonyOS 7 预期 GSKV 可用；若 `isUsingGskv()` 为 false，XML 模式多进程不安全，卡片进程读不到/读旧值，不要靠它上卡片，先查设备/API 版本。
4. **Edison 已修原稿 5 处**：卡片超时 4500+5500=10s 顶满窗口改 3000+4000；`priority` 原稿只显示不排序，已加排序；无 due/解析失败的已完成任务原稿常驻列表，已过滤（今日已完成仍显示沉底）；401 清会话加竞态守卫（旧请求 401 不误清已轮换的新 cookie）；`qr/status` 以 401/404/410 表达终态时原稿当网络波动退避 5 次，已改立即停并提示重取。
5. **未核实断言（agy 给出、Edison 未独立验证，真机/编译时核对）**：AssetStore 错误码 `24000002`=不存在、`24000005`=锁屏状态不匹配的语义；GSKV 单 Value 16MB 上限；`HttpResponse.cookies` 的 Netscape 格式假设；`getUIContext().getHostContext()` 在 API 26 的可用性；`Record<string,Object>`+`Object.keys`+`JSON.parse` 断言在 ArkTS 严格模式下是否过编译。编译报错大概率集中在这几处，均为单点收口、好改。
6. **体量警告**：四文件约 2700 行，对半天探针偏重（防御式解析占大头）。价值在未确认项全部单点收口（`QR_STATUS_SECRET_MODE`、`extractRawTaskArray`、`isTaskStatusDone`、`parseDueValue`）；真机核对完响应形状后应删掉用不上的防御分支，别让探针代码原样变正式版。
7. 快速添加发送 `due:''`/`domain:''` 空串，服务端是否接受未确认，验证清单第 4 步覆盖；若 4xx，改 `createTask` 只带非空字段。

---

# HarmonyOS 个人待办探针（范围 B）：极简主界面 + ApiClient / AuthStore

## 1. 架构取舍与安全结论

### 1.1 安全口径（全权凭据）
- `arm_gate_session` 是全权 gate 会话 Cookie，不是最小权限静态 Token，泄露等价于暴露 `arm` 网关下全部能力。
- 凭据分级存储策略：**优先 `AssetStoreKit`（硬件/系统密钥库隔离加密），超 1024 字节时降级到 `GSKV Preferences`（应用沙箱文件级隔离）**。
- `AssetStoreKit` 配置 `IS_PERSISTENT: false`（卸载应用即清凭据，且无需额外系统持久化权限）与 `ACCESSIBILITY: DEVICE_FIRST_UNLOCKED`（**禁止用 `DEVICE_UNLOCKED`**，否则锁屏后桌面卡片进程 `FormExtensionAbility` 定时/后台刷新触发 `asset.query` 会报 `24000005` 锁屏状态不匹配；`DEVICE_FIRST_UNLOCKED` 在冷启动首次解锁前保持锁闭，首次解锁后锁屏刷新可读）。
- 全链路禁止 `hilog` 打印 `arm_gate_session` 明文、完整 `Set-Cookie` / `Cookie` 头、`code` 确认码、`poll_secret` / `secret` 以及登录接口原始响应体；仅记录字节长度、后端类型、HTTP 状态码与脱敏错误码。

### 1.2 AuthStore 选型与 AssetStore / GSKV 取舍表

| 维度 | AssetStoreKit (`@kit.AssetStoreKit`) | GSKV Preferences (`@kit.ArkData`, API 18+) | 本探针用法 |
| :--- | :--- | :--- | :--- |
| 跨进程读写 | 同应用签名/UID 跨进程共享（主进程与 `FormExtensionAbility` 可共用） | 原生支持多进程并发、实时落盘（`XML` 模式不支持多进程并发） | 两者均可跨进程；先校验 `isStorageTypeSupported(GSKV)` |
| 加密与边界 | 系统关键资产库 + 硬件密钥保护，支持锁屏访问策略 | 应用沙箱隔离 + 系统文件加密，无单条硬件访问控制 | `<= 1024B` 必走 AssetStore；`> 1024B` 降级 GSKV（若真机确认超长，范围 C 应改用 HUKS 加密后再落 GSKV 或分段存 Asset） |
| 长度上限 | `SECRET` 严格上限 **1024 字节**（UTF-8） | 单 Value 上限 16 MB（整体建议 <= 50 MB） | 写入前以 `TextEncoder` 实测字节长度分流 |
| 轮换写频率 | IPC + 加解密开销较高，适合低频写 | 轻量 KV 实时落盘，适合元数据与高频读写 | 仅在 Cookie 值真实变化时触发写入，避免无效轮换 IO |
| Context 依赖 | 不依赖 `Context`（按调用方 UID/Bundle 隔离） | 必须注入 `common.Context` | `AuthStore` 构造函数统一接收 `common.Context`；`EntryAbility` 与 `FormExtensionAbility` 各自传 `this.context`，**严禁假设 `AppStorage` 跨进程** |

**双路径一致性防分裂设计**：
- GSKV 固定存放元数据指针：`session_backend`（`'asset' | 'gskv' | 'none'`）、`session_updated_at`、`session_last_req_ts`、`session_byte_length`，以及超长时才写入的 `session_cookie_fallback`。
- 写 `<= 1024B`：先写 AssetStore（遇 `24000003` 转 `asset.update`），成功后删除 `session_cookie_fallback` 并将 `session_backend` 置 `'asset'`。
- 写 `> 1024B`：先写 `session_cookie_fallback` 并将 `session_backend` 置 `'gskv'`，再尽力 `asset.remove` 清理旧短凭据。
- 读取时严格按 `session_backend` 单一路由，且通过 `SessionReadResult.status` 明确区分 `'ok'`、`'unauthenticated'`（`none` 或 `24000002`）与 `'storage_error'`（如 `24000005` 或存储初始化异常），避免把存储故障误判为未登录。

### 1.3 Cookie 轮换竞态策略与残余风险
- **探针级处理**：
  1. 进程内写队列串行化（`writeQueue` Promise 链），避免并发请求交错读写 AssetStore 与 GSKV 元数据；
  2. 值去重：响应带回的 Cookie 与当前存储值一致时跳过写入；
  3. 请求发起时间单调保护：被动轮换写入携带 `requestStartedAtMs`，若早于已保存的 `session_last_req_ts` 则丢弃（登录主动写入 `force: true` 跳过该守卫）。
- **残余风险（明确不回避）**：
  1. 若早发起的请求在网络上行阶段慢于晚发起的请求，晚到服务端反而拿到更新 Cookie，客户端无服务端单调版本号时可能误判丢弃；
  2. 主进程与卡片进程同时轮换时，GSKV 仅保证单键并发安全，不提供「AssetStore + 多键元数据」跨进程分布式事务锁；
  3. 退化兜底是安全的：最坏情况旧 Cookie 覆盖新 Cookie 后触发一次 `401`，客户端清会话并提示重新扫码/确认登录，不会静默错乱数据。

### 1.4 超时与轮询参数结论
- **HTTP 超时（参数化）**：
  - 主界面（`MAIN_UI_API_CONFIG`）：`connectTimeoutMs = 8000`，`readTimeoutMs = 10000`（容忍移动网络抖动）。
  - 卡片进程（`FORM_WIDGET_API_CONFIG`）：`connectTimeoutMs = 3000`，`readTimeoutMs = 4000`。注意两者是串行最坏相加（7s），再加 AssetStore IPC 与 updateForm，仍可能逼近 5–10 秒窗口下限——卡片侧只许单次请求，禁止 POST 后再 GET 串行（Edison 修订：原稿 4500+5500=10s 已顶满窗口）。
- **QR 轮询策略**：
  - 基础间隔 `2000ms`（兼顾另一台设备确认后的即时感与服务端压力）。
  - 连续网络失败退避：`2s -> 4s -> 8s`（上限 `10s`，连续失败 5 次自动停止并提示手动重试），恢复正常 `pending` 即重置为 `2s`。
  - `expires_in` 到期自动停止；单一代际令牌（`pollGeneration`）防重复点击与 `aboutToDisappear` 后在途响应回写。

---

## 2. 未确认事项清单与真机核对方法

| # | 未确认项 | 代码中集中标注位置 | 真机核对方法（不打明文 Cookie） |
| :--- | :--- | :--- | :--- |
| 1 | `POST /api/auth/qr/status` 请求体 `secret` 字段语义（默认与 `poll_secret` 同值） | `ApiClient.ets` 顶部 `QR_STATUS_SECRET_MODE` + `buildQrStatusBody()` | 触发登录轮询，若 `/qr/status` 返回 `400/401/422`，用 `curl` 对比 `{id, poll_secret, secret: poll_secret}` 与 `{id, poll_secret, secret: code}` 的响应差异，仅改 `QR_STATUS_SECRET_MODE` 一处即可。 |
| 2 | `GET /auth/todo/api/tasks` 响应外层形状（数组 / `{tasks}` / `{items}` / `{data}`） | `ApiClient.ets` `extractRawTaskArray()` | 登录后在 DevEco Log 过滤 `ApiClient`，查看脱敏日志 `tasks response shape=...`（仅打印外层形状标签与条数，不打印正文）。 |
| 3 | 任务 `status` 取值枚举（`done`/`completed`/`open`/`pending` 等） | `ApiClient.ets` `isTaskStatusDone()` | 勾选一条任务后再点击「刷新」，观察 `Index` 页面统计行已完成数变化及 `hilog` 中记录的脱敏 `statusRaw` 样本集合。 |
| 4 | 任务 `due` 格式（`YYYY-MM-DD` / ISO8601 / 秒级或毫秒时间戳）与快速添加入参格式 | `ApiClient.ets` `parseDueValue()`、`Index.ets` `buildNewTaskDue()` | 查看列表每行截止标签：若显示橙色原串说明解析未命中，按原串格式补一条正则/解析分支；另测快速添加带 `YYYY-MM-DD` 与空串是否均返回 2xx。 |
| 5 | `arm_gate_session` 实际字节长度（是否超过 1024B）及 NetworkKit `Set-Cookie` 落盘位置（`header` vs `cookies`） | `AuthStore.ets` `ASSET_SECRET_MAX_BYTES`、`ApiClient.ets` `extractSessionCookieUpdate()` | 登录成功后观察页面状态行显示的 `AssetStore` 或 `GSKV` 标签，并在 DevEco Log 查看 `session saved, backend=..., bytes=...` 与 `cookie extracted from header/cookies`。 |
| 6 | ArkTS 严格模式编译点：`JSON.parse` 断言与 `Record<string, Object>` 索引 | `ApiClient.ets` `parseJsonValue()` | 在 DevEco Studio（API 26 工具链）执行 `Build Hap`；若严格规则要求显式使用 `@kit.ArkTS` 的 `JSON`，仅需在 `parseJsonValue()` 内替换为 `ArkJson.parse`。 |

---

## 3. 完整 ArkTS 代码

### a) `entry/src/main/ets/entryability/EntryAbility.ets`

```arkts
import { AbilityConstant, UIAbility, Want } from '@kit.AbilityKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { window } from '@kit.ArkUI';
import { BusinessError } from '@kit.BasicServicesKit';
import { AuthStoreHolder } from '../common/AuthStore';

const LOG_DOMAIN: number = 0x2037;
const LOG_TAG: string = 'EntryAbility';

export default class EntryAbility extends UIAbility {
  onCreate(want: Want, launchParam: AbilityConstant.LaunchParam): void {
    // 仅记录安全元数据，禁止打印 want.parameters 或任何凭据
    hilog.info(LOG_DOMAIN, LOG_TAG, 'onCreate launchReason=%{public}d, hasUri=%{public}s',
      launchParam.launchReason, want.uri ? 'yes' : 'no');

    // 向主进程内的 AuthStoreHolder 注入 UIAbilityContext；
    // 注意：FormExtensionAbility 处于独立进程，必须在其内部用自己的 this.context 初始化，不能依赖此处或 AppStorage。
    AuthStoreHolder.init(this.context);
  }

  onWindowStageCreate(windowStage: window.WindowStage): void {
    hilog.info(LOG_DOMAIN, LOG_TAG, 'onWindowStageCreate');
    windowStage.loadContent('pages/Index', (err: BusinessError): void => {
      if (err && err.code) {
        hilog.error(LOG_DOMAIN, LOG_TAG, 'loadContent pages/Index failed, code=%{public}d', err.code);
        return;
      }
      hilog.info(LOG_DOMAIN, LOG_TAG, 'loadContent pages/Index succeeded');
    });
  }

  onWindowStageDestroy(): void {
    hilog.info(LOG_DOMAIN, LOG_TAG, 'onWindowStageDestroy');
  }

  onForeground(): void {
    hilog.info(LOG_DOMAIN, LOG_TAG, 'onForeground');
  }

  onBackground(): void {
    hilog.info(LOG_DOMAIN, LOG_TAG, 'onBackground');
  }

  onDestroy(): void {
    hilog.info(LOG_DOMAIN, LOG_TAG, 'onDestroy');
  }
}
```

---

### b) `entry/src/main/ets/common/AuthStore.ets`

```arkts
import { asset } from '@kit.AssetStoreKit';
import { preferences } from '@kit.ArkData';
import { common } from '@kit.AbilityKit';
import { util } from '@kit.ArkTS';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';

const LOG_DOMAIN: number = 0x2037;
const LOG_TAG: string = 'AuthStore';

const ASSET_ALIAS: string = 'arm_gate_session_cookie_v1';
/** AssetStoreKit SECRET 字段硬上限为 1024 字节 */
const ASSET_SECRET_MAX_BYTES: number = 1024;

const ASSET_ERR_NOT_FOUND: number = 24000002;
const ASSET_ERR_DUPLICATED: number = 24000003;
const ASSET_ERR_STATUS_MISMATCH: number = 24000005;

/** GSKV 与 XML 底层格式不兼容，必须使用不同文件名避免冲突 */
const PREF_NAME_GSKV: string = 'arm_todo_auth_gskv';
const PREF_NAME_XML_FALLBACK: string = 'arm_todo_auth_xml';

const KEY_BACKEND: string = 'session_backend';
const KEY_FALLBACK_COOKIE: string = 'session_cookie_fallback';
const KEY_UPDATED_AT: string = 'session_updated_at';
const KEY_LAST_REQ_TS: string = 'session_last_req_ts';
const KEY_BYTE_LENGTH: string = 'session_byte_length';

export type StorageBackend = 'asset' | 'gskv' | 'none';
export type SessionReadStatus = 'ok' | 'unauthenticated' | 'storage_error';

export interface SessionReadResult {
  status: SessionReadStatus;
  cookie: string;
  backend: StorageBackend;
  updatedAt: number;
  byteLength: number;
  errorCode: number;
  errorMessage: string;
}

export interface SaveSessionOptions {
  requestStartedAtMs: number;
  force: boolean;
}

export interface SaveSessionResult {
  saved: boolean;
  skippedReason: string;
  backend: StorageBackend;
  byteLength: number;
  updatedAt: number;
}

export class AuthStoreError extends Error {
  readonly code: number;

  constructor(message: string, code: number = -1) {
    super(message);
    this.name = 'AuthStoreError';
    this.code = code;
  }
}

function stringToUint8Array(text: string): Uint8Array {
  const encoder: util.TextEncoder = util.TextEncoder.create('utf-8');
  return encoder.encodeInto(text);
}

function uint8ArrayToString(bytes: Uint8Array): string {
  const decoderOptions: util.TextDecoderOptions = { ignoreBOM: true };
  const decoder: util.TextDecoder = util.TextDecoder.create('utf-8', decoderOptions);
  return decoder.decodeToString(bytes);
}

function readPrefString(pref: preferences.Preferences, key: string, defaultVal: string): string {
  const raw: preferences.ValueType = pref.getSync(key, defaultVal);
  return typeof raw === 'string' ? raw : defaultVal;
}

function readPrefNumber(pref: preferences.Preferences, key: string, defaultVal: number): number {
  const raw: preferences.ValueType = pref.getSync(key, defaultVal);
  return typeof raw === 'number' ? raw : defaultVal;
}

function parseBackendTag(raw: string): StorageBackend {
  if (raw === 'asset') {
    return 'asset';
  }
  if (raw === 'gskv') {
    return 'gskv';
  }
  return 'none';
}

function describeAssetError(code: number): string {
  if (code === ASSET_ERR_STATUS_MISMATCH) {
    return '关键资产受锁屏状态限制（设备冷启后尚未完成首次解锁）';
  }
  return '关键资产存储访问失败（code=' + code.toString() + '）';
}

/**
 * 全权 arm_gate_session 凭据存储：
 * - 主进程（EntryAbility）与卡片进程（FormExtensionAbility）共用本类，各自传入 this.context。
 * - <= 1024B 走 AssetStoreKit（DEVICE_FIRST_UNLOCKED + IS_PERSISTENT:false），> 1024B 降级 GSKV Preferences。
 * - 严禁向 hilog 输出 cookie 值。
 */
export class AuthStore {
  private readonly context: common.Context;
  private pref: preferences.Preferences | null = null;
  private usingGskv: boolean = false;
  private writeQueue: Promise<void> = Promise.resolve();

  constructor(context: common.Context) {
    this.context = context;
  }

  isUsingGskv(): boolean {
    if (this.pref === null) {
      try {
        this.getPrefs();
      } catch (_err) {
        return false;
      }
    }
    return this.usingGskv;
  }

  /**
   * 进程内写操作串行化队列，避免并发 Cookie 轮换交错更新 AssetStore 与 GSKV 元数据。
   */
  private enqueueWrite<T>(task: () => Promise<T>): Promise<T> {
    const next: Promise<T> = this.writeQueue.then((): Promise<T> => task());
    this.writeQueue = next.then(
      (): void => {
      },
      (): void => {
      }
    );
    return next;
  }

  private getPrefs(): preferences.Preferences {
    if (this.pref !== null) {
      return this.pref;
    }
    let gskvSupported: boolean = false;
    try {
      gskvSupported = preferences.isStorageTypeSupported(preferences.StorageType.GSKV);
    } catch (err) {
      const bErr: BusinessError = err as BusinessError;
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'isStorageTypeSupported(GSKV) failed, code=%{public}d', bErr.code);
      gskvSupported = false;
    }

    const options: preferences.Options = gskvSupported
      ? { name: PREF_NAME_GSKV, storageType: preferences.StorageType.GSKV }
      : { name: PREF_NAME_XML_FALLBACK, storageType: preferences.StorageType.XML };

    try {
      this.pref = preferences.getPreferencesSync(this.context, options);
      this.usingGskv = gskvSupported;
      if (!gskvSupported) {
        hilog.warn(LOG_DOMAIN, LOG_TAG, 'GSKV unsupported on this runtime, degraded to XML (not multi-process safe)');
      }
      return this.pref;
    } catch (err) {
      const bErr: BusinessError = err as BusinessError;
      hilog.error(LOG_DOMAIN, LOG_TAG, 'getPreferencesSync failed, code=%{public}d', bErr.code);
      throw new AuthStoreError('Preferences 初始化失败（code=' + bErr.code.toString() + '）', bErr.code);
    }
  }

  private flushIfXml(pref: preferences.Preferences): void {
    // GSKV 实时落盘无需 flush；仅降级 XML 时显式刷盘
    if (!this.usingGskv) {
      pref.flushSync();
    }
  }

  private async writeToAssetStore(secretBytes: Uint8Array): Promise<void> {
    const attr: asset.AssetMap = new Map();
    attr.set(asset.Tag.ALIAS, stringToUint8Array(ASSET_ALIAS));
    attr.set(asset.Tag.SECRET, secretBytes);
    // 必须使用 DEVICE_FIRST_UNLOCKED：桌面卡片进程在锁屏状态下刷新也能读取，同时冷启未解锁前保持保护
    attr.set(asset.Tag.ACCESSIBILITY, asset.Accessibility.DEVICE_FIRST_UNLOCKED);
    // 全权会话凭据随应用卸载自动销毁，且无需申请 STORE_PERSISTENT_DATA 权限
    attr.set(asset.Tag.IS_PERSISTENT, false);

    try {
      await asset.add(attr);
      return;
    } catch (err) {
      const bErr: BusinessError = err as BusinessError;
      if (bErr.code !== ASSET_ERR_DUPLICATED) {
        hilog.error(LOG_DOMAIN, LOG_TAG, 'asset.add failed, code=%{public}d', bErr.code);
        throw new AuthStoreError(describeAssetError(bErr.code), bErr.code);
      }
    }

    // 24000003: ALIAS 已存在，转走 asset.update 仅更新 SECRET
    const query: asset.AssetMap = new Map();
    query.set(asset.Tag.ALIAS, stringToUint8Array(ASSET_ALIAS));
    const updateAttr: asset.AssetMap = new Map();
    updateAttr.set(asset.Tag.SECRET, secretBytes);

    try {
      await asset.update(query, updateAttr);
    } catch (updateErr) {
      const bUpdateErr: BusinessError = updateErr as BusinessError;
      hilog.error(LOG_DOMAIN, LOG_TAG, 'asset.update failed, code=%{public}d', bUpdateErr.code);
      throw new AuthStoreError(describeAssetError(bUpdateErr.code), bUpdateErr.code);
    }
  }

  private async removeFromAssetStoreIgnoreNotFound(): Promise<void> {
    const query: asset.AssetMap = new Map();
    query.set(asset.Tag.ALIAS, stringToUint8Array(ASSET_ALIAS));
    try {
      await asset.remove(query);
    } catch (err) {
      const bErr: BusinessError = err as BusinessError;
      if (bErr.code === ASSET_ERR_NOT_FOUND) {
        return;
      }
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'asset.remove non-fatal failure, code=%{public}d', bErr.code);
    }
  }

  private async queryAssetStore(updatedAt: number, metaByteLength: number): Promise<SessionReadResult> {
    const query: asset.AssetMap = new Map();
    query.set(asset.Tag.ALIAS, stringToUint8Array(ASSET_ALIAS));
    query.set(asset.Tag.RETURN_TYPE, asset.ReturnType.ALL);

    try {
      const records: Array<asset.AssetMap> = await asset.query(query);
      if (records.length === 0) {
        return {
          status: 'unauthenticated',
          cookie: '',
          backend: 'none',
          updatedAt: updatedAt,
          byteLength: 0,
          errorCode: 0,
          errorMessage: ''
        };
      }
      const secretVal: asset.Value | undefined = records[0].get(asset.Tag.SECRET);
      if (secretVal instanceof Uint8Array && secretVal.byteLength > 0) {
        const cookieStr: string = uint8ArrayToString(secretVal);
        if (cookieStr.length > 0) {
          return {
            status: 'ok',
            cookie: cookieStr,
            backend: 'asset',
            updatedAt: updatedAt,
            byteLength: secretVal.byteLength > 0 ? secretVal.byteLength : metaByteLength,
            errorCode: 0,
            errorMessage: ''
          };
        }
      }
      return {
        status: 'unauthenticated',
        cookie: '',
        backend: 'none',
        updatedAt: updatedAt,
        byteLength: 0,
        errorCode: 0,
        errorMessage: ''
      };
    } catch (err) {
      const bErr: BusinessError = err as BusinessError;
      if (bErr.code === ASSET_ERR_NOT_FOUND) {
        return {
          status: 'unauthenticated',
          cookie: '',
          backend: 'none',
          updatedAt: updatedAt,
          byteLength: 0,
          errorCode: 0,
          errorMessage: ''
        };
      }
      hilog.error(LOG_DOMAIN, LOG_TAG, 'asset.query failed, code=%{public}d', bErr.code);
      return {
        status: 'storage_error',
        cookie: '',
        backend: 'asset',
        updatedAt: updatedAt,
        byteLength: metaByteLength,
        errorCode: bErr.code,
        errorMessage: describeAssetError(bErr.code)
      };
    }
  }

  private async readSessionInternal(): Promise<SessionReadResult> {
    let pref: preferences.Preferences;
    try {
      pref = this.getPrefs();
    } catch (err) {
      const storeErr: AuthStoreError = err instanceof AuthStoreError
        ? err
        : new AuthStoreError('读取会话存储初始化失败', -1);
      return {
        status: 'storage_error',
        cookie: '',
        backend: 'none',
        updatedAt: 0,
        byteLength: 0,
        errorCode: storeErr.code,
        errorMessage: storeErr.message
      };
    }

    const rawBackend: string = readPrefString(pref, KEY_BACKEND, '');
    const updatedAt: number = readPrefNumber(pref, KEY_UPDATED_AT, 0);
    const metaByteLength: number = readPrefNumber(pref, KEY_BYTE_LENGTH, 0);

    // 显式退出登录后的空态，无需再触发 AssetStore IPC
    if (rawBackend === 'none') {
      return {
        status: 'unauthenticated',
        cookie: '',
        backend: 'none',
        updatedAt: updatedAt,
        byteLength: 0,
        errorCode: 0,
        errorMessage: ''
      };
    }

    if (rawBackend === 'gskv') {
      const fallbackCookie: string = readPrefString(pref, KEY_FALLBACK_COOKIE, '');
      if (fallbackCookie.length === 0) {
        return {
          status: 'unauthenticated',
          cookie: '',
          backend: 'none',
          updatedAt: updatedAt,
          byteLength: 0,
          errorCode: 0,
          errorMessage: ''
        };
      }
      return {
        status: 'ok',
        cookie: fallbackCookie,
        backend: 'gskv',
        updatedAt: updatedAt,
        byteLength: metaByteLength > 0 ? metaByteLength : stringToUint8Array(fallbackCookie).byteLength,
        errorCode: 0,
        errorMessage: ''
      };
    }

    // rawBackend === 'asset' 或 ''（首次启动/元数据缺失时兜底探查 AssetStore）
    return await this.queryAssetStore(updatedAt, metaByteLength);
  }

  /**
   * 读取会话：区分已登录（ok）、未登录（unauthenticated）、存储故障（storage_error）。
   * 等待本进程在途写队列完成，确保写后即读一致。
   */
  async readSession(): Promise<SessionReadResult> {
    await this.writeQueue;
    return await this.readSessionInternal();
  }

  /**
   * 保存或轮换 arm_gate_session Cookie。
   * - 串行化写入 + 相同值去重 + 被动轮换请求时间戳守卫。
   * - 按 UTF-8 字节长度自动分流 AssetStore / GSKV，并清理另一侧旧值防止双源不一致。
   */
  saveSession(cookieValue: string, options?: SaveSessionOptions): Promise<SaveSessionResult> {
    return this.enqueueWrite<SaveSessionResult>(async (): Promise<SaveSessionResult> => {
      const trimmed: string = cookieValue.trim();
      if (trimmed.length === 0) {
        throw new AuthStoreError('拒绝写入空 arm_gate_session 凭据', -1);
      }

      const pref: preferences.Preferences = this.getPrefs();
      const now: number = Date.now();
      const reqTs: number = options && options.requestStartedAtMs > 0 ? options.requestStartedAtMs : now;
      const force: boolean = options ? options.force : false;

      const lastReqTs: number = readPrefNumber(pref, KEY_LAST_REQ_TS, 0);
      const currentBackend: StorageBackend = parseBackendTag(readPrefString(pref, KEY_BACKEND, 'none'));
      const currentUpdatedAt: number = readPrefNumber(pref, KEY_UPDATED_AT, 0);
      const currentByteLength: number = readPrefNumber(pref, KEY_BYTE_LENGTH, 0);

      // 竞态防回退：早发起的旧请求晚返回时，不覆盖晚发起请求已保存的新 Cookie
      if (!force && lastReqTs > 0 && reqTs < lastReqTs) {
        hilog.info(LOG_DOMAIN, LOG_TAG, 'skip stale cookie rotation (older request timestamp)');
        return {
          saved: false,
          skippedReason: 'stale_timestamp',
          backend: currentBackend,
          byteLength: currentByteLength,
          updatedAt: currentUpdatedAt
        };
      }

      // 值未变化时跳过写入，减少 AssetStore/GSKV 轮换写频次
      const existing: SessionReadResult = await this.readSessionInternal();
      if (existing.status === 'ok' && existing.cookie === trimmed) {
        if (reqTs > lastReqTs) {
          pref.putSync(KEY_LAST_REQ_TS, reqTs);
          this.flushIfXml(pref);
        }
        return {
          saved: false,
          skippedReason: 'unchanged',
          backend: existing.backend,
          byteLength: existing.byteLength,
          updatedAt: existing.updatedAt
        };
      }

      const secretBytes: Uint8Array = stringToUint8Array(trimmed);
      const byteLength: number = secretBytes.byteLength;

      if (byteLength <= ASSET_SECRET_MAX_BYTES) {
        await this.writeToAssetStore(secretBytes);
        // AssetStore 写入成功后再切换元数据并删除 GSKV 兜底明文
        pref.deleteSync(KEY_FALLBACK_COOKIE);
        pref.putSync(KEY_BACKEND, 'asset');
        pref.putSync(KEY_UPDATED_AT, now);
        pref.putSync(KEY_LAST_REQ_TS, reqTs);
        pref.putSync(KEY_BYTE_LENGTH, byteLength);
        this.flushIfXml(pref);

        hilog.info(LOG_DOMAIN, LOG_TAG, 'session saved, backend=asset, bytes=%{public}d', byteLength);
        return {
          saved: true,
          skippedReason: '',
          backend: 'asset',
          byteLength: byteLength,
          updatedAt: now
        };
      }

      // 超出 1024 字节上限，降级到 GSKV Preferences 并清掉可能残留的 AssetStore 旧值
      pref.putSync(KEY_FALLBACK_COOKIE, trimmed);
      pref.putSync(KEY_BACKEND, 'gskv');
      pref.putSync(KEY_UPDATED_AT, now);
      pref.putSync(KEY_LAST_REQ_TS, reqTs);
      pref.putSync(KEY_BYTE_LENGTH, byteLength);
      this.flushIfXml(pref);

      await this.removeFromAssetStoreIgnoreNotFound();
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'session exceeds 1024B, saved to gskv fallback, bytes=%{public}d', byteLength);
      return {
        saved: true,
        skippedReason: '',
        backend: 'gskv',
        byteLength: byteLength,
        updatedAt: now
      };
    });
  }

  /**
   * 彻底清空双侧凭据（用于退出登录、401 失效或服务端下发删除 Cookie）。
   */
  clearSession(): Promise<void> {
    return this.enqueueWrite<void>(async (): Promise<void> => {
      await this.removeFromAssetStoreIgnoreNotFound();
      try {
        const pref: preferences.Preferences = this.getPrefs();
        pref.deleteSync(KEY_FALLBACK_COOKIE);
        pref.putSync(KEY_BACKEND, 'none');
        pref.putSync(KEY_UPDATED_AT, Date.now());
        pref.putSync(KEY_LAST_REQ_TS, 0);
        pref.putSync(KEY_BYTE_LENGTH, 0);
        this.flushIfXml(pref);
      } catch (err) {
        const bErr: BusinessError = err as BusinessError;
        hilog.error(LOG_DOMAIN, LOG_TAG, 'clearSession preferences failed, code=%{public}d', bErr.code);
        throw new AuthStoreError('清理会话状态失败（code=' + bErr.code.toString() + '）', bErr.code);
      }
      hilog.info(LOG_DOMAIN, LOG_TAG, 'session cleared');
    });
  }
}

/**
 * 进程内 AuthStore 持有器（严禁误解为跨进程共享）。
 * - 主进程：EntryAbility.onCreate 调用 AuthStoreHolder.init(this.context)
 * - 卡片进程：FormExtensionAbility 中直接 new AuthStore(this.context) 或 AuthStoreHolder.init(this.context)
 */
export class AuthStoreHolder {
  private static instance: AuthStore | null = null;

  static init(context: common.Context): AuthStore {
    AuthStoreHolder.instance = new AuthStore(context);
    return AuthStoreHolder.instance;
  }

  static getOrCreate(fallbackContext?: common.Context): AuthStore {
    if (AuthStoreHolder.instance !== null) {
      return AuthStoreHolder.instance;
    }
    if (fallbackContext !== undefined) {
      AuthStoreHolder.instance = new AuthStore(fallbackContext);
      return AuthStoreHolder.instance;
    }
    throw new AuthStoreError('AuthStore 尚未在当前进程注入 Context', -1);
  }
}
```

---

### c) `entry/src/main/ets/common/ApiClient.ets`

```arkts
import { http } from '@kit.NetworkKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { AuthStore, AuthStoreError, SaveSessionOptions, SessionReadResult } from './AuthStore';

const LOG_DOMAIN: number = 0x2037;
const LOG_TAG: string = 'ApiClient';

const AUTH_BASE_URL: string = 'https://auth.arm.202237.xyz';
const CALENDAR_BASE_URL: string = 'https://calendar.arm.202237.xyz';
const SESSION_COOKIE_NAME: string = 'arm_gate_session';

/**
 * 【待真机核对 #1】POST /api/auth/qr/status 请求体中 `secret` 字段语义未确认：
 * - 'same_as_poll_secret': 默认将 secret 设为与 poll_secret 相同的值
 * - 'same_as_code': 若后端要求传确认码 code，改此处即可
 * - 'empty': 若后端仅作兼容占位可留空串
 * 禁止在代码其他位置重复猜测该字段。
 */
export type QrStatusSecretMode = 'same_as_poll_secret' | 'same_as_code' | 'empty';
export const QR_STATUS_SECRET_MODE: QrStatusSecretMode = 'same_as_poll_secret';

export interface ApiClientConfig {
  connectTimeoutMs: number;
  readTimeoutMs: number;
}

/** 主界面请求超时预设 */
export const MAIN_UI_API_CONFIG: ApiClientConfig = {
  connectTimeoutMs: 8000,
  readTimeoutMs: 10000
};

/** 卡片进程（FormExtensionAbility）超时预设：控制在 5-10 秒刷新窗口内 */
export const FORM_WIDGET_API_CONFIG: ApiClientConfig = {
  connectTimeoutMs: 3000,
  readTimeoutMs: 4000
};

export type ApiErrorKind = 'unauthorized' | 'network' | 'http_error' | 'parse_error' | 'storage_error';

export class ApiError extends Error {
  readonly kind: ApiErrorKind;
  readonly httpStatus: number;
  readonly detail: string;

  constructor(kind: ApiErrorKind, message: string, httpStatus: number = 0, detail: string = '') {
    super(message);
    this.name = 'ApiError';
    this.kind = kind;
    this.httpStatus = httpStatus;
    this.detail = detail;
  }
}

export interface QrStartResult {
  id: string;
  pollSecret: string;
  code: string;
  expiresInSec: number;
}

export type QrPollState = 'pending' | 'approved' | 'expired' | 'rejected' | 'unknown';

export interface QrStatusResult {
  state: QrPollState;
  rawStatus: string;
  cookieSaved: boolean;
  message: string;
}

export type TaskDueBucket = 'overdue' | 'today' | 'future' | 'nodue' | 'unparsed';

export interface TaskItem {
  id: string;
  title: string;
  dueRaw: string;
  dueDateMs: number | null;
  dueHasTime: boolean;
  statusRaw: string;
  isDone: boolean;
  domain: string;
  priority: string;
}

export interface CreateTaskInput {
  title: string;
  due: string;
  domain: string;
}

interface QrStatusPayload {
  id: string;
  poll_secret: string;
  secret: string;
}

interface CreateTaskPayload {
  title: string;
  due: string;
  domain: string;
}

interface ParsedDue {
  dueRaw: string;
  dueDateMs: number | null;
  dueHasTime: boolean;
}

type CookieUpdateKind = 'none' | 'set' | 'clear';

interface CookieUpdate {
  kind: CookieUpdateKind;
  value: string;
  source: string;
}

interface RawTaskExtraction {
  items: Object[];
  shapeLabel: string;
}

type JsonValue = Object | null | undefined;
type JsonObject = Record<string, JsonValue>;

function buildQrStatusBody(id: string, pollSecret: string, code: string): QrStatusPayload {
  let secretValue: string = pollSecret;
  if (QR_STATUS_SECRET_MODE === 'same_as_code') {
    secretValue = code;
  } else if (QR_STATUS_SECRET_MODE === 'empty') {
    secretValue = '';
  }
  const payload: QrStatusPayload = {
    id: id,
    poll_secret: pollSecret,
    secret: secretValue
  };
  return payload;
}

/**
 * 【待编译核对】ArkTS 严格模式下统一收口 JSON.parse。
 * 如目标 SDK 工具链要求改用 `@kit.ArkTS` 的 JSON.parse，仅替换此函数内部即可。
 */
function parseJsonValue(rawText: string): JsonValue {
  const trimmed: string = rawText.trim();
  if (trimmed.length === 0) {
    return null;
  }
  try {
    return JSON.parse(trimmed) as JsonValue;
  } catch (_err) {
    return undefined;
  }
}

function asJsonObject(val: JsonValue): JsonObject | null {
  if (val === null || val === undefined || typeof val !== 'object' || Array.isArray(val)) {
    return null;
  }
  return val as JsonObject;
}

function readStringField(obj: JsonObject, key: string): string {
  const v: JsonValue = obj[key];
  if (typeof v === 'string') {
    return v;
  }
  if (typeof v === 'number' || typeof v === 'boolean') {
    return String(v);
  }
  return '';
}

function readNumberField(obj: JsonObject, key: string, defaultVal: number): number {
  const v: JsonValue = obj[key];
  if (typeof v === 'number' && !Number.isNaN(v)) {
    return v;
  }
  if (typeof v === 'string') {
    const parsed: number = Number(v.trim());
    if (!Number.isNaN(parsed)) {
      return parsed;
    }
  }
  return defaultVal;
}

function isValidCookieNameToken(token: string): boolean {
  if (token.length === 0) {
    return false;
  }
  for (let i: number = 0; i < token.length; i++) {
    const ch: string = token.charAt(i);
    if (ch <= ' ' || ch === ';' || ch === ',' || ch === '=' || ch === '"' || ch === '\\') {
      return false;
    }
  }
  return true;
}

/**
 * 拆分可能被网络栈合并成单字符串的多个 Set-Cookie：
 * - 先按 \r\n / \n 分行；
 * - 行内仅在 `,` 后紧跟 `<合法cookie名>=`（且在下一个 `;` 或 `,` 之前）处切分，
 *   避免误切 `Expires=Wed, 21 Oct 2026 07:28:00 GMT` 中的逗号。
 */
function splitCombinedSetCookieHeader(rawHeader: string): string[] {
  const result: string[] = [];
  const lines: string[] = rawHeader.split(/\r?\n/);

  for (let l: number = 0; l < lines.length; l++) {
    const line: string = lines[l].trim();
    if (line.length === 0) {
      continue;
    }
    let start: number = 0;
    for (let i: number = 0; i < line.length; i++) {
      if (line.charAt(i) !== ',') {
        continue;
      }
      // 探测逗号之后到下一个 ';' 或 ',' 之间是否为 `<cookie-name>=...`
      let nextDelim: number = line.length;
      for (let j: number = i + 1; j < line.length; j++) {
        const c: string = line.charAt(j);
        if (c === ';' || c === ',') {
          nextDelim = j;
          break;
        }
      }
      const probe: string = line.slice(i + 1, nextDelim).trim();
      const eqIdx: number = probe.indexOf('=');
      if (eqIdx > 0) {
        const candidateName: string = probe.slice(0, eqIdx).trim();
        if (isValidCookieNameToken(candidateName)) {
          const part: string = line.slice(start, i).trim();
          if (part.length > 0) {
            result.push(part);
          }
          start = i + 1;
        }
      }
    }
    const tail: string = line.slice(start).trim();
    if (tail.length > 0) {
      result.push(tail);
    }
  }
  return result;
}

/**
 * 解析单条 Set-Cookie，处理：
 * - 值中包含 `=`（用首次 indexOf('=') 切分，禁止 split('=')）
 * - 属性段 `;` 分隔
 * - 删除语义：空值 / `""` / Max-Age<=0 / Expires<=当前时间
 */
function parseSingleSetCookieLine(line: string, nowMs: number): CookieUpdate {
  const segments: string[] = line.split(';');
  if (segments.length === 0) {
    return { kind: 'none', value: '', source: 'header' };
  }
  const pair: string = segments[0].trim();
  const eqIdx: number = pair.indexOf('=');
  if (eqIdx <= 0) {
    return { kind: 'none', value: '', source: 'header' };
  }

  const name: string = pair.slice(0, eqIdx).trim();
  if (name !== SESSION_COOKIE_NAME) {
    return { kind: 'none', value: '', source: 'header' };
  }

  const value: string = pair.slice(eqIdx + 1).trim();
  let isDeleted: boolean = value.length === 0 || value === '""';

  for (let i: number = 1; i < segments.length; i++) {
    const attr: string = segments[i].trim();
    if (attr.length === 0) {
      continue;
    }
    const attrEq: number = attr.indexOf('=');
    if (attrEq <= 0) {
      continue;
    }
    const attrName: string = attr.slice(0, attrEq).trim().toLowerCase();
    const attrVal: string = attr.slice(attrEq + 1).trim();

    if (attrName === 'max-age') {
      const maxAgeNum: number = Number(attrVal);
      if (!Number.isNaN(maxAgeNum) && maxAgeNum <= 0) {
        isDeleted = true;
      }
    } else if (attrName === 'expires') {
      const expMs: number = Date.parse(attrVal);
      if (!Number.isNaN(expMs) && expMs <= nowMs) {
        isDeleted = true;
      }
    }
  }

  if (isDeleted) {
    return { kind: 'clear', value: '', source: 'header' };
  }
  return { kind: 'set', value: value, source: 'header' };
}

function parseNetscapeCookieLine(line: string, nowMs: number): CookieUpdate {
  const trimmed: string = line.trim();
  if (trimmed.length === 0) {
    return { kind: 'none', value: '', source: 'cookies' };
  }
  if (trimmed.startsWith('#') && !trimmed.startsWith('#HttpOnly_')) {
    return { kind: 'none', value: '', source: 'cookies' };
  }
  const cols: string[] = trimmed.split('\t');
  if (cols.length < 7) {
    return { kind: 'none', value: '', source: 'cookies' };
  }
  const name: string = cols[5].trim();
  if (name !== SESSION_COOKIE_NAME) {
    return { kind: 'none', value: '', source: 'cookies' };
  }
  const value: string = cols.slice(6).join('\t').trim();
  const expirySec: number = Number(cols[4].trim());
  // Netscape 格式中 expiry=0 表示会话级 Cookie（非过期）；>0 且 <= now 才为过期删除
  const expired: boolean = !Number.isNaN(expirySec) && expirySec > 0 && expirySec * 1000 <= nowMs;
  if (value.length === 0 || value === '""' || expired) {
    return { kind: 'clear', value: '', source: 'cookies' };
  }
  return { kind: 'set', value: value, source: 'cookies' };
}

/**
 * 同时兼容 HttpResponse.header（大小写不敏感、字符串或字符串数组、多条合并）与 HttpResponse.cookies（Netscape/原始行）。
 * 若同响应下发多条同名 Cookie，按 RFC 6265 取最后一条生效。
 */
function extractSessionCookieUpdate(response: http.HttpResponse, nowMs: number): CookieUpdate {
  let latest: CookieUpdate = { kind: 'none', value: '', source: '' };

  if (response.header !== null && response.header !== undefined && typeof response.header === 'object') {
    const headerMap: Record<string, Object> = response.header as Record<string, Object>;
    const headerKeys: string[] = Object.keys(headerMap);
    const rawHeaderStrings: string[] = [];

    for (let i: number = 0; i < headerKeys.length; i++) {
      const k: string = headerKeys[i];
      if (k.toLowerCase() !== 'set-cookie') {
        continue;
      }
      const val: Object | undefined = headerMap[k];
      if (typeof val === 'string') {
        rawHeaderStrings.push(val);
      } else if (Array.isArray(val)) {
        const list: Object[] = val as Object[];
        for (let j: number = 0; j < list.length; j++) {
          if (typeof list[j] === 'string') {
            rawHeaderStrings.push(list[j] as string);
          }
        }
      }
    }

    for (let i: number = 0; i < rawHeaderStrings.length; i++) {
      const items: string[] = splitCombinedSetCookieHeader(rawHeaderStrings[i]);
      for (let j: number = 0; j < items.length; j++) {
        const parsed: CookieUpdate = parseSingleSetCookieLine(items[j], nowMs);
        if (parsed.kind !== 'none') {
          latest = parsed;
        }
      }
    }
  }

  if (latest.kind !== 'none') {
    return latest;
  }

  // 兜底解析 HttpResponse.cookies（部分网络栈实现下多条 Set-Cookie 仅完整保留在 cookies 字段）
  const cookiesField: string = typeof response.cookies === 'string' ? response.cookies : '';
  if (cookiesField.length > 0) {
    const lines: string[] = cookiesField.split(/\r?\n/);
    for (let i: number = 0; i < lines.length; i++) {
      const line: string = lines[i].trim();
      if (line.length === 0) {
        continue;
      }
      if (line.indexOf('\t') >= 0) {
        const parsedNetscape: CookieUpdate = parseNetscapeCookieLine(line, nowMs);
        if (parsedNetscape.kind !== 'none') {
          latest = parsedNetscape;
        }
      } else {
        const items: string[] = splitCombinedSetCookieHeader(line);
        for (let j: number = 0; j < items.length; j++) {
          const parsedRaw: CookieUpdate = parseSingleSetCookieLine(items[j], nowMs);
          if (parsedRaw.kind !== 'none') {
            latest = { kind: parsedRaw.kind, value: parsedRaw.value, source: 'cookies' };
          }
        }
      }
    }
  }

  return latest;
}

function extractErrorMessageFromBody(rawBody: string, httpStatus: number): string {
  const parsed: JsonValue = parseJsonValue(rawBody);
  const obj: JsonObject | null = asJsonObject(parsed);
  if (obj !== null) {
    const candidates: string[] = ['message', 'error', 'detail', 'msg'];
    for (let i: number = 0; i < candidates.length; i++) {
      const msg: string = readStringField(obj, candidates[i]).trim();
      if (msg.length > 0) {
        return msg.length > 160 ? msg.slice(0, 160) : msg;
      }
    }
  }
  const plain: string = rawBody.replace(/\s+/g, ' ').trim();
  if (plain.length > 0 && !plain.startsWith('<')) {
    return plain.length > 120 ? plain.slice(0, 120) : plain;
  }
  return 'HTTP ' + httpStatus.toString();
}

/**
 * 【待真机核对 #2】任务列表响应外层形状防御式解析：
 * 支持直接数组 `[...]`、`{tasks:[...]}`、`{items:[...]}`、`{list:[...]}`、`{data:[...]}`、`{data:{tasks/items/list:[...]}}`。
 */
function extractRawTaskArray(parsed: JsonValue): RawTaskExtraction | null {
  if (Array.isArray(parsed)) {
    return { items: parsed as Object[], shapeLabel: 'root_array' };
  }
  const root: JsonObject | null = asJsonObject(parsed);
  if (root === null) {
    return null;
  }
  const directKeys: string[] = ['tasks', 'items', 'list', 'data'];
  for (let i: number = 0; i < directKeys.length; i++) {
    const key: string = directKeys[i];
    const candidate: JsonValue = root[key];
    if (Array.isArray(candidate)) {
      return { items: candidate as Object[], shapeLabel: 'root.' + key };
    }
  }
  const dataObj: JsonObject | null = asJsonObject(root['data']);
  if (dataObj !== null) {
    const nestedKeys: string[] = ['tasks', 'items', 'list'];
    for (let i: number = 0; i < nestedKeys.length; i++) {
      const key: string = nestedKeys[i];
      const candidate: JsonValue = dataObj[key];
      if (Array.isArray(candidate)) {
        return { items: candidate as Object[], shapeLabel: 'root.data.' + key };
      }
    }
  }
  return null;
}

/**
 * 【待真机核对 #3】status 字段完成态防御式判定。
 * 未知取值默认视为未完成（false），避免误隐藏真实待办。
 */
function isTaskStatusDone(rawStatus: JsonValue, obj: JsonObject): boolean {
  if (typeof rawStatus === 'boolean') {
    return rawStatus;
  }
  if (typeof rawStatus === 'number') {
    return rawStatus === 1;
  }
  if (typeof rawStatus === 'string') {
    const norm: string = rawStatus.trim().toLowerCase();
    if (
      norm === 'done' ||
      norm === 'completed' ||
      norm === 'complete' ||
      norm === 'closed' ||
      norm === 'finished' ||
      norm === 'checked' ||
      norm === 'true' ||
      norm === '1'
    ) {
      return true;
    }
    if (
      norm === 'open' ||
      norm === 'pending' ||
      norm === 'todo' ||
      norm === 'active' ||
      norm === 'in_progress' ||
      norm === 'doing' ||
      norm === 'false' ||
      norm === '0' ||
      norm === ''
    ) {
      return false;
    }
    return false;
  }
  // status 缺省时回退探测布尔字段
  const completedFlag: JsonValue = obj['completed'];
  if (typeof completedFlag === 'boolean') {
    return completedFlag;
  }
  const doneFlag: JsonValue = obj['done'];
  if (typeof doneFlag === 'boolean') {
    return doneFlag;
  }
  return false;
}

/**
 * 【待真机核对 #4】due 格式防御式解析：
 * - 纯日期 YYYY-MM-DD / YYYY/MM/DD 按本地时区 00:00:00 构造，避免 UTC 偏移导致「今日」错一天；
 * - 支持 10 位秒级 / 13 位毫秒级时间戳与 ISO8601 日期时间；
 * - 无法解析时保留 dueRaw 且 dueDateMs = null，UI 仍原样展示不丢弃。
 */
function parseDueValue(rawVal: JsonValue): ParsedDue {
  if (rawVal === null || rawVal === undefined) {
    return { dueRaw: '', dueDateMs: null, dueHasTime: false };
  }

  if (typeof rawVal === 'number') {
    if (Number.isNaN(rawVal) || rawVal <= 0) {
      return { dueRaw: String(rawVal), dueDateMs: null, dueHasTime: false };
    }
    if (rawVal >= 1000000000000) {
      return { dueRaw: String(rawVal), dueDateMs: rawVal, dueHasTime: true };
    }
    if (rawVal >= 1000000000) {
      return { dueRaw: String(rawVal), dueDateMs: rawVal * 1000, dueHasTime: true };
    }
    return { dueRaw: String(rawVal), dueDateMs: null, dueHasTime: false };
  }

  if (typeof rawVal !== 'string') {
    return { dueRaw: String(rawVal), dueDateMs: null, dueHasTime: false };
  }

  const raw: string = rawVal.trim();
  if (raw.length === 0) {
    return { dueRaw: '', dueDateMs: null, dueHasTime: false };
  }

  // 纯数字时间戳字符串
  if (/^\d{10,13}$/.test(raw)) {
    const num: number = Number(raw);
    if (!Number.isNaN(num)) {
      const ms: number = raw.length >= 13 ? num : num * 1000;
      return { dueRaw: raw, dueDateMs: ms, dueHasTime: true };
    }
  }

  // 纯日期 YYYY-MM-DD 或 YYYY/MM/DD（按本地 00:00:00 解析）
  const dateOnlyMatch: RegExpExecArray | null = /^(\d{4})[-/](\d{1,2})[-/](\d{1,2})$/.exec(raw);
  if (dateOnlyMatch !== null) {
    const y: number = Number(dateOnlyMatch[1]);
    const m: number = Number(dateOnlyMatch[2]);
    const d: number = Number(dateOnlyMatch[3]);
    if (m >= 1 && m <= 12 && d >= 1 && d <= 31) {
      const dt: Date = new Date(y, m - 1, d, 0, 0, 0, 0);
      return { dueRaw: raw, dueDateMs: dt.getTime(), dueHasTime: false };
    }
  }

  // ISO8601 或 YYYY-MM-DD HH:mm(:ss)
  const normalizedIso: string = raw.indexOf(' ') > 0 && raw.indexOf('T') < 0
    ? raw.replace(' ', 'T')
    : raw;
  const parsedMs: number = Date.parse(normalizedIso);
  if (!Number.isNaN(parsedMs)) {
    return { dueRaw: raw, dueDateMs: parsedMs, dueHasTime: true };
  }

  // 解析失败：保留原文不丢弃
  return { dueRaw: raw, dueDateMs: null, dueHasTime: false };
}

function parseSingleTask(rawObj: Object, fallbackIndex: number): TaskItem | null {
  const obj: JsonObject | null = asJsonObject(rawObj);
  if (obj === null) {
    return null;
  }
  const id: string = readStringField(obj, 'id').trim();
  const title: string = readStringField(obj, 'title').trim();
  const safeId: string = id.length > 0 ? id : 'unknown_' + fallbackIndex.toString();
  const safeTitle: string = title.length > 0 ? title : '（无标题任务）';

  const dueParsed: ParsedDue = parseDueValue(obj['due']);
  const statusVal: JsonValue = obj['status'];
  const statusRaw: string = readStringField(obj, 'status').trim();
  const isDone: boolean = isTaskStatusDone(statusVal, obj);
  const domain: string = readStringField(obj, 'domain').trim();
  const priority: string = readStringField(obj, 'priority').trim();

  const item: TaskItem = {
    id: safeId,
    title: safeTitle,
    dueRaw: dueParsed.dueRaw,
    dueDateMs: dueParsed.dueDateMs,
    dueHasTime: dueParsed.dueHasTime,
    statusRaw: statusRaw,
    isDone: isDone,
    domain: domain,
    priority: priority
  };
  return item;
}

function normalizeQrPollState(rawStatus: string): QrPollState {
  const norm: string = rawStatus.trim().toLowerCase();
  if (
    norm === 'approved' ||
    norm === 'confirmed' ||
    norm === 'authenticated' ||
    norm === 'success' ||
    norm === 'authorized' ||
    norm === 'done'
  ) {
    return 'approved';
  }
  if (norm === 'pending' || norm === 'waiting' || norm === 'scanned' || norm === 'created') {
    return 'pending';
  }
  if (norm === 'expired' || norm === 'timeout') {
    return 'expired';
  }
  if (norm === 'rejected' || norm === 'denied' || norm === 'cancelled' || norm === 'canceled') {
    return 'rejected';
  }
  return 'unknown';
}

// ======================== 纯函数：今日视图过滤与排序（主界面与卡片可共用） ========================

function pad2(n: number): string {
  return n < 10 ? '0' + n.toString() : n.toString();
}

export function formatLocalDateYmd(date: Date): string {
  return date.getFullYear().toString() + '-' + pad2(date.getMonth() + 1) + '-' + pad2(date.getDate());
}

export function classifyTaskDue(task: TaskItem, nowMs: number): TaskDueBucket {
  if (task.dueRaw.trim().length === 0) {
    return 'nodue';
  }
  if (task.dueDateMs === null) {
    return 'unparsed';
  }
  const nowDate: Date = new Date(nowMs);
  const startOfToday: number = new Date(
    nowDate.getFullYear(),
    nowDate.getMonth(),
    nowDate.getDate(),
    0, 0, 0, 0
  ).getTime();
  const endOfToday: number = new Date(
    nowDate.getFullYear(),
    nowDate.getMonth(),
    nowDate.getDate() + 1,
    0, 0, 0, 0
  ).getTime();

  if (task.dueDateMs < startOfToday) {
    return 'overdue';
  }
  if (task.dueDateMs < endOfToday) {
    return 'today';
  }
  return 'future';
}

function priorityRank(priority: string): number {
  const norm: string = priority.trim().toLowerCase();
  if (norm === 'high' || norm === 'urgent' || norm === 'p0' || norm === 'p1' || norm === '1') {
    return 0;
  }
  if (norm === 'low' || norm === 'p3' || norm === '3') {
    return 2;
  }
  return 1;
}

function bucketRank(bucket: TaskDueBucket): number {
  if (bucket === 'overdue') {
    return 0;
  }
  if (bucket === 'today') {
    return 1;
  }
  if (bucket === 'nodue') {
    return 2;
  }
  if (bucket === 'unparsed') {
    return 3;
  }
  return 4;
}

/**
 * 今日过滤纯函数：
 * - 展示：逾期未完成 + 今日到期（含今日已完成）+ 无 due + due 解析失败（不丢弃）
 * - 可选 pinnedIds：用于保留本页刚乐观勾选但尚未刷新前的逾期任务，防止点击瞬间突兀消失
 * - 排序：未完成在前、已完成沉底；未完成内按 逾期 -> 今日 -> 无 due -> 未解析 排序
 */
export function filterAndSortTodayTasks(
  tasks: TaskItem[],
  nowMs: number,
  pinnedIds?: Set<string>
): TaskItem[] {
  const filtered: TaskItem[] = [];
  for (let i: number = 0; i < tasks.length; i++) {
    const task: TaskItem = tasks[i];
    const bucket: TaskDueBucket = classifyTaskDue(task, nowMs);
    const isPinned: boolean = pinnedIds !== undefined && pinnedIds.has(task.id);
    const shouldShow: boolean =
      isPinned ||
      (bucket === 'overdue' && !task.isDone) ||
      bucket === 'today' ||
      ((bucket === 'nodue' || bucket === 'unparsed') && !task.isDone);
    if (shouldShow) {
      filtered.push(task);
    }
  }

  filtered.sort((a: TaskItem, b: TaskItem): number => {
    if (a.isDone !== b.isDone) {
      return a.isDone ? 1 : -1;
    }
    const rankA: number = bucketRank(classifyTaskDue(a, nowMs));
    const rankB: number = bucketRank(classifyTaskDue(b, nowMs));
    if (rankA !== rankB) {
      return rankA - rankB;
    }
    const priA: number = priorityRank(a.priority);
    const priB: number = priorityRank(b.priority);
    if (priA !== priB) {
      return priA - priB;
    }
    if (a.dueDateMs !== null && b.dueDateMs !== null && a.dueDateMs !== b.dueDateMs) {
      return a.dueDateMs - b.dueDateMs;
    }
    return a.id.localeCompare(b.id);
  });

  return filtered;
}

export function formatDueBadge(task: TaskItem, nowMs: number): string {
  const bucket: TaskDueBucket = classifyTaskDue(task, nowMs);
  if (bucket === 'nodue') {
    return '无截止';
  }
  if (bucket === 'unparsed') {
    return task.dueRaw;
  }
  if (task.dueDateMs === null) {
    return task.dueRaw;
  }
  const d: Date = new Date(task.dueDateMs);
  if (bucket === 'today') {
    if (task.dueHasTime) {
      return '今天 ' + pad2(d.getHours()) + ':' + pad2(d.getMinutes());
    }
    return '今天';
  }
  const ymd: string = pad2(d.getMonth() + 1) + '-' + pad2(d.getDate());
  if (bucket === 'overdue') {
    return '逾期 ' + ymd;
  }
  return ymd;
}

// ======================== NetworkKit HTTP 客户端 ========================

export class ApiClient {
  private readonly authStore: AuthStore;
  private readonly config: ApiClientConfig;

  constructor(authStore: AuthStore, config: ApiClientConfig = MAIN_UI_API_CONFIG) {
    this.authStore = authStore;
    this.config = config;
  }

  private async executeRequest(
    url: string,
    method: http.RequestMethod,
    bodyJson: string | null,
    attachCookie: boolean,
    forceCookieSave: boolean
  ): Promise<http.HttpResponse> {
    const requestStartedAtMs: number = Date.now();
    const headers: Record<string, string> = {
      'Accept': 'application/json'
    };
    if (bodyJson !== null) {
      headers['Content-Type'] = 'application/json';
    }

    let cookieUsed: string = '';
    if (attachCookie) {
      const session: SessionReadResult = await this.authStore.readSession();
      if (session.status === 'storage_error') {
        throw new ApiError('storage_error', session.errorMessage, 0, 'code=' + session.errorCode.toString());
      }
      if (session.status !== 'ok' || session.cookie.length === 0) {
        throw new ApiError('unauthorized', '当前未登录，请先获取确认码登录', 401);
      }
      // 显式跨子域携带 Cookie（不依赖系统 CookieJar 跨 auth -> calendar 行为）
      cookieUsed = session.cookie;
      headers['Cookie'] = SESSION_COOKIE_NAME + '=' + session.cookie;
    }

    const httpRequest: http.HttpRequest = http.createHttp();
    const options: http.HttpRequestOptions = {
      method: method,
      header: headers,
      expectDataType: http.HttpDataType.STRING,
      usingCache: false,
      connectTimeout: this.config.connectTimeoutMs,
      readTimeout: this.config.readTimeoutMs
    };
    if (bodyJson !== null) {
      options.extraData = bodyJson;
    }

    let response: http.HttpResponse;
    try {
      response = await httpRequest.request(url, options);
    } catch (err) {
      const bErr: BusinessError = err as BusinessError;
      // 网络失败（超时/断网/DNS 等）绝不清空已有会话
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'HTTP request network error, code=%{public}d', bErr.code);
      throw new ApiError('network', '网络请求失败（code=' + bErr.code.toString() + '），请稍后重试', 0, bErr.message);
    } finally {
      httpRequest.destroy();
    }

    const statusCode: number = response.responseCode as number;
    const rawBody: string = typeof response.result === 'string' ? response.result : '';

    // 401：仅当会话认证失效时清理本地凭据
    if (statusCode === 401 && attachCookie) {
      // 竞态守卫：并发请求可能已轮换保存新 Cookie；只清自己实际使用的那一枚，避免旧请求 401 误清新会话
      try {
        const current: SessionReadResult = await this.authStore.readSession();
        if (current.status === 'ok' && current.cookie === cookieUsed) {
          hilog.warn(LOG_DOMAIN, LOG_TAG, 'received 401 on authenticated API, clearing session');
          await this.authStore.clearSession();
        } else {
          hilog.warn(LOG_DOMAIN, LOG_TAG, 'received 401 but session already rotated, keeping newer cookie');
        }
      } catch (clearErr) {
        hilog.error(LOG_DOMAIN, LOG_TAG, 'clearSession after 401 failed');
      }
      throw new ApiError('unauthorized', '登录会话已失效，请重新确认登录', 401, extractErrorMessageFromBody(rawBody, 401));
    }

    // 任意响应若出现 Set-Cookie（含登录下发、正常轮换、或服务端主动删 Cookie）统一同步到 AuthStore
    const cookieUpdate: CookieUpdate = extractSessionCookieUpdate(response, Date.now());
    if (cookieUpdate.kind === 'set') {
      hilog.info(LOG_DOMAIN, LOG_TAG, 'cookie extracted from %{public}s, force=%{public}s',
        cookieUpdate.source, forceCookieSave ? 'true' : 'false');
      const saveOpts: SaveSessionOptions = {
        requestStartedAtMs: requestStartedAtMs,
        force: forceCookieSave
      };
      try {
        await this.authStore.saveSession(cookieUpdate.value, saveOpts);
      } catch (saveErr) {
        const msg: string = saveErr instanceof AuthStoreError ? saveErr.message : '会话凭据保存失败';
        throw new ApiError('storage_error', msg, statusCode);
      }
    } else if (cookieUpdate.kind === 'clear') {
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'server cleared session cookie via Set-Cookie');
      try {
        await this.authStore.clearSession();
      } catch (_clearErr) {
        hilog.error(LOG_DOMAIN, LOG_TAG, 'clearSession on cookie deletion failed');
      }
    }

    if (statusCode < 200 || statusCode >= 300) {
      const errDetail: string = extractErrorMessageFromBody(rawBody, statusCode);
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'HTTP non-2xx status=%{public}d', statusCode);
      throw new ApiError('http_error', '服务返回异常（' + statusCode.toString() + '）：' + errDetail, statusCode, errDetail);
    }

    return response;
  }

  /**
   * 1. 启动登录：POST /api/auth/qr/start body {}
   */
  async startQrLogin(): Promise<QrStartResult> {
    const url: string = AUTH_BASE_URL + '/api/auth/qr/start';
    const response: http.HttpResponse = await this.executeRequest(
      url,
      http.RequestMethod.POST,
      '{}',
      false,
      false
    );
    const rawBody: string = typeof response.result === 'string' ? response.result : '';
    const obj: JsonObject | null = asJsonObject(parseJsonValue(rawBody));
    if (obj === null) {
      throw new ApiError('parse_error', 'qr/start 返回非 JSON 对象', response.responseCode as number);
    }

    const id: string = readStringField(obj, 'id').trim();
    const pollSecret: string = readStringField(obj, 'poll_secret').trim();
    const code: string = readStringField(obj, 'code').trim();
    const expiresInSec: number = readNumberField(obj, 'expires_in', 180);

    if (id.length === 0 || pollSecret.length === 0 || code.length === 0) {
      throw new ApiError('parse_error', 'qr/start 缺少必要字段（id/poll_secret/code）', response.responseCode as number);
    }

    // 禁止打印 code 与 poll_secret
    hilog.info(LOG_DOMAIN, LOG_TAG, 'qr/start ok, expiresInSec=%{public}d', expiresInSec);
    const result: QrStartResult = {
      id: id,
      pollSecret: pollSecret,
      code: code,
      expiresInSec: expiresInSec > 0 ? expiresInSec : 180
    };
    return result;
  }

  /**
   * 2. 轮询确认态：POST /api/auth/qr/status body {id, poll_secret, secret}
   */
  async pollQrStatus(id: string, pollSecret: string, code: string): Promise<QrStatusResult> {
    const url: string = AUTH_BASE_URL + '/api/auth/qr/status';
    const payload: QrStatusPayload = buildQrStatusBody(id, pollSecret, code);
    const response: http.HttpResponse = await this.executeRequest(
      url,
      http.RequestMethod.POST,
      JSON.stringify(payload),
      false,
      true
    );

    const cookieUpdate: CookieUpdate = extractSessionCookieUpdate(response, Date.now());
    const cookieSaved: boolean = cookieUpdate.kind === 'set';

    const rawBody: string = typeof response.result === 'string' ? response.result : '';
    const obj: JsonObject | null = asJsonObject(parseJsonValue(rawBody));
    const rawStatus: string = obj !== null ? readStringField(obj, 'status') : '';
    const message: string = obj !== null ? readStringField(obj, 'message') : '';

    let state: QrPollState = normalizeQrPollState(rawStatus);
    // 若响应已直接种下有效 arm_gate_session，即使 body 的 status 文案不同也视为 approved
    if (cookieSaved && (state === 'unknown' || state === 'pending')) {
      state = 'approved';
    }

    hilog.info(LOG_DOMAIN, LOG_TAG, 'qr/status state=%{public}s, cookieSaved=%{public}s',
      state, cookieSaved ? 'true' : 'false');

    const result: QrStatusResult = {
      state: state,
      rawStatus: rawStatus,
      cookieSaved: cookieSaved,
      message: message
    };
    return result;
  }

  /**
   * 3. 拉取待办：GET /auth/todo/api/tasks?include_done=1
   */
  async fetchTasks(): Promise<TaskItem[]> {
    const url: string = CALENDAR_BASE_URL + '/auth/todo/api/tasks?include_done=1';
    const response: http.HttpResponse = await this.executeRequest(
      url,
      http.RequestMethod.GET,
      null,
      true,
      false
    );

    const rawBody: string = typeof response.result === 'string' ? response.result : '';
    const parsed: JsonValue = parseJsonValue(rawBody);
    const extracted: RawTaskExtraction | null = extractRawTaskArray(parsed);
    if (extracted === null) {
      throw new ApiError('parse_error', '任务列表外层 JSON 结构未识别，请核对后端响应形状', response.responseCode as number);
    }

    const tasks: TaskItem[] = [];
    const statusSamples: Set<string> = new Set<string>();
    for (let i: number = 0; i < extracted.items.length; i++) {
      const task: TaskItem | null = parseSingleTask(extracted.items[i], i);
      if (task !== null) {
        tasks.push(task);
        if (task.statusRaw.length > 0 && statusSamples.size < 6) {
          statusSamples.add(task.statusRaw);
        }
      }
    }

    hilog.info(LOG_DOMAIN, LOG_TAG, 'tasks fetched, shape=%{public}s, count=%{public}d, statusKinds=%{public}d',
      extracted.shapeLabel, tasks.length, statusSamples.size);
    return tasks;
  }

  /**
   * 4. 标记完成：POST /auth/todo/api/tasks/{id}/complete body {}
   */
  async completeTask(taskId: string): Promise<void> {
    const encodedId: string = encodeURIComponent(taskId);
    const url: string = CALENDAR_BASE_URL + '/auth/todo/api/tasks/' + encodedId + '/complete';
    await this.executeRequest(
      url,
      http.RequestMethod.POST,
      '{}',
      true,
      false
    );
    hilog.info(LOG_DOMAIN, LOG_TAG, 'task completed');
  }

  /**
   * 5. 快速创建：POST /auth/todo/api/tasks body {title, due, domain}
   */
  async createTask(input: CreateTaskInput): Promise<void> {
    const url: string = CALENDAR_BASE_URL + '/auth/todo/api/tasks';
    const payload: CreateTaskPayload = {
      title: input.title.trim(),
      due: input.due.trim(),
      domain: input.domain.trim()
    };
    await this.executeRequest(
      url,
      http.RequestMethod.POST,
      JSON.stringify(payload),
      true,
      false
    );
    hilog.info(LOG_DOMAIN, LOG_TAG, 'task created');
  }
}
```

---

### d) `entry/src/main/ets/pages/Index.ets`

```arkts
import { common } from '@kit.AbilityKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import {
  AuthStore,
  AuthStoreHolder,
  SessionReadResult,
  StorageBackend
} from '../common/AuthStore';
import {
  ApiClient,
  ApiError,
  CreateTaskInput,
  MAIN_UI_API_CONFIG,
  QrStartResult,
  QrStatusResult,
  TaskDueBucket,
  TaskItem,
  classifyTaskDue,
  filterAndSortTodayTasks,
  formatDueBadge,
  formatLocalDateYmd
} from '../common/ApiClient';

const LOG_DOMAIN: number = 0x2037;
const LOG_TAG: string = 'IndexPage';

const POLL_BASE_INTERVAL_MS: number = 2000;
const POLL_MAX_BACKOFF_MS: number = 10000;
const POLL_MAX_CONSECUTIVE_ERRORS: number = 5;

type AuthUiState = 'checking' | 'logged_out' | 'logged_in' | 'storage_error';

/**
 * 使用 @Observed + @ObjectLink，保证 ForEach key 严格使用任务 id 时，
 * Checkbox 乐观勾选与失败回滚仍能精准驱动单行局部刷新。
 */
@Observed
class TaskRowModel {
  id: string;
  title: string;
  dueBadge: string;
  dueBucket: TaskDueBucket;
  domain: string;
  priority: string;
  isDone: boolean;
  isSyncing: boolean;

  constructor(task: TaskItem, nowMs: number, isSyncing: boolean) {
    this.id = task.id;
    this.title = task.title;
    this.dueBadge = formatDueBadge(task, nowMs);
    this.dueBucket = classifyTaskDue(task, nowMs);
    this.domain = task.domain;
    this.priority = task.priority;
    this.isDone = task.isDone;
    this.isSyncing = isSyncing;
  }

  syncFromTask(task: TaskItem, nowMs: number, isSyncing: boolean): void {
    this.title = task.title;
    this.dueBadge = formatDueBadge(task, nowMs);
    this.dueBucket = classifyTaskDue(task, nowMs);
    this.domain = task.domain;
    this.priority = task.priority;
    this.isDone = task.isDone;
    this.isSyncing = isSyncing;
  }
}

function cloneTaskWithDone(src: TaskItem, done: boolean): TaskItem {
  const copy: TaskItem = {
    id: src.id,
    title: src.title,
    dueRaw: src.dueRaw,
    dueDateMs: src.dueDateMs,
    dueHasTime: src.dueHasTime,
    statusRaw: done ? 'done' : src.statusRaw,
    isDone: done,
    domain: src.domain,
    priority: src.priority
  };
  return copy;
}

@Component
struct TaskItemRow {
  @ObjectLink item: TaskRowModel;
  onComplete: (row: TaskRowModel) => void = (): void => {
  };

  private dueBadgeColor(): string {
    if (this.item.isDone) {
      return '#999999';
    }
    if (this.item.dueBucket === 'overdue') {
      return '#D93025';
    }
    if (this.item.dueBucket === 'unparsed') {
      return '#C26D00';
    }
    if (this.item.dueBucket === 'today') {
      return '#0A59F7';
    }
    return '#666666';
  }

  build() {
    Row({ space: 10 }) {
      // Checkbox 状态完全由数据源 item.isDone 驱动；后端无取消完成接口，已完成项禁用防误触
      Checkbox({ name: this.item.id })
        .select(this.item.isDone)
        .selectedColor('#0A59F7')
        .shape(CheckBoxShape.ROUNDED_SQUARE)
        .width(22)
        .height(22)
        .enabled(!this.item.isDone && !this.item.isSyncing)
        .onChange((checked: boolean): void => {
          // 忽略由数据源编程式更新/回滚触发的同值回调
          if (checked === this.item.isDone) {
            return;
          }
          if (checked) {
            this.onComplete(this.item);
          }
        })

      Column({ space: 4 }) {
        Text(this.item.title)
          .fontSize(15)
          .fontColor(this.item.isDone ? '#8C8C8C' : '#181818')
          .decoration({
            type: this.item.isDone ? TextDecorationType.LineThrough : TextDecorationType.None
          })
          .maxLines(2)
          .textOverflow({ overflow: TextOverflow.Ellipsis })

        Row({ space: 8 }) {
          Text(this.item.dueBadge)
            .fontSize(12)
            .fontColor(this.dueBadgeColor())

          if (this.item.domain.length > 0) {
            Text('#' + this.item.domain)
              .fontSize(12)
              .fontColor('#666666')
          }

          if (this.item.priority.length > 0) {
            Text('P:' + this.item.priority)
              .fontSize(12)
              .fontColor('#666666')
          }

          if (this.item.isSyncing) {
            Text('同步中...')
              .fontSize(12)
              .fontColor('#0A59F7')
          }
        }
      }
      .layoutWeight(1)
      .alignItems(HorizontalAlign.Start)
    }
    .width('100%')
    .padding({ left: 12, right: 12, top: 10, bottom: 10 })
    .backgroundColor(this.item.isDone ? '#F7F8FA' : '#FFFFFF')
    .borderRadius(10)
  }
}

@Entry
@Component
struct Index {
  @State authState: AuthUiState = 'checking';
  @State storageBackend: StorageBackend = 'none';
  @State cookieBytes: number = 0;
  @State errorMessage: string = '';

  // QR 确认码登录态
  @State isStartingQr: boolean = false;
  @State isPollingQr: boolean = false;
  @State qrCode: string = '';
  @State qrRemainSec: number = 0;
  @State qrStatusHint: string = '';

  // 待办列表态
  @State todayRows: TaskRowModel[] = [];
  @State totalFetchedCount: number = 0;
  @State undoneTodayCount: number = 0;
  @State doneTodayCount: number = 0;
  @State isLoadingTasks: boolean = false;

  // 快速添加输入态
  @State newTaskTitle: string = '';
  @State newTaskDomain: string = '';
  @State newTaskUseTodayDue: boolean = true;
  @State isCreatingTask: boolean = false;

  private authStore: AuthStore | null = null;
  private apiClient: ApiClient | null = null;
  private allTasks: TaskItem[] = [];
  private rowCache: Map<string, TaskRowModel> = new Map<string, TaskRowModel>();
  private syncingIds: Set<string> = new Set<string>();
  private sessionCompletedIds: Set<string> = new Set<string>();

  // 轮询生命周期控制
  private isPageActive: boolean = false;
  private pollGeneration: number = 0;
  private pollTimerId: number = -1;
  private countdownTimerId: number = -1;
  private activeQrId: string = '';
  private activePollSecret: string = '';
  private activeQrExpireAtMs: number = 0;
  private pollConsecutiveErrors: number = 0;

  aboutToAppear(): void {
    this.isPageActive = true;
    try {
      const hostContext: common.Context | undefined = this.getUIContext().getHostContext();
      this.authStore = AuthStoreHolder.getOrCreate(hostContext);
      this.apiClient = new ApiClient(this.authStore, MAIN_UI_API_CONFIG);
      this.bootstrapSession();
    } catch (err) {
      const msg: string = err instanceof Error ? err.message : '初始化存储上下文失败';
      this.authState = 'storage_error';
      this.errorMessage = msg;
      hilog.error(LOG_DOMAIN, LOG_TAG, 'aboutToAppear init failed');
    }
  }

  aboutToDisappear(): void {
    this.isPageActive = false;
    this.stopQrPolling();
  }

  private async bootstrapSession(): Promise<void> {
    if (this.authStore === null) {
      return;
    }
    this.authState = 'checking';
    this.errorMessage = '';

    const result: SessionReadResult = await this.authStore.readSession();
    if (!this.isPageActive) {
      return;
    }

    if (result.status === 'ok') {
      this.authState = 'logged_in';
      this.storageBackend = result.backend;
      this.cookieBytes = result.byteLength;
      await this.refreshTasks();
      return;
    }

    if (result.status === 'storage_error') {
      this.authState = 'storage_error';
      this.storageBackend = result.backend;
      this.errorMessage = result.errorMessage + '（不会自动清空会话，请解锁或重试）';
      return;
    }

    this.authState = 'logged_out';
    this.storageBackend = 'none';
    this.cookieBytes = 0;
  }

  private clearPollTimers(): void {
    if (this.pollTimerId !== -1) {
      clearTimeout(this.pollTimerId);
      this.pollTimerId = -1;
    }
    if (this.countdownTimerId !== -1) {
      clearInterval(this.countdownTimerId);
      this.countdownTimerId = -1;
    }
  }

  private stopQrPolling(): void {
    this.pollGeneration += 1;
    this.clearPollTimers();
    this.isPollingQr = false;
    this.activeQrId = '';
    this.activePollSecret = '';
    this.activeQrExpireAtMs = 0;
    this.pollConsecutiveErrors = 0;
  }

  private async handleStartQrLogin(): Promise<void> {
    if (this.apiClient === null || this.isStartingQr) {
      return;
    }
    // 防止多次点击同时拉起多个轮询：先彻底停掉旧轮询代际
    this.stopQrPolling();
    const myGen: number = this.pollGeneration;

    this.isStartingQr = true;
    this.errorMessage = '';
    this.qrCode = '';
    this.qrRemainSec = 0;
    this.qrStatusHint = '正在向 auth 服务申请确认码...';

    try {
      const started: QrStartResult = await this.apiClient.startQrLogin();
      if (!this.isPageActive || myGen !== this.pollGeneration) {
        return;
      }

      this.activeQrId = started.id;
      this.activePollSecret = started.pollSecret;
      this.qrCode = started.code;
      this.activeQrExpireAtMs = Date.now() + started.expiresInSec * 1000;
      this.qrRemainSec = started.expiresInSec;
      this.isPollingQr = true;
      this.pollConsecutiveErrors = 0;
      this.qrStatusHint = '请在已登录设备上确认此确认码，正在等待确认...';

      this.startCountdownTimer(myGen);
      this.scheduleNextPoll(myGen, POLL_BASE_INTERVAL_MS);
    } catch (err) {
      if (!this.isPageActive || myGen !== this.pollGeneration) {
        return;
      }
      this.qrStatusHint = '';
      this.errorMessage = this.formatErrorMessage(err, '获取确认码失败');
    } finally {
      if (this.isPageActive) {
        this.isStartingQr = false;
      }
    }
  }

  private startCountdownTimer(gen: number): void {
    if (this.countdownTimerId !== -1) {
      clearInterval(this.countdownTimerId);
    }
    this.countdownTimerId = setInterval((): void => {
      if (!this.isPageActive || gen !== this.pollGeneration) {
        this.clearPollTimers();
        return;
      }
      const remainMs: number = this.activeQrExpireAtMs - Date.now();
      if (remainMs <= 0) {
        this.stopQrPolling();
        this.qrRemainSec = 0;
        this.qrStatusHint = '确认码已过期，请点击下方按钮重新获取';
        return;
      }
      this.qrRemainSec = Math.ceil(remainMs / 1000);
    }, 1000);
  }

  private scheduleNextPoll(gen: number, delayMs: number): void {
    if (!this.isPageActive || gen !== this.pollGeneration) {
      return;
    }
    if (this.pollTimerId !== -1) {
      clearTimeout(this.pollTimerId);
    }
    this.pollTimerId = setTimeout((): void => {
      this.pollTimerId = -1;
      this.executeSinglePoll(gen);
    }, delayMs);
  }

  private async executeSinglePoll(gen: number): Promise<void> {
    if (!this.isPageActive || gen !== this.pollGeneration || this.apiClient === null) {
      return;
    }
    if (Date.now() >= this.activeQrExpireAtMs) {
      this.stopQrPolling();
      this.qrRemainSec = 0;
      this.qrStatusHint = '确认码已过期，请重新获取';
      return;
    }

    try {
      const res: QrStatusResult = await this.apiClient.pollQrStatus(
        this.activeQrId,
        this.activePollSecret,
        this.qrCode
      );
      if (!this.isPageActive || gen !== this.pollGeneration) {
        return;
      }

      this.pollConsecutiveErrors = 0;

      if (res.state === 'approved') {
        this.stopQrPolling();
        if (!res.cookieSaved) {
          this.qrStatusHint = '设备已确认，但响应中未解析到 arm_gate_session Cookie';
          this.errorMessage = '后端已返回 approved 但未提取到 Set-Cookie，请按核对清单检查响应头';
          return;
        }
        this.qrCode = '';
        this.qrRemainSec = 0;
        this.qrStatusHint = '';
        await this.bootstrapSession();
        return;
      }

      if (res.state === 'expired') {
        this.stopQrPolling();
        this.qrRemainSec = 0;
        this.qrStatusHint = '确认码已失效，请重新获取';
        return;
      }

      if (res.state === 'rejected') {
        this.stopQrPolling();
        this.qrRemainSec = 0;
        this.qrStatusHint = '已在另一设备拒绝本次登录，请重新获取';
        return;
      }

      this.qrStatusHint = '等待确认中（状态：' + (res.rawStatus.length > 0 ? res.rawStatus : 'pending') + '）...';
      this.scheduleNextPoll(gen, POLL_BASE_INTERVAL_MS);
    } catch (err) {
      if (!this.isPageActive || gen !== this.pollGeneration) {
        return;
      }
      this.pollConsecutiveErrors += 1;
      const errText: string = this.formatErrorMessage(err, '轮询失败');

      if (err instanceof ApiError && err.kind === 'http_error' &&
        (err.httpStatus === 401 || err.httpStatus === 404 || err.httpStatus === 410)) {
        // 服务端以非 2xx 表达过期/不存在时是终态，不要当网络波动退避重试 5 次
        this.stopQrPolling();
        this.qrRemainSec = 0;
        this.qrStatusHint = '确认码已失效（HTTP ' + err.httpStatus.toString() + '），请重新获取';
        return;
      }

      if (err instanceof ApiError && err.kind === 'storage_error') {
        this.stopQrPolling();
        this.errorMessage = '登录凭据保存失败：' + errText;
        return;
      }

      if (this.pollConsecutiveErrors >= POLL_MAX_CONSECUTIVE_ERRORS) {
        this.stopQrPolling();
        this.qrStatusHint = '连续轮询失败已停止，请检查网络后重新获取确认码';
        this.errorMessage = errText;
        return;
      }

      // 指数退避：2s -> 4s -> 8s（上限 10s）
      const backoffMs: number = Math.min(
        POLL_BASE_INTERVAL_MS * Math.pow(2, this.pollConsecutiveErrors - 1),
        POLL_MAX_BACKOFF_MS
      );
      const secText: string = Math.round(backoffMs / 1000).toString();
      this.qrStatusHint = '网络波动，' + secText + ' 秒后自动重试（' +
        this.pollConsecutiveErrors.toString() + '/' + POLL_MAX_CONSECUTIVE_ERRORS.toString() + '）';
      this.scheduleNextPoll(gen, backoffMs);
    }
  }

  private async refreshTasks(): Promise<void> {
    if (this.apiClient === null || this.isLoadingTasks) {
      return;
    }
    this.isLoadingTasks = true;
    this.errorMessage = '';

    try {
      const fetched: TaskItem[] = await this.apiClient.fetchTasks();
      if (!this.isPageActive) {
        return;
      }
      this.allTasks = fetched;
      this.totalFetchedCount = fetched.length;
      this.sessionCompletedIds.clear();
      this.rebuildTodayRows();
      await this.refreshSessionMetaBadge();
    } catch (err) {
      if (!this.isPageActive) {
        return;
      }
      if (this.handleIfUnauthorized(err)) {
        return;
      }
      this.errorMessage = this.formatErrorMessage(err, '拉取待办列表失败');
    } finally {
      if (this.isPageActive) {
        this.isLoadingTasks = false;
      }
    }
  }

  private async refreshSessionMetaBadge(): Promise<void> {
    if (this.authStore === null) {
      return;
    }
    const readRes: SessionReadResult = await this.authStore.readSession();
    if (this.isPageActive && readRes.status === 'ok') {
      this.storageBackend = readRes.backend;
      this.cookieBytes = readRes.byteLength;
    }
  }

  private rebuildTodayRows(): void {
    const nowMs: number = Date.now();
    const pinned: Set<string> = new Set<string>();
    this.syncingIds.forEach((id: string): void => {
      pinned.add(id);
    });
    this.sessionCompletedIds.forEach((id: string): void => {
      pinned.add(id);
    });

    const filtered: TaskItem[] = filterAndSortTodayTasks(this.allTasks, nowMs, pinned);
    const nextRows: TaskRowModel[] = [];
    const aliveIds: Set<string> = new Set<string>();
    let undone: number = 0;
    let done: number = 0;

    for (let i: number = 0; i < filtered.length; i++) {
      const task: TaskItem = filtered[i];
      aliveIds.add(task.id);
      if (task.isDone) {
        done += 1;
      } else {
        undone += 1;
      }
      const isSyncing: boolean = this.syncingIds.has(task.id);
      const cached: TaskRowModel | undefined = this.rowCache.get(task.id);
      if (cached !== undefined) {
        cached.syncFromTask(task, nowMs, isSyncing);
        nextRows.push(cached);
      } else {
        const created: TaskRowModel = new TaskRowModel(task, nowMs, isSyncing);
        this.rowCache.set(task.id, created);
        nextRows.push(created);
      }
    }

    // 清理不再显示的缓存项，防止长期累积
    const cacheKeys: string[] = Array.from(this.rowCache.keys());
    for (let i: number = 0; i < cacheKeys.length; i++) {
      if (!aliveIds.has(cacheKeys[i])) {
        this.rowCache.delete(cacheKeys[i]);
      }
    }

    this.undoneTodayCount = undone;
    this.doneTodayCount = done;
    this.todayRows = nextRows;
  }

  private replaceTaskInAllTasks(taskId: string, done: boolean): void {
    const updated: TaskItem[] = [];
    for (let i: number = 0; i < this.allTasks.length; i++) {
      const item: TaskItem = this.allTasks[i];
      if (item.id === taskId) {
        updated.push(cloneTaskWithDone(item, done));
      } else {
        updated.push(item);
      }
    }
    this.allTasks = updated;
  }

  /**
   * 勾选完成：乐观更新数据源与行模型，失败立即回滚。
   */
  private async handleCompleteTask(row: TaskRowModel): Promise<void> {
    if (this.apiClient === null || row.isDone || this.syncingIds.has(row.id)) {
      return;
    }
    const targetId: string = row.id;

    // 1. 乐观更新
    this.errorMessage = '';
    this.syncingIds.add(targetId);
    this.sessionCompletedIds.add(targetId);
    row.isDone = true;
    row.isSyncing = true;
    this.replaceTaskInAllTasks(targetId, true);
    this.rebuildTodayRows();

    try {
      await this.apiClient.completeTask(targetId);
      if (!this.isPageActive) {
        return;
      }
      this.syncingIds.delete(targetId);
      row.isSyncing = false;
      this.rebuildTodayRows();
    } catch (err) {
      if (!this.isPageActive) {
        return;
      }
      this.syncingIds.delete(targetId);
      if (this.handleIfUnauthorized(err)) {
        return;
      }
      // 2. 失败回滚
      this.sessionCompletedIds.delete(targetId);
      row.isDone = false;
      row.isSyncing = false;
      this.replaceTaskInAllTasks(targetId, false);
      this.rebuildTodayRows();
      this.errorMessage = '完成失败，已回滚：' + this.formatErrorMessage(err, '请重试');
    }
  }

  private async handleCreateTask(): Promise<void> {
    if (this.apiClient === null || this.isCreatingTask) {
      return;
    }
    const title: string = this.newTaskTitle.trim();
    if (title.length === 0) {
      this.errorMessage = '请输入待办标题';
      return;
    }

    this.isCreatingTask = true;
    this.errorMessage = '';

    const dueStr: string = this.newTaskUseTodayDue ? formatLocalDateYmd(new Date()) : '';
    const input: CreateTaskInput = {
      title: title,
      due: dueStr,
      domain: this.newTaskDomain.trim()
    };

    try {
      await this.apiClient.createTask(input);
      if (!this.isPageActive) {
        return;
      }
      this.newTaskTitle = '';
      // 添加成功后刷新列表以同步服务端生成的 id / 字段格式
      await this.refreshTasks();
    } catch (err) {
      if (!this.isPageActive) {
        return;
      }
      if (this.handleIfUnauthorized(err)) {
        return;
      }
      this.errorMessage = '添加待办失败：' + this.formatErrorMessage(err, '请重试');
    } finally {
      if (this.isPageActive) {
        this.isCreatingTask = false;
      }
    }
  }

  private async handleLogout(): Promise<void> {
    this.stopQrPolling();
    this.errorMessage = '';
    if (this.authStore !== null) {
      try {
        await this.authStore.clearSession();
      } catch (err) {
        this.errorMessage = this.formatErrorMessage(err, '清理本地会话失败');
      }
    }
    this.resetToLoggedOut('');
  }

  private handleIfUnauthorized(err: Object): boolean {
    if (err instanceof ApiError && err.kind === 'unauthorized') {
      this.resetToLoggedOut(err.message);
      return true;
    }
    return false;
  }

  private resetToLoggedOut(notice: string): void {
    this.stopQrPolling();
    this.authState = 'logged_out';
    this.storageBackend = 'none';
    this.cookieBytes = 0;
    this.allTasks = [];
    this.todayRows = [];
    this.rowCache.clear();
    this.syncingIds.clear();
    this.sessionCompletedIds.clear();
    this.totalFetchedCount = 0;
    this.undoneTodayCount = 0;
    this.doneTodayCount = 0;
    this.qrCode = '';
    this.qrRemainSec = 0;
    this.qrStatusHint = '';
    this.errorMessage = notice;
  }

  private formatErrorMessage(err: Object, fallback: string): string {
    if (err instanceof ApiError) {
      return err.message;
    }
    if (err instanceof Error && err.message.length > 0) {
      return err.message;
    }
    return fallback;
  }

  private authStatusLabel(): string {
    if (this.authState === 'checking') {
      return '正在检查会话...';
    }
    if (this.authState === 'logged_in') {
      const storeLabel: string = this.storageBackend === 'asset' ? 'AssetStore' : 'GSKV 兜底';
      return '已登录 · ' + storeLabel + ' (' + this.cookieBytes.toString() + 'B)';
    }
    if (this.authState === 'storage_error') {
      return '存储异常（未清除会话）';
    }
    return '未登录';
  }

  @Builder
  private buildStatusBar() {
    Row({ space: 8 }) {
      Column({ space: 2 }) {
        Text('ARM 待办探针')
          .fontSize(18)
          .fontWeight(FontWeight.Bold)
          .fontColor('#181818')

        Text(this.authStatusLabel())
          .fontSize(12)
          .fontColor(this.authState === 'logged_in' ? '#137333' :
            (this.authState === 'storage_error' ? '#D93025' : '#666666'))
      }
      .alignItems(HorizontalAlign.Start)

      Blank()

      if (this.authState === 'logged_in') {
        Button(this.isLoadingTasks ? '刷新中' : '刷新')
          .height(34)
          .fontSize(13)
          .enabled(!this.isLoadingTasks)
          .onClick((): void => {
            this.refreshTasks();
          })

        Button('退出')
          .height(34)
          .fontSize(13)
          .backgroundColor('#EFEFEF')
          .fontColor('#D93025')
          .onClick((): void => {
            this.handleLogout();
          })
      } else if (this.authState === 'storage_error') {
        Button('重试读取')
          .height(34)
          .fontSize(13)
          .onClick((): void => {
            this.bootstrapSession();
          })
      }
    }
    .width('100%')
    .padding({ left: 16, right: 16, top: 12, bottom: 10 })
    .backgroundColor('#FFFFFF')
  }

  @Builder
  private buildErrorBanner() {
    if (this.errorMessage.length > 0) {
      Row({ space: 8 }) {
        Text(this.errorMessage)
          .fontSize(13)
          .fontColor('#B3261E')
          .layoutWeight(1)

        Text('关闭')
          .fontSize(12)
          .fontColor('#B3261E')
          .padding({ left: 8, right: 4, top: 4, bottom: 4 })
          .onClick((): void => {
            this.errorMessage = '';
          })
      }
      .width('100%')
      .padding({ left: 14, right: 14, top: 10, bottom: 10 })
      .backgroundColor('#FCE8E6')
      .borderRadius(8)
    }
  }

  @Builder
  private buildLoginSection() {
    Column({ space: 16 }) {
      Text('通过已登录设备确认登录')
        .fontSize(16)
        .fontWeight(FontWeight.Medium)
        .fontColor('#181818')

      if (this.qrCode.length > 0) {
        Column({ space: 8 }) {
          Text('确认码')
            .fontSize(13)
            .fontColor('#666666')

          Text(this.qrCode)
            .fontSize(38)
            .fontWeight(FontWeight.Bold)
            .fontColor('#0A59F7')
            .letterSpacing(4)
            .copyOption(CopyOptions.LocalDevice)

          if (this.qrRemainSec > 0) {
            Text('剩余有效时间：' + this.qrRemainSec.toString() + ' 秒')
              .fontSize(13)
              .fontColor('#555555')
          }
        }
        .width('100%')
        .padding(20)
        .backgroundColor('#F4F8FF')
        .borderRadius(12)
      }

      if (this.qrStatusHint.length > 0) {
        Row({ space: 8 }) {
          if (this.isPollingQr) {
            LoadingProgress()
              .width(18)
              .height(18)
          }
          Text(this.qrStatusHint)
            .fontSize(13)
            .fontColor('#444444')
            .layoutWeight(1)
        }
        .width('100%')
      }

      Row({ space: 12 }) {
        Button(this.isStartingQr ? '申请中...' : (this.qrCode.length > 0 ? '重新获取确认码' : '登录 / 获取确认码'))
          .layoutWeight(1)
          .height(44)
          .enabled(!this.isStartingQr)
          .onClick((): void => {
            this.handleStartQrLogin();
          })

        if (this.isPollingQr) {
          Button('取消')
            .height(44)
            .backgroundColor('#EFEFEF')
            .fontColor('#333333')
            .onClick((): void => {
              this.stopQrPolling();
              this.qrStatusHint = '已取消轮询';
            })
        }
      }
      .width('100%')
    }
    .width('100%')
    .padding(18)
    .backgroundColor('#FFFFFF')
    .borderRadius(12)
  }

  @Builder
  private buildTodoSection() {
    Column({ space: 10 }) {
      // 快速添加区域
      Column({ space: 8 }) {
        Row({ space: 8 }) {
          TextInput({ placeholder: '快速添加待办标题...', text: this.newTaskTitle })
            .layoutWeight(1)
            .height(40)
            .enterKeyType(EnterKeyType.Done)
            .onChange((val: string): void => {
              this.newTaskTitle = val;
            })
            .onSubmit((): void => {
              this.handleCreateTask();
            })

          Button(this.isCreatingTask ? '添加中' : '添加')
            .height(40)
            .enabled(!this.isCreatingTask && this.newTaskTitle.trim().length > 0)
            .onClick((): void => {
              this.handleCreateTask();
            })
        }
        .width('100%')

        Row({ space: 8 }) {
          Button(this.newTaskUseTodayDue ? '截止：今天' : '截止：无日期')
            .height(30)
            .fontSize(12)
            .backgroundColor(this.newTaskUseTodayDue ? '#E8F0FE' : '#F1F3F4')
            .fontColor(this.newTaskUseTodayDue ? '#0A59F7' : '#555555')
            .onClick((): void => {
              this.newTaskUseTodayDue = !this.newTaskUseTodayDue;
            })

          TextInput({ placeholder: 'domain（可选）', text: this.newTaskDomain })
            .layoutWeight(1)
            .height(30)
            .fontSize(12)
            .onChange((val: string): void => {
              this.newTaskDomain = val;
            })
        }
        .width('100%')
      }
      .width('100%')
      .padding(12)
      .backgroundColor('#FFFFFF')
      .borderRadius(12)

      // 统计行（便于探针核对过滤前后条数）
      Row() {
        Text('今日视图：未完成 ' + this.undoneTodayCount.toString() +
          ' · 已完成 ' + this.doneTodayCount.toString() +
          '（接口共返回 ' + this.totalFetchedCount.toString() + '）')
          .fontSize(12)
          .fontColor('#666666')
      }
      .width('100%')
      .padding({ left: 4, right: 4 })

      // 列表主体
      if (this.isLoadingTasks && this.todayRows.length === 0) {
        Column({ space: 8 }) {
          LoadingProgress().width(32).height(32)
          Text('加载待办中...').fontSize(13).fontColor('#666666')
        }
        .width('100%')
        .padding(32)
      } else if (this.todayRows.length === 0) {
        Text('今日视图暂无待办')
          .fontSize(14)
          .fontColor('#888888')
          .width('100%')
          .textAlign(TextAlign.Center)
          .padding(32)
      } else {
        List({ space: 8 }) {
          ForEach(this.todayRows, (row: TaskRowModel): void => {
            ListItem() {
              TaskItemRow({
                item: row,
                onComplete: (target: TaskRowModel): void => {
                  this.handleCompleteTask(target);
                }
              })
            }
          }, (row: TaskRowModel): string => row.id)
        }
        .width('100%')
        .layoutWeight(1)
      }
    }
    .width('100%')
    .layoutWeight(1)
  }

  build() {
    Column() {
      this.buildStatusBar()

      Column({ space: 12 }) {
        this.buildErrorBanner()

        if (this.authState === 'checking') {
          Column({ space: 8 }) {
            LoadingProgress().width(32).height(32)
            Text('正在读取本地会话...').fontSize(13).fontColor('#666666')
          }
          .width('100%')
          .padding(40)
        } else if (this.authState === 'logged_in') {
          this.buildTodoSection()
        } else {
          this.buildLoginSection()
        }
      }
      .width('100%')
      .layoutWeight(1)
      .padding(14)
    }
    .width('100%')
    .height('100%')
    .backgroundColor('#F2F4F7')
  }
}
```

---

## 4. 工程配置提醒

### 4.1 `entry/src/main/module.json5` 权限片段
仅需声明 `ohos.permission.INTERNET`。因 `AuthStore` 显式设置了 `IS_PERSISTENT: false`（卸载自动清除全权 Cookie），**不需要**声明 `ohos.permission.STORE_PERSISTENT_DATA`；同时 `deviceTypes` 覆盖手机（nova 14 Pro）与平板（MatePad）：

```json5
{
  "module": {
    "name": "entry",
    "type": "entry",
    "mainElement": "EntryAbility",
    "deviceTypes": [
      "phone",
      "tablet"
    ],
    "pages": "$profile:main_pages",
    "requestPermissions": [
      {
        "name": "ohos.permission.INTERNET"
      }
    ]
  }
}
```

### 4.2 `entry/src/main/resources/base/profile/main_pages.json`
确认页面路由包含 `pages/Index`（与 `EntryAbility.ets` 的 `loadContent('pages/Index')` 严格一致）：

```json
{
  "src": [
    "pages/Index"
  ]
}
```

---

## 5. 半天探针验证清单（仅验范围 B）

按顺序在 nova 14 Pro 或 MatePad 真机跑完即可判定范围 B 通过：

1. **编译与严格模式检查**
   - DevEco Studio 编译 `entry` HAP，0 ArkTS 严格模式报错（若 `JSON.parse` 触发工具链提示，按 `ApiClient.ets` `parseJsonValue()` 注释切换 `@kit.ArkTS` `JSON`）。
2. **登录拿 Cookie 与敏感日志审计**
   - 打开应用点击「登录 / 获取确认码」，确认大字确认码清晰展示、倒计时递减；连续快速双击确认不会并发起两个轮询。
   - 切到已登录设备确认，观察 2 秒左右自动进入已登录态，顶部状态行显示 `AssetStore (xxxB)` 或 `GSKV 兜底 (xxxB)`。
   - **日志审计**：在 DevEco Log 全局搜索实际确认码与 `arm_gate_session=`，确认命中数为 **0**；搜索 `AuthStore` / `ApiClient` 可看到 `backend=...`、`bytes=...`、`shape=...`。
3. **杀进程重开免登录**
   - 上滑彻底划掉应用进程（或 `hdc shell aa force-stop <bundleName>`），重新冷启应用。
   - 预期：无需重新登录，直接读取已保存会话并自动拉取今日待办列表。
4. **列表 / 乐观勾选 / 失败回滚 / 快速添加**
   - 核对列表是否正确展示逾期未完成（红标）、今日到期（蓝标）、无 due（灰标）及无法解析的 due 原串（橙标），已完成项置底并带删除线。
   - 开启飞行模式后勾选一条未完成任务：预期先瞬间勾上并置底，超时/网络错误后**自动回滚为未勾选并弹出错误横幅，且不退出登录**。
   - 关闭飞行模式后重新勾选该任务：预期保持已完成状态，点击「刷新」仍为已完成。
   - 使用快速添加分别提交「截止：今天」与「截止：无日期」两条任务：预期提交后输入框清空、列表自动刷新出现新任务。
5. **401 自动回登录态 vs 断网保会话**
   - 保持飞行模式点击「刷新」：预期报网络错误，**保持已登录态**；恢复网络再点「刷新」直接成功。
   - 在服务端撤销当前 `arm_gate_session`（或在 `auth` 网关登出该会话），回到 App 点击「刷新」：预期触发 `401`，自动清空本地 AssetStore + GSKV 凭据并回到未登录页且提示「登录会话已失效，请重新确认登录」。
   - 重新登录后点击「退出」：预期立即清空凭据，杀进程重开回到未登录态。
6. **跨进程（`FormExtensionAbility`）读同一会话验证**
   - 在工程中临时添加最简 `FormExtensionAbility` 探针（不写复杂卡片 UI），在 `onAddForm` / `onUpdateForm` 中调用：
     ```arkts
     const store: AuthStore = new AuthStore(this.context);
     const session: SessionReadResult = await store.readSession();
     hilog.info(0x2037, 'FormProbe', 'status=%{public}s, backend=%{public}s, bytes=%{public}d',
       session.status, session.backend, session.byteLength);
     ```
   - 先在主界面完成登录，再将卡片拖到桌面并触发一次刷新；若走 `AssetStore`，额外锁屏后再触发后台刷新一次。
   - 预期：在独立卡片进程日志中观察到 `status=ok` 且 `backend`、`bytes` 与主界面完全一致（验证跨进程上下文注入 + `DEVICE_FIRST_UNLOCKED` 锁屏可读）；若在主界面点「退出」后再刷新卡片，卡片进程立即读到 `status=unauthenticated`。
