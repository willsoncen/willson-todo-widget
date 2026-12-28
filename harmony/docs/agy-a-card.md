# 鸿蒙待办卡片 A 路：2x4（兼 4x4）动态服务卡片 + FormExtensionAbility 完整 ArkTS 代码

> 来源：Antigravity CLI `agy --model gemini-4-neon-xhigh --effort xhigh` 一路产出，Edison 质疑收敛后落盘（非原文转发）。
> 前提：现有 Cookie 会话接口（`calendar.arm.202237.xyz/auth/todo/api/tasks?include_done=1` + `POST .../{id}/complete {}`，`Cookie: arm_gate_session`；QR 登录在 `auth.arm.202237.xyz`），**不新增服务端端点、不做 Bearer Token**——推翻 `agy-neon-xhigh-raw.md` §1.4 的新端点/Scoped Token 建议。
> 状态：**未经真机编译验证**。§4 不确定点逐条核验前，不要当可直接上架代码。

## Edison 收敛意见（与 agy 原稿的分歧/修正）

1. **删 `scheduledUpdateTime`**：与 `updateDuration>0` 互斥，agy 原稿两者同写，已删（见 §2.1 说明）。
2. **无 due 任务被过滤**：`filterAndSortTodayTasks` 把 due 空/非法直接排除，严格符合「今日=due<=今天」，但若 brain.db 里大量待办没填 due，卡片会近乎空——探针第一步先数真实数据里 due 为空的未完成条数，再决定是否把无 due 也算今日。
3. **priority 方向未证**：代码暂按数值大优先（仅同 due 时的次序键，影响小）；抓一条真实样本确认服务端语义后再定，勿凭猜。
4. **401 即删 Cookie 是激进裁决**：好处是停重试、防卡片反复打失效会话；风险是服务端若以 401 表示临时网关问题会误杀有效会话。探针须先用伪造 Cookie 实测失效到底回 401 还是 302 跳登录页（§4-7）；若回 302，现代码只会报 parse 错误、不切未登录态，必须补 location 识别后才能用。
5. **回调 fire-and-forget**：`onUpdateForm/onFormEvent` 内 `void` 异步拉网，依赖系统在事件窗口内不杀进程——这是鸿蒙卡片常规写法，但探针要实测弱网（人为延迟 4s）下 updateForm 是否仍落地；不落地则需缩短超时而非加重试。
6. **complete 后本地移除 + best-effort GET 校正**（1 RTT 先行）采纳 agy 裁决，优于 POST+GET 串行等满 2 RTT；代价是重复任务（repeat_rule）完成后的下一期实例要等校正 GET 才出现，校正失败时下个 30min 周期自愈，可接受。
7. **Cookie 只存 AssetStoreKit、禁 GSKV 明文**采纳；GSKV 只存 formIds/快照（快照含任务标题，属个人数据但非凭据，沙箱内可接受）。

---
## 1. 关键取舍表

| 决策项 | 裁决方案 | 理由与边界处理 |
| :--- | :--- | :--- |
| Cookie 跨进程共享 | **AssetStoreKit** 存 `arm_gate_session` 纯值（`DEVICE_FIRST_UNLOCKED` + `OVERWRITE`），**禁存 GSKV 明文** | 同应用主进程与卡片进程共享 Asset 属主命名空间，底层走硬件加密避免明文落盘；首次解锁后卡片后台无感读取。**401 时**：卡片/主进程立即删 Asset 凭据，将快照置 `authRequired=true` 并广播所有卡片切到「点击去登录」态，停止重试。 |
| complete 后刷新策略 | **先 pending 灰显 → POST 2xx 本地移除（1 RTT）→ 后台 best-effort GET 校正**（否定等 POST+GET 2 RTT） | 卡片回调窗口仅 5–10s，等 2 RTT 易超时且交互迟滞；POST 响应体形态未知，2xx 即信任完成并从本地快照移除、递补下一条，再用异步 GET 对齐其他端变更/重复任务；若校正 GET 失败不覆盖本地结果。 |
| 乐观更新与回滚 | **两阶段乐观**：点击即标 `pendingIds` 灰显+删除线，不立即删行；POST 失败移出 `pendingIds` 原地复原+底部错误条 | 比「点击即删→失败又跳回」更稳定不闪烁；引入单调递增 `stateEpoch` 防止早于 POST 发起的旧 GET 回写把刚完成项复活。 |
| 防连点与在途去重 | **UI 禁点 + Ability 内存集合双防**：`inFlightCompleteIds` 按 `taskId` 去重，`refreshInFlight` 复用并发刷新，手动刷新加 1.5s 节流 | 杜绝卡片连点触发重复 POST 或并发拉取打爆回调窗口；进程 10s 回收后内存集合自然清空，无残留死锁风险。 |
| 2x4 / 4x4 共用 UI 与截断 | 共用 `TodoCard.ets`；`onAddForm` 读 `DIMENSION_KEY` 存入 `FormStore(formId→dimension)`，更新时按卡下发 `maxItems`（2x4=4，4x4=8） | 支持桌面同屏多尺寸卡片并存；由 Ability 端截断减少 IPC 负载，零布局抖动，不依赖卡片侧 `onAreaChange` 兼容度。 |
| 多进程缓存与快照 | **`@kit.ArkData` preferences `GSKV`**（`isStorageTypeSupported` 探测兜底 XML）存 `formMeta` 与 `TodoSnapshot` | 主进程与 `FormExtensionAbility` 并发读写，GSKV 原生多进程实时落盘免 `flush`，杜绝 XML 跨进程脏读覆盖。 |
| 冷启动与回调窗口控制 | `onAddForm` 同步读快照+凭据状态 **0ms 直接返回**，再异步拉网；`onUpdateForm` 异步拉取后 `updateForm` | 严格满足 5–10s 回调窗口硬约束，杜绝添卡白屏或 ANR 被杀；冷启动有缓存立即显示，无缓存短暂空态后自动刷出。 |
| 跨域 Cookie 收发 | 禁用隐式 Cookie Jar 跨域假设；登录从 `Set-Cookie` 与 `HttpResponse.cookies` 手动提取值，业务请求手动拼 `Cookie` 头 | `auth.*` 与 `calendar.*` 属不同子域，且 `http` 实例每次 `finally destroy`，手动提取+拼装最可控且日志零泄漏。 |
| 勾选控件实现 | **放弃内置 `Checkbox`**，自定义圆圈/✓ 图标 + `36vp×36vp` 独立热区，勾选/灰显态 100% 由 `LocalStorageProp('pendingIds')` 驱动 | 内置 `Checkbox` 内部托管勾选态，回滚或跨进程覆盖时易出现假完成；自定义渲染保证单向完成与回滚完全同步。 |
| 失效 formId 治理与定时刷新 | 保留 `updateDuration=1`（30min），不用 `setFormNextRefreshTime`；每次广播捕获 `16501001` 自动清理失效 `formId` | 主动 `updateForm` 不扣 50 次/日定时配额；`onRemoveForm` 与 `16501001` 懒清理双兜底，保持手机+平板多卡列表干净。 |

---

## 2. 完整代码实现

### 2.1 `entry/src/main/resources/base/profile/form_config.json`

```json
{
  "forms": [
    {
      "name": "todo_card",
      "displayName": "$string:todo_card_display_name",
      "description": "$string:todo_card_desc",
      "src": "./ets/widget/pages/TodoCard.ets",
      "uiSyntax": "arkts",
      "window": {
        "designWidth": 720,
        "autoDesignWidth": true
      },
      "colorMode": "auto",
      "isDynamic": true,
      "isDefault": true,
      "updateEnabled": true,
      "updateDuration": 1,
      "defaultDimension": "2*4",
      "supportDimensions": [
        "2*4",
        "4*4"
      ]
    }
  ]
}
```

> 说明：请在 `entry/src/main/resources/base/element/string.json` 补充 `todo_card_display_name`、`todo_card_desc`、`todo_form_ability_label`、`todo_form_ability_desc` 四个字符串资源；`updateDuration: 1`（30 分钟）；**不写 `scheduledUpdateTime`**——与 `updateDuration>0` 互斥，写了也失效（Edison 修正 agy 原稿）。

---

### 2.2 `entry/src/main/module.json5`（相关片段）

插入位置：位于 `entry/src/main/module.json5` 根对象 `"module": { ... }` 内部（与 `"abilities"` 同级）；保留你原有的 `"abilities"`（含 `EntryAbility`）配置不动，仅合并以下三个字段。

```json5
{
  "module": {
    // ... 保留原有 name / type / mainElement / pages / abilities 等字段 ...

    // 1. 插入/替换 module.deviceTypes：覆盖 nova 14 Pro + MatePad
    "deviceTypes": [
      "phone",
      "tablet"
    ],

    // 2. 插入/合并 module.requestPermissions：仅需网络权限（Asset 不设 IS_PERSISTENT，无需持久化权限）
    "requestPermissions": [
      {
        "name": "ohos.permission.INTERNET"
      }
    ],

    // 3. 插入/合并 module.extensionAbilities：声明动态服务卡片扩展能力
    "extensionAbilities": [
      {
        "name": "TodoFormAbility",
        "srcEntry": "./ets/entryformability/TodoFormAbility.ets",
        "label": "$string:todo_form_ability_label",
        "description": "$string:todo_form_ability_desc",
        "type": "form",
        "exported": true,
        "metadata": [
          {
            "name": "ohos.extension.form",
            "resource": "$profile:form_config"
          }
        ]
      }
    ]
  }
}
```

> 说明：`build-profile.json5` 中将 `targetSdkVersion` 设为 API 26，`compatibleSdkVersion` 设为 nova 14 Pro 与 MatePad 两台设备系统实际 API Level 的较低值。

---

### 2.3 `entry/src/main/ets/common/TodoTypes.ets`

> 本文件零 `@kit.*` 依赖，可同时被 `TodoFormAbility`、主界面和 `TodoCard` 卡片渲染进程安全导入。

```ts
// entry/src/main/ets/common/TodoTypes.ets

// FormDimension 数值常量（避免卡片渲染层直接依赖 FormKit）
export const FORM_DIM_2X4: number = 3;
export const FORM_DIM_4X4: number = 4;

// 各尺寸最大展示条数
export const MAX_ITEMS_2X4: number = 4;
export const MAX_ITEMS_4X4: number = 8;

// 服务端完整任务结构（用于过滤排序）
export interface TodoTask {
  id: string;
  title: string;
  due: string;
  statusRaw: string;
  completed: boolean;
  domain: string;
  priority: number;
  deleted: boolean;
  remindAt: string;
  repeatRule: string;
}

// 精简后的卡片展示条目（控制 FormBindingData IPC 体积）
export interface CardTodoItem {
  id: string;
  title: string;
  dueLabel: string;
  isOverdue: boolean;
  domain: string;
  priority: number;
}

// 存入 GSKV 的本地缓存快照
export interface TodoSnapshot {
  tasks: CardTodoItem[];
  updatedAt: number;
  authRequired: boolean;
  lastError: string;
  snapshotDateKey: number;
}

// 推送给卡片 LocalStorage 的完整负载
export interface CardRenderPayload {
  formId: string;
  dimension: number;
  maxItems: number;
  items: CardTodoItem[];
  totalCount: number;
  pendingIds: string[];
  authRequired: boolean;
  isRefreshing: boolean;
  updatedAtText: string;
  errorMsg: string;
}

// 卡片 postCardAction(message) 解析结构
export interface FormEventPayload {
  actionType: string;
  taskId: string;
  formId: string;
}

// 内部日期解析结果
interface ParsedDueInfo {
  valid: boolean;
  dayKey: number;
  sortTimestamp: number;
  hasExplicitTime: boolean;
  month: number;
  day: number;
  hour: number;
  minute: number;
}

// 内部排序包装结构
interface SortableTodoEntry {
  cardItem: CardTodoItem;
  dayKey: number;
  sortTimestamp: number;
}

export function getMaxItemsByDimension(dimension: number): number {
  if (dimension === FORM_DIM_4X4) {
    return MAX_ITEMS_4X4;
  }
  return MAX_ITEMS_2X4;
}

export function getLocalDateKey(date?: Date): number {
  const d: Date = date !== undefined ? date : new Date();
  return d.getFullYear() * 10000 + (d.getMonth() + 1) * 100 + d.getDate();
}

export function pad2(n: number): string {
  return n < 10 ? `0${n}` : `${n}`;
}

export function formatTimeHHMM(timestampMs: number): string {
  if (timestampMs <= 0) {
    return '--:--';
  }
  const d: Date = new Date(timestampMs);
  if (Number.isNaN(d.getTime())) {
    return '--:--';
  }
  return `${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
}

