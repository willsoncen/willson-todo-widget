import { http } from '@kit.NetworkKit';
import { Store } from './Store';

const AUTH_BASE = 'https://auth.arm.202237.xyz';
const TODO_BASE = 'https://calendar.arm.202237.xyz/auth/todo';

export interface TodoItem {
  id: string;
  title: string;
  due: string;
  domain: string;
  priority: string;
  overdue: boolean;
}

interface RawTask {
  id?: string;
  title?: string;
  text?: string;
  due?: string;
  status?: string;
  done?: boolean;
  domain?: string;
  priority?: string;
  deleted_at?: string;
}

interface TasksResponse {
  tasks?: RawTask[];
  items?: RawTask[];
}

interface LoginStartResponse {
  id?: string;
  poll_secret?: string;
  secret?: string;
  code?: string;
  expires_in?: number;
}

interface LoginStatusResponse {
  status?: string;
}

export interface LoginRequest {
  id: string;
  secret: string;
  code: string;
}

interface HttpResult {
  code: number;
  body: string;
  setCookie: string;
}

export class AuthExpiredError extends Error {
}

function todayStr(): string {
  const d = new Date();
  const m = d.getMonth() + 1;
  const day = d.getDate();
  return `${d.getFullYear()}-${m < 10 ? '0' : ''}${m}-${day < 10 ? '0' : ''}${day}`;
}

/** 从 Set-Cookie 中提取最后一个非空 arm_gate_session（服务端会轮换）。 */
function extractSessionCookie(setCookie: string): string {
  if (!setCookie) {
    return '';
  }
  const re = /arm_gate_session=([^;,\s]+)/g;
  let found = '';
  let m: RegExpExecArray | null = re.exec(setCookie);
  while (m !== null) {
    if (m[1]) {
      found = m[1];
    }
    m = re.exec(setCookie);
  }
  return found;
}

async function request(method: http.RequestMethod, url: string, body: string,
  cookie: string): Promise<HttpResult> {
  const req = http.createHttp();
  try {
    const header: Record<string, string> = {
      'Accept': 'application/json',
      'User-Agent': 'WillsonTodo-Harmony/0.1'
    };
    if (cookie) {
      header['Cookie'] = `arm_gate_session=${cookie}`;
    }
    if (body) {
      header['Content-Type'] = 'application/json';
    }
    const resp = await req.request(url, {
      method: method,
      header: header,
      extraData: body ? body : undefined,
      connectTimeout: 3000,
      readTimeout: 4000,
      expectDataType: http.HttpDataType.STRING
    });
    const headers = resp.header as Record<string, string>;
    let setCookie = '';
    if (headers) {
      setCookie = headers['set-cookie'] ?? headers['Set-Cookie'] ?? '';
    }
    return {
      code: resp.responseCode,
      body: typeof resp.result === 'string' ? resp.result : '',
      setCookie: setCookie
    };
  } finally {
    req.destroy();
  }
}

/** 保存服务端轮换的新 Cookie，避免旧 token 过宽限期后掉登录。 */
async function saveRotated(result: HttpResult): Promise<void> {
  const rotated = extractSessionCookie(result.setCookie);
  if (rotated) {
    const current = await Store.getCookie();
    if (rotated !== current) {
      await Store.setCookie(rotated);
    }
  }
}

async function authed(method: http.RequestMethod, path: string, body: string): Promise<HttpResult> {
  const cookie = await Store.getCookie();
  if (!cookie) {
    throw new AuthExpiredError('not logged in');
  }
  const result = await request(method, `${TODO_BASE}${path}`, body, cookie);
  if (result.code === 401 || result.code === 302 || result.code === 303) {
    throw new AuthExpiredError('session expired');
  }
  await saveRotated(result);
  if (result.code < 200 || result.code >= 300) {
    throw new Error(`request failed ${result.code}`);
  }
  return result;
}

export class ApiClient {
  /** 发起手机确认登录：服务端推送到 cen 微信/Telegram，点批准后轮询拿 Cookie。 */
  static async startLogin(): Promise<LoginRequest> {
    const result = await request(http.RequestMethod.POST, `${AUTH_BASE}/api/auth/qr/start`, '{}', '');
    if (result.code !== 200) {
      throw new Error(`start login failed ${result.code}`);
    }
    const o = JSON.parse(result.body) as LoginStartResponse;
    return {
      id: o.id ?? '',
      secret: o.poll_secret ?? o.secret ?? '',
      code: o.code ?? ''
    };
  }

  /** 轮询一次：approved 时保存 Cookie 返回 true，pending 返回 false，过期抛错。 */
  static async pollLogin(req: LoginRequest): Promise<boolean> {
    const body = JSON.stringify({ id: req.id, poll_secret: req.secret, secret: req.secret });
    const result = await request(http.RequestMethod.POST, `${AUTH_BASE}/api/auth/qr/status`, body, '');
    if (result.code !== 200) {
      throw new Error(`poll login failed ${result.code}`);
    }
    const o = JSON.parse(result.body) as LoginStatusResponse;
    if (o.status === 'approved') {
      const cookie = extractSessionCookie(result.setCookie);
      if (!cookie) {
        throw new Error('approved but no session cookie');
      }
      await Store.setCookie(cookie);
      return true;
    }
    if (o.status === 'expired' || o.status === 'used') {
      throw new Error('login request expired');
    }
    return false;
  }

  static async isLoggedIn(): Promise<boolean> {
    return (await Store.getCookie()).length > 0;
  }

  static async logout(): Promise<void> {
    await Store.clearCookie();
  }

  /** 今日待办：未完成、未软删、due <= 今天；逾期在前，同日高优先级在前。 */
  static async todayTasks(): Promise<TodoItem[]> {
    const result = await authed(http.RequestMethod.GET, '/api/tasks?include_done=1', '');
    const o = JSON.parse(result.body) as TasksResponse;
    const raw: RawTask[] = o.tasks ?? o.items ?? [];
    const today = todayStr();
    const items: TodoItem[] = [];
    for (const t of raw) {
      const done = t.done === true || t.status === 'done';
      const due = (t.due ?? '').trim();
      if (done || t.deleted_at || !due || due > today) {
        continue;
      }
      items.push({
        id: t.id ?? '',
        title: t.title ?? t.text ?? '',
        due: due,
        domain: t.domain ?? 'inbox',
        priority: t.priority ?? 'normal',
        overdue: due < today
      });
    }
    items.sort((a: TodoItem, b: TodoItem) => {
      if (a.overdue !== b.overdue) {
        return a.overdue ? -1 : 1;
      }
      if (a.due !== b.due) {
        return a.due < b.due ? -1 : 1;
      }
      const pa = a.priority === 'high' ? 0 : 1;
      const pb = b.priority === 'high' ? 0 : 1;
      return pa - pb;
    });
    return items;
  }

  static async complete(id: string): Promise<void> {
    await authed(http.RequestMethod.POST, `/api/tasks/${encodeURIComponent(id)}/complete`, '{}');
  }

  static async addToday(title: string): Promise<void> {
    const body = JSON.stringify({ title: title, due: todayStr(), domain: 'inbox' });
    await authed(http.RequestMethod.POST, '/api/tasks', body);
  }
}
