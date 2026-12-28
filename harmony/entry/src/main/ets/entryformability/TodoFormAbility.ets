import { Want } from '@kit.AbilityKit';
import { FormExtensionAbility, formBindingData, formInfo } from '@kit.FormKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { AppContext } from '../common/AppContext';
import { CardData } from '../common/CardData';
import { Store } from '../common/Store';

const DOMAIN = 0x0000;
const TAG = 'WillsonTodoForm';

interface CardMessage {
  op?: string;
  id?: string;
}

export default class TodoFormAbility extends FormExtensionAbility {
  onCreate(want: Want): void {
    AppContext.init(this.context);
  }

  onAddForm(want: Want): formBindingData.FormBindingData {
    AppContext.init(this.context);
    let formId = '';
    if (want.parameters) {
      const v = want.parameters[formInfo.FormParam.IDENTITY_KEY];
      formId = typeof v === 'string' ? v : `${v ?? ''}`;
    }
    hilog.info(DOMAIN, TAG, 'onAddForm %{public}s', formId);
    // 禁止同步等网络：先回缓存快照，再异步拉取刷新
    Store.addFormId(formId)
      .then(() => CardData.refreshAllCards())
      .catch((e: Error) => hilog.error(DOMAIN, TAG, 'addForm refresh failed: %{public}s', `${e}`));
    return formBindingData.createFormBindingData(CardData.payload([], '加载中…'));
  }

  onUpdateForm(formId: string): void {
    AppContext.init(this.context);
    CardData.refreshAllCards()
      .catch((e: Error) => hilog.error(DOMAIN, TAG, 'onUpdateForm failed: %{public}s', `${e}`));
  }

  onFormEvent(formId: string, message: string): void {
    AppContext.init(this.context);
    let msg: CardMessage = {};
    try {
      msg = JSON.parse(message) as CardMessage;
    } catch (e) {
      hilog.warn(DOMAIN, TAG, 'bad card message: %{public}s', message);
      return;
    }
    if (msg.op === 'complete' && msg.id) {
      CardData.completeAndRefresh(msg.id)
        .catch((e: Error) => hilog.error(DOMAIN, TAG, 'completeAndRefresh failed: %{public}s', `${e}`));
    } else if (msg.op === 'refresh') {
      CardData.refreshAllCards()
        .catch((e: Error) => hilog.error(DOMAIN, TAG, 'manual refresh failed: %{public}s', `${e}`));
    }
  }

  onRemoveForm(formId: string): void {
    AppContext.init(this.context);
    Store.removeFormId(formId)
      .catch((e: Error) => hilog.error(DOMAIN, TAG, 'removeFormId failed: %{public}s', `${e}`));
  }
}