export function createEmptySnapshot(authRequired: boolean = false, lastError: string = ''): TodoSnapshot {
  return {
    tasks: [],
    updatedAt: 0,
    authRequired: authRequired,
    lastError: lastError,
    snapshotDateKey: getLocalDateKey()
  };
}

// 防御性判断完成态：done / completed / 1 / true 均算完成
export function isTaskCompleted(rawStatus: Object | null | undefined): boolean {
  if (rawStatus === null || rawStatus === undefined) {
    return false;
  }
  if (typeof rawStatus === 'boolean') {
    return rawStatus;
  }
  if (typeof rawStatus === 'number') {
    return rawStatus === 1;
  }
  if (typeof rawStatus === 'string') {
    const normalized: string = rawStatus.trim().toLowerCase();
    return normalized === 'done' ||
      normalized === 'completed' ||
      normalized === 'complete' ||
      normalized === '1' ||
      normalized === 'true';
  }
  return false;
}

// 防御性判断软删除态：deleted_at 非空即视为已删除
export function isTaskDeleted(rawDeletedAt: Object | null | undefined): boolean {
  if (rawDeletedAt === null || rawDeletedAt === undefined) {
    return false;
  }
  if (typeof rawDeletedAt === 'boolean') {
    return rawDeletedAt;
  }
  if (typeof rawDeletedAt === 'number') {
    return rawDeletedAt > 0;
  }
  if (typeof rawDeletedAt === 'string') {
    const s: string = rawDeletedAt.trim().toLowerCase();
    return s.length > 0 && s !== 'null' && s !== '0' && s !== 'false';
  }
  return true;
}

// 优先级防御归一化：数值越大越靠前（若服务端为 P1>P3，请按实测调整）
export function normalizePriority(rawPriority: Object | null | undefined): number {
  if (rawPriority === null || rawPriority === undefined) {
    return 0;
  }
  if (typeof rawPriority === 'number') {
    return Number.isNaN(rawPriority) ? 0 : rawPriority;
  }
  if (typeof rawPriority === 'string') {
    const s: string = rawPriority.trim().toLowerCase();
    if (s === 'urgent' || s === 'critical' || s === 'p0') {
      return 4;
    }
    if (s === 'high' || s === 'p1') {
      return 3;
    }
    if (s === 'medium' || s === 'normal' || s === 'p2') {
      return 2;
    }
    if (s === 'low' || s === 'p3') {
      return 1;
    }
    const parsedNum: number = Number(s);
    return Number.isNaN(parsedNum) ? 0 : parsedNum;
  }
  return 0;
}

// 防御性解析 due：支持 YYYY-MM-DD、YYYY-MM-DD HH:mm(:ss)、ISO-8601（带 Z 或偏移）、时间戳字符串
export function parseDueDate(rawDue: string): ParsedDueInfo {
  const invalid: ParsedDueInfo = {
    valid: false,
    dayKey: 0,
    sortTimestamp: Number.MAX_SAFE_INTEGER,
    hasExplicitTime: false,
    month: 0,
    day: 0,
    hour: 0,
    minute: 0
  };
  const trimmed: string = rawDue.trim();
  if (trimmed.length === 0) {
    return invalid;
  }

  // 1. 纯日期 YYYY-MM-DD 或 YYYY/MM/DD（按本地日历日期解释，避免 UTC 跨天偏移）
  const dateOnlyRe: RegExp = /^(\d{4})[-/](\d{1,2})[-/](\d{1,2})$/;
  const dateOnlyMatch: RegExpExecArray | null = dateOnlyRe.exec(trimmed);
  if (dateOnlyMatch !== null) {
    const y: number = parseInt(dateOnlyMatch[1], 10);
    const m: number = parseInt(dateOnlyMatch[2], 10);
    const d: number = parseInt(dateOnlyMatch[3], 10);
    if (m < 1 || m > 12 || d < 1 || d > 31) {
      return invalid;
    }
    const localEndOfDay: Date = new Date(y, m - 1, d, 23, 59, 59, 999);
    return {
      valid: true,
      dayKey: y * 10000 + m * 100 + d,
      sortTimestamp: localEndOfDay.getTime(),
      hasExplicitTime: false,
      month: m,
      day: d,
      hour: 23,
      minute: 59
    };
  }

  // 2. 无时区后缀的本地日期时间 YYYY-MM-DD[ T]HH:mm(:ss(.SSS))
  const localDtRe: RegExp = /^(\d{4})[-/](\d{1,2})[-/](\d{1,2})[ T](\d{1,2}):(\d{2})(?::(\d{2}))?(?:\.\d+)?$/;
  const localDtMatch: RegExpExecArray | null = localDtRe.exec(trimmed);
  if (localDtMatch !== null) {
    const y: number = parseInt(localDtMatch[1], 10);
    const m: number = parseInt(localDtMatch[2], 10);
    const d: number = parseInt(localDtMatch[3], 10);
    const hh: number = parseInt(localDtMatch[4], 10);
    const mm: number = parseInt(localDtMatch[5], 10);
    const ss: number = localDtMatch[6] !== undefined ? parseInt(localDtMatch[6], 10) : 0;
    const localDate: Date = new Date(y, m - 1, d, hh, mm, ss, 0);
    if (Number.isNaN(localDate.getTime())) {
      return invalid;
    }
    return {
      valid: true,
      dayKey: localDate.getFullYear() * 10000 + (localDate.getMonth() + 1) * 100 + localDate.getDate(),
      sortTimestamp: localDate.getTime(),
      hasExplicitTime: true,
      month: localDate.getMonth() + 1,
      day: localDate.getDate(),
      hour: localDate.getHours(),
      minute: localDate.getMinutes()
    };
  }

  // 3. 带时区的 ISO-8601 字符串（如 2026-12-28T08:00:00Z / +08:00）
  const isoDate: Date = new Date(trimmed);
  if (!Number.isNaN(isoDate.getTime())) {
    const y: number = isoDate.getFullYear();
    const m: number = isoDate.getMonth() + 1;
    const d: number = isoDate.getDate();
    return {
      valid: true,
      dayKey: y * 10000 + m * 100 + d,
      sortTimestamp: isoDate.getTime(),
      hasExplicitTime: true,
      month: m,
      day: d,
      hour: isoDate.getHours(),
      minute: isoDate.getMinutes()
    };
  }

  // 4. 纯数字秒/毫秒时间戳兜底
  if (/^\d{10,13}$/.test(trimmed)) {
    const rawNum: number = parseInt(trimmed, 10);
    const ms: number = trimmed.length === 10 ? rawNum * 1000 : rawNum;
    const tsDate: Date = new Date(ms);
    if (!Number.isNaN(tsDate.getTime())) {
      const y: number = tsDate.getFullYear();
      const m: number = tsDate.getMonth() + 1;
      const d: number = tsDate.getDate();
      return {
        valid: true,
        dayKey: y * 10000 + m * 100 + d,
        sortTimestamp: tsDate.getTime(),
        hasExplicitTime: true,
        month: m,
        day: d,
        hour: tsDate.getHours(),
        minute: tsDate.getMinutes()
      };
    }
  }

  return invalid;
}

function formatDueLabel(info: ParsedDueInfo, todayKey: number, yesterdayKey: number): string {
  if (info.dayKey === todayKey) {
    if (info.hasExplicitTime) {
      return `${pad2(info.hour)}:${pad2(info.minute)}`;
    }
    return '今天';
  }
  if (info.dayKey === yesterdayKey) {
    return '昨天';
  }
  return `${pad2(info.month)}-${pad2(info.day)}`;
}

// 过滤出「未删除 + 未完成 + due <= 今天（本地日期）」并稳定排序
export function filterAndSortTodayTasks(rawTasks: TodoTask[], now?: Date): CardTodoItem[] {
  const refNow: Date = now !== undefined ? now : new Date();
  const todayKey: number = getLocalDateKey(refNow);
  const yesterdayDate: Date = new Date(refNow.getFullYear(), refNow.getMonth(), refNow.getDate() - 1);
  const yesterdayKey: number = getLocalDateKey(yesterdayDate);

  const entries: SortableTodoEntry[] = [];
  for (let i = 0; i < rawTasks.length; i++) {
    const t: TodoTask = rawTasks[i];
    if (t.id.length === 0 || t.deleted || t.completed) {
      continue;
    }
    const dueInfo: ParsedDueInfo = parseDueDate(t.due);
    if (!dueInfo.valid || dueInfo.dayKey > todayKey) {
      continue;
    }
    const isOverdue: boolean = dueInfo.dayKey < todayKey;
    const cardItem: CardTodoItem = {
      id: t.id,
      title: t.title.length > 0 ? t.title : '(无标题)',
      dueLabel: formatDueLabel(dueInfo, todayKey, yesterdayKey),
      isOverdue: isOverdue,
      domain: t.domain,
      priority: t.priority
    };
    entries.push({
      cardItem: cardItem,
      dayKey: dueInfo.dayKey,
      sortTimestamp: dueInfo.sortTimestamp
    });
  }

  // 排序：逾期优先 → 日期升序 → 时刻升序 → 优先级降序 → id 升序
  entries.sort((a: SortableTodoEntry, b: SortableTodoEntry): number => {
    if (a.cardItem.isOverdue !== b.cardItem.isOverdue) {
      return a.cardItem.isOverdue ? -1 : 1;
    }
    if (a.dayKey !== b.dayKey) {
      return a.dayKey - b.dayKey;
    }
    if (a.sortTimestamp !== b.sortTimestamp) {
      return a.sortTimestamp - b.sortTimestamp;
    }
    if (a.cardItem.priority !== b.cardItem.priority) {
      return b.cardItem.priority - a.cardItem.priority;
    }
    if (a.cardItem.id < b.cardItem.id) {
      return -1;
    }
    if (a.cardItem.id > b.cardItem.id) {
      return 1;
    }
    return 0;
  });

  const result: CardTodoItem[] = [];
  for (let i = 0; i < entries.length; i++) {
    result.push(entries[i].cardItem);
  }
  return result;
}

function readAsString(rec: Record<string, Object>, key: string): string {
  const val: Object | undefined = rec[key];
  if (val === undefined || val === null) {
    return '';
  }
  if (typeof val === 'string') {
    return val;
  }
  if (typeof val === 'number' || typeof val === 'boolean') {
    return String(val);
  }
  return '';
}

function extractTaskArrayFromParsed(parsed: Object | null): Object[] | null {
  if (parsed === null || parsed === undefined) {
    return null;
  }
  if (Array.isArray(parsed)) {
    return parsed as Object[];
  }
  if (typeof parsed !== 'object') {
    return null;
  }
  const root: Record<string, Object> = parsed as Record<string, Object>;
  const directKeys: string[] = ['tasks', 'items', 'data', 'list', 'results'];
  for (let i = 0; i < directKeys.length; i++) {
    const candidate: Object | undefined = root[directKeys[i]];
    if (candidate !== undefined && Array.isArray(candidate)) {
      return candidate as Object[];
    }
  }
  // 兼容 { data: { tasks: [...] } } 二级包装
  const dataObj: Object | undefined = root['data'];
  if (dataObj !== undefined && dataObj !== null && typeof dataObj === 'object' && !Array.isArray(dataObj)) {
    const nested: Record<string, Object> = dataObj as Record<string, Object>;
    const nestedKeys: string[] = ['tasks', 'items', 'list'];
    for (let i = 0; i < nestedKeys.length; i++) {
      const candidate: Object | undefined = nested[nestedKeys[i]];
      if (candidate !== undefined && Array.isArray(candidate)) {
        return candidate as Object[];
      }
    }
  }
  return null;
}

