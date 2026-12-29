# 历史适用范围

以下是本轮最新修正前的源码审阅，采样时间为 2026-12-29T14:56:37.621916+00:00；仅适用于同目录 source-before-latest-fixes.json 所列哈希，不代表当前实现。最新结论见 ../IMPLEMENTATION_AUDIT.md。

# v1 协议实现核对记录

这是源码审阅和离线样例检查，不是服务已跑通的验收记录。审阅基准为同目录 `README.md`；不因单端实现偏差修改协议。文件清单、SHA-256、采样时间和字符串扫描结果见 `source_snapshot.json`，并行实现继续变化后应重采样复核。行号是此次审阅位置，以方法名和采样哈希为准。

## 执行边界和命令结果

- 本 worker 未启动过服务或监听，无自有固定监听需要释放；未操作其他进程、模拟器或 adb。
- 这份早期检查使用源码和离线样例，当时没有运行集成服务。当前测试方法见仓库根目录 README。
- 未运行 `go test`、Gradle、Pion、Nginx、Compose 或 `tools/check_proxy.py`；当前分工为只读源码检查和 `docs/protocol/` 内的离线测试，无 Docker 引擎也不构成此任务阻塞。
- `python3 docs/protocol/audit_source.py > docs/protocol/source_snapshot.json`：成功，收集 Go/Kotlin 哈希与事件字符串，不导入或执行产品代码。
- `python3 docs/protocol/check_contract.py`：通过 20 个独立 JSON 示例、17 种信令、关键配置和文档格式检查。
- `python3 docs/protocol/check_wire_samples.py`：通过 19 个信令示例、1 个管理员 user 对象、6 个反例；检查必需字段、类型、租约/60秒上限、`lease_id` 拼写和 `disabled`，并对采样源码字符串核对7种客户端与11种服务端事件的双端覆盖。这些样例与字符串覆盖不证明实际网络响应或权限。

## HTTP、角色与账号方向

本轮初次读取时 HTTP/CLI 文件尚未写入；交付前 Go 方已新增 `http.go`、`admin.html`、`cmd/talkie/main.go` 和 `Dockerfile`，现已读入并更新下面结论。最终采样已包含这些文件，不能继续把它们列为未实现；以下所有“匹配”仍然只是源码证据。

