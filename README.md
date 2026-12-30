# Smart Talkie 家庭对讲机

3～5 人共用一个频道。用户主动收听，按住申请发言，获准振动后开麦，松手即停。Go 服务负责账号、话权与 WebRTC 音频转发。服务器是可信转发节点，可以接触语音内容，不录音。

- [桌面悬浮按钮](docs/overlay.md) · [首版方案与目标](smart-talkie-plan.md) · [本地联调记录](docs/integration.md) · [真机试用清单](docs/field-test.md)
- [单屏对讲原型](docs/ui/v0.3.html) · [离线管理原型](docs/ui/admin.html)（在浏览器中打开，仅用模拟数据）
- [Android 工程](android/) · [Go 服务](server/) · [通信协议](docs/protocol/README.md)
- [VPS 部署](deploy/README.md) · [初始化](deploy/INIT.md) · [回滚](deploy/ROLLBACK.md)

Android 0.3.0 登录后，点「开启收听」即可听家人讲话。没有麦克风权限也能收听。想发言时点「开启麦克风」，允许后重新按住大键，等振动或红色倒计时再说话，松手结束。

底部「悬浮」开关可开启桌面对讲。允许麦克风和悬浮窗权限后，回到桌面，原地按住按钮即可申请发言。快速点一下不会发言。要移动按钮，按下就拖动。拖到底部关闭区只关闭按钮，仍可收听。锁屏只能收听。

本机联调包为 `artifacts/Smart-Talkie-0.3.0-vps-debug.apk`，预设家庭服务地址，使用原调试签名。APK、摘要、离线镜像及服务端程序均未纳入 Git。自行构建时默认地址为占位符，详见 [Android 构建说明](android/README.md)。

## 本机开发

本机使用独立环境文件，每个新终端先在项目根目录载入。其他机器可自行设置 `JAVA_HOME`、`ANDROID_HOME` 和 `PATH`。需要 JDK 17、Android SDK 35、Build Tools 35.0.0、Gradle Wrapper、Go（版本见 [go.mod](server/go.mod)）、Python 3.9+。模拟器需要 SDK Platform Tools、Emulator、Command-line Tools 和 Android 34 Google APIs 系统镜像（Apple 芯片用 arm64-v8a）。

```sh
source "$HOME/.local/share/smart-talkie/env.sh"
(cd server && go test -race ./... && go vet ./...)
(cd android && ./gradlew testDebugUnitTest assembleDebug lintDebug)
node docs/ui/state.test.cjs
python3 docs/protocol/check_contract.py
python3 docs/protocol/check_wire_samples.py
python3 docs/protocol/check_overlay_v1.py
python3 docs/protocol/check_recvonly_v03.py --race
python3 deploy/scripts/preflight.py
python3 deploy/scripts/validate-config.py
python3 deploy/scripts/test_backup.py
```

调试包输出到 `android/app/build/outputs/apk/debug/app-debug.apk`。发布前要配置实际的 HTTPS 地址和发布签名。请勿将测试凭据或签名文件提交到仓库。

## 三台模拟器联调

以下脚本使用独立的 `Talkie_A`、`Talkie_B` 和 `Talkie_C`。默认目录为 `~/.local/share/smart-talkie/avd`。模拟器无窗口，关闭宿主音频及摄像头。启动命令会自动创建缺少的设备，并对每台做 TCP、UDP 双向回送检查。

```sh
python3 tools/emulators.py start --count 3
python3 tools/check_single_screen.py
python3 tools/check_listen_only.py
python3 tools/check_android.py
python3 tools/check_overlay.py --races 20
python3 tools/emulators.py stop --count 3
```

联调会覆盖这三台专用模拟器中 `com.smarttalkie.debug` 的调试数据。测试用独立的临时数据库和随机账号密码，结束后清理。检查对象包括登录、收听、话权、采集启停、双向 RTP 计数和短时熄屏接收。改用 `python3 tools/check_android.py --extended` 可增加 60 秒持续按压、超时停麦、重新抢话、切后台和账号异地登录测试。使用 `--races 20` 可重复 20 轮并发按压。调试截图保存在 `artifacts/`。包计数无法验证人的实际听感、真实麦克风或锁屏 30 分钟后的首句。

单屏专项在默认显示配置的模拟器上临时切换尺寸、方向和主题，检查小屏手机、普通手机和平板的登录页与主屏，结束时恢复默认显示。纯收听专项会在未授权时从大键和底部开关分别开始收听，验证拒绝授权、讲话中途授权和重新按住发言。

悬浮测试使用相同的专用模拟器，检查静置后的心跳、轻触和拖动各 20 次、按住双向发言和并抢互斥。只对这三台模拟器的调试包临时允许悬浮权限，结束后恢复默认。各套测试分别启动本地服务，请顺序运行。

手动调试可单独运行 `python3 tools/local_stack.py`，终端会显示临时账号文件所在目录。按 Ctrl+C 结束。模拟器使用 `http://10.0.2.2:17880/`，媒体候选也指向宿主回环地址的模拟器别名。该地址仅用于本机模拟器。真机接入需要可达的媒体地址，单用 `adb reverse` 只能转发 TCP 信令。

## 本地模拟 HTTPS 入口

单独运行下列检查。它会编译 Go 服务并启动临时 Nginx，仅绑定回环地址，在本机验证实际部署片段、HTTPS、WSS 升级、管理页二次验证和成员管理。临时证书只供这个测试进程信任，不改系统钥匙串。依赖带 TLS 模块的 Nginx 和支持 `-addext` 的 OpenSSL。

```sh
python3 tools/check_proxy.py
```

以上三种测试共用本机 TCP 17880、TCP 7881 和 UDP 7882，应分别运行。反代测试还会使用 TCP 9443。生产部署保持现有 80/443 入口不变，外部地址使用 `https://<host>:9443/talkie/`。公网媒体端口、证书和真实网络质量须在实际部署时验证。
