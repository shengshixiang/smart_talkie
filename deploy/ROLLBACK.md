# 安全撤回与恢复

先核对操作对象仅为 Smart Talkie，并记录当前镜像 ID、Nginx 原配置、SQLite/应用版本和备份位置。不要对共享 Nginx 所在项目运行 Compose down，不操作其他应用的数据。

## 撤回新增入口

1. 在现有 Nginx 配置中只移除本次加入的 `server-locations.conf` include 或对应 `/talkie` 两个 location；还原到变更前配置。保留 `/`、`/codex/`、TLS `:9443`、证书和其他服务配置。
2. 若 `http-map.conf` 仅为 talkie 引入且无其他引用，再移除它的 include。先移除依赖 location 后移除 map，不留下未定义变量。
3. 运行全量 `nginx -t`。只有成功才执行既有主机的平滑 reload 流程；失败则恢复保存的正确配置，不 stop/restart 共享 Nginx。平滑 reload 后已建立的 WSS 可能由旧 worker 保持，需下一步停止 talkie 才能彻底断开。
4. 检查原 `/` 和 `/codex/` 状态。此阶段 `/talkie/` 可能回落到原 `/`，以现有站点行为为准，不为撤回改动根路由。

## 停止独立服务并保留所有数据

从仓库根目录，仅在已确认项目归属后执行：

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml stop talkie
python3 deploy/scripts/backup.py --execute
```

这会停止本项目的服务并导出已关闭的数据，不影响共享 Nginx 或其他 Compose 项目。停止后的容器和网络可保留以降低误删风险；数据卷 `smart-talkie_talkie-data` 和备份必须保留。检查 talkie 媒体端口已释放，不修改防火墙/FRP/DNS。备份失败保留 `.partial` 供检查，不能当作成功备份。

禁止 `down -v`、`volume rm`、删除 `/data`、清空数据库、全局 prune、按模糊名称批量删除容器。撤回不要求删除任何卷或备份。

## 回退应用镜像

先停 talkie 并完成一致性备份。仅当开发方确认数据库格式向后兼容时，将 `deploy/.env` 中 `TALKIE_IMAGE_TAG` 改成已保存的本机旧镜像标签，再由管理员安排 `up -d --no-deps --no-build talkie`。不要通过 `latest` 或在线 pull 猜测旧版本。若发生不兼容迁移，不要让旧镜像直接读取现有卷，按下一节从迁移前备份恢复到新卷。

## 从备份恢复：先新卷，后切换

1. 选取没有 `.partial` 后缀的备份。使用 `manifest.json` 的相对文件名逐个核对 SHA256，确认文件集合完整；验证应用镜像与数据库版本兼容。备份属于敏感材料。
2. 确认 talkie 已停止且无其他进程写入该卷。保留原卷及当前数据，不在原卷上覆盖恢复。
3. 管理员在本地新建唯一命名的恢复卷，以及 `deploy/validation-output/` 内单独的 Compose override，把逻辑 `talkie-data` 指向这个新卷。示例 override（名称由维护者替换）：

   ```yaml
   volumes:
     talkie-data:
       external: true
       name: smart-talkie-restore-YYYYMMDD-UNIQUE
   ```

4. 使用已核对的本地镜像，在无 `ports`、无公网网络的临时容器内挂载新卷；将整个备份 `data/` 的内容（包含 WAL/SHM）复制到卷根。依据镜像固定 UID/GID设置所有权，不设 `0777`；禁止复制到其他应用目录。恢复演练应使用隔离的临时服务和数据卷。
5. 在隔离的新卷上进行 SQLite `integrity_check` 及账号/TOTP/会话兼容性检查，检查只读根文件系统和非 root 写权限。校验失败保留新卷以便诊断，不切流。
6. 校验成功后，使用明确指定的基础 Compose 和恢复 override 启动 talkie，先验后端及管理前缀，再按增量流程恢复 Nginx location。记录此后备份和启停必须始终带同一 override；基础 Compose 单独运行仍指向旧卷，不可混用。
7. 新卷恢复失败时，只停止该 talkie 实例并撤回入口；原始数据卷和备份始终不动。数据保留期及最终清理由数据所有者另行决定。
