# Online 协议 v1

第六阶段补充（2026-09-17）：JS网络适配器已接入Java权威协议，浏览器可完整战斗到结算。仍为35种消息和157份共享结构样本，本阶段不新增消息字段。JS本地结果不发送为联机结果；tileId只用于地图碰撞排序，destroyedBricks仍使用brickId。

版本：1，尚未生产发布；第五阶段在同一开发版本增加必填地图、服务器时间、地形版本和恢复控制字段，35种消息、157份共享合法/非法结构样本。网络客户端使用同版字段，资源就绪确认同时包含rulesVersion和mapId。传输固定为原生WebSocket与Spring Boot WebSocket，不使用STOMP/SockJS/Socket.IO。完整字段/范围/未知字段策略见[protocol.v1.json](contracts/protocol.v1.json)，样本见[protocol-fixtures.v1.json](contracts/protocol-fixtures.v1.json)。结构校验不授予业务权限；服务器另校验身份、房间、match和控制连接。

## HTTP身份引导与WebSocket握手（已实现）

1. 浏览器向同源 `POST /api/online/session` 发送 `Content-Type: application/json`、正文 `{}`，并使用 `credentials: same-origin`。这是精确路径，不使用 `/api/session`；服务端只为这一精确POST新增匿名豁免。正文只允许空对象，最多读取256个字符；重复敏感头、同名cookie或非空/非JSON正文拒绝。
2. 可选 `Authorization: Bearer …` 使用现有JwtService进行真实验证，并检查账户存在、启用、未删除和token期限。无Bearer时使用访客；有但无效时返回401，不降级为访客。成功响应200的JSON严格为 `{player:{playerId,displayName,identityKind},wsTicket,expiresAt}`。expiresAt为这张票据到期的Unix毫秒，客户端不根据自身墙钟延长或决定其有效性。
3. 响应设置 `ONLINE_VISITOR`：HttpOnly、Secure默认true、SameSite=Lax、Path=/、无Domain。默认绝对期限24小时；重复引导返回剩余Max-Age，不滑动续期。cookie和票据原值各为32字节随机数的43字符base64url字符串，服务端只用SHA-256摘要索引有界内存表，响应禁止缓存。
4. 新票据最长30秒，若当前身份更早到期则缩短。浏览器调用 `new WebSocket(sameOriginUrl, ['online-v1', 'ticket.<43字符票据>'])`，sameOriginUrl固定为同源 `/ws/online`，按页面协议选择ws/wss，禁止查询参数。握手校验单个精确Origin、cookie、票据所属generation及期限，并原子消费一次；并发消费最多一个成功。仅协商返回 `online-v1`，不回显ticket子协议。cookie或tabId都不能单独完成身份认证。
5. WebSocket成功后5秒内发送connection.hello；服务器生成新的connectionId并回welcome。welcome只向本连接发公开身份。完成hello后加入按playerId聚合的presence，随后subscribe取得ACK和全量列表；连接存在但未hello时不进入公开名单，仍占接入容量。

Cookie关联浏览器访客能力，账户身份仍须在每次引导携带有效Bearer。登录、换号或无Bearer退出使该cookie对应的generation递增，旧连接和未消费票据失效；同账户在当前进程内可聚合不同浏览器连接，但不会广播账户主键、手机号、邮箱、IP、昵称资料、凭据或tabId。公开显示名由服务器生成“访客/用户+随机片段”。

服务器在每条合法结构命令、pong及每秒维护时检查当前绑定。身份失效只关闭4001，前端先清旧身份/名单，再有限地重新HTTP引导和取票；HTTP401/403停止自动重试。尚未完成新快照又连续收到4001时也停止循环，等待用户操作。CORS或反代可能先返回plain403而没有JSON错误体；前端以HTTP状态为准。应用返回的错误体为 `{code,message,retryable,retryAfterMs?}`，不包含原请求、JWT、票据或栈。

精确来源配置为 `yushuai.online.allowed-origins`；默认仅localhost/127.0.0.1的HTTP 5173、9090。生产必须显式配置真实HTTPS源，`cookie-secure`保持默认true；false只允许整个白名单均为loopback HTTP。反代须保持同源 `/api`、`/ws`、Upgrade和浏览器Origin，不记录Cookie、Authorization、Sec-WebSocket-Protocol及含票据的响应正文，不开启会输出请求头/正文的DEBUG/TRACE日志。详细容量和配置校验见[架构](architecture.md)。

