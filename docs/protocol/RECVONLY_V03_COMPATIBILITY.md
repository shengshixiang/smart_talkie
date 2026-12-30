# 0.3 单音频 recvonly 与两个双向 Pion 客户端共存验证

2026-12-30，本机 macOS arm64，主工作区 `main`，服务源码 HEAD
`9fb82184183e1d476491a40aca236d247ca1303f`。本地 Pion 验证通过：无上行音轨的单音频
`recvonly` offer 获得单音频 `sendonly` answer；在两个普通双向客户端同时在线、轮换获准发言时，
只收端在 SRTP 认证、解密之后实际收到预期 RTP。此结果不代表真实 Android 的权限、采集或播放行为。

## 复现

在仓库根目录加载开发环境后运行以下命令。

```sh
source "$HOME/.local/share/smart-talkie/env.sh"
python3 docs/protocol/check_recvonly_v03.py
```

脚本把同目录 `recvonly_v03_compat_test.go` 通过临时 JSON overlay 映射为虚拟的
`server/internal/talkie/recvonly_v03_compat_test.go`，实际执行：

```text
go test -mod=readonly -overlay <临时目录>/overlay.json ./internal/talkie \
  -run ^TestV03RecvonlyCoexistence$ -count 1 -timeout 120s -v
```

在 `server/` 作为工作目录编译、运行原服务和原测试辅助设施。原服务、模块文件、已有测试均不写入；
overlay 和测试 SQLite 库位于系统临时目录并清理。脚本在虚拟目标已存在时拒绝覆盖。
可用 `--count N` 重复完整场景，用 `--race` 开启 Go 竞态检测；默认执行和追加的 `--race` 均通过。带竞态检测时 Go 包耗时 52.356 秒。
测试失败会保留非零退出码，测试代码本身可用于复现；不会自动修服务端。

所有 HTTP、服务端 UDP/TCP mux 和客户端 UDP/TCP mux 均绑定 `127.0.0.1:0`，由系统分配临时端口；
额外设置 ICE IP 过滤，仅收集回环候选。客户端与 HTTP 监听地址有回环/禁用端口断言，
offer/answer 候选也有回环断言。没有占用固定联调端口，没有 STUN/TURN、设备、ADB、模拟器或 VPS 操作。
三个用户、密码、会话令牌与管理员初始化值只由既有测试 fixture 在临时库中生成，不输出、不保留真实凭据。
只发送既有测试的合成静音 RTP 载荷；日志和本报告仅保留统计，不保存音频、RTP 内容、完整 SDP 或令牌。

## 独立断言

- Alice、Bob 各通过 `AddTrack` 创建一个普通音频双向端；Carol 仅调用
  `AddTransceiverFromKind(Audio, Direction: Recvonly)`，没有 `TrackLocal`，所有 sender 均无上行轨道。
- 对每个客户端的 offer、answer 均断言总共一个 `m=` 且为音频、恰好一个显式方向属性、至少一个回环候选。
  Alice/Bob 为 `sendrecv → sendrecv`；Carol 为 `recvonly → sendonly`，offer 不含上行 `ssrc`/`msid`。
- 客户端连接进入 `connected` 后发送 `client_state(listening=true, foreground=true, audio_ready=true)`；
  等待服务端 `state` 中自身 `listening=true, rtc_ready=true`，并独立读取 Hub 的 connected/audioReady/ready 状态。
- 三端静默 6.5 秒后再次读取服务端就绪状态，并断言上行、下行 RTP 都为 0。
  WSS 使用原 fixture 的 1 秒心跳，测试不靠媒体上行维持只收端就绪。
- 每次获准发言后才调用原 fixture 的 `audio(count)`：每包 `WriteRTP` 均检查错误，20 毫秒间隔。
  独立核对服务端解密读包数 `RTPRead`、获准数 `SenderAdmitted`、逐接收端 `WriteSuccess`/`WriteErrors`，
  以及客户端 `TrackRemote.ReadRTP` 后的原子计数和队列。`WriteSuccess` 不被当作实收证据。
