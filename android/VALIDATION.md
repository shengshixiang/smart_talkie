# Android 构建与验证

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
