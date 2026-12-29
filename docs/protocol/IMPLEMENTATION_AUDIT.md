# v1 协议最新源码复核

协议审阅完成于 2026-12-29 23:05（上海时间）。打包时重新生成了[源码快照](source_snapshot.json)并运行离线协议检查。采样时间见文件内的 `captured_at_utc`，清单逐项保存 SHA-256。以下是静态复核，设备、容器和接入层的实测数据见[联调记录](../integration.md)。

[旧审阅](history/audit-before-latest-fixes.md) 与 [旧哈希快照](history/source-before-latest-fixes.json) 保留修正前记录。现行配置、凭据权限、ICE 结束标记和过期响应以本页及[协议](README.md)为准。

## 最新配置、鉴权与账号状态

| 项目 | 最新源码证据 | 结论与运行边界 |
|---|---|---|
| 可选成员会话TTL | config.go/ConfigFromEnv：默认30*24*time.Hour；TALKIE_SESSION_TTL_SECONDS解析整数，拒绝<1或>2592000 | 正式纳入README，1..2592000秒；不影响管理员8h或话权2500ms。边界启动未在本任务执行 |
| PUBLIC_URL | config.go：校验scheme/host/path后strings.TrimRight(...,"/")，不再补尾 | 与契约去尾一致。Android ServerAddress为相对路径拼接主动加单个尾斜线，属于不同内部用途 |
| 秘密文件 | cmd/talkie/main.go/readSecret：普通文件、Perm()!=0600则拒绝、最大4096bytes、io.ReadAll、拒空 | 精确0600检查已实现；本任务不创建秘密或运行CLI |
| me/logout/WS Upgrade过期 | Store.Authenticate保留对sessions.expires_at的读取，已存在有效账号记录且expires<=now时返回ErrExpired；http.go/authError映射401 SESSION_EXPIRED；me/logout与hub.registerWS均调用 | 源码路径符合。WS请求须先满足Origin/子协议等握手前置条件，否则可先返回400/403；未发真实HTTP |
| 无效/撤销/停用/替换的token | Authenticate成员表连接要求u.enabled=1；无记录、长度无效等返回ErrAuth；新登录替换旧会话，停用/改密/kick删除会话 | 返回401 UNAUTHORIZED；不把已删除/停用记录伪装成可识别过期。初始化不再清理成员过期行，以保留过期码区分；后续清理策略需同步这项可观察语义 |
| 活跃WS到期 | hub.sweepLocked/handle比较peer.expires，closeLocked(...4001, session_revoked/EXPIRED)；媒体也检查到期 | 符合EXPIRED/4001；心跳失联/连接关闭可能先发生，无法保证已断连接收到最后消息。未运行到期计时 |
| 账号启停方向 | http.go/memberView为disabled=!u.Enabled；adminUpdateUser以*bool disabled转换enabled=!disabled；普通User隐藏Enabled | false/true与未提供字段可区分，源码与契约匹配；真实HTTP/DB双值测试留实现方 |
| 账号撤销与角色 | requireAdmin只读talkie_admin+admin_sessions；成员API/WS用Bearer+sessions；updateAccount/kick/login/logout串接Hub关闭和token撤销 | 角色不靠自报role；DISABLED/PASSWORD_RESET/KICKED/REPLACED/LOGOUT源码路径存在；并发/失败回滚尚未执行 |
| Cookie作用域 | adminPath固定base.Path去尾+"/admin/"；login/logout均设置talkie_admin、HttpOnly、SameSiteStrict、Secure=(base.scheme==https)、同Path；login MaxAge=8h，logout=-1，无Domain | 外部/talkie/admin/，本地/admin/，正式Secure；管理页fetch('api/'+path)，/admin重定向到同前缀。反代和浏览器cookie行为本任务未验证 |
| CSRF/TOTP | 管理login要求配置origin；已登录写操作校验Origin+X-CSRF-Token；TOTP6位、30秒、±1窗，存储counter防重放 | 源码存在完整路径；未验证验证器/浏览器/真实时钟偏差或重放 |

## RemoteAddr与账号限速的确定范围

`http.go/loginKeys`只从后端`r.RemoteAddr`提取IP；独立键为`kind:ip:<ip>`与`kind:user:<username>`，kind为user或admin。两个维度任一失败计数达到5，后续尝试429/RATE_LIMITED、Retry-After=60；第五次失败本身可为401。各键自首个失败开始的一分钟窗口到期，成功不会主动清零；allowed与fail不是一个覆盖整次密码校验的原子锁，所以不宣称并发下严格只校验5次。内存记录达到4096时也可能保守拒绝。

同账号跨来源IP累计独立账号额度；同IP跨账号累计共享IP额度。经同一Nginx代理、后端RemoteAddr相同（通常127.0.0.1）的家庭成员共享该IP的5次失败/分钟额度；user与admin之间不共享kind额度。这是本轮确认的保守范围，已经写入README，不再把“共享代理额度”列为未决接口设计。源码不读取Forwarded/X-Forwarded-For/X-Real-IP，不能靠这些头绕过额度，也不宣称按照真实外部客户端IP计数。实际代理来源与429并发行为仍需主会话验证。

## Android单轮ICE与Pion超时

