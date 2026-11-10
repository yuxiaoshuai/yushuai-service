# 运行、测试与上线操作

本文件和 `deployment/` 包含操作说明、独立示例及用户2026-09-17提供的Nginx快照修正版。真实快照的WebSocket缺口及应用步骤见[完整配置](deployment/nginx-yushuai-online.conf)、[XShell说明](deployment/nginx-xshell.md)；尚未读取线上有效include，也未登录、修改或重载生产服务器。必须同时参考[协议](protocol.md)、[规则](game-rules.md)、[验收进度](progress.md)。

## 开发运行和开关

前端沿用已有 lockfile、Vue/Vite/Element Plus；后端保持 Boot 2.7.15、Java 8。不得用 `npm install latest` 或无计划大版本升级作为验收修复。已验证运行环境以进度记录为准，测试使用 Node 内置 test runner、已有 Spring Boot starter-test 和环境已有 Playwright；未新增工程依赖。

1. 在已配置开发数据库/JWT的后端工程运行 `./mvnw spring-boot:run`（Windows 使用 `mvnw.cmd`）。本地 HTTP 显式设置 `YUSHUAI_ONLINE_COOKIESECURE=false`，白名单只能包含本地 HTTP origin，例如 `http://127.0.0.1:5173,http://localhost:5173`。生产不能照搬这一配置。数据库无关的浏览器测试使用下节隔离 harness。
2. 在前端已有依赖安装目录运行 `npm run dev`。全新环境按 lockfile 使用 `npm ci`，不要删除旧页面/资源解决构建错误。
3. 保持 `vite.config.js` 中 `/api`、`/ws` 代理到现有 9090；`/ws` 使用 `ws: true, changeOrigin: false` 保留浏览器 Origin。已有 `/sys`、模型转换服务代理保持原用途。
4. online HTTP 固定同源 `/api/online/session`，WebSocket 固定 `/ws/online`；其他业务的绝对 `VITE_API_BASE` 不应套给 online，也不进入旧 HTTP 的 401 跳登录路径。
5. `VITE_ONLINE_ENABLED=false` 是前端构建期开关，需重新构建；所有标签客户端 lease 均禁止接入，手改游戏 URL 不能绕过。界面显示未开放，自己玩仍可用。后端 `YUSHUAI_ONLINE_ENABLED=false` 是启动期开关，重启生效，返回明确不可重试的 `ONLINE_DISABLED`，不签发票据、不接受握手、不运行 online heartbeat/game 定时任务。两者默认 true 兼容既有部署；只关闭前端并不是服务端权限限制。

环境示例：[前端](deployment/frontend.env.example)、[后端](deployment/backend.env.example)。示例不含 JWT/数据库/API 密钥。原业务配置必须由现有安全配置途径供应。

## 线上 /api/online/session 返回403

先核对浏览器发送的Origin，以及后端实际加载的online白名单。`/api/online/session` 的精确CORS与 `/ws/online` 共用 `yushuai.online.allowed-origins`；旧 `/**` 的CORS列表不会自动补入此独立名单。域名必须带scheme、无路径/尾斜杠/通配符。

仓库 `application-prod.yml` 已为本站配置精确 `https://yushuai.online` 与Secure Cookie。该文件只有在实际prod profile生效时才会加载；`application.yml` 默认active仍为dev。维护者按既有部署方式使新配置生效，检查环境/命令行是否覆盖了文件。也可在现有Java进程的启动环境单独配置下面两项，无需仅为online切换原数据库profile：

```text
YUSHUAI_ONLINE_ALLOWEDORIGINS=https://yushuai.online
YUSHUAI_ONLINE_COOKIESECURE=true
```

若使用systemd/Docker/面板，要写入实际服务的环境配置；另一个终端的临时export不一定会被服务继承。启动环境修改后需由运维重启Java；单独重载Nginx或刷新页面不足以生效。后端重启会丢失当前房间/对局，应安排维护窗口。本轮只改仓库，不自动操作线上服务。

保留Nginx原始浏览器Origin转发，不把它伪造成一个被允许的固定域名；不通过 `*`、关闭CORS、放开整个/api或关闭Secure来消除403。运维应用后在自己的浏览器确认session返回200、WS升级101、online实际人数；不要复制Cookie/票据/账号头到工单或日志。若仍403，查看脱敏后的响应code或是否为 `Invalid CORS request`，再核对实际生效配置和代理，不能只看源码推定线上状态。

