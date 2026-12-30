# Smart Talkie 共享协议与部署契约 v1

本文件是 Android、Go 服务端和部署实现的共同接口，优先于旧计划中的 Caddy、443 和无前缀公网示例。本文中的命令是实现必须提供的目标接口；文末检查记录区分了文档检查与实际联调。所有时间均为毫秒，JSON 为 UTF-8，协议版本 `v=1`。没有公共注册、消息历史或录音功能。

## 1. 地址、端口与前缀（已定稿）

| 用途 | 外部正式地址 | 后端收到的路径 / 监听 |
|---|---|---|
| 健康检查 | `https://<host>:9443/talkie/healthz` | `GET /healthz` |
| 用户登录 | `https://<host>:9443/talkie/api/login` | `POST /api/login` |
| 用户注销 | `https://<host>:9443/talkie/api/logout` | `POST /api/logout` |
| 控制信令 | `wss://<host>:9443/talkie/ws` | `GET /ws`，WebSocket Upgrade |
| 管理页面 | `https://<host>:9443/talkie/admin/` | `/admin/` |
| 管理 API | `https://<host>:9443/talkie/admin/api/...` | `/admin/api/...` |
| WebRTC 媒体 | 公网地址的 UDP `7882`、TCP `7881` | 同端口直接映射，不能经过 HTTP 反代 |
| 本地调试 HTTP / WS | `http://127.0.0.1:17880/`、`http://10.0.2.2:17880/` | 无 `/talkie/` 前缀 |

Nginx 保留外部 `:9443`，以带尾斜线的 `proxy_pass http://127.0.0.1:17880/;` 去掉 `/talkie/`。`/talkie` 必须 308 重定向至 `/talkie/`，保留端口；禁止在客户端和服务端重复添加或剥离前缀。后端不注册 `/talkie/*`。服务器的 HTTP 宿主端口仅绑定 `127.0.0.1:17880`，不能绑定公网。容器内部可以监听 `0.0.0.0:8080`，Compose 只发布 `127.0.0.1:17880:8080`。

Android 接收完整 base URL，保留端口和路径，先去尾斜线再加一个 `/`，将 `api/login`、`ws` 作为相对路径拼接。服务端 `TALKIE_PUBLIC_URL` 配置去尾斜线，例如 `https://<host>:9443/talkie`。正式版只允许 HTTPS/WSS；调试版仅为 `127.0.0.1` 和 `10.0.2.2` 开明文例外，禁止全局明文开关。本地通过 `adb reverse` 或模拟器宿主别名调试时无前缀。

管理页不得写死 `/admin/`、`/admin/api/` 或根 `/`：页面资源与请求使用相对路径或服务端注入的已验证 `public_base_path`。`/admin` 重定向至外部 base path 下的 `admin/`。例如正式登录页的 action 是 `/talkie/admin/api/login`，本地为 `/admin/api/login`。只信任由受控反代提供的 Forwarded 头，客户端不能用任意 `X-Forwarded-Prefix` 改写路径或产生外站重定向。

## 2. 运行配置、持久化与目标命令

本机集成检查会使用 `17880`、`7881`、`7882` 和 `9443`。模拟器与反代脚本应分开运行，Go 测试使用动态回环端口以避免冲突。

从仓库根目录执行 `mkdir -p bin && (cd server && go build -o ../bin/talkie-server ./cmd/talkie)`。以下示例假设可执行文件位于 `./bin/talkie-server`。配置通过环境变量传入。

| 环境变量 | 默认 / 示例 | 约束 |
|---|---|---|
| `TALKIE_HTTP_ADDR` | `127.0.0.1:17880` | 本地直接启动；容器设置 `0.0.0.0:8080` |
| `TALKIE_PUBLIC_URL` | 本地显式 `http://127.0.0.1:17880` | 正式 `https://<host>:9443/talkie`；规范化去尾斜线，不带 query 或 fragment |
| `TALKIE_ALLOW_HTTP` | `false` | 本地显式 `true` 才允许上述调试明文地址；不跳过认证或 TOTP |
| `TALKIE_SESSION_TTL_SECONDS` | `2592000`（30天） | 可选整数 `1..2592000`，范围外或非整数启动失败；仅调整成员token期限，不改变管理员8小时或话权租约 |
| `TALKIE_DB_PATH` | `data/talkie.db` | SQLite；容器 `/data/talkie.db` |
| `TALKIE_ICE_IPS` | 无 | 逗号分隔的可达 IP literal；双模拟器调试填 `10.0.2.2`，正式填实际公网 IP |
| `TALKIE_UDP_ADDR` | `127.0.0.1:7882` | 本地固定 UDP mux；容器 `0.0.0.0:7882` |
| `TALKIE_TCP_ADDR` | `127.0.0.1:7881` | 本地固定 ICE-TCP mux；容器 `0.0.0.0:7881`，passive candidate |

