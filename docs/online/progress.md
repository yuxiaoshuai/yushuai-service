# Online 联动进度

## 2026-09-17 追加修复：真实 Nginx 快照缺少 WebSocket 代理

用户提供 `yushuai-service/target/nginx.conf`：主站HTTPS仅有/api、sys、模型和SPA，缺少/ws/online；按本文件匹配会落SPA，不能升级。外部conf.d与线上有效配置未取得，不能把文件分析写成线上根因已完整验证。

新增两端 `deployment/nginx-yushuai-online.conf`（由用户快照增量修正的完整主配置）、`deployment/nginx-xshell.md`；更新operations入口。原target上传文件未修改。http增加Upgrade映射和脱敏日志，主站两个精确online location代理至本机9090，保留路径、原始Origin、Cookie/Authorization及子协议校验；WS启用HTTP/1.1/Upgrade/Connection，读超时75秒。HTTP80及www仅对两个online路径拒绝凭据重定向并脱敏，www其余301移入location /保持原行为；chat/studyroom HTTPS、旧API/sys/模型/ACME/TLS配置保留。新location不覆盖现有HSTS/CSP继承。

实际执行：`python work/nginx-websocket-fix/prepare.py` 生成候选及diff；`python work/nginx-websocket-fix/verify.py` 检查补丁可逆、原文件哈希、五个server/旧路由不变、精确代理/升级/子协议/超时和日志约束；`python work/nginx-websocket-fix/apply.py` 哈希预检后写回8个文档/配置文件；两端指定文档范围 `git diff --check`。静态检查通过不等于Nginx运行验证。

未执行：本机没有nginx命令，未执行nginx -t、reload、生产TLS/WSS、线上联机；未重跑应用构建/测试（本轮无应用代码变更）。维护者需按XShell步骤上传候选、检查实际include/证书、备份、nginx -t成功后重载并核实WS101。没有自动部署生产。外部日志链、额外代理和实际9090运行状态仍需线上验证。

---

## 2026-09-17 追加修复：生产域名 online 接入403

用户截图显示同源 `POST https://yushuai.online/api/online/session`、`Origin: https://yushuai.online` 返回403。仓库检查发现online精确CORS和WebSocket握手共用独立白名单，默认仅loopback的5173/9090；旧通用 `/**` CORS允许站点域名，不能覆盖精确online映射。此前 `application-prod.yml` 没有online覆盖。

在隔离服务加载真实prod配置，已复现生产Origin返回403、开发Origin仍被允许；这证明仓库配置缺口，但未读取线上进程配置，不能单凭截图断言线上profile/环境变量实际值。

实际修改：仅在后端现有 `src/main/resources/application-prod.yml` 末尾追加 `yushuai.online.allowed-origins: [https://yushuai.online]` 和 `cookie-secure: true`，原文件内容逐字节保留；新增 `OnlineProductionOriginIntegrationTest`；更新两端progress/operations。其他Origin、JWT、Cookie、票据校验和开发默认保持原行为；没有通配来源、没有把白名单与身份认证混为一谈。

真实执行（Java1.8.0_251 / Boot2.7.15）：

| 命令/阶段 | 结果 |
| --- | --- |
| 配置修复前 `.\mvnw.cmd '-Dtest=OnlineProductionOriginIntegrationTest' test` | 2项、2failure，生产Origin期待200实际403；prod拒绝开发Origin期待403实际200，BUILD FAILURE |
| 补生产配置后，同一定向命令 | 2/2通过，0skip，BUILD SUCCESS |
| `.\mvnw.cmd test` | **344项、342通过、2条件skip、0失败/错误，BUILD SUCCESS** |

新增测试不在注解复制allowed-origins，而是实际加载prod配置；HTTP返回200且有Secure/HttpOnly/SameSite=Lax Cookie、no-store，票据可完成原生WS握手。较宽旧CORS允许的chat子域、陌生域和开发Origin均403且无Cookie。所有请求实际目标为本机随机端口，生产域名只在Origin头中；无数据库/真实凭据、无线上请求或邀请。测试客户端手动转发Secure Cookie，因此不代表生产TLS及浏览器Cookie投递验证。连接finally关闭、应用DirtiesContext释放。

**待实际运维应用**：若用仓库生产profile，确认实际进程启用prod，且没有旧环境变量覆盖；application.yml默认仍是dev。已有其他部署profile也可单独给Java进程设置 `YUSHUAI_ONLINE_ALLOWEDORIGINS=https://yushuai.online`、`YUSHUAI_ONLINE_COOKIESECURE=true`，不必为online改动原数据库profile。更改启动环境后需重启Java，单独重载Nginx或刷新网页不会加载后端配置。具体步骤见operations；本轮未部署或重启生产，不能写线上403已恢复。

日志在本会话 `work/production-origin-fix/logs/{before-config,after-config,maven-full-test}.log`。本次没有重跑前端浏览器、负载、真实HTTPS/WSS、生产代理或账号业务。两个默认条件skip仍需显式启用，不能计入通过数。

---

## 2026-09-17 追加修复：完整 Maven 测试的 WebSocket 容器启动

用户随后执行完整 Maven 测试，报告342项中 `YuShuaiApplicationTests.contextLoads` 1个error、2个条件skip：`Attribute 'javax.websocket.server.ServerContainer' not found in ServletContext`。前次第七阶段记录的341项是明确使用 `-Dtest` 筛选的online/tank回归，未包含此完整应用测试；不能把那次结果当作完整 `mvn test` 通过。

根因：现有 `YuShuaiApplicationTests` 的默认 `@SpringBootTest` 使用MOCK Servlet环境，不会启动真实Tomcat，也没有JSR-356 ServerContainer；新增online的 `ServletServerContainerFactoryBean` 必须从真实ServletContext取该容器。

实际只修改后端 `src/test/java/com/yushuai/yushuai_service/YuShuaiApplicationTests.java` 及两端本进度/operations文档。测试改用 `RANDOM_PORT`、`server.address=127.0.0.1`，保留完整应用装配和真实生产WebSocket配置；验证真实容器存在、与factory返回对象一致、文本/二进制缓冲上限32768/1、异步发送超时5000ms生效。`@DirtiesContext(AFTER_CLASS)` 在测试后关闭服务和调度资源。

测试用 `@MockBean DataSource` 隔离真实数据库，并显式关闭 `yushuai.ai.schema-auto-init` / `spring.sql.init`，验证两个getConnection重载均未调用。没有关闭生产WebSocket校验、跳过contextLoads、升级依赖、删除文件或占用/停止原9090后端。先哈希预检再写回，保留其他未提交修改。

真实执行（Java1.8.0_251 / Boot2.7.15）：

| 命令/步骤 | 结果 |
| --- | --- |
| 仅加入数据库隔离，保留MOCK；`.\mvnw.cmd '-Dtest=YuShuaiApplicationTests' test` | 1项、1error，复现完全相同的ServerContainer缺失；BUILD FAILURE，非伪造失败 |
| 修复RANDOM_PORT后，同一定向命令 | 1/1通过、0skip，BUILD SUCCESS；Tomcat随机59202启动并正常关闭 |
| `.\mvnw.cmd test`（不使用-Dtest筛选） | **342项，340通过、2条件skip、0失败/错误；BUILD SUCCESS**，实际27.752秒 |

两个条件skip仍为需显式启动的browser harness和load acceptance；本次没有重新执行这些长运行工具，前次结果保留在下方。日志位于本会话 `work/context-bootstrap-fix/logs/{mock-baseline,context-fixed,maven-full-test}.log`；本次未重跑前端浏览器、未验证真实数据库/账号服务、未执行生产部署。数据库mock意味着本测试验证应用装配与WebSocket容器，不代表真实SQL/数据迁移通过。

---

以下保留第七阶段初次验收及此前历史，范围以各段命令为准。

更新日期：2026-09-17。**第七阶段完成：前六阶段集成验收、缺陷修复及部署整理。** 在真实前端 `C:\yushuai\work\A-Project\yushuai` 与后端 `C:\yushuai\work\A-Project-serve\yushuai-service` 增量修改；保留原有未提交修改、`Online联动`名称、旧案例/资源。没有生产发布、生产邀请、依赖升级或删除文件。

新增操作入口：[运行/测试/部署/回滚/第二小游戏](operations.md)、[覆盖矩阵](acceptance.md)、[负载实测](load-testing.md)、[安全维护](security-review.md)、[独立Nginx示例](deployment/nginx-online.example.conf)。两端保留相同文档和版本化合约，35种WS消息、157份协议样本与tank-v1规则/向量不变。

## 实际改动