## 当前连接、在线状态和关闭行为

- 每连接普通命令滚动1000ms最多10条，hello前也适用；文本connection.ping有独立2条/秒预算；game.input独立20条/秒，并在会话内按玩家保留跨epoch的20条/秒预算。超限丢弃，并最多每秒返回一次RATE_LIMITED。服务器另每10秒主动发WebSocket控制ping，浏览器原生pong或有效新文本刷新活性；30秒失活即清理。维护周期1秒，活性用单调时钟，不受客户端时间或tabId影响。
- 单玩家多标签只有一个presence。部分已hello连接关闭不删除仍在线的玩家；最后一个已hello连接关闭或判失活时立即移除并增加revision，不以30秒房间保留伪造在线人数。房间席位另行保留：所有已认证连接断开时 member.connected=false、ready=false，30秒内同身份可恢复；部分标签关闭不丢席位。公开状态当前为available、in_room或playing，不广播away占位。
- 在线快照/增量按服务器协调锁顺序入队。subscribe/sync先ACK再snapshot；一轮revision N增量全部入队后，才发布本轮发送失败导致的移除/N+1。旧或重复revision不重复应用，缺口触发一个在途sync；收到ACK后的新完整快照再恢复显示。
- 发送使用8线程、有界256任务队列；每连接FIFO最多32条/262144字节待发送，另可能有1条在途。每批最多8条后重新排队，不能持续独占发送线程。同房/同局未发送的周期快照可合并，不能越过普通控制消息屏障；tick0/终局快照不可合并。同步/异步发送超时配置5秒；在途或排队达到5秒由每秒维护判为拥塞，明确1013断开并要求重连同步。关闭使用独立2线程/256任务执行器，关闭未完成仍计容量；不在模拟或全局协调锁下做网络I/O。这些是保护边界，不是吞吐或延迟实测数据。

| 关闭码 | 当前含义与客户端处理 |
| --- | --- |
| 4001 | 身份generation或期限失效；清状态后重新引导取票，HTTP401/403或连续未恢复的4001才停止自动循环 |
| 1001 | hello或活性超时、服务关闭；网络可用时退避重连 |
| 1013 | 暂时容量不足、发送队列拒绝或持续拥塞；遵守服务器retryAfterMs并退避 |
| 1002 | JSON/协议版本错误；停止自动重试 |
| 1003 | 不支持二进制业务帧；停止自动重试 |
| 1008 | 消息结构、方向等策略错误；停止自动重试 |
| 1009 | 帧过大；停止自动重试，容器可能在Handler前直接关闭而来不及返回error |

其他异常断线按暂时网络故障退避。前端重连间隔从1秒指数增长、带抖动，通常封顶30秒，服务器retryAfterMs可要求更久；离线时暂停。每次重连都取新票据，不复用已消费票据。根级连接所有者释放/HMR时取消请求、监听、ACK和心跳/重连定时器；旧socket回调及异步fetch受本端generation隔离，不能写回新身份。

## 标识与权限来源

| 字段 | 类型、作用和生命周期 |
| --- | --- |
| playerId | 服务器生成的公开不透明 ID；唯一玩家身份，多个标签/连接归属于它；不等于账户主键，不含联系方式 |
| connectionId | 每次成功握手重新生成的连接 ID；仅私发本人的 welcome/控制状态，不能证明玩家身份 |
| tabId | 每标签 sessionStorage 中生成的客户端随机 ID；可伪造/重复/因复制标签而相同，只辅助诊断，不用于认证、抢占或计席位 |
| roomId | 服务器生成的房间 ID；从 waiting 到 closed 不变；一个 playerId 最多占一个未关闭房间的一个席位 |
| matchId | 进入 loading 时服务器新建，本局唯一，绝不复用；新局新 ID，旧局输入不能作用于新局 |
| controlEpoch | 每个房间内每名玩家的服务器控制代数；有控制权时从1开始，控制切换/恢复严格递增；0只允许出现在无控制权的 selfControl |
| inviteId | 服务器生成的单次邀请 ID；终态不可复活 |

所有 ID 都是 1～64 个 ASCII 字母、数字、下划线或短横线，完整匹配；推荐随机 UUID，不把任何凭据编码为 ID。controlEpoch、revision、serverTick、毫秒时间戳均为不超过 9007199254740991 的非负数学整数，controlEpoch 上述情形须为正。inputSeq 为 1～2147483647，按 `(matchId, playerId, controlEpoch)` 单调递增；新 epoch 从1重新开始。快照中 lastInputSeq=0 表示尚无应用过的输入。