目录 `/data` 必须为可写持久卷，保存数据库、SQLite WAL/SHM 和必要审计；备份须包含一致性数据库快照。`server/Dockerfile` 的构建上下文为 `server/`，目标非 root UID/GID 为 `10001:10001`，镜像预建 `/data` 并授权该用户；挂载已有目录或卷时也必须对 UID 10001 可写，不能用 root 运行来掩盖权限错误。支持只读根文件系统及可写临时 `/tmp`，SIGTERM 最多 15 秒内结束话权并关闭数据库。账号、密码哈希、会话撤销、管理员 TOTP 配置和必要管理审计持久化；在线连接、话权、音频帧和取消请求墓碑只在内存。重启后频道空闲，所有客户端重新握手，永不恢复发言。

用户 token 最长 30 天；管理员会话最多 8 小时。日志禁止 token、密码、TOTP seed/code、完整 SDP 和音频内容。基址来自固定可信的 `TALKIE_PUBLIC_URL`，生成网页、重定向和 Cookie 时不依赖客户端 forwarded 头。旧稿 `TALKIE_PUBLIC_BASE_URL`、`TALKIE_PUBLIC_IP`、分离 ICE port 变量和 `TALKIE_DEV_MODE` 不属于本契约；部署方须按以上 Go 变量修订，不能假设自动别名映射。

账号密码采用 Argon2id 哈希并生成独立随机盐；用户 token 随机生成，仅保存摘要，不能从数据库恢复明文。初始化与管理操作不得在日志、命令行参数或响应中回显秘密。创建后的成员 ID 稳定且与用户名不同。

```sh
# 此 Mac 的开发环境，其他机器按根目录 README 配置。
source "$HOME/.local/share/smart-talkie/env.sh"

# 操作者本地创建隔离数据和秘密；下面命令只在实际验收时执行。
umask 077
mkdir -p /tmp/smart-talkie-local/secrets /tmp/smart-talkie-local/data
python3 -c 'import secrets,pathlib,base64; p=pathlib.Path("/tmp/smart-talkie-local/secrets"); [(p/n).write_text(secrets.token_urlsafe(24)+"\n") for n in ("admin.password","alice.password","bob.password")]; (p/"admin.totp").write_text(base64.b32encode(secrets.token_bytes(20)).decode()+"\n")'
export TALKIE_ALLOW_HTTP=true
export TALKIE_HTTP_ADDR=127.0.0.1:17880
export TALKIE_PUBLIC_URL=http://127.0.0.1:17880
export TALKIE_DB_PATH=/tmp/smart-talkie-local/data/talkie.db
export TALKIE_UDP_ADDR=127.0.0.1:7882
export TALKIE_TCP_ADDR=127.0.0.1:7881
# 仅限本机 Android 模拟器。
export TALKIE_ICE_IPS=10.0.2.2
./bin/talkie-server init-admin --username admin --password-file /tmp/smart-talkie-local/secrets/admin.password --totp-secret-file /tmp/smart-talkie-local/secrets/admin.totp
./bin/talkie-server create-user --username alice --display-name 妈妈 --password-file /tmp/smart-talkie-local/secrets/alice.password
./bin/talkie-server create-user --username bob --display-name 爸爸 --password-file /tmp/smart-talkie-local/secrets/bob.password
./bin/talkie-server serve
```

`init-admin` 只允许数据库没有管理员时成功；重复运行返回非零且不覆盖。`create-user` 重名返回非零且不覆盖。命令从文件读取秘密，仅输出创建结果与非秘密 ID；文件必须仅属主可读写（0600），缺失、宽松权限或空值时失败。`serve` 不自动创建默认账户，不存在硬编码测试密码；测试密码来自以上文件，测试后删除隔离数据。为浏览器登录，将本地 TOTP seed 手工导入验证器；不要提交 seed 或 otpauth URI。管理员初始化以持久化 CLI 为准，不使用 `TALKIE_ADMIN_PASSWORD` 或 `TALKIE_ADMIN_TOTP_SECRET` 在每次启动时覆盖账号；最初源码快照中的环境变量入口和固定测试身份需由 Go 方移除或隔离，不能据此宣称 CLI 已实现。

正式部署配置示意（仅作为契约，不执行部署）：

```yaml
services:
  talkie:
    image: smart-talkie:local
    restart: unless-stopped
    environment:
      TALKIE_HTTP_ADDR: 0.0.0.0:8080
      TALKIE_PUBLIC_URL: https://YOUR_HOST:9443/talkie
      TALKIE_ALLOW_HTTP: "false"
      TALKIE_DB_PATH: /data/talkie.db
      TALKIE_ICE_IPS: YOUR_REACHABLE_PUBLIC_IPV4
      TALKIE_UDP_ADDR: 0.0.0.0:7882
      TALKIE_TCP_ADDR: 0.0.0.0:7881
    ports:
      - "127.0.0.1:17880:8080/tcp"
      - "7882:7882/udp"
      - "7881:7881/tcp"
    volumes:
      - talkie-data:/data
volumes:
  talkie-data: {}
```

