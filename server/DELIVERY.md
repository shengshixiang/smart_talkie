# Go / Pion 服务端测试记录

本页记录 Go 服务端独立测试的范围。容器权限、备份恢复、Nginx 反代和 Android 模拟器的独立实测见[项目联调记录](../docs/integration.md)。

日期：2026-12-29。本 worker 只创建/修改 `server/`；未提交、切分支、推送、创建工作树、启动子 worker、安装工具链、占用模拟器或固定 `17880/7881/7882/9443`。全部网络测试为临时 `127.0.0.1:0`，无 VPS/DNS/FRP、付费或真实凭据操作。启动说明见 [README](README.md)，外部接口以 [共享协议](../docs/protocol/README.md) 为准，交付前再次读过配置、信令及实现审计并运行文档检查。

## 文件

- `go.mod`、`go.sum`：Go 1.26.12 与锁定依赖。
- `cmd/talkie/main.go`、`main_test.go`：CLI、0600 秘密文件、初始化、serve、关闭、脱敏统计日志与测试。
- `internal/talkie/store.go`：SQLite、Argon2id、摘要 token、单账号单会话、独立管理员/TOTP 会话和审计。
- `internal/talkie/config.go`、`config_test.go`：实际 Go 环境变量、可信基址、IPv4、调试 HTTP 和 TTL 校验。
- `internal/talkie/floor.go`、`floor_test.go`：原子独占、取消墓碑、请求/租约身份、2500ms 续约、60s 硬上限、并发/竞态/4096 上限与基准。
- `internal/talkie/hub.go`：WS v1、成员快照、认证变更与注册互斥、逐包授权、按接收者即时派发、断线/超时/撤销。
- `internal/talkie/media.go`、`media_test.go`：Opus/Pion、单端固定下行轨道、序号时间戳映射、UDP/TCP mux、实际候选验证、默认 ICE 超时与有界无缓冲 TCP 写。
- `internal/talkie/stats.go`：进程/连接粒度脱敏媒体计数与快照，不查询数据库。
- `internal/talkie/http.go`、`http_test.go`、`admin.html`：HTTP/管理 API、TOTP 重放防护、角色隔离、CSRF/Origin、移动端可用的管理网页和前缀测试。
- `internal/talkie/identity_test.go`、`webrtc_test.go`、`slow_test.go`：真实 UDP/TCP DTLS-SRTP、身份生命周期、并抢/败方控制、空闲/迟加入、慢连接、错误关联与过期回归。
- `scripts/init-local.py`：随机初始化本地 admin/alice/bob/carol，秘密仅在 0600 文件，不启动监听。
- `Dockerfile`、`.dockerignore`、`.gitignore`、`README.md`、本记录：构建/数据边界/复现文档。

主会话新增的 `internal/talkie/family_test.go` 未被本 worker 修改；最终全套执行时包含它，五人轮流每人发送 50 包、每听众收 200 包且下行时间线连续的断言通过。后来出现的 `internal/talkie/container_test.go` 也未被修改，具有 `containercheck` build tag，不在普通全套内，本 worker 未执行它。

## 已执行命令与结果

先加载 `source "$HOME/.local/share/smart-talkie/env.sh"`，以下 Go 命令工作目录为 `server/`。