服务器从经过一次票据验证的握手principal取playerId，并绑定connectionId，绝不相信客户端声明身份。更改房间须核对roomId、epoch及当前连接是否为该玩家的控制连接；知道epoch本身不授予权限。已有活控制连接时其他标签只读，须明确control.claim接管；无活控制连接时room.current/sync允许恢复连接自动接管并递增epoch。同一控制连接重复claim不递增。控制变化通知该玩家全部连接，各连接的canControl不同。tabId相同不能复用旧连接权限。内部身份generation、前端回调generation与controlEpoch是不同概念。游戏输入另校验matchId；接管/断开立即清旧意图，新epoch重置输入序号。每名玩家仅保留最新合法输入，不积压移动指令。

## 消息信封

```json
{"version":1,"type":"game.input","requestId":"req_10","roomId":"r_1","matchId":"m_1","controlEpoch":2,"inputSeq":10,"payload":{"direction":"up","fire":true}}
```

| 字段 | 约束 |
| --- | --- |
| version | 必填整数1，未知版本拒绝，不猜测兼容 |
| type | 必填、下面表格中确定的类型；未知类型拒绝 |
| requestId | 每条消息均包含。客户端命令为1～64字符 ID；服务器事件为 null；welcome/pong/ack 回显原 ID；error 在无法关联请求时允许 null |
| payload | 必填对象，允许空对象 `{}`，禁止以 null/数组替代；内层字段同样严格白名单 |
| roomId / matchId | 仅表格标记需要时出现，并且必须包含；不适用消息带上这些字段也拒绝 |
| controlEpoch / inputSeq | 同上；只表示控制代数/输入顺序，不是客户端决定的世界时间 |
| serverTick | 仅服务器游戏快照/结算/恢复事件包含，按本局从0开始；客户端不能声明它来推进模拟 |

单条完整文本帧最多 **32768 UTF-8 字节**（包括 JSON 标点与空白），二进制业务帧不支持。字符串长度按Unicode码点计算，ID另受ASCII约束；displayName为1～24码点，错误说明1～160码点。当前发行器使用服务器生成的公开名，前端公开身份投影拒绝控制字符，按文本渲染。数值不接受字符串化数字；1与1.0按同一整数处理。重复JSON key遵循原生JSON.parse/Jackson tree的最后值语义，两端检查最终对象；客户端仍必须生成唯一key，不做签名规范化或用未校验原文决定权限。

接收顺序：字节上限→JSON解析（含尾随token拒绝）→根对象→version→type→方向→信封/字段校验→身份绑定与到期维护→连接阶段、限流和订阅检查→请求收据检查或邀请/房间/控制权限校验。game.input走独立速率和序号通路，不写控制命令收据缓存。解析接口JS `parseMessage(raw, direction)` / Java `parse(raw, direction)`包含字节检查；对象校验接口仅检查结构。direction由调用方固定为本端应接收方向，不从消息读取。

在线人数配置最多64个不同 playerId，最多256条连接、每人最多4条；满时明确 CAPACITY_REACHED，不能悄悄截断列表或显示假人数。snapshot players、delta upserts 和 removedPlayerIds 每项列表均最多64，最大合法字段和转义昵称也必须容纳在32KB内。房间 members/tanks/scores 最多4；子弹最多64；已毁砖最多256。所有其他精确上限见机器合约。后续扩容须一起修改帧预算与测试，不能只增加人数。

## 消息、方向与授权表

记号：C→S 为客户端命令，S→C 为服务器私发/广播。R=roomId，M=matchId，E=controlEpoch，Q=inputSeq，T=serverTick，标记字段均必填。普通命令成功返回 ack，发生错误返回 error；特殊响应和输入的确认方式单独注明。下面“成员/房主/控制端”一律由服务器状态判定。

所有invite/room/control/game客户端命令要求已订阅，connection.activity完成hello即可。game.loaded/input/recover均执行真实服务端权限和状态校验；身份失效直接关闭4001，不继续业务或回ACK。

