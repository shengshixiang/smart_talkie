# 离线 UI 自检记录

2026-12-29 在 `docs/ui/` 下使用 Node、Python 3 和 Orca 内置浏览器完成离线检查。测试只用模拟数据，未连接后端或 VPS。

## 自动检查

在仓库根目录运行：

```sh
node docs/ui/state.test.cjs
node --check docs/ui/state.js
node --check docs/ui/app.js
node --check docs/ui/admin.js
```

结果：**28 项状态模型检查通过，JavaScript 语法检查通过**。完整输出在 [state-test-results.txt](state-test-results.txt)。涵盖主动收听、授权前不采集、振动确认、提前松手、确认中取消、旧请求与话权不匹配、重复授权幂等、失焦/取消、占线、无人、语音未通、断线、重连不恢复发言、锁屏仅听、停用、会话撤销、音频打断、60 秒上限、接收音频与连接的区别。

在本地入口页执行 [browser-checks.js](browser-checks.js)，结果 **19 项浏览器 DOM 回归检查通过**，结果保存在 [browser-results.json](browser-results.json)。这是合成 DOM 事件检查，不能当作真实触摸或系统权限测试。

复现方式：

```sh
orca browser tab create --url "$(python3 -c 'from pathlib import Path; print(Path("docs/ui/index.html").resolve().as_uri())')" --json
# 从返回值取 browserPageId，替换 PAGE_ID。
python3 -c 'import pathlib,subprocess; subprocess.run(["orca","browser","eval","--page","PAGE_ID","--expression",pathlib.Path("docs/ui/browser-checks.js").read_text(),"--json"],check=True)'
```

实际执行使用本机已有的 `/Applications/Orca.app/Contents/Resources/bin/orca`。不要把示例里的 PAGE_ID 当真实标识；在其他机器也应使用该会话配置的 Orca 路径。

静态检查：两份 HTML 的 ID 唯一、label 都指向已有输入控件，所有链接/样式/脚本均为存在的相对本地文件。未引入 CDN、外部字体、模块导入或联网接口。浏览器网络记录仅看到 `file:///…` 本地资源，控制台无页面错误。

## 浏览器实际输入检查

以下另用 Orca 的真实浏览器输入完成，区别于合成事件：

| 检查 | 实际结果 |
| --- | --- |
| 默认收听关闭 | 按键语义为禁用，不能申请，模拟麦克风关闭 |
| 开启收听后，聚焦大键并持续按住 Space | 经授权、模拟振动确认后，`phase=speaking, mic=true`；事件顺序正确 |
| 松开 Space | 同步回到 `idle, mic=false, held=false, request=null` |
| 慢确认中按下并立即松开，然后注入迟到授权 | 手动注入与原 1.4 秒定时授权均被拒绝，始终关麦 |
| 鼠标在按钮内按住至获准，再移出按钮边界 | 先进入讲话，移出后立即关麦；事件为「滑出按钮取消」；滑回不自动恢复 |
| 最后 5 秒演练，持续按住 Enter | 5 秒倒计时后强制结束，提示 60 秒上限，麦克风关闭；不是锁定发言模式 |
| 登录空字段 / 错误凭据 | 中文错误出现；空字段聚焦账号输入；错误不进入主界面 |
| 演示凭据正确 | 成功进入家庭频道，收听与麦克风均默认关闭 |
| 管理员演示双重验证 | 只在指定演示密码和 6 位码同时匹配时进入管理面板 |
| 创建「奶奶 / nainai」 | 成员数由 4 变为 5，新成员未连接，产生管理记录 |
| 停用正在讲话的妈妈 | 妈妈变为已停用/未连接，连接数从 3 到 2，发言人变为频道空闲 |
| 重置爸爸密码，先输入 3 位再输入有效演示值 | 短密码错误保持对话框；有效值撤销会话，连接数减少，记录不含密码 |
| 强制小明下线 | 变未连接，保留已启用；新增管理记录 |
| 停用确认框按 Escape | 关闭确认、不修改数据，焦点回到「停用：妈妈」 |

锁屏、通知停止、重连保留收听意愿、失焦后的延迟授权以及权限/停用等的组合路径由上述 19 项 DOM 回归覆盖。浏览器移动视口中的可信点击实际产生 `pointerType=mouse`，所以没有把它计为真实触摸测试。另有合成 `pointerType=touch` 的 pointercancel 路径检查。

## 窄屏与视觉

| 页面 | 视口 / 结果 |
| --- | --- |
| 对讲工作台 | 320px：`scrollWidth=320`，无可见元素越过右边界；360px：`scrollWidth=360`；按键直径保持 200px |
| 登录 | 320px：`scrollWidth=320`；输入和错误可纵向滚动到达 |
| 管理面板 | 320px：`scrollWidth=320`；360px：`scrollWidth=360`；成员行切换为卡片式竖排，管理操作可见 |
| 桌面 | 对讲 1440×1100，管理 1440×1050：工作台三列和管理表格布局已截图目视检查 |

已保留实际截图：

- [对讲桌面](screenshots/android-desktop.png)
- [对讲 320px](screenshots/android-320.png)
- [登录错误态 320px](screenshots/login-320.png)
- [管理桌面](screenshots/admin-desktop.png)
- [管理 360px](screenshots/admin-360.png)

按 WCAG 相对亮度公式计算的主要色对：

| 前景 / 背景 | 比值 |
| --- | --- |
| `#20392F` / `#FFFFFF` | 12.44:1 |
| `#586C62` / `#FFFFFF` | 5.62:1 |
| `#236746` / `#E9F1E8` | 5.87:1 |
| `#805315` / `#FFF2D6` | 5.98:1 |
| `#245A87` / `#E8F1FA` | 6.37:1 |
| `#FFFFFF` / `#AD3E35` | 5.97:1 |

这些色对超过普通文字 4.5:1 的基准；不代表整个产品已通过完整可访问性审核。网页有焦点环、原生表单、显式标签和状态播报；倒计时播报只在进入最后 5 秒时更新一次，避免逐秒打断。

## 未验证与接入注意

- 真实 Android 触屏、多点触控、TalkBack 长按保持/释放、200% 系统字体、横屏和深色模式尚未验证。Compose token 文件是交付参考，未编译或并入 Android 工程。
- 未访问麦克风、振动器、系统通知、锁屏服务、耳机设备和电话音频焦点。网页锁屏只是一层模拟界面。
- 未验证 WebRTC 传输、真实音频首帧、音量/清晰度、500ms 延迟、互斥抢话、服务器 3 秒回收或 30 分钟后台收听。
- 未验证真实密码、TOTP、限速、会话撤销或管理权限。管理操作只改变当前页面内存，与主工程 API、手机预览均不联动。
- 原型不模拟登录接口加载/网络错误/限速，也不模拟全部服务端协议消息。上述状态的实际 UI 行为已写在 SPEC.md。
- 浏览器检查在本机 Orca 引擎完成；其他浏览器的本地文件策略未单独验证。入口使用普通相对脚本，无 ES module / fetch，设计上可直接 `file://` 打开。

以上项目由主会话的工程集成与真机验收承接，无需等待它们即可审阅本 UI 交付。
