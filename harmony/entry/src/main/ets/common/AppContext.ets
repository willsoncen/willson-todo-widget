import { common } from '@kit.AbilityKit';

/** 全局 Ability 上下文持有者：主进程与卡片进程各自初始化。 */
export class AppContext {
  static context: common.Context | undefined = undefined;

  static init(ctx: common.Context): void {
    AppContext.context = ctx;
  }

  static get(): common.Context {
    if (!AppContext.context) {
      throw new Error('AppContext not initialized');
    }
    return AppContext.context;
  }
}