- 本轮先核对真实路径、AGENTS规则、Git状态及上阶段四份文档。两端无`.codegraph/`；新增/修改逐文件SHA256预检后写回，发现冲突即停止该写入，不覆盖用户并发修改。所有未涉及的已有修改仍保留。
- 修复迟到loaded/recover ACK超时倒退已确认playing/恢复状态；完整恢复期间只读，普通快照不能提前恢复输入，节流调用也立即收回输入许可；初始加载有35秒最终等待期限。新增5项回归均先复现失败再修复通过。
- 修复页面操作期间吞掉房间失效：接管或失败离开不能阻断回大厅；成功离开可以消化对应失效通知。资源模块失败/挂起、房间关闭和迟到模块由期限、代次与销毁检查处理，不能留下无限准备或复活旧局。
- 前端新增`VITE_ONLINE_ENABLED`构建期开关，关闭时所有client lease不发HTTP/WS、无重连任务；online/大厅显示必要未开放提示，本地游戏不受影响。后端新增`yushuai.online.enabled`启动期开关，默认true；disabled返回`503 ONLINE_DISABLED retryable=false`、拒绝握手/凭据签发消费、停止online heartbeat/game调度，其他业务鉴权不放开。新增2项前端、8项后端权限/开关/幂等测试。
- 实际截图发现邀请通知在深色登录页上浅字白底：此前用了Element Plus不读取的背景变量。改用当前2.x组件实际overlay变量，仅作用于邀请通知；浏览器验证深色/白天配色与390px手机边界。
- 新增显式本地负载测试，32空闲连接、8双人房间各约25秒和10次回收循环。测试侧度量、不加生产调试接口或高频日志；默认skip，不向外部地址压测。新增/扩展浏览器edge、site、disabled、legacy就绪和构建依赖检查脚本。
- 增加独立Nginx/无秘密环境变量示例；现有Vite默认9090代理和原业务HTTP保持不变。文档说明HTTPS/WSS、精确Origin、代理信任、脱敏日志、开关、单实例内存、重启丢局、上限/清理、回滚与新小游戏复用步骤。

## 实际执行结果

基线：前端376/376；后端332项、331通过/1条件skip。最终前端 **383/383、0skip**；最终后端 **341项、339通过/2条件skip、0失败/错误，BUILD SUCCESS**。两个skip为显式浏览器harness与负载测试，另行启用执行，不能算普通回归通过。

| 验证 | 实际结果 |
| --- | --- |
| 前端Node全量 | 383/383；最终写回后`frontend-release-check.log` |
| Vite完整构建与模块图 | 最终构建成功（交付的audit配置）；`frontend-build-release-check.log` / `bundle-release-check.log`；首页静态入口不含坦克engine/adapters/input/renderer；Local/Network会话独立懒加载；180个Element Plus实体模块无重复源码；保留两条既有VueUse PURE警告 |
| 后端安全/并发/规则回归 | 339通过、2条件skip；`backend-third.log`，真实Java8，使用隔离online上下文 |
| 网络all最终 | 9/9；独立匿名2人/4人真实UI、准备、资源就绪、正常键盘射击、相同服务器结果、再玩新match、刷新、多标签接管/部分关闭、房主断网、双向各120ms固定延迟；`browser-all-final/` |
| 网络edge | 最终7/7；迟到ACK、重复loading、资源失败/20秒后迟到成功、接管中关房、离开确认失败、真实30秒邀请过期；`browser-edge-final/` |
| 资源挂起时正常退出 | 最终3/3；room.left先到、ACK晚3秒仍需双确认后返回模式选择；迟到模块不能发输入/启动RAF，online保留；`browser-edge-exit/` |
| 真实重启 | 4/4；停止/重启本轮19090，双方HTTP状态实际`200→500→500→500→500→500→200`，旧房/局不存在返回可创建大厅，无自动新局；`browser-restart/` |
| 单机回归 | 9/9；1～3机器人实际结算、后端503、焦点/键盘/触屏取消、DPR/追帧上限、循环释放；`browser-local/` |
| 全站与移动通知 | 4/4；首页/x、登录、5旧案例路由、SPA不断连、昼夜主题、聚合、Escape焦点、移动邀请无自动跳页，深/浅通知表面正确；`browser-site-final/` |
| 旧案例深层就绪 | 5/5；工厂主Canvas、社区/机器人/舞者模型loading结束、人脸播放控制；无页面异常/失败请求/HTTP错误，逐一看实际截图；`browser-legacy-ready/`及交付脚本复跑`browser-legacy-shipped/` |
| 关闭online | 1/1；四种入口无接入HTTP/online WS，自己玩可启动退出；`browser-disabled/` |
| 隔离负载 | 显式JUnit 1/1通过；32idle 25.191s、8房间25.193s，10回收循环、0异常断线/协议错误；`load-run-1.json`与`load-run-1.log` |

负载不是容量承诺。活跃6046次推进/6046tick，advance P95=0.066601ms、P99=0.186500ms、max=2.769001ms、摊销0.030244ms/tick；计时不含锁前排队、投影和网络，含观测开销。250ms采样最大game/send队列8/2，active JVM heap used观测峰值433.39MiB（客户端与服务端同JVM，不能当服务器RSS）。10循环后可变world/session/final snapshot/pending任务均0；保留历史与身份按期限清理，未假称关标签即清空。详见负载文档。

### 执行命令

`$session`为本会话工作目录。全部日志在`work/phase7/logs`；代码/test均已写回真实工程。浏览器使用环境已有Chrome/Playwright1.62.1，Node23.10.0、Vite6.4.2、Boot2.7.15/Java1.8.0_251；无新增测试依赖。

```powershell
# 前端
$files = @(rg --files tests -g '*.test.mjs')
node --test @files
node node_modules/vite/bin/vite.js build --config scripts/vite-online-audit.config.mjs --manifest --outDir '<新的验收输出目录>' --emptyOutDir false
node scripts/check-online-bundle.mjs '<验收输出目录>'
node scripts/check-online-contracts.mjs 'C:\yushuai\work\A-Project-serve\yushuai-service'
git diff --check
git status --short
npm audit --package-lock-only --json

# 后端
.\mvnw.cmd '-Dtest=Online*Test,BoundedSessionSenderTest,Tank*Test,GameRuntimeTest,DeepSeekStreamClientTest' test
.\mvnw.cmd '-Dtest=OnlineLoadAcceptanceTest' '-Donline.load.enabled=true' '-Donline.load.duration-seconds=25' "-Donline.load.report=$session\work\phase7\load-run-1.json" test
.\mvnw.cmd '-Dtest=OnlineBrowserHarnessTest' '-Donline.browser.harness=true' '-Donline.browser.port=19090' '-Dyushuai.online.cookie-secure=false' "-Donline.browser.stop-file=$session\work\phase7\browser-stop-1.flag" test
git diff --check
git status --short

# 本轮临时Vite配置只把代理指向19090；原工程配置仍为9090
node node_modules/vite/bin/vite.js --config "$session\work\phase7\vite-isolated.config.mjs" --host 127.0.0.1 --port 5173 --strictPort
# 单独的disabled前端使用 VITE_ONLINE_ENABLED=false 与 --port 5175
$env:PLAYWRIGHT_MODULE='C:\Users\emmax\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules\playwright\index.mjs'
$env:ONLINE_TEST_URL='http://127.0.0.1:5173'
$env:ONLINE_TEST_OUTPUT='<本轮每次独立结果目录>'
$env:ONLINE_TEST_SCENARIOS='all' # 另执行edge、edge-exit、restart；各脚本使用独立输出目录
node scripts/verify-tank-network-browser.mjs
node scripts/verify-tank-local-browser.mjs
node scripts/verify-online-site-browser.mjs
node scripts/verify-legacy-cases-browser.mjs
# disabled使用ONLINE_TEST_URL=http://127.0.0.1:5175
node scripts/verify-online-disabled-browser.mjs
```

restart设置`ONLINE_TEST_RESTART_SIGNAL_DIR`，浏览器到真实playing后写ready，再由所有者通过对应stop文件停止自己的harness、使用新的stop文件启动第二个harness，确认端口后写`harness-restarted.json`。不kill未知9090进程。普通测试不连接实际业务数据库。本轮两个harness均通过各自stop文件正常结束，各JUnit 1/1 BUILD SUCCESS；两个自有Vite通过Ctrl-C停止（中断退出1为预期）。最终netstat确认5173/5175/19090不再监听，原9090 PID55276仍在；没有操作用户原9090服务。旧案例脚本另补失败exitCode=1，针对已关闭的隔离端口负向验证，避免结果JSON失败但进程报成功。

### 真实失败、修复和复验

- 前端5项恢复回归先实际失败，再修复后通过；真实浏览器进一步补异步资源/ACK/关房路径，未用占位动画代替玩法。
- 后端第一轮339项有2failure：新握手夹具未结束响应导致header尚未提交，以及Binder测试未使用真实systemEnvironment源名；补真实HTTP断言、正确源名与非默认值验证后通过。第二轮扩充加载用例1error：非法mapId早已被协议拒绝并关连接，测试错误地读取不存在的业务ACK；改为验证真实`INVALID_MESSAGE`/1008和同身份新连接席位复用，第三轮通过。没有放宽生产校验。
- site首次在Element Plus入场动画首帧测边界失败；改为等稳定边界后通过。随后实际查看截图发现浅字白底这一真实缺陷，修复变量并加深/浅主题断言，最终通过。旧登录页captcha/账号服务在该脚本中隔离拦截，页面已有的请求失败提示不代表真实账号功能已验证。
- 首次all已完成双人/四人相同结算，但最后白名单断言把淘汰瞬间在途输入收到的合法`PLAYER_ELIMINATED`判为失败；现在必须同时确认权威HP=0/淘汰状态才接受该拒绝，并完整重跑9/9。没有忽略任意协议错误。
- 旧案例最终正向5/5后，仅补失败结果返回码；在停止的本地5173负向运行确认5项不可连接、总passed=false、进程exit1，不把预期故障注入算成功页面。
- `npm audit`实际返回1：8项既有依赖待维护（5high/2moderate/1low）；没有修包或写“安全全部通过”。现有字面API-key及带默认值secret/password只报告字段/位置、值隐藏，未用真实凭据做探测。

## 剩余限制与未执行

