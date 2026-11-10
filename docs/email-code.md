# 邮箱验证码模块

本模块提供注册、绑定邮箱可复用的验证码发送与一次性校验能力。默认端口为 `9090`，真实发信使用阿里云 DirectMail 的触发邮件通道：`smtpdm.aliyun.com:465`，连接建立时即启用 SSL。发件人为「于舒爱 <verify@chat.yushuai.online>」，默认 5 分钟有效期对应的主题为 `【于舒爱】您的注册验证码，5 分钟内有效`。正文采用内联样式的品牌模板，不加载外部图片、字体、CSS 或 JavaScript。

## 邮件展示与前后对比

品牌名与域名统一保存在 `EmailCodeMailTemplate.SITE_NAME`（`于舒爱`）和 `SITE_DOMAIN`（`yushuai.online`）。`SITE_URL` 由 `"https://" + SITE_DOMAIN` 派生，结果为 `https://yushuai.online`，HTML 中通过参数引用这些常量，不散落硬编码域名。`buildVerifyCodeSubject(int expireMinutes)` 使用 `String.format` 组合品牌、场景和有效期；`buildVerifyCodeHtml(String code, int expireMinutes)` 接收验证码与有效分钟数，HTML 不写死这两个参数。发件人使用带显式 `UTF-8` 编码的 `InternetAddress`，邮件头和正文保持一致的品牌名。

用户反馈的线上旧邮件主题为「验证码」、显示名为「到我的」；本仓库在此次重构前已将它们分别调整为 `「于舒爱」验证码` 和「于舒爱」。此次进一步统一品牌来源、显式编码和模板结构：

| 展示项 | 重构前仓库模板 | 重构后模板 |
| --- | --- | --- |
| 发件人 | 配置中的「于舒爱」显示名 | 从 `SITE_NAME` 取「于舒爱」，显式 UTF-8 编码；发信地址不变 |
| 主题 | `「于舒爱」验证码` | `【于舒爱】您的注册验证码，5 分钟内有效`，分钟数随传入参数变化 |
| 顶部与场景 | 「邮箱验证」标题和通用验证码提示 | 网站名、指向 `https://yushuai.online` 的域名链接，以及纯文本「您正在注册/验证 于舒爱（yushuai.online）账号」 |
| 验证码与提醒 | 30px 加粗、字间距、有效期及忽略提示 | 保留验证码展示，明确有效分钟数、请勿透露给他人及非本人操作忽略提示 |
| 底部 | 仅忽略提示 | 自动发送请勿回复，以及纯文本 `© 2026 于舒爱 yushuai.online` |
| 布局与配色 | 简单 div 卡片 | 最大宽度 480px 的移动端可读布局；内联样式，标题、品牌域名链接和验证码区块使用 `#4F46E5` |

域名展示调整的四处对照如下。顶部是模板中唯一的链接；正文说明和落款均保持纯文本。

| 位置 | 调整前 | 调整后 |
| --- | --- | --- |
| 品牌区 | 纯文本 `chat.yushuai.online` | 文本 `yushuai.online`，链接目标 `https://yushuai.online`，内联样式 `color:#4F46E5;text-decoration:underline` |
| 正文说明 | `您正在注册/验证 于舒爱（chat.yushuai.online）账号` | `您正在注册/验证 于舒爱（yushuai.online）账号` |
| 落款 | `© 2026 于舒爱 chat.yushuai.online` | `© 2026 于舒爱 yushuai.online` |
| 常量 | `SITE_DOMAIN = "chat.yushuai.online"` | `SITE_DOMAIN = "yushuai.online"`；新增 `SITE_URL = "https://" + SITE_DOMAIN` |

发信协议层继续使用 `verify@chat.yushuai.online`：发件地址、SMTP 认证用户名和现有 SMTP 配置均保留。旧子域名只在上表历史对照或发信地址中出现，当前模板的展示域名统一为主域名。

