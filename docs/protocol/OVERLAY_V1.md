# 悬浮交互与协议 v1 兼容验证（v0.2.0）

交互约定见 [桌面悬浮按钮](../overlay.md) 和 [OverlayContract.kt](../../android/app/src/main/java/com/smarttalkie/OverlayContract.kt)。Android 0.2.0 沿用 v1 和原有服务端。

## 资格和正式接口

v1 的 `client_state.foreground` 表示**此刻允许用户主动交互发言的前台资格**，并非“进程活着”“前台服务运行”“窗口开关已开”。普通后台始终 false，收听仍可保持 true。应用自身须处于可交互前台；仅有 Activity 可见、onResume 或窗口焦点中的一个条件不足以证明它可交互。亮屏、可交互且未锁屏是共同门槛。

悬浮窗在应用自身不显示时，只有实际附着且可见、屏幕可交互且未锁屏、有相应权限、当前手势未取消且用户主动有效按住，才可在这次手势期间额外满足资格。开启悬浮开关、空闲显示、拖动、轻点、其他人的发言状态、恢复亮屏或重连均不产生资格。不能用长期强制 foreground=true 兼容后台。

`class OverlayWindow(context: Context, actions: OverlayActions) : OverlaySurface` 是约定构造签名，不增加 Runtime、协程作用域、成员资料或新 listener 参数。窗口接收 `OverlayOptions` 与 `OverlayFrame`；`isHeldAndVisible()` 必须同步查询真实已附着/可见状态及当前未取消按住，不能只返回 enabled、最后一个 frame 或曾经按下。

达到 150ms 且未拖动、未取消时，窗口先令 `isHeldAndVisible()` 为真，再调用一次 `actions.press(): String?`。返回 null 也消耗本次按下，恢复条件或忙音消失不得再申请。非空返回值仅用于随后 `release(requestId, reason)`，reason 为无隐私英文常量；旧 requestId 的取消不能终止新手势。`hide()`、移出、取消、失焦、权限失效、锁屏、窗口不可用均必须中止当前手势；再次显示不可恢复旧按住。窗口内不能拿取姓名、会话或凭据。

## 时序与旧服务端兼容性

所有状态、窗口回调和话权效果串行处理；同一 WebSocket 上按序发送。`foreground=true` 无独立确认消息，不增加等待往返；必须先成功排入当前连接发送序列，再发申请。发送失败、旧 socket、断线均不得继续申请或开始采集。

| 场景 | 本地及 C→S 顺序 | 必须保持的条件 |
|---|---|---|
| 普通可交互前台 | `client_state.foreground=true` → 新 UUID 的 `floor_request` → 匹配 grant → 振动 → 复核 → 采集 | 未授权绝不采集；振动后仍须检查资格 |
| 普通后台或空闲悬浮窗 | `client_state.foreground=false`，不申请 | 正常收听不受影响；服务端也拒绝 `floor_request` |
| 悬浮有效长按 | 实际 held/visible 为真 → `client_state.foreground=true` → `floor_request` | 按住资格仅属于当前手势，保持原 v1 三个 state 布尔字段 |
| 授权前松开/取消 | 本地 stop → `floor_cancel` → 恢复真实前台的 `client_state` | 后台恢复 false；迟到 grant 只回 release，不开麦 |
| 已授权松开/移出/取消 | 本地 stop → `floor_release` → 恢复真实前台的 `client_state` | 本地关麦不等网络确认；回到可交互应用前台则保持 true |
| 锁屏/熄屏/失去权限 | 立刻 stop 和 cancel/release → 撤销悬浮资格、发送 false（无其他真实前台资格时） → 隐藏/清手势 | 不能先隐藏导致丢失 requestId，也不能等服务端撤销后才停麦 |
| 解锁/权限恢复/重连 | 可恢复收听与可见性；新连接先发当前 state | 旧手势、request、lease 和采集不恢复，须重新按下 |

权限丢失不能只撤掉前台资格而继续采集。即使应用仍处于真实前台，录音权限、音频焦点、RTC 或有效听众丢失仍会停止采集；foreground=true 本身不是开麦授权。反过来，恢复真实前台资格也不会恢复已取消的请求。

服务端只信其实际 socket 绑定身份，无法验证 Android 上“是否真的可见/按住”。因此客户端的可见性与屏幕门槛必须独立成立；服务端的互斥、租约及逐包检查继续保留，不能把 foreground 当作客户端可无条件自报的后台豁免。