| type | 方向/上下文 | payload 与作用 | 权限/确认 |
| --- | --- | --- | --- |
| connection.hello | C→S | tabId:ID | 已通过会话握手，连接首条；welcome确认；重复同请求只回原welcome，不创建新身份 |
| connection.welcome | S→C | player:Identity, connectionId:ID, serverTime:ms, heartbeatIntervalMs:10000 | 仅该连接，回显hello requestId |
| connection.ping | C→S | {} | 已welcome，pong确认；不能以客户端时间续期身份 |
| connection.pong | S→C | serverTime:ms | 回显ping requestId |
| connection.activity | C→S | active:boolean | 完成hello即可；ack；活动顺序由服务器递增，不接受客户端时间或tabId作为选举依据 |
| online.subscribe | C→S | {} | 任意有效身份，包括访客；ack后全量snapshot，重复订阅不重复计人数 |
| online.sync | C→S | {} | 已订阅；ack后全量snapshot，用于revision缺口/重连 |
| online.snapshot | S→C | revision:int, players:Presence[] | 发给订阅者；按playerId聚合，整体替换 |
| online.delta | S→C | baseRevision:int, revision:int, upserts:Presence[], removedPlayerIds:ID[] | 同一订阅流；revision严格增加，base必须等于本地revision，否则丢弃并sync |
| invite.send | C→S R,E | targetPlayerId:ID, gameId:tank-battle | waiting房主的控制端；目标在线available、非本人、有可用席位，无跨游戏邀请；ack+双方invite.updated |
| invite.respond | C→S | inviteId:ID, accept:boolean | 仅收件玩家；accept时原子检查期限/房间/席位/玩家占用，成功者的当前连接成为控制端；ack+updated，接受成功再发房间snapshot |
| invite.cancel | C→S R,E | inviteId:ID | 仅原发送者且仍是该房间房主控制端；ack+updated |
| invite.updated | S→C | invite:Invite, notify:boolean | 仅邀请双方的已订阅连接；新pending至多一个收件连接notify=true，其他更新/终态为false |
| invite.sync | C→S | {} | 已订阅；ack+当前身份相关pending快照，不重弹通知 |
| invite.snapshot | S→C | invites:Invite[]，最多10条 | 仅本人相关pending；发送最多5、接收最多5，不包含他人邀请或终态历史 |
| room.create | C→S | gameId:tank-battle, capacity:int[2,4] | 已订阅、没有未关闭房间；没有botCount或客户端席位字段；ack+私发snapshot，创建者ready=false |
| room.ready | C→S R,E | ready:boolean | waiting的成员控制端，变更后ack+向全体成员发送snapshot |
| room.leave | C→S R,E | {} | 成员控制端；waiting移席/转交房主，loading关闭；playing移席并在下一tick淘汰，其他人继续；finished只移席；ack+本人room.left和成员snapshot |
| room.start | C→S R,E | {} | waiting房主控制端，2～capacity人且全部在线ready；ack表示已原子进入loading，不表示已playing |
| room.sync | C→S R | {} | 成员任意标签；ack+当前snapshot；无活控制端时恢复控制并增epoch；loading补loading，playing/finished补recovered |
| room.current | C→S | {} | 已订阅；不要求客户端记住roomId，ack+当前room.snapshot或room.absent；控制恢复与room.sync相同 |
| room.absent | S→C | {} | 当前身份没有未关闭房间；清客户端房间/加载引用 |
| control.claim | C→S R | {} | 成员明确接管；切换连接时epoch递增，ack+本人control.changed+room.snapshot；同控制连接重复claim不增epoch |
| room.snapshot | S→C R | revision, gameId, gameTitle:string[1,64], minPlayers:int[2,4], state, ownerPlayerId:ID/null, capacity, matchId:ID/null, members:RoomMember[], selfControl, closeReason:null/enum | 私发每个成员，各端selfControl不同；标题/人数来自可信GameCatalog，不向非成员泄露房间名单 |
| room.left | S→C R | reason:left/owner_left/disconnect_timeout/room_closed | 向被移出玩家全部连接发，清房间和游戏引用 |
| control.changed | S→C R | selfControl:{connectionId:ID/null,controlEpoch:int,canControl:boolean} | 只向该玩家全部连接私发；canControl按收件连接计算 |
| game.loading | S→C R,M | rulesVersion:tank-v1, mapId:arena-v1, seed:uint32, loadDeadlineAt:ms, serverTime:ms, staticMap:TankMap, players:[{playerId,seat:0..3}] | 锁定名单/静态地图；serverTime是本局初始化墙钟时间，重发保持原加载期限；不能自选规则/地图 |
| game.loaded | C→S R,M,E | rulesVersion:tank-v1,mapId:arena-v1 | loading成员当前控制端确认资源，ack；全员当前控制端完成后共同playing并发tick0快照；重复不重开世界 |
| game.input | C→S R,M,E,Q | direction:none/up/right/down/left, fire:boolean | playing且存活成员控制端；最多20Hz，不逐条ack，由快照lastInputSeq确认实际消费 |
| game.snapshot | S→C R,M,T | rulesVersion,remainingTicks:0..5400,serverTime:ms,terrainRevision:0..256,tanks,bullets,destroyedBricks | 15Hz权威快照；每tank含位置/方向/HP/alive/connected/epoch/lastInputSeq，毁砖始终全量 |
| game.finished | S→C R,M,T | reason:last_alive/timeout/no_survivors/aborted, winnerPlayerId:ID/null, tiedPlayerIds:ID[], scores:[{playerId,hp:0..3}] | 服务器单次结算；aborted保留枚举，当前模拟异常用room关闭server_error，不制造胜负 |
| game.recover | C→S R,M | lastServerTick:int | 验证同身份/保留席位/本局；tick仅同步提示，不授权倒带；ack后loading时补loading，playing/finished补recovered |
| game.recovered | S→C R,M,T | controlEpoch, selfControl, mapId, seed, staticMap:TankMap, snapshot:Snapshot, result:Result/null | 完整地图/当前实际世界/本标签权限；playing结果null，finished附原结果；controlEpoch须等于selfControl.controlEpoch |
| ack | S→C | acceptedType:受ACK命令类型, duplicate:boolean | 必须回显requestId；仅表示该命令已检查并提交，不保证稍后仍有席位或已开始游戏 |
| error | S→C | code:enum,message:string,retryable:boolean,retryAfterMs?:0..60000 | requestId回显或null，说明不含原帧/栈/用户资料/凭据 |