| 契约项目 | Android / 已有 Go 源码 | 核对结论 |
|---|---|---|
| `POST /api/login` 请求 | `TalkieRuntime.login` 128–148发username/password/device_id；`http.go/login`119起读取同名字段并校验device UUID | 字段和相对路径匹配 |
| 登录响应 token、expires_at_ms、user.id/username/display_name | `http.go/login`157构造三项，Store.SessionExpiry将秒乘1000；User导出id/username/display_name；Android取token/id/display_name | 字段和毫秒单位匹配；Android忽略expires_at_ms/username是消费者裁剪，不应误判wire缺失 |
| `POST /api/logout` Bearer、204 | Android发Bearer+空POST；`http.go/logout`159–179关闭该token的WS，reason=LOGOUT并撤销token，成功204 | 源码匹配；客户端未检查注销HTTP结果，网络失败后客户端仅本地退出，服务端token可能保留至过期 |
| `GET /api/me` Bearer、user + expires_at_ms | Android发Bearer并仅取status；`http.go/me`181–189返回两项 | 成功形状匹配；无效与过期均返回401/UNAUTHORIZED，见差异表 |
| `GET /healthz` status=ok、protocol_version=1 | `http.go/Handler`50–55：DB Ping失败503/NOT_READY，否则200含两项 | 源码匹配；未发真实HTTP |
| 管理login/session/logout | `http.go/adminLogin/adminSession/adminLogout`273–341：分别200 csrf_token、200 username/csrf_token、204；`admin.html`相对api请求 | 字段、状态和页面读取匹配 |
| 管理users list/create/update | `http.go/adminUsers/adminCreateUser/adminUpdateUser`343–409：list=users/floor，create201 user，patch200 user | 字段与状态匹配，详见下一节disabled方向；同名409/USERNAME_EXISTS |
| 管理reset-password/kick | `http.go/adminResetPassword/adminKick`411起：空成功body204，失败404/NOT_FOUND等 | 源码匹配，撤销链路已见；运行竞态未测试 |
| 成员/管理员角色 | `requireAdmin`310起只读talkie_admin cookie并查admin_sessions；WS只取Bearer并查成员sessions；数据层分离 | 两向凭据隔离具有源码证据。协议没有客户端可自报的role字段，不应新增role=admin来授权；真实401/403测试尚待执行 |
| 同账号仅一个会话 | `http.go/login`141–157用Hub.authMu围住验证/旧peer撤销/新session；Store.CreateSession以事务删除旧token并插新token，user_id唯一 | 源码符合成功登录替换旧WS和token；错误回滚、并发WS和登录仍待运行测试 |
| 同 token 新 WS 替换旧 WS | `Hub.ServeWS` 132起：同 user 的旧 peer close4001/REPLACED，新 peer 生成新 connection_id；closeLocked 按连接ID删除 | 源码符合旧 close 不应伤及新连接；运行时并发尚未测试 |
| `disabled=true` 表示停用 | `http.go/adminUpdateUser`389–404读*bool disabled并转value=!*req.Disabled；Store.UpdateUser在enabled=false时撤销token | **方向匹配：enabled = !disabled**；false也有指针表示，可与缺字段区分 |
| 管理user.disabled/online | `http.go/memberView`107–117显式输出disabled=!u.Enabled、online=Hub.peers中是否有该user；Go User本身隐藏Enabled | 管理输出方向正确，普通登录直接User也不泄露enabled；在线实时性仍受心跳过期扫描影响 |
| 停用、改密和kick即时性 | `http.go/updateAccount`442起在禁用/改密时调用revokeUserLocked，再Store.UpdateUser；adminKick关闭WS再Store.Revoke | 调用链已出现并携带DISABLED/PASSWORD_RESET/KICKED，源码匹配；数据库失败时已关闭连接的行为需运行复核 |
| admin初始化与TOTP | `main.go`54–100实现init-admin/create-user与文件读取；`http.go/totpCounter`259–271六位/30秒/±1窗，AdminLogin持久counter防重放 | 功能源码已见；文件模式检查与0600文字有差别，见A08；不能将源码判断称为TOTP运行通过 |
| 管理cookie/CSRF/前缀 | `http.go/adminPath`106从固定base.Path生成；SetCookie为talkie_admin+Secure(https)+HttpOnly+Strict+Path=adminPath；requireAdmin验证Origin与X-CSRF-Token | 外部Path=/talkie/admin/、本地/admin/；admin.html fetch('api/'+path)保持前缀；/admin重定向s.adminPath；源码匹配，反代运行由主会话负责 |
| 错误JSON与限速 | httpError为error.code/message；writeJSON设置application/json与charset；Handler统一no-store；limitLogin第5次失败后阻止后续并429/Retry-After=60 | 封装与常量匹配；代理IP归属存在A09待复核 |
| 容器与初始化落盘 | Dockerfile非root10001:10001，/data归属该用户且0700，HTTP8080、UDP7882、TCP7881；main的serve不创建测试用户 | 与协议目标一致；新卷/已有挂载写权限和Docker构建未测试 |

## 双向 WS 字段逐项核对

主入口：Go `hub.go/clientMessage`、`Hub.handle`、`grantLocked`、`floorViewLocked`；Android `TalkieRuntime.effect`、`clientState`、`heartbeat`、`message`、`snapshot`。下表“匹配”表示源码构造或读取的字段名一致，未通过真实 WS。

交付前 Android 又新增 `Protocol.kt` 和 `LeaseClock.kt`：已读其17种事件必需字段表、1000/2500/60000常量和保守epoch→单调时间换算；Runtime已调用Protocol.frame/parse和LeaseClock。表中旧行号可能移动，字段和方法名仍适用。Protocol的字段存在性检查不是网络验收或完整JSON类型schema证明。