原有 SMTP 参数、发信调用、验证码生成与限流规则沿用现有实现。重启后端后，新发送的邮件使用新模板；已经收到的邮件不会改变。

本次模板重构通过 12 项相关测试，包括邮件序列化后重新解析的 UTF-8 发件人和主题、动态验证码与有效期、HTML 转义及配置装配；未进行真实投递。

## 目录结构

以下列出本模块全部源码、配置及测试；同包 DTO 为 Controller 的静态内部类。

```text
yushuai-service/
├─ pom.xml
├─ docs/
│  └─ email-code.md
├─ src/main/resources/
│  └─ application.yml
├─ src/main/java/com/yushuai/yushuai_service/
│  ├─ config/
│  │  └─ JwtAuthFilter.java                  # 精确放行两个 POST 路径
│  └─ emailcode/
│     ├─ EmailCodeController.java            # HTTP 入参校验；SendRequest / VerifyRequest
│     ├─ EmailCodeService.java               # 生成、摘要、限流、发信、一次性校验
│     ├─ CodeStore.java                      # 原子占用、消费、失败撤销接口
│     ├─ MemoryCodeStore.java                # ConcurrentHashMap 单实例实现
│     ├─ RedisCodeStore.java                 # Lua 原子限流和消费，多实例共享
│     ├─ MailSender.java                     # 邮件发送抽象
│     ├─ SmtpMailSender.java                 # !dev，Jakarta Mail HTML 邮件
│     ├─ EmailCodeMailTemplate.java          # 品牌常量、主题与 HTML 模板
│     ├─ MockMailSender.java                 # dev，只记录安全日志
│     ├─ EmailCodeProperties.java            # 业务配置及启动校验
│     ├─ EmailCodeConfiguration.java         # 后端切换、Clock、定时清理
│     ├─ EmailCodeResponse.java              # 统一 code / msg
│     ├─ EmailCodeException.java             # HTTP 状态及业务错误码
│     └─ EmailCodeExceptionHandler.java      # 本模块异常转换，不回显堆栈
└─ src/test/java/com/yushuai/yushuai_service/emailcode/
   ├─ EmailCodeConfigurationTest.java
   ├─ EmailCodeControllerTest.java
   ├─ EmailCodeFlowTest.java
   ├─ EmailCodeMailTemplateTest.java
   ├─ EmailCodeTestClock.java                # 可推进时钟，避免等待真实冷却/过期
   ├─ MailSenderTest.java
   ├─ MemoryCodeStoreTest.java
   └─ RedisCodeStoreTest.java
```

## Maven 与 Java 17

原项目使用 Spring Boot 2.7 / Java 8，本次按需求升级为 Spring Boot `3.5.16` / Java `17`。既有 Servlet、WebSocket、生命周期注解已由 `javax` 改为 `jakarta`；`javax.sql`、`javax.crypto`、`javax.imageio` 属于 JDK API，继续保留。

IDEA 的 Project SDK、语言级别、目标字节码，以及 `YuShuaiApplication` 运行配置的 JRE 都应使用 17（本机 SDK 名称为 `ms-17`），Maven Runner 也应选择同一 JDK。编译配置和运行配置分别生效，只改 Project SDK 不会覆盖运行配置里手动指定的 `1.8`。若报 class file version `61.0` / 最高支持 `52.0`，说明仍在用 Java 8 启动 Java 17 产物，应修正启动 JRE。

`pom.xml` 的父版本、Java 版本及新增依赖如下，三个 starter 的版本由 Spring Boot 统一管理：

```xml
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.5.16</version>
    <relativePath/>
</parent>

<properties>
    <java.version>17</java.version>
</properties>

<dependencies>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-mail</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-redis</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-validation</artifactId>
    </dependency>
</dependencies>
```

