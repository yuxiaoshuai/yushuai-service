# online 联动架构约定（第七阶段）

日期：2026-09-17。开始下一阶段前先读本文、[协议](protocol.md)、[规则](game-rules.md)、[进度](progress.md)。前六阶段已将现有Canvas渲染/输入接入Java权威服务端；第七阶段完成集成回归、缺陷修复与部署整理。浏览器可完成2～4人邀请、准备、加载、战斗、结算和新局。复用每标签公共online连接，既有JS单机保留。实际测试与未验证边界见progress；没有部署生产。

## 现有工程与接入点

直接扩展 `C:\yushuai\work\A-Project\yushuai` 与 `C:\yushuai\work\A-Project-serve\yushuai-service`。第一阶段开工时前端为 develop、后端为 master，两边均有用户未提交修改；本阶段继续以真实文件和哈希为基线做增量修改。遵守已有 AGENTS.md/会话规则，禁止批量删除；未发现 `.codegraph/`，不自行建立索引。

已读取前端 package.json、package-lock.json、App.vue、router/index.js、caseData.js、CaseScreenHost.vue、auth.js、http.js，以及后端 pom.xml、JwtAuthFilter、JwtService、LoginResultService 和相关配置。保持 Vue 3、Vite、Vue Router、Element Plus、JavaScript 与必要 JSDoc；lockfile 锁定 Vue 3.5.24、Vue Router 4.6.3、Element Plus 2.14.1、Vite 6.4.2、plugin-vue 5.2.4，未升级依赖。后端保持 Spring Boot 2.7.15 / Java 8，沿用第一阶段加入的 spring-boot-starter-websocket。

`caseData.js` 在“优秀案例”之后保留同级 `Online联动`（大小写按用户本轮确认保留），仅含坦克，原案例不变。`/demo/tank-battle` 路由现在加载现有CaseScreenHost，传入caseId，后者的screenLoaders按TankBattlePage键懒加载；只有点击本地开始才动态导入LocalGameSession及本地引擎；NetworkGameSession在服务器确认本人成员关系和loading/playing/finished的match后才动态导入。通用registry只含标题、路径、人数2～4与机器人1～3/默认1等少量元数据。GameModeSelector先选自己玩/联机玩，自己玩再选机器人并开始；联机复用RoomLobby。接受邀请和返回房间走元数据路径加通用mode=online查询参数，公共online没有坦克路由或引擎依赖。App根级OnlineProvider继续持有一个标签页连接，本地暂停/退出不释放它。

## 身份与原有认证

浏览器先向同源 `POST /api/online/session` 发送 `Content-Type: application/json` 与空对象 `{}`，使用 `credentials: same-origin`。该路径不是 `/api/session`。只有该精确 POST 新增匿名豁免，其余已有 JWT 保护和旧业务白名单保留。Controller 另行验证精确 Origin、请求结构、重复敏感头与 cookie；MVC CORS 不替代 WebSocket 握手校验。

有登录 token 时，独立的 `src/online/session.js` 附加可选 `Authorization: Bearer …`。服务端复用真实 JwtService 验证签名、过期和账号信息，并经 SysUserService 检查账号存在、启用且未删除。无效 token 明确失败，不降级成访客；没有 Bearer 才按访客处理。online 不调用旧 http.js 的 401 自动跳登录逻辑，也不把 localStorage 资料当作在线身份。auth.js 仅增加 token 变化通知，原有登录/退出职责保留。

响应 JSON 只有 `player`、`wsTicket`、`expiresAt`；后者是本次票据到期的 Unix 毫秒时间，不是 cookie 到期。公开 player 只含 `playerId/displayName/identityKind`。访客和用户 ID 均由服务器随机生成；显示名使用“访客/用户+随机片段”，不读取可能含联系方式的用户昵称。账户在当前内存注册表内映射到稳定的公开 playerId，不承诺重启后永久保持。

服务器设置 `ONLINE_VISITOR` cookie：HttpOnly、默认 Secure、SameSite=Lax、Path=/、无 Domain。默认绝对有效期24小时，重新引导只写剩余 Max-Age，不滑动续期。cookie 与一次性票据均为32字节安全随机数的43字符 base64url 表示，内存注册表只保存它们的 SHA-256 摘要。cookie 不作为玩家可自行指定的 ID，也不能单独恢复账户登录。