Nginx 示例：`map` 放在 `http` 上下文，`server` 也放在 `http` 中。真实证书由现有 Nginx 管理，部署片段见 [deploy/nginx](../../deploy/nginx/)。

```nginx
map $http_upgrade $talkie_connection_upgrade {
    default upgrade;
    '' close;
}
server {
    listen 9443 ssl;
    server_name YOUR_HOST;
    ssl_certificate /run/secrets/talkie-fullchain.pem;
    ssl_certificate_key /run/secrets/talkie-key.pem;
    location = /talkie { return 308 https://$host:9443/talkie/; }
    location /talkie/ {
        proxy_pass http://127.0.0.1:17880/;
        proxy_http_version 1.1;
        proxy_set_header Host $http_host;
        proxy_set_header X-Forwarded-Proto https;
        proxy_set_header X-Forwarded-Host $http_host;
        proxy_set_header X-Forwarded-Prefix /talkie;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection $talkie_connection_upgrade;
        proxy_read_timeout 75s;
        proxy_send_timeout 75s;
        proxy_buffering off;
        client_max_body_size 128k;
    }
}
```

媒体 UDP/TCP 与 HTTPS 端口独立；不经过 `/talkie/`、FRP HTTP 隧道或 `adb reverse`。无 TURN；仅允许 HTTPS 出站的网络可能只能登录而不能语音。不得将 ICE-TCP 与普通 HTTPS/TLS TCP 混淆。

## 3. HTTP、鉴权、管理页与单机登录

所有成功 JSON 为 `application/json`，除健康外加 `Cache-Control: no-store`。时间戳为 Unix epoch 毫秒。HTTP 错误统一为：

```json
{"error":{"code":"INVALID_CREDENTIALS","message":"用户名或密码错误"}}
```

| 方法 / 后端路径 | 请求 | 成功响应 / 权限 |
|---|---|---|
| `GET /healthz` | 无 | `200 {"status":"ok","protocol_version":1}`；未就绪为 503，不泄露配置 |
| `POST /api/login` | `{"username":"alice","password":"<local-password>","device_id":"<installation-uuid>"}` | `200 {"token":"<opaque>","expires_at_ms":1800000000000,"user":{"id":"u_alice","username":"alice","display_name":"妈妈"}}` |
| `POST /api/logout` | `Authorization: Bearer <token>`，空 body | `204`；撤销该会话并断开关联 WS |
| `GET /api/me` | Bearer | `200 {"user":{"id":"u_alice","username":"alice","display_name":"妈妈"},"expires_at_ms":1800000000000}` |
| `GET /ws` | Bearer header，子协议 `talkie.v1` | 101 后才允许发送信令；不在 query 放 token |
| `GET /admin/` | 管理员 cookie | HTML；未登录显示独立管理员登录页 |
| `POST /admin/api/login` | `{"username":"admin","password":"<secret>","totp":"123456"}` | `200 {"csrf_token":"<opaque>"}` 并设置管理员 session cookie |
| `POST /admin/api/logout` | cookie + CSRF | `204`，清除管理员 session |
| `GET /admin/api/session` | cookie | `200 {"username":"admin","csrf_token":"<opaque>"}`，用于页面刷新恢复 |
| `GET /admin/api/users` | cookie | `200 {"users":[{"id":"u_alice","username":"alice","display_name":"妈妈","disabled":false,"online":false}],"floor":null}` |
| `POST /admin/api/users` | cookie + CSRF；`{"username":"carol","display_name":"小明","password":"<secret>"}` | `201 {"user":{"id":"u_carol","username":"carol","display_name":"小明","disabled":false,"online":false}}` |
| `PATCH /admin/api/users/{id}` | cookie + CSRF；`{"display_name":"小明","disabled":true}`，均可单独出现 | `200 {"user":{...}}`；停用立即撤销会话、断开 WS、回收话权 |
| `POST /admin/api/users/{id}/reset-password` | cookie + CSRF；`{"password":"<secret>"}` | `204`；撤销全部该成员会话 |
| `POST /admin/api/users/{id}/kick` | cookie + CSRF，空 body | `204`；撤销会话，但成员可重新登录 |

以上表格 `{...}` 仅表示返回完整 user 对象的文字缩写，不是可发送 JSON。用户 token 不可访问 `/admin/api/*`，管理员 cookie 不可用于用户 WS。管理员密码独立于成员账号，必须同时校验 TOTP；管理员会话最多 8 小时，注销立即撤销。TOTP 使用 30 秒步长、6 位码、允许相邻一个时间窗；已接受的码在其时间窗内不可重放。