- 真实生产Nginx/证书不在仓库，本机无nginx，因此`nginx -t`、生产HTTPS/WSS/CDN日志与真实代理信任链未执行；只提供独立可审核示例。未部署生产。
- 本轮为本机Chrome与模拟手机触控；实体手机/移动后台、Safari/Firefox、公网丢包抖动、真实慢公网客户端、全容量/长时内存测试未执行。固定120ms延迟与短时load不等于并发承诺。
- 隔离真实JWT/HTTP测试不等于生产账号/数据库整站验证；旧案例验证就绪而非每个交互/所有像素/性能一致性。三人由Java自动化覆盖，本轮真实浏览器完整战斗为2人与4人。
- 仍是单实例内存；重启丢局，不能直接多实例共享状态。本人移动预测仍未启用；再玩回新waiting重新邀请/准备，取得新matchId，不自动替其他人参加。
- 安全维护项需独立处理：现有敏感配置私下确认/外置/必要轮换，旧npm依赖、Java依赖与运行时支持周期维护。未执行全仓历史密钥扫描、Java全量漏洞扫描，也未无计划跨版本改造。

---

以下保留第六阶段及更早历史；其中“本轮/尚未实现”只指对应历史阶段。


更新日期：2026-09-17。**第六阶段完成：浏览器真正可玩到结算的2～4人坦克联机。** 已在原工程接入NetworkGameSession，复用公共online与现有Canvas/输入。独立浏览器完成真实邀请、准备、资源就绪、射击扣血、相同结算和新局；四人、刷新、接管、房主断网、固定延迟和服务器重启均有实际浏览器验证。本轮没有部署生产。

## 第六阶段实际修改

沿用原前端 `C:\yushuai\work\A-Project\yushuai`、后端 `C:\yushuai\work\A-Project-serve\yushuai-service`。先读第五阶段协议/规则/进度与接入代码、核对真实目录和未提交修改；两端没有`.codegraph/`，目标路径未发现额外AGENTS.md。逐文件记录并校验原始/已应用SHA256后写回，不覆盖用户并发改动；保留`Online联动`组名、旧页面与全部资源。没有删除文件、提交或升级依赖。

- 新增`NetworkGameSession`与纯`networkPresentation`；前者只使用传入的公共transport、lobby和roomStore，后者不依赖DOM、Vue或WebSocket。最小start/dispose/submitInput接口与LocalGameSession一致，网络另提供getHud/recover/claimControl。没有第二套online/邀请连接。
- `TankOnlineGame.vue`在服务器确认本人席位和match后懒加载网络会话，复用TankHud、Canvas renderer与tankInput。URL不能供应身份/席位；收到邀请不导航，接受后仍须ACK+含本人的room.snapshot双确认。准备→房主开始→匹配资源loaded→服务器playing/tick0才可输入。
- tankInput增加真实变化回调；网络输入至少间隔50ms、每滚动秒最多20次，持续意图100ms保活，不随RAF。临时send不入ACK/重试历史；断线清操作。socket本地积压超过32768字节转重连，避免旧输入无界积累。每份输入携带seq、epoch和room/match，权限仍由服务器决定。
- 快照默认100ms插值，历史最多32帧/2秒，无速度外推；最新确认画面可在断线后继续只读。旧局/旧tick、退化地形、规则/地图不匹配受校验，缺地图先恢复完整状态。墙由服务器staticMap构造，不随机生成网络地图。本人和其他实体均呈现权威位置，本期不启用可选移动预测；客户端不判命中/HP/毁墙/胜负。
- 2秒缺帧停输入并请求完整恢复，35秒客户端等待期限后返回大厅；服务器的30秒保留权限未改。恢复须原身份、成员、match与epoch确认，ACK不能代替恢复包。多标签显式接管后旧控制失效；readonly结算页也有接管入口。失焦/隐藏中性输入仍受限流，服务器250ms兜底；隐藏只停本标签绘制，回来同步。
- 正常离开现在等待ACK与对应room.left双确认，释放本局RAF、输入/窗口/可见性监听、ResizeObserver、订阅/定时器和房间关联，根级online继续。再玩一次离开旧局、建立新waiting，重新邀请/准备后取得新matchId；不自动替其他玩家参加。异步加载、ACK、控制切换和销毁回调使用代次保护。
- HUD只显示必要生命、时间、结果、重连/只读信息和操作；网络不出现暂停/进行中重开，自己用细白框标记。修复结算后仍出现“等待本局结束”的文案。沿用现有字体、色彩、间距与布局。
- 真实重启验收暴露Vite上游停机plain HTTP500被现有接入代码判永久失败的问题；修复为临时退避，保留401/403和服务端明确retryable=false的停止语义，并加回归。其他业务http.js行为不改。
- 后端生产规则/权限/协议未改；仅测试harness增加可选隔离端口和30分钟硬上限。测试使用19090，原Vite默认9090配置未改；临时Vite配置放在会话工作目录。两端四份文档已更新；35类消息/157结构样本不变。

## 第六阶段实际执行命令与结果

`$session`指 `C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue`。全部日志位于`work/phase6/logs/`，主要测试命令在真实工程执行。

1. 开工基线：前端 **331/331通过**；后端 **332项，331通过、1条件跳过，BUILD SUCCESS**。日志`frontend-baseline.log`、`backend-baseline.log`。

2. 前端最终测试/构建：

```powershell
$files = @(rg --files tests -g '*.test.mjs')
node --test @files
node node_modules/vite/bin/vite.js build --outDir "$session\work\phase6-frontend-dist-final" --emptyOutDir false
```

**376/376通过、0跳过；Vite完整构建成功。** 日志`frontend-final-confirmed.log`、`frontend-build-final.log`；两条既有VueUse PURE注释告警保留，输出新目录未清空原dist。新增45项：22网络会话、18呈现/插值、2临时transport发送、1输入变化/失焦、1leave双确认、1代理500恢复。覆盖授权开局、假URL、独立限流、断线/接管、迟到ACK、缺地图、旧快照、地形与终局、资源释放。早期子代理普通Node测试遇沙箱spawn EPERM，改为`--test-isolation=none`通过；最终以上真实工程普通Node全量执行为准。

3. 后端最终回归：

```powershell
.\mvnw.cmd '-Dtest=Online*Test,BoundedSessionSenderTest,Tank*Test,GameRuntimeTest,DeepSeekStreamClientTest' test
```

**332项，331通过、1条件跳过，0失败/错误，BUILD SUCCESS**，实际Java 1.8.0_251。日志`backend-final.log`。跳过为显式启用的OnlineBrowserHarnessTest，不算通过；该harness另以显式参数三次运行，均1/1正常结束。旧DeepSeek非法JSON测试预期WARN保留。

4. 真实浏览器隔离服务与验收：

```powershell
# 后端三次启动使用browser-stop-1/2/3.flag，覆盖两次真实重启
.\mvnw.cmd '-Dtest=OnlineBrowserHarnessTest' '-Donline.browser.harness=true' '-Donline.browser.port=19090' '-Dyushuai.online.cookie-secure=false' "-Donline.browser.stop-file=$session\work\phase6\browser-stop-1.flag" test
# 前端：临时配置只把本地代理指向隔离19090；默认工程配置仍为9090
node node_modules/vite/bin/vite.js --config "$session\work\phase6\vite-isolated.config.mjs" --host 127.0.0.1 --port 5173 --strictPort
# 使用环境已有Chrome/Playwright，无新增工程依赖
$env:PLAYWRIGHT_MODULE='C:\Users\emmax\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules\playwright\index.mjs'
$env:ONLINE_TEST_URL='http://127.0.0.1:5173'
$env:ONLINE_TEST_OUTPUT="$session\work\phase6\browser-network"
$env:ONLINE_TEST_SCENARIOS='all'
node scripts/verify-tank-network-browser.mjs
# 另运行restart：外部所有者停止/重启隔离服务后写complete文件，脚本本身不停止任何服务
$env:ONLINE_TEST_SCENARIOS='restart'
$env:ONLINE_TEST_RESTART_SIGNAL_DIR="$session\work\phase6\restart-signal-2"
$env:ONLINE_TEST_OUTPUT="$session\work\phase6\browser-restart-fixed"
node scripts/verify-tank-network-browser.mjs
# 最终core重跑，及原单机9组回归
$env:ONLINE_TEST_SCENARIOS='core'
$env:ONLINE_TEST_OUTPUT="$session\work\phase6\browser-network-final"
node scripts/verify-tank-network-browser.mjs
$env:ONLINE_TEST_OUTPUT="$session\work\phase6\browser-local"
node scripts/verify-tank-local-browser.mjs
```

网络脚本初次实际从stage路径执行，验证的是真实工程Vite页面与真实隔离Java服务；同一脚本已写回原工程scripts。结果分别记录，不把重叠场景相加伪装成独立覆盖：

| 场景 | 实际结果 |
| --- | --- |
| 网络all | 9/9；两个匿名浏览器真实邀请/接受/准备/开局，正常键盘和子弹3次扣血到相同服务器结算，再玩新waiting/新match；刷新原身份新epoch；同身份多标签显式接管、旧标签零输入、部分关闭保席；房主掉线后其他tick继续；4人正常战斗及一人双向各120ms固定延迟同结算 |
| 修复后restart | 4/4；真实停止再启动隔离Java服务。两端HTTP接入均实际记录为200→500→500→500→200，重新取票后旧房/局消失，画布退出，创建按钮可用，无自动建局、无无限loading |
| 最终core复跑 | 8/8；重复双人结算/再玩/刷新/接管/房主恢复，新增断言结算HUD不再显示“等待本局结束” |
| 原本地回归 | 9/9；后端503仍可玩、真实键盘/焦点、触屏多指/pointercancel、DPR上限、后台追帧上限、1/2/3机器人真实结算、反复进退后无游戏RAF/监听/观察器残留，原懒加载有效 |