- 每轮正常接收端必须从客户端队列读取指定包数，最多等待 3 秒；再观察 200 毫秒尾窗，检查精确计数，
  发言端自身实收必须为 0。Carol 的上行计数在每轮及总计均为 0。
- A→B→A 轮换后，Carol 的下行 SSRC 不变、序号连续、时间戳递增。
- Carol 置 `audio_ready=false` 后应跳过 10 包，实收 0；恢复 ready 后新发 10 包应实收 10。

## 实测结果

修正后的单次命令退出码 **0**：Go 测试主体 42.60 秒，其中 UDP4 子测试 12.16 秒、TCP4 子测试
30.43 秒；Go 包总耗时 42.982 秒，脚本统计命令墙钟耗时 **44.817 秒**（含编译/启动/清理）。
下列统计窗口从获准、启用续租后开始，覆盖发包、客户端读取、200 毫秒尾窗及释放确认，包含调度耗时。
每轮统计是该窗口内的增量，不混用进程累计值。

两个传输场景均通过三个客户端的 SDP 方向及收听就绪断言，6.5 秒空闲后的三端仍全部 connected/listening/ready，
且三端空闲时累计上行与下行 RTP 均为 0。

| 传输 | 轮次 | 获准发言端 | 发送 / 服务端读入 / 获准 | 另一双向端实收 | Carol 实收 | 发言端自身实收 | 窗口 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| UDP4 | 1 | Alice | 60 / 60 / 60 | Bob 60 | 60 | 0 | 1.451 秒 |
| UDP4 | 2 | Bob | 60 / 60 / 60 | Alice 60 | 60 | 0 | 1.447 秒 |
| UDP4 | 3 | Alice | 60 / 60 / 60 | Bob 60 | 60 | 0 | 1.449 秒 |
| UDP4 | 4，Carol 未就绪 | Bob | 10 / 10 / 10 | Alice 10 | 0 | 0 | 0.409 秒 |
| UDP4 | 5，Carol 恢复就绪 | Bob | 10 / 10 / 10 | Alice 10 | 10 | 0 | 0.410 秒 |
| TCP4 | 1 | Alice | 60 / 60 / 60 | Bob 60 | 60 | 0 | 1.484 秒 |
| TCP4 | 2 | Bob | 60 / 60 / 60 | Alice 60 | 60 | 0 | 1.534 秒 |
| TCP4 | 3 | Alice | 60 / 60 / 60 | Bob 60 | 60 | 0 | 1.503 秒 |
| TCP4 | 4，Carol 未就绪 | Bob | 10 / 10 / 10 | Alice 10 | 0 | 0 | 0.419 秒 |
| TCP4 | 5，Carol 恢复就绪 | Bob | 10 / 10 / 10 | Alice 10 | 10 | 0 | 0.410 秒 |

每种传输的累计结果相同：

| 客户端 | 上行发送/服务端读入/获准 | 服务端下行写成功 | 客户端解密后 RTP 实收 | audio_not_ready 跳过 | 写错误 |
| --- | --- | --- | --- | --- | --- |
| Alice，双向 | 120 / 120 / 120 | 80 | 80 | 0 | 0 |
| Bob，双向 | 80 / 80 / 80 | 120 | 120 | 0 | 0 |
| Carol，只收 | 0 / 0 / 0 | 190 | 190 | 10 | 0 |

每种传输 200 个获准源包，390 次接收端写成功，对应 390 个客户端实收包；
两种传输合计 400 个源包、780 个实收包，其中 Carol 实收 380 包。未观察到实收兼容性失败。

## 首次超时与夹具修正

初版新增测试在 UDP4、TCP4 均已完成协商和首次收听就绪；空闲 6.5 秒后重复发送完全相同的
`client_state` 并等待新的 `state`，各等待 3 秒后报 `timed out waiting for state`，当时尚未发送任何媒体。
初版测试主体耗时 40.51 秒，脚本命令墙钟耗时 42.926 秒，退出码 1。