| 方向 / type | 契约关键字段 | Go ↔ Android 源码结论 |
|---|---|---|
| C→S 公共封装 | v=1、type | Android send 统一添加；Go clientMessage/handle 校验；匹配 |
| C→S client_state | listening、foreground、audio_ready，bool | Android 三项全发；Go 三项指针校验存在性；匹配 |
| C→S ping | seq；持有中 request_id + lease_id | Android 每秒发送并保存对应 ping 信息；Go 缺 seq 报错，只用匹配 request/lease 续约；匹配 |
| C→S floor_request | request_id=新UUID | Android UUID.randomUUID；Go uuid.Parse；匹配 |
| C→S floor_cancel | request_id | 双方名称匹配；Go Cancel 记录墓碑并回收同请求已授予的话权 |
| C→S floor_release | request_id、lease_id | Android 内部变量名 floorId，但实际 JSON 是 lease_id；Go 验证连接+request+lease；匹配，不能误判内部命名为 wire 偏差 |
| C→S rtc_offer | sdp | Android 发 offer，Go MediaPeer.Answer；匹配，不支持 server offer |
| C↔S rtc_ice | candidate、sdp_mid、sdp_mline_index；结束时均null | 字段匹配；Go 接受null并对结束后的候选报 BAD_MESSAGE；Android 接收null时跳过，发送端存在结束约束风险，见差异表 |
| S→C welcome | connection_id、self_id、server_time_ms、1000/2500/60000参数、state_version、members、floor | Go 全部构造；Android 验 self_id、取connection/time/snapshot；心跳常量在Android固定，不消费服务端参数，当前数值一致 |
| S→C state | state_version、server_time_ms、members、floor | Go 全部构造；Android忽略旧版本、读取成员id/display_name/listening/rtc_ready与holder_id，不从快照开麦；匹配 |
| S→C floor_granted | request_id、lease_id、holder_id、granted_at_ms、lease_expires_at_ms、talk_deadline_ms、state_version | Go 全部构造；Android按request/lease及当前连接检查授权，使用两个deadline；未使用holder/granted/version不构成字段缺失 |
| S→C floor_denied | request_id、code，可带holder_id | Go映射 BUSY/NO_LISTENERS/NOT_READY/NOT_FOREGROUND/CANCELLED；Android按request结束等待、读code；匹配 |
| S→C floor_cancelled | request_id | Go构造，Android仅结束对应请求；匹配 |
| S→C floor_revoked | request_id、lease_id、reason、state_version | Go构造完整；Android按唯一lease撤销，NO_LISTENERS提示；匹配 |
| S→C pong | seq、server_time_ms；续约时lease_id、lease_expires_at_ms | Go构造；Android校验seq、原ping对应request/lease、当前lease后续约，计入RTT；匹配 |
| S→C error | code、message，可带request_id | Go构造大写code；Android收到错误先关麦，协商失败重连；匹配 |
| S→C session_revoked | reason；随后close4001 | Go替换/过期构造，Android清token并停止重连；LOGOUT/DISABLED/PASSWORD_RESET/KICKED尚需对应HTTP调用链验证 |

### 话权与媒体边界

| 要求 | 源码证据 | 结论范围 |
|---|---|---|
| 2500ms 租约、每秒续约、60秒上限 | Go Floor常量与Renew取min(deadline)，Hub50ms sweep；Android100ms tick、1000ms heartbeat与lease/talk deadline | 常量与路径匹配；未计时验证实际3秒内回收 |
| 不排队、同时仅一人 | Floor互斥锁、单grant，忙时拒绝 | 源码符合；竞争测试未执行 |
| 先cancel后request、grant交叉 | Floor.seen墓碑最多4096、同grant重复Acquire幂等；Android失效grant发release且不开麦 | 源码符合；消息重放与交叉时序未运行 |
| 获准振动后采集，松手先关麦 | FloorMachine先Confirm后StartCapture；end先StopCapture再网络Cancel/Release；RtcAudio初始化setAudioRecording(false)、授权才true | 具备实际录音开关调用；需设备AudioRecord回调/系统录音状态验证，不以track mute或bool日志替代 |
| 前台/音频中断/失联不继续发言 | Android环境变化end；Go client_state与RTCState回收；双端重连重建请求状态 | 源码路径符合；无听众/半开连接/后台真机未运行 |
| 逐包校验话权并稳定下行时间线 | Hub.forward按连接/前台/收听/ready/心跳/Allowed检查；MediaPeer.Forward独立sequence/timestamp | 源码符合主要门禁；媒体到达、乱序丢弃和转发实际音质未验证 |
| 控件与计数 | MainActivity.testTag(ptt_button)、父testTagsAsResourceId、持续手势finally release；RtcAudio.stats从audio RTP求packetsSent/Received | 源码约定已出现；资源ID导出、按住及实际音频包增量由主会话验证 |

## 具体差异及未实现项