网络驾驶只读WS帧判断正常行走位置，所有操作通过真实UI/键盘，不瞬移/写HP/伪造命中或终局；测得每滚动秒输入不超过20条。页面没有未捕获异常。延迟由测试WebSocket代理按每方向120ms转发真实帧，证明这一功能场景可用，不是公网性能或延迟承诺。单机脚本用测试时钟逐帧推进，未替换规则或世界。

日志：`browser-network.log`、`browser-restart-fixed.log`、`browser-network-final.log`、`browser-local.log`。对应目录有results.json与安全截图；实际查看双人胜者/淘汰者与四人截图。没有保存Cookie、票据、HAR或trace。

首次restart实际失败及结果保留在`browser-restart/`、`browser-restart.log`：游戏已回大厅，但公共连接被plain500阻断。修复生产接入分类、加入回归后，第二次真实停机/重启通过；没有通过刷新页面或跳过重连断言掩盖问题。修复结算文案后又执行core。资源加载缺元数据另加主动完整恢复与回归测试。没有将“测试已写”记成“测试通过”。

5. 收尾运行两端`git diff --check`、`git status --short`，前端`node scripts/check-online-contracts.mjs 'C:\yushuai\work\A-Project-serve\yushuai-service'`核对16项合约副本；四份文档保持一致。临时19090三次harness均经对应stop文件正常结束，Vite用Ctrl-C停止，浏览器上下文全部关闭。最终只读端口检查127.0.0.1:5173及19090的本轮隔离服务已停止；既有IPv6 [::1]:5173进程12004和9090进程55276保留，未操作。

## 第六阶段未验证与范围

- 已验收本机Chrome独立上下文、桌面及触屏/窄视口模拟；未验证实体手机、Safari/Firefox、真实移动系统后台策略、生产HTTPS反代或跨公网丢包/抖动。固定120ms延迟测试不是完整弱网/性能验收。
- 没有满容量压测、长期内存采样、FPS/吞吐保证或生产账号/数据库整站上下文测试。三人服务端测试通过，但本轮真实浏览器完整战斗重点为2人与4人。
- 本期不启用可选本人移动预测；所有位置有约100ms插值延迟，避免额外预测纠偏复杂度；命中/生命/地图/结果始终服务器权威。
- 未实现同房保留全体成员的一键重赛；沿用第五阶段约定，新waiting后重新邀请和准备，服务器再分配新matchId。没有聊天、语音、观战、匹配或永久好友；没有部署、生产邀请或真实凭据输出。

---

以下保留第五阶段及更早历史记录；其中“本轮/尚未实现”仅指对应历史阶段。



更新日期：2026-09-17。**第五阶段完成：Java权威坦克服务端、权限/并发/规则与模拟验证。** 服务端自动化客户端可驱动2～4人完成真实战斗，输入、生命、地形和胜负由Java决定。浏览器网络操作/渲染适配器尚未实现，现有页面联机仍是RoomLobby；本轮没有继续后续阶段或部署生产。

## 第五阶段实际修改

继续在前端 `C:\yushuai\work\A-Project\yushuai` 与后端 `C:\yushuai\work\A-Project-serve\yushuai-service` 增量修改。先读上一阶段四份文档、规则/协议、真实目录与未提交修改；无`.codegraph/`。每个写入文件先比对原始/上次已应用SHA256，保留既有和并发修改；没有删除文件、提交代码、升级依赖或部署。本轮检测到用户把组名改为`Online联动`，用户明确确认保留，故仅同步对应测试，不覆盖caseData.js。

- `game/tank`增加独立Java 8世界、规则/地图、输入、快照、结果和TankGameSession，复用连续碰撞契约。整数规则与JS一致：四方向、砖毁钢留、3HP/不复活、12tick冷却、最后存活胜出、5400tick超时按HP/同分平局。子弹连续碰撞、最多64颗/寿命180tick，终局幂等；没有把循环放进WebSocketHandler。
- 通用`GameSession`/可信工厂隔离大厅与坦克实现，`GameRuntime`使用2个工作线程和64个待执行任务上限，每局最多一个任务；房间状态按会话锁串行，世界推进在全局大厅锁外，tick不查数据库、不写网络。30Hz固定步长/15Hz快照，单次最多补3tick并丢弃超额积压。
- start创建唯一matchId和初始世界，进入15秒loading屏障；各成员当前控制端携带匹配规则/地图就绪后共同playing并发tick0。控制切换使旧loaded失效，未及时就绪明确关闭，不制造胜者。
- game.input仅接收方向、开火、seq、match、epoch及通用信封；认证连接决定身份。校验房间、当前控制连接/epoch、存活、类型、单调序号和20Hz输入限制。输入与普通命令限额分开，玩家窗口跨接管保留，洪泛不推进世界。250ms无合法更新归零，断线/换控制立即清意图；lastInputSeq仅确认实际消费。
- 正常离开移席并排入下一tick淘汰；房主元数据转交，其他玩家继续。断线30秒保留但仍能受伤，同身份恢复当前实际状态，旧连接/旧局无效，淘汰不复活。finished保留不可变结果30秒，可变世界即时释放；到期、空房或取消释放会话。模拟异常明确server_error关闭。
- 初始化/恢复发送静态地图；动态快照含tick、Unix毫秒、已应用输入序号和完整毁砖集合，terrainRevision等于集合大小。game.recovered携带本标签selfControl；重试恢复/room.current/sync即使ACK或恢复帧丢失，也补当前恢复数据而不重复接管；旧局缓存重放不能读取新局。
- 有界发送邮箱保留32条/262144字节限制，仅合并同房/同局尚未发送的周期快照，不能跨越控制消息屏障；tick0/终局、邀请/房间/结算保留。排队/在途超过5秒明确1013断开；关闭由独立2线程/256任务执行器处理，尚未完成关闭仍计接入容量，不能阻塞模拟或无限积累。
- 协议仍为未发布v1、35种消息，扩展地图/serverTime/terrainRevision/selfControl及错误码；157份共享合法/非法样本，JS/Java同时校验。输入租期从上一阶段占位300ms落实为250ms，其余既定速度/规则不改。两端执行相同39份几何/地图样本、9份世界JSON回放，按向量期望逐字段比较，整数容差0；不宣称共用运行时。
- 前端生产逻辑仅更新通用协议校验器；相关旧测试补新loading字段和用户确认的组名。保持现有本地游戏、懒加载和公共online生命周期；同步两端architecture/protocol/game-rules/progress。

## 第五阶段实际执行的命令与结果

`$session`为 `C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue`。日志位于`work/phase5/logs/`；下列验证在真实工程执行，构建输出到新目录，未清空原dist。

1. 开工基线：前端Node测试 **270/270通过**；后端限定测试 **216项，215通过、1条件跳过，BUILD SUCCESS**。日志为`frontend-baseline.log`、`backend-baseline.log`。保留旧页面/资源引用，没有删除引用掩盖问题。

2. 前端最终测试与完整Vite构建：

```powershell
$files = @(rg --files tests -g '*.test.mjs')
node --test @files
node node_modules/vite/bin/vite.js build --outDir "$session\work\phase5-frontend-dist" --emptyOutDir false
```

**331/331通过，0跳过；完整构建成功。** 日志`frontend-final-confirmed.log`、`frontend-build.log`。构建保留两条既有VueUse PURE注释警告，不是零警告构建。现有本地游戏/输入/生命周期Node回归通过；本轮没有重跑第四阶段浏览器32组检查。

3. 后端最终Maven编译与测试（实际Java 1.8.0_251）：

```powershell
.\mvnw.cmd '-Dtest=Online*Test,BoundedSessionSenderTest,Tank*Test,GameRuntimeTest,DeepSeekStreamClientTest' test
```

**332项，331执行通过、1条件跳过，0失败、0错误，BUILD SUCCESS。** 最终日志`backend-final.log`，重新编译104个生产源文件、21个测试源文件。跳过是必须显式启用的`OnlineBrowserHarnessTest`，本轮未启用，不能算通过。旧DeepSeek非法JSON测试预期WARN保留。主要证据：

| 测试 | 实际结果和边界 |
| --- | --- |
| OnlineProtocolValidatorTest | 160通过：157共享合法/非法样本及3项额外方法；拒绝客户端伪造字段、重复标识、地形版本不符 |
| TankGeometryContractTest / TankWorldTest | 40/21通过；前者39共享样本+固定地图，后者9共享世界回放+12边界，包括擦边/连续命中/冷却/上限/5400tick/结算幂等 |
| TankGameSessionTest | 7通过：资源屏障、控制/序号、跨epoch限流、250ms归零、30/15时序/追帧上限、断线被击杀后恢复不复活、淘汰输入拒绝 |
| GameRuntimeTest | 5通过：每局单任务、有界工作池、另一局推进、异常隔离和停止释放；受控线程/时钟验证，不是性能压测 |
| OnlineTankCoordinatorTest | 10通过：含2/3/4人自动化合法输入走真实默认地图并弹击结算，所有成员收到一致单次结果；另覆盖高频/伪造/旧控制/旧局、加载超时、恢复重放、房主离开、多房间及慢发送 |
| OnlineTankIntegrationTest | 3通过：随机本机端口真实HTTP票据/Cookie与原生WebSocket；资源屏障/输入失效/砖毁和重连地形/epoch恢复；伪造字段拒绝；实际定时模拟、正常子弹三次扣血、双方一致结算 |
| BoundedSessionSenderTest | 15通过：快照合并键/控制屏障、字节限制、在途保护、5秒拥塞、独立关闭/重试、失败单次回调；不把模拟线程变成发送线程 |
| 原online身份/HTTP/邀请/房间回归 | 同次Maven执行通过；其中既有真实HTTP/WS与Lobby集成各4项，加坦克3项共11项回环集成，不等于浏览器验收 |