本次只读核对现有服务端：`hub.go/handle` 要求 client_state 的 listening/foreground/audio_ready 均存在，保存 foreground；false 时回收话权并拒绝新的申请（NOT_FOREGROUND）。`forward` 检查发送者 foreground 和有效租约，`mediaWriteLoop` 写出前再检查 source.foreground 和 `LockAllowed`。`floor.go` 保持取消墓碑、socket/request/lease 匹配、2500ms 租约与 60 秒上限；后台接收者不要求 foreground。因此上述短暂资格语义与现有 v1 wire 兼容，服务端无须更改。此结论来自源码审阅与离线验证，不代表已执行真实 WS/RTP。

## 可复现的正反例

假设已连接、收听及 audio_ready 都为真，有其他有效听众；R 为新的合法 UUID，L 为对应 grant 的 lease_id。以下箭头是发送/本地效果顺序，并非新增 JSON 字段。

正例：`held-visible=true → {v:1,type:client_state,listening:true,foreground:true,audio_ready:true} → {v:1,type:floor_request,request_id:R} → grant(R,L) → 振动 → 复核 → capture → stop → floor_release(R,L) → client_state(foreground:false)`。三字段 state 和 request/lease 命名与 [v1 主契约](README.md) 完全一致。

取消正例：`true → request(R) → stop → cancel(R) → false → 迟到 grant(R,L) → release(R,L)`；全程零采集。真实前台释放正例则末尾 state 保持 true。

| 反例 | 失败原因/期望 |
|---|---|
| 普通后台直接 request，state 仍为 false | 服务端 NOT_FOREGROUND，客户端原本就应拦截 |
| request 在 true 之前发送 | 服务端仍观察到 false，可拒绝；顺序错误 |
| 开关打开或窗可见就始终 true | 空闲后台被越权；即使服务端接受也属客户端语义失败 |
| `isHeldAndVisible()` 在 press 回调后才变真 | 正式接口时序错误，运行时应拒绝 |
| 松手先发 false，然后才 stop/release | 本地停止顺序错误；必须先停采和取消/释放 |
| 窗被遮挡/移除、权限丢失或锁屏后仍 held=true | grant/确认阶段必须重新拒绝并停止，不依赖陈旧布尔缓存 |
| 忙、null 返回、移回、解锁或重连后原手势再次 request | 同一次按下不得重试，必须重新按下 |
| false 被服务端回收后，迟到 RTP 再转发 | 逐包与写前检查应丢弃，不补播 |

## 验证方法与状态边界

从仓库根执行（无真实凭据、无网络监听、无 ADB、设备或模拟器操作）：

```sh
source "$HOME/.local/share/smart-talkie/env.sh"
python3 docs/protocol/check_overlay_v1.py
python3 docs/protocol/check_contract.py
python3 docs/protocol/check_wire_samples.py
git diff --check -- docs/protocol
```

`check_overlay_v1.py --audit-only` 只读取当前正式接口、Protocol 与服务端相关源码标记，并显示 OverlayWindow 构造签名及 Runtime 接入标记是否存在。它不读旧 source_snapshot，也不写或生成任何快照/history。源码标记仅作审阅定位，不能证明分支运行或发送顺序。

完整命令另从已安装 Gradle 的 lib 使用 Kotlin 编译器，将**真实生产** PttInteraction.kt、FloorMachine.kt、OverlayGesture.kt、OverlayContract.kt 和本目录的 `OverlayV1Compatibility.kt` 编到临时目录，执行后清理。重复参考模型已移除，测试直接执行生产申请、foreground 协调、手势、grant、确认、cancel/release 和环境失效逻辑。测试仅把 Android 附着/屏幕状态与发送 I/O 换为无网络替身；不执行 OverlayWindow 或 TalkieRuntime，不能将其通过解释为 Android 集成通过。

2026-12-30 修复后复测：**26 项生产组件用例通过，0 失败，退出 0**。涵盖真实前台、普通后台禁发、空闲可见不等于按住、20 次轻点和 20 次拖动零申请、先 true 后 request、正常释放、授权前取消与迟到 grant、振动中取消、失去权限/音频焦点/听众/连接/媒体、锁屏/熄屏/隐藏/移除/遮挡与恢复、null 申请无 release、原本真实前台为 true 的失败申请、服务端拒绝、租约/60 秒上限、移出移回、前后台切换及同步隐藏重入。屏幕/可见性/权限事件的 Android 采集仍为替身输入；生产 PttInteraction、OverlayGesture 和 FloorMachine 处理这些输入的逻辑则实际执行。