每次引导发行最长30秒、仅可成功消费一次的 WebSocket 票据；到期还受当前身份期限限制。浏览器连接同源 `/ws/online`，构造子协议列表 `['online-v1', 'ticket.<43字符票据>']`。URL 不带查询参数，服务端只协商并响应 `online-v1`，不回显 ticket 子协议。握手原子检查并消费票据，同时绑定 cookie 摘要、精确 Origin、身份 generation 和到期时间；票据不进入 Vue 状态、URL、storage 或广播。

同 cookie 登录、切换账号或退出时，服务器递增 generation，使旧连接和未消费票据失效。每条已解析命令、pong 和每秒维护均检查绑定；失效连接关闭4001，前端清空旧身份/名单后重新引导。HTTP 401/403 明确停止自动重试；首次4001允许重新取票，尚未重新同步成功又收到4001时停止循环。HTTP CORS/反代层可能直接返回非 JSON 的403，前端先按状态码处理，不依赖错误体一定存在。

身份会话默认上限1024、未消费票据256、账户映射1024；到期清理在发行/消费时及每秒维护中执行。账号状态在 HTTP 引导时查库，活动连接的定期检查仅验证内存 generation/期限，不声称已实现实时数据库封禁推送。

## 前端模块边界

| 路径 | 实际职责 |
| --- | --- |
| `src/online/protocol.js` | 纯消息结构/方向校验，不建立身份或游戏权限 |
| `src/online/identity.js` | 公开身份白名单与字符串约束，不保留完整用户资料 |
| `src/online/session.js` | 独立 HTTP 引导、可选 Bearer、响应投影、同源 WebSocket URL |
| `src/online/transport/connection.js` | 原生WebSocket、ACK请求、无ACK临时send、消息/重置订阅、退避与代次隔离；临时命令不排历史，浏览器发送积压超过32KB断开重同步，不解释游戏规则 |
| `src/online/browserClient.js` | 每标签页单例与引用计数；组合 connection 与 lobby；提供非身份用途的 tabId；最后一个持有者释放时销毁资源 |
| `src/online/store/onlineStore.js` | 低频公开状态、snapshot/delta/revision、重复包处理和缺口同步；整批校验后发布 |
| `src/online/invite/inviteState.js` | 独立邀请 store，收发列表、终态去重、处理中 ID；只应用服务器状态，不在本地占席或改变过期状态 |
| `src/online/room/roomState.js` | 独立房间 store，成员/revision/selfControl/loading，拒绝旧版本与控制代数倒退 |
| `src/online/lobbyClient.js` | 无框架依赖的邀请/房间 API；重连只同步，创建/接受等待 ACK 与成员快照双确认，活动标签报告与通知分派 |
| `src/online/ui/OnlineProvider.vue`、`OnlinePlayerList.vue`、`InviteNotification.vue`、`RoomLobby.vue` | 根级连接持有、共享名单、通知与房间界面；用 shallowRef 消费低频状态，按需展开 |
| `src/games/registry.js`、`GameModeSelector.vue`、`modeOptions.js` | 游戏元数据与复用模式选择；没有引擎import；本地人数在UI与世界构造中分别校验 |
| `src/games/tank/TankBattlePage.vue`、`TankOnlineGame.vue`、`TankHud.vue` | 模式与路由生命周期、共享lease、真实房间/对局切换及低频HUD；单机暂停保留，联机不暂停整个房间 |
| `src/games/tank/simulation/rule-contract.js`、`rules.js` | 既有纯规则函数、深冻结规则/地图/本地参数和地图校验 |
| `src/games/tank/simulation/world.js`、`collisions.js`、`bots.js` | DOM/Vue/WebSocket无依赖的整数坐标世界、扫掠碰撞、稳定tick顺序、有限频率机器人 |
| `src/games/tank/renderer/canvasRenderer.js` | Canvas2D只读绘制坦克/墙/子弹/效果，DPR≤2，拥有ResizeObserver并释放 |
| `src/games/tank/input/tankInput.js` | 有焦点的游戏区域键盘意图与多指触屏输入，失焦/隐藏/取消/退出清空 |
| `src/games/tank/adapters/localGameSession.js` | 30Hz固定步长+RAF、最多补5步、5HzHUD上限、暂停/重开/释放；不获取online连接 |
| `src/games/tank/adapters/networkGameSession.js` | 传入公共client/roomStore，核对成员/match/epoch，资源确认、输入限流、完整恢复和释放；start/dispose/submitInput与本地接口一致，不拥有连接 |
| `src/games/tank/adapters/networkPresentation.js` | 服务器地图/地形校验与纯快照缓冲；100ms插值、32帧/2秒上限、无外推，不运行本地世界或预测权威结果 |