2/3/4人协调测试使用受控时钟和模拟传输端，但经过正式认证连接身份、协议、房间、会话和默认地图物理；客户端只发合法意图，不瞬移或改HP。真实WS坦克测试另使用真实时钟和套接字。不得把这些测试时间当作延迟/吞吐数据。

4. 合约与收尾检查命令：

```powershell
node scripts/check-online-contracts.mjs 'C:\yushuai\work\A-Project-serve\yushuai-service'
# 两个仓库分别执行，使用仓库默认换行配置
git diff --check
git status --short
```

16项合约副本逐字节一致；两端四份文档一致；95个受跟踪目标的已应用SHA256全部匹配，其中本阶段实际新增/变更46个文件；两端`git diff --check`通过，保留仓库换行提示。收尾状态保留原有未提交文件。没有启动Vite或独立浏览器harness；Maven随机端口随测试Context/JVM关闭。只读netstat确认5173无监听，但9090由Java进程55276监听（11:16:32启动）；未认定它属于本轮测试，未停止该进程。CIM来源检查被系统拒绝，因此不声称9090已清空。

失败与修复也保留：首次Java测试编译发现发送测试fixture在构造回调中引用尚未初始化的final字段，修复fixture后编译通过；前端旧loading样本缺少新增地图/时间字段，更新合法样本。第二次后端4项失败：心跳fixture未先排空welcome，被新增5秒拥塞正确关闭；2/3/4人客户端脚本在钢墙前原地行走，改为沿真实空地绕行。均修复测试输入/前置条件，没有放宽碰撞或拥塞规则。只读复核另发现缓存重放漏补game.recovered，修复生产逻辑并加回归。前端末次一项失败是用户同时把组名改为Online联动，确认后只改断言；重新执行最终331项通过。各次失败日志仍保留，不以“写了测试”代替执行结果。

## 第五阶段未验证与阶段边界

- 未实现或验收浏览器网络输入、快照插值、联机Canvas/HUD和重连游戏界面；RoomLobby本身不会自动发送loaded，因此当前页面联机仍会在未就绪时超时。Java服务端能力不等于浏览器联机产品已完成。
- 本轮未重跑真实浏览器/实体手机/Safari/Firefox，也未验证生产HTTPS反代、公网弱网、真实生产账号或完整业务数据库上下文。测试仅本机临时身份和随机端口，没有向生产访客发送邀请。
- 没有满64房/256连接性能压测、长期内存采样或吞吐/FPS数据。慢客户端和多房间测试证明限定场景中的隔离/有界行为，不构成生产性能保证。
- 首版仍是单JVM内存房间，重启不恢复对局；没有Redis/消息队列、观战、聊天、机器人补位或同房重开。依赖/技术主版本与全站布局未改，不自动部署。

---

以下保留第四阶段及更早历史记录；其中“本轮/尚未实现”仅指对应历史阶段。


更新日期：2026-09-16。**第四阶段完成：online联动入口与真正可玩的本地坦克大战。** 1名真人加1～3名机器人均可完成对局；联机继续复用已有邀请/房间，只到waiting/loading，尚未实现Java权威坦克对局。本轮没有继续后续阶段，没有部署生产。

## 第四阶段实际修改

继续修改原前端 `C:\yushuai\work\A-Project\yushuai` 和原后端 `C:\yushuai\work\A-Project-serve\yushuai-service`。先读两端规则、上一阶段architecture/protocol/game-rules/progress、真实目录和未提交修改，复核无`.codegraph/`。逐文件核对原始/已应用SHA256后写入，保留原有未提交修改；没有删除文件、提交代码或更改依赖版本。旧资源与旧页面保留。

- `excellent-cases`之后保留同级`online联动`，仅坦克入口；`/demo/tank-battle`经现有CaseScreenHost的screenLoaders懒加载TankBattlePage。只有点击本地开始才加载LocalGameSession及模拟，进入其他页面不加载坦克引擎。
- 新增复用GameModeSelector和少量registry元数据：自己玩再选1/2/3机器人，默认1；UI与世界构造分别拒绝0、越界、非整数。联机玩复用RoomLobby/online名单；公共online按元数据路径与`mode=online`导航，没有坦克引擎依赖。
- 分离纯模拟world、整数扫掠碰撞、规则/固定手工地图、有限频率机器人、Canvas2D渲染、输入、LocalGameSession、Vue HUD。钢墙/砖墙、坦克履带/炮管、子弹和命中效果均真实绘制；砖墙可毁、钢墙不可毁，3HP、冷却、淘汰、最后存活胜出、180秒按HP结算/同分平局和再玩一次均由本地世界实现。
- 保留tank-v1原速度/尺寸/生命/冷却，新增版本化30×20地图及本地配置；规则使用整数unit/tick。地图全部空地连通，四出生点合法；区分所有墙tileId与砖墙brickId。机器人每6tick感知/瞄准/避弹，BFS寻找对手、正常开火清砖，使用同一移动/碰撞/冷却。固定seed可重放；同格斜对角目标使用普通轴向对齐移动，避免空路径停滞。
- 30Hz固定模拟、RAF绘制、最多补5步、DPR≤2；世界/实体保留普通JS状态，仅低频HUD进入shallowRef。子弹最多64、最长180tick；效果最多64、最长12tick。后台/失焦暂停并清输入；退出、路由卸载、HMR取消RAF、输入监听和ResizeObserver，迟到回调有代次保护。
- WASD/方向键/空格仅游戏区域拥有焦点时拦截，跳过表单、链接、按钮及summary；手机方向/开火支持多指，pointercancel/lostcapture释放。HUD只含生命、时间、暂停/重开/退出、结算和折叠说明。单机不领取/释放online连接，后端503仍可开始。
- 共享`tank-simulation-vectors.v1.json`含39份几何/地图合法非法样本和9份显式世界回放；两端复制一致。Java 8新增TankGeometryContract/TankMapContract和JUnit测试，执行同一39份基础样本及固定地图校验。**Java未执行9份世界回放，也没有完整Java运行时引擎。** JS与Java共享规则/JSON，不声称直接共用一个运行时。
- 同步两端architecture/protocol/game-rules与本进度；协议35类消息未扩展，本地结果不发送为联机权威结果。检查脚本覆盖16项合约副本。

## 第四阶段实际执行的命令与结果

会话目录为 `C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue`，下文`$session`指该绝对路径。实际日志保留在`work/phase4/logs/`；脚本命令都在对应真实工程运行。

1. 开工基线：前端Node测试 **178/178通过**，完整Vite构建通过；后端限定测试 **176项，175通过、1条件跳过，BUILD SUCCESS**。基线日志为`frontend-baseline.log`、`frontend-baseline-build.log`、`backend-baseline.log`。真实工作区可完成构建，没有删除旧引用来掩盖资源问题。

2. 前端最终验证：

```powershell
$files = @(rg --files tests -g '*.test.mjs')
node --test @files
node scripts/check-online-contracts.mjs 'C:\yushuai\work\A-Project-serve\yushuai-service'
node node_modules/vite/bin/vite.js build --outDir "$session\work\phase4-frontend-dist-final" --emptyOutDir false
```

**270/270通过，16项副本字节比对一致，完整构建成功。** 相比178项基线增加3项模式/人数、15项输入/渲染/会话、74项模拟测试。覆盖39基础样本、9世界回放、1/2/3机器人×4seed自然对局、同格机器人边界、冷却/上限/同tick命中/终局幂等，以及焦点/多指/暂停/追帧/释放。最终日志`frontend-tests-final.log`、`frontend-build-final.log`。既有依赖PURE注释告警保留；构建输出到新目录，未清空原dist。

3. 后端最终验证：

```powershell
.\mvnw.cmd '-Dtest=Online*Test,BoundedSessionSenderTest,Tank*Test,DeepSeekStreamClientTest' test
```

**216项，0失败、0错误、1条件跳过，即215项执行通过，BUILD SUCCESS。** 本轮新增40项（39共享动态样本+1固定地图校验），日志`backend-tests.log`。条件跳过是显式启用的浏览器harness，随后单独运行1/1通过。原有DeepSeek非法JSON测试预期WARN保留。先前也实际执行过Java 8独立编译与39样本驱动，通过；最终以这次Maven/JUnit报告为准。

4. 本机Chrome浏览器与真实隔离online服务：

```powershell
# 后端：仅测试身份与online真实实现，不加载业务数据库
.\mvnw.cmd '-Dtest=OnlineBrowserHarnessTest' '-Donline.browser.harness=true' "-Donline.browser.stop-file=$session\work\phase4\browser-stop-1.flag" test
# 前端：原Vite同源代理
$env:NODE_OPTIONS='--dns-result-order=ipv4first'
node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 5173 --strictPort
# 独立验收终端：使用环境已有Playwright/Chrome，不新增项目依赖
$env:PLAYWRIGHT_MODULE='C:\Users\emmax\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules\playwright\index.mjs'
$env:ONLINE_TEST_URL='http://127.0.0.1:5173'
$env:ONLINE_TEST_OUTPUT="$session\work\phase4\browser-lobby"
node scripts/verify-online-lobby-browser.mjs
$env:ONLINE_TEST_OUTPUT="$session\work\phase4\browser-presence"
node scripts/verify-online-browser.mjs
$env:ONLINE_TEST_OUTPUT="$session\work\phase4\browser-lifecycle"
node scripts/verify-tank-online-lifecycle.mjs
$env:ONLINE_TEST_OUTPUT="$session\work\phase4\browser-local"
node scripts/verify-tank-local-browser.mjs
```