Identity={playerId,displayName,identityKind:guest/user}；Presence=Identity+status:available/in_room/playing/away。当前产生available/in_room/playing；全部已hello连接断开后直接移出presence，即便仍保留房间席位，也不公开away占位。away为保留枚举，当前不产生。RoomMember=Identity+seat/ready/connected。一人多个标签不重复占席位/人数。online revision与room revision各自独立，不可互相比较。在线store拒绝重复玩家、重复removed ID、同ID同时upsert/remove，忽略旧/重复revision，发现缺口则sync；房间store拒绝重复玩家/席位、超容量和缺少本人/房主的非关闭快照，并避免revision/controlEpoch倒退。

Invite={inviteId,roomId,gameId,gameTitle,sender:Identity,target:Identity,targetPlayerId,state,createdAt,expiresAt,reason}；target.playerId必须与targetPlayerId一致。gameTitle来自服务器GameCatalog，最长64个Unicode码点，身份显示名最长24码点。GameCatalog固定tank-battle标题“坦克大战”、人数2～4；当前客户端创建容量只能在该范围内。邀请pending时reason=null；终态reason包括accepted、declined、expired、sender_cancelled、owner_left、room_closed、room_started、room_full、player_busy。

服务器从收件玩家已订阅连接中优先选择active=true且活动序号最近的连接，无active连接时选择最近的已订阅连接；每次新邀请至多一份notify=true，不由客户端tabId决定。双方其余已订阅标签仍接收notify=false，终态向双方所有已订阅标签同步。前端根据inviteId去重，不因收到邀请或其他标签accepted就导航。

## ACK、幂等、错误与重试

除hello/ping直接响应和input的快照确认外，表中C→S命令需ack/error；身份失效直接关闭4001。当前订阅与业务命令均先排请求连接的ACK/error，再排本次业务事件，事务前维护可能先发独立的到期事件。客户端可能漏收事件，必须能通过online.sync、invite.sync、room.current/sync或game.recover获取真实状态，不依赖“某事件必然紧随ack”。

缓存键为 `(playerId, requestId)`，保留命令JSON树和业务收据120秒，最多256项/玩家、最多256个缓存所有者；未到期项满时返回RATE_LIMITED和retryAfterMs，不提前淘汰。相同ID不同内容返回REQUEST_ID_REUSED。相同ID/内容不再运行原写操作：成功回ACK duplicate=true，失败复制原error；再按收据向请求连接补发当前可见状态。邀请优先用当前终态，记录已清理时可用收据保留的邀请结果；room.current、曾关联房间/接受邀请的重放补当前room.snapshot或room.absent，离开重放补room.left。playing/finished的room.current/sync及game.recover重复请求会重新投影最新game.recovered，修复ACK或恢复帧丢失，但不再次接管。game.recover即使命中缓存也重新核对原roomId/matchId，不能读取新局。复制结果不能重新占席、创建邀请或增加epoch，也不重新触发notify=true。