管理员 cookie 名为 `talkie_admin`，设置 `HttpOnly; SameSite=Strict`，正式环境必须 `Secure`，`Path=/talkie/admin/`；无前缀本地调试 Path 为 `/admin/` 且允许非 Secure。写操作必须校验 `Origin` 与配置 base URL 的 origin 一致，并校验 `X-CSRF-Token`；页面刷新从 session endpoint 获取 CSRF，不能在 URL 中传递秘密。不得启用通配 CORS。WS 若携带 Origin，必须匹配配置 origin；原生 Android 无 Origin 时用 Bearer 验证。

用户名 3～32 位 ASCII 字母、数字、下划线或连字符，区分大小写；显示名称 1～32 个 Unicode 字符，密码 12～128 字节。无公共注册接口。登录统一返回 `INVALID_CREDENTIALS`，不区分不存在、密码错误或停用。同账号登录与旧会话撤销必须为原子操作：**每次成功用户登录（即使 device_id 相同）都撤销旧 token，关闭旧 WS 并回收旧话权**。device_id 是稳定安装 UUID，用于辨认设备，不作认证凭据。同一 token 新建 WS 会替换旧 WS，不能使旧连接的迟到 close 撤销新连接。

限速的确定范围：成员登录与管理员登录以 `user` / `admin` 分开计数，各自同时检查两个独立键：`kind:ip:<RemoteAddr的IP>` 与 `kind:user:<username>`。账号额度跨IP累计，IP额度跨账号累计，任一键达到5次失败后，后续尝试返回 `429 RATE_LIMITED`、`Retry-After: 60`；第五次失败本身仍可返回401。每个键按其首个失败起的一分钟窗口过期，不是滚动每60秒精确回看；并发请求不能据此宣称严格只执行五次密码校验。成功不立即清空已累计失败。

IP仅取后端连接的 `RemoteAddr`，不信任 `Forwarded`、`X-Forwarded-For` 或 `X-Real-IP`。因此经同一个本机Nginx代理、使用相同后端来源IP的家人**共享该IP的5次失败/分钟额度**，同时仍有各账号独立额度；管理员和成员的IP额度彼此分离。此策略刻意保留保守的代理共享范围，不能声称按每个真实公网客户端IP独立限流，也不能靠伪造转发头获得新额度。

成员token已经过期且数据库仍有对应有效账号会话记录时，`GET /api/me`、`POST /api/logout` 和合法WS Upgrade请求的鉴权返回 `401 SESSION_EXPIRED`，JSON仍为统一error对象。无效、已撤销、停用后或被新登录替换而不存在的token返回 `401 UNAUTHORIZED`，不会反推其旧到期时间。过期记录目前保留以支持区分；不将已删除token继续称为可识别的过期会话。活跃WS到期尽力发送 `session_revoked` / `reason=EXPIRED`，随后close4001；客户端停止重连并清除token。关闭/心跳失联可能先发生，不能要求已断开的连接必然收到最后一帧。

| HTTP 状态 | code | 含义 |
|---|---|---|
| 400 | `BAD_REQUEST` | 请求格式、字段或长度错误 |
| 401 | `INVALID_CREDENTIALS` / `UNAUTHORIZED` / `SESSION_EXPIRED` | 登录失败 / token 无效 / 过期 |
| 403 | `FORBIDDEN` / `CSRF_INVALID` | 权限或 Origin/CSRF 不合法 |
| 404 | `NOT_FOUND` | 路由或成员不存在 |
| 409 | `USERNAME_EXISTS` / `ADMIN_EXISTS` | 创建冲突 |
| 429 | `RATE_LIMITED` | 携带 `Retry-After` |
| 503 | `NOT_READY` | 服务或持久化不可用 |

## 4. WebSocket 信令

一条文本帧一个 JSON 对象，最大 128 KiB，禁用二进制音频帧。公共字段 `v`、`type` 必填；`request_id` 仅关联一次按键手势，UUID，每次按下生成新值，不跨连接复用。未知 `type` 或缺必填字段返回 `error`，未知可选字段忽略。WS 验证成功后服务端第一条必须是 `welcome`；它总是完整快照，不能依赖断线前状态。`connection_id` 仅用于日志与当前连接识别，服务端必须按实际 socket 绑定身份，不能相信客户端自报身份。

```json
{"v":1,"type":"welcome","connection_id":"c_01","self_id":"u_alice","server_time_ms":1800000000000,"heartbeat_interval_ms":1000,"heartbeat_timeout_ms":2500,"max_talk_ms":60000,"state_version":1,"members":[{"id":"u_alice","display_name":"妈妈","listening":false,"rtc_ready":false},{"id":"u_bob","display_name":"爸爸","listening":true,"rtc_ready":true}],"floor":null}
```

`members` 只含当前有效在线 WS；`listening` 为用户启用收听，`rtc_ready` 为服务端确认 WebRTC 已连通且客户端报告音频可接收。可用听众必须两者均真且不是自己，心跳有效。后台收听仍为有效听众，foreground 只约束发言者。

