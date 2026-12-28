import { preferences } from '@kit.ArkData';
import { AppContext } from './AppContext';

const STORE_NAME = 'willson_todo';
const KEY_COOKIE = 'arm_gate_session';
const KEY_FORM_IDS = 'form_ids';
const KEY_SNAPSHOT = 'card_snapshot';

/**
 * 主进程与卡片进程共享存储。
 * 注意：preferences 有进程内缓存，跨进程读前先清缓存，避免读到旧值
 * （主界面登录写入 Cookie 后，卡片进程必须能读到新值）。
 */
export class Store {
  private static async pref(): Promise<preferences.Preferences> {
    const ctx = AppContext.get();
    try {
      await preferences.removePreferencesFromCache(ctx, STORE_NAME);
    } catch (e) {
      // 首次无缓存时可能报错，忽略
    }
    return preferences.getPreferences(ctx, STORE_NAME);
  }

  static async getCookie(): Promise<string> {
    const p = await Store.pref();
    const v = await p.get(KEY_COOKIE, '');
    return typeof v === 'string' ? v : '';
  }

  static async setCookie(cookie: string): Promise<void> {
    const p = await Store.pref();
    await p.put(KEY_COOKIE, cookie);
    await p.flush();
  }

  static async clearCookie(): Promise<void> {
    const p = await Store.pref();
    await p.delete(KEY_COOKIE);
    await p.flush();
  }

  static async getFormIds(): Promise<string[]> {
    const p = await Store.pref();
    const v = await p.get(KEY_FORM_IDS, '[]');
    try {
      const arr = JSON.parse(typeof v === 'string' ? v : '[]') as string[];
      return Array.isArray(arr) ? arr : [];
    } catch (e) {
      return [];
    }
  }

  static async addFormId(formId: string): Promise<void> {
    const ids = await Store.getFormIds();
    if (!ids.includes(formId)) {
      ids.push(formId);
      const p = await Store.pref();
      await p.put(KEY_FORM_IDS, JSON.stringify(ids));
      await p.flush();
    }
  }

  static async removeFormId(formId: string): Promise<void> {
    const ids = (await Store.getFormIds()).filter((id: string) => id !== formId);
    const p = await Store.pref();
    await p.put(KEY_FORM_IDS, JSON.stringify(ids));
    await p.flush();
  }

  static async getSnapshot(): Promise<string> {
    const p = await Store.pref();
    const v = await p.get(KEY_SNAPSHOT, '');
    return typeof v === 'string' ? v : '';
  }

  static async setSnapshot(json: string): Promise<void> {
    const p = await Store.pref();
    await p.put(KEY_SNAPSHOT, json);
    await p.flush();
  }
}