**32组最终全部通过：本地游戏9组、单机/online生命周期6组、全站online9组、邀请房间8组。** 邀请只发送给本机临时匿名测试上下文；不保存Cookie、票据、HAR或trace。

- 本地9组：后端接入503仍可玩；实际键盘移动/开火；1/2/3机器人各玩到真实结算并重开；焦点边界；追帧上限；移动多指/pointercancel；DPR上限；反复进入退出后无游戏RAF、监听或观察器残留；页面零未捕获错误。通过浏览器请求验证引擎在点击本地开始前未加载。测试用Playwright时钟逐帧推进，不替换引擎、规则或胜负，也不是性能数据。
- 生命周期6组：两个独立匿名上下文；SPA入场、开始、暂停、退出、返回案例始终只有原来的一个/ws/online且身份不变；B持续看到2人。受控visibility隐藏信号使本地暂停，等待真实服务端心跳往返仍正常；未冻结公共online时钟。说明栏summary实际Space展开/收起正常。
- 原有online/房间17组回归包含匿名互见、多标签合并、刷新、部分标签关闭、断网恢复、本地ID篡改无效、跨标签令牌失效/退出、单活动标签通知、接受后才导航且不增加连接、房主转交/取消、真实30秒到期、准备开始只到loading。没有用本地动画冒充联机对局。

浏览器最终日志：`browser-local-post-fix.log`、`browser-lifecycle.log`、`browser-presence.log`、`browser-lobby.log`；各输出目录保留results.json。已实际查看桌面、移动和结算截图。所有临时浏览器上下文已关闭，harness停止文件结束服务，**harness 1/1通过**；Vite用Ctrl-C停止。收尾检查5173/9090无监听，两端`git diff --check`通过（保留原有换行提示）。

失败/修复记录：暂存Node测试最初遇沙箱子进程限制，改用允许的执行方式后通过。移动输入浏览器断言两次被短暂炮口效果遮挡像素质心误导；诊断显示坦克实际停止，改为等待400ms效果结束后测位置，未放宽位移阈值或修改输入来掩盖问题。复核发现summary空格被拦截、同格机器人空路径停滞，分别修复并增加1项/2项回归后，重新执行270项前端测试、完整构建与本地9组浏览器检查，全部通过。

额外检查记录：临时使用`git -c core.autocrlf=false diff --check`会把原有CRLF识别为尾空白；没有批量改换行，使用仓库默认`git diff --check`在两端重新执行均为exit 0。端口CIM查询未返回可用结果，改用只读netstat确认5173/9090无监听。

## 第四阶段未验证与后续边界

- 未实现/未验收Java权威联机坦克、网络输入/快照/结算/恢复；既有房间仍只到loading。Java世界回放待未来引擎实现后执行，不能用基础契约测试冒充联机完成。
- 浏览器验证为本机Chrome桌面与触屏/窄视口模拟；没有实体手机、Safari/Firefox、生产HTTPS反代、生产账号/数据库整站上下文验收。
- 没有性能压测、长期内存采样或玩法平衡性结论；固定步长/上限/资源释放是代码及功能测试结论，不是虚构FPS/吞吐数据。受控visibility测试不等于所有移动操作系统后台策略验证。
- 未改package/lockfile、Spring Boot/Java版本或全站布局；没有部署、生产邀请或输出真实凭据。接下来的联机游戏必须在用户明确要求的新阶段继续。

---

以下保留第三阶段及更早阶段的历史记录；其中“本轮/尚未实现”均指对应历史阶段。


更新日期：2026-09-16。**第三阶段：跨游戏复用的邀请与房间已完成并通过本地验收。坦克模拟、联机游戏、单机机器人仍未实现。** 本轮只完成本阶段，没有继续制作游戏或部署生产。

## 第三阶段实际修改

先读取上一阶段 architecture.md、protocol.md、game-rules.md、progress.md，检查两个真实工程、父目录/工程规则、未提交修改和构建测试基线。继续修改原前端 `C:\yushuai\work\A-Project\yushuai` 和后端 `C:\yushuai\work\A-Project-serve\yushuai-service`。未发现额外 AGENTS.md 或 `.codegraph/`；遵守会话中的禁止批量删除规则。所有写入通过逐文件 SHA256 原值/已应用值检查，未删除文件，未覆盖用户已有改动，没有提交或部署。

- 后端新增 `GameCatalog`、`InviteRegistry`、`RoomRegistry`、`LobbyCoordinator`，继续使用既有身份、单次票据、WebSocket、限流、发送队列和在线聚合。handler 不承载邀请/房间业务。目录固定坦克标题、2～4人、规则/地图版本；客户端不能指定标题或权限。
- 邀请30秒有效、2秒发送冷却，每身份分别最多5条待发/待收，记录上限1024。pending 不占席；接受检查身份、终态、有效期、房间状态、容量及玩家唯一房间索引，并在同一服务器锁内占位。终态保留120秒以支持幂等；普通请求收据保留既有120秒/每玩家256项限制。
- 自邀、重复发送、重复接受、忙碌、满员、交叉邀请、越权、并发争抢和原请求ACK丢失均由服务端处理。邀请状态发送给双方所有已订阅标签；服务端按活动标志和接收顺序挑一个目标标签 `notify=true`，其余只同步。客户端按 inviteId 去重。
- 每玩家只占一个房间。控制端由服务器 connectionId/controlEpoch 判定，活连接换控制端需要显式 claim；原控制端消失后可通过 current/sync 恢复。正常离开立即移席；全部连接消失立即移出公开在线名单，但房间席位保留30秒并取消准备。部分标签关闭不让整个玩家掉线。
- waiting 房主退出/超时转交最小 seat 的剩余成员，无人则关闭；这条规则按本阶段用户要求覆盖第一阶段旧约定。开始/满员/房主离开/房间关闭/玩家入其他房间时，取消不再有效的邀请。
- 房主且为控制端可邀请/开始，控制端成员可准备/离开。开始要求最少人数、全员在线且准备，进入真实 loading、生成 matchId 并取消邀请，15秒加载超时关闭。**本轮没有游戏引擎，game.loaded/input/recover 仍返回 NOT_READY，不进入 playing。** 当前 loading 成员离开会终止待加载房间；未来 playing 的离开须由游戏生命周期处理，未实现的分支不允许房主终止其他人的对局。
- 前端新增独立邀请/房间 store、公共 lobbyClient、VNode 邀请通知、OnlinePlayerList 和通用 RoomLobby；坦克路由只复用 RoomLobby。App 根级 Provider 和 RoomLobby 领取同一个标签页客户端，不另建坦克专用连接。公共 online 仅接收路由元数据，不导入坦克引擎。
- 在线面板按需显示待处理邀请/返回房间；挑人和浏览复用同一列表。ElNotification 按需引入组件/样式，标题“联动邀请”，正文为纯文本昵称与服务器游戏标题，只有接受/拒绝业务按钮，duration=0。关闭只收起，pending 可从面板重开；过期、取消、终态禁用并关闭。接受必须同时收到 ACK 与自己在对应房间的快照后才导航；收到邀请不跳页。
- 命令退避重试保持原 requestId/消息，掉线不跨连接自动重放副作用；身份切换/释放清理请求、状态、通知及计时器。业务错误不再被当成全局认证错误断开整个在线连接。
- 协议仍为尚未生产发布的开发版 v1：35类消息，98份共享结构样本；新增 activity、invite.sync/snapshot、room.current/absent，补安全身份、目录标题、最少人数、通知标志与对应ACK类型。两端架构/协议文档同步，坦克规则/向量保留未改，未变更依赖和lockfile。

## 第三阶段实际执行的检查

工作目录前缀 `C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue` 以下简称会话目录。以下命令均已实际执行，不是待办。

1. 开工基线：前端全体 Node 测试 **133/133通过**，完整 Vite 构建通过；后端限定测试 **132项/0失败/0错误/1跳过**。基线日志保留于 `work/phase3/logs/*baseline*.log`。真实工作区资源足够完成构建，没有删除旧引用来掩盖上传包差异。
2. 暂存阶段：公共客户端既有23项、新增19项，以及6项UI规则测试分别通过；6个Vue SFC模板/脚本编译通过。最终仍以真实工程全体测试/构建为准。
3. 前端真实根目录：

```powershell
$files = @(rg --files tests -g '*.test.mjs')
node --test @files
node scripts/check-online-contracts.mjs 'C:\yushuai\work\A-Project-serve\yushuai-service'
node node_modules/vite/bin/vite.js build --outDir C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue\work\phase3-frontend-dist --emptyOutDir false
```

**178/178测试通过；10项合约副本字节比对一致；完整构建成功。** 本阶段新增20份协议样本、19项公共邀请/房间测试、6项UI状态规则测试。原有测试保留。构建保留依赖已有 PURE 注释告警，产物写入独立目录，不清空原dist。

4. 后端真实根目录：

```powershell
.\mvnw.cmd '-Dtest=Online*Test,BoundedSessionSenderTest,TankRuleContractTest,DeepSeekStreamClientTest' test
```

**176项/0失败/0错误/1跳过，BUILD SUCCESS，即175项执行通过。** 跳过的是仅显式启动的浏览器测试服务。相对本阶段基线增加20份协议样本、20项业务/传输测试、4项真实HTTP/WebSocket集成测试。实际覆盖最后席位竞争、两个房间争同一玩家、多标签单次通知、同请求重放、重复接受不重新入房、未订阅/非目标越权、冷却/数量/注册表上限、30秒断线边界、房主转交、准备/加载超时。既有DeepSeek非法JSON测试的预期WARN保留，不代表online故障。

