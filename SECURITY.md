# 安全策略

## 报告漏洞

**请不要通过公开 issue 报告安全漏洞。**

请通过以下任一私有渠道联系维护者：

- 邮件：xjx040520@outlook.com
- GitHub 私有漏洞报告：仓库页面 → Security → Advisories → Report a vulnerability

报告中请尽量包含：

- 受影响的版本或提交哈希
- 复现步骤与最小复现样例
- 影响范围评估（能否未授权访问、能否越权读取其他服务的数据）
- 你希望的处理方式与可公开的时间点

我们会在收到报告后 5 个工作日内确认，并在修复发布后于 CHANGELOG 中致谢（如你同意）。

## 支持范围

项目当前处于早期阶段，只对默认分支的最新提交提供安全修复，不维护旧版本分支。

## 部署方必须自行完成的加固

本项目默认按**单机本地环境**设计，直接暴露到公网前必须完成以下事项，否则不构成安全缺陷：

### 凭据

- `.local/.env`、`.local/.env.compose`、`.local/.env.mq-validation` 已被 `.gitignore` 排除，**不要提交任何真实凭据**。仓库内的 `.env.example`、`.env.compose.example` 只有空值。
- 必须设置 `ONCALL_WEBHOOK_SECRET`、`ONCALL_ADMIN_PASSWORD`、`ONCALL_OPERATOR_PASSWORD`、`ONCALL_DB_PASSWORD`，不要沿用示例值或弱口令。
- 数据库账号只授予业务库所需权限，不要使用 root。

### 网络与传输

- 应用自身只提供 HTTP，**必须置于 TLS 终止代理之后**（Nginx / Caddy / 云负载均衡）。
- 告警 Webhook 入口建议只对内网或已认证的来源开放，并在网关层限制速率。

### 认证与会话

- 会话令牌只保存在浏览器内存中，刷新即失效；这是有意设计，不要改成 localStorage。
- 生产环境应缩短令牌有效期，并在网关层增加登录失败限流。

### 数据

- 知识库文档与诊断证据可能包含生产数据。接入真实数据前请评估留存期限与访问范围。
- 诊断报告会把事件上下文发送给所配置的模型服务商。**请确认该服务商的数据处理条款符合你的合规要求**，或改用本地模型（见 `docs/MODEL-PROVIDERS.md`）。

### 依赖

- 定期运行 `mvn versions:display-dependency-updates` 与 `npm audit`，关注 Spring Boot 与 Element Plus 的安全公告。

## 已知的非目标

以下行为属于设计取舍，不作为安全漏洞处理：

- 没有内置的多租户隔离，隔离依赖部署边界与 `ScopeAccess` 的服务/环境授权。
- 诊断与工具执行是只读的；不提供任意命令执行能力，也不接受用户提交的 shell 片段。
- 前端不做权限判定，所有鉴权在服务端完成；绕过前端隐藏逻辑不构成漏洞。
