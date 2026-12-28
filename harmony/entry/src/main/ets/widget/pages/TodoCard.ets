import { TodoItem } from '../../common/ApiClient';

let storage = new LocalStorage();

interface CardActionMessage {
  action: string;
  params?: Record<string, string>;
}

interface CardActionRouter {
  action: string;
  abilityName: string;
  params: Record<string, string>;
}

@Entry(storage)
@Component
struct TodoCard {
  @LocalStorageProp('items') items: TodoItem[] = [];
  @LocalStorageProp('statusText') statusText: string = '加载中…';
  @LocalStorageProp('renderSeq') renderSeq: number = 0;
  private pendingIds: string[] = [];

  private overdueCount(): number {
    return this.items.filter((i: TodoItem) => i.overdue).length;
  }

  private complete(item: TodoItem): void {
    if (this.pendingIds.includes(item.id)) {
      return;
    }
    this.pendingIds = [...this.pendingIds, item.id];
    const msg: CardActionMessage = { action: 'message', params: { op: 'complete', id: item.id } };
    postCardAction(this, msg);
  }

  private refresh(): void {
    const msg: CardActionMessage = { action: 'message', params: { op: 'refresh' } };
    postCardAction(this, msg);
  }

  private openApp(): void {
    const msg: CardActionRouter = { action: 'router', abilityName: 'EntryAbility', params: {} };
    postCardAction(this, msg);
  }

  build() {
    Column() {
      Row() {
        Text('今日')
          .fontSize(17)
          .fontWeight(FontWeight.Bold)
          .fontColor('#1A1A1A')
        Text(this.items.length > 0
          ? ` 共 ${this.items.length} 项${this.overdueCount() > 0 ? ` · ${this.overdueCount()} 项逾期` : ''}`
          : '')
          .fontSize(12)
          .fontColor(this.overdueCount() > 0 ? '#DC4C3E' : '#8A8A8A')
        Blank()
        Text('⟳')
          .fontSize(16)
          .fontColor('#8A8A8A')
          .padding({ left: 10, right: 4, top: 4, bottom: 4 })
          .onClick(() => this.refresh())
        Text('+')
          .fontSize(18)
          .fontColor('#FFFFFF')
          .textAlign(TextAlign.Center)
          .width(24)
          .height(24)
          .borderRadius(12)
          .backgroundColor('#DC4C3E')
          .onClick(() => this.openApp())
      }
      .width('100%')
      .padding({ left: 14, right: 14, top: 12, bottom: 6 })

      if (this.items.length === 0) {
        Column() {
          Text(this.statusText.includes('未登录') ? '未登录' : '今天的事都做完了')
            .fontSize(14)
            .fontColor('#555555')
            .onClick(() => this.openApp())
        }
        .layoutWeight(1)
        .justifyContent(FlexAlign.Center)
        .width('100%')
      } else {
        List() {
          ForEach(this.items, (item: TodoItem) => {
            ListItem() {
              Row() {
                // 圆形勾选圈：点圈完成，点标题打开 App
                Stack() {
                  Circle()
                    .width(22)
                    .height(22)
                    .fill(item.priority === 'high' ? '#FDECEA' : '#FFFFFF')
                    .stroke(item.overdue || item.priority === 'high' ? '#DC4C3E' : '#BDBDBD')
                    .strokeWidth(1.5)
                }
                .width(36)
                .height(36)
                .onClick(() => this.complete(item))

                Column() {
                  Text(item.title)
                    .fontSize(14)
                    .fontColor('#1A1A1A')
                    .maxLines(1)
                    .textOverflow({ overflow: TextOverflow.Ellipsis })
                  Text(item.overdue ? `逾期 · ${item.due}` : item.domain)
                    .fontSize(11)
                    .fontColor(item.overdue ? '#DC4C3E' : '#8A8A8A')
                }
                .alignItems(HorizontalAlign.Start)
                .layoutWeight(1)
                .onClick(() => this.openApp())
              }
              .width('100%')
              .padding({ left: 8, right: 14, top: 4, bottom: 4 })
            }
          }, (item: TodoItem) => `${item.id}-${this.renderSeq}`)
        }
        .layoutWeight(1)
        .width('100%')
        .divider({ strokeWidth: 0.5, color: '#EEEEEE', startMargin: 50, endMargin: 14 })
      }

      Text(this.statusText)
        .fontSize(10)
        .fontColor('#AAAAAA')
        .width('100%')
        .padding({ left: 14, right: 14, top: 2, bottom: 10 })
    }
    .width('100%')
    .height('100%')
    .backgroundColor('#FFFFFF')
    .borderRadius(16)
  }
}