## session已200但WebSocket仍未连接

用户提供的Nginx主站配置缺少 `/ws/online`，会命中SPA。按[快照修正版与XShell步骤](deployment/nginx-xshell.md)核对实际生效的主站443 server，再合并两个精确online代理。完整配置不能作为conf.d片段include；有后续线上改动时按diff合并，不盲目覆盖。候选需在服务器执行nginx -t，通过后再备份应用和重载。单独本次Nginx修复无需重启Java或前端打包；最终以实际WS101和稳定连接核验，不能把session200当作联机通过。

## 自动化验收

前端工程（PowerShell）：

```powershell
$files = @(rg --files tests -g '*.test.mjs')
node --test @files
node node_modules/vite/bin/vite.js build --manifest --outDir '<新的验收输出目录>' --emptyOutDir false
node scripts/check-online-bundle.mjs '<新的验收输出目录>'
node scripts/check-online-contracts.mjs '<后端绝对路径>'
```

若需复测本轮组件模块去重检查，构建命令额外使用 `--config scripts/vite-online-audit.config.mjs`；它仅为显式验收构建输出模块清单，正常生产构建不产生调试清单。`check-online-bundle.mjs` 会同时检查首页静态导入图及 Element Plus 实体模块是否重复。

后端工程：

```powershell
# 完整默认测试，包含完整应用启动contextLoads
.\mvnw.cmd test
# 仅排查online/tank模块时才使用定向筛选；不能代替上述完整测试
.\mvnw.cmd '-Dtest=Online*Test,BoundedSessionSenderTest,Tank*Test,GameRuntimeTest,DeepSeekStreamClientTest' test
```

`YuShuaiApplicationTests` 使用loopback随机端口启动真实Servlet/WebSocket容器；不要改回默认MOCK，也不要通过禁用生产容器校验掩盖启动失败。该测试保留完整应用装配，但mock DataSource并关闭SQL/AI建表初始化，因此不依赖真实数据库、不会修改开发库；结束后关闭自身应用上下文。真实SQL、账户及迁移需要另外的数据库集成验证。

显式启用的浏览器 harness 和 load acceptance 在普通测试中跳过，不能把 skip 计为通过。真实整站测试可能需要数据库、外部模型/业务服务，不能把隔离 online 测试等同于这些服务通过。

浏览器服务使用 `OnlineTestApplication`：只导入真实 online、JWT 和精确过滤器，以测试账户仓库替身代替数据库，不扫描业务应用。启动示例：

```powershell
.\mvnw.cmd '-Dtest=OnlineBrowserHarnessTest' '-Donline.browser.harness=true' '-Donline.browser.port=19090' '-Dyushuai.online.cookie-secure=false' '-Donline.browser.stop-file=<临时目录>\fresh-stop.flag' test
```

必须选新的 stop 文件，脚本结束时由所有者创建该单一文件让服务正常退出。30 分钟硬时限防止遗留。另起临时 Vite 配置把本地代理指向 19090，不能占用/停止用户原有的 9090。测试脚本只接受 loopback 地址，拦截非本地请求，不向生产访客发邀请。

```powershell
$env:PLAYWRIGHT_MODULE='<已有 Playwright 目录>\index.mjs'
$env:ONLINE_TEST_URL='http://127.0.0.1:5173'
$resultsRoot='<新的结果目录>'
$env:ONLINE_TEST_OUTPUT=Join-Path $resultsRoot 'network-all'
$env:ONLINE_TEST_SCENARIOS='all' # core / restart / edge / edge-exit 见脚本
node scripts/verify-tank-network-browser.mjs
$env:ONLINE_TEST_OUTPUT=Join-Path $resultsRoot 'local'
node scripts/verify-tank-local-browser.mjs
$env:ONLINE_TEST_OUTPUT=Join-Path $resultsRoot 'site'
node scripts/verify-online-site-browser.mjs
$env:ONLINE_TEST_OUTPUT=Join-Path $resultsRoot 'legacy'
node scripts/verify-legacy-cases-browser.mjs
```

