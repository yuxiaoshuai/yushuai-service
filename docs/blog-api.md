# 博客文章接口与启用说明

前端博客默认通过 `/api/blog` 保存和读取数据。文章、分类标签、正文图片和封面图片存储在当前 MySQL 数据源中。前端已有浏览器本地 IndexedDB 数据保留原样，不会自动迁移或自动发布。

## 管理密码与会话

手动打开前端 `/blog/manage` 后先显示密码验证页，验证通过才可编写和管理文章。公开页面不提供文章管理、写文章或编辑入口。普通账号登录不会授予文章管理权限，公开阅读不需要管理密码。

密码仅在后端使用 BCrypt 校验，前端不会包含密码或哈希。当前后端配置已保存指定初始密码的 BCrypt 哈希。部署时可用环境变量覆盖（PowerShell 中请使用单引号，保留哈希中的 `$`）：

```powershell
$env:BLOG_ADMIN_PASSWORD_HASH = '使用 BCryptPasswordEncoder 生成的完整哈希'
.\mvnw.cmd spring-boot:run
```

对应 Spring 配置为 `yushuai.blog.admin-password-hash`。空值或无效哈希会关闭密码登录并返回 503；修改后重启后端。密码按原始字符串校验，不会去掉前导零或首尾空格。旧的管理员账号 ID、手机号名单不再用于博客授权。

验证成功后，后端签发 32 字节安全随机令牌，保存在 `BLOG_ADMIN_SESSION` HttpOnly Cookie 中。Cookie 作用路径为 `/api/blog`，SameSite 为 Lax，有效期 8 小时；HTTPS 请求（包括网关提供 `X-Forwarded-Proto: https`）设置 Secure。浏览器使用 `credentials: include` 携带 Cookie，JavaScript 不读取会话令牌。注销会立即撤销服务端会话并清除 Cookie，刷新管理页会重新向后端验证会话。

会话保存在单个服务进程内，最多 1024 个；重启后全部失效，多实例部署需改为共享会话存储或固定实例。相同来源地址在 10 分钟窗口内第 5 次密码失败起返回 429，窗口结束后可重试。限速使用连接来源地址，不信任任意 `X-Forwarded-For`；反向代理后的客户端可能共享同一限额。失败地址记录最多 1024 个，满额时暂时拒绝新增来源登录以避免挤出已有受限地址。

前端博客优先使用 `VITE_BLOG_API_BASE`，未配置时回退到 `VITE_API_BASE`。开发环境已设置 `VITE_BLOG_API_BASE=/`，经 Vite 的 `/api` 代理转发到 `localhost:9090`；生产环境沿用 `/`，建议前端与博客接口使用同源代理。后端博客专用 CORS 过滤器在 JWT 之前运行，允许配置内的生产站点和 localhost/127.0.0.1 开发端口，确保浏览器可读取真实鉴权错误。更新 Java 源码后需重启后端才会加载新接口。

## 数据库与部署

- `src/main/resources/db/migration/blog.sql` 创建 `blog_article`、`blog_term`、`blog_media`、`blog_write_lock`，不删除或改写既有业务表。
- 默认启动时执行幂等建表。数据库账号需要建表权限。如果由 DBA 执行 SQL，执行完成后设置 `BLOG_SCHEMA_AUTO_INIT=false`。博客表初始化失败会阻止应用启动，应查看数据库连接/权限错误。
- 图片以二进制存储在 `blog_media`，数据库备份应包含该表。支持 JPG、PNG、WebP；单张最大 10 MB，宽高最大 12000，总像素不超过 4000 万。
- MySQL `max_allowed_packet` 应至少 16 MB，反向代理上传请求限制应至少 11 MB，例如 Nginx `client_max_body_size 11m;`。Spring 已配置 10 MB 单文件与 11 MB 请求限制。
- 网关/反向代理需要将 `/api/blog/**` 转发到该服务，并保留 `Cookie`、`Set-Cookie`；HTTPS 代理需覆盖设置正确的 `X-Forwarded-Proto`。文章、图片和密码会话响应使用 `Cache-Control: no-store`，避免缓存草稿或授权状态。
- 文章 JSON 最大 2 MB。文章保存保留 working 草稿，只有发布操作更新 published 快照。
- 所有文章与分类标签写入使用同一数据库行锁及事务；版本冲突返回 409，不覆盖更新后的文章。此方案适合个人站点文章量，公开检索在应用层对发布快照过滤与分页。