subscribe/sync重复请求仍为当前连接建立/保留订阅并发送最新snapshot，不能因跨连接缓存命中漏掉订阅。hello只在本连接保留原welcome；ping不占此缓存。input使用独立序号确认，不进入控制命令缓存。缓存必须先写入结果再入发送队列，丢 ACK 不能导致副作用执行两次。

客户端公共request最多32个在途；同一连接与身份仍有效时以原requestId、原payload、原roomId/epoch按1、2、4秒间隔最多重试3次，第11秒仍无ACK则ACK_TIMEOUT。内部在线订阅/同步超时走重连；业务超时只拒绝相应Promise并同步，不能给未知结果换ID重做。业务FORBIDDEN、STALE_CONTROL、ROOM_FULL、INVITE_EXPIRED等只拒绝对应请求，不关闭公共在线连接。断线/身份变化立即拒绝所有待定操作；新连接重新引导并同步invite/room，不重放创建、接受、开始、离开或旧输入。

createRoom与接受邀请必须同时得到ACK和明确包含本玩家的对应room.snapshot，最长等待12秒，先后顺序不限；只有发起接受操作的UI在确认后导航。其他标签只是同步房间，可手动返回。终态邀请换requestId也不能逆转：同收件人重复accepted→accept或declined→decline返回已有结果及当前房间；相反答案返回INVITE_TERMINAL，expired返回INVITE_EXPIRED。原发送者重复取消已sender_cancelled邀请可恢复该结果，但仍需当前房主控制权限。

输入不重发，同epoch中Q<=已接收Q返回STALE_INPUT，不刷新有效期、不倒退世界；Q可以跳号。连接与玩家各滚动1000ms最多20条，超限丢弃；连接层限频反馈RATE_LIMITED。方向/开火是完整意图，持续按键也需更新；客户端失焦应提交none/false，服务器在输入年龄>=250ms的tick归零，控制断开/切换立即清意图。禁止客户端位置、速度、伤害、生命、命中、胜负字段。lastInputSeq只确认实际消费过的输入，尚未消费为0，新epoch重新计数。模拟30Hz独立于消息频率，最多补3tick并丢弃过多时间积压，不能洪泛加速。

每个snapshot的destroyedBricks都是本局完整已毁brickId集合，terrainRevision等于其长度，单局只增不减。两端校验器拒绝重复brickId、坦克playerId/seat、bulletId，以及版本与集合长度不一致；地图ID和实际墙格关系由可信服务器地图决定。周期快照可跳tick，客户端整体替换动态状态和毁砖集合，无需拼接地形增量；缺地图、局标识不一致或连接恢复时用game.recover/room.current取得staticMap和完整状态。snapshot.serverTime为发布时Unix毫秒，serverTick/remainingTicks才决定世界时间；客户端墙钟不影响模拟。

| 错误码 | 处理与重试 |
| --- | --- |
| INVALID_JSON / MESSAGE_TOO_LARGE / UNSUPPORTED_VERSION / UNKNOWN_TYPE / WRONG_DIRECTION / INVALID_MESSAGE | 修正消息/版本，不自动重试；持续违规或超大帧可关闭连接 |
| AUTH_REQUIRED / ORIGIN_DENIED | HTTP401/403或明确认证错误停止自动重试，不降级放行；身份失效关闭4001走上文的一次重新引导路径 |
| NOT_READY / NOT_FOUND / CONFLICT | 未订阅、人数不足、尚未playing或已finished等NOT_READY不盲重试；先同步当前状态，不能把失败当成游戏开始 |
| FORBIDDEN / REQUEST_ID_REUSED | 权限或请求用法错误，不自动重试 |
| STALE_CONTROL / STALE_MATCH | 停输入、清旧局缓存；仅用户明确接管或恢复时再动作 |
| STALE_INPUT / PLAYER_ELIMINATED | 序号已消费/接收或玩家已淘汰；不重发该输入，不续租、不复活 |
| ROOM_FULL / ROOM_NOT_WAITING / PLAYER_BUSY | 按当前房间/身份状态更新UI，不自动加入别房间 |
| INVITE_EXPIRED / INVITE_TERMINAL | 显示终态，不重开同一邀请 |
| NOT_ALL_READY / LOAD_TIMEOUT / RESUME_EXPIRED | 当前start成员未全员在线ready返回NOT_ALL_READY；人数不足返回NOT_READY；加载超时以房间closed事件通知。LOAD_TIMEOUT为保留错误；恢复时会话已释放可返回RESUME_EXPIRED，旧房/局可返回NOT_FOUND/STALE_MATCH；不自动复活或重开 |
| RATE_LIMITED / CAPACITY_REACHED | 有retryAfterMs时按服务器间隔退避；容量不足不能假成功 |
| SERVER_ERROR | 只在retryable=true且仍满足幂等窗口时有限重试，不暴露服务端栈 |