5. 真实 Chrome 浏览器（本机，不使用生产身份/访客）：

```powershell
# 隔离后端，仅online真实实现；不加载业务数据库
.\mvnw.cmd '-Dtest=OnlineBrowserHarnessTest' '-Donline.browser.harness=true' '-Donline.browser.stop-file=C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue\work\phase3\browser-stop-2.flag' test
# 前端原项目Vite，原有同源代理
$env:NODE_OPTIONS='--dns-result-order=ipv4first'
node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 5173 --strictPort
# 验收终端，使用环境已有Playwright和Chrome，不修改项目依赖
$env:PLAYWRIGHT_MODULE='C:\Users\emmax\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules\playwright\index.mjs'
$env:ONLINE_TEST_OUTPUT='C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue\work\phase3\browser'
node scripts/verify-online-lobby-browser.mjs
$env:ONLINE_TEST_OUTPUT='C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue\work\phase3\presence-browser'
node scripts/verify-online-browser.mjs
```

邀请/房间 **8组检查全部通过**：3个独立匿名上下文、同身份两标签；单活动标签通知、关闭后重开与拒绝同步；确认接受后导航且路由和RoomLobby不另建连接；刷新/部分标签关闭/断网恢复同房间；房主转交及新房主邀请取消；实际等待30秒服务端过期且duration=0不会提前消失；准备/开始只到loading并正常离开；无未捕获页面错误、移动通知不越界。桌面房间/移动房间/移动通知截图已实际查看，沿用站点主题。收尾补充了接受成功后通知必须关闭的浏览器断言，8组再次全部通过并更新截图；两次本地harness分别使用新的停止文件browser-stop-1.flag与browser-stop-2.flag，两次均正常结束。

原有全站online **9组回归全部通过**：匿名互见、同身份合并、跨首页/案例/登录/坦克路由同连接、刷新/部分标签关闭、本地ID篡改无效、断网恢复、跨标签令牌失效/退出、移动主题、最后标签离线。隔离服务harness显式运行 **1/1通过**，关闭无WARN/线程泄漏告警。测试上下文及浏览器均释放；Vite已停止；实际检查5173/9090无测试监听。

失败尝试如实保留：暂存协议测试第一次被沙箱spawn限制拒绝，获准子进程后通过；初版浏览器脚本动态导入Vite公共模块读取状态，创建了与页面不同的模块实例并读到空房间，导致断言超时。页面实际已入房；修正脚本为被动观察真实WebSocket帧后8组完整通过，没有为通过测试降低生产权限或改变房间行为。

## 未验证事项与运行边界

- 本阶段实际可用的是邀请/房间，**不是完整坦克联机**。game.loaded/input/recover、服务器游戏循环、命中/生命/胜负、本地机器人均未接入；不声称已验证对局中房主离开或游戏恢复。
- 当前单JVM内存状态，有界记录，重启清空；没有分布式共享状态。没有性能/吞吐/承载数字、压测或长时间稳定性测试。
- 浏览器仅验证本机Chrome；未验生产HTTPS反向代理、生产精确Origin配置、真实账号数据库/登录整条业务流程、Safari/Firefox和所有旧案例UI。未运行会连接业务数据库并可能触发初始化器的完整应用测试；测试账号服务只在test源隔离替换。没有真实密钥、凭据、Cookie、票据日志，没有生产邀请和自动部署。
- 前后端源码/规则快照和SHA应用记录在会话目录 `work/phase3/`；主要日志为 `logs/frontend-tests.log`、`frontend-build.log`、`backend-tests.log`、`browser-lobby-final-with-close.log`、`browser-presence-regression.log`、`browser-backend-final.log`。失败日志保留；最终结果/截图在 `browser/` 与 `presence-browser/`。验收报告在会话目录 `outputs/online-phase3-report.md`。

收尾两端 `git diff --check` 无空白错误；只有已有LF/CRLF提示。最终原值/已应用值哈希全部与真实文件一致。

下一阶段需用户明确指定后才开始。以下为历史阶段记录，所述“未实现”按当时范围理解；当前状态以上方第三阶段记录为准。

---


# 第二阶段历史记录

第二阶段记录日期：2026-09-16。当时全站 online 已完成，邀请、房间和坦克对局尚未实现；当前状态以上方第三阶段记录为准。

## 第二阶段实际修改

开工先读取第一阶段 architecture.md、protocol.md、game-rules.md、progress.md，并检查两个真实工程及已有未提交修改。所有工程写入通过逐文件 SHA256 检查，保留已有改动，没有删除文件、git reset/clean/checkout、提交或部署。

- 后端使用第一阶段已加入的 Boot 2.7.15 管理版本 websocket starter，注册原生 `/ws/online`。新增 identity/config/transport/presence 实现，handler 仅转交事件，未将业务状态塞进 handler。
- 同源 `POST /api/online/session` 只接受空 JSON 对象；可选 Bearer 由现有 JwtService 验签并查询真实账户状态。没有令牌则发行专用 HttpOnly Cookie，错误令牌不会静默降级。公开昵称由服务器生成，不读取账号昵称、手机号等资料。
- 随机 wsTicket 最长30秒、成功握手只能消费一次，同时绑定 Cookie、精确 Origin 和身份代数。Cookie/票据只保存摘要；URL无凭据，仅协商 `online-v1`。身份切换撤销旧连接和旧票据；在线身份绝不来自 tabId/localStorage/playerId。
- JwtAuthFilter 仅新增精确 POST 端点豁免；CorsConfig 仅新增该端点的精确来源映射，保留其他API原有行为。未改 JwtService、LoginResultService、http.js、业务配置中的凭据或数据库初始化器。
- 按 playerId 聚合连接；hello后登记，订阅 ACK 后发快照，再发布连续 revision 增量。部分标签关闭不移除玩家；缺口重新同步。服务端主动心跳、超时清理、连接与命令限制、有界身份/票据/幂等注册表和有界串行发送均已实现。
- App.vue 在布局分支外挂 OnlineProvider；每标签公共连接、同源 `/api` fetch 和 `/ws` Vite代理、指数退避、身份变更事件、跨标签 storage 监听、销毁/HMR清理。失败时显示连接状态，不显示虚假0人。UI只有 `online · 人数` 和按需列表，包含自己的访客名，沿用白天/夜间主题。
- 旧案例、第一阶段懒加载坦克入口和所有游戏规则保留。公共 online 不依赖坦克；本阶段不接受实际邀请/房间/游戏命令，返回 NOT_READY。

## 第二阶段实际验证

前端根目录执行：

```powershell
$testFiles = @(rg --files tests -g '*.test.mjs')
node --test @testFiles
node scripts/check-online-contracts.mjs 'C:\yushuai\work\A-Project-serve\yushuai-service'
node node_modules/vite/bin/vite.js build --outDir C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue\work\phase2-frontend-dist --emptyOutDir false
```

- 8个测试文件 **133/133通过**，含新增23项客户端测试。原有20项仍通过。
- 两端合约文档/运行资源/测试向量 **10项字节比对一致**。
- 最终 Vite 总构建成功。产物位于独立目录，不清空原dist。保留原有第三方 PURE 注释告警；没有用删除旧资源掩盖问题。

后端根目录执行：

```powershell
.\mvnw.cmd '-Dtest=Online*Test,BoundedSessionSenderTest,TankRuleContractTest,DeepSeekStreamClientTest' test
```

- 最终 **132 tests / 0 failures / 0 errors / 1 skipped，BUILD SUCCESS**，即131项执行通过。默认跳过的是显式开启的浏览器服务harness，不是失败用例。覆盖22项身份/HTTP单测、19项传输/在线/生命周期测试、4项真实HTTP/WebSocket集成、81项协议、3项规则和已有2项测试。实际重新编译后运行。

真实浏览器验收使用原项目 Vite + 原 online 生产代码；仅账户存储在测试配置中替换为 mock，使用运行时生成的临时测试JWT密钥，不加载业务数据库。执行过：

```powershell
# 后端；显式开启本机9090验收服务，使用未存在过的停止文件
.\mvnw.cmd '-Dtest=OnlineBrowserHarnessTest' '-Donline.browser.harness=true' '-Donline.browser.stop-file=C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue\work\phase2\browser-stop-2.flag' test
# 前端；本机5173，使用原有/api和新增/ws代理
$env:NODE_OPTIONS='--dns-result-order=ipv4first'
node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 5173 --strictPort
# 另一终端，PLAYWRIGHT_MODULE指向环境已有Playwright，CHROME_PATH可覆盖本机Chrome路径
$env:PLAYWRIGHT_MODULE='C:\Users\emmax\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules\playwright\index.mjs'
$env:ONLINE_TEST_OUTPUT='C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue\work\phase2\browser'
node scripts/verify-online-browser.mjs
```

- 两个独立Chrome上下文的 **9组检查全部通过**：匿名互见与自己的名称、同身份多标签只计一次、/x与案例/登录/坦克占位路由不重连、刷新身份保持、部分和最后标签关闭、修改本地ID不能冒充、断网恢复且不显示假0、跨标签凭据变更/退出、移动宽度与白天主题。脚本禁止非本机网络请求。浏览器harness单独启用 **1/1通过**；最终关闭日志无线程未停止/泄漏告警，5173/9090测试监听和测试浏览器均已关闭。