## 接口

写入及私有读取均需已验证的 `BLOG_ADMIN_SESSION` Cookie；账号 JWT 不能替代密码会话。新文章与图片使用保留的系统作者 ID `0`。请求与响应使用 JSON；密码登录只接受 `Content-Type: application/json`，图片上传使用 multipart `file` 字段。

| 方法 | 路径（前缀 `/api/blog`） | 说明 |
| --- | --- | --- |
| GET | `/access` | `{canAuthor,passwordConfigured}`；检查密码会话和后端密码配置 |
| POST | `/session` | `{password}` 验证管理密码；成功返回 `{canAuthor:true}` 并写入会话 Cookie |
| DELETE | `/session` | 撤销当前会话并清除 Cookie，返回 `{canAuthor:false}` |
| GET | `/articles?publicOnly=true` | 公开已发布列表 `{items,total}` |
| GET | `/articles` | 管理员列表；支持 status、search、categoryId、tagId、page、pageSize、sort |
| GET | `/articles/{id}` | 管理员读取完整文章 |
| GET | `/published/{slug}` | 公开阅读，只返回发布快照 |
| POST | `/articles` | `{working}` 新建草稿 |
| PUT | `/articles/{id}/draft` | `{working,expectedVersion}` 保存草稿 |
| POST | `/articles/{id}/publish` | `{expectedVersion}` 发布或更新发布快照 |
| POST | `/articles/{id}/unpublish` | `{expectedVersion}` 下线 |
| PUT | `/articles/{id}/pin` | `{pinned,expectedVersion}` 置顶 |
| POST | `/articles/{id}/trash` | `{expectedVersion}` 放入回收站 |
| POST | `/articles/{id}/restore` | `{expectedVersion}` 恢复为草稿 |
| DELETE | `/articles/{id}?expectedVersion=...` | 永久删除回收站中指定的一篇文章 |
| GET | `/taxonomy` | 公开分类、标签 `{categories,tags}` |
| POST | `/taxonomy/{kind}` | `{name}` 新建分类或标签 |
| PUT | `/taxonomy/{kind}/{id}` | `{name}` 改名 |
| DELETE | `/taxonomy/{kind}/{id}` | 删除分类/标签并清理文章引用；返回 `{affectedArticles}` |
| POST | `/media` | 上传图片；返回 `{mediaId,width,height}` |
| GET | `/media/{id}` | 图片二进制；匿名只能读取未删除已发布文章引用的图片 |

`kind` 为 `categories` 或 `tags`，兼容 `category`、`tag`。列表页码从 1 开始，每页最多 100；status 为 `all`、`draft`、`published`、`trash`，sort 支持 `updated`、`updated-asc`、`published`。

`working` 结构沿用前端：`{title,slug,summary,content,categoryId,tagIds,cover}`。`content` 为 Tiptap JSON；图片只引用 `mediaId`，不存浏览器 blob URL 或 base64。`cover` 为 null 或 `{mediaId,width,height,alt}`。

管理员文章响应：`{id,working,published,version,createdAt,updatedAt,firstPublishedAt,deletedAt,pinned}`。公开响应不含 working、version 或作者身份；公开更新时间来源于发布快照，不泄露后续草稿保存时间。

错误响应：`{message,code,currentVersion?}`。401 密码错误或会话未验证、404 不存在、409 版本或标识冲突、400 内容校验失败、413 图片过大、429 密码尝试过多、503 管理密码未配置。前端会保留输入并显示重试，会话过期时显示密码验证页面。

## 验证

后端针对性测试：

```powershell
.\mvnw.cmd '-Dtest=Blog*Test,YuShuaiApplicationTests' test
```

HTTP/持久化集成测试使用独立 H2 MySQL 模式，执行真实 JDBC SQL、事务、密码会话、JWT 过滤器和控制器；不会连接现有开发或生产数据库。测试使用独立测试密码，覆盖错误密码、Cookie 授权与注销、JWT 无法绕过，以及文章完整生命周期。测试初始化仅剥离 H2 不支持的 MySQL 字符集/排序规则声明。实际 MySQL 建表与部署连接仍需在目标环境验证。

前端：`npm run test:blog`、`npm run typecheck:blog`、`npm run test:blog:browser`。浏览器回归使用模拟 HTTP 服务，验证前端真实请求适配器及编辑流程；没有代替真实 MySQL 部署联调。
