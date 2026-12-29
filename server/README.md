# Smart Talkie Go 服务

Go 1.26.12、Pion WebRTC v4、纯 Go SQLite。共享接口以 [协议](../docs/protocol/README.md) 为准。默认 Go 测试使用临时回环端口，不占用模拟器或 `17880/7881/7882/9443`。

## 构建、随机测试身份与启动

在仓库根目录：

```sh
source "$HOME/.local/share/smart-talkie/env.sh"
cd server
mkdir -p bin
go build -trimpath -o bin/talkie-server ./cmd/talkie
python3 scripts/init-local.py --server bin/talkie-server --dir .local
```

初始化只创建 `admin` 以及 `alice/bob/carol`，每个密码独立随机，TOTP 为 160 位随机 Base32 种子；无默认密码，不打印秘密。`.local` 必须尚不存在，脚本不覆盖身份，也不启动监听。秘密文件权限为精确 `0600`，目录为 `0700`；不要提交、打印或分享它们。将 `.local/secrets/admin.totp` 手工导入验证器即可登录管理页。脚本失败后保留生成材料，排查后选一个新的隔离目录，不通过重复初始化覆盖已有管理员。

```sh
export TALKIE_DB_PATH="$PWD/.local/data/talkie.db"
export TALKIE_HTTP_ADDR=127.0.0.1:17880
export TALKIE_PUBLIC_URL=http://127.0.0.1:17880
export TALKIE_ALLOW_HTTP=true
export TALKIE_UDP_ADDR=127.0.0.1:7882
export TALKIE_TCP_ADDR=127.0.0.1:7881
export TALKIE_ICE_IPS=10.0.2.2
./bin/talkie-server serve
```

上例面向 Android 模拟器，本机已验证 `10.0.2.2` 能访问宿主回环 UDP/TCP。`adb reverse` 只代理 HTTP/WS，不能代理媒体；模拟器 ICE 使用 `10.0.2.2`，宿主 Pion 客户端测试则用真实可达地址/自动回环候选。真机不能用模拟器别名或宿主回环，需要操作者另行配置可达的媒体地址和绑定；本任务没有开放任何公网监听。

信令可用 `http://127.0.0.1:17880/`（搭配 adb reverse）或 `http://10.0.2.2:17880/`，均不带 `/talkie/`。管理浏览器使用配置 `PUBLIC_URL` 对应的同源地址。

```sh
curl --fail --silent http://127.0.0.1:17880/healthz
# {"protocol_version":1,"status":"ok"}
```

单独初始化/新增账号接口（密码和种子只从文件读取）：

```sh
./bin/talkie-server init-admin --username admin --password-file PATH --totp-secret-file PATH
./bin/talkie-server create-user --username alice --display-name 妈妈 --password-file PATH
```

重复管理员或用户名失败且不覆盖。`serve` 不依赖旧 `TALKIE_ADMIN_PASSWORD` / `TALKIE_ADMIN_TOTP_SECRET`，不自动建账号。用户名 3–32 位 ASCII 字母/数字/下划线/连字符，显示名称 1–32 个 Unicode 字符，密码 12–128 字节。

## 配置与容器

| 变量 | 默认 / 说明 |
| --- | --- |
| `TALKIE_HTTP_ADDR` | `127.0.0.1:17880` |
| `TALKIE_DB_PATH` | `data/talkie.db`；容器 `/data/talkie.db` |
| `TALKIE_PUBLIC_URL` | 本地 `http://127.0.0.1:17880`；生产必须显式设置 `https://HOST:9443/talkie` |
| `TALKIE_ALLOW_HTTP` | `false`；设为 `true` 仅允许 `127.0.0.1` / `10.0.2.2` 的调试 HTTP 基址 |
| `TALKIE_UDP_ADDR` | `127.0.0.1:7882`；容器 `0.0.0.0:7882` |
| `TALKIE_TCP_ADDR` | `127.0.0.1:7881`；容器 `0.0.0.0:7881` |
| `TALKIE_ICE_IPS` | 可选逗号分隔 IPv4 列表，用于候选地址替换；不配置第三方 STUN/TURN |
| `TALKIE_SESSION_TTL_SECONDS` | `2592000`，可缩短为 1–2592000 秒；管理员固定最多 8 小时 |

