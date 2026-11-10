# 上线前安全维护记录

2026-09-17。本轮只读检查现有配置与 lockfile，没有输出配置值、试用第三方凭据、自动轮换密钥、安装新依赖或执行 `npm audit fix`。

## 敏感配置：值全部隐藏

| 现有文件与行 | 字段 | 检查结果 |
| --- | --- | --- |
| 后端 `src/main/resources/application.yml:9` | secret | 环境引用带默认值；值隐藏，需维护者确认默认值是否仅为无效开发占位 |
| 后端 `src/main/resources/application.yml:13` | api-key | 存在字面配置；值隐藏，未尝试验证有效性。上线前迁入既有密钥管理，必要时轮换并审查历史暴露 |
| 后端 `src/main/resources/application-dev.yml:9` | password | 环境引用带默认值；值隐藏，需私下核查用途和有效性 |
| 后端 `src/main/resources/application-dev.yml:12` | secret | 环境引用带默认值；值隐藏，需私下核查 |
| 后端 `src/main/resources/application-prod.yml:9` | password | 环境引用带默认值；值隐藏，生产必须由安全配置明确提供 |

前端 `.env.development`、`.env.production` 也在本轮扫描范围中，匹配规则未发现 password/secret/token/API-key 字段；这不是对整个仓库、Git历史、所有资源文件的全面密钥审计。未覆盖或无命中不能解释为不存在秘密。原配置未在本轮擅自改值，以免破坏其他业务；此表应列入实际发布前的检查清单。

新增 online 使用服务端随机不透明访客凭据和一次性票据，无新的长期密钥配置。前端 VITE 变量会被打包，禁止放任何账户、数据库、API 或 online 凭据。自动化测试的账户签名密钥在隔离上下文临时随机产生，未保存/提交；Cookie、票据、请求头及原始帧未写浏览器证据。

## 既有 npm 依赖审计

实际命令 `npm audit --package-lock-only --json`，读取既有 lockfile；返回码 **1**，报告 **8 项：high 5、moderate 2、low 1、critical 0**。这是发现待维护项，不能写为安全审计通过。

| 包 | 严重性 | 当前工程直接依赖 |
| --- | --- | --- |
| vite | high | 是，开发构建工具 |
| echarts | moderate | 是 |
| browserslist | high | 否 |
| immutable | high | 否 |
| nanoid | high | 否 |
| postcss | high | 否 |
| baseline-browser-mapping | moderate | 否 |
| @babel/core | low | 否 |

审计原始 JSON 位于本会话 `work/phase7/logs/npm-audit.json`。严重性来自该次 registry 报告，不表示每个问题在当前生产部署中必然可利用。需要逐项查看实际依赖路径、适用前提、修复版本和兼容性，先在独立维护变更中更新受影响依赖，再做旧案例、构建和 online 回归。本轮未安装 latest，package/lockfile 未改。

## 尚未执行

- Java 依赖的全量漏洞扫描、Boot 2.7/Java 8 及现有 Node 运行时支持周期维护，另列有范围的升级计划；没有用新SCA插件或跨版本改造绕开测试。
- 生产证书/域名、Nginx实际配置、CDN/WAF/APM/容器日志、数据库与真实账号上下文、密钥轮换和仓库历史清理。
- 生产多实例、安全渗透和公网攻击流量测试。本功能仍为单实例内存状态。

部署示例以明确Origin、真实凭据、用途隔离和后端开关组合控制接入；Origin或前端开关单独都不能代表身份权限。参见[操作说明](operations.md)。