Android 0.2.0 的 `foreground` 表示当前可交互的发言资格。应用内需界面处于前台且有窗口焦点。离开应用后，只有亮屏、解锁、悬浮按钮实际可见且用户主动按住时，才能临时获得资格。申请前先发 `client_state.foreground=true`，取消或停采释放后撤回临时资格。普通后台、锁屏、仅显示悬浮按钮、拖动及重连均不能获得资格。详见[悬浮交互与 v1 时序](OVERLAY_V1.md)。

客户端 → 服务端：

```json
{"v":1,"type":"client_state","listening":true,"foreground":true,"audio_ready":true}
```

```json
{"v":1,"type":"ping","seq":1}
```

```json
{"v":1,"type":"floor_request","request_id":"d17e4495-6ec3-4d64-8c65-99ec1ec73a01"}
```

```json
{"v":1,"type":"floor_cancel","request_id":"d17e4495-6ec3-4d64-8c65-99ec1ec73a01"}
```

```json
{"v":1,"type":"ping","seq":2,"request_id":"d17e4495-6ec3-4d64-8c65-99ec1ec73a01","lease_id":"l_01"}
```

```json
{"v":1,"type":"floor_release","request_id":"d17e4495-6ec3-4d64-8c65-99ec1ec73a01","lease_id":"l_01"}
```

`client_state` 在初始连接、开始/停止收听、前后台切换、音频中断、RTC ready 变化时发送。停止收听或失去前台的发言者必须先本地停止麦克风并释放；服务端也强制回收。音频中断时 `audio_ready=false`，恢复后只恢复收听。`ping` 每秒发送，必须短于 2500ms 租约有效期；2500ms 是租约长度，不是续约发送间隔。仅附带当前有效的 request_id + lease_id 才能续约话权，普通 ping 仅续连接活性。服务器不能用 TCP 仍连接或其他消息替代持有人续约。

服务端 → 客户端：

```json
{"v":1,"type":"pong","seq":2,"server_time_ms":1800000000100,"lease_id":"l_01","lease_expires_at_ms":1800000002600}
```

```json
{"v":1,"type":"floor_granted","request_id":"d17e4495-6ec3-4d64-8c65-99ec1ec73a01","lease_id":"l_01","holder_id":"u_alice","granted_at_ms":1800000000100,"lease_expires_at_ms":1800000002600,"talk_deadline_ms":1800000060100,"state_version":2}
```

```json
{"v":1,"type":"floor_denied","request_id":"d17e4495-6ec3-4d64-8c65-99ec1ec73a02","code":"BUSY","holder_id":"u_alice"}
```

```json
{"v":1,"type":"floor_cancelled","request_id":"d17e4495-6ec3-4d64-8c65-99ec1ec73a01"}
```

```json
{"v":1,"type":"floor_revoked","request_id":"d17e4495-6ec3-4d64-8c65-99ec1ec73a01","lease_id":"l_01","reason":"RELEASED","state_version":3}
```

```json
{"v":1,"type":"state","state_version":3,"server_time_ms":1800000001000,"members":[{"id":"u_alice","display_name":"妈妈","listening":true,"rtc_ready":true},{"id":"u_bob","display_name":"爸爸","listening":true,"rtc_ready":true}],"floor":null}
```

```json
{"v":1,"type":"error","code":"BAD_MESSAGE","message":"信令格式错误"}
```

```json
{"v":1,"type":"session_revoked","reason":"REPLACED"}
```

每次成员或话权变化都广播完整 `state`，同一进程 `state_version` 严格递增，加入、离开、收听变化也递增。非空 `floor` 为 `{"holder_id":"u_alice","request_id":"...","lease_id":"l_01","granted_at_ms":1800000000100,"lease_expires_at_ms":1800000002600,"talk_deadline_ms":1800000060100}`。收到新连接的 welcome 后重置版本基线，不能拿重连前版本比较；同连接忽略旧 state。状态广播仅展示状态，**从 state 看见自己是 holder 也不能开麦**。

`floor_denied.code`：`BUSY`、`NO_LISTENERS`、`NOT_READY`、`NOT_FOREGROUND`、`CANCELLED`、`RATE_LIMITED`。不排队、不预占；失败必须松开再按才能重试。普通 `error.code`：`BAD_MESSAGE`、`UNSUPPORTED_VERSION`、`STALE_LEASE`、`RTC_NEGOTIATION_FAILED`、`RATE_LIMITED`、`INTERNAL`。在错误能关联到请求时附 `request_id`，不得回传原始凭据。无效 lease 不能释放别人的话权。

`floor_revoked.reason`：`RELEASED`、`CANCELLED`、`LEASE_EXPIRED`、`MAX_DURATION`、`DISCONNECTED`、`NO_LISTENERS`、`NOT_FOREGROUND`、`AUDIO_INTERRUPTED`、`SESSION_REVOKED`。本地关闭麦克风不等待任何服务端确认。重复 cancel/release 安全、幂等；服务器对已取消请求重发 cancelled，对已结束租约的 release 可忽略，不能生成新授权。

