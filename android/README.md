# Android 家庭对讲客户端

Kotlin Compose，Android 10（API 29）起；compile/target SDK 35、JDK 17、Gradle 8.10.2、AGP 8.8.2、Kotlin 2.1.10。接口以 `../docs/protocol/README.md` v1 为准，界面采用 `../docs/ui/` 的中文布局与颜色。

## 构建与本地测试

在仓库根目录执行以下命令。

```sh
source "$HOME/.local/share/smart-talkie/env.sh"
android/gradlew -p android :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:lintDebug
```

产物：

- 调试 APK：`app/build/outputs/apk/debug/app-debug.apk`，包名 `com.smarttalkie.debug`。
- 正式 APK：`app/build/outputs/apk/release/app-release-unsigned.apk`，包名 `com.smarttalkie`，需要单独配置正式签名。
- 测试报告：`app/build/reports/tests/testDebugUnitTest/index.html`。
- Lint：`app/build/reports/lint-results-debug.html`。

默认服务器是不可解析的占位地址，登录页右上角的高级设置可输入完整 base URL。预设正式服务器时使用 `-PtalkieServerUrl=https://YOUR_HOST:9443/talkie/`。该构建参数只接受不含凭据的 HTTPS 地址。不要把账号、密码或 token 放进 Gradle 参数、Intent 或日志。

## 连接与操作

正式连接例子为 `https://YOUR_HOST:9443/talkie/`；客户端保留 `:9443/talkie/`，拼接相对 `api/login`、`api/me`、`api/logout`、`ws`。不关闭证书校验，不使用第三方 STUN/TURN。

调试版仅允许 `http://127.0.0.1:17880/` 和 `http://10.0.2.2:17880/` 明文连接，不带 `/talkie/`；端口和路径也在代码中校验，网络安全配置只有这两个精确域名的例外。正式版配置禁止全部明文。可按指定设备安装后预填地址：

```sh
adb -s SERIAL install -r android/app/build/outputs/apk/debug/app-debug.apk
adb -s SERIAL reverse tcp:17880 tcp:17880
adb -s SERIAL shell am start -n com.smarttalkie.debug/com.smarttalkie.MainActivity --es server_url http://127.0.0.1:17880/
```

使用 `10.0.2.2` 时无需 reverse。reverse 只代理 HTTP/WS；媒体候选由服务器发布，客户端接受其中可达的 IP（包括隔离模拟器验证的 `10.0.2.2`），UDP 7882 / ICE-TCP 7881 不经过 reverse 或 HTTPS 代理。模拟器的创建和复测方法见[项目首页](../README.md)。

登录后点「开启收听」或底部「收听」。没授权也能接收语音，其他成员发言时大键显示讲话人。要发言时点「开启麦克风」，拒绝后仍可收听。授权后要重新按住大键，获准、35ms 振动完成并再次校验后才开麦。松手、滑出、系统取消、真实键盘失焦、窗口失焦、离开前台、失联、音频焦点丢失、没有其他有效听众均先停采，再尽力释放。键盘支持空格、Enter、方向中心按住，Escape 取消。第二根手指不接管第一根手指的手势。

收听前台服务只由用户启动，通知可停止。锁屏和普通后台仅收听。断线按 0.5/1/2/4/8 秒（±20%，封顶 8 秒）重建 WS 与 PC，只恢复收听。主动停止、进程被杀后或重启不会自动重启收听。来电等音频焦点中断暂停采集和播放，焦点恢复只恢复收听。默认扬声器，耳机接入切换，断开恢复。蓝牙路由在 Android 12+ 可能需要可选的附近设备权限。

### 桌面悬浮按钮

在主页面或设置里打开「桌面悬浮按钮」，首次开启按系统提示授权。部分系统先显示应用列表，请选「家庭对讲机」，允许后返回应用。开启时自动收听，按 Home 可看到按钮。轻点无动作，按住 150 毫秒才申请话权。收到授权后振动，可在设置里关闭悬浮按钮的振动。蓝色波形代表别人说话，不显示姓名。自己说话时显示红色倒计时。刚按下就拖动可移位，拖到底部关闭区保留收听。大小、不透明度、吸边及位置均在本机保存。

应用处于前台并获得所需权限后，收听服务会为悬浮交互预备 microphone 类型。服务声明与实际采集分别管理。普通收听无需录音权限。悬浮窗口只接收匿名状态，话权与应用内按钮共用。屏幕、窗口、权限、会话、音频和话权均满足条件时才允许采集。参见[行为及验收记录](../docs/overlay.md)与[协议兼容说明](../docs/protocol/OVERLAY_V1.md)。

密码不落盘、不进入 saved-instance state；登录 token 用 Android Keystore AES-GCM 加密，备份和设备迁移排除会话文件。同账号新登录或停用、改密、踢出会清除旧端 token。HTTP 401/403 和 WS 4001 都终止重连，不依赖错误 body 是 `UNAUTHORIZED` 还是 `SESSION_EXPIRED`。注销立即本地停止；若注销网络请求失败，远端 token 可能在到期或管理员撤销前仍有效。

## 状态机与协议测试

`FloorMachine`、`LeaseClock`、`IceRound`、`StateVersions`、`FocusTransitions` 和 `AuthPolicy` 是不依赖 Android 硬件的生产逻辑。测试覆盖：获准前不采集、振动期间取消、提前松手、旧授权、旧请求错误不影响当前发言、先停采再释放、旧快照不能覆盖新 grant、后台/权限/焦点/听众丢失、租约过期、过期 pong 无法恢复、60 秒上限、ICE 结束/去重/缓存/断代和受控明文地址。`ProtocolTest` 直接读取共享协议的 17 类 JSON 信令示例并经过生产解析器，测试须从完整仓库运行。