关闭功能验收另起 `VITE_ONLINE_ENABLED=false` 的本地 Vite（例如5175），相应设置 `ONLINE_TEST_URL` 后执行 `node scripts/verify-online-disabled-browser.mjs`，检查零online接入以及本地模式可启动退出。不要误用开关环境覆盖正在验证联机的服务。

本轮使用已有 Playwright 1.62.1 和本机 Chrome，未安装 latest；如果没有它，在独立测试工具目录固定安装这一版本并核对其 Node engines，不改主工程 lockfile。`restart` 需要外部 harness 所有者按输出握手停止/重启自己的隔离服务，不能交给脚本自行终止任意进程。浏览器结果必须记录 `results.json` 中的真实 passed/failed，脚本退出非零必须处理。故障注入只在隔离浏览器的路由/WS帧中进行，不作为产品后门。

重启场景另开结果与握手目录，在浏览器终端设置：

```powershell
$env:ONLINE_TEST_SCENARIOS='restart'
$env:ONLINE_TEST_OUTPUT=Join-Path $resultsRoot 'restart'
$env:ONLINE_TEST_RESTART_SIGNAL_DIR=Join-Path $resultsRoot 'restart-signals'
node scripts/verify-tank-network-browser.mjs
```

当输出 `READY isolated server restart` 且该握手目录出现 `browser-ready.json`，服务所有者在另一个终端创建**第一次启动命令对应的那个**stop文件（`New-Item -ItemType File -Path '<临时目录>\fresh-stop.flag'`），等待原harness正常结束。用**新的**stop文件路径运行上述Maven harness命令；确认日志 `Tomcat started ... 19090` 后，执行 `' {"complete":true}' | Set-Content -Encoding ascii '<握手目录>\harness-restarted.json'`。浏览器在90秒窗口内继续验证旧房间消失；最后用第二个stop文件关闭第二个harness。不要复用已有握手目录或stop文件，不能停止未知进程。

负载命令、度量定义和实际结果见[负载记录](load-testing.md)。复测应使用相同环境/规模/时长及独立输出目录；不得拿状态上限替代性能测量。

## HTTPS、代理和日志

独立 [Nginx 示例](deployment/nginx-online.example.conf) 提供精确的两个 online location。上线前替换站点/证书/静态路径，将它们合并进现有 server，保留旧 API、模型、静态资源和 SPA 行为；执行 `nginx -t` 后由运维选择重载时机。本机没有 Nginx/真实证书，此步骤不等同于本轮已执行。