| 命令 / 检查 | 结果 |
| --- | --- |
| `go test -race -count=1 -v ./... -timeout=240s` | **最终通过**；CLI 包 3.214s，talkie 包 127.023s，无 race 报告 |
| `go test -race ./internal/talkie -run 'TestWSLeaseExpiryCancelAndListenerLoss\|TestRetiredLeaseErrorCorrelation' -count=10 -v -timeout=180s` | **10/10 通过**，57.502s；目标用例每次约 5.48–5.78s，错误关联每次通过 |
| `go test -race ./internal/talkie -run TestICETimeoutRegression -count=3 -v -timeout=90s` | **3/3 组通过**，36.638s；每组旧超时 ready 下跌、默认不下跌，WS 心跳有效，黑洞实际拦包 |
| `go test ./internal/talkie -run 'TestWebRTC\|TestWS' -count=1 -v -timeout=90s` | 初轮真实三端 UDP/TCP、轮流/越权过滤/20 轮并抢通过；后续最终 race 覆盖异步即时写版本 |
| `go test ./internal/talkie -run 'TestTCPStalled\|TestSlowListener\|TestOldDispatch' -count=1 -v -timeout=30s` | 通过；初次截止 26.07ms、慢写期间 release 26.20ms；最终 race 中分别 25.23ms / 25.40ms |
| `go test ./internal/talkie -run TestCancellationTombstoneLimit -bench 'BenchmarkCachedPacketGateWithFourListeners\|BenchmarkFloorAuthorize' -benchtime=100ms -count=1` | 通过；M1 Max darwin/arm64，Floor 门禁 47.49ns/op、0 分配；4 听众内存派发判定 339.7ns/op、128B/1 分配。后者是忙 sink、无 I/O/数据库的判定成本，不是 SRTP 吞吐或端到端延迟 |
| `go vet ./...` | 通过 |
| `go build -trimpath -o bin/talkie-server ./cmd/talkie` | 通过，Mach-O arm64 |
| `CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -o bin/talkie-server-linux-amd64 ./cmd/talkie` | 通过，`file` 确认为静态链接 ELF x86-64 |
| 实际运行 `scripts/init-local.py`，使用本目录内临时目录并自动清理 | 通过；1 管理员+3 成员，5 个秘密文件均 0600，输出无秘密，再初始化失败且不覆盖，无监听 |
| 提取 `admin.html` 的脚本后 `node --check` | 通过；实际浏览器交互未由本 worker 验收 |
| `python3 ../docs/protocol/check_contract.py` | 通过 20 JSON 示例与 17 信令锚点，仅文档检查 |
| `python3 ../docs/protocol/check_wire_samples.py` | 通过 19 信令样例、管理员形状、6 反例和源码词法覆盖，仅离线检查 |

生成的两个二进制在 `server/bin/`，已由本目录 gitignore 排除；依赖源码和构建步骤可重新产生它们。Docker 构建上下文为 `server/`，未运行 Docker 引擎。

## 媒体、计数与并发证据

1. UDP 与强制仅 TCP 的客户端均实际建立 ICE/DTLS-SRTP。每轮 A→B/C 5 包，再 B→A/C 5 包，10 个获准源包对应 20 次接收者写入；没有回送给 speaker。未授权、松手后的 RTP、败方 cancel、败方伪造胜方 release 均不能通过。C 的下行 SSRC 稳定，切 speaker 后序号/时间戳连续；客户端 Opus PT109 正确协商，没有写死对外 PT111。
2. 纯收听 6.5s 后保持 ready，随后接收新包。25 包窗口中 B 全程收 25；最初 5 包 C 尚未加入，随后收 10，audio_ready=false 窗口跳过 5，恢复后收 5。因此 **C 15 接收 + 5 未 ready 跳过 + 5 加入前 = 25**，无未归属差额。B/C WriteRTP 错误 0；写计数与真实 SRTP 接收逐端一致，晚加入没有旧音频补发。
3. 上述运行中租出 SQLite 唯一连接并保持事务，RTP、定时扫描与合法租约续约仍成功。代码中媒体/扫描/控制门禁没有数据库调用；没有把旧版“350 查询/秒”的估算当作实测。新基准和阻断数据库连接测试分别验证内存判定成本与依赖隔离。
4. `Hub.authMu` 排序认证变更与 WS 注册；慢哈希/SQL 不持媒体锁。替换、注销、停用、重置密码、踢出均先关闭旧 peer、回收话权后写 SQL；真实说话方和听众两角色分别测试，随后 128 个并发旧回调不能再转发。20 次并发登录最终仅一 token 有效；旧 token 不会在撤销后注册，旧 socket 的 close 不会删除新 socket。会话到期 HTTP 为 SESSION_EXPIRED，活动 WS 为 EXPIRED/4001。
5. 单个 Floor 严格匹配 connection/request/lease。20×64 内核并抢每轮只一 grant，1000 次 cancel/grant 竞态最终无话权，20 轮真实 WS 并抢只有一人成功且败方控制不伤胜方。普通 ping 不续话权；2500ms 到期、无听众、失前台、断线均回收。60s 由单调时钟 deadline 的确定性边界测试验证，未以真实等待 60s/弱网试验代替。
6. 最终每听众独立无缓冲 worker，忙时丢当前包，无应用补发队列。写前重查双方资格和指定 lease；写持 Floor 读门闩，不持 Hub 全局锁。release/revoke 用写门闩等待已准入写结束，所以旧任务不能跨新租约。TCP 写截止 25ms、超时关闭连接；受控慢 net.Conn 测试中快听众 10/10、慢听众 busy=5/errors=5、release 约 25–26ms，释放后零旧租约写。Go 调度/内核非硬实时，真实拥塞网络仍待测。

