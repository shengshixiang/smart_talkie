# Smart Talkie 离线 UI 交付

双击 [index.html](index.html) 即可预览；不需要构建、服务器或联网。手机登录预览在入口页内切换，独立管理端可直接打开 [admin.html](admin.html)。

- 手机演示账号：`xiaoming` / `demo1234`。
- 管理演示密码：`admin-demo`，动态码：`123456`。
- 所有凭据与成员均为虚构数据；不要输入真实凭据。
- 主动开启收听后，按住大键或聚焦后按住空格 / Enter；松手结束，Escape / 滑出 / 失焦取消。
- 选择慢确认，快速按下并松开，再点击注入迟到授权，可观察麦克风始终关闭。
- 选择正常，先点「下次模拟最后 5 秒」，再保持按住，可观察到时自动关麦。
- 右侧或页面下方可演练占线、无人、断线重连、权限、账号停用、锁屏和耳机切换。

本页所有开麦、振动、音频、锁屏、权限、网络和账号行为都是模拟。页面不调用音频、存储或网络 API，数据仅留在当前页面内存；管理页与手机预览不联动。

设计规范与完整状态表见 [SPEC.md](SPEC.md)，Compose token 见 [ComposeTokens.kt](ComposeTokens.kt)，实测证据见 [VALIDATION.md](VALIDATION.md)。

在仓库目录执行状态模型自检：

```sh
node docs/ui/state.test.cjs
node --check docs/ui/app.js
node --check docs/ui/admin.js
```

所有交付文件位于 `docs/ui/`。未安装工具链、未占用模拟器、未修改根目录、未连接 VPS 或部署。