| 项目 | 源码复核 | 当前状态 |
|---|---|---|
| 采集轮次 | RtcAudio使用GATHER_ONCE；localIce与remoteIce各为新建IceRound；close清理两者 | 旧GATHER_CONTINUALLY差异已解决 |
| 描述与候选顺序 | 本地offer成功后localIce.ready；remote description成功后remoteIce.ready；ready前缓冲包括null的有序队列 | 不把EOC抢到候选前面；实际native回调顺序未运行 |
| 去重/限制/结束 | IceRound对mid+mline+candidate去重；最多256个独立非null候选；重复null返回DUPLICATE，null后非null返回AFTER_END且不emit，关闭后CLOSED | 本地EOC后追加风险在源码中已阻断。AFTER_END在RtcAudio中被忽略但不会向网络或native投递，符合信令终止边界 |
| 远端null | Runtime把null传remoteCandidate；remoteIce记录终止；emit时仅非null调用native addIceCandidate | 旧“完全忽略null”结论已失效。native不接受浏览器null形式，所以不伪造空candidate；EOC在信令状态机生效，完整answer由setRemoteDescription处理 |
| 重连 | 每次重建RtcAudio/PC，generation过滤旧回调、IceRound.close清缓存 | 保持每个WS一个协商，不做ICE restart；未运行真实网络切换 |
| Pion ICE超时 | media.go中没有SetICETimeouts覆盖，保留Pion默认连接/保持超时 | 已恢复默认，不在文档猜测依赖版本默认秒数 |
| 独立话权时限 | Floor2500ms租约、1000ms客户端续约、MaxTalk60s；Hub50ms sweep | 不等Pion ICE失败才回收话权；本任务未测真实3秒内回收 |

## 17类信令与HTTP形状

`Protocol.kt`的必需字段表包含17个唯一type；7种客户端事件和11种服务端事件共享rtc_ice。离线检查对其字段表、双端分支字符串、README样例核对，字段仍为snake_case、request_id/lease_id，未发现新的名称分歧。

| 方向 | type | 已核对字段/语义 |
|---|---|---|
| C→S | client_state | listening、foreground、audio_ready，Go检查必填 |
| C→S | ping | seq；持有中request_id+lease_id，仅有效租约续约 |
| C→S | floor_request / floor_cancel / floor_release | 新UUID request_id；release还需lease_id；按实际socket绑定身份 |
| C→S | rtc_offer | sdp，Android发起，Go回复answer |
| C↔S | rtc_ice | candidate、sdp_mid、sdp_mline_index，包括显式null终止 |
| S→C | welcome / state | version/time、members、floor；welcome另含connection/self与1000/2500/60000；快照不能开麦 |
| S→C | floor_granted | request/lease/holder、granted_at_ms、lease_expires_at_ms、talk_deadline_ms、state_version |
| S→C | floor_denied / floor_cancelled / floor_revoked | request_id；denied带code；revoked带lease_id/reason/version |
| S→C | pong | seq/server_time_ms；有效续约lease_id/lease_expires_at_ms |
| S→C | rtc_answer / error / session_revoked | sdp；code/message与可选request；reason及对应关闭码 |

HTTP登录仍为username/password/device_id，成功token/expires_at_ms/user(id/username/display_name)；me同样有user/expires_at_ms，logout204。健康status=ok/protocol_version=1。管理list返回users/floor，create201和patch200返回user，user显式含disabled/online；reset-password/kick/logout成功204。错误仍为error.code/message，成功JSON/no-store、管理Cookie相对前缀、成员/管理员凭据分离均有源码路径。源码中的内部floorId或Enabled变量名不是wire偏差；Android只读响应子集也不代表服务器字段缺失。

## 旧差异的当前处置

| 旧ID | 本轮状态 |
|---|---|
| A01/A02 | HTTP/管理/CLI/Dockerfile已存在，disabled双向反转正确；仅余运行验证 |
| A03 | PUBLIC_URL去尾已解决 |
| A04/A05 | GATHER_ONCE+双IceRound+Runtime传远端null已解决源码层风险；native真实时序仍待测 |
| A06 | TTL按本任务确认范围正式写入README，不再是未约定配置 |
| A07 | 仍为运行验证缺口，不能当作实现缺失或验收失败 |
| A08 | 精确0600已解决 |
| A09 | RemoteAddr及同代理共享IP额度已明确且不信转发头；保留实际反代验证 |
| A10 | me/logout/合法WS Upgrade过期SESSION_EXPIRED，活跃WS EXPIRED/4001已解决 |

本轮未发现尚未定稿的上述接口分歧，也未发现确定缺失的整项协议入口。未验证项单列：真实HTTP/WS状态与JSON、角色隔离、过期与撤销竞态、TOTP/CSRF/限速运行、真实ICE/媒体/音质、实际麦克风采集生命周期、60秒/3秒计时、浏览器前缀与cookie、Docker构建及UID10001卷写权限、双模拟器/真机、锁屏30分钟、无TURN特殊网络和端到端延迟；均不由本任务代跑。

## 可复现的离线命令

```sh
python3 docs/protocol/audit_source.py > docs/protocol/source_snapshot.json
python3 docs/protocol/check_contract.py
python3 docs/protocol/check_wire_samples.py
git diff --check -- docs/protocol
```

结果：全部成功；contract为20个JSON示例/17类信令，wire为19个信令样例/1个管理员形状/6个反例，以及7种客户端/11种服务端事件、17类Protocol与13个修正源码标记；git diff --check无输出、退出0。只读扫描不导入产品代码；wire检查使用离线正反例和快照字符串，不执行Go/Kotlin或联网，不证明实际wire行为。17880/7881/7882/9443始终保留给主会话，本worker没有任何监听需要释放。
