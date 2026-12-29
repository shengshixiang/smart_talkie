# 验证记录与验收清单

## 本地离线检查

从仓库根目录运行，不需要 Docker、Nginx、网络或第三方 Python 包：

```sh
python3 deploy/scripts/preflight.py
python3 deploy/scripts/backup.py
python3 deploy/scripts/test_backup.py
python3 -c 'import ast,pathlib; [ast.parse(p.read_text(),filename=str(p)) for p in pathlib.Path("deploy/scripts").glob("*.py")]; print("PASS: Python syntax")'
git diff --check -- deploy/
```

`preflight.py` 检查 Compose JSON/YAML、单服务、构建上下文、精确端口、持久卷、安全选项、Nginx 路由及 WebSocket 指令。它不执行 Docker/Nginx，不检查服务端行为。`backup.py` 无 `--execute` 时只输出计划，不读 Docker、不创建备份。`test_backup.py` 使用假 Docker 和 `deploy/validation-output/` 下临时目录测试备份安全分支，不连接 Docker。Python AST 检查不生成 `__pycache__`。

真实环境参数准备好后，`python3 deploy/scripts/preflight.py --release` 只在本地检查环境文件权限、必要变量、公共地址格式和 Dockerfile 是否存在；不输出凭据。此项通过仍不等于上线许可。

2026-12-29 本地结果：预检 PASS（最终 Dockerfile 已出现，USER 10001:10001 静态检查通过，运行验证另见联调记录），备份 dry run PASS，Python AST PASS，假 Docker 备份测试 5/5 PASS（dry run 零调用、运行中拒绝、DB/WAL 与 SHA256 完整导出、空导出保持 partial、符号链接拒绝），`git diff --check -- deploy/` 退出 0。另检查所有交付文本，无尾随空白或冲突标记。未创建真实 `.env`、未运行发布参数检查。

## 已执行的 Compose / Nginx 离线语法检查

2026-12-29 使用本机工具链执行以下命令。

```sh
source "$HOME/.local/share/smart-talkie/env.sh"
python3 deploy/scripts/validate-config.py
```

实际子命令为 `docker-compose --env-file deploy/.env.example -f deploy/compose.yaml config --quiet`，退出码 0；以及 `nginx -t -p <repo>/deploy/validation-output/nginx/ -c <repo>/deploy/validation-output/nginx/nginx.conf`，退出码 0、报告 syntax is ok / test is successful。脚本去除环境中的 TALKIE/COMPOSE 覆盖，仅使用无秘密占位值，不输出展开配置，不调用 Docker daemon。

Nginx fixture 含原 `/` 与 `/codex/` 的占位 location，分别在 http/server 层级 include 正式片段；监听声明是未启动的本地 Unix socket。只运行 `-t`，未启动 worker，未绑定 17880、7881、7882、9443 或其他网络端口。前缀、配置、日志和结果清单全部在 `deploy/validation-output/`。此检查不包含真实 TLS 证书和现有主机完整配置，也不证明代理行为已联调。

## 隔离环境验证

已通过的本机测试见[联调记录](../docs/integration.md)。容器和主机相关步骤需在对应环境核对。

1. 替换实际环境参数后，管理员重新执行静默 Compose 校验及 `preflight.py --release`。本交付没有真实 `.env`，不以占位值宣称通过发布检查。
2. 编译服务端镜像并验证非 root 用户、`/data` 写权限、只读根文件系统、SIGTERM 和 SQLite 正常退出。不要直接运行 Compose `up` 做隔离测试，因为该文件含真实发布端口；应使用无 `ports` 的临时隔离配置，且所有临时输出只放 `deploy/validation-output/`。
3. 真实主机全量 `nginx -t` 和 TLS 证书检查尚未执行；必须在 reload 前执行，不能用已通过的离线 fixture 替代。
4. 在无宿主端口发布的隔离网络内验证 HTTP `/healthz`、登录、会话撤销、管理双因素认证、非法 Origin/无认证 WebSocket 被拒绝。健康接口不替代账号安全验收。
5. 演练停止服务、备份所有 SQLite 文件、校验 SHA256、恢复到全新隔离卷并验证数据库完整性。不能只验证备份目录存在。

## 主机与真机验收

由获授权的管理员在维护窗口完成，先保存原配置和服务状态：

| 项目 | 预期 |
| --- | --- |
| 全量 Nginx 配置 | `nginx -t` 成功；原 TLS `:9443` 证书和监听保持 |
| 原服务 | `/`、`/codex/` 的内容、状态及已有连接行为与变更前一致 |
| HTTP 端口 | 仅 `127.0.0.1:17880` 可访问后端，外部不得访问此端口；无新增 `80/443` 监听 |
| 健康 | 本机 `http://127.0.0.1:17880/healthz` 与外部 `https://HOST:9443/talkie/healthz` 返回 200 |
| 路径 | `/talkie` 跳转 `/talkie/` 且保留 query；后端接收路径不含 `/talkie` |
| 管理页 | `/talkie/admin` 与 `/talkie/admin/` 正常；表单、资源、重定向、Cookie、API 均保留前缀且无双重前缀 |
| 信令 | 合法账号 `wss://HOST:9443/talkie/ws` 返回 101；心跳下保持连接；断线释放话权 |
| 媒体 | 候选包含真实公网 IPv4、UDP 7882 / TCP 7881；两台真机跨网络收发；分别强制 UDP 与 TCP 路径 |
| 持久化 | 重启/重建 talkie 容器后账号及管理员 TOTP 保留，未初始化覆盖 |
| 回滚 | 仅撤回 talkie 路由和服务，原服务及其数据仍正常；talkie 数据卷和备份保留 |

HTTP/WSS 通畅不能证明 WebRTC 音频畅通。没有 TURN 的网络限制、延迟、抢话互斥、锁屏及跨运营商能力须单独记录，不能由静态检查推断。