// 解析 GET /tasks?include_done=1 响应文本为今日卡片列表；非 JSON 或未知顶层结构抛异常
export function parseTasksJsonToTodayCards(jsonText: string, now?: Date): CardTodoItem[] {
  const parsed: Object | null = JSON.parse(jsonText) as Object | null;
  const rawArray: Object[] | null = extractTaskArrayFromParsed(parsed);
  if (rawArray === null) {
    throw new Error('UNEXPECTED_TASKS_JSON_SHAPE');
  }

  const tasks: TodoTask[] = [];
  for (let i = 0; i < rawArray.length; i++) {
    const entry: Object = rawArray[i];
    if (entry === null || entry === undefined || typeof entry !== 'object') {
      continue;
    }
    const rec: Record<string, Object> = entry as Record<string, Object>;
    const id: string = readAsString(rec, 'id').trim();
    if (id.length === 0) {
      continue;
    }
    const statusObj: Object | undefined = rec['status'];
    const deletedObj: Object | undefined = rec['deleted_at'];
    const priorityObj: Object | undefined = rec['priority'];

    tasks.push({
      id: id,
      title: readAsString(rec, 'title').trim(),
      due: readAsString(rec, 'due').trim(),
      statusRaw: readAsString(rec, 'status'),
      completed: isTaskCompleted(statusObj),
      domain: readAsString(rec, 'domain').trim(),
      priority: normalizePriority(priorityObj),
      deleted: isTaskDeleted(deletedObj),
      remindAt: readAsString(rec, 'remind_at').trim(),
      repeatRule: readAsString(rec, 'repeat_rule').trim()
    });
  }

  return filterAndSortTodayTasks(tasks, now);
}

// 构造推送至指定尺寸卡片的渲染负载
export function buildCardRenderPayload(
  formId: string,
  dimension: number,
  snapshot: TodoSnapshot,
  pendingIds: string[],
  isRefreshing: boolean
): CardRenderPayload {
  const maxItems: number = getMaxItemsByDimension(dimension);
  const visibleItems: CardTodoItem[] = snapshot.authRequired
    ? []
    : snapshot.tasks.slice(0, maxItems);
  const totalCount: number = snapshot.authRequired ? 0 : snapshot.tasks.length;
  const pendingCopy: string[] = [];
  for (let i = 0; i < pendingIds.length; i++) {
    pendingCopy.push(pendingIds[i]);
  }
  return {
    formId: formId,
    dimension: dimension,
    maxItems: maxItems,
    items: visibleItems,
    totalCount: totalCount,
    pendingIds: pendingCopy,
    authRequired: snapshot.authRequired,
    isRefreshing: isRefreshing,
    updatedAtText: formatTimeHHMM(snapshot.updatedAt),
    errorMsg: snapshot.lastError
  };
}

// 解析卡片 onFormEvent(formId, message) 中的 JSON 消息
export function parseFormEventMessage(message: string): FormEventPayload | null {
  try {
    const parsed: Object | null = JSON.parse(message) as Object | null;
    if (parsed === null || parsed === undefined || typeof parsed !== 'object') {
      return null;
    }
    let rec: Record<string, Object> = parsed as Record<string, Object>;
    // 兼容若外层包裹了 params 字段的情况
    if (rec['actionType'] === undefined && rec['params'] !== undefined && typeof rec['params'] === 'object') {
      rec = rec['params'] as Record<string, Object>;
    }
    const actionType: string = readAsString(rec, 'actionType').trim();
    if (actionType.length === 0) {
      return null;
    }
    return {
      actionType: actionType,
      taskId: readAsString(rec, 'taskId').trim(),
      formId: readAsString(rec, 'formId').trim()
    };
  } catch (_err) {
    return null;
  }
}
```

---

### 2.4 `entry/src/main/ets/common/SessionStore.ets`

> 完整封装 AssetStoreKit 的查/删/覆盖写与 Set-Cookie 值提取；**严禁在任何日志中输出 Cookie 明文或其片段**。

```ts
// entry/src/main/ets/common/SessionStore.ets

import { asset } from '@kit.AssetStoreKit';
import { util } from '@kit.ArkTS';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';

const LOG_DOMAIN: number = 0x2026;
const LOG_TAG: string = 'TodoSessionStore';

const ASSET_ALIAS: string = 'arm_gate_session_cookie_v1';
const COOKIE_KEY: string = 'arm_gate_session';

// AssetStoreKit 常见错误码
const ERR_ASSET_NOT_FOUND: number = 24000002;
const ERR_ASSET_DUPLICATED: number = 24000003;

export type SessionReadStatus = 'ok' | 'not_found' | 'unavailable';

export interface SessionReadResult {
  status: SessionReadStatus;
  value: string;
  errorCode: number;
}

function stringToUint8Array(text: string): Uint8Array {
  const encoder: util.TextEncoder = new util.TextEncoder();
  return encoder.encodeInto(text);
}

function uint8ArrayToString(bytes: Uint8Array): string {
  const decoder: util.TextDecoder = util.TextDecoder.create('utf-8', { ignoreBOM: true });
  return decoder.decodeToString(bytes, { stream: false });
}

function buildAliasMap(): asset.AssetMap {
  const map: asset.AssetMap = new Map();
  map.set(asset.Tag.ALIAS, stringToUint8Array(ASSET_ALIAS));
  return map;
}

export class SessionStore {
  /**
   * 清洗 Cookie 值：支持传入纯值，也兼容传入 "arm_gate_session=xxx; Path=/..." 整段字符串
   */
  static normalizeCookieValue(raw: string): string {
    const trimmed: string = raw.trim();
    if (trimmed.length === 0) {
      return '';
    }
    const prefix: string = `${COOKIE_KEY}=`;
    let candidate: string = trimmed;
    const eqIdx: number = candidate.indexOf(prefix);
    if (eqIdx >= 0) {
      candidate = candidate.substring(eqIdx + prefix.length);
    }
    const semiIdx: number = candidate.indexOf(';');
    if (semiIdx >= 0) {
      candidate = candidate.substring(0, semiIdx);
    }
    const lineEndIdx: number = candidate.search(/[\r\n\s,]/);
    if (lineEndIdx >= 0) {
      candidate = candidate.substring(0, lineEndIdx);
    }
    return candidate.trim();
  }

  /**
   * 从 QR 登录响应的 header['set-cookie'] 与 HttpResponse.cookies 提取 arm_gate_session 纯值
   */
  static extractCookieValueFromResponse(
    headers: Object | null | undefined,
    cookiesField: string | undefined
  ): string {
    // 1. 优先解析响应头 Set-Cookie（兼容大小写、单字符串与字符串数组）
    if (headers !== null && headers !== undefined && typeof headers === 'object') {
      const rec: Record<string, Object> = headers as Record<string, Object>;
      const keys: string[] = Object.keys(rec);
      for (let i = 0; i < keys.length; i++) {
        if (keys[i].toLowerCase() !== 'set-cookie') {
          continue;
        }
        const rawHeader: Object | undefined = rec[keys[i]];
        if (typeof rawHeader === 'string') {
          const hit: string = SessionStore.matchCookieFromSetCookieLine(rawHeader);
          if (hit.length > 0) {
            return hit;
          }
        } else if (Array.isArray(rawHeader)) {
          const arr: Object[] = rawHeader as Object[];
          for (let j = 0; j < arr.length; j++) {
            const item: Object = arr[j];
            if (typeof item === 'string') {
              const hit: string = SessionStore.matchCookieFromSetCookieLine(item);
              if (hit.length > 0) {
                return hit;
              }
            }
          }
        }
      }
    }

    // 2. 兜底解析 HttpResponse.cookies（兼容 k=v 形式与 libcurl 7 列 Netscape 制表符格式）
    if (cookiesField !== undefined && cookiesField.length > 0) {
      const directHit: string = SessionStore.matchCookieFromSetCookieLine(cookiesField);
      if (directHit.length > 0) {
        return directHit;
      }
      const lines: string[] = cookiesField.split(/\r?\n/);
      for (let i = 0; i < lines.length; i++) {
        const cols: string[] = lines[i].split('\t');
        if (cols.length >= 7 && cols[5].trim() === COOKIE_KEY) {
          const val: string = cols[6].trim();
          if (val.length > 0) {
            return val;
          }
        }
      }
    }

    return '';
  }

  private static matchCookieFromSetCookieLine(text: string): string {
    const re: RegExp = /(?:^|[;,\r\n\t\s])arm_gate_session=([^;\r\n\s,]+)/;
    const match: RegExpExecArray | null = re.exec(text);
    if (match !== null && match[1] !== undefined) {
      return match[1].trim();
    }
    return '';
  }

  /**
   * 覆盖写入 Session Cookie（首次解锁后可读，不开启卸载持久化）
   */
  static saveSessionCookie(rawCookieValue: string): boolean {
    const cleanValue: string = SessionStore.normalizeCookieValue(rawCookieValue);
    if (cleanValue.length === 0) {
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'saveSessionCookie aborted: empty value');
      return false;
    }

    const attr: asset.AssetMap = buildAliasMap();
    attr.set(asset.Tag.SECRET, stringToUint8Array(cleanValue));
    attr.set(asset.Tag.ACCESSIBILITY, asset.Accessibility.DEVICE_FIRST_UNLOCKED);
    attr.set(asset.Tag.CONFLICT_RESOLUTION, asset.ConflictResolution.OVERWRITE);

    try {
      asset.addSync(attr);
      hilog.info(LOG_DOMAIN, LOG_TAG, 'saveSessionCookie success (len=%{public}d)', cleanValue.length);
      return true;
    } catch (err) {
      const be: BusinessError = err as BusinessError;
      if (be.code === ERR_ASSET_DUPLICATED) {
        // 极端 SDK 行为下兜底走 updateSync 覆盖
        return SessionStore.updateSessionCookieFallback(cleanValue);
      }
      hilog.error(LOG_DOMAIN, LOG_TAG, 'saveSessionCookie failed, code=%{public}d', be.code);
      return false;
    }
  }

  private static updateSessionCookieFallback(cleanValue: string): boolean {
    const query: asset.AssetMap = buildAliasMap();
    const attrsToUpdate: asset.AssetMap = new Map();
    attrsToUpdate.set(asset.Tag.SECRET, stringToUint8Array(cleanValue));
    try {
      asset.updateSync(query, attrsToUpdate);
      hilog.info(LOG_DOMAIN, LOG_TAG, 'updateSessionCookieFallback success (len=%{public}d)', cleanValue.length);
      return true;
    } catch (err) {
      const be: BusinessError = err as BusinessError;
      hilog.error(LOG_DOMAIN, LOG_TAG, 'updateSessionCookieFallback failed, code=%{public}d', be.code);
      return false;
    }
  }

  /**
   * 查询 Session Cookie：显式区分 ok / not_found / unavailable（如重启未解锁）
   */
  static getSessionCookie(): SessionReadResult {
    const query: asset.AssetMap = buildAliasMap();
    query.set(asset.Tag.RETURN_TYPE, asset.ReturnType.ALL);

    try {
      const res: Array<asset.AssetMap> = asset.querySync(query);
      if (res.length === 0) {
        return { status: 'not_found', value: '', errorCode: ERR_ASSET_NOT_FOUND };
      }
      const secretRaw: asset.Value | undefined = res[0].get(asset.Tag.SECRET);
      if (secretRaw === undefined) {
        return { status: 'not_found', value: '', errorCode: 0 };
      }
      const secretText: string = uint8ArrayToString(secretRaw as Uint8Array).trim();
      if (secretText.length === 0) {
        return { status: 'not_found', value: '', errorCode: 0 };
      }
      return { status: 'ok', value: secretText, errorCode: 0 };
    } catch (err) {
      const be: BusinessError = err as BusinessError;
      if (be.code === ERR_ASSET_NOT_FOUND) {
        return { status: 'not_found', value: '', errorCode: be.code };
      }
      // 非 24000002（例如设备重启尚未首次解锁）不可误判为未登录，避免误清凭据
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'getSessionCookie unavailable, code=%{public}d', be.code);
      return { status: 'unavailable', value: '', errorCode: be.code };
    }
  }

  /**
   * 轻量检测是否存在凭据（不拉取明文）
   */
  static hasSessionCookie(): boolean {
    const query: asset.AssetMap = buildAliasMap();
    query.set(asset.Tag.RETURN_TYPE, asset.ReturnType.ATTRIBUTES);
    try {
      const res: Array<asset.AssetMap> = asset.querySync(query);
      return res.length > 0;
    } catch (err) {
      const be: BusinessError = err as BusinessError;
      if (be.code !== ERR_ASSET_NOT_FOUND) {
        hilog.warn(LOG_DOMAIN, LOG_TAG, 'hasSessionCookie error, code=%{public}d', be.code);
      }
      return false;
    }
  }

  /**
   * 删除 Session Cookie（401 失效或用户主动退出登录时调用）
   */
  static clearSessionCookie(): boolean {
    const query: asset.AssetMap = buildAliasMap();
    try {
      asset.removeSync(query);
      hilog.info(LOG_DOMAIN, LOG_TAG, 'clearSessionCookie success');
      return true;
    } catch (err) {
      const be: BusinessError = err as BusinessError;
      if (be.code === ERR_ASSET_NOT_FOUND) {
        return true;
      }
      hilog.error(LOG_DOMAIN, LOG_TAG, 'clearSessionCookie failed, code=%{public}d', be.code);
      return false;
    }
  }
}
```

---

### 2.5 `entry/src/main/ets/common/FormStore.ets`

> 基于 GSKV `preferences` 实现多进程共享的 `formId + dimension` 登记表与待办快照读写；避免使用 ArkTS 禁用的 `delete` 运算符。

```ts
// entry/src/main/ets/common/FormStore.ets

