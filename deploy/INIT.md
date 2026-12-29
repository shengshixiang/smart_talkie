# 一次性账号初始化

本手册对应 `server/cmd/talkie/main.go`。运行前核对实际镜像的 CLI 版本。不支持这些命令时停止，不回退为 serve 中的默认账号或环境变量密码。

## 私密文件准备

在受控 Linux Docker 主机上准备 `deploy/init-secrets.local/`，目录 `0700`、所有者 `10001:10001`。文件 `admin.password`、`admin.totp`、`member.password` 均为 `0600`，所有者 `10001:10001`。密码为独立随机值（建议至少 20 字符，服从服务端长度限制），TOTP seed 为至少 160 位（20 随机字节编码）的 Base32 密钥。管理员密码和成员密码不能复用。CLI 要求普通文件、精确权限 `0600`、长度 1 至 4096 字节，内容不得为空。隔离 Linux 容器中已用 UID 10001 验证，目标主机仍须核对文件归属及挂载。

从密码管理器以不回显内容的方式写入私密文件；可先在管理员拥有的 `0700` 目录及 `0600` 文件中完成，再由主机管理员精确调整该目录和这三个文件的 owner。不得使用命令行参数、shell history、日志或项目 tracked 文件传递秘密。不要对整个仓库执行递归 chown；不要以 `0644`、`0777`、root 容器或放宽权限解决读取失败。

权限核对示例（只显示权限与文件名，不显示内容）：

```sh
sudo chown 10001:10001 deploy/init-secrets.local deploy/init-secrets.local/admin.password deploy/init-secrets.local/admin.totp deploy/init-secrets.local/member.password
sudo chmod 0700 deploy/init-secrets.local
sudo chmod 0600 deploy/init-secrets.local/admin.password deploy/init-secrets.local/admin.totp deploy/init-secrets.local/member.password
sudo ls -ldn deploy/init-secrets.local
sudo ls -ln deploy/init-secrets.local/
```

这些是 rootful Linux UID 映射规则。Rootless Docker、user namespace remap 或 Docker Desktop 的宿主 ID 映射需在隔离环境确认，使容器 UID 10001 能读取 `0600` 文件；不能仅凭宿主数字认定可读。父目录不会挂载进容器，仅挂载秘密目录本身。SELinux 主机需单独审查 bind mount 标签，不得临时关闭其安全策略。

## 初始化命令

先确认服务已停止、无其他写数据库进程，已备份现有 `/data`，且开发镜像已经在本地构建。以下从仓库根目录运行，使用镜像 ENTRYPOINT `talkie-server`；Compose run 默认不发布 service ports，禁止添加 `--service-ports` 或 `-p`：

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml run --rm --no-deps --volume "$(pwd)/deploy/init-secrets.local:/run/talkie-init:ro" talkie init-admin --username admin --password-file /run/talkie-init/admin.password --totp-secret-file /run/talkie-init/admin.totp
docker compose --env-file deploy/.env -f deploy/compose.yaml run --rm --no-deps --volume "$(pwd)/deploy/init-secrets.local:/run/talkie-init:ro" talkie create-user --username family1 --display-name 家人 --password-file /run/talkie-init/member.password
```

初始化也使用管理员填写并检查过的 `deploy/.env` 供 Compose 解析，不能把占位示例用于实际部署。CLI 容器只挂本项目 `/data` 与只读秘密目录，以 UID/GID 10001 执行并随命令退出；它不能启动 serve/媒体监听。新数据卷通过镜像预建 `/data` 的所有权初始化；已有卷不会自动改变 owner，读取失败须先核对卷归属，不能清空卷或 root 运行服务绕过。

`init-admin` 在已有管理员时必须返回非零且不覆盖；`create-user` 在重名时必须返回非零且不覆盖。初始化结果只显示非秘密状态/ID，不能输出密码、seed 或 otpauth URI。TOTP seed 应以安全方式导入验证器并保存恢复材料，不在终端或项目里显示二维码。

确认账号初始化持久化后，移除这次临时 bind mount，不在长期 Compose 中添加 secrets 挂载。由管理员删除本次秘密目录中的确切临时文件并移除空目录，保留密码管理器和受控恢复材料；不要批量删除其他目录。SSD 上 unlink 不等于安全擦除，文件应从一开始位于加密受控存储。`init-secrets.local/` 已被本目录 `.gitignore` 忽略，忽略不替代保密措施。