项目原有 MyBatisPlus 依赖同步更换为 `com.baomidou:mybatis-plus-spring-boot3-starter:3.5.18`，`ServiceImpl` 的包名调整为 `com.baomidou.mybatisplus.spring.service.impl.ServiceImpl`。MySQL 驱动更换为 `com.mysql:mysql-connector-j`，使用 Boot 管理的版本。已有 web、websocket、测试等依赖继续保留。

## application.yml 配置

下面是实际配置中与本模块有关的内容。合并时分别放入已有 `spring` / `yushuai` 节点，不要在同一 YAML 文档创建重复根节点。其他数据库、JWT 等既有配置继续由项目自行提供。

```yaml
spring:
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6379}
      password: ${REDIS_PASSWORD:}
      database: ${REDIS_DATABASE:0}
      connect-timeout: 2s
      timeout: 2s

yushuai:
  email-code:
    store: ${EMAIL_CODE_STORE:memory}
    ttl: 5m
    cooldown: 60s
    daily-limit: 5
    max-verify-attempts: 5
    zone: Asia/Shanghai
    from-address: verify@chat.yushuai.online

---
spring:
  config:
    activate:
      on-profile: "!dev"
  mail:
    host: smtpdm.aliyun.com
    port: 465
    protocol: smtp
    username: verify@chat.yushuai.online
    password: ${DIRECTMAIL_SMTP_PASSWORD}
    default-encoding: UTF-8
    test-connection: false
    properties:
      "[mail.smtp.auth]": true
      "[mail.smtp.ssl.enable]": true
      "[mail.smtp.ssl.checkserveridentity]": true
      "[mail.smtp.starttls.enable]": false
      "[mail.smtp.connectiontimeout]": 5000
      "[mail.smtp.timeout]": 5000
      "[mail.smtp.writetimeout]": 5000
      "[mail.debug]": false
```

这里使用 `smtp` 协议搭配 `mail.smtp.ssl.enable=true` 实现 465 隐式 SSL。SMTP 用户名与发信地址一致；密码是 DirectMail 控制台为该发信地址设置的 SMTP 密码。生产环境不启用 `dev`，必须注入 `DIRECTMAIL_SMTP_PASSWORD`，缺失时启动失败；配置中没有默认密码。`test-connection=false` 表示启动时不主动连接 SMTP，实际投递仍会检测连接和认证错误。

发件人显示名和主题由 `EmailCodeMailTemplate` 统一生成，不再使用 `from-name`、`subject` 两个展示配置字段；`from-address` 仍沿用配置。验证码有效期继续读取 `ttl`，发送时将有效分钟数传给主题与 HTML 构建方法。

## 存储、限流和校验规则

- 使用 `SecureRandom` 生成 6 位数字，允许前导零；新验证码替换旧验证码，有效期 5 分钟。
- 邮箱统一转为小写，因此同一邮箱不同大小写共享验证码及额度。HTTP 校验拒绝空白、换行、显示名和非法邮箱。
- 每次发信前，先原子检查并记录邮箱额度：60 秒内最多一次、每天最多五次；并发请求也不能绕过。
- 自然日按 `Asia/Shanghai` 计算。Redis key 为 `email-code:{邮箱SHA256}:daily:yyyyMMdd`，日计数在下个本地午夜过期。60 秒冷却使用独立 key，跨午夜也继续生效。
- Redis 的验证码 key、冷却 key、日计数 key 共用邮箱 hash tag，兼容 Redis Cluster 同槽 Lua 操作。存储的验证码是 `SHA-256(规范邮箱 + ":" + 验证码)` 摘要，没有验证码明文。
- 校验成功即原子删除验证码，多个并发校验最多一个成功。验证码过期或连续五次提交错误的六位数字后失效；参数格式错误在入参校验阶段拒绝。
- SMTP 失败返回 `503`，尽力删除本次验证码；已占用的发送次数和冷却时间不回滚。撤销通过本次 reservation 标识比较，不会误删并发产生的更新验证码。如果此时存储也不可用，记录安全错误日志，残留验证码按 TTL 过期。
- 日志仅记录收件邮箱、异常类型及安全错误描述，不记录验证码、密码、邮件正文或可能包含敏感信息的原始异常堆栈。