import { preferences } from '@kit.ArkData';
import { common } from '@kit.AbilityKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import {
  CardTodoItem,
  createEmptySnapshot,
  FORM_DIM_2X4,
  getLocalDateKey,
  TodoSnapshot
} from './TodoTypes';

const LOG_DOMAIN: number = 0x2026;
const LOG_TAG: string = 'TodoFormStore';

const PREF_NAME: string = 'todo_card_gskv_store_v1';
const KEY_FORM_META_LIST: string = 'form_meta_list_v1';
const KEY_TODO_SNAPSHOT: string = 'todo_snapshot_v1';

export interface FormMetaEntry {
  formId: string;
  dimension: number;
}

interface OpenedStore {
  pref: preferences.Preferences;
  isGskv: boolean;
}

function openPreferences(context: common.Context): OpenedStore | null {
  let useGskv: boolean = false;
  try {
    useGskv = preferences.isStorageTypeSupported(preferences.StorageType.GSKV);
  } catch (_err) {
    useGskv = false;
  }

  const options: preferences.Options = {
    name: PREF_NAME,
    storageType: useGskv ? preferences.StorageType.GSKV : preferences.StorageType.XML
  };

  try {
    const pref: preferences.Preferences = preferences.getPreferencesSync(context, options);
    return { pref: pref, isGskv: useGskv };
  } catch (err) {
    const be: BusinessError = err as BusinessError;
    hilog.error(LOG_DOMAIN, LOG_TAG, 'openPreferences failed, code=%{public}d, gskv=%{public}s', be.code, String(useGskv));
    return null;
  }
}

function persistString(store: OpenedStore, key: string, value: string): void {
  try {
    store.pref.putSync(key, value);
    // GSKV 实时落盘无需 flush；仅 XML 降级模式调用 flushSync
    if (!store.isGskv) {
      store.pref.flushSync();
    }
  } catch (err) {
    const be: BusinessError = err as BusinessError;
    hilog.error(LOG_DOMAIN, LOG_TAG, 'persistString failed, key=%{public}s, code=%{public}d', key, be.code);
  }
}

function parseMetaListJson(raw: string): FormMetaEntry[] {
  if (raw.length === 0) {
    return [];
  }
  try {
    const parsed: Object | null = JSON.parse(raw) as Object | null;
    if (parsed === null || !Array.isArray(parsed)) {
      return [];
    }
    const arr: Object[] = parsed as Object[];
    const list: FormMetaEntry[] = [];
    for (let i = 0; i < arr.length; i++) {
      const item: Object = arr[i];
      if (item === null || item === undefined || typeof item !== 'object') {
        continue;
      }
      const rec: Record<string, Object> = item as Record<string, Object>;
      const idVal: Object | undefined = rec['formId'];
      const dimVal: Object | undefined = rec['dimension'];
      if (typeof idVal === 'string' && idVal.trim().length > 0) {
        const dim: number = typeof dimVal === 'number' && dimVal > 0 ? dimVal : FORM_DIM_2X4;
        list.push({ formId: idVal.trim(), dimension: dim });
      }
    }
    return list;
  } catch (_err) {
    return [];
  }
}

function parseSnapshotJson(raw: string): TodoSnapshot {
  if (raw.length === 0) {
    return createEmptySnapshot();
  }
  try {
    const parsed: Object | null = JSON.parse(raw) as Object | null;
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return createEmptySnapshot();
    }
    const rec: Record<string, Object> = parsed as Record<string, Object>;
    const tasksRaw: Object | undefined = rec['tasks'];
    const tasks: CardTodoItem[] = [];
    if (tasksRaw !== undefined && Array.isArray(tasksRaw)) {
      const arr: Object[] = tasksRaw as Object[];
      for (let i = 0; i < arr.length; i++) {
        const entry: Object = arr[i];
        if (entry === null || entry === undefined || typeof entry !== 'object') {
          continue;
        }
        const itemRec: Record<string, Object> = entry as Record<string, Object>;
        const id: Object | undefined = itemRec['id'];
        const title: Object | undefined = itemRec['title'];
        if (typeof id !== 'string' || id.length === 0) {
          continue;
        }
        tasks.push({
          id: id,
          title: typeof title === 'string' ? title : '(无标题)',
          dueLabel: typeof itemRec['dueLabel'] === 'string' ? (itemRec['dueLabel'] as string) : '',
          isOverdue: typeof itemRec['isOverdue'] === 'boolean' ? (itemRec['isOverdue'] as boolean) : false,
          domain: typeof itemRec['domain'] === 'string' ? (itemRec['domain'] as string) : '',
          priority: typeof itemRec['priority'] === 'number' ? (itemRec['priority'] as number) : 0
        });
      }
    }
    return {
      tasks: tasks,
      updatedAt: typeof rec['updatedAt'] === 'number' ? (rec['updatedAt'] as number) : 0,
      authRequired: typeof rec['authRequired'] === 'boolean' ? (rec['authRequired'] as boolean) : false,
      lastError: typeof rec['lastError'] === 'string' ? (rec['lastError'] as string) : '',
      snapshotDateKey: typeof rec['snapshotDateKey'] === 'number'
        ? (rec['snapshotDateKey'] as number)
        : getLocalDateKey()
    };
  } catch (_err) {
    return createEmptySnapshot();
  }
}

export class FormStore {
  /**
   * 新增或更新卡片元数据（formId 与尺寸映射）
   */
  static upsertForm(context: common.Context, formId: string, dimension?: number): void {
    const cleanId: string = formId.trim();
    if (cleanId.length === 0) {
      return;
    }
    const store: OpenedStore | null = openPreferences(context);
    if (store === null) {
      return;
    }
    const raw: string = store.pref.getSync(KEY_FORM_META_LIST, '') as string;
    const list: FormMetaEntry[] = parseMetaListJson(raw);

    let found: boolean = false;
    const nextList: FormMetaEntry[] = [];
    for (let i = 0; i < list.length; i++) {
      const entry: FormMetaEntry = list[i];
      if (entry.formId === cleanId) {
        found = true;
        const resolvedDim: number = (dimension !== undefined && dimension > 0) ? dimension : entry.dimension;
        nextList.push({ formId: cleanId, dimension: resolvedDim });
      } else {
        nextList.push(entry);
      }
    }
    if (!found) {
      const resolvedDim: number = (dimension !== undefined && dimension > 0) ? dimension : FORM_DIM_2X4;
      nextList.push({ formId: cleanId, dimension: resolvedDim });
    }

    persistString(store, KEY_FORM_META_LIST, JSON.stringify(nextList));
    hilog.info(LOG_DOMAIN, LOG_TAG, 'upsertForm id=%{public}s total=%{public}d', cleanId, nextList.length);
  }

  /**
   * 删除失效或已移除的 formId
   */
  static removeForm(context: common.Context, formId: string): void {
    const cleanId: string = formId.trim();
    if (cleanId.length === 0) {
      return;
    }
    const store: OpenedStore | null = openPreferences(context);
    if (store === null) {
      return;
    }
    const raw: string = store.pref.getSync(KEY_FORM_META_LIST, '') as string;
    const list: FormMetaEntry[] = parseMetaListJson(raw);
    const nextList: FormMetaEntry[] = [];
    for (let i = 0; i < list.length; i++) {
      if (list[i].formId !== cleanId) {
        nextList.push(list[i]);
      }
    }
    if (nextList.length !== list.length) {
      persistString(store, KEY_FORM_META_LIST, JSON.stringify(nextList));
      hilog.info(LOG_DOMAIN, LOG_TAG, 'removeForm id=%{public}s remain=%{public}d', cleanId, nextList.length);
    }
  }

  static getFormMetaList(context: common.Context): FormMetaEntry[] {
    const store: OpenedStore | null = openPreferences(context);
    if (store === null) {
      return [];
    }
    const raw: string = store.pref.getSync(KEY_FORM_META_LIST, '') as string;
    return parseMetaListJson(raw);
  }

  static getFormIds(context: common.Context): string[] {
    const list: FormMetaEntry[] = FormStore.getFormMetaList(context);
    const ids: string[] = [];
    for (let i = 0; i < list.length; i++) {
      ids.push(list[i].formId);
    }
    return ids;
  }

  static getFormDimension(context: common.Context, formId: string): number {
    const list: FormMetaEntry[] = FormStore.getFormMetaList(context);
    for (let i = 0; i < list.length; i++) {
      if (list[i].formId === formId) {
        return list[i].dimension;
      }
    }
    return FORM_DIM_2X4;
  }

  static readSnapshot(context: common.Context): TodoSnapshot {
    const store: OpenedStore | null = openPreferences(context);
    if (store === null) {
      return createEmptySnapshot();
    }
    const raw: string = store.pref.getSync(KEY_TODO_SNAPSHOT, '') as string;
    return parseSnapshotJson(raw);
  }

  static writeSnapshot(context: common.Context, snapshot: TodoSnapshot): void {
    const store: OpenedStore | null = openPreferences(context);
    if (store === null) {
      return;
    }
    persistString(store, KEY_TODO_SNAPSHOT, JSON.stringify(snapshot));
  }

  /**
   * POST complete 2xx 成功后，立即从本地快照移除对应任务并返回新快照
   */
  static removeTaskFromSnapshot(context: common.Context, taskId: string): TodoSnapshot {
    const current: TodoSnapshot = FormStore.readSnapshot(context);
    const remaining: CardTodoItem[] = [];
    for (let i = 0; i < current.tasks.length; i++) {
      if (current.tasks[i].id !== taskId) {
        remaining.push(current.tasks[i]);
      }
    }
    const nextSnapshot: TodoSnapshot = {
      tasks: remaining,
      updatedAt: current.updatedAt > 0 ? current.updatedAt : Date.now(),
      authRequired: false,
      lastError: '',
      snapshotDateKey: getLocalDateKey()
    };
    FormStore.writeSnapshot(context, nextSnapshot);
    return nextSnapshot;
  }

  /**
   * 仅更新快照的错误提示与鉴权标记，保留已有任务列表供离线查看
   */
  static updateSnapshotStatus(
    context: common.Context,
    lastError: string,
    authRequired?: boolean
  ): TodoSnapshot {
    const current: TodoSnapshot = FormStore.readSnapshot(context);
    const nextAuth: boolean = authRequired !== undefined ? authRequired : current.authRequired;
    const nextSnapshot: TodoSnapshot = {
      tasks: nextAuth ? [] : current.tasks,
      updatedAt: current.updatedAt,
      authRequired: nextAuth,
      lastError: lastError,
      snapshotDateKey: current.snapshotDateKey
    };
    FormStore.writeSnapshot(context, nextSnapshot);
    return nextSnapshot;
  }
}
```

---

### 2.6 `entry/src/main/ets/common/ApiClient.ets`

> 仅调用现有两个接口（`GET /auth/todo/api/tasks?include_done=1` 与 `POST /auth/todo/api/tasks/{id}/complete`）；手动拼 `Cookie` 头、`connectTimeout=3000`、`readTimeout=4000`、`usingCache=false`、`finally` 必调 `destroy()`；不把 Cookie 写入日志。

```ts
// entry/src/main/ets/common/ApiClient.ets

import { http } from '@kit.NetworkKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { CardTodoItem, parseTasksJsonToTodayCards } from './TodoTypes';

const LOG_DOMAIN: number = 0x2026;
const LOG_TAG: string = 'TodoApiClient';

const BASE_TODO_URL: string = 'https://calendar.arm.202237.xyz/auth/todo/api';
const CONNECT_TIMEOUT_MS: number = 3000;
const READ_TIMEOUT_MS: number = 4000;

// NetworkKit / libcurl 常见超时错误码
const ERR_HTTP_TIMEOUT: number = 2300028;

export type ApiErrorKind = 'none' | 'unauthorized' | 'timeout' | 'network' | 'server' | 'client' | 'parse';