成功注销、被新登录替换、停用、改密和管理员踢出，先尽力发 `session_revoked` 再 close 4001；reason 分别 `LOGOUT`、`REPLACED`、`DISABLED`、`PASSWORD_RESET`、`KICKED`，过期为 `EXPIRED`。客户端清除 token，停止自动重连并回登录页。WS 协议不兼容 close 4002；心跳超时 close 4003；超大消息 close 1009。未完成 Upgrade 的认证错误使用 HTTP 401/403。

## 5. 话权状态机与安全边界

客户端状态：`OFFLINE → CONNECTING → LISTENING → REQUESTING → TRANSMITTING`；`BUSY` 是 LISTENING 的展示子状态。仅在连接有效、前台、RTC ready、用户开启收听、有其他有效听众且按键仍按住时才申请。

1. 按下生成新的 request_id，进入 REQUESTING，**尚不采集麦克风**。服务端单个串行仲裁器按到达顺序处理，频道空闲且条件满足才创建唯一 lease_id。抢占与排队均不允许。
2. 获得 `floor_granted` 时，客户端必须同时校验当前 connection、当前 request_id、按键仍按住、前台、音频 ready、租约未过期。然后振动确认，再开始麦克风采集并发送。只是禁用 audio track 但仍录制不满足“无麦克风采集”。
3. 授权前松开：立即清除本地待开麦状态并发 floor_cancel。服务端按 `(connection, request_id)` 记录取消墓碑至 socket 结束，先到的 cancel 也能取消后到的同 ID request。为防无限内存，每连接最多 4096 个手势 ID，超过时断开并要求重连；不得过早淘汰墓碑导致旧请求重新获准。
4. 若授权与 cancel 交叉：服务端回收该请求已生成的租约；客户端对迟到 grant 永远不开麦，并发送该 grant 的 floor_release。cancel 不能误伤同账号其他连接或其他请求。已获 grant 的重复 request 只能重发原 grant，不得延长 deadline 或生成第二个 lease。
5. 发言中每秒 ping 带该 request_id/lease_id，续约为 `min(server_now+2500, talk_deadline)`；服务器最多每 100ms 检查一次，因此最后有效续约后最多 2600ms 回收。60 秒上限从最初 grant 开始不可续长，客户端最后 5 秒倒计时，本地也在 deadline 强制关麦。
6. 松手首先停止本地采集，随后 release；服务端验证 socket、账号、request 和 lease 后回收并广播。每个到达媒体 RTP 包转发前都检查当下租约、连接、持有人和 deadline，不能只在 track 建立时检查。迟到媒体不得缓存补播。
7. 持有人 WS close、被踢、前台离开或音频不可用立即回收；半开连接由上述租约回收，不能等 TCP 超时。所有其他有效听众消失时立即回收并通知 NO_LISTENERS。
8. 网络异常、服务器重启、RTC failed/closed 时客户端立即关麦并离开 TRANSMITTING；普通断网按 0.5、1、2、4、8 秒（±20% jitter，上限 8 秒）重连。重连先校验原 token、建新 WS、新 PeerConnection，等 welcome 和 RTC ready；恢复收听，**不得恢复按键、request、lease 或自动发言**。必须松开再按。认证撤销不重试。

客户端用单调时钟管理本地倒计时；根据 welcome/pong 的 server_time 换算 epoch deadline，并采取保守剩余时长。服务器用单调时钟作最终裁决。过期 pong、grant 或旧 socket 回调不能延长当前话权。客户端在最近一次有效租约确认已过期时自行关麦；服务端另行负责最终互斥。

## 6. WebRTC SDP、ICE 与音轨

每条有效 WS 对应一个独立 PeerConnection。**Android 发起 offer，服务器回复 answer**；首版不做服务器 offer、glare、ICE restart 或媒体重协商，ICE 失败就重建 WS/PC。调用 createOffer 前，客户端添加一条 audio sendrecv transceiver；无视频、无 data channel。预建音频路径，但录音设备只在有效授权后启动。若 WebRTC 工厂默认立即启动录音，客户端必须使用可控 AudioDeviceModule/录音入口来确保授权前和松手后无采集。

```json
{"v":1,"type":"rtc_offer","sdp":"v=0\r\n...actual createOffer SDP...\r\n"}
```

```json
{"v":1,"type":"rtc_answer","sdp":"v=0\r\n...actual server answer SDP...\r\n"}
```

```json
{"v":1,"type":"rtc_ice","candidate":"candidate:1 1 udp 2130706431 10.0.2.2 7882 typ host","sdp_mid":"0","sdp_mline_index":0}
```

```json
{"v":1,"type":"rtc_ice","candidate":null,"sdp_mid":null,"sdp_mline_index":null}
```