此前严格反例曾输出 `press returned null without release but foreground remained true: [state:true]`。用例通过 sendState 回调同步注入 `floor.environment(permission=false)`；这属于生产纯逻辑的防御性重入验证，不是已观测到实际 Runtime 发生该重入。修复后，PttInteraction 在返回失败前清除 overlayId 并撤回资格；Runtime 失败分支也同步 `syncInteraction()` 后才返回 null。严格断言保留，未依赖 release 或后续定时轮询。真实前台原本为 true 时，失败入口不撤销其资格；当前独立用例已确认。

实际断言的事件序列（R 为该次新 UUID；`state` 是发送回调记录，`capture/stop` 是状态机效果，并非真实麦克风）：

```text
有效悬浮按住: state:true → request:R → confirm → capture
正常悬浮释放: stop → release:R:lease → state:false
授权前取消:   stop → cancel:R → state:false
权限重入失败: state:true → state:false              # 无 request、无 release
真实前台失败: foreground=true，events=[]            # 无 false、无 request
真实前台释放: stop → cancel:activity，foreground=true
```

`python3 docs/protocol/check_contract.py`：20 个 JSON 样例、17 类信令通过。`python3 docs/protocol/check_wire_samples.py`：19 个信令样例、1 个管理员形状、6 个反例及更新后的快照字段检查通过。

## 实际接线只读复核

| 产品位置 | 当前源码证据与边界 |
|---|---|
| OverlayWindow 构造 | `(Context, OverlayActions) : OverlaySurface`，无替代公共类型；运行时以 `OverlayWindow(app, object : OverlayActions {...})` 创建 |
| OverlayWindow.isHeldAndVisible | `gesture.held && actuallyVisible()`；后者检查 shown、附着、isShown、windowVisibility、alpha、亮屏、keyguard、悬浮权限和全局可见矩形；检查异常时返回 false |
| OverlayGesture.tick/cancel | 先设 HELD 再 press；null 进入 CONSUMED；取消先清 request/held，再携原 requestId 调 release；同步隐藏时通过 generation 检查清理返回的非空 ID |
| Runtime.activityReady/overlayVisible | 真实前台由 started、生命周期 foreground、窗口焦点与 unlocked 共同构成；悬浮须应用自身不显示且不在前台、unlocked、收听、登录、enabled、录音权限及服务已预备 |
| Runtime 的 press/释放桥接 | press 先检查环境与实际 held，再交生产 PttInteraction；失败同步 syncInteraction 后返回 null，成功 publish；窗口 release 先 interaction.release 再 publish，从真实 Activity 状态恢复最终资格 |
| PttInteraction.pressOverlay | channelAvailable 与 held 等先检查；同步发送 true 的回调先于 floor.press；失败清理 overlayId 和临时 foreground；已是真实前台时提前拒绝，不错误降为 false |
| Runtime grant/confirm/capture | grant 前、振动确认后复查环境与 sync；StartCapture 又检查实际 held、悬浮权限、屏幕未锁、录音权限、RTC 与服务麦克风许可 |
| Runtime 取消/权限/屏幕 | InteractionMonitor 的屏幕和 AppOps 回调接 interactionChanged，失效令 floor.end，再 publish/sync；hide/不可见/遮挡/取消通过窗口 release 清理，不允许恢复旧手势 |
| 真实前台与普通后台 | MainActivity onStart/onStop、onResume/onPause 和 windowFocus 分别接运行时；FloorMachine.canRequest 仍要求 effective foreground，普通后台无有效按住时 false |
| 同一连接顺序 | PttInteraction 的 state 回调 → Runtime.clientState → socket.send；floor Request 也走同一 send，因此源码调用顺序为 true 在 request 之前；StopCapture 效果先于 Cancel/Release，再撤资格 |

运行时在申请失败时立即回滚临时资格。上述验证使用本地组件和事件替身，未注入 WebSocket.send 返回 false 的故障。真实 Android 权限流程、窗口、锁屏、断线、互斥和媒体收发的验证范围见[集成记录](../overlay.md#验证记录)。