前端状态为 idle/connecting/open/reconnecting/closed。身份改变、断网、重连或释放时先递增本端 generation，再中止 fetch、移除旧 socket 回调并清定时器/ACK/公开状态，迟到的旧消息不能写回新身份。此 generation 是前端回调代次，不是房间 controlEpoch，也不能认证身份。

需要 ACK 的公共 request 使用原 requestId、原 payload 和原上下文，在同一连接按1、2、4秒间隔最多重试3次；第11秒仍无确认则结束等待。transport 最多32个在途请求，业务错误仅拒绝对应 Promise；FORBIDDEN、STALE_CONTROL、ROOM_FULL 等不关闭公共在线连接。断线立即拒绝待定操作，新连接不重放创建、接受、开始或离开；presence 恢复后同步 invite.sync 与 room.current。revision 缺口只发一次在途 online.sync，等 ACK 和完整快照后恢复显示。

`client.lobby` 提供 inviteStore、roomStore、createRoom、sendInvite、respondInvite、cancelInvite、setReady、leaveRoom、startRoom、claimControl、sync、getServerTime 和 subscribeNotifications。store 提供 getState/subscribe；邀请状态含 incoming/outgoing/processingIds，房间状态含 room/loading，均附错误码及 pendingTypes。createRoom 与接受邀请最多等待12秒，必须同时收到 ACK 与明确包含本玩家的对应房间快照后才 resolve({room})；ACK 和事件先后顺序均可处理。超时只重新同步权威状态，不换 ID 重做副作用。邀请 store 最多保留20条终态历史，不能从终态倒退为 pending。

通知只响应服务器 notify=true 的 pending 更新，并按 inviteId 去重；非通知标签照常更新列表。ElNotification 使用 VNode/text 渲染发送者和游戏标题，duration=0，提供接受/拒绝；关闭只收起通知，未到期 pending 可从在线面板重新打开。通知到达不导航，只有点击接受的标签在双确认后导航；其他标签显示“返回房间”入口。估算服务器时间使用 welcome.serverTime 加 performance.now 单调经过时间，仅用于显示和禁用过期按钮，服务器仍决定有效期。焦点/可见性事件以100ms合并报告 connection.activity，不使用 mousemove 洪泛或 tabId 自选通知接收者。

网络、无明确拒绝语义的HTTP500/502/503/504及暂时容量错误按1秒起的指数退避加抖动重连，普通间隔最多30秒，服务器 retryAfterMs 可要求更久；离线时停止计时，恢复网络后重新引导。HTTP 引导、客户端 hello 和在线同步快照各有10秒等待上限；活性计时使用 performance.now，服务端使用单调时钟。

依赖只能由游戏/适配器指向通用online。公共online不导入坦克规则、模拟或渲染。当前本地高频世界、子弹、输入、效果保存在会话闭包和普通对象/Map中；Vue仅用shallowRef接收低频HUD，不接收整个世界。自己玩为1真人加1～3对手机器人；联机为2～4真人，不补机器人。在线权限、席位、命中、生命与胜负仍须由服务器决定。本地结果只表示离线练习；JS和Java共享规则/JSON向量，不共用运行时引擎。

本地输入只有游戏操作区域中的非表单/导航目标才拦截WASD、方向键和空格；最后按下的方向优先，不斜行。失焦/隐藏暂停并清空键盘、指针及提交意图，回来必须显式继续。手机方向与开火可多指并用，pointercancel/lostpointercapture释放各自指针。本地暂停不停止online心跳或清房间状态。退出/路由卸载/HMR取消RAF、清输入监听与ResizeObserver，迟到回调通过代次检查失效；重复dispose幂等。