export interface FetchTasksResult {
  ok: boolean;
  tasks: CardTodoItem[];
  errorKind: ApiErrorKind;
  httpStatus: number;
  message: string;
}

export interface CompleteTaskResult {
  ok: boolean;
  errorKind: ApiErrorKind;
  httpStatus: number;
  message: string;
}

function classifyNetworkError(be: BusinessError): ApiErrorKind {
  if (be.code === ERR_HTTP_TIMEOUT) {
    return 'timeout';
  }
  const msg: string = be.message !== undefined ? be.message.toLowerCase() : '';
  if (msg.indexOf('timeout') >= 0 || msg.indexOf('timed out') >= 0) {
    return 'timeout';
  }
  return 'network';
}

function formatErrorMessage(kind: ApiErrorKind, httpStatus: number): string {
  if (kind === 'unauthorized') {
    return '登录已过期，请重新扫码';
  }
  if (kind === 'timeout') {
    return '请求超时，请稍后重试';
  }
  if (kind === 'network') {
    return '网络不可用，已显示缓存';
  }
  if (kind === 'server') {
    return `服务异常 (${httpStatus})`;
  }
  if (kind === 'parse') {
    return '数据解析失败';
  }
  if (kind === 'client') {
    return `请求被拒绝 (${httpStatus})`;
  }
  return '';
}

export class ApiClient {
  /**
   * 拉取全部任务并在端侧过滤排序为「今日未完成」列表
   */
  static async fetchTodayTasks(cookieValue: string): Promise<FetchTasksResult> {
    const url: string = `${BASE_TODO_URL}/tasks?include_done=1`;
    const httpRequest: http.HttpRequest = http.createHttp();

    try {
      const headers: Record<string, string> = {
        'Cookie': `arm_gate_session=${cookieValue}`,
        'Accept': 'application/json'
      };
      const options: http.HttpRequestOptions = {
        method: http.RequestMethod.GET,
        header: headers,
        expectDataType: http.HttpDataType.STRING,
        usingCache: false,
        connectTimeout: CONNECT_TIMEOUT_MS,
        readTimeout: READ_TIMEOUT_MS
      };

      const resp: http.HttpResponse = await httpRequest.request(url, options);
      const code: number = resp.responseCode;
      hilog.info(LOG_DOMAIN, LOG_TAG, 'GET tasks status=%{public}d', code);

      if (code === 401) {
        return {
          ok: false,
          tasks: [],
          errorKind: 'unauthorized',
          httpStatus: code,
          message: formatErrorMessage('unauthorized', code)
        };
      }
      if (code >= 500) {
        return {
          ok: false,
          tasks: [],
          errorKind: 'server',
          httpStatus: code,
          message: formatErrorMessage('server', code)
        };
      }
      if (code < 200 || code >= 300) {
        return {
          ok: false,
          tasks: [],
          errorKind: 'client',
          httpStatus: code,
          message: formatErrorMessage('client', code)
        };
      }

      const bodyText: string = typeof resp.result === 'string' ? resp.result : '';
      try {
        const todayTasks: CardTodoItem[] = parseTasksJsonToTodayCards(bodyText);
        hilog.info(LOG_DOMAIN, LOG_TAG, 'GET tasks parsed todayCount=%{public}d', todayTasks.length);
        return {
          ok: true,
          tasks: todayTasks,
          errorKind: 'none',
          httpStatus: code,
          message: ''
        };
      } catch (_parseErr) {
        hilog.error(LOG_DOMAIN, LOG_TAG, 'GET tasks parse failed, bodyLen=%{public}d', bodyText.length);
        return {
          ok: false,
          tasks: [],
          errorKind: 'parse',
          httpStatus: code,
          message: formatErrorMessage('parse', code)
        };
      }
    } catch (err) {
      const be: BusinessError = err as BusinessError;
      const kind: ApiErrorKind = classifyNetworkError(be);
      hilog.error(LOG_DOMAIN, LOG_TAG, 'GET tasks exception code=%{public}d kind=%{public}s', be.code, kind);
      return {
        ok: false,
        tasks: [],
        errorKind: kind,
        httpStatus: 0,
        message: formatErrorMessage(kind, 0)
      };
    } finally {
      httpRequest.destroy();
    }
  }

  /**
   * 单向勾选完成任务；不假设响应体携带最新列表，任何 2xx 均视为完成成功
   */
  static async completeTask(cookieValue: string, taskId: string): Promise<CompleteTaskResult> {
    const encodedId: string = encodeURIComponent(taskId);
    const url: string = `${BASE_TODO_URL}/tasks/${encodedId}/complete`;
    const httpRequest: http.HttpRequest = http.createHttp();

    try {
      const headers: Record<string, string> = {
        'Cookie': `arm_gate_session=${cookieValue}`,
        'Content-Type': 'application/json',
        'Accept': 'application/json'
      };
      const options: http.HttpRequestOptions = {
        method: http.RequestMethod.POST,
        header: headers,
        extraData: '{}',
        expectDataType: http.HttpDataType.STRING,
        usingCache: false,
        connectTimeout: CONNECT_TIMEOUT_MS,
        readTimeout: READ_TIMEOUT_MS
      };

      const resp: http.HttpResponse = await httpRequest.request(url, options);
      const code: number = resp.responseCode;
      hilog.info(LOG_DOMAIN, LOG_TAG, 'POST complete id=%{public}s status=%{public}d', taskId, code);

      if (code >= 200 && code < 300) {
        return {
          ok: true,
          errorKind: 'none',
          httpStatus: code,
          message: ''
        };
      }
      if (code === 401) {
        return {
          ok: false,
          errorKind: 'unauthorized',
          httpStatus: code,
          message: formatErrorMessage('unauthorized', code)
        };
      }
      if (code >= 500) {
        return {
          ok: false,
          errorKind: 'server',
          httpStatus: code,
          message: formatErrorMessage('server', code)
        };
      }
      return {
        ok: false,
        errorKind: 'client',
        httpStatus: code,
        message: formatErrorMessage('client', code)
      };
    } catch (err) {
      const be: BusinessError = err as BusinessError;
      const kind: ApiErrorKind = classifyNetworkError(be);
      hilog.error(
        LOG_DOMAIN,
        LOG_TAG,
        'POST complete id=%{public}s exception code=%{public}d kind=%{public}s',
        taskId,
        be.code,
        kind
      );
      return {
        ok: false,
        errorKind: kind,
        httpStatus: 0,
        message: kind === 'timeout' ? '提交超时，已恢复状态' : '提交失败，请检查网络'
      };
    } finally {
      httpRequest.destroy();
    }
  }
}
```

---

### 2.7 `entry/src/main/ets/entryformability/TodoFormAbility.ets`

> 处理卡片全生命周期、事件去重、两阶段乐观完成与失败回滚、`stateEpoch` 竞态隔离、全 `formId` 广播与 `16501001` 自动摘除。

```ts
// entry/src/main/ets/entryformability/TodoFormAbility.ets

import { FormExtensionAbility, formBindingData, formInfo, formProvider } from '@kit.FormKit';
import { Want } from '@kit.AbilityKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { ApiClient, CompleteTaskResult, FetchTasksResult } from '../common/ApiClient';
import { FormMetaEntry, FormStore } from '../common/FormStore';
import { SessionReadResult, SessionStore } from '../common/SessionStore';
import {
  buildCardRenderPayload,
  CardRenderPayload,
  createEmptySnapshot,
  FORM_DIM_2X4,
  FormEventPayload,
  getLocalDateKey,
  parseFormEventMessage,
  TodoSnapshot
} from '../common/TodoTypes';

const LOG_DOMAIN: number = 0x2026;
const LOG_TAG: string = 'TodoFormAbility';

const ERR_FORM_ID_NOT_EXIST: number = 16501001;
const MANUAL_REFRESH_COOLDOWN_MS: number = 1500;

export default class TodoFormAbility extends FormExtensionAbility {
  // 正在提交 complete 的任务 ID 集合（防连点 + 渲染 pending 态）
  private inFlightCompleteIds: Set<string> = new Set<string>();
  // 临时卡片尺寸缓存（用于 onCastToNormalForm 转常态时保留尺寸）
  private tempFormDimensions: Map<string, number> = new Map<string, number>();
  // 并发刷新复用的在途 Promise
  private refreshInFlight: Promise<void> | null = null;
  // 手动刷新节流时间戳
  private lastManualRefreshAt: number = 0;
  // 本地写入版本号：防止旧 GET 覆盖较新的本地 complete 结果
  private stateEpoch: number = 0;

  onAddForm(want: Want): formBindingData.FormBindingData {
    const formId: string = this.extractStringParam(want.parameters, formInfo.FormParam.IDENTITY_KEY);
    const dimension: number = this.extractNumberParam(
      want.parameters,
      formInfo.FormParam.DIMENSION_KEY,
      FORM_DIM_2X4
    );
    const isTemp: boolean = this.extractBoolParam(want.parameters, formInfo.FormParam.TEMPORARY_KEY);

    hilog.info(
      LOG_DOMAIN,
      LOG_TAG,
      'onAddForm id=%{public}s dim=%{public}d temp=%{public}s',
      formId,
      dimension,
      String(isTemp)
    );

    if (formId.length > 0) {
      if (isTemp) {
        this.tempFormDimensions.set(formId, dimension);
      } else {
        FormStore.upsertForm(this.context, formId, dimension);
      }
    }

    // 同步读取本地快照与凭据状态，0ms 立即返回，严禁阻塞等网络
    const session: SessionReadResult = SessionStore.getSessionCookie();
    let snapshot: TodoSnapshot = FormStore.readSnapshot(this.context);

    if (session.status === 'not_found') {
      snapshot = createEmptySnapshot(true, '');
    } else if (session.status === 'unavailable') {
      snapshot = {
        tasks: snapshot.tasks,
        updatedAt: snapshot.updatedAt,
        authRequired: false,
        lastError: '设备解锁后将自动同步',
        snapshotDateKey: snapshot.snapshotDateKey
      };
    }

    const payload: CardRenderPayload = buildCardRenderPayload(
      formId,
      dimension,
      snapshot,
      this.getPendingIdArray(),
      false
    );

    // 仅常态卡片且存在凭据时异步拉取最新数据
    if (!isTemp && session.status === 'ok') {
      void this.triggerRefreshAll(false);
    }

    return formBindingData.createFormBindingData(payload);
  }

  onCastToNormalForm(formId: string): void {
    const dim: number = this.tempFormDimensions.get(formId) ?? FORM_DIM_2X4;
    this.tempFormDimensions.delete(formId);
    FormStore.upsertForm(this.context, formId, dim);
    hilog.info(LOG_DOMAIN, LOG_TAG, 'onCastToNormalForm id=%{public}s dim=%{public}d', formId, dim);

    const session: SessionReadResult = SessionStore.getSessionCookie();
    if (session.status === 'ok') {
      void this.triggerRefreshAll(false);
    }
  }

  onUpdateForm(formId: string, wantParams?: Record<string, Object>): void {
    const dimFromWant: number = this.extractNumberParam(wantParams, formInfo.FormParam.DIMENSION_KEY, 0);
    if (formId.length > 0) {
      FormStore.upsertForm(this.context, formId, dimFromWant > 0 ? dimFromWant : undefined);
    }
    hilog.info(LOG_DOMAIN, LOG_TAG, 'onUpdateForm id=%{public}s', formId);
    void this.triggerRefreshAll(false);
  }

  onFormEvent(formId: string, message: string): void {
    hilog.info(LOG_DOMAIN, LOG_TAG, 'onFormEvent id=%{public}s', formId);
    if (formId.length > 0) {
      FormStore.upsertForm(this.context, formId);
    }

    const parsed: FormEventPayload | null = parseFormEventMessage(message);
    if (parsed === null) {
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'onFormEvent invalid message');
      return;
    }

    if (parsed.actionType === 'refresh') {
      const now: number = Date.now();
      if (now - this.lastManualRefreshAt < MANUAL_REFRESH_COOLDOWN_MS) {
        hilog.info(LOG_DOMAIN, LOG_TAG, 'manual refresh throttled');
        return;
      }
      this.lastManualRefreshAt = now;
      void this.triggerRefreshAll(true);
      return;
    }