当前项目没有既有 Redis，因此默认 `memory`。内存实现仅适用于单实例，应用重启后验证码与额度全部清空，过期内容会定时清理。多实例或需要跨重启保留限流时，必须设置 `EMAIL_CODE_STORE=redis`，所有实例连接同一 Redis。

Redis 模式连接失败或脚本执行失败时返回 `503`，不会自动降级到内存，以免绕过已有额度。切换存储后，旧后端里的验证码不会迁移，应在部署时考虑尚未到期的验证码。

## 启动

完整应用仍需项目原有的数据库、JWT 等配置。以下仅演示本模块新增的环境变量。运行前将 `JAVA_HOME` 指向本机 JDK 17，不要使用当前机器默认的 Java 8。

### 本机真实 SMTP 联调（smtp-local）

Windows 本机不能直接使用生产容器内网数据库 `172.17.0.17:3306`。IDEA 的 `YuShuaiApplication` 本地运行配置使用 `smtp-local`，JRE 使用 `ms-17`。此 profile 导入现有 `application-dev.yml` 的公网数据库配置，但不激活 `dev`，因此仍装配真实 `SmtpMailSender`；同时只在该 profile 关闭博客、AI 自动建表，并绑定 `127.0.0.1:9090`。验证码发送和校验不访问 MySQL。邮箱登录等数据库业务仍要求正确的数据库连接和已经完成的表迁移。

在 IDEA「运行 → 编辑配置 → YuShuaiApplication」确认 Active profiles 为 `smtp-local`，并在环境变量中设置 `DIRECTMAIL_SMTP_PASSWORD` 为 DirectMail SMTP 密码；不要将密码写入 YAML、程序参数、日志或聊天。若 IDEA 保留旧配置，请重新打开项目后确认。缺少该环境变量仍会拒绝启动。

也可以在 PowerShell 里使用隐藏输入启动真实发信联调：

```powershell
$env:JAVA_HOME = 'C:\Users\emmax\.jdks\ms-17.0.17'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$env:SPRING_PROFILES_ACTIVE = 'smtp-local'
$env:EMAIL_CODE_STORE = 'memory'
$smtpSecret = Read-Host 'DirectMail SMTP 密码' -AsSecureString
$env:DIRECTMAIL_SMTP_PASSWORD = [System.Net.NetworkCredential]::new('', $smtpSecret).Password
.\mvnw.cmd spring-boot:run
```

启动日志出现 `Started YuShuaiApplication` 和 `Tomcat started on port 9090` 后再点击网页发送按钮。若页面仍提示无法连接，检查本地前端代理或 `VITE_API_BASE` 是否指向 `http://localhost:9090`；本地网页应通过本地后端代理调用接口。此本地配置不改变服务器上的 `prod` 数据库连接和初始化策略。

PowerShell 本地开发：

```powershell
$env:JAVA_HOME = 'C:\Users\emmax\.jdks\ms-17.0.17'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$env:SPRING_PROFILES_ACTIVE = 'dev'
$env:EMAIL_CODE_STORE = 'memory'
.\mvnw.cmd spring-boot:run
```

Bash 本地开发（JDK 路径按实际修改）：

```bash
export JAVA_HOME=/path/to/jdk-17
export PATH="$JAVA_HOME/bin:$PATH"
export SPRING_PROFILES_ACTIVE=dev
export EMAIL_CODE_STORE=memory
./mvnw spring-boot:run
```

`dev` 只使用 `@Profile("dev") MockMailSender`，不发真实邮件，也不输出验证码。可以用 curl 检查参数、成功响应及限流；若要验证成功消费，需要真实收信，或在自动化测试中注入捕获验证码的测试 `MailSender`。不要为调试把验证码加入接口响应或日志。