## 后端模块与并发

根包 `com.yushuai.yushuai_service.online`：

| 包/类 | 实际职责 |
| --- | --- |
| `config/OnlineProperties` | 精确 Origin、cookie 安全策略与身份容量/期限配置及启动校验 |
| `identity/OnlineSessionController`、`OnlineIdentityService` | HTTP 引导、真实JWT校验、访客/账户映射、一次票据、generation失效和有界内存注册表 |
| `transport/OnlineHandshakeInterceptor` | 精确Origin、cookie及票据校验；只保存服务器 principal，不保存请求头 |
| `transport/OnlineWebSocketConfig`、`OnlineWebSocketHandler` | 注册 `/ws/online`、容器限额、协议协商与短回调分派 |
| `transport/OnlinePresenceCoordinator` | 连接生命周期、hello、订阅/同步、请求收据缓存、速率、心跳、定时清理；向 LobbyCoordinator 分派业务，不承载游戏模拟 |
| `transport/BoundedSessionSender` | 有界串行发送；未发送的周期快照可合并，控制消息保持FIFO屏障；持续拥塞关闭，关闭I/O使用独立执行器 |
| `presence/PresenceRegistry` | 按playerId聚合已hello的连接、唯一身份增删和revision |
| `protocol/` | 共用JSON契约的结构校验；结构合法不等于业务有权 |
| `lobby/LobbyCoordinator` | 邀请/房间原子业务、权限、活动连接选举、控制接管、加载与离线期限；不执行网络 I/O、查库或坦克模拟 |
| `invite/InviteRegistry`、`room/RoomRegistry` | 有界邀请历史、房间记录及全局玩家席位索引；由同一协调锁拥有 |
| `game/GameCatalog` | 可信游戏标题、人数和加载元数据：tank-battle / 坦克大战 / 2～4人 / tank-v1 / arena-v1；不加载游戏引擎 |
| `game/GameSession`、`GameSessions` | 通用会话接口与可信工厂边界；大厅/transport只依赖接口，只有工厂选择具体引擎 |
| `game/GameRuntime` | 共享有界工作池，每局最多一个待运行任务；定时提交、推进和发布分离，不为每间房创建线程 |
| `game/tank/TankWorld`、`TankRules`、`TankMap`、`TankGeometryContract` | 独立Java整数世界、版本规则/地图、连续碰撞、射击/伤害及胜负，无网络/数据库依赖 |
| `game/tank/TankInput`、`TankSnapshot`、`TankResult` | 合法意图、脱离可变世界的快照和单次权威结算 |
| `game/tank/TankGameSession` | 每局短锁串行化控制代数、资源就绪、最新输入、30Hz推进和15Hz快照；输入250ms失效、最多补3tick、结束释放可变世界 |

连接注册/移除、presence revision、邀请终态、席位索引、控制代数和对应消息入队共享同一 monitor；网络 I/O 不在锁中。先完成一批事件/revision N入队，再处理发送失败造成的移除/N+1。命令结果先写幂等收据，再为请求连接排 ACK/error，随后排业务事件；丢失 ACK 不会重复占席或递增 epoch。重复命令复制原结果，并补发该连接当前可见的邀请/房间及游戏恢复状态，不重跑写操作；旧game.recover请求不能读取另一个match。

邀请 pending 不占席；接受时在同一 monitor 内检查接收身份、期限、waiting、容量和全局占用，然后落位并转 accepted。一个 playerId 在所有未关闭房间中最多一个席位，离线保留也计占用。并发争最后席位只有一人成功；同人同时接受多个邀请也只进入一间房，其他 pending 按 room_full/player_busy 取消。可信 GameCatalog 决定标题与人数边界，不信任客户端传标题或席位。

waiting 房主离开或断线保留到期时，所有权交给剩余成员中 seat 最小者；取消旧房主发出的 pending，reason=owner_left。没有剩余成员才关闭，reason=empty。普通成员离开只清其席位。部分标签关闭不移除玩家席位；最后一个已hello标签关闭即从公开名单删除，房间内在所有已认证连接都断开时置 connected=false、ready=false，保留席位30秒，期限不因为旧 tabId 而延长。waiting/loading/finished的在线成员公开状态为in_room，playing成员为playing，其他在线玩家为available；不在公开名单保留假的 away 人数。