曾失败的尝试也保留日志：测试 mock 服务继承的 Mapper 注入、Java8 HTTP客户端忽略 Origin/拒绝读取流模式401、TestConfiguration导致额外查找主配置，均修在隔离测试层后复验；没有放宽生产权限来让测试通过。截图发现白天主题CSS作用域错误，已修复并增加浏览器断言。关闭验收服务发现发送线程晚于Tomcat释放，已补生命周期修复并复验。未把先前失败或跳过项目写成通过。

## 运行配置、日志和未验证事项

- 当前默认为单JVM内存部署；重启后旧凭据、连接与revision失效，客户端重新接入。生产需显式配置 `yushuai.online.allowed-origins` 为实际精确HTTPS来源、保留 `cookie-secure=true`，反向代理同源 `/api` 与 `/ws` Upgrade。配置细节见architecture.md与protocol.md。未自动修改生产部署或日志配置。
- 浏览器实测在本机Chrome进行；HttpOnly不可由JS读取，默认Secure Cookie在localhost工作。未实测生产HTTPS反代、跨站域名、Safari/Firefox、生产账号数据库及真实账号登录页面的完整业务流程。账户JWT/禁用/退出权限通过隔离HTTP集成测试验证。
- 未运行会连接业务数据库并可能执行 AiSchemaInitializer 的完整应用测试；测试配置显式导入online并禁用数据源，mock仅存在test源。没有生产访客邀请、真实密钥输出或git提交。
- 心跳超时、容量、队列公平性、身份切换竞态和资源释放有确定性测试；这不是压测，没有吞吐、并发承载能力或长时间稳定性数据。完整HMR浏览器操作、所有旧页面UI回归未逐项实测。
- 会话目录为 `C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue`。最终日志位于 `work/phase2/logs/{frontend-tests,frontend-build,frontend-contract-copies,backend-tests-final,browser-acceptance,browser-backend-final}.log`；浏览器图片和结果在 `work/phase2/browser/`；原文件及SHA检查记录在 `work/phase2/originals/`、`original-hashes.json`、`applied-hashes.json`。

下一阶段仍需用户明确指定后再开始。以下保留第一阶段的历史记录，其中“本阶段未实现”指第一阶段当时状态。

---


# 第一阶段历史记录

第一阶段记录日期：2026-09-16。当时第一阶段完成，第二阶段尚未开始；当前状态以上方第三阶段记录为准。

## 本阶段范围与实际修改

检查现有接入点、固定协议和规则、建立可测试骨架。前端真实工程 `C:\yushuai\work\A-Project\yushuai`，后端真实工程 `C:\yushuai\work\A-Project-serve\yushuai-service`；没有另建独立演示项目。

已读取用户指定的前端 package.json/lockfile/App/router/caseData/CaseScreenHost/auth/http，以及后端 pom/JwtAuthFilter/JwtService/LoginResultService 和相关配置。开工时未找到上一阶段 online 文档或额外 AGENTS.md；两边原有未提交改动均作为基线保留。写入前逐文件核对 SHA256，只对原工作区副本做增量修改，不运行删除、reset、checkout、clean 或提交。

- 两端建立 architecture.md、protocol.md、game-rules.md、progress.md，以及5份合约/配置/样本 JSON。
- 固定30类消息、身份ID区别、方向/字段上限/上下文、ACK/错误/重试、邀请与房间状态机、并发接受/房主离开/掉线/恢复。
- 增加 JS/Java 结构校验器，共同消费78条协议样本；版本、类型、方向、隐私字段、未知字段、UTF-8大小、Unicode长度、数值、控制代数等均有合法/非法验证。
- 增加版本化 tank-v1 规则与两个运行时的纯规则函数，共同消费27条合法、10条非法向量；没有完整坦克引擎。
- 固定模拟30Hz、快照15Hz、输入上限20Hz、邀请30秒、断线保留30秒。64个在线身份的最坏合法presence批次已做32KB容量边界测试；这不是吞吐/并发性能测试。
- 前端只在既有 router、caseData、CaseList 三文件上增量改动：优秀案例之后添加同级 online联动，新增 `/demo/tank-battle` 独立懒加载页，保留旧案例。新增 online 状态/身份投影及游戏模块边界，页面仅显示未开放状态。
- 后端现有文件只改 pom.xml：增加 spring-boot-starter-websocket，并沿用父级 compiler plugin 版本设置 Java8 `-Xpkginfo:always`，解决纯职责 package-info 产生的编译告警。新增 online 包与测试/资源，不修改 JwtAuthFilter、JwtService、LoginResultService、application.yml 或既有业务行为。
- 公共online不依赖坦克，游戏状态不进入Vue深响应式；本阶段没有注册WebSocket端点、定时任务、真实连接/邀请/房间，也没有自动部署。

## 实际运行的基线检查

运行环境：Node 23.10.0、npm 11.16.0、Java 1.8.0_251、Maven wrapper 3.9.12。前端锁定版本见architecture.md，未更改前端依赖与lockfile。

| 工程/命令 | 实际结果 |
| --- | --- |
| 两端 `git status --short`、定向 `git diff`、`rg --files`、文件/父目录检查 | 确认真实工程、既有改动、无online旧阶段记录；未删除旧页面或引用 |
| 前端 `node --test tests/face-startup.test.mjs tests/model-loading.test.mjs tests/stagePrefetch.test.mjs` | 已有20/20通过 |
| 前端 `node node_modules/vite/bin/vite.js build --outDir C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue\work\baseline-frontend-dist --emptyOutDir false` | 基线构建成功；真实工作区没有此次构建所需的资源缺失问题 |
| 后端 `.\mvnw.cmd -v` | Maven 3.9.12 / Java8 |
| 后端 `.\mvnw.cmd -DskipTests compile` | BUILD SUCCESS；修改前编译结果已最新 |
| 后端 `.\mvnw.cmd "-Dtest=DeepSeekStreamClientTest" test` | 已有2/2通过，不加载Spring上下文 |

前端第一次测试因沙箱spawn EPERM失败，获准允许本地子进程后同测试通过。第一次通过npm PowerShell入口传递构建参数失败，改用项目本地Vite入口后成功。失败尝试有保留日志，未将它们记录为通过，也没有为此改动旧代码。暂存验证中的不支持Node参数、测试隔离失败已改用支持的命令后通过；最终验收均在真实工程运行。

## 最终验收命令与结果

在前端根执行：

```powershell
$testFiles = @(rg --files tests -g '*.test.mjs')
node --test @testFiles
node scripts/check-online-contracts.mjs 'C:\yushuai\work\A-Project-serve\yushuai-service'
node node_modules/vite/bin/vite.js build --outDir C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue\work\phase1-frontend-dist --emptyOutDir false
```

- 全部7个测试文件：**110 tests / 110 pass / 0 fail / 0 skipped**。其中旧20、协议82（78共享样本+4边界）、规则3、骨架4、配置1。
- 两端契约的文档/运行/测试资源：**10项逐字节比对全部一致**。
- Vite总构建：成功；无清空目录、未覆盖工程原dist。保留既有 `@vueuse/core` PURE 注释位置告警。
- 产物静态核验：有独立 TankBattlePage JS/CSS chunk，入口动态import，初始HTML/案例数据不预加载坦克页。该检查不是浏览器实测。
- 最后新增room_started原因码与样本后已重跑全套110测试和副本比对；这次仅修改未挂接UI的协议数据及文档，没有重复无关Vite构建。

在后端根执行：

```powershell
.\mvnw.cmd "-Dtest=OnlineProtocolValidatorTest,TankRuleContractTest,DeepSeekStreamClientTest" test
```

- **86 tests / 0 failures / 0 errors / 0 skipped，BUILD SUCCESS**：协议81（78共享样本+3边界）、规则3、已有2。
- 加入骨架后实际重编译过75个main源文件与4个test源文件；不是只依赖旧target假定可编译。
- 首轮新package-info产生非致命编译warning；增加Java8编译参数后再次重编译，warning已消失。DeepSeek已有非法JSON测试预期打印WARN，测试通过。
- 两端 `git diff --check` 未报告空白错误；原有Git LF/CRLF提示保留，未格式化全仓库。

## 日志与未验证事项

本次会话目录：`C:\Users\emmax\Documents\Codex\2026-09-16\yushuai-yushuai-service-agents-md-vue`。中间暂存/日志放work；源码实际已写回上方两工程。主要日志：

- `work/logs/frontend-acceptance-tests.log`：最终110测试。
- `work/logs/frontend-final-build.log`、`frontend-final-lazy-chunk.log`：最终UI构建与懒加载产物检查。
- `work/phase1/backend-acceptance-tests.log`：最终86测试。
- `work/phase1/backend-phase1-tests-final.log`：编译告警修复后的真实重编译记录。
- `work/logs/frontend-baseline-*-retry.log`、`work/phase1/backend-*-baseline.log`：基线日志。
- `work/phase1/frontend-originals/`、`frontend-original-manifest.json`、`applied-hashes.json`：原文件快照/增量写入哈希记录。

尚未验证浏览器视觉、窄屏、真实页面跳转和所有旧页面的完整UI回归。未启动应用/服务或访问生产；未运行会连接配置数据库并可能触发AiSchemaInitializer的完整 `@SpringBootTest`。未验证真实WebSocket认证、并发接受/房间权限/重连、完整碰撞模拟、机器人或性能；它们本阶段只有契约和模块边界，不是可玩功能。没有输出或提交真实密钥，没有向生产访客发送邀请，没有自动部署或git提交。

下一阶段必须先读三份协议/规则文档及本进度，按用户明确指定的阶段继续；不能仅因为骨架可编译就直接实现或上线完整游戏。

