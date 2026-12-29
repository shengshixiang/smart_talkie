# Smart Talkie 部署交付

所有命令均从仓库根目录执行。部署前确认现有 Nginx、FRP 和备份位置。这里使用占位参数，不含 TLS 证书和真实凭据。详见[本地联调记录](../docs/integration.md)。

`compose.yaml` 使用 JSON 语法（合法 YAML），便于无第三方依赖的本地静态检查。它仅包含 talkie 服务和独立数据卷，构建上下文为 `../server`，没有 Caddy、Nginx 容器或新的 Web 入口。独立 Compose 项目名固定为 `smart-talkie`，不得与其他现有项目共用。容器端口及环境变量详见 [INTERFACE.md](INTERFACE.md)。

## 交付文件

- `compose.yaml`、`.env.example`：独立服务及占位参数。
- `nginx/http-map.conf`：现有 `http {}` 内一次性引入的 WebSocket map。
- `nginx/server-locations.conf`：现有 TLS `:9443 server {}` 内增量引入的 location；保留 `/` 和 `/codex/`。
- `scripts/preflight.py`：离线静态不变量及可选发布配置检查，不启动服务。
- `scripts/validate-config.py`：使用现有工具离线校验 Compose 和 Nginx，所有输出在 `deploy/validation-output/`。
- `scripts/backup.py`：仅在容器已停止时导出整个 `/data`，不自动停止或重启服务。
- `VALIDATION.md`：静态检查与将来的隔离/主机验收清单。
- `ROLLBACK.md`：撤回入口、停用独立服务、保留数据及备份恢复步骤。
- `INIT.md`：一次性 CLI 初始化、UID 10001 可读的 `0600` 文件及临时只读挂载。

## 试用版离线镜像

小内存 VPS 可以直接导入本地构建的镜像，节省编译时的 CPU 和内存。两个镜像均已在隔离 Linux 虚拟机验证导入、启动、健康检查和成员登录。先用 `uname -m` 核对目标机架构，选择其中一份。离线包和 `SHA256SUMS` 位于构建机的 `artifacts/` 目录，未加入 Git。

| 目标机架构 | 离线包 | `deploy/.env` 中的 `TALKIE_IMAGE_TAG` |
|---|---|---|
| `x86_64` | `smart-talkie-server-amd64.tar.gz` | `trial-20261229-amd64` |
| `aarch64` | `smart-talkie-server-arm64.tar.gz` | `trial-20261229-arm64` |

以下为获准部署后在目标机上使用的 amd64 示例。把选定的包和校验文件放在同一目录，核对镜像标签与目标平台。arm64 请替换命令中的架构名。

```sh
cd artifacts
grep '  smart-talkie-server-amd64.tar.gz$' SHA256SUMS | sha256sum -c - &&
  docker load --input smart-talkie-server-amd64.tar.gz
docker image inspect smart-talkie-server:trial-20261229-amd64 --format '{{.Os}}/{{.Architecture}} {{.Config.User}}'
cd ..
```

镜像不包含数据库和凭据。新部署仍需初始化账号。已有数据卷要先核对归属和备份。

## 部署前检查

1. 完成 [INTERFACE.md](INTERFACE.md) 的服务端确认及 [VALIDATION.md](VALIDATION.md) 的本地检查。`server/Dockerfile` 必须存在，根文件系统只读及非 root 数据卷写权限必须经过开发方验证。
2. 确认真实公共 URL 和 ICE 地址由受信任管理员填写到 `deploy/.env`，权限 `0600`，目录受限；占位域名和 TEST-NET IP 必须替换。密码/TOTP 不在环境变量中，按 [INIT.md](INIT.md) 用 `0600` 文件一次性初始化，保留恢复材料；不要把秘密放在命令行或分享原文。
3. 确认没有名为 `smart-talkie` 的现有 Compose 项目或 `smart-talkie_talkie-data` 数据卷；如已有，先核对归属与数据，禁止以测试覆盖。确认 Docker bridge 不与现有网络冲突。
4. 核对 TCP `127.0.0.1:17880`、TCP `7881`、UDP `7882` 均空闲；现有 Nginx 必须在宿主网络中能访问 `127.0.0.1:17880`。若 Nginx 在容器里，不得改成对公网绑定 17880 来绕过，需要重新协调网络方案。
5. 记录现有 TLS `:9443` 配置、证书和 `/`、`/codex/` 的状态；复制原配置到权限受限的备份目录。不要把证书私钥复制进项目。确认不存在其他 `/talkie` location 或同名 map。
6. 管理员核对真实公网 IP、UDP/TCP 直达能力、宿主及云端端口规则。只安排媒体 `7882/udp`、`7881/tcp`；不改已有 Web 监听，不开放 `17880`，不触碰 FRP、DNS 或其他应用。
7. 将两个 Nginx 片段分别引入正确层级；全量 `nginx -t` 成功后，才由主机管理员安排 reload。若失败，恢复配置并保留原服务，不 reload。
8. 部署获准后，确认镜像可用。已按上文导入离线包时跳过构建。从源码构建时需 Docker BuildKit，构建上下文为 `server/`。仅首次部署按 [INIT.md](INIT.md) 初始化账号，然后启动服务。

   ```sh
   docker compose --env-file deploy/.env -f deploy/compose.yaml config --quiet
   # 仅从源码构建时执行下一行
   docker compose --env-file deploy/.env -f deploy/compose.yaml build talkie
   # 首次部署在此处按 INIT.md 初始化账号
   docker compose --env-file deploy/.env -f deploy/compose.yaml up -d --no-deps --no-build talkie
   ```

   `up` 会发布列出的媒体端口，绝不能作为本地静态验证步骤。无镜像内置探针约定，Compose 暂不设置依赖 curl/wget 的伪健康检查；启动后必须实际验证宿主 loopback `GET /healthz`。

## 数据与备份

SQLite、会话和管理员状态存放于独立卷 `smart-talkie_talkie-data:/data`；重建镜像/容器不会删除该卷。不得使用 `down -v`、`volume rm`、`system prune --volumes`。日志有大小轮转，不应输出密码、令牌、TOTP 或音频。

备份需在 talkie 已停止且 SQLite 关闭后执行，复制整个 `/data`，包括可能存在的 WAL/SHM。`scripts/backup.py` 默认只展示计划，只有 `--execute` 才读 Docker 并导出；它拒绝运行中的服务，不操作其他容器。备份在 `deploy/backups/` 下创建独立时间戳目录及 SHA256 清单，权限受限。备份含账号与会话，需加密后另存受控介质并建立保留策略；本交付不上传任何备份。

未来维护窗口示例（本次不执行）：

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml stop talkie
python3 deploy/scripts/backup.py --execute
docker compose --env-file deploy/.env -f deploy/compose.yaml start talkie
```

备份失败也应先查明原因，再按维护计划恢复服务；脚本不会隐藏失败或自动重启。恢复、撤回和前后版本数据库兼容规则见 [ROLLBACK.md](ROLLBACK.md)。