    if (parsed.actionType === 'complete') {
      if (parsed.taskId.length === 0) {
        hilog.warn(LOG_DOMAIN, LOG_TAG, 'complete event missing taskId');
        return;
      }
      void this.handleCompleteTask(parsed.taskId);
    }
  }

  onRemoveForm(formId: string): void {
    hilog.info(LOG_DOMAIN, LOG_TAG, 'onRemoveForm id=%{public}s', formId);
    this.tempFormDimensions.delete(formId);
    FormStore.removeForm(this.context, formId);
  }

  onAcquireFormState(_want: Want): formInfo.FormState {
    // 始终返回 READY，未登录态由卡片内部展示引导并跳转主界面
    return formInfo.FormState.READY;
  }

  /**
   * 统一全卡刷新入口（并发复用同一个在途请求）
   */
  private triggerRefreshAll(showRefreshingIndicator: boolean): Promise<void> {
    if (this.refreshInFlight !== null) {
      return this.refreshInFlight;
    }
    const task: Promise<void> = this.executeRefreshAll(showRefreshingIndicator, false).finally(() => {
      this.refreshInFlight = null;
    });
    this.refreshInFlight = task;
    return task;
  }

  private async executeRefreshAll(showRefreshingIndicator: boolean, silentOnFailure: boolean): Promise<void> {
    const session: SessionReadResult = SessionStore.getSessionCookie();
    if (session.status === 'not_found') {
      const authSnap: TodoSnapshot = FormStore.updateSnapshotStatus(this.context, '', true);
      await this.broadcastToAllForms(authSnap, false);
      return;
    }
    if (session.status === 'unavailable') {
      if (!silentOnFailure) {
        const lockedSnap: TodoSnapshot = FormStore.updateSnapshotStatus(
          this.context,
          '设备解锁后将自动同步',
          false
        );
        await this.broadcastToAllForms(lockedSnap, false);
      }
      return;
    }

    if (showRefreshingIndicator) {
      const currentSnap: TodoSnapshot = FormStore.readSnapshot(this.context);
      const loadingSnap: TodoSnapshot = {
        tasks: currentSnap.tasks,
        updatedAt: currentSnap.updatedAt,
        authRequired: false,
        lastError: '',
        snapshotDateKey: currentSnap.snapshotDateKey
      };
      await this.broadcastToAllForms(loadingSnap, true);
    }

    const reqEpoch: number = this.stateEpoch;
    const res: FetchTasksResult = await ApiClient.fetchTodayTasks(session.value);

    if (res.ok) {
      // 若在 GET 在途期间发生了本地 complete 落地，丢弃陈旧响应防止复活已完成项
      if (reqEpoch !== this.stateEpoch) {
        hilog.info(LOG_DOMAIN, LOG_TAG, 'discard stale GET response epoch=%{public}d', reqEpoch);
        const latestSnap: TodoSnapshot = FormStore.readSnapshot(this.context);
        await this.broadcastToAllForms(latestSnap, false);
        return;
      }
      const nextSnap: TodoSnapshot = {
        tasks: res.tasks,
        updatedAt: Date.now(),
        authRequired: false,
        lastError: '',
        snapshotDateKey: getLocalDateKey()
      };
      FormStore.writeSnapshot(this.context, nextSnap);
      await this.broadcastToAllForms(nextSnap, false);
      return;
    }

    if (res.errorKind === 'unauthorized') {
      await this.handleUnauthorized();
      return;
    }

    if (silentOnFailure) {
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'silent reconcile GET failed kind=%{public}s', res.errorKind);
      return;
    }

    const errSnap: TodoSnapshot = FormStore.updateSnapshotStatus(this.context, res.message, false);
    await this.broadcastToAllForms(errSnap, false);
  }

  /**
   * 单向勾选完成：
   * 1) 立即标记 pendingIds 灰显防连点
   * 2) POST 2xx 后立即本地移除并广播（1 RTT 见效），随后后台静默 GET 校正
   * 3) POST 401 清理凭据切未登录；其余失败移出 pendingIds 回滚状态并展示错误条
   */
  private async handleCompleteTask(taskId: string): Promise<void> {
    if (this.inFlightCompleteIds.has(taskId)) {
      hilog.info(LOG_DOMAIN, LOG_TAG, 'complete deduped id=%{public}s', taskId);
      return;
    }

    const session: SessionReadResult = SessionStore.getSessionCookie();
    if (session.status === 'not_found') {
      const authSnap: TodoSnapshot = FormStore.updateSnapshotStatus(this.context, '', true);
      await this.broadcastToAllForms(authSnap, false);
      return;
    }
    if (session.status === 'unavailable') {
      const lockedSnap: TodoSnapshot = FormStore.updateSnapshotStatus(
        this.context,
        '凭据暂不可读，请解锁后重试',
        false
      );
      await this.broadcastToAllForms(lockedSnap, false);
      return;
    }

    // 阶段 1：加入在途集合并广播 pending 灰显态
    this.inFlightCompleteIds.add(taskId);
    const beforeSnap: TodoSnapshot = FormStore.readSnapshot(this.context);
    const pendingSnap: TodoSnapshot = {
      tasks: beforeSnap.tasks,
      updatedAt: beforeSnap.updatedAt,
      authRequired: false,
      lastError: '',
      snapshotDateKey: beforeSnap.snapshotDateKey
    };
    await this.broadcastToAllForms(pendingSnap, false);

    let result: CompleteTaskResult;
    try {
      result = await ApiClient.completeTask(session.value, taskId);
    } finally {
      this.inFlightCompleteIds.delete(taskId);
    }

    if (result.ok) {
      // 阶段 2：POST 成功，1 RTT 立即本地移除并推进 stateEpoch
      this.stateEpoch += 1;
      const removedSnap: TodoSnapshot = FormStore.removeTaskFromSnapshot(this.context, taskId);
      await this.broadcastToAllForms(removedSnap, false);

      // 阶段 3：后台静默 GET 校正（同步重复任务新实例或其他端变化；失败不回滚）
      if (this.refreshInFlight === null) {
        const reconcile: Promise<void> = this.executeRefreshAll(false, true).finally(() => {
          this.refreshInFlight = null;
        });
        this.refreshInFlight = reconcile;
      }
      return;
    }

    if (result.errorKind === 'unauthorized') {
      await this.handleUnauthorized();
      return;
    }

    // 失败回滚：不删除任务，移出 pendingIds 后重刷恢复未勾选态并展示底部错误条
    const rollbackSnap: TodoSnapshot = FormStore.updateSnapshotStatus(this.context, result.message, false);
    await this.broadcastToAllForms(rollbackSnap, false);
  }

  private async handleUnauthorized(): Promise<void> {
    hilog.warn(LOG_DOMAIN, LOG_TAG, '401 unauthorized: clearing session cookie');
    this.inFlightCompleteIds.clear();
    SessionStore.clearSessionCookie();
    const expiredSnap: TodoSnapshot = createEmptySnapshot(true, '登录已过期，请重新扫码');
    FormStore.writeSnapshot(this.context, expiredSnap);
    await this.broadcastToAllForms(expiredSnap, false);
  }

  /**
   * 广播刷新全部已登记卡片；遇 16501001 自动清理失效 formId
   */
  private async broadcastToAllForms(snapshot: TodoSnapshot, isRefreshing: boolean): Promise<void> {
    const metaList: FormMetaEntry[] = FormStore.getFormMetaList(this.context);
    if (metaList.length === 0) {
      return;
    }
    const pendingList: string[] = this.getPendingIdArray();
    const jobs: Promise<void>[] = [];
    for (let i = 0; i < metaList.length; i++) {
      const entry: FormMetaEntry = metaList[i];
      jobs.push(this.pushSingleForm(entry.formId, entry.dimension, snapshot, pendingList, isRefreshing));
    }
    await Promise.all(jobs);
  }

  private async pushSingleForm(
    formId: string,
    dimension: number,
    snapshot: TodoSnapshot,
    pendingIds: string[],
    isRefreshing: boolean
  ): Promise<void> {
    const payload: CardRenderPayload = buildCardRenderPayload(
      formId,
      dimension,
      snapshot,
      pendingIds,
      isRefreshing
    );
    const binding: formBindingData.FormBindingData = formBindingData.createFormBindingData(payload);
    try {
      await formProvider.updateForm(formId, binding);
      hilog.info(
        LOG_DOMAIN,
        LOG_TAG,
        'updateForm ok id=%{public}s dim=%{public}d visible=%{public}d total=%{public}d',
        formId,
        dimension,
        payload.items.length,
        payload.totalCount
      );
    } catch (err) {
      const be: BusinessError = err as BusinessError;
      if (be.code === ERR_FORM_ID_NOT_EXIST) {
        hilog.warn(LOG_DOMAIN, LOG_TAG, 'updateForm 16501001 pruning stale id=%{public}s', formId);
        FormStore.removeForm(this.context, formId);
      } else {
        hilog.error(LOG_DOMAIN, LOG_TAG, 'updateForm failed id=%{public}s code=%{public}d', formId, be.code);
      }
    }
  }

  private getPendingIdArray(): string[] {
    const arr: string[] = [];
    this.inFlightCompleteIds.forEach((id: string) => {
      arr.push(id);
    });
    return arr;
  }

  private extractStringParam(params: Record<string, Object> | undefined, key: string): string {
    if (params === undefined) {
      return '';
    }
    const val: Object | undefined = params[key];
    if (typeof val === 'string') {
      return val;
    }
    if (typeof val === 'number') {
      return String(val);
    }
    return '';
  }

  private extractNumberParam(
    params: Record<string, Object> | undefined,
    key: string,
    fallback: number
  ): number {
    if (params === undefined) {
      return fallback;
    }
    const val: Object | undefined = params[key];
    if (typeof val === 'number' && !Number.isNaN(val)) {
      return val;
    }
    if (typeof val === 'string') {
      const n: number = parseInt(val, 10);
      return Number.isNaN(n) ? fallback : n;
    }
    return fallback;
  }

  private extractBoolParam(params: Record<string, Object> | undefined, key: string): boolean {
    if (params === undefined) {
      return false;
    }
    const val: Object | undefined = params[key];
    return typeof val === 'boolean' ? val : false;
  }
}
```

---

### 2.8 `entry/src/main/ets/widget/pages/TodoCard.ets`

> 2x4（最多 4 条）与 4x4（最多 8 条）共用 UI；`ForEach` key 使用 `item.id`；勾选热区 `36vp×36vp` 且不依赖内置 `Checkbox`；勾选态/灰显态完全由 `LocalStorageProp` 驱动。

```ts
// entry/src/main/ets/widget/pages/TodoCard.ets

import { CardTodoItem, FORM_DIM_2X4 } from '../../common/TodoTypes';

interface CardMessageParams {
  actionType: string;
  taskId: string;
  formId: string;
}

interface CardMessageAction {
  action: string;
  params: CardMessageParams;
}

interface CardRouterParams {
  target: string;
  taskId: string;
}

interface CardRouterAction {
  action: string;
  abilityName: string;
  params: CardRouterParams;
}

const cardStorage: LocalStorage = new LocalStorage();

@Entry(cardStorage)
@Component
struct TodoCard {
  @LocalStorageProp('formId') formId: string = '';
  @LocalStorageProp('dimension') dimension: number = FORM_DIM_2X4;
  @LocalStorageProp('maxItems') maxItems: number = 4;
  @LocalStorageProp('items') items: CardTodoItem[] = [];
  @LocalStorageProp('totalCount') totalCount: number = 0;
  @LocalStorageProp('pendingIds') pendingIds: string[] = [];
  @LocalStorageProp('authRequired') authRequired: boolean = false;
  @LocalStorageProp('isRefreshing') isRefreshing: boolean = false;
  @LocalStorageProp('updatedAtText') updatedAtText: string = '--:--';
  @LocalStorageProp('errorMsg') errorMsg: string = '';

  private isPending(taskId: string): boolean {
    return this.pendingIds.indexOf(taskId) >= 0;
  }

  private getVisibleItems(): CardTodoItem[] {
    const limit: number = this.maxItems > 0 ? this.maxItems : 4;
    if (this.items.length <= limit) {
      return this.items;
    }
    return this.items.slice(0, limit);
  }

  private sendMessageAction(actionType: string, taskId: string): void {
    const msgAction: CardMessageAction = {
      action: 'message',
      params: {
        actionType: actionType,
        taskId: taskId,
        formId: this.formId
      }
    };
    postCardAction(this, msgAction);
  }

  private openMainApp(target: string, taskId: string = ''): void {
    const routerAction: CardRouterAction = {
      action: 'router',
      abilityName: 'EntryAbility',
      params: {
        target: target,
        taskId: taskId
      }
    };
    postCardAction(this, routerAction);
  }