SDP 示例是形状占位，必须传入实际 SDP，不能逐字发送省略号。单份 SDP 最大 64 KiB。客户端 setLocalDescription 成功后可以 trickle 发送 ICE；服务器可以收集完整候选后一次回复 answer，也可以 trickle。收到远端 candidate 时如果 remote description 尚未设置则有界缓存（最多 256 条），设置完成后按序 addIceCandidate。`candidate:null` 表示 end-of-candidates；其后不追加该轮候选。所有候选属于当前 socket 的唯一协商，旧 socket 的候选必须丢弃。可在完整 SDP 中携带已经收集的候选；相同候选不能重复添加。

Android使用 `GATHER_ONCE`，每个PC的本地、远端分别持有独立 `IceRound`：描述未就绪前按序缓冲候选及null终止项，ready后有序投递；候选按mid/mline/内容去重，最多256个独立非null候选，重复EOC幂等，EOC之后拒绝该轮新增候选，关闭后不再投递。重连新建轮次，网络变更需要新PC，不延续旧轮。远端null必须传入remoteIce以锁定信令终止边界；不向当前Android native addIceCandidate传浏览器的null或伪造空candidate，完整answer中的候选/结束信息仍由setRemoteDescription处理。这一原生API适配不取消信令EOC约束；native回调顺序与实际可达性仍需运行验证。

Pion使用默认ICE连接/保持超时，已撤销原型中的短 `SetICETimeouts` 覆盖。**ICE超时不等于话权租约**：服务器独立的2500ms话权有效期、1000ms续约、最多100ms检查粒度和60秒发言上限保持不变，不等待Pion判定连接失效才回收话权。

音频用 Opus、48kHz RTP clock、单声道、20ms packetization，初始目标 20kbps；payload type 由实际 SDP 协商，禁止写死 111。默认扬声器，耳机连接切耳机，断开恢复外放。后台仅接收，电话等系统音频中断先关采集再让出话权。服务端 answer 为 audio sendrecv，为每个接收者创建固定的下行 audio track；服务器只转发当前 speaker 的上行音频且不回送给 speaker。不混音，不录音。每接收者的下行 SSRC、RTP sequence 和 timestamp 在切换 speaker 时连续，使用接收者自己的递增映射，不能直接拼接不同发送者的原始序号/时间戳。

UDP `7882` 优先，TCP `7881` 被动候选作为回退；DTLS-SRTP 由 WebRTC 建立，HTTPS 证书不是媒体密钥。正式环境的服务端候选必须发布客户端可达的实际公网 IP；本地双模拟器例外使用 `10.0.2.2` 映射宿主回环。仅填 HTTP 域名、adb reverse 或容器 IP 不能使 ICE 连通；不使用 TURN 的跨网络失败属于明确待验证风险。STUN/TURN 不依赖未经配置的第三方服务；新增中继服务时同步更新协商参数和部署文档。

候选验证：Go 方在隔离 Pion 测试中使用 `TALKIE_ICE_IPS=10.0.2.2` 与回环 UDP/TCP_ADDR，检查 answer SDP 中 UDP host 候选为 `10.0.2.2:7882`，TCP host 候选为 `10.0.2.2:7881` 且 `tcptype passive`，无容器私网地址或随机媒体端口。建立连接后从 getStats 读取 selected/nominated candidate pair，关联 local/remote candidate 的地址、端口与 protocol；Android 只输出脱敏的候选类型/协议/端口和 connected 状态。分别验证 UDP、受控禁用 UDP 后 TCP 的实际媒体包增量。SDP 中存在候选只证明发布正确，不能代替 ICE 已选中或音频可听测试。

## 7. 本地、双模拟器和管理验收

以下为可复现的操作清单，**不是已通过记录**。执行者使用隔离数据库和上面的随机测试身份；本工作只写契约，不启动服务、不占用模拟器、不改 VPS/DNS/FRP，不开公网端口。

1. 构建二进制后按第 2 节初始化并启动。另一个终端执行 `curl --fail --silent http://127.0.0.1:17880/healthz`，应得到 status=ok、protocol_version=1。无 token 访问 `/api/me` 应 401；`/talkie/healthz` 在直连后端应 404。停止再启动使用相同 DB，测试账号仍存在而 floor=null。
2. 浏览器访问 `http://127.0.0.1:17880/admin/`，使用 admin 本地密码文件与验证器当前 TOTP 登录。依次建成员、重复用户名、改名、停用、重置密码和踢出；确认写接口缺 CSRF/Origin 失败，用户 token 不能管理。由管理页面设置的密码不得写入日志。
3. 先用 `python3 tools/emulators.py start` 准备两台模拟器。枚举设备后**每条 adb 命令指定 serial**。对两台分别执行下面的 reverse，客户端调试 base URL 设为 `http://127.0.0.1:17880/`；或者均使用 `http://10.0.2.2:17880/` 无需 reverse。这两个入口均无 `/talkie/`。各自用 alice / bob 登录；ICE 公告为 `TALKIE_ICE_IPS=10.0.2.2`，媒体仍绑定宿主回环，adb reverse 仅代理信令。真机不能使用模拟器专用别名，后续真机测试另用可达媒体地址。