外部必须 HTTPS，浏览器自动使用 WSS，访客 Cookie 设置 HttpOnly/Secure/SameSite=Lax。Origin 白名单填最终页面 origin（包括非默认端口），无路径、无通配符；不要改成后台地址或以 Origin 代替凭据鉴权。升级请求显式传递 Upgrade/Connection，保留子协议协商；读超时 75 秒高于应用 10 秒心跳节奏，服务端仍按 30 秒失活清理。[Nginx WebSocket 文档](https://nginx.org/en/docs/http/websocket.html)

票据仅放子协议，不放查询串，后端拒绝带 query 的握手。online 的日志示例仅记录时间、方法、`$uri`、状态、字节和耗时，不记录 `$request`、`$args`、请求体、Authorization、Cookie 或 Sec-WebSocket-Protocol；online location 原始错误日志关闭以避免失败请求行泄漏，保留脱敏状态日志。还需检查实际 CDN/WAF/APM/容器访问日志，不能只改这一份示例就宣称全链路无泄漏。[Nginx 日志文档](https://nginx.org/en/docs/http/ngx_http_log_module.html)

示例假定 Java 只监听本机 9090、外部只能访问 Nginx。online 不依赖转发头授权，后端示例使用 `server.forward-headers-strategy=none`；Nginx 清除 Forwarded，并覆盖 X-Forwarded-*，不透传客户端声称的代理链。若原业务确需 native 转发支持，应单独配置 Tomcat 信任的准确代理地址，配合网络隔离，不能信任全网或任意私网来源；本功能不读取 IP 决定身份。[Boot 2.7.15 代理说明](https://docs.spring.io/spring-boot/docs/2.7.15/reference/htmlsingle/#howto.webserver.use-behind-a-proxy-server)

## 单实例、有界状态和重启

当前仅单 JVM 内存实现。多实例会分裂在线列表、票据、房间和对局；粘性会话也不是完整的多实例支持。不得直接横向扩容并宣称共享在线状态。重启立即丢失房间、比赛、票据和访客身份映射；客户端重新取票/同步，旧房不存在时返回大厅，绝不偷偷建局或复活。

资源边界以 `online-config.v1.json` 和 `OnlineProperties` 为准：公开玩家 64、连接 256、单身份连接 4；身份会话 1024、票据 256、账号映射 1024；房间含历史 64、邀请含历史 1024。邀请 30 秒、席位断线保留 30 秒、加载 15 秒、结束状态 30 秒；普通请求幂等历史/邀请终态/关闭房间历史 120 秒。Cookie 身份绝对期限最多 24 小时，不因关标签立即消失，也不随刷新延长。维护周期与请求入口清理过期项，达到上限明确拒绝，不静默挤掉有效幂等记录。

游戏 worker 为 2，队列 64，每房间最多一个待执行任务；每连接发送邮箱最多32消息/262144字节，发送worker为8、任务队列256，快照可合并，控制消息不静默丢弃；持续拥塞5秒后明确断开并重同步。模拟不在 tick 查库、写网络或无限追帧。退出/空房释放可变 world，终局只留有界不可变恢复状态；停止应用关闭所有自有 executor、任务和连接。这些是实现限制，不是已测并发承诺。

## 上线和回滚

1. 先完成本轮未验证项：实际域名 TLS/反代、账号与数据库上下文、实体移动设备；单独评估旧依赖安全报告与敏感配置。现有配置中的值只在本机私下检查，不复制进日志、工单或示例；字面 API key 和带默认值的 secret/password 必须由维护者确认外置、必要时轮换。
2. 备份当前前后端产物、服务配置和 Nginx 配置；记录相互兼容的协议/规则版本。先在测试环境跑双人完整结算、恢复和停服流程，再人工选择发布窗口。重启会中断所有对局，需要提前安排维护窗口。
3. 前端生成新目录产物，后端用现有打包流程生成 jar，完成测试后人工切换发布目录/服务。不覆盖旧静态哈希资源直到旧页面退出或缓存更新，以免动态模块加载失败。
4. 故障时先禁用 online：后端开关需重启，前端开关需重建。主页、旧案例和自己玩应继续可用。随后将前后端一起回退到上一组兼容产物与配置，再按运维流程重载；重启丢失的局无法回滚恢复。
5. 本轮没有修改旧依赖版本。`npm audit`/Java 依赖、Boot 2.7/Java8及Node运行时的安全维护需另列有范围的升级计划、兼容回归和发布审批，不能通过关闭审计或无计划跨大版本修改消除报告。

## 添加第二个小游戏

1. 在前端 `src/games/registry.js` 添加少量标题、routePath、人数/模式元数据；在现有 `caseData.js` 的 Online联动组增加案例，CaseScreenHost 懒加载独立页面。公共 online 禁止导入该游戏模拟器。
2. 后端可信 `GameCatalog` 注册 gameId 和真实人数限制；按 `GameSession`/`GameSessions` 的既有接口接入自己的 `game/<id>` 模块，不把规则塞进 WebSocketHandler 或前端元数据权限。
3. 继续使用同一个 OnlineProvider/client、inviteStore、roomStore、RoomLobby；接受邀请必须等 ACK 与成员快照，不复制在线列表/邀请/连接。
4. 模拟、渲染、输入、本地/网络适配器保持分离，游戏对象放普通 JS 状态；仅低频 HUD 进 Vue。定义版本化规则/地图/向量。当前共享 `protocol.v1.json` 的 `GameId` 枚举仅允许 `tank-battle`，必须同时增加新gameId，扩展对应资源/输入/快照/结果schema及两端运行时校验；不能只注册目录。新增消息时还须定义方向、权限、fixtures，并更新两端合约副本检查（当前16组）和兼容版本策略。
5. 复测陌生身份、多标签、并发占位、加载超时、恢复/退出/结算与资源清理，再测单机在 online 关闭/异常时可用；不能用新页面可打开代替完整多人验收。