当前普通命令每连接10Hz，文本ping独立限额见上文；支持的命令实际发送ACK/error。邀请每人最多5条发送pending和5条接收pending，同sender/target/room复用已有pending，不重弹通知；新发送冷却2000ms。全局邀请含终态历史最多1024条，终态保留120000ms；房间含关闭历史最多64条，关闭历史按120000ms请求缓存窗口清理。已满时明确拒绝，不提前删除尚有效的幂等结果。固定值见online-config.v1.json，均为配置限制而非性能保证。

## 状态机、并发与掉线

邀请、完整房间状态机和游戏恢复均已接入Java服务端。waiting房主离开转交剩余最小seat成员；playing房主不是模拟服务器，退出不停止剩余玩家对局。30秒席位保留不等于公开名单保留。浏览器网络呈现/输入适配器已实现，开始必须等待服务器权威快照。

邀请唯一正常路径：`pending → accepted | declined | expired | cancelled`，终态不可回退。服务器以单调时间判断30秒期限，命令前维护使now>=deadline的邀请先转expired；expiresAt仅为展示用Unix毫秒。只有原发送者且仍为waiting房主控制端可主动取消（sender_cancelled），收件者只能接受/拒绝。服务器因owner_left/room_closed/room_started/room_full/player_busy取消；终态原因不得与另一个动作混淆。

pending不预留席位。接受时在transport/LobbyCoordinator共享monitor中完成身份、期限、waiting、容量与全局membership检查，再分配最小空seat并转accepted，不允许先accepted再尝试落位。同一玩家全局只能有一个未关闭房间席位（包括离线保留），同一房间最后席位竞争只有一份成功；胜者入房后取消其其他pending（player_busy），房间满员取消该房其他pending（room_full），终态同步双方标签。发送、接受、取消、过期、身份失效和离开均在该序列中裁决，网络I/O在锁外。

完整房间路径为`waiting → loading → playing → finished → closed`。只有waiting可ready/接收成员；start要求2～capacity名成员全员connected/ready，生成唯一matchId与初始世界，锁定名单，以room_started取消pending。loading最长15秒，game.loaded验证当前控制连接、epoch、match和rulesVersion/mapId，全员就绪才playing并发tick0。加载期间换控制端必须重新loaded，重复确认不能重开世界。

finished保留原结果30秒供恢复，同时释放可变世界/输入；之后closed。下一局创建新房间/新matchId，本轮不实现同房重开。

异常关闭是显式的waiting→closed（空房）、loading→closed（加载超时/成员离开）、playing→closed（所有成员离开或server_error）；不生成虚构胜者。正常playing胜负只能由世界推进后进入finished。关闭释放成员占用和会话，保留有界房间历史供幂等；room.closed不是消息类型，使用state=closed的room.snapshot及room.left，closed不回到waiting。