真实 SMTP + Redis，PowerShell 通过隐藏输入为当前进程注入 SMTP 密码，不将密码文本写入命令历史或仓库：

```powershell
$env:SPRING_PROFILES_ACTIVE = 'prod'
$env:EMAIL_CODE_STORE = 'redis'
$env:REDIS_HOST = '127.0.0.1'
$env:REDIS_PORT = '6379'
$smtpSecret = Read-Host 'DirectMail SMTP 密码' -AsSecureString
$env:DIRECTMAIL_SMTP_PASSWORD = [System.Net.NetworkCredential]::new('', $smtpSecret).Password
.\mvnw.cmd spring-boot:run
```

Bash 同样通过隐藏输入注入：

```bash
export SPRING_PROFILES_ACTIVE=prod
export EMAIL_CODE_STORE=redis
export REDIS_HOST=127.0.0.1
export REDIS_PORT=6379
read -r -s -p 'DirectMail SMTP 密码: ' DIRECTMAIL_SMTP_PASSWORD
printf '\n'
export DIRECTMAIL_SMTP_PASSWORD
./mvnw spring-boot:run
```

Redis 如需密码，通过部署平台的 secret 环境变量设置 `REDIS_PASSWORD`。正式部署同样由平台的 secret 配置注入 `DIRECTMAIL_SMTP_PASSWORD`，无需把秘密写进启动脚本、YAML 或 Git。

## HTTP 与 curl

两个接口均允许未登录调用，只精确放行对应 POST 路径，其他认证行为沿用原项目。请求头为 `Content-Type: application/json`，响应始终使用 `code` / `msg`，不返回验证码或异常堆栈。

| 场景 | HTTP | code | msg |
| --- | --- | --- | --- |
| 发送或校验成功 | 200 | 0 | ok |
| JSON、邮箱、验证码格式非法 | 400 | 400 或 40001 | 对应友好参数提示 |
| 验证码错误、过期、已使用或尝试耗尽 | 400 | 40002 | 验证码错误或已过期 |
| 60 秒内重复发送 | 429 | 42901 | 发送过于频繁，请稍后再试 |
| 自然日达到五次 | 429 | 42902 | 今日验证码发送次数已达上限，请明天再试 |
| SMTP 失败 | 503 | 50301 | 邮件发送失败，请稍后再试 |
| 验证码存储不可用 | 503 | 50302 | 验证码服务暂不可用，请稍后再试 |
| 不支持的 Content-Type | 415 | 415 | 请使用 JSON 格式提交请求 |
| 其他异常 | 500 | 500 | 服务器内部错误，请稍后再试 |

Bash 发送、验证、非法邮箱测试：

```bash
curl -i -X POST 'http://localhost:9090/api/auth/email-code' \
  -H 'Content-Type: application/json' \
  --data '{"email":"user@example.com"}'

curl -i -X POST 'http://localhost:9090/api/auth/email-code/verify' \
  -H 'Content-Type: application/json' \
  --data '{"email":"user@example.com","code":"123456"}'

curl -i -X POST 'http://localhost:9090/api/auth/email-code' \
  -H 'Content-Type: application/json' \
  --data '{"email":"not-an-email"}'
```

PowerShell 使用 `curl.exe`，通过标准输入传 JSON，避免 Windows PowerShell 的原生命令参数引号差异：

```powershell
'{"email":"user@example.com"}' | curl.exe -i -X POST 'http://localhost:9090/api/auth/email-code' -H 'Content-Type: application/json' --data-binary '@-'

'{"email":"user@example.com","code":"123456"}' | curl.exe -i -X POST 'http://localhost:9090/api/auth/email-code/verify' -H 'Content-Type: application/json' --data-binary '@-'

'{"email":"not-an-email"}' | curl.exe -i -X POST 'http://localhost:9090/api/auth/email-code' -H 'Content-Type: application/json' --data-binary '@-'
```

