# Android 构建与验证

## 0.3.0 单屏对讲与麦克风权限

2026-12-30，先在 macOS arm64 上使用 3 台隔离的 Android 14 模拟器和本机临时 Go 服务验证。模拟器启动时以调试参数指定本机地址，全程使用一次性测试成员。随后用手机和平板连接家庭服务器，结果见下方双真机联调记录。

### 构建

在项目根目录加载环境，按 [Android 构建说明](README.md) 传入家庭服务地址，然后执行以下任务。

```sh
android/gradlew -p android --offline -PtalkieServerUrl="$TALKIE_URL" \
  :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease :app:lintDebug
```

- debug 和未签名 release 构建通过。13 组 JVM 测试共 65 项，失败、错误和跳过均为 0。Lint 0 错误、14 条提示，涉及依赖版本和既有悬浮窗绘制、窗口代码。
- 本机联调包 `artifacts/Smart-Talkie-0.3.0-vps-debug.apk`，包名 `com.smarttalkie.debug`，versionCode 3。已核对预设地址，`apksigner` 验签通过，证书与 0.2.0 调试包一致。SHA-256 为 `92e8c3c575831a6a6b0771f3a2be29f2f3e27f171189cbebb5683d7e7ac3710f`。

### 单屏界面

`python3 tools/check_single_screen.py` 在 320 × 568 dp 小屏、约 411 × 914 dp 手机和 720 × 1024 dp 平板上通过。每台分别验证浅色竖屏和深色横屏的登录页与对讲主页，共 12 项。正常字号下主要控件完整显示，无纵向滚动，最小横屏成员姓名未裁切。三台设备在旋转回竖屏后都能输入账号、密码并登录。输入法遮挡、超大字号或极低可用高度下仍保留必要的滚动。长名单和设置详情在独立面板查看。

### 权限与音频

- `python3 tools/check_listen_only.py` 通过。两台未授权设备分别通过主页大键和收听开关启动。拒绝系统授权的一端全程保持同一连接，累计收到 601 包、发送 0 包，无录音启停事件。另一端在他人讲话期间获准访问麦克风，继续用原连接听完，随后只切换一次。授权本身未启动录音。用户重新按住后该端发出 185 包，其他两端各收齐 185 包。
- 追加 ADB 验证中，第二次拒绝选择系统的“不再询问”，随后通过“去设置”进入 Android 应用信息页。未授权直接返回时保持原连接。再次打开设置，在设置页用 `pm grant` 授权后返回，仅升级一次且无录音事件。
- 在按住发言时将专用模拟器的 UID 录音策略临时设为 `ignore`，录音停止，只切换一次，界面提示“麦克风不可用”。该端随后收到 143 包，连接未变。恢复原 `foreground` 策略后，点击重试只准备发送能力，重新按住才发言。
- 通过 `python3 docs/protocol/check_recvonly_v03.py --race`。现有服务支持一个纯接收端与两个双向端共存。UDP4、TCP4 各一组，纯接收端各收到 190 包、发出 0 包。切换方向时重新建立信令与媒体连接，每条 WebSocket 只发一次 offer。详见[协议验证](../docs/protocol/RECVONLY_V03_COMPATIBILITY.md)。
- 开发期间在独立的临时工程注入录音初始化错误。客户端只降级一次，收到 186/186 包，未启动录音，未触发网络断线回调。正式源码和交付包不包含该注入逻辑。
- 离线合约、报文样例和悬浮话权兼容检查通过。当前源码清单保存在 `docs/protocol/source_snapshot.json`。

### 对讲与悬浮按钮

- `python3 tools/check_android.py --races 1` 在 3 台默认分辨率 1080 × 2400 的模拟器上通过。首轮发送 184 包，两端各收 180。反向发送 185 包，两端各收 185。第三端熄屏后另两端并抢，仅一人启动录音并发送 184 包，两端各收 183，熄屏端保持同一连接。松手后各端采集均已停止。
- 熄屏初测中系统临时限制前台录音，旧判断将其视为麦克风故障，导致切换连接。改用录音策略原始值区分前台限制和拒绝，回归同时核对连接标识、收包和方向切换日志。
- 另一次测试将本机临时 Go 服务暂停 3.6 秒，模拟失联。按住未放的发言端因心跳超时停麦。恢复服务后旧连接出现一条写入已关闭管道的日志。三端各触发一次断线处理，重连后均未自行采集，未授权端继续只收听。重新发言时发出 185 包，两端各收 181 包。
- `python3 tools/check_overlay.py --races 2` 通过。静置后心跳正常，轻点和拖动各 20 次均未触发话权请求或录音。悬浮双向收发和两轮并抢通过。
- 软件渲染高负载下出现过忙丢包。已限制发言动画刷新频率。最终版本仍有一轮发出 186 包、两端各收 174，服务端每位听众各记 12 次 `busy_drops`、零写错误。分开运行构建和媒体测试后通过了原有 95% 门槛，不能据此保证高负载下的收包率。服务端转发策略未改动。