所有invite/room/control命令及缓存重放先验证已订阅；connection.activity只需完成hello。同玩家多标签同步房间，但只有 selfControl 指定连接能 ready/leave；send/cancel/start 还要求房主。control.claim 明确接管已有活控制端并增加 epoch；room.current/sync 在没有活控制连接时可给恢复连接控制权，已有活控制端时只读。通知接收者由服务端按活动状态优先、服务器活动序号最近者从收件玩家已订阅连接中选择，最多一个 notify=true；其余标签同步状态，终态对双方所有已订阅标签同步。

start原子检查2～capacity人、全员connected且ready，经可信工厂创建唯一matchId、seed和初始世界，再进入loading并取消pending（room_started）。15秒期限不因重连重置；只接受当前控制连接携带匹配rulesVersion/mapId的game.loaded，全员当前控制端就绪后共同进入playing，先发tick0快照。loading控制切换必须重新loaded；超时/成员离开明确关闭，无胜者。

每个TankGameSession拥有自己的monitor，输入/控制变更与世界推进按该局串行处理。GameRuntime在全局大厅锁外推进，tick不查库、不入网络队列、不调用外部回调。推进完成后释放会话锁，发布阶段才进入全局协调锁并重新投影当前控制状态，避免接管间隙发布旧epoch。锁顺序为全局协调锁→会话短锁，没有持会话锁回调大厅的反向路径。

模拟使用单调毫秒×30累积整步，每1000单位推进一个tick，单次最多补3tick并丢弃超额积压。网络输入仅更新最新方向/开火意图，不能推进世界；有效意图250ms未更新、控制断开/切换时归零。输入序号按epoch递增，控制变化重置序号但保留每玩家20Hz限流窗口，不能靠换标签绕过限制。身份、成员、match、控制连接/epoch和存活状态均由服务器校验。

playing房主与其他成员适用相同物理和掉线规则。正常离开立即移席并将淘汰交给下一tick；断线30秒内仍会受伤，恢复返回实际生命和地形，不复活。最终结果只发布一次，终局释放可变世界和输入，保留不可变快照/结果30秒供恢复；到期、空房间、加载取消或模拟异常释放会话。异常以room.snapshot.closeReason=server_error关闭，不伪造胜者。

身份注册表使用独立短锁，JWT/账号查询不在注册表锁内。每秒先在 presence 锁外清理身份到期，再维护连接、邀请、房间与缓存；业务命令前清理失效 principal，避免旧身份仍被视作目标在线或有控制权。

## 实际限额与资源释放

| 参数 | 当前值与来源 |
| --- | --- |
| 在线身份/连接/每身份连接 | 64 / 256 / 4，`online-config.v1.json`；未hello连接也占接入容量 |
| 普通命令/输入 | 每连接普通命令10条/滚动1000ms，文本ping独立2条；输入独立20条，另按玩家跨控制epoch限制20条/滚动1000ms |
| 心跳 | 服务器主动WS ping每10秒；30秒无有效新文本/pong清理；每秒维护，均使用单调时间 |
| hello期限 | 服务端连接建立后5秒，`OnlinePresenceCoordinator.HELLO_TIMEOUT_MS` |
| 文本帧 | 32768 UTF-8字节；JSON校验器与容器限额共同执行；不支持二进制业务帧 |
| 发送执行器 | 8线程、256个待执行任务；超过容量拒绝，不创建无限线程/队列 |
| 每连接发送邮箱 | 最多32条待发送消息且最多262144字节，另可能有1条正在发送 |
| 发送公平性/超时 | 每批8条；排队或在途达到5000ms判拥塞，1秒维护检测，明确1013关闭；Tomcat发送同样设5000ms超时 |
| 独立关闭执行器 | 2线程、256任务；关闭未完成仍计连接容量，拒绝提交时保留有界待重试状态，不让模拟线程执行close |
| 游戏调度 | 2工作线程、64待执行任务；每会话最多一个任务，实际房间记录总上限64；5ms调度唤醒按单调经过时间积累30Hz步长 |
| 游戏时序 | 30Hz模拟/15Hz快照/20Hz输入/250ms输入租期；单次最多追3tick；finished保留30000ms |
| 已接受控制命令幂等 | 120秒、每玩家最多256项、最多256个缓存所有者；满时拒绝新命令，不提前丢掉窗口内结果 |
| 邀请数量/冷却 | 每人最多5条发送 pending、5条接收 pending；同 sender/target/room 合并；新邀请冷却2000ms |
| 邀请期限/历史 | pending 30000ms；终态保留120000ms；全局最多1024条，含保留历史 |
| 房间容量/保留 | 最多64条房间记录，含关闭历史；关闭后按120000ms请求缓存窗口清理；每玩家全局最多一席 |
| 离线/加载期限 | 席位保留30000ms；loading最多15000ms，均使用单调时间 |