  build() {
    Column() {
      // 顶部标题栏：点标题进主界面，右侧手动刷新
      Row() {
        Row({ space: 6 }) {
          Text('今日待办')
            .fontSize(14)
            .fontWeight(FontWeight.Bold)
            .fontColor('#182431')
            .maxLines(1)

          if (!this.authRequired) {
            Text(`${this.totalCount}`)
              .fontSize(11)
              .fontWeight(FontWeight.Medium)
              .fontColor('#0A59F7')
              .backgroundColor('#E8F1FF')
              .borderRadius(8)
              .padding({ left: 6, right: 6, top: 1, bottom: 1 })
          }

          if (!this.authRequired && this.updatedAtText !== '--:--') {
            Text(this.updatedAtText)
              .fontSize(10)
              .fontColor('#8A94A6')
              .maxLines(1)
          }
        }
        .layoutWeight(1)
        .height(36)
        .alignItems(VerticalAlign.Center)
        .onClick(() => {
          this.openMainApp(this.authRequired ? 'login' : 'todo_home');
        })

        // 右上角手动刷新热区（36vp x 36vp）
        Stack({ alignContent: Alignment.Center }) {
          Text(this.isRefreshing ? '…' : '↻')
            .fontSize(16)
            .fontWeight(FontWeight.Medium)
            .fontColor(this.isRefreshing ? '#A0A8B4' : '#3C4858')
        }
        .width(36)
        .height(36)
        .borderRadius(18)
        .onClick(() => {
          if (this.isRefreshing) {
            return;
          }
          if (this.authRequired) {
            this.openMainApp('login');
            return;
          }
          this.sendMessageAction('refresh', '');
        })
      }
      .width('100%')
      .height(32)
      .alignItems(VerticalAlign.Center)

      // 中间内容区：未登录态 / 空态 / 待办列表
      if (this.authRequired) {
        Column({ space: 6 }) {
          Text(this.errorMsg.length > 0 ? this.errorMsg : '尚未登录')
            .fontSize(13)
            .fontWeight(FontWeight.Medium)
            .fontColor('#182431')
            .maxLines(1)
            .textOverflow({ overflow: TextOverflow.Ellipsis })

          Text('点击打开应用扫码登录')
            .fontSize(11)
            .fontColor('#0A59F7')
            .backgroundColor('#E8F1FF')
            .borderRadius(12)
            .padding({ left: 12, right: 12, top: 5, bottom: 5 })
        }
        .width('100%')
        .layoutWeight(1)
        .justifyContent(FlexAlign.Center)
        .alignItems(HorizontalAlign.Center)
        .onClick(() => {
          this.openMainApp('login');
        })
      } else if (this.getVisibleItems().length === 0) {
        Column({ space: 4 }) {
          Text(this.isRefreshing ? '正在同步今日待办…' : '今日待办已清空')
            .fontSize(13)
            .fontColor('#6E7A8A')
            .maxLines(1)
        }
        .width('100%')
        .layoutWeight(1)
        .justifyContent(FlexAlign.Center)
        .alignItems(HorizontalAlign.Center)
        .onClick(() => {
          this.openMainApp('todo_home');
        })
      } else {
        List({ space: 0 }) {
          ForEach(this.getVisibleItems(), (item: CardTodoItem) => {
            ListItem() {
              Row() {
                // 左侧勾选热区：独立 36vp x 36vp，自定义圆圈，状态完全由 pendingIds 驱动
                Stack({ alignContent: Alignment.Center }) {
                  Stack({ alignContent: Alignment.Center }) {
                    Text(this.isPending(item.id) ? '✓' : '')
                      .fontSize(11)
                      .fontWeight(FontWeight.Bold)
                      .fontColor('#FFFFFF')
                  }
                  .width(18)
                  .height(18)
                  .borderRadius(9)
                  .border({
                    width: 1.5,
                    color: this.isPending(item.id)
                      ? '#9AA5B1'
                      : (item.isOverdue ? '#E84026' : '#8A94A6')
                  })
                  .backgroundColor(this.isPending(item.id) ? '#9AA5B1' : Color.Transparent)
                }
                .width(36)
                .height(36)
                .onClick(() => {
                  // 单向勾选：已在途 pending 态直接忽略，不做取消勾选
                  if (this.isPending(item.id)) {
                    return;
                  }
                  this.sendMessageAction('complete', item.id);
                })

                // 中间标题区：超长单行截断，点击跳转主界面
                Row({ space: 6 }) {
                  Text(item.title)
                    .fontSize(13)
                    .fontColor(this.isPending(item.id) ? '#9AA5B1' : '#182431')
                    .decoration({
                      type: this.isPending(item.id)
                        ? TextDecorationType.LineThrough
                        : TextDecorationType.None
                    })
                    .maxLines(1)
                    .textOverflow({ overflow: TextOverflow.Ellipsis })
                    .layoutWeight(1)

                  if (item.dueLabel.length > 0) {
                    Text(item.dueLabel)
                      .fontSize(10)
                      .fontColor(
                        this.isPending(item.id)
                          ? '#9AA5B1'
                          : (item.isOverdue ? '#E84026' : '#8A94A6')
                      )
                      .maxLines(1)
                  }
                }
                .layoutWeight(1)
                .height(36)
                .alignItems(VerticalAlign.Center)
                .onClick(() => {
                  this.openMainApp('todo_home', item.id);
                })
              }
              .width('100%')
              .height(36)
              .alignItems(VerticalAlign.Center)
              .opacity(this.isPending(item.id) ? 0.5 : 1.0)
            }
          }, (item: CardTodoItem) => item.id)
        }
        .width('100%')
        .layoutWeight(1)
        .scrollBar(BarState.Off)
        .edgeEffect(EdgeEffect.None)
      }

      // 底部状态条：优先展示错误条；无错误且存在截断时展示 "+N 项"
      if (!this.authRequired && this.errorMsg.length > 0) {
        Row() {
          Text(this.errorMsg)
            .fontSize(10)
            .fontColor('#CF1322')
            .maxLines(1)
            .textOverflow({ overflow: TextOverflow.Ellipsis })
            .layoutWeight(1)
        }
        .width('100%')
        .height(20)
        .padding({ left: 6, right: 6 })
        .backgroundColor('#FFF2F0')
        .borderRadius(6)
        .alignItems(VerticalAlign.Center)
      } else if (!this.authRequired && this.totalCount > this.getVisibleItems().length) {
        Row() {
          Text(`还有 ${this.totalCount - this.getVisibleItems().length} 项今日待办`)
            .fontSize(10)
            .fontColor('#6E7A8A')
            .maxLines(1)
            .textOverflow({ overflow: TextOverflow.Ellipsis })
        }
        .width('100%')
        .height(18)
        .justifyContent(FlexAlign.Center)
        .alignItems(VerticalAlign.Center)
        .onClick(() => {
          this.openMainApp('todo_home');
        })
      }
    }
    .width('100%')
    .height('100%')
    .padding({ top: 6, bottom: 6, left: 8, right: 10 })
    .backgroundColor('#FFFFFF')
  }
}
```

---

### 2.9 主界面侧最小片段（可独立放 `entry/src/main/ets/common/MainCardBridge.ets` 或直接粘贴到 `Index.ets`）

> 覆盖 QR 轮询 `approved` 提取跨域 Cookie → 写入 AssetStoreKit → 拉取最新待办并遍历全部 `formIds` 主动 `updateForm`（含 `16501001` 清理）。

```ts
// entry/src/main/ets/common/MainCardBridge.ets

import { common } from '@kit.AbilityKit';
import { formBindingData, formProvider } from '@kit.FormKit';
import { http } from '@kit.NetworkKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { ApiClient, FetchTasksResult } from './ApiClient';
import { FormMetaEntry, FormStore } from './FormStore';
import { SessionReadResult, SessionStore } from './SessionStore';
import {
  buildCardRenderPayload,
  CardRenderPayload,
  createEmptySnapshot,
  getLocalDateKey,
  TodoSnapshot
} from './TodoTypes';

const LOG_DOMAIN: number = 0x2026;
const LOG_TAG: string = 'TodoMainBridge';

const QR_STATUS_URL: string = 'https://auth.arm.202237.xyz/api/auth/qr/status';
const ERR_FORM_ID_NOT_EXIST: number = 16501001;

export interface QrStatusPollResult {
  approved: boolean;
  statusText: string;
  cookieValue: string;
  httpStatus: number;
}

/**
 * 1) 轮询一次 QR 登录状态：approved 时手动从 Set-Cookie / cookies 提取 arm_gate_session 纯值
 */
export async function pollQrStatusOnce(id: string, pollSecret: string): Promise<QrStatusPollResult> {
  const httpRequest: http.HttpRequest = http.createHttp();
  try {
    const bodyObj: Record<string, string> = {
      'id': id,
      'poll_secret': pollSecret
    };
    const headers: Record<string, string> = {
      'Content-Type': 'application/json',
      'Accept': 'application/json'
    };
    const options: http.HttpRequestOptions = {
      method: http.RequestMethod.POST,
      header: headers,
      extraData: JSON.stringify(bodyObj),
      expectDataType: http.HttpDataType.STRING,
      usingCache: false,
      connectTimeout: 3000,
      readTimeout: 4000
    };

    const resp: http.HttpResponse = await httpRequest.request(QR_STATUS_URL, options);
    const bodyText: string = typeof resp.result === 'string' ? resp.result : '';
    let statusText: string = '';

    try {
      const parsed: Object | null = JSON.parse(bodyText) as Object | null;
      if (parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed)) {
        const rec: Record<string, Object> = parsed as Record<string, Object>;
        if (typeof rec['status'] === 'string') {
          statusText = (rec['status'] as string).trim().toLowerCase();
        }
      }
    } catch (_parseErr) {
      statusText = '';
    }

    const approved: boolean = resp.responseCode >= 200 && resp.responseCode < 300 && statusText === 'approved';
    let cookieValue: string = '';
    if (approved) {
      cookieValue = SessionStore.extractCookieValueFromResponse(resp.header, resp.cookies);
      hilog.info(
        LOG_DOMAIN,
        LOG_TAG,
        'qr approved, cookieExtracted=%{public}s',
        String(cookieValue.length > 0)
      );
    }

    return {
      approved: approved,
      statusText: statusText,
      cookieValue: cookieValue,
      httpStatus: resp.responseCode
    };
  } catch (err) {
    const be: BusinessError = err as BusinessError;
    hilog.error(LOG_DOMAIN, LOG_TAG, 'pollQrStatusOnce failed code=%{public}d', be.code);
    return {
      approved: false,
      statusText: 'error',
      cookieValue: '',
      httpStatus: 0
    };
  } finally {
    httpRequest.destroy();
  }
}

/**
 * 2) QR 登录成功后调用：写入 AssetStoreKit 凭据并主动刷新桌面所有待办卡片
 */
export async function onQrLoginApproved(context: common.Context, cookieValue: string): Promise<boolean> {
  const saved: boolean = SessionStore.saveSessionCookie(cookieValue);
  if (!saved) {
    hilog.error(LOG_DOMAIN, LOG_TAG, 'onQrLoginApproved saveSessionCookie failed');
    return false;
  }
  await syncAndPushAllTodoForms(context);
  return true;
}

/**
 * 3) 主界面通用刷卡函数：拉取最新今日待办，写 GSKV 快照并遍历所有 formIds 主动 updateForm
 * （登录成功、主界面完成/编辑任务返回时均可直接调用；不扣系统 50 次/日定时配额）
 */
export async function syncAndPushAllTodoForms(context: common.Context): Promise<void> {
  const metaList: FormMetaEntry[] = FormStore.getFormMetaList(context);
  const session: SessionReadResult = SessionStore.getSessionCookie();

  let snapshot: TodoSnapshot;
  if (session.status !== 'ok') {
    snapshot = createEmptySnapshot(session.status === 'not_found', '');
    FormStore.writeSnapshot(context, snapshot);
  } else {
    const res: FetchTasksResult = await ApiClient.fetchTodayTasks(session.value);
    if (res.ok) {
      snapshot = {
        tasks: res.tasks,
        updatedAt: Date.now(),
        authRequired: false,
        lastError: '',
        snapshotDateKey: getLocalDateKey()
      };
      FormStore.writeSnapshot(context, snapshot);
    } else if (res.errorKind === 'unauthorized') {
      SessionStore.clearSessionCookie();
      snapshot = createEmptySnapshot(true, '登录已过期，请重新扫码');
      FormStore.writeSnapshot(context, snapshot);
    } else {
      // 网络短暂波动时保留缓存并解除未登录锁，避免卡片卡在登录页
      snapshot = FormStore.updateSnapshotStatus(context, res.message, false);
    }
  }

  if (metaList.length === 0) {
    hilog.info(LOG_DOMAIN, LOG_TAG, 'syncAndPushAllTodoForms skipped: no active formIds');
    return;
  }

  const jobs: Promise<void>[] = [];
  for (let i = 0; i < metaList.length; i++) {
    const entry: FormMetaEntry = metaList[i];
    jobs.push(pushFormFromMain(context, entry.formId, entry.dimension, snapshot));
  }
  await Promise.all(jobs);
}