### 双真机联调

OPPO PKC110 手机和 OPPO OPD2515 平板均运行 Android 17，从 0.2.0 覆盖安装上述调试包。两端均保留原登录、录音和悬浮窗权限。未在真机上撤销麦克风授权，未保存语音。

- 主界面双向收发、悬浮发言和后台收听均有实收。主界面并抢 3 轮、悬浮并抢 1 轮，每轮只有获准端启动录音。两端发言时切回桌面均停采。轻点悬浮按钮未开麦。
- 手机短时锁屏收到 140/141 包，另一次熄屏约 108 秒后收到 127/128 包。平板短时锁屏三轮分别收到 121/151、149/153、145/151 包。两端锁屏收听时屏幕保持关闭，接收端未开麦、未重连。平板三轮均观察到系统语音播放轨运行。
- 平板首轮收包率为 80.13%，后两轮分别为 97.39% 和 96.03%。仅凭客户端计数无法定位缺包环节。悬浮按钮从按下到允许采集共 8 个样本，中位数 404.5 毫秒，3 次超过 500 毫秒，最长 564 毫秒。这组数据未测量端到端听感延迟。

### 范围

模拟器使用无音频模式，收包和采集启停由 WebRTC 统计及原生回调核对。人耳听感、厂商录音权限管理、TalkBack 手势、真实耳机与通话中断、30 分钟锁屏后的首句话仍需真机验证。系统若在撤权时终止进程，用户须重新打开应用并开启收听。

## 历史版本