`user@example.com` 是占位邮箱，真实投递测试请换为自己可收信的地址；`123456` 只是占位验证码，必须换为邮件中的实际六位数字。dev 环境无法从日志获得它。发送后立即再次执行发送命令应获得 `42901`；真实验证码验证成功后再次提交同一验证码应获得 `40002`。发送成功响应表示 SMTP 服务器已接受请求，最终收件箱到达情况仍以实际收信为准。

```json
{"code":0,"msg":"ok"}
```

## 注册与绑定业务接入

当前 `/verify` 只消费一次性验证码，还没有修改既有手机号注册接口，也没有创建用户或绑定数据库邮箱。前端收到独立 `/verify` 的 `code=0` 后，不能把这个结果当成后续注册或绑定请求的授权凭证。

真正接入注册或绑定时，应让客户端把邮箱和验证码直接提交到相应业务接口，在服务端业务事务内调用 `EmailCodeService.verify(email, code)`，验证成功后继续写入该次注册或绑定数据。Redis/内存消费不属于数据库事务，数据库写入回滚不会恢复验证码，需要用户重新申请。绑定接口还应使用当前登录用户身份决定写入目标。

## 自动化验证

使用 JDK 17 执行 Maven 测试。测试不会真实发信；完整应用烟雾测试显式使用 dev，并隔离数据库访问。

模块测试覆盖 HTTP 校验及统一响应、JWT 匿名路径、生成与大小写规范化、SMTP 失败及敏感日志检查、5 分钟过期、60 秒冷却、自然日计数、跨午夜、错误次数失效、并发发送和并发一次性消费。真实 Redis 测试另覆盖 Lua 及 key TTL。

```powershell
$env:JAVA_HOME = 'C:\Users\emmax\.jdks\ms-17.0.17'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\mvnw.cmd --no-transfer-progress test
```

```bash
export JAVA_HOME=/path/to/jdk-17
export PATH="$JAVA_HOME/bin:$PATH"
./mvnw --no-transfer-progress test
```

Redis 集成验证使用 `REDIS_TEST_PORT` 开关，只连接回环地址上的测试 Redis。请准备专用测试实例和空数据库，不要指向业务 Redis 或真实数据。未设置该变量时，相关集成测试跳过；内存实现、HTTP、发信器等测试仍运行。

假设已准备好监听 `127.0.0.1:16379` 的专用测试 Redis，可单独执行真实 Lua 集成测试：

```powershell
$env:REDIS_TEST_PORT = '16379'
.\mvnw.cmd --no-transfer-progress '-Dtest=RedisCodeStoreTest' test
```

```bash
REDIS_TEST_PORT=16379 ./mvnw --no-transfer-progress -Dtest=RedisCodeStoreTest test
```

测试使用 UUID 标记各自的测试 key，仅清理明确创建的 key，不执行 `FLUSHDB` 或批量扫描删除。

初次实现时的验证（2026-11-10）：JDK 17 执行 `mvnw.cmd package` 成功，共 441 项测试，439 项通过，原有浏览器/负载条件测试 2 项跳过；其中本模块 48 项全部通过，包含 9 项真实 Redis 测试。没有进行真实 SMTP 投递。可执行产物为 `target/yushuai-service-0.0.1-SNAPSHOT-boot.jar`。

## 官方参考

- DirectMail 的 `smtpdm.aliyun.com`、465 SSL 和 SMTP 身份配置见 [阿里云 SMTP 发送说明](https://www.alibabacloud.com/help/en/direct-mail/user-guide/send-emails-using-smtp)。
- `JavaMailSender` 自动装配和超时参数见 [Spring Boot Sending Email](https://docs.spring.io/spring-boot/reference/io/email.html)。
- Boot 3.5 的 Java 17 基线见 [Spring Boot 3.5 系统要求](https://docs.spring.io/spring-boot/3.5/system-requirements.html)；MyBatisPlus Boot3 坐标见 [官方安装文档](https://baomidou.com/en/getting-started/install/)。
