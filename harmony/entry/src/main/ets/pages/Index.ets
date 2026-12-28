import { ApiClient, AuthExpiredError, LoginRequest, TodoItem } from '../common/ApiClient';
import { CardData } from '../common/CardData';

@Entry
@Component
struct Index {
  @State items: TodoItem[] = [];
  @State loggedIn: boolean = false;
  @State statusText: string = '';
  @State loginCode: string = '';
  @State newTitle: string = '';
  @State busy: boolean = false;
  private pollTimer: number = -1;
  private loginReq: LoginRequest | undefined = undefined;

  aboutToAppear(): void {
    this.load();
  }

  aboutToDisappear(): void {
    this.stopPolling();
  }

  private stopPolling(): void {
    if (this.pollTimer >= 0) {
      clearInterval(this.pollTimer);
      this.pollTimer = -1;
    }
  }

  private async load(): Promise<void> {
    this.busy = true;
    try {
      this.loggedIn = await ApiClient.isLoggedIn();
      if (this.loggedIn) {
        this.items = await ApiClient.todayTasks();
        this.statusText = this.items.length > 0 ? `今日 ${this.items.length} 项` : '今天的事都做完了';
      } else {
        this.items = [];
        this.statusText = '未登录，点下面登录（微信/Telegram 批准）';
      }
    } catch (e) {
      if (e instanceof AuthExpiredError) {
        this.loggedIn = false;
        this.statusText = '登录已过期，重新登录';
      } else {
        this.statusText = `加载失败：${e}`;
      }
    } finally {
      this.busy = false;
    }
  }

  private async startLogin(): Promise<void> {
    this.busy = true;
    try {
      this.loginReq = await ApiClient.startLogin();
      this.loginCode = this.loginReq.code;
      this.statusText = `确认码 ${this.loginCode}，去微信/Telegram 点批准`;
      this.stopPolling();
      let tries = 0;
      this.pollTimer = setInterval(async () => {
        tries++;
        if (tries > 60) {
          this.stopPolling();
          this.statusText = '登录请求过期，重新点登录';
          this.loginCode = '';
          return;
        }
        try {
          if (this.loginReq && await ApiClient.pollLogin(this.loginReq)) {
            this.stopPolling();
            this.loginCode = '';
            this.statusText = '登录成功';
            await this.load();
            await CardData.refreshAllCards();
          }
        } catch (e) {
          this.stopPolling();
          this.loginCode = '';
          this.statusText = `登录失败：${e}`;
        }
      }, 2000);
    } catch (e) {
      this.statusText = `发起登录失败：${e}`;
    } finally {
      this.busy = false;
    }
  }

  private async complete(item: TodoItem): Promise<void> {
    // 乐观移除，失败回滚刷新
    this.items = this.items.filter((i: TodoItem) => i.id !== item.id);
    try {
      await ApiClient.complete(item.id);
      await CardData.refreshAllCards();
      this.statusText = '已完成';
    } catch (e) {
      this.statusText = `完成失败：${e}`;
      await this.load();
    }
  }

  private async add(): Promise<void> {
    const title = this.newTitle.trim();
    if (!title) {
      return;
    }
    this.busy = true;
    try {
      await ApiClient.addToday(title);
      this.newTitle = '';
      await this.load();
      await CardData.refreshAllCards();
    } catch (e) {
      this.statusText = `添加失败：${e}`;
    } finally {
      this.busy = false;
    }
  }

  build() {
    Column() {
      Row() {
        Text('今日待办')
          .fontSize(24)
          .fontWeight(FontWeight.Bold)
          .fontColor('#1A1A1A')
        Blank()
        Text('刷新')
          .fontSize(14)
          .fontColor('#DC4C3E')
          .padding(8)
          .onClick(() => this.load())
      }
      .width('100%')
      .padding({ left: 20, right: 20, top: 24, bottom: 4 })

      Text(this.statusText)
        .fontSize(13)
        .fontColor('#8A8A8A')
        .width('100%')
        .padding({ left: 20, right: 20, bottom: 12 })

      if (!this.loggedIn) {
        Button(this.loginCode ? `等待批准… 确认码 ${this.loginCode}` : '手机确认登录')
          .width('86%')
          .height(46)
          .borderRadius(23)
          .backgroundColor('#DC4C3E')
          .fontColor('#FFFFFF')
          .enabled(!this.busy && !this.loginCode)
          .onClick(() => this.startLogin())
      } else {
        Row() {
          TextInput({ placeholder: '添加今日待办', text: this.newTitle })
            .layoutWeight(1)
            .height(42)
            .borderRadius(21)
            .backgroundColor('#F5F5F5')
            .onChange((v: string) => {
              this.newTitle = v;
            })
            .onSubmit(() => this.add())
          Button('+')
            .width(42)
            .height(42)
            .borderRadius(21)
            .backgroundColor('#DC4C3E')
            .fontColor('#FFFFFF')
            .fontSize(20)
            .enabled(!this.busy)
            .onClick(() => this.add())
        }
        .width('100%')
        .padding({ left: 20, right: 20, bottom: 12 })

        List() {
          ForEach(this.items, (item: TodoItem) => {
            ListItem() {
              Row() {
                Stack() {
                  Circle()
                    .width(24)
                    .height(24)
                    .fill(item.priority === 'high' ? '#FDECEA' : '#FFFFFF')
                    .stroke(item.overdue || item.priority === 'high' ? '#DC4C3E' : '#BDBDBD')
                    .strokeWidth(1.5)
                }
                .width(40)
                .height(40)
                .onClick(() => this.complete(item))
                Column() {
                  Text(item.title)
                    .fontSize(16)
                    .fontColor('#1A1A1A')
                    .maxLines(2)
                    .textOverflow({ overflow: TextOverflow.Ellipsis })
                  Text(item.overdue ? `逾期 · ${item.due}` : item.domain)
                    .fontSize(12)
                    .fontColor(item.overdue ? '#DC4C3E' : '#8A8A8A')
                }
                .alignItems(HorizontalAlign.Start)
                .layoutWeight(1)
              }
              .width('100%')
              .padding({ left: 12, right: 20, top: 6, bottom: 6 })
            }
          }, (item: TodoItem) => item.id)
        }
        .layoutWeight(1)
        .width('100%')
        .divider({ strokeWidth: 0.5, color: '#EEEEEE', startMargin: 60, endMargin: 20 })

        Text('退出登录')
          .fontSize(13)
          .fontColor('#AAAAAA')
          .padding(16)
          .onClick(async () => {
            await ApiClient.logout();
            await CardData.refreshAllCards();
            await this.load();
          })
      }
    }
    .width('100%')
    .height('100%')
    .backgroundColor('#FFFFFF')
  }
}