| ID / 优先级 | 位置 | 与契约的差别或缺口 | 复核方式 / 负责人 |
|---|---|---|---|
| A01 / 已补齐源码，待运行 | http.go、admin.html、cmd/talkie/main.go、Dockerfile | 本轮最初缺件现已落盘，所有协议HTTP路由和CLI形状均已在源码找到；不再列为实现缺失 | Go/主会话按隔离端口策略构建运行；本worker不代跑产品测试 |
| A02 / 源码方向已核对，待运行 | http.go/memberView、adminUpdateUser；store.go/UpdateUser | 管理输出disabled=!Enabled、PATCH输入enabled=!disabled，方向与协议一致；未通过实际HTTP/DB双值测试 | Go方对disabled=false/true两值验证响应和数据库反向映射，并验证停用撤销token、WS与话权 |
| A03 / 明确的表示差异 | config.go/ConfigFromEnv约28行 | 文档规定服务端PUBLIC_URL去尾斜线；当前Go实现trim后又加一个 `/`。Android主动规范化一个尾斜线本身符合客户端拼接规则 | 保留现有协议，Go方统一配置表示；验证生成 `/talkie/admin/`、cookie与Location无双斜线且保留9443。若只内部存储差异，应明确其对外无影响的证据 |
| A04 / ICE结束顺序风险 | RtcAudio.kt约48、62–71、102–105；hub.go/rtc_ice | Android启用GATHER_CONTINUALLY，发送candidate(null)后无end-sent guard，onIceCandidate仍可发送候选；Go p.iceEnded将后续候选报BAD_MESSAGE。尚未通过事件序列证明实际发生 | Android方保证每轮结束后不追加、网络变化重建PC；离线模拟“candidate→null→candidate”和重复COMPLETE，随后由主会话验证实际回调 |
| A05 / ICE结束处理待复核 | TalkieRuntime.kt约385–386 | Android忽略远端candidate:null，未显式标记该轮结束；当前完整answer可自行包含结束标记，不能据此判定连接必失败 | 对完整answer与纯trickle两种输入验证EOC语义，确认不会收旧轮候选；保持首版单协商约束 |
| A06 / 新增未约定配置 | config.go约29行 | 实现新增可缩短会话TTL的TALKIE_SESSION_TTL_SECONDS，范围1..2592000；README仅规定最长30天，没有该配置项 | 协调会话决定是否正式纳入或保留内部测试选项；本审阅不擅自改协议 |
| A07 / 运行验证缺口 | HTTP/admin/CLI和主会话工具 | cookie Path/Secure/HttpOnly/SameSite、CSRF/Origin、TOTP步长/重放、429/Retry-After、健康503、prefix重定向、UID10001卷权限已有源码但本worker无运行证据 | 由Go/部署和主会话分别验证；此worker不占保留端口或模拟器 |
| A08 / 明确的文件模式表示差异 | cmd/talkie/main.go/readSecret约20–38 | 协议文字要求秘密文件0600；实现仅拒绝group/other权限，因而0400、0700也可能通过，未强制精确0600。仅属主可读的0400仍满足保密目标，属于严格程度差异 | Go方决定按已确认0600收紧或请协调会话明确“owner-only”允许范围；本审阅不改契约。空文件、普通文件和4096bytes限制已有检查 |
| A09 / 反代限速IP归属待复核 | http.go/loginKeys约201–206；Nginx到后端路径 | 登录按RemoteAddr提取IP；经本机Nginx后通常是127.0.0.1而非真实客户端IP，因此按IP失败额度可能全家共享。不能直接改为信任任意forwarded头 | 在主会话本地反代中测试两个客户端来源；由Go/部署明确仅可信代理设置的客户端IP来源，保留按账号限速 |
| A10 / 过期错误码语义差异 | http.go/me/logout及hub.go/ServeWS | HTTP表列出SESSION_EXPIRED用于过期；当前成员鉴权过期与无效统一401/UNAUTHORIZED；Android仅看401/403，因此当前客户端兼容，但精确code消费者会有差异 | Go方补分过期码或由协调会话确认统一码政策；不能自行改协议，token细节仍不得泄露 |

其中 A03/A08/A10 是已读到的源码/文档差异，A03目前只是内部表示差异并未证明对外URL错误；A04是可由源码构造的事件顺序风险而非已复现故障，A09是反代下需要运行核对的IP归属问题；A01/A02的源码缺件与方向问题已随并行实现补齐，仅余运行验证。无role字段、内部floorId/Enabled命名、Android仅取响应子集都不应自动视为协议不兼容。

### 未实现项单列

最终源码快照中，README列出的HTTP路由、管理页、初始化CLI、Dockerfile和17种信令均有对应实现，未发现确定缺失的整项协议入口。Android未显式处理远端ICE结束标记，亦未设置本轮本地EOC已发送的保护状态（A04/A05）；这部分与新增可选TTL配置（A06）须由实现方复核。所有运行验收仍未在本任务执行，不能把“未验证”写成“未实现”，也不能把静态覆盖写成已通过验收。

## 后续复核清单

1. 优先运行核对真实HTTP JSON（含disabled反向、毫秒过期时间）、admin/member权限隔离、失败状态与错误封装；不要仅比对JSON字段字符串存在。
2. 以真实WS验证两端全部7种客户端事件和11种服务端事件，以及被替换/停用/改密/踢出/过期的close reason；特殊路径用临时回环端口，固定端口留主会话。
3. 运行取消/迟到grant/租约续约/停止续约/60秒/无听众/旧连接close的状态机测试；Pion与系统采集测试分别证明门禁和无实际采集。
4. 主会话负责 `tools/check_proxy.py`、双模拟器、媒体候选和实际可听验证；无TURN、锁屏30分钟、网络切换和真实音频端到端延迟仍须后续验收。