`PUBLIC_URL` 去尾斜线，拒绝 userinfo/query/fragment、路径穿越和歧义路径；不信任请求的任何 Forwarded 头。后端只注册根路径，Nginx 去除外部 `/talkie/`。`/admin` 重定向至 `/talkie/admin/`，网页 `fetch('api/...')` 保持前缀；管理员 cookie 为 `talkie_admin; Path=/talkie/admin/; HttpOnly; SameSite=Strict; Secure`，本地路径 `/admin/`、HTTP 不加 Secure。写接口要求同源 Origin 与 `X-CSRF-Token`。

生产 Compose/Nginx 由 [deploy](../deploy/README.md) 提供。镜像构建上下文必须为 `server/`：

```sh
# 从仓库根目录运行
docker build -t smart-talkie:local server/
```

Dockerfile 使用非 root UID/GID `10001:10001`，预建 `/data` 归该用户、权限 `0700`，容器内部 HTTP 为 `8080`，宿主只能映射 `127.0.0.1:17880:8080`。已有 bind mount 必须由操作者预设正确所有权；镜像不会递归 chown 宿主目录。SQLite 数据库文件 `0600`，WAL/SHM 与数据库持久化。管理员 TOTP 种子保存在数据库，数据库/备份必须受保护；不保存录音、RTP 或历史讲话。停止时结束话权与连接，SIGTERM 执行有限时关闭。

本地已构建 Linux amd64 和 arm64 镜像，非 root 卷、备份恢复及资源用量见[联调记录](../docs/integration.md)。

## 仲裁、撤销与媒体线程

- 一个串行 `Hub` 与一个原子 `Floor`，不排队。取消墓碑按连接/请求保存至断开，上限 4096；重复 grant 不延长时间，旧连接、旧 request/lease 不能释放新话权。
- 每秒携 request/lease 的 ping 才续约，租约 2500ms、单次硬上限 60s，50ms 扫描；普通 ping 只续连接。前台退出、音频中断、所有听众离开和断线主动回收。
- 认证变更与 WS 注册由独立 `authMu` 排序：慢哈希/SQLite 不持媒体锁；撤销先同步退休旧 peer、回收话权，再写数据库。每 peer 缓存会话到期时间；逐包与扫描均不查询 SQLite。`me/logout/WS` 区分 `SESSION_EXPIRED`，活动连接过期发 `EXPIRED` 并 close 4001。
- 每个接收者有独立固定下行轨道和 RTP 时间线。上行逐包检查当前连接、到期、心跳、前台/收听/RTC 与话权；每听众有一个无缓冲即时写 worker，忙时丢当前包，不排队。最终写前再次检查双方资格和**该包所属 lease**。
- 写入时只持话权读门闩，不持 `Hub.mu`；撤销取得写门闩，等待已准入写结束，随后禁止旧包跨租约。ICE-TCP 无应用写缓冲，写截止 25ms，超时关闭该 TCP 连接；各听众并行，不逐人串行累加慢写等待。Go 调度/内核不是硬实时系统，门闩等待仍可能有调度延迟。
- Pion 默认 ICE 超时，不将 2500ms 话权租约复用于 ICE。无 NACK 音频重发缓存。TCP 本身的重传和网络在途包仍可能延迟到达，客户端必须保守截止与低延迟播放；不声称网络中旧包可被撤回。

登录按 `RemoteAddr` 和账号分别限速，5 次失败/分钟后 429。反代到后端后 IP 额度可能由全家共享；按账号额度仍独立。未默认信任 `X-Real-IP` / `X-Forwarded-For`，避免直接伪造绕过。若需真实 IP 分流，需先明确可信代理 CIDR 和强制覆盖头的契约。

## 复现测试

```sh
source "$HOME/.local/share/smart-talkie/env.sh"
cd server
go test ./... -count=1
go test -race -count=1 -v ./... -timeout=240s
go test -race ./internal/talkie -run 'TestWSLeaseExpiryCancelAndListenerLoss|TestRetiredLeaseErrorCorrelation' -count=10 -v -timeout=180s
go test ./internal/talkie -run 'TestWebRTC|TestWS|TestICETimeoutRegression|TestSlowListener|TestTCPStalled|TestAdvertised' -count=1 -v
go vet ./...
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -o bin/talkie-server-linux-amd64 ./cmd/talkie
go test ./internal/talkie -run '^$' -bench 'BenchmarkFloorAuthorize|BenchmarkCachedPacketGateWithFourListeners' -benchtime=100ms -count=1
```