```sh
adb devices
adb -s <SERIAL_A> reverse tcp:17880 tcp:17880
adb -s <SERIAL_B> reverse tcp:17880 tcp:17880
adb -s <SERIAL_A> logcat -v time -s SmartTalkieRTC:I
# 另一个终端，不能把两台混为一份计数日志。
adb -s <SERIAL_B> logcat -v time -s SmartTalkieRTC:I
```

4. Android 的发言控件固定 Compose `testTag("ptt_button")`，在其父语义节点启用 `testTagsAsResourceId = true`，UIAutomator hierarchy 的 resource-id 必须可定位到 `ptt_button`。可用 `adb -s <SERIAL_A> shell uiautomator dump /sdcard/talkie-window.xml` 后 `adb -s <SERIAL_A> shell cat /sdcard/talkie-window.xml` 检查。自动化必须实际保持触摸并最后释放；一次 click 不等价于持续按住。后台或无听众时控件禁用并解释原因。
5. 每台调试版每秒或状态变化输出一行 tag=`SmartTalkieRTC`：`connection=c_01 rtc=connected packetsSent=12 packetsReceived=18`。计数来自当前 PeerConnection getStats 的 audio outbound-rtp / inbound-rtp 的音频 RTP packet 计数（多个同类 stream 求和），不得使用信令包、STUN/DTLS 包或 UI 计数代替。计数在新连接可归零，所以对相同 connection 的两个时间点比较增量；不用原始绝对数判断成功。日志不含 token、密码、完整 SDP、PCM 或 RTP payload。协议状态日志可加 `request_id`、`lease_id` 和 `micCapturing=true/false`，不记录秘密。
6. A 持续按住：只有 A 获 grant 后振动、micCapturing=true，A packetsSent 和 B packetsReceived 增长，B 能听到声音。A 松手立即 micCapturing=false，容忍已发送在途包后两个计数停止新增语音包。B 反向同测。只看到 ICE connected 或计数增加并不证明实际可听，需要人工或系统音频回录确认。
7. 并发按下：只允许一个 grant 和一条音轨通过，另一个 BUSY 且无实际采集；连续重复至少 20 次。抢话立即松手并延迟 grant：不开麦，取消最终使 floor=null；重放旧 grant、release、candidate 不影响下一次发言。测试先 cancel 后 request 与 cancel/grant 交叉的两种顺序。
8. 持续持有超过 60 秒，55 秒出现倒计时，60 秒强制关麦；断开持有人控制连接、停止带 lease 心跳、杀进程分别验证服务器最后一次有效续约后 3 秒内回收。听众全部离线也立即关麦。单机登录替换后旧 token 的 API/WS 均失败，旧 close 不能踢掉新连接。
9. 手动断网、切换网络后只自动恢复收听，必须松开再按才能再发言；确认前台离开不能继续发言。锁屏收听 30 分钟后第一句可听，通知栏停止后收听退出，重启不自动开启；电话音频中断和耳机切换按计划验收。模拟器不能代替真机的这些结果。
10. 前缀模式通过 `python3 tools/check_proxy.py` 创建隔离的本地反代验证：后端仍无前缀，外部 base URL 使用 `https://<local-host>:9443/talkie/`；检查 `/talkie` 重定向端口、health、登录、WSS Upgrade、管理登录/资源/CRUD/退出和 cookie Path。正式版证书必须可信；不以关闭证书验证验收正式版。
11. 分别测 UDP 可用与仅禁用该隔离测试流的 UDP 媒体情形，记录实际 selected candidate pair 是否回退 TCP。禁止为此修改真实 VPS 防火墙或开放新端口；无法隔离时标记未验证。正常网络采集 20 轮按下→grant 和发声→收听延迟，至少 19 轮各 ≤500ms；需要共同时间基准/音频测量，单纯日志时间差不可证明端到端音频延迟。

## 8. 验证依据

- `python3 docs/protocol/check_contract.py` 检查 JSON 示例、信令必备字段、配置及路由。
- `python3 docs/protocol/check_wire_samples.py` 检查字段、类型、话权租约及管理对象的正反例，并核对快照中的13项修正源码标记。快照只代表生成时的源码。
- [实现审阅](IMPLEMENTATION_AUDIT.md) 和[源码快照](source_snapshot.json) 保存了审阅时的静态证据。
- [本地联调记录](../integration.md) 汇总 Go、Nginx 和 Android 模拟器的实测数据。公网与真机检查见[试用清单](../field-test.md)。

变更协议时应同步修改 Android、服务端、示例与测试，明确新旧版本的兼容行为。
