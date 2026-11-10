# Nginx online WebSocket 修复与 XShell 操作

日期：2026-09-17。此文件基于用户提供的 `yushuai-service/target/nginx.conf` 完整快照制作，不是已部署配置。

## 已确认的问题及修改

提供的主站 HTTPS server 没有 `/ws/online`，此路径会命中 SPA 的 `location /`；它不能完成 WebSocket 升级。`/api/online/session` 返回200只说明HTTP接入成功，不代表WSS已连接。外部include文件和线上运行中的最终配置尚未取得，因此这里确认的是这份文件的缺口。

修正版在 `http` 中新增 Upgrade 映射、脱敏日志格式，在主站添加精确的 `/api/online/session` 和 `/ws/online`，均保留原路径代理到 `127.0.0.1:9090`。WS显式使用HTTP/1.1、转发Upgrade/Connection、原始Origin和子协议票据，读超时75秒配合应用10秒心跳。Cookie和账号Authorization按正常代理规则保留，仍由Java校验；不硬编码允许的Origin。

两个online路径独立记录时间、方法、路径、状态、字节和耗时；不记录查询串、请求头或请求体，关闭该location的原始error_log以避免泄漏。带query的接入请求拒绝。HTTP80及www这两个路径也精确拒绝、不携带凭据重定向；www其余路径原301移入 `location /`，否则server级return会抢先执行。所有原API、sys、chat、studyroom、模型、ACME、证书和SPA配置保留。新增location不设置add_header，以继续继承现有HSTS/CSP。

这是online路径的局部日志保护；没有审计外部conf.d、CDN/WAF或应用容器日志。示例按Nginx直接面向客户端、Java9090位于本机设计，清除Forwarded并覆盖X-Forwarded-*；有额外代理时需按真实可信链检查，不用客户端自报IP作为身份。

仓库可持久保存的完整修正版：`docs/online/deployment/nginx-yushuai-online.conf`。原上传的 `target/nginx.conf` 未修改；target属于构建产物目录，不宜长期保存部署配置。交付文件 `nginx-online-fixed.conf` 与此修正版内容相同，`nginx-online-fix.diff` 可查看改动。

## 在 XShell 中应用

以下命令由维护者执行，本轮没有连接、修改或重载生产服务器。先用实际运行的Nginx路径确认配置文件：

```sh
sudo nginx -T 2>&1 | less
```

在输出中找 `# configuration file ...` 与主站 `server_name yushuai.online`；按 `/` 可搜索，`q`退出。不要公开粘贴整个配置或带凭据请求头。如果nginx不在PATH，使用服务器实际安装的可执行文件绝对路径。若服务通过自定义 `-c` / `-p` 启动，以下命令必须使用相同可执行文件及prefix，并把配置路径换成实际主配置。

下面假定确认主配置为 `/etc/nginx/nginx.conf`，且与上传快照一致。若线上已有后续修改，应按diff合并，不直接用旧快照覆盖。

1. 用Xftp或SFTP把 `nginx-online-fixed.conf` 上传为服务器 `/tmp/nginx-online-fixed.conf`。这是一份完整主配置，**不要放进conf.d作为片段include**。
2. 检查候选文件，成功后备份原配置：

```sh
sudo nginx -t -c /tmp/nginx-online-fixed.conf
```

只有出现 `syntax is ok` 与 `test is successful` 才继续；若有重复server、map、路径或证书错误，先解决，不能跳过检查。上面会读取服务器实际include与证书，属于当前Windows环境无法代替的验证。

```sh
online_nginx_backup="/etc/nginx/nginx.conf.online-backup.$(date +%Y%m%d-%H%M%S)"
sudo cp -p -n /etc/nginx/nginx.conf "$online_nginx_backup"
echo "$online_nginx_backup"
```

备份成功后，记录该输出路径；在同一XShell会话执行：

```sh
sudo cp /tmp/nginx-online-fixed.conf /etc/nginx/nginx.conf
sudo nginx -t && sudo nginx -s reload
```

仅重载Nginx，本次代理修复不要求重新打包前端或重启Java。`nginx -t`失败时不得reload，应恢复下面的备份。若线上实际使用自定义配置路径，必须替换上面的目的路径及测试/reload参数，不能混用。

3. 刷新自己的页面，在开发者工具确认 `session` 返回200、最新 `online` 握手返回 **101 Switching Protocols**，页面显示真实online人数，并保持连接至少一个心跳周期。WS持续连接时请求处于Pending是正常的；反复Finished/0B且没有101仍未恢复。不要向生产其他访客发送测试邀请。

若仍失败，仅提供最新WS状态码与脱敏错误：400先检查路径/query/升级头，401检查新ticket/Cookie和握手凭据，403检查实际Origin/白名单，404或200检查实际location匹配，502检查9090可达性。这些是排查方向，不是单凭状态码确定根因。`online-access.log`在WS关闭后才可能写入该连接的访问记录。

```sh
sudo tail -n 30 /var/log/nginx/online-access.log
```

不要复制Cookie、Authorization或Sec-WebSocket-Protocol值；票据不能加入URL。当前session已200时，不应再仅为这个代理问题随意切换数据库profile。

## 回滚

同一XShell会话保留上述变量时：

```sh
sudo cp "$online_nginx_backup" /etc/nginx/nginx.conf
sudo nginx -t && sudo nginx -s reload
```

重新连接后变量不再存在，改用之前记录的准确备份路径。恢复旧配置后online可能重新未连接；原HTTP/静态配置回到备份状态。

## 实际验证边界

本次仅配置与文档变更。执行Python静态检查：原文件哈希未变、补丁可逆还原原文、五个server保留、已有业务server/location保持、online精确路径与升级头/子协议/超时/脱敏日志设置正确。静态检查不是Nginx自身语法验证。

本机无nginx命令；**未执行 `nginx -t`、reload、生产TLS/WSS或线上联机验收**，也未重跑与本次配置无关的Java/前端测试。外部include、证书权限、9090运行情况和真实公网代理链由服务器上的验证补齐。

官方依据：[WebSocket反向代理](https://nginx.org/en/docs/http/websocket.html)、[Nginx命令参数](https://nginx.org/en/docs/switches.html)、[rewrite执行顺序](https://nginx.org/en/docs/http/ngx_http_rewrite_module.html)、[响应头继承](https://nginx.org/en/docs/http/ngx_http_headers_module.html)。