只读定位 `server/internal/talkie/hub.go` 的 `client_state` 分支：仅字段发生变化时才 `stateLocked()`，
因此 `state` 不是对每次同值 `client_state` 的 ACK。新增测试中空闲后的核对改为 `v03Ready` 读取当前 Hub
状态，保留首次与 ready 变化时对服务端广播的等待。没有修改服务端。这是验证夹具等待语义错误，
不是已观测到的媒体不兼容。修正后上述两个传输完整通过。

另一个接口边界：原 `newRTCClient` 默认 `AddTrack`，不能证明没有上行轨道的只收端行为。
本次新增客户端显式构造 recvonly，同时复用真实服务、登录、WSS、floor 授权/续租/释放与统计设施。
服务端 `rtc_offer` 分支只接受每个 WSS 连接一次 offer（`p.offered`）；本验证未在同连接上尝试
recvonly→sendrecv 升级。切换为可发言端的 Android 重建/重新协商策略需要主会话另外验证。

## 版本与源码指纹

Go `go1.26.12 darwin/arm64`；`server/go.mod` 声明 Go 1.26.12、Pion WebRTC v4.2.32、
ICE v4.4.11、RTP v1.10.6、SRTP v3.1.3、DTLS v3.1.16、Gorilla WebSocket v1.5.3。
脚本每次打印 HEAD、Go 版本及以下复用输入 SHA-256，便于后续区别同一 main 工作区的并行变化。

| 输入 | SHA-256 |
| --- | --- |
| `server/internal/talkie/media.go` | `dd62d946a2b6b54fddf53f40deed6f57f293dce98c90ca36dc41840395b02b44` |
| `server/internal/talkie/hub.go` | `3eef6cea2f625ed560e083ed42d162b5d4daccecefbf2afa5f0c92397916c9ef` |
| `server/internal/talkie/stats.go` | `e1bc2917d62733bdc384002c68f4b895162f15059d04a32cda99bed230f3a0d7` |
| `server/internal/talkie/http_test.go` | `6a85d35d136975bb538a665f624006454f553adfbab18f1b4336f268f376d723` |
| `server/internal/talkie/media_test.go` | `ff582f99b80e8d43e05fd01a12f2ea12b0f772b75c34891f5a36c1d3d60449bf` |
| `server/internal/talkie/webrtc_test.go` | `1be2448e8779594bd34901e822ed232230beff2fac80d9fc694600be5f73d25e` |
| `server/go.mod` | `85cd0504d508525400620cf8d088daf84d587dd4416f632cf7e0cb6fb7cbeca8` |
| `server/go.sum` | `b2cc0cb9d6c2927b5948f7db631fda9b5c192132f2e09fb027429534f135e3e6` |
| `docs/protocol/recvonly_v03_compat_test.go` | `3b0899bf1724181551fec67e7c2a0e43201fa22a592d7c7a8fa22af1a1c518c4` |

## 限制与交付边界

仅为本机 Pion→实际 Go/Pion 服务→Pion 的兼容性结论，HTTP/WSS fixture 使用本地 `ws://`。
UDP4、TCP4 各一个场景，三端使用同一种媒体传输；未覆盖三端混合 UDP/TCP、IPv6、NAT/TURN、
远程 TLS、丢包/乱序/弱网、长时间稳定性、动态加入/退出、同连接重复 offer、无权限端抢发言或对抗测试。
空闲 6.5 秒后检查就绪，没有连续监控其间所有状态瞬变；尾窗只有 200 毫秒，不能断言任意长延迟后无包。

包数统计到 Pion 完成 SRTP 认证解密并将 RTP 交给应用为止。Opus 解码、扬声器可听性、时延和音质仍需单独验证。
Android 权限、音频方向切换及模拟器测试见[Android 验证记录](../../android/VALIDATION.md)。