人数、心跳、命令和缓存基本值来自 `online-config.v1.json`；发送/hello边界是 `OnlinePresenceCoordinator` 与 `BoundedSessionSender.DRAIN_BATCH_MESSAGES` 的公开常量。以上是实现限制，不是已测吞吐量或延迟保证；尚无生产负载、长时间弱网或多节点性能结论。

组件最后释放/HMR时会关闭单例、取消重连/ACK/心跳/成员确认/通知到期定时器、移除活动与popover监听并清公开及房间/邀请状态。通知卸载释放自己的实例，不关闭其他业务通知。后端连接失效时幂等移除注册，再在锁外关闭socket；服务关闭时先停止游戏调度/工作池，再停止维护、清会话/邀请/房间/缓存，异步关闭连接并释放发送和关闭执行器。协调器在所属ContextClosedEvent中先于Tomcat停止释放资源，@PreDestroy为幂等兜底；锁外等待发送执行器最多6秒，超时shutdownNow再等1秒，并保留中断状态。具体验证结果见progress。协议错误通常先排安全error再关闭；容器提前拒绝大帧时可能只有关闭码。身份失效直接关闭4001，不先发阻止重新引导的AUTH_REQUIRED消息。

首版只运行单JVM内存注册表。进程重启不恢复cookie映射、票据、presence、邀请、房间或幂等缓存；旧cookie重新引导为新的访客，账户须再次携带有效JWT。房间和对局不承诺跨进程恢复，旧matchId/controlEpoch不能复用，不引入Redis、消息队列或其他服务。

## 本地与生产接入要求

配置前缀为 `yushuai.online`。`allowed-origins` 必须是精确源，不能含通配符、路径、查询或片段；未配置时仅允许 `http://localhost:5173`、`http://127.0.0.1:5173`、`http://localhost:9090`、`http://127.0.0.1:9090`。非本机源必须HTTPS。`cookie-secure` 默认true；本地HTTP联调可显式false，但只允许整个白名单都是localhost/127.0.0.1的HTTP源，不允许用它绕开生产HTTPS。

身份配置还包括 `session-ttl-ms`（默认86400000，上限同值）、`ticket-ttl-ms`（默认30000，上限同值）、`max-sessions`（默认/上限1024）、`max-tickets`（256）、`max-accounts`（1024）。期限不得小于1000ms，票据期限不得长于会话；容量至少1。生产应显式配置真实HTTPS `allowed-origins`，保留Secure；配置错误在启动时失败，不自动放宽来源。

前端始终请求同源 `/api/online/session` 和 `/ws/online`。本地Vite新增 `/ws` Upgrade代理到9090并保留浏览器Origin，已有API代理保持。未来生产反代须把同源 `/api` 与 `/ws` 转发至同一后端，正确保留Upgrade/Connection和真实Origin；不可通过重写Origin代替校验。cookie无Domain且Path=/，应由站点同源响应设置。

应用、反代与观测系统不得记录 Cookie、Authorization、Sec-WebSocket-Protocol或含wsTicket的响应正文；不要启用会输出请求头/正文的DEBUG/TRACE请求日志。URL不传凭据，日志要求同样适用于排障和录制。HTTP CORS基础设施返回plain403是允许的拒绝行为。

## 合约与本阶段边界

