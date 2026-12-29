# 部署文件静态检查 · 2026-12-29

以下为部署文件首次交付时的离线检查记录。后续已在独立 Linux 虚拟机中完成镜像构建、容器初始化、重启和备份恢复。结果见[联调记录](../docs/integration.md)。未改动真实 VPS、DNS 或 FRP。

## 文件

`compose.yaml`、`.env.example`、`.gitignore`、`README.md`、`INTERFACE.md`、`INIT.md`、`VALIDATION.md`、`ROLLBACK.md`、本报告；`nginx/http-map.conf`、`nginx/server-locations.conf`；`scripts/preflight.py`、`scripts/validate-config.py`、`scripts/backup.py`、`scripts/test_backup.py`。实际检查的 fixture、日志、退出码在忽略目录 `validation-output/`，不含真实凭据。

## 接口及首版修正

- 以 Go 实际配置统一为 `TALKIE_HTTP_ADDR=0.0.0.0:8080`、`TALKIE_DB_PATH=/data/talkie.db`、`TALKIE_PUBLIC_URL=https://HOST:9443/talkie`、`TALKIE_ICE_IPS=<逗号分隔公网 IPv4>`、`TALKIE_UDP_ADDR=0.0.0.0:7882`、`TALKIE_TCP_ADDR=0.0.0.0:7881`、`TALKIE_ALLOW_HTTP=false`。删除首版暂定变量名和所有旧管理员环境变量，目录内无残留。
- Go 解析 `TALKIE_ICE_IPS` 为 IP 字面量，media.go 实际仅 `udp4/tcp4`，所以生产预检要求可路由公网 IPv4；候选由 NAT1To1 host IP 替换，固定 UDP/TCP mux 端口与 Docker 直通一致。
- 最新 Go 的 AllowHTTP 默认 false，非法布尔值启动报错，true 只允许指定本地调试 Host 的 HTTP URL；生产固定 false。公共 URL 的部署输入无尾斜线，Go 内部规范化为一个尾斜线，这不是冲突；不能重复拼接 `/talkie/`。
- Compose 单服务，唯一构建输入 `server/Dockerfile`、上下文 `server/`，用户 `10001:10001`，卷 `/data`，只读根文件系统和受限 `/tmp`。宿主 HTTP 仅 `127.0.0.1:17880:8080`；媒体 UDP 7882/TCP 7881 公网直通，实际启动需另行授权。
- Nginx 仅为既有 TLS `:9443` 增加 `/talkie` 和 `/talkie/`；HTTP/WSS 去前缀，Upgrade/Connection 正确转发；原 `/`、`/codex/` 不改，无新 Web 服务或 80/443 监听。`/talkie` 使用相对 308 Location 保留客户端端口及 query。
- 管理初始化改为一次性 `init-admin --username admin --password-file FILE --totp-secret-file FILE` 与 `create-user --username NAME --display-name NAME --password-file FILE`；凭据文件 0600、目录 0700，UID/GID 10001 可读，仅 run 的只读 bind mount 使用，不长期挂载、不由 serve 创建默认账号。维护命令不发布 service ports。
- 交付前新出现的 `http.go` 已静态确认 `GET /healthz` 在 DB Ping 成功后返回 status=ok、protocol_version=1，管理 `/admin` 308 到基址下的 admin/，Cookie Path 外部 `/talkie/admin/`、本地 `/admin/`，Secure 依据 HTTPS scheme，HttpOnly/SameSite Strict；代理正文上限已对齐 Go 的 128 KiB。页面相对资源及以上 HTTP 行为仍未运行联调。

## 实际验证

| 命令 | 结果 |
| --- | --- |
| `python3 deploy/scripts/preflight.py` | PASS，最终 `server/Dockerfile` USER 10001:10001 静态检查通过，镜像运行行为未验证 |
| `python3 deploy/scripts/backup.py` | dry run PASS，零 Docker 调用、零备份文件创建 |
| `python3 deploy/scripts/test_backup.py` | 5/5 PASS，假 Docker；拒绝运行中服务、保留完整 DB/WAL、校验 SHA256、拒绝空数据/符号链接 |
| Python AST parse `deploy/scripts/*.py` | PASS，不生成 pycache |
| `git diff --check -- deploy/` | 退出 0 |
| 激活已有工具链后 `python3 deploy/scripts/validate-config.py` | Compose config 与隔离 Nginx -t 均退出 0 |

最后一项实际调用 `docker-compose --env-file deploy/.env.example -f deploy/compose.yaml config --quiet` 和 `nginx -t -p <repo>/deploy/validation-output/nginx/ -c <repo>/deploy/validation-output/nginx/nginx.conf`。只使用非秘密占位配置，未调用 Docker engine。Nginx 输出 syntax is ok / test is successful；fixture 仅声明未启动的 Unix socket，不占用 17880、7881、7882、9443。结果清单见 `validation-output/results.json`。

## 后续运行验证

隔离虚拟机中已实测非 root 镜像、只读根文件系统、私密文件挂载、数据库权限、初始化、重启及新卷恢复。临时 Nginx 也已通过 HTTPS、鉴权 WSS 和管理页联调。详细结果见[联调记录](../docs/integration.md)。

真实主机的现有卷归属、证书、端口、防火墙、共用服务以及手机实际听感仍需现场验证。上线步骤见[部署手册](README.md)，恢复步骤见[回滚手册](ROLLBACK.md)。