统计每 5 秒在媒体路径外输出；`forwarded` 是本进程按接收者成功 WriteRTP 的总和，单源发两人计 2；`dropped` 是源门禁拒绝，不能解释所有接收损失。每连接有加入/ready 时点、RTC 转换、上行读取/预过滤、源拒绝原因、接收跳过、eligible/dispatched/busy 与写成功/失败。它们不证明对端收到/听见；比较相同连接的窗口增量，允许瞬时处理中包。新代码应通过 `Hub.MediaStats()` 读取快照，不直接读内部累计字段。

## 发现并修复的问题

- `SetICETimeouts(2s,4s,1s)` 过于激进，生产恢复 Pion 默认，独立话权租约仍为 2500ms。初始“客户端设 3s keepalive”的负对照在最终 race 下未稳定复现，因为任务循环/相位允许更早的 STUN；保留这次失败记录，改为明确在独立 UDP WriteTo 层黑洞 3.5s，并断言拦包及 WS 心跳。该版本 3 组 race 与最终全套通过，未跳过负对照。Android 原现场现象仍需主会话复测，不能将受控试验写成真机因果结论。
- 测试客户端在 NO_LISTENERS/NOT_FOREGROUND 后仍保留旧 lease 用于 heartbeat，race 下收到合法 STALE_LEASE；测试还可能用任意 listening=true 匹配旧快照。现撤销即退休准确 request/lease，心跳快照/写与退休排序，显式 release 先本地退休；已在途 ping 的迟到错误只按已退休 request 精确关联并计数，当前/未知 request 和其他错误仍失败。恢复收听精确等待 Bob false→true 新快照；目标用例 10 次 race 通过，服务端校验未弱化。
- 初版在 Hub 锁中顺序 WriteRTP，且 TCP 有 4MB 缓冲；中间 100ms 写截止版本仍可能逐听众累加。最终改为独立即时 worker、无 TCP 应用写缓冲、25ms 写截止和写/撤销门闩，增加慢听众隔离及跨 lease 回归。
- 修正协议审计差异：所有对外字段 snake_case，管理 disabled 与内部 Enabled 反向映射已测两值；PUBLIC_URL 去尾斜线并验证安全路径；秘密文件精确 0600；过期 HTTP 明确 SESSION_EXPIRED；取消墓碑允许 4096 个不同 ID，在第 4097 个新 ID 才标记超限，不提前淘汰。

## 未验证与运行局限

- 本 worker 未使用 Docker 引擎：未实建镜像、运行 UID10001 的现有卷/只读根权限或容器 SIGTERM。静态 Linux 构建已通过；镜像预建 /data 0700 归 10001，实际 bind mount 需操作者预设。
- 本 worker 未运行真实公网 Nginx/TLS/WSS、9443 前缀反代或主会话 overlay/tools。已用真实 HTTP 测试前缀 Location/Cookie/Origin、相对网页 URL；端到端反代仍由主会话验证。
- Pion 测试转发合法 Opus 静音 RTP，证明包路径和权限；不证明实际可听、无麦克风采集、端到端 ≤500ms、30 分钟锁屏、电话/耳机和跨运营商表现。模拟器/真机结果归主会话，不纳入此 worker 通过结论。
- 无 TURN。ICE-TCP 不是 HTTPS；TCP 传输层的重传/在途包不能被服务端撤回，客户端需低延迟播放和保守租约截止。没有应用录音、补发或 NACK 缓存。
- 反代后登录 IP 额度可能全家共享，账号额度仍独立；目前不信任任意 forwarded 头。若需要按真实 IP 分流，应先约定可信代理 CIDR 与强制覆盖头，不默认开启。
- 测试关闭阶段偶见 Pion `closed pipe` 日志，不含秘密/音频；最终断言和 race 全部通过，正常接收窗口 WriteRTP 错误 0。