所有网络测试使用 `127.0.0.1:0`，无模拟器、外部服务或真实凭据。Pion 客户端发送合法 Opus 静音帧，实际经过 ICE/DTLS-SRTP 和下行 RTP，不声称是人工可听或延迟验收。覆盖 UDP/TCP、三人互斥、双向轮流、越权包、取消与旧租约、失联和独立续约、两角色/会话撤销、HTTP 管理、前缀安全、TOTP 重放、速率限制、初始化持久化。

`TestICETimeoutRegression` 先建立 full-ICE 客户端，再在独立回环 UDP mux 的 `WriteTo` 层制造 3.5 秒媒体路径黑洞，保留每秒 WS ping、不发 RTP；旧 `2s/4s/1s` 会出现 ready 下跌，默认超时不下跌。测试断言黑洞实际拦截了包、WS 心跳仍有效，避免以保活周期的调度相位作为负对照。该对照证明受控环境的因果，Android/弱网实际行为仍由主会话复测。

`TestWebRTCIdleLateListenerAndNoDatabaseHotPath` 等待 6.5 秒纯收听，再转发；随后占用 SQLite 唯一连接，媒体、扫描和续约继续工作。25 个源包的准确窗口：前 5 包 C 尚未加入；接着 C 收 10；再 C audio_ready=false 跳过 5；恢复后 C 收 5。因此 B 全程收 25、C 收 15、C 未 ready 跳过 5、C 加入前 5，共 25；接收计数与服务端写计数逐端核对。

`TestSlowListenerDoesNotBlockFastListenerOrRelease` 将一个接收者的最终 RTP sink 换成不读取的 `net.Pipe`，运行同一 25ms 截止写封装；快听众走真实 SRTP，验证快听众 10/10、慢听众 busy/error 计数、写入期间 release 与撤销后零写入。它是受控慢 `net.Conn` 测试，不能替代真实拥塞 TCP/移动网络测量。

测试客户端收到收回会立即退休旧租约，心跳快照/写与退休序列化。撤销前已在途 ping 的 `STALE_LEASE` 只按已退休 request 精确分类并计数；当前/未知 request 和其他错误仍失败，专门回归验证不吞错。恢复收听等待精确匹配该成员 false→true 的新快照，不能匹配任意成员的旧状态。

## 脱敏媒体计数

每 5 秒在媒体锁外输出一行 `media_stats` JSON；`Hub.MediaStats()` 返回同样快照，不查询数据库。只含连接 ID、时间、状态与计数，不含身份凭据、完整 SDP 或音频。累计范围为**当前进程**，重启归零；按连接从加入起累计，保留最近 32 个已关闭连接的关闭时快照。

| 字段 | 单位 / 含义 |
| --- | --- |
| `forwarded` | 各接收者 `WriteRTP` 成功次数之和；一源包发两人计 2，不等于对端收到或听见 |
| `dropped` | 入站源门禁拒绝包数，不含预过滤或接收者跳过；详见 `sender_rejected` |
| `rtp_read/invalid_payload/out_of_order` | 已解密的 RTP 读取量与预过滤；不含网络未到达或 SRTP 层拒绝 |
| `sender_admitted/no_recipient` | 获准源包数 / 没有即时派发给任何听众的包数 |
| `receiver_skipped` | 每接收者的未收听、RTC/音频未 ready、过期、心跳及最终写前失效原因 |
| `eligible/dispatched/busy_drops` | 按接收者的候选派发量 / 即时交给 worker 的量 / worker 正忙丢量；无缓存补发 |
| `write_attempts/write_success/write_errors` | 按接收者的实际最终写尝试、成功与失败，均按包计 |
| `joined_at_ms/ready_since_ms/rtc_state/rtc_transitions` | 统计窗口与 ready/RTC 转换；比较同一 connection 的两个时点增量 |

并发瞬时快照可有一个正在处理的包，须等测试静止点或比较窗口，不用一次绝对值判断丢包。`dropped=0` 不能推出每个听众收齐；加入前的包不属于该接收者统计窗口。公网和真机检查另见[试用清单](../docs/field-test.md)。
