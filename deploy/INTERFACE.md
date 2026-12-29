# 服务端部署接口与实现核对

运行配置以实际 `server/internal/talkie/config.go` 为准。一次性 CLI、固定 UID/GID `10001:10001` 和 `/data` 已在隔离 Linux 环境验证，详见[联调记录](../docs/integration.md)。现有 Nginx 使用 TLS `:9443`，保留 80/443。

| 项目 | 部署值 / 约定 |
| --- | --- |
| 构建 | 唯一 `server/Dockerfile`，构建上下文 `server/`；部署目录无 Dockerfile |
| HTTP | 容器 `0.0.0.0:8080`，只发布宿主 `127.0.0.1:17880` |
| 健康 | 无认证 `GET /healthz`，预期 `200 {"status":"ok","protocol_version":1}`；不可泄露配置 |
| 登录 / 注销 | `POST /api/login`、`POST /api/logout` |
| 信令 | `GET /ws` WebSocket Upgrade；连接心跳须短于代理 75 秒超时，话权续约遵守共享协议的 3 秒失联上限 |
| 管理 | `/admin/`、`/admin/api/*`；外部 `/talkie/admin/`，本地 `/admin/` |
| 外部基址 | `https://HOST:9443/talkie`，无尾斜线；WebSocket `wss://HOST:9443/talkie/ws` |
| 数据 | SQLite `/data/talkie.db` 及 WAL/SHM、账号、会话、管理员 TOTP、审计；不保存录音 |
| 用户 | 固定 UID/GID `10001:10001`，镜像预建并拥有 `/data`；非 root、只读根文件系统，可写 `/tmp` |
| 关闭 | SIGTERM 关闭连接及 SQLite，15 秒内退出；必须实际测试 |

## 实际 Go 配置格式

| 变量 | 当前 Go 默认值 / 解析 | Compose 生产值 |
| --- | --- | --- |
| `TALKIE_HTTP_ADDR` | `127.0.0.1:17880`，Go HTTP listen 地址 | `0.0.0.0:8080` |
| `TALKIE_DB_PATH` | `data/talkie.db` | `/data/talkie.db` |
| `TALKIE_PUBLIC_URL` | 默认本地 HTTP 地址；生产必须显式设置 HTTPS；有 Host、无 userinfo/query/fragment，Go 内部归一为一个尾斜线 | 必填 `https://HOST:9443/talkie`，配置不带尾斜线 |
| `TALKIE_ICE_IPS` | 空；逗号分隔 IP 字面量，各项 trim 后 `net.ParseIP` | 必填 VPS 可直达的公网 IPv4，可逗号分隔多个地址 |
| `TALKIE_UDP_ADDR` | `127.0.0.1:7882` | `0.0.0.0:7882` |
| `TALKIE_TCP_ADDR` | `127.0.0.1:7881` | `0.0.0.0:7881` |
| `TALKIE_ALLOW_HTTP` | `strconv.ParseBool`，默认 false，非法布尔值报错；true 只放行允许的本地调试 Host | 固定字符串 `false`，不接受 `.env` 覆盖 |
| `TALKIE_SESSION_TTL_SECONDS` | 2592000（30 天），允许整数 1～2592000 | 不设置，采用服务端默认 |

`TALKIE_IMAGE_TAG` 仅供 Compose 选本机镜像，不传给服务端。生产 `.env` 仅允许该变量、公共 URL 和 ICE 地址；不包含密码或 TOTP seed。初始化改为 [INIT.md](INIT.md) 的 CLI 文件输入，不由 serve 创建默认管理员。

当前只读源码能确认 `TALKIE_ALLOW_HTTP` 的作用是公共 URL 校验：false 要求 HTTPS；true 仅允许已约定的本地调试 Host 使用 HTTP。它不会把 Go HTTP listener 变成 TLS。`http.go` 根据 public URL 的 scheme 设置 Cookie Secure，而非直接读取此开关。后端依然只提供本机代理可达的 HTTP，外部 HTTPS/WSS 由既有 Nginx TLS `:9443` 提供；不能把它理解成可公开暴露 17880。生产 Compose 不包含模拟器地址、HTTP public URL 或明文调试开关。

## 前缀、认证和媒体

Nginx 把 `/talkie/` 去掉再转发：`/talkie/admin/` 到 `/admin/`，`/talkie/ws` 到 `/ws`。服务端路由仍在根路径，不能重复挂前缀。管理页应使用相对 URL 或基于已验证 public URL 的路径；`/admin` 重定向、表单、fetch、资源、退出和 Cookie 均须实测。管理员 Cookie 预期 `Secure; HttpOnly; SameSite=Strict; Path=/talkie/admin/`，本地为 `/admin/`，不能双重前缀。Nginx 的 Location 修正无法修复 HTML/JS 写死的根路径。

代理覆盖 forwarded headers，但服务端以固定配置的 public URL 为信任依据，不能由客户端任意指定前缀。WebSocket 有 Origin 时必须与 `https://HOST:9443` 同源；原生 Android 无 Origin 时仍须正确 Bearer 认证。管理员 TOTP、CSRF、会话持久化和初始化不覆盖已有账号均需服务端验证。

实际 `media.go` 使用 `udp4` / `tcp4` 监听指定地址、UDP/TCP mux、ICE Lite，并以 `SetNAT1To1IPs(..., host)` 替换候选 IP。媒体候选与部署预检均使用 IPv4。Nginx 不转发媒体，公网 UDP `7882` / TCP `7881` 与容器监听同号直通；候选地址、Docker 映射、主机规则和 NAT 必须一致。无 TURN，只有 HTTPS 出站的网络可能无法通话。

## 确认范围

配置和媒体语义依据 Go 源码只读核对。交付前出现的 `http.go` 已静态确认 GET `/healthz` 检查 DB 后返回 status=ok/protocol_version=1、`/admin` 308 至基址下的 admin/、Cookie Path 为基址路径加 `/admin/`，Secure 由 HTTPS scheme 决定，且 HttpOnly/SameSite Strict；API 请求正文上限 128 KiB，代理已对齐。本机 HTTP/WSS、认证、前缀及 CLI 初始化验证结果见[联调记录](../docs/integration.md)。镜像和非 root 数据卷的实测步骤详见 [VALIDATION.md](VALIDATION.md)。

最后核对已出现的 `server/Dockerfile`：创建 UID/GID 10001，`mkdir /data && chown 10001:10001 /data && chmod 700 /data`，`USER 10001:10001`，ENTRYPOINT 为 `/usr/local/bin/talkie-server`、CMD 为 serve。`main.go` 已实现两个初始化 CLI，分支仅打开数据库后退出、不构建媒体监听；serve 无默认账号初始化，SIGTERM 使用 5 秒 HTTP shutdown 并关闭 Hub/Media/Store。`admin.html` 的 fetch 使用相对 `api/`。这些是静态源码依据，不替代构建/运行及已有卷权限验证。