- waiting房主主动离开或断线保留期满：移除其席位，以owner_left取消旧邀请，所有权转交剩余seat最小成员；保留成员原seat和准备状态。无剩余成员才以empty关房。普通成员离开仅移除其席位/ready。离开通知该玩家所有已hello连接，其他成员收到新快照。
- loading时任意成员主动离开或15秒加载超时：关闭房间，无胜者；断线可在剩余加载时间内恢复，30秒保留不延长15秒加载屏障。
- playing时房主没有额外生存权限。主动离开立即移席并排入下一tick的HP=0淘汰；若仍继续，房主元数据转给seat最小剩余成员。断线保留席位30秒，坦克停止输入但仍可被命中，不无敌、不补bot。掉线房主保留期间所有权不变，失席时再转移。保留期满移席并排入下一tick的HP=0淘汰和结算；期间不接受该玩家输入，不能留下继续行动的无席位坦克。
- 断线时刻指服务器收到close或心跳30秒失活被判定的时刻；从所有已认证连接都断开起保留30秒，用单调时钟，检测心跳失活前的延迟不算已保证重连窗口。全部断开后connected=false、ready=false，公开presence立即移除；仍有另一已认证标签时不失席也不重置ready。控制连接断开时清controlConnectionId，其他标签不会凭旧epoch直接获得控制；room.current/sync可在控制为空时接管，已有活控制端须control.claim。恢复connected不会自动恢复ready。
- 刷新/重连先同步invite.sync与room.current，返回本人实际房间或room.absent；已知房间可room.sync/game.recover。loading补完整game.loading且不延长期限；playing/finished补game.recovered。没有活控制端才绑定恢复连接、递增epoch、清旧序号；已有活控制端的其他标签只读，明确control.claim才可接管。同一控制端重复恢复不增加epoch。恢复不回放失联输入、不倒带或复活；loading换控制后重新loaded，finished只恢复结果。公共大厅只同步房间；获确认席位的网络会话另行加载资源、发loaded，并在权威playing快照后才允许input。

Java服务端与浏览器完整流程已分别验证，包含2/4人真实键盘射击、同结算、新局、刷新、多标签接管、房主断网、固定延迟与隔离服务重启。实际命令、失败修复和未验证范围见[进度](progress.md)。

## 浏览器网络会话约定（第六阶段）

- NetworkGameSession复用传入的公共transport和roomStore，不创建WebSocket，不从URL/sessionStorage构造席位。GameSession的roomId/matchId/playerId在服务器确认成员后固定，旧局帧/旧代次异步结果不能改新局。
- 输入变化立即进入有界的最新意图槽，最小50ms间隔、每滚动1000ms最多20次发送，持续按键100ms保活；发送不跟RAF。send不等待ACK、不入重试缓存，不断线补发。浏览器socket积压超过32768字节触发重连，避免旧动作积累。
- game.loaded的ACK不能当成已开局；必须收到本局权威snapshot。恢复的ACK也不能替代完整game.recovered。没有加载地图时先获取完整状态，readonly标签不能替控制端loaded。旧房间/成员不存在或版本不可恢复，回大厅显示下一步，不自动创建/入房。
- 输入的控制权来自room/control/recovered服务器事件，切换时清意图/序号；失焦/隐藏发none/false并由250ms租期兜底。恢复/回前台先同步，不能回放失联按键。当前不实现移动预测；lastInputSeq用于确认已应用输入，不用于推导命中。
- 动态帧只按当前局和递增tick接收；32帧/2秒缓冲、100ms时间插值，不超过最新确认位置做外推。缺帧超过2秒停输入并恢复全量；断线保留静态画面，35秒客户端恢复期限结束后可回大厅。服务器30秒保留窗口仍由服务器决定，客户端35秒只是界面等待上限。
- 正常leave须同时确认ACK和本房room.left，再允许新建；新局必须新房/新match。邀请接受仍须ACK和含本人的房间快照才导航，通知到达不跳页。
- 同源引导无明确错误策略的HTTP500/502/503/504按临时故障退避，覆盖Vite上游停机的plain500；401/403以及服务端明确retryable=false仍停止重试。重新取票不复用已消费ticket。

## 集成故障与开关补充（第七阶段）

本阶段WS仍35类消息、157份结构样本，规则版本与字段上限不变。`ONLINE_DISABLED`是接入HTTP错误：503、retryable=false、no-store，无新Cookie/票据，不是新增WS消息或放宽schema。前端明确显示未开放，保留单机；后端开关需重启，前端开关需重建。

迟到的game.loaded/game.recover ACK或其超时不能撤销先到的权威playing/recovered状态；请求完整恢复期间禁止仅凭普通动态帧恢复输入。重复start/loaded不能生成新match或再次tick0，重复相同result幂等，矛盾result拒绝。非法mapId在严格协议层即被拒绝/关闭，不应假设它总能到达游戏业务错误分支。

资源模块挂起不能延长服务器15秒loading屏障；页面自身等待有界且丢弃迟到模块。正常leave仍需ACK+room.left，操作进行中的对应失效事件应暂存，成功leave可以消化，失败/接管必须处理。跨身份或旧页面的ACK不能导航。输入在途遇服务器刚淘汰玩家时允许被PLAYER_ELIMINATED拒绝，客户端停止操作并同步，不能因此复活。