async function pushFormFromMain(
  context: common.Context,
  formId: string,
  dimension: number,
  snapshot: TodoSnapshot
): Promise<void> {
  const payload: CardRenderPayload = buildCardRenderPayload(formId, dimension, snapshot, [], false);
  const binding: formBindingData.FormBindingData = formBindingData.createFormBindingData(payload);
  try {
    await formProvider.updateForm(formId, binding);
    hilog.info(LOG_DOMAIN, LOG_TAG, 'main updateForm ok id=%{public}s', formId);
  } catch (err) {
    const be: BusinessError = err as BusinessError;
    if (be.code === ERR_FORM_ID_NOT_EXIST) {
      hilog.warn(LOG_DOMAIN, LOG_TAG, 'main updateForm 16501001 pruning id=%{public}s', formId);
      FormStore.removeForm(context, formId);
    } else {
      hilog.error(LOG_DOMAIN, LOG_TAG, 'main updateForm failed id=%{public}s code=%{public}d', formId, be.code);
    }
  }
}
```

---

## 3. 探针验证清单（半天）

统一日志抓取命令（电脑端 `hdc` 挂起一个终端全程观察）：

```bash
hdc shell hilog -T "TodoFormAbility|TodoApiClient|TodoSessionStore|TodoFormStore|TodoMainBridge"
```

同时做日志脱敏检查（确保任意场景下零泄漏）：

```bash
hdc shell hilog -x | grep -iE "arm_gate_session|set-cookie"
```

| 顺序 | 探针场景 | 操作步骤 | 关键 hilog 关键词与观测点 | 通过标准 |
| :--- | :--- | :--- | :--- | :--- |
| **1** | 编译与未登录冷添卡（30m） | 卸载重装 HAP；不登录直接往桌面同时添加 1 张 2x4 + 1 张 4x4 卡片 | `onAddForm id=... dim=3`、`dim=4`、`upsertForm ... total=2` | 两张卡 0ms 出图显示「尚未登录 / 点击打开应用扫码登录」，无白屏、无崩溃、无无效网络请求。 |
| **2** | QR 登录 + 跨进程推送（30m） | 点 2x4 卡片跳转主界面完成扫码登录，触发 `onQrLoginApproved` | `qr approved, cookieExtracted=true`、`saveSessionCookie success`、`GET tasks status=200`、`main updateForm ok` | 回到桌面两张卡已自动切换为今日待办（2x4 最多 4 条、4x4 最多 8 条），顶部计数与 `+N` 准确；脱敏 grep 命令输出为空。 |
| **3** | 正常勾选 + 1 RTT 移除（20m） | 在 2x4 卡片点击第 1 条任务勾选圆圈 | `onFormEvent`、`POST complete id=... status=200`、`updateForm ok`、随后 `GET tasks status=200` | 点下瞬间该行灰显+删除线，POST 200 后立刻消行且第 5 条递补上屏，4x4 卡片同步消失该条；服务端确认已变完成态。 |
| **4** | 连点与在途去重（20m） | 弱网/限速环境下，对同一条任务 1 秒内连续猛点勾选 5 次；连续狂点刷新按钮 5 次 | `complete deduped id=...`、`manual refresh throttled` | `TodoApiClient` 仅出现 **1 次** `POST complete` 和 **1 次** `GET tasks`，无重复提交、无列表抖动。 |
| **5** | 断网与失败回滚（30m） | 开飞行模式：① 点手动刷新；② 点某任务勾选完成；③ 关飞行模式再点刷新 | `GET tasks exception code=... kind=network`、`POST complete ... kind=network`、`updateForm ok` | ① 保留原缓存列表，底部现红底错误条；② 先短暂灰显，超时/报错后自动复原为未勾选态+错误条，**未消失也未残留假勾**；③ 联网刷新后错误条消失。 |
| **6** | 401 会话失效与重登（30m） | 服务端吊销当前会话（或临时写入错误值覆盖 Asset），点卡片手动刷新与点勾选各测一次 | `status=401`、`401 unauthorized: clearing session cookie`、`clearSessionCookie success` | 两张卡立即切回「登录已过期，请重新扫码」且清空旧待办，不再死循环发请求；点击卡片跳主界面重扫后两张卡立即恢复。 |
| **7** | 杀进程 / 10s 自动销毁恢复（30m） | 划掉主应用后台，静置 20s 确认卡片扩展进程退出（`hdc shell ps -ef \| grep <bundle>` 消失），再直接点桌面卡片勾选与刷新 | 新 PID 下重新输出 `onFormEvent`、`GET tasks status=200` / `POST complete` | 无需开主应用，卡片进程被系统自动拉起，能从 AssetStoreKit 读到 Cookie、从 GSKV 读到全量 `formIds` 并完成双卡广播。 |
| **8** | 失效 formId（16501001）清理（20m） | 桌面删除 4x4 卡片（或在调试下手工往 GSKV 注入一条假 `formId="99999999"`），主界面触发 `syncAndPushAllTodoForms` 或卡片刷新 | `removeForm id=...` 或 `16501001 pruning stale id=99999999` | 失效 `formId` 自动从 GSKV 移除，剩余有效 2x4 卡片照常刷新不受影响。 |
| **9** | 重启首次解锁（30m） | 重启手机，**锁屏前/解锁瞬间** 观察日志，首次解锁后等待或手动刷新卡片 | 重启解锁后 `getSessionCookie` 无 `24000002`，若解锁前有触发仅见 `unavailable` 而无 `clearSessionCookie` | 重启首次解锁后无需重新登录，卡片刷新直接恢复数据；若解锁前曾尝试读 Asset，不会误判为未登录或删除凭据。 |
| **10** | 双机（nova 14 Pro + MatePad）排版验收（30m） | 双机各放 2x4 与 4x4，构造超长中文/英文无空格标题、逾期日期、今日带时分任务、0 任务空态 | 两机 `updateForm ok ... visible=...` | 标题单行省略不撑破行高；逾期红字、勾选热区单手易点不误触进主界面；平板宽屏下无拉伸错位。 |

---

## 4. 已知不确定点清单

| 编号 | 不确定点 | 当前代码中的防御写法 | 真机 / 文档核验方法 |
| :--- | :--- | :--- | :--- |
| **1** | **API 26 / HarmonyOS 7 的 `compatibleSdkVersion` 具体值**（nova 14 Pro 与 MatePad 实机 ROM API Level 可能不同） | 未在片段中硬编码版本号 | 连接两台设备执行 `hdc shell param get const.ohos.apiversion`，取较小值填入 `build-profile.json5` 的 `compatibleSdkVersion`。 |
| **2** | **`formInfo.FormParam` 键名与 `FormDimension` 枚举数值**在 API 26 下是否有新别名或数值变动（当前按 `Dimension_2_4=3`、`Dimension_4_4=4`） | `TodoFormAbility` 使用官方枚举 `formInfo.FormParam.*`，`TodoTypes` 独立常量 `3/4` | 在 DevEco Studio 对 `formInfo.FormParam`、`formInfo.FormDimension` 按 `Ctrl+B` 跳转 `@ohos.app.form.formInfo.d.ts` 核对枚举值，并在探针 #1 确认 `onAddForm` 日志中的 `dim=` 实测值。 |
| **3** | **`preferences.StorageType.GSKV` 在 API 26 双机上的支持情况及 API 形态**（`isStorageTypeSupported` 签名、GSKV 下是否禁调 `flushSync`） | 动态探测 `isStorageTypeSupported(GSKV)`，GSKV 下跳过 `flushSync`，仅降级 XML 时调 `flushSync` | 查 `@ohos.data.preferences.d.ts` 确认 `StorageType.GSKV` 与 `flushSync` 声明；探针 #2/#7 实测主进程写入后卡片进程能否立即读到最新 `formIds` 和快照。 |
| **4** | **`AssetStoreKit` 同步接口、Tag 枚举与锁屏错误码**（`addSync`/`querySync`/`updateSync`/`removeSync`、`CONFLICT_RESOLUTION=OVERWRITE`、未首次解锁时错误码） | 使用 `addSync` + `OVERWRITE` 并以 `updateSync` 兜底 `24000003`；读操作将所有非 `24000002` 错误归为 `unavailable` 不删凭据 | 查 `@ohos.security.asset.d.ts` 核对 `Tag` / `Accessibility` / `ConflictResolution` 枚举；探针 #9 重启后抓 `TodoSessionStore` 日志确认未解锁时的真实 `code`。 |
| **5** | **`postCardAction` 的 `router` 是否允许省略 `bundleName`，以及 `onFormEvent` 入参序列化形态** | `TodoCard` 仅传 `abilityName: 'EntryAbility'`；`parseFormEventMessage` 同时兼容直接平铺与 `{ params: ... }` 嵌套 | 真机探针 #1/#2 点击卡片标题与未登录引导态，若无法拉起 `EntryAbility`，在 `CardRouterAction` 补上与 `AppScope/app.json5` 一致的 `bundleName` 字段。 |
| **6** | **服务端 `GET /tasks?include_done=1` 的顶层 JSON 结构及各字段精确取值**（顶层数组 vs `{tasks:[]}`、`status` 具体枚举、`due` 格式/时区、`priority` 大小方向、`deleted_at` 空值） | 兼容数组与 `tasks/items/data/list` 包装；`done/completed/1/true` 均算完成；`due` 兼容纯日期/无时区/ISO/时间戳；`priority` 暂按大值优先 | 用 `curl -i -H "Cookie: arm_gate_session=<val>" "https://calendar.arm.202237.xyz/auth/todo/api/tasks?include_done=1"` 抓真实样本，核对 `priority` 排序方向（若服务端 1 为最高优先级，把 `TodoTypes.ts` 中 `b.cardItem.priority - a.cardItem.priority` 改为升序）。 |
| **7** | **认证失效时服务端返回 `401` 还是 `302` 跳转 HTML 登录页** | 严格将 HTTP `401` 判为 `unauthorized` 并清 Cookie；200 但返回 HTML 时判 `parse` 不误清凭据 | 用过期/伪造 Cookie 执行 `curl -i` 分别请求 `GET /tasks?include_done=1` 和 `POST /tasks/{id}/complete`，确认是否真实返回 `401`；若网关返回 `302` 重定向至 `auth.arm.202237.xyz`，需在 `ApiClient` 补充识别登录页重定向或检查 `resp.header['location']`。 |
| **8** | **QR 登录 `approved` 响应中 `Set-Cookie` 在 `HttpResponse` 里的实际位置与形态**（`header['set-cookie']` 为 `string` 还是 `string[]`、`resp.cookies` 是否为 libcurl Netscape 制表符格式） | `extractCookieValueFromResponse` 同时遍历 `header` 大小写键（字符串+数组）并兜底解析 `resp.cookies` 两种格式 | 探针 #2 在 `pollQrStatusOnce` 临时打印 `Object.keys(resp.header)` 及 `typeof resp.header['set-cookie']`（**不打值**），确认提取命中路径；验证完毕即删除临时探针日志。 |
| **9** | **ArkTS 卡片内 `List` + `ForEach(key=id)` 配合 `@LocalStorageProp('pendingIds')` 的局部刷新与 2x4 可视行数** | 列表项直接内联读取 `this.isPending(item.id)`（不经 `@Prop` 隔离），用 `Text(pending ? '✓' : '')` 保持节点挂载；单行 `36vp` 配合 `List` 滚动 | 真机探针 #3/#10 在 nova 14 Pro 2x4 卡片实测：① 点勾选后 0ms 是否立刻灰显+删除线；② 2x4 一屏可视条数是否满足预期（若偏高只能见 3 条且你不希望滚动，可将 `ListItem` 改为 `32vp` 并微调顶部栏高度，同时核验点击手感）。 |