每次按下用新 UUID；只有当前 connection/request/lease、仍按住、前台、收听、权限、焦点、RTC 与听众都有效时才采集。`state` 只显示频道状态，不能开麦。每秒 JSON ping 携当前有效 request/lease 才续约；客户端用单调时钟与服务器时间、完整 RTT、200ms 安全余量保守判断 2500ms 租约和 60 秒 deadline。最近已确认租约到期就本地停采，迟到 pong 不会恢复。

未授权或录音不可用时，WebRTC 只添加一个 `RECV_ONLY` 音频收发器，不创建本地音源和发送音轨。录音初始化、启动或采集失败时，立即停止发言，回到只收模式。故障状态跨网络重连保留，用户可主动重试。v1 每条连接只允许一次 offer，改变方向时等当前家人讲完再换连接，旧手势和旧授权失效。系统撤销权限若终止应用进程，仍须手动重新开启收听。

双向模式在添加音轨前调用 `setAudioRecording(false)`。获准发言后才 `setAudioRecording(true)`，停止时先原生关闭录音，再禁用音轨。固定使用 `io.github.webrtc-sdk:android:137.7151.05`。Opus 单声道、48kHz RTP 时钟、20ms ptime、20kbps 初始上限，payload type 从实际 SDP 获取。

每个 PC 只协商一轮，`GATHER_ONCE`。本地 `rtc_offer` 设置成功后才发送缓存候选和唯一一次 null EOC；两端候选按 mid/index/candidate 去重，结束后拒收新候选，最多缓存 256 条，关闭后拒绝全部旧回调。新连接使用全新的 `IceRound` 与 connection generation。

**原生 EOC 限制：** 已检查实际 137.7151.05 AAR 的 `PeerConnection.addIceCandidate` 字节码，该 API 直接解引用候选字段，没有浏览器 `addIceCandidate(null)` 入口。远端 null 被明确记录为当前信令轮结束；完整 answer 内的 `a=end-of-candidates` 由原生 SDP 处理。纯 trickle 的独立 EOC 在信令层执行终止保护，不伪造空候选，也不为此重设 remote SDP。此限制不等于实际 ICE 失败；完整 answer 和纯 trickle 的设备行为仍应由集成验收确认。

## 自动化与脱敏诊断

Compose 父节点 `testTagsAsResourceId = true`；UIAutomator 可读：`server_url`、`username`、`password`、`login_button`、`listen_switch`、`microphone_permission`、`ptt_button`、`cancel_request`、`logout_button`。PTT 使用固定 `pointerInput(Unit)`，不随请求状态替换；申请与发言期间保持输入节点可用，手势按原请求编号释放，不会释放后续请求。实际焦点 true→false 才取消，初始/重建 Inactive 不视为失焦。

```sh
adb -s SERIAL shell uiautomator dump /sdcard/talkie-window.xml
adb -s SERIAL shell cat /sdcard/talkie-window.xml
adb -s SERIAL logcat -v time -s SmartTalkieRTC:I
```

调试版每秒从当前 PC `getStats` 对 audio `outbound-rtp.packetsSent` / `inbound-rtp.packetsReceived` 求和，格式为 `connection=... rtc=connected packetsSent=... packetsReceived=... micCapturing=...`。计数是当前 PC 累计值，重连换 connection 后归零；比较同一 connection 的采样差值。一次短按的第一个/最后一个 1 秒采样、编码静音/DTX、在途包、丢包、听众晚加入或重连都会改变与服务端累计值的对应关系；发送量不应直接等于所有听众接收量。计数增长不证明实际听清。

状态日志同 tag，含 `t=<单调毫秒>`，只记录随机 request/lease/connection 编号、布尔状态、计时和原因。`floor_stop reason=...` 区分 `POINTER_UP`、`POINTER_CANCEL`、`POINTER_DISPOSED`、`KEY_UP`、`KEYBOARD_FOCUS_LOST`、`WINDOW_FOCUS_LOST`、`BACKGROUND`、`LOCAL_LEASE_EXPIRED`、`PONG_AFTER_LEASE_EXPIRY`、`NO_LISTENERS`、`SNAPSHOT_FLOOR_CHANGED`、`SERVER_*` 等。原生采集回调输出 `microphone_started/stopped`。没有 token、密码、完整 SDP、PCM 或 RTP payload 日志，正式版不输出这些诊断日志。

用 `python3 tools/check_android.py --races 20` 在三台测试模拟器上重复并发抢话，核对每轮仅一名发言人采集，另两名听众收到媒体包。正常松手/滑出/切后台必须仍立即停止。对迟到的旧 error/denial/revocation、振动期间取消和旧快照的回归可用 `:app:testDebugUnitTest --tests com.smarttalkie.RaceRegressionTest --tests com.smarttalkie.FloorMachineTest` 单独运行。已修复的关联缺口不证明此前那一次偶发误停的真实根因，必须用新版 APK 重测。

## 未验证边界

[本地联调记录](../docs/integration.md) 列出了模拟器、服务端和反向代理的实测范围。真机仍需验证听感、硬件采集、锁屏 30 分钟后的首句、通话打断、蓝牙、耗电、无障碍操作和跨运营商延迟。构建证据见 [VALIDATION.md](VALIDATION.md)。