0.2.0 的构建、模拟器及真机结果见[桌面悬浮按钮验收记录](../docs/overlay.md#验证记录)。下文保留 0.1.0 的原始交付记录。

2026-12-29，构建平台为 macOS arm64。模拟器验证记录见[本地联调](../docs/integration.md)。

## 已实现文件

- 工程：`.gitignore`、`settings.gradle.kts`、`build.gradle.kts`、`gradle.properties`、`gradlew`、`gradlew.bat`、`gradle/wrapper/gradle-wrapper.jar`、`gradle/wrapper/gradle-wrapper.properties`、`app/build.gradle.kts`。
- 平台：`app/src/main/AndroidManifest.xml`，`app/src/main/res/xml/network_security_config.xml`、`data_extraction_rules.xml`，`app/src/debug/res/xml/network_security_config.xml`，`app/src/main/res/drawable/ic_talkie.xml`。
- 生产 Kotlin，均在 `app/src/main/java/com/smarttalkie/`：`MainActivity.kt`、`TalkieRuntime.kt`（含 Application）、`ListeningService.kt`、`RtcAudio.kt`、`AudioRoute.kt`、`SessionStore.kt`、`ServerAddress.kt`、`FloorMachine.kt`、`LeaseClock.kt`、`Protocol.kt`、`IceRound.kt`、`AuthPolicy.kt`、`StateVersions.kt`、`FocusTransitions.kt`。
- JVM 测试，均在 `app/src/test/java/com/smarttalkie/`：`FloorMachineTest.kt`、`LeaseClockTest.kt`、`ServerAddressTest.kt`、`ProtocolTest.kt`、`IceRoundTest.kt`、`AuthPolicyTest.kt`、`RaceRegressionTest.kt`。
- 操作与证据：`README.md`、本文件。生成的 `.gradle/`、`.kotlin/` 和 `app/build/` 已忽略，不作为源文件交付。

## 实际执行结果

在仓库根目录加载本机开发环境后执行以下命令。

```sh
source "$HOME/.local/share/smart-talkie/env.sh"
android/gradlew -p android :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:lintDebug
```

最终结果 `BUILD SUCCESSFUL`。完整 JVM 报告含 7 类、23 项测试，0 failures / 0 errors / 0 skipped。Lint 为 0 errors、6 warnings，均为固定版本依赖有新版的提示；未隐藏 Lint 错误或添加 baseline。debug 和 release Kotlin 编译通过，release 经过 lintVital。首次缺失 Activity 的施工中构建和网络配置缺少 includeSubdomains 的 Lint 已修复后重新验证，不作为最终通过结果。

另外实际执行了下列定向回归，返回 `BUILD SUCCESSFUL`：

```sh
android/gradlew -p android :app:testDebugUnitTest \
  --tests com.smarttalkie.RaceRegressionTest \
  --tests com.smarttalkie.FloorMachineTest \
  --tests com.smarttalkie.IceRoundTest \
  --tests com.smarttalkie.AuthPolicyTest
```

已检查最终 XML 总计 23 项与完整报告路径 `app/build/reports/tests/testDebugUnitTest/index.html`。定向命令用于复现安全和并抢关联逻辑，不等同于实际 Compose 触控或网络竞争验收。

产物及最终 SHA-256：

| 产物 | SHA-256 |
| --- | --- |
| `app/build/outputs/apk/debug/app-debug.apk`（约 81 MiB） | `d0c98b8efaa22a22294f9f46993e214d2d7c97bd66bdc265b912bf3f55bd5bd6` |
| `app/build/outputs/apk/release/app-release-unsigned.apk`（约 63 MiB） | `cd621c11f299f82cb1972abed4e0f1ade1641c66bf6e432ee156c148f3f14bc5` |

release 未签名。APK 含 WebRTC 四种 ABI，调试包保留可调试信息。Gradle wrapper 固定 8.10.2，分发包 SHA-256 已从官方 HTTPS `.sha256` 获取并写入 wrapper 配置。

## 与共享协议的兼容检查

交付前再次读取 `docs/protocol/README.md` 及其源码审阅记录。`ProtocolTest` 直接读取共享 README 的 JSON 代码块，覆盖全部 17 类信令，并用产品实际调用的 `Protocol.parse` 验证；发送统一经过 `Protocol.frame`。这一结果证明样例与当前解析路径相容，不证明真实网络或完整 schema 类型验证。

- URL 保留外部 `:9443/talkie/`；本地仅两个精确调试地址、17880 端口且无前缀；正式强制 HTTPS/WSS，默认可信证书验证。
- 登录发送 username/password/device_id；Bearer 仅放 HTTP header，WS 子协议 `talkie.v1`；没有 query token。
- client_state 三个布尔字段齐全；每秒 ping，只有当前 request_id + lease_id 续约；2500ms 租约、60秒截止、单调时钟与保守 RTT 换算。
- grant 独立匹配 connection/request/lease/持按/前台/音频与权限，振动后再校验；快照不能开麦，旧快照不能覆盖较新 grant。
- floor_cancel/release 幂等本地停止，旧请求 error/denial/revocation 不影响当前租约；session_revoked 和 HTTP 401/403、WS 4001 清 token 并停止重连。
- 客户端不读取管理 user 的 enabled/disabled，不引入反向语义；通过服务端 DISABLED 原因处理停用。
- SDP Android offer、服务端 answer，snake_case ICE 字段；每个 PC 单轮 GATHER_ONCE，IceRound 对本地/远端 EOC、去重、缓存、结束后候选和跨连接关闭提供生产保护和 4 项回归。

没有发现 Android 侧 wire 字段差异。实际 WebRTC 137.7151.05 AAR 经 `javap -c` 检查，`setAudioRecording(boolean)` 调用原生录音控制，`addIceCandidate(IceCandidate)` 直接解引用字段，不接受浏览器 null EOC；对应限制和信令层终止保护详见 README。上游 137.7151.05 的麦克风关闭/音频处理修复是本轮升级理由，不能据此直接声称硬件无采集已验收。

## 并抢误停调查结论

早期版本曾出现一次并抢获准后短暂开麦便停止，未能稳定复现。

源码中证实并修复三项可导致误取消或旧状态干扰的缺口：旧 request_id 的通用 error 原先无条件 end；grant 未建立快照版本下限；Compose 初始 Inactive 被当作焦点丢失。新增 3 项 RaceRegressionTest 验证旧 error/denial/revocation/授权不能结束当前赢家、旧快照保护和初始焦点事件；真实当前错误与真实失焦仍停止。PTT 保持固定 pointerInput key，申请/确认/发言期间不禁用输入节点，释放绑定原手势 request_id，第二指针不接管手势。

调试日志统一 `SmartTalkieRTC`，带 connection、单调时间与 `floor_stop reason`；可区分触控释放、取消、协程清理、真实焦点/窗口/后台、租约到期、服务器撤销、无人收听与当前快照变更。每秒 RTC 计数是当前 PC audio inbound/outbound RTP 累计求和；新 connection 归零，必须同 connection 比增量。不得把短按的两端采样窗口、多人接收量和服务端转发总数直接等同；计数增长也不能证明听清。详细复测命令及 20 轮持续并抢方法已写 README。

## 设备验证与风险

Android 14 模拟器使用的 APK 与本页调试包 SHA-256 一致。覆盖范围见[联调记录](../docs/integration.md)。

此外尚未验证：锁屏 30 分钟后第一句、真实电话音频中断、各种有线/蓝牙耳机路由、系统省电/后台限制、重启与强杀、跨网络/跨运营商无 TURN 适配、20 轮控制与音频延迟 ≤500ms、TalkBack 探索下的持续按压和正式签名发布。注销网络失败时远端 token 可能尚未撤销；客户端本地 token 已清除且收听/发言已停止。纯 trickle 独立 EOC 的原生 API 限制已记录，未伪装为完整原生 null 支持。