前端 `docs/online/contracts/` 是合约编辑源；后端文档留副本，运行协议/规则/配置在 `src/main/resources/online/contracts/`，样本/向量在 `src/test/resources/online/`。修改后运行前端 `node scripts/check-online-contracts.mjs <后端绝对路径>` 逐字节比对16项副本。当前为35种消息、157份共享合法/非法样本；协议 version=1 尚未生产发布，第五阶段扩展同一开发版本，第六阶段沿用消息结构。finite schema只实现类型、枚举、范围、数组、对象与引用，不声称完整JSON Schema。已发布协议的破坏性调整及已发布规则变更应分别新建版本。

本轮完成浏览器网络适配器，不改Java物理/权限或协议消息结构。网络会话只从roomStore和认证self确定本局，URL不会授权；开始由服务器共同tick0确认。输入onChange及时排队，至少50ms间隔、每滚动秒最多20条、100ms保活，与RAF无关。普通ACK命令与临时输入分开；断线清意图/序号和待发送定时器，不保留操作历史。离线只读画面保留，公共online照常退避重新取票；只有完整恢复包、原身份/席位/match与新epoch一致才启用操作。2秒缺帧停止输入并获取完整状态，客户端最长35秒恢复等待后返回大厅，不自动创建房间。

本人及其他坦克/子弹统一使用服务器带时间的快照插值，本期不启用可选的移动预测。32帧/2秒缓冲，默认100ms显示延迟，无速度外推；旧tick/旧局丢弃。地图来自服务端staticMap，完整毁砖集合自愈跳帧，规则/地图/地形非法时重同步或提示刷新。命中/生命/毁墙/结果只呈现服务器数据；特效仅根据权威变化产生，最多64个/400ms。高频状态保留普通JS闭包，Vue仅接收200ms节流及关键变更即时HUD。

多标签只读端必须显式control.claim，按钮本身不能授予控制；包括结算页也保留接管入口。失焦/隐藏提交中性输入，受同一限流约束，服务器250ms兜底；隐藏只停本标签RAF，回来重新同步。正常离开等待ACK及对应room.left后清本局资源/关联，不关闭根级online。再玩一次离开旧局、创建新waiting房间，重新邀请/准备后生成新matchId，不替其他成员自动加入。

ACK、资源懒加载和页面回调都有代次/销毁检查；dispose释放RAF、输入/焦点/可见性/ResizeObserver、订阅和定时器，HMR也释放会话。没有引入新协议栈、引擎或运行服务；后端本阶段仅为隔离浏览器测试增加可选端口。


## 集成验收和运维边界（第七阶段）

前六阶段已按真实工程集成回归；实际覆盖、失败修复及环境限制见[进度](progress.md)与[覆盖矩阵](acceptance.md)。本轮不扩展玩法、不升级依赖、不部署生产。

新增VITE_ONLINE_ENABLED构建期开关和yushuai.online.enabled后端启动期开关，默认true兼容既有部署。前端禁用时公共client即使被游戏路由取得也不发起接入；后端禁用时在session、握手和身份服务层拒绝并停止online定时调度。前端开关不是服务器权限，不替代后端限制。其他业务HTTP/鉴权和单机继续沿用。

网络资源模块导入在页面层有15秒等待上限，native import不能被强行取消，故销毁取消自己的等待并以代次丢弃迟到模块；已建立会话仍由NetworkGameSession管理断线只读/恢复。房间/身份失效、操作ACK和懒加载相互竞争时，不能让旧回调重开循环或阻断正常离开。loaded/recover的迟到ACK不能撤销已收到的权威状态；完整恢复期间普通快照不能抢先授权，节流不会跳过收回操作许可。

短时负载使用显式测试上下文与test-only观察器，生产不引入调试接口、高频日志或测量HUD。实际32空闲连接、8活跃双人房间、10次生命周期结果见[负载记录](load-testing.md)，不是状态上限或生产并发承诺。仍然单实例内存，重启丢局，不能宣称横向多实例共享。

部署/回滚/第二小游戏步骤见[操作说明](operations.md)，敏感配置及旧依赖待维护项见[安全记录](security-review.md)。独立Nginx示例仅供人工合并审核，不代表修改过生产。正常构建不包含测试模块清单或高频调试输出；显式audit构建确认首页不静态加载坦克引擎。
