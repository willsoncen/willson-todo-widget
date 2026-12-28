import { formBindingData, formProvider } from '@kit.FormKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { ApiClient, TodoItem } from './ApiClient';
import { Store } from './Store';

const DOMAIN = 0x0000;
const TAG = 'WillsonTodoCard';

export interface CardPayload {
  items: TodoItem[];
  statusText: string;
  renderSeq: number;
}

function nowTime(): string {
  const d = new Date();
  const h = d.getHours();
  const m = d.getMinutes();
  return `${h < 10 ? '0' : ''}${h}:${m < 10 ? '0' : ''}${m}`;
}

/** 卡片数据组装与刷新：主界面勾选后也可调用 refreshAllCards 同步桌面卡片。 */
export class CardData {
  static payload(items: TodoItem[], statusText: string): CardPayload {
    return { items: items, statusText: statusText, renderSeq: Date.now() };
  }

  static async cachedPayload(): Promise<CardPayload> {
    const raw = await Store.getSnapshot();
    if (raw) {
      try {
        return JSON.parse(raw) as CardPayload;
      } catch (e) {
        // 快照损坏走空态
      }
    }
    return CardData.payload([], '加载中…');
  }

  /**
   * 卡片勾选回写：卡片进程后台窗口约 5 秒，只做 1 次 POST，
   * 成功后用本地快照去掉该条直接刷新，不再串行 GET 第二次 RTT。
   * 失败则拉服务端真实状态回滚。
   */
  static async completeAndRefresh(id: string): Promise<void> {
    try {
      await ApiClient.complete(id);
      const cached = await CardData.cachedPayload();
      const items = cached.items.filter((i: TodoItem) => i.id !== id);
      const payload = CardData.payload(items, `更新于 ${nowTime()}`);
      await Store.setSnapshot(JSON.stringify(payload));
      await CardData.pushToCards(payload);
    } catch (e) {
      hilog.warn(DOMAIN, TAG, 'complete failed, rollback refresh: %{public}s', `${e}`);
      await CardData.refreshAllCards();
    }
  }

  private static async pushToCards(payload: CardPayload): Promise<void> {
    const ids = await Store.getFormIds();
    for (const formId of ids) {
      try {
        await formProvider.updateForm(formId, formBindingData.createFormBindingData(payload));
      } catch (e) {
        hilog.warn(DOMAIN, TAG, 'updateForm failed, drop formId %{public}s: %{public}s', formId, `${e}`);
        await Store.removeFormId(formId);
      }
    }
  }

  /** 拉今日列表并刷新全部卡片；失败保留旧列表，只更新状态文案。 */
  static async refreshAllCards(): Promise<void> {
    let payload: CardPayload;
    try {
      const items = await ApiClient.todayTasks();
      payload = CardData.payload(items.slice(0, 20), `更新于 ${nowTime()}`);
      await Store.setSnapshot(JSON.stringify(payload));
    } catch (e) {
      const cached = await CardData.cachedPayload();
      const msg = e instanceof Error && e.message.includes('not logged in') || e.message.includes('session expired')
        ? '未登录，点卡片打开 App 登录'
        : `离线 · ${nowTime()}`;
      payload = CardData.payload(cached.items, msg);
      hilog.warn(DOMAIN, TAG, 'refresh failed: %{public}s', `${e}`);
    }
    await CardData.pushToCards(payload);
  }
}
