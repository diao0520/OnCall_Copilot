<a id="top"></a>

<div align="center">

# OnCall Copilot

**Incident Response Workspace**

面向 Java 微服务的运维告警助手

![Java](https://img.shields.io/badge/Java-21-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.16-brightgreen)
![Vue](https://img.shields.io/badge/Vue-3.5-42b883)
![Element Plus](https://img.shields.io/badge/Element%20Plus-2.14-409eff)
[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](https://github.com/the-shop/mitnc/blob/main/LICENSE)
![Release](https://img.shields.io/badge/release-0.1.0--SNAPSHOT-purple)
![PRs](https://img.shields.io/badge/PRs-welcome-brightgreen)

[![CI](https://github.com/diao0520/OnCall_Copilot/actions/workflows/ci.yml/badge.svg)](https://github.com/diao0520/OnCall_Copilot/actions/workflows/ci.yml)
[![CodeQL](https://github.com/diao0520/OnCall_Copilot/actions/workflows/codeql.yml/badge.svg)](https://github.com/diao0520/OnCall_Copilot/actions/workflows/codeql.yml)

**简体中文**

</div>

---

## 文档信息

| 项目 | 内容 |
|---|---|
| 项目版本 | 0.1.0-SNAPSHOT |
| 文档版本 | v1.0 |
| 最后更新 | 2026-12-21 |
| 运行环境 | JDK 21 · Spring Boot 3.5.16 · Maven 3.9+ · Node 22.23.2 |
| 开源协议 | [MIT + NO CLAUDE License (MITNC-1.0)](LICENSE) |
| 前端技术栈 | Vue 3.5 · TypeScript 5.9 · Vite 8 · Element Plus 2.14 · Pinia 4 · Vue Router 5.4 |
| 当前阶段 | 第一阶段 · 告警接入与事件管理（业务切片可用，未完成完整 MVP 验收） |

## 目录

- [概述](#概述)
- [功能特性](#功能特性)
- [界面预览](#界面预览)
- [系统架构](#系统架构)
- [快速开始](#快速开始)
- [使用指南](#使用指南)
- [核心机制](#核心机制)
- [配置说明](#配置说明)
- [项目结构](#项目结构)
- [兼容性与限制](#兼容性与限制)
- [常见问题](#常见问题)
- [路线图](#路线图)
- [更新日志](#更新日志)
- [贡献指南](#贡献指南)
- [开源协议](#开源协议)

---

## 概述

**OnCall Copilot** 是一款面向 Java 微服务团队的运维告警处理平台。它把零散的监控告警收拢成可追踪的事件，把处理过程沉淀成可检索的知识，并用受控的 AI 辅助给出有据可查的排查建议。

平台当前部署为 Maven 多模块工程（`oncall-common` + `alert-service`）与单 Spring Boot 应用，前端为独立的 Vue 3 应用。已经形成**告警接入 → 事件聚合 → 受控诊断 → 人工审批/工单 → 恢复验证 → 复盘回灌**的完整业务切片。

> 说明：`docs/` 随仓库分发完整的子系统参考文档、架构决策记录（[ADR](docs/ADR/)）与验收证据（[VERIFICATION.md](docs/VERIFICATION.md)、`docs/verification/`、`docs/evals/`）。只有容量压测的原始压缩包（311 MB，可由文档中记录的命令重新生成）留在本地。

### 核心价值

- **告警不丢**：原始字节 HMAC、时间窗与持久化 nonce 防重放，事务发件箱保证「入库即投递」。
- **事件可追**：环境/集群/命名空间/服务/告警名五维聚合，版本控制与完整时间线，每次状态变更都有依据。
- **诊断有据**：AI 只做只读排查建议，报告中的每条结论都必须绑定真实工具证据或知识引用，证据撤回即报告隐藏。
- **闭环可验**：恢复必须经过验证，普通接口不能直接把事件推进到 RESOLVED/CLOSED。
- **本地优先**：H2 + 内存消息传输即可跑通全链路，不依赖任何外部服务。

### 设计原则

1. **证据优先**：诊断结论必须可回溯到工具证据或知识引用，无法取证时返回 PARTIAL 而不是让模型猜。
2. **只读边界**：诊断与工具执行是只读的，不提供任意命令执行能力，也不接受用户提交的 shell 片段。
3. **服务端鉴权**：前端根据服务端返回的权限展示菜单与按钮；实际授权与数据范围均由服务端校验。
4. **显式优于隐式**：状态机收敛在服务端，非法跃迁一律拒绝；消息组相同的实例必须连接同一权威数据库。
5. **可降级**：向量检索、AI 诊断、企业微信通知均可独立关闭，关闭后系统退化为纯关键词 + 人工流程。

---

## 功能特性

| 分类 | 能力 |
|---|---|
| 告警接入 | 原始字节 HMAC、时间窗校验、持久化 nonce 防重放；单条 Generic 与最多 100 条 SkyWalking 整批事务接入 |
| 事件聚合 | 环境/集群/命名空间/服务/告警名五维聚合；版本控制、时间线、源恢复水位；手动升级严重程度 |
| 消息可靠性 | RocketMQ 5.x 真实收发；Outbox 短事务租约认领、事务外发送、稳定 eventId、同消费组幂等 |
| 故障隔离 | 发布重试与死信、消费毒消息隔离、管理员原因审计重放；消费事务与 MySQL 会话锁等待时限 |
| 通知 | 企业微信官方 HTTPS 通道；跨实例频控、重试、DLQ，送达不确定时停发而非重复轰炸 |
| 知识库 | MD/PDF/DOCX/TXT 上传、异步切片、人工审核发布、版本管理与引用溯源 |
| 检索 | 关键词、BM25/SPARSE、Dense 向量、Hybrid RRF 融合；按服务/环境授权过滤 |
| AI 诊断 | 异步任务保存不可变快照与结构化报告；SSE 展示排队/检索/生成/终态；幂等提交、取消、重试与反馈 |
| 只读工具 | 六类工具协议与统一 Evidence；固定安全采集计划、执行审计、SSE 推送 |
| 工单与审批 | 提交送审、审批、恢复验证与流转记录；处置保留每次完整正文及证据 |
| 复盘回灌 | 结构化复盘模板、审核流与知识回灌，作者不能自审 |
| 业务管理 | 持久化身份/范围、告警来源与分级规则、Owner 路由；只读角色、按账号授权、失败锁定与会话撤销 |
| 运营看板 | 按服务与环境的活跃/处置中/已关闭统计、MTTA/MTTR、ECharts 处置分布图 |
| 消息可靠性运维 | 重试、死信重放、消费组状态查看与审计 |

---

## 界面预览

> 界面语言为简体中文。下图由当前前端的 Playwright 用例生成，使用模拟告警和测试账号，不代表真实后端联调结果。

![新版登录页（浅色）](docs/images/login.png)

![事件工作台（浅色）](docs/images/workspace-incidents.png)

![事件详情抽屉（夜间）](docs/images/workspace-incident-dark.png)

桌面端采用可折叠侧边栏、面包屑和多标签页。工作台包含七个工作区，实际显示的入口取决于账号权限：

| 工作区 | 说明 |
|---|---|
| 事件管理 | 九项筛选、当前页摘要、ACK SLA 和事件详情抽屉 |
| 总览 | 按当前筛选范围的活跃 SEV1/SEV2、未认领、处置中、已关闭统计，可跳转同范围的工单列表 |
| 知识库 | 文档管理、审核发布和检索测试；有 `knowledge:evaluate` 权限时可运行离线检索评测并导出结果 |
| 业务管理 | 用户、角色和菜单管理，以及告警来源、分级规则、Owner 路由、依赖规则、维护静默和通知通道 |
| 运营看板 | 服务级处置统计、统计口径和 ECharts 分布图；有 `cost:read` 权限时显示模型成本 |
| 工单列表 | 工单队列、审批与恢复验证 |
| 消息可靠性 | 重试、死信重放与消费组状态 |

- **主题**：登录页和工作台右上角均可切换浅色和夜间模式。首次访问跟随系统设置；手动选择后浏览器只记住主题，不保存登录凭据。
- **事件详情**：面板入口在窄屏自动换行；历史数据按面板请求，关闭后焦点回到触发元素。
- **多标签页**：打开过的工作区保留为标签，可单独关闭；关闭当前页自动回退到相邻页。
- **响应式**：视口宽度不超过 760px 时改用顶部导航和事件卡片，筛选默认收起，展开后仍使用同一组筛选条件和分页。

---

## 系统架构

平台采用**告警链路 + 事件内核 + 能力模块**的分层架构，依赖方向单向：

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#F7F9FC', 'primaryBorderColor': '#9AA5B1', 'primaryTextColor': '#1F2933', 'lineColor': '#6B7A8F', 'secondaryColor': '#E8F1FF', 'tertiaryColor': '#FFFFFF', 'clusterBkg': '#FAFBFC', 'clusterBorder': '#B8C2CC', 'edgeLabelBackground': '#FFFFFF'}}}%%
flowchart TB
    subgraph Client["客户端"]
        Web["Vue 3 工作台<br/>Element Plus · Pinia · vue-router"]
        Hook["SkyWalking 转发器<br/>动态 HMAC 签名"]
    end

    subgraph Api["接口层"]
        AlertApi["WebhookController<br/>告警接入"]
        IncApi["IncidentController<br/>事件读写 / 状态流转"]
        BizApi["管理 · 工单 · 复盘<br/>知识 · 可靠性 API"]
    end

    subgraph Core["事件内核"]
        Ingest["AlertIngestion<br/>HMAC · nonce · 幂等"]
        Agg["IncidentAggregator<br/>五维聚合 · 版本控制"]
        Fsm["IncidentTransitions<br/>状态机收敛"]
        Outbox["OutboxDispatcher<br/>租约认领 · 事务外发送"]
    end

    subgraph Cap["能力模块"]
        Diag["diagnosis<br/>快照 · 报告 · 校验"]
        Tools["tools<br/>只读采集 · Evidence"]
        Know["knowledge<br/>切片 · 索引 · 检索"]
        Llm["llm<br/>本地 / 外部提供方"]
        Ticket["tickets · recovery<br/>审批 · 恢复验证"]
        Post["postmortem<br/>复盘回灌"]
        Notify["notification<br/>企业微信 · 频控 · DLQ"]
    end

    subgraph Store["数据存储"]
        Mysql[("MySQL / H2<br/>业务库 + Flyway")]
        Mq[("RocketMQ<br/>告警 / 工单 Topic")]
        Vec[("Milvus<br/>向量索引")]
        Model[("Ollama / 外部 API<br/>Embedding · LLM")]
    end

    Hook -->|"签名 Webhook"| AlertApi
    Web -->|"REST / SSE"| IncApi
    Web -->|"REST"| BizApi

    AlertApi --> Ingest
    IncApi --> Agg
    IncApi --> Fsm
    BizApi --> Ticket
    BizApi --> Know

    Ingest --> Agg
    Agg -->|"同事务"| Outbox
    Outbox --> Mq
    Mq -->|"消费"| Notify
    Mq -->|"消费"| Diag

    Fsm -->|"恢复后触发"| Post
    Ticket -->|"验证通过"| Fsm

    Diag --> Tools
    Diag --> Know
    Diag --> Llm
    Know --> Vec
    Know --> Model
    Llm --> Model

    Ingest --> Mysql
    Agg --> Mysql
    Diag --> Mysql
    Ticket --> Mysql
    Post --> Mysql

    style Core fill:#E8F1FF,stroke:#5B8DEF,stroke-width:2px
```

### 核心组件

| 组件 | 职责 |
|---|---|
| `AlertIngestion` | 原始字节 HMAC 校验、时间窗与 nonce 防重放、业务幂等 |
| `IncidentAggregator` | 五维聚合、版本控制、时间线写入、源恢复水位 |
| `IncidentTransitions` | 状态机收敛；普通接口不能直接进入 RESOLVED/CLOSED |
| `OutboxDispatcher` | 短事务租约认领、事务外发送、稳定 eventId |
| `ScopeAccess` | 服务/环境作用域鉴权，所有读写的统一入口 |
| `diagnosis` | 不可变快照、结构化报告、引用校验与安全失败码 |
| `tools` | 只读工具协议、固定采集计划、Evidence 落库与审计 |
| `knowledge` | 文档切片、版本发布、多策略检索与引用溯源 |
| `tickets` / `recovery` | 人工审批流与恢复验证，验证通过才允许关闭 |
| `postmortem` | 结构化复盘、审核流与知识回灌 |
| `notification` | 企业微信通道、跨实例频控、重试与 DLQ |

---

## 快速开始

### 环境要求

| 项目 | 要求 |
|---|---|
| JDK | 21（RocketMQ Broker 可用 17） |
| Maven | 3.9 及以上；仓库自带 wrapper，可直接用 `./mvnw` / `.\mvnw.cmd` |
| Node.js | 22.23.2（见 `.nvmrc`，要求 `>=22.12.0 <23 \|\| >=24.0.0`） |
| 操作系统 | Windows / Linux / macOS，终端优先 PowerShell 7 |
| 数据库 | MySQL 8.0（本地用专用库与账号）；H2 用于快速模式与隔离测试 |
| 消息队列 | RocketMQ 5.x（可选，仅消息可靠性相关功能需要） |
| 浏览器 | Chrome / Edge 最新版本 |

### 获取与启动

```bash
git clone https://github.com/diao0520/OnCall_Copilot.git
cd OnCall_Copilot
```

> 部署到生产前请阅读 [发布与开源清单](docs/RELEASING.md) 与 [安全策略](SECURITY.md) 中的加固清单。

**首次准备依赖**（其他环境执行一次）：

```powershell
./scripts/prepare-rocketmq.ps1
node scripts/setup-mysql.mjs      # 管理员密码只在本机交互输入
```

已有库/账号或 `.local/.env` 时初始化会停止，不覆盖现有数据。`setup-mysql.mjs` 生成的凭据固定写入 `.local/.env`（已被忽略）。

**启动后端**：

```powershell
./scripts/rocketmq-local.ps1 -Action start
./scripts/rocketmq-local.ps1 -Action status

$env:SERVER_PORT = '18085'
./scripts/dev.ps1 -Profile mysql
```

`-Profile local` 使用 H2 快速模式，脚本会显式选择 local 消息传输，避免不同数据库误用同一 MQ 消费组。

**启动前端**（另开终端，代理目标与后端端口一致）：

```powershell
nvm use 22.23.2
$env:ONCALL_BACKEND_URL = 'http://127.0.0.1:18085'
cd oncall-web
npm ci
npm run dev
```

访问 <http://127.0.0.1:5173/>。

前端构建、浏览器测试和端到端联调要求见[前端 README](oncall-web/README.md)。新增的 RBAC、诊断反馈、知识评测和模型成本页面需配套的后端接口与迁移才能完整使用；仅启动前端或运行模拟 API 测试不会启用这些能力。

**启停与状态**（脚本按 JAR 路径精确识别进程，不会误停你其他的 Java 服务）：

```powershell
./scripts/backend-local.ps1  -Action status|start|stop
./scripts/frontend-local.ps1 -Action status|start|stop
```

**用 Docker 跑整套服务**（可选，需要 Docker Desktop 或 Docker Engine + Compose v2）：

```powershell
copy .env.compose.example .local/.env.compose   # 填入随机密码；该文件已被忽略
docker compose --env-file .local/.env.compose up -d --build
```

前端在 <http://127.0.0.1:8081/>，后端健康检查在 <http://127.0.0.1:8080/actuator/health>。三个端口都只绑定回环地址。部署形态、反代配置与公网准入条件见 [部署说明](docs/DEPLOYMENT.md)。

**登录**：用户名 `admin` 或 `operator`，密码在本地 `.local/.env` 中。`operator` 默认仅有 `dev/order-service` 作用域。凭据只保存在页面内存，刷新后需重新登录。

---

## 使用指南

### 事件工作台

1. 可按**事件状态、运行环境、所属服务、严重程度、责任人、认领状态、告警来源、最近观测起止时间**筛选。已应用的条件与页码同步到 URL，可分享给有权访问相同数据的同事。
2. 列表展示严重程度、当前状态、ACK SLA、环境、告警数、责任人与最近观测时间。
3. 点击事件标题打开详情抽屉，使用下列面板查看记录或继续处置：

| 页签 | 用途 |
|---|---|
| 活动时间线 | 全部状态变更与备注记录 |
| 关联告警 | 聚合到该事件的原始告警 |
| AI 诊断 | 启动诊断、查看报告与历史会话 |
| 证据详情 | 只读工具采集的证据与来源 |
| 审批与工单 | 提交送审、审批、恢复验证 |
| 复盘与知识 | 结构化复盘与知识回灌 |
| 关联事件 | 建立/解除事件关联，含疑似主故障标注 |
| 维护静默 | 当前生效的维护静默窗口 |
| 负责人 / 升级 / 备注 | 调整负责人、升级严重程度和记录独立备注 |
| 业务追踪 | 查看与当前事件相关的业务流转记录 |

4. 摘要下方根据事件状态展示下一步操作；非法跃迁由服务端拒绝，版本冲突时提示刷新核对。

### AI 诊断

在事件详情选择「AI 诊断」，核对上下文后手动开始。异步任务保存不可变快照、模型/Prompt/知识版本与结构化报告；SSE 展示排队、检索、生成与终态，刷新后可查看历史。支持幂等提交、取消、新会话重试以及「有帮助/不准确/证据不足」反馈。

反馈可记录人工修正的根因，原始模型结论和历次修订不会被覆盖。诊断成本预算达到上限时，页面提示改走人工排查；事件处置仍可继续。

知识不足时返回 **PARTIAL**，不调用模型推断根因；引用撤回或权限失效后隐藏报告。

### 知识库

`admin` 可上传文档、查看历史版本/切片、审核发布和删除；`operator` 只能读取授权范围。上传只表示持久化，异步切片完成后为 CHUNKED，草稿需审核发布才进入检索。新版本发布前旧版保持有效，删除立即不可检索。

上传文档需完成切片、人工发布并创建向量索引；只有 READY 且模型/修订/维度/集合匹配的已发布版本参与向量召回。已存在文档不会自动补建索引。

### 业务管理

持久化身份与服务范围、告警来源、基础分级规则、Owner 路由、依赖规则、维护静默与通知通道。账号支持只读角色、按账号操作授权、失败锁定与管理员解锁、退出和会话撤销。Owner 路由会拒绝无处置权限的账号。

### 演示与验证

向运行中的后端发送签名 Generic 告警：

```powershell
. ./scripts/load-env.ps1
$env:ONCALL_API_URL = 'http://127.0.0.1:18085'
node scripts/demo-alert.mjs
```

自动验证：

```powershell
.\mvnw.cmd '-Doncall.build.directory=.build-verification' spotless:check verify

# 可选：同时执行 3 项真实 MySQL 非破坏性检查
. ./scripts/load-env.ps1
$env:ONCALL_MYSQL_RELIABILITY_TEST = 'true'
.\mvnw.cmd spotless:check verify
node scripts/smoke.mjs --mysql --rocketmq --stress
node scripts/mq-reliability.mjs
```

Linux / macOS 把 `.\mvnw.cmd` 换成 `./mvnw`；仓库自带 Maven wrapper（`.mvn/wrapper/maven-wrapper.properties` 锁定 3.9.12），无需本机安装 Maven。

日常回归用低噪声入口（日志落盘，控制台只回显统计与失败根因）：

```powershell
./scripts/test-quick.ps1                     # 全量后端
./scripts/test-quick.ps1 -Changed            # 只跑 git 改动影响到的测试类
./scripts/test-quick.ps1 -Test DiagnosisFlowTest,MarkdownChunkerTest
./scripts/test-quick.ps1 -Suite all -Plan    # 只看将要执行的命令
```

每次运行写入 `.local/test-quick/<时间戳>/`（`backend.log`、`summary.txt`），默认保留最近 20 轮。

---

## 核心机制

### 告警接入

- 签名基于**原始请求字节**计算 HMAC，避免 JSON 序列化差异导致验签失败。
- 时间窗 + 持久化 nonce 双重防重放，nonce 落库而非内存，重启后依然有效。
- 单条 Generic 与最多 100 条 SkyWalking 整批校验、整批事务接入，部分失败即整批回滚。

### 事件聚合与状态机

按环境/集群/命名空间/服务/告警名五维聚合，每次变更写入时间线并递增版本。状态流转由服务端状态机收敛：

```
OPEN → ACKNOWLEDGED → INVESTIGATING → MITIGATED → RESOLVED → CLOSED
```

普通接口不能直接进入 RESOLVED/CLOSED —— 必须先完成恢复验证并人工确认。

### 消息可靠性

- Outbox 短事务租约认领，事务外发送，避免长事务拖垮数据库。
- 稳定 eventId + 同消费组幂等，重复投递不产生重复副作用。
- 发布重试与死信、消费毒消息隔离、管理员原因审计重放。
- 消息组相同的实例必须连接同一权威数据库；隔离测试使用独立 Topic 和消费组。

### 诊断证据链

诊断报告中的每条结论必须绑定真实工具证据或知识引用。引用撤回、过期或权限失效时，原报告立即停止展示而不是保留过期结论。安全失败码细分为 12 类，便于定位是取证失败、引用无效还是模型输出不合规。

### 检索策略

| 策略 | 说明 |
|---|---|
| 关键词 | 精确词匹配，无外部依赖，向量服务不可用时自动降级到此 |
| BM25 / SPARSE | 稀疏检索，擅长术语与错误码匹配 |
| Dense | 向量语义召回，需要 Milvus + Embedding 服务 |
| Hybrid | BM25 与 Dense 的 RRF 融合，兼顾术语与语义 |

---

## 配置说明

配置通过环境变量注入，`.env.example` 提供全部变量名（**值全部为空**）。本机实际配置放在 `.local/.env`（由 `dev.ps1` 加载），`.local/` 已被 `.gitignore` 排除，请勿提交真实凭据。根目录只保留 `*.example` 模板。

### 必填

| 变量 | 说明 |
|---|---|
| `ONCALL_WEBHOOK_SECRET` | 告警接入 HMAC 密钥 |
| `ONCALL_ADMIN_PASSWORD` | 管理员初始密码（启动时 bcrypt 入库，改 `.local/.env` 对已存在账号无效） |
| `ONCALL_OPERATOR_PASSWORD` | 值班账号初始密码 |
| `ONCALL_DB_URL` / `ONCALL_DB_USER` / `ONCALL_DB_PASSWORD` | 业务库连接 |

### 常用可选

| 变量 | 默认 | 说明 |
|---|---|---|
| `ONCALL_MESSAGING_MODE` | `memory` | `memory` / `rocketmq`；生产必须用 `rocketmq` |
| `ONCALL_MQ_NAMESRV` | — | NameServer 地址 |
| `ONCALL_MQ_TOPIC` / `ONCALL_MQ_TICKET_TOPIC` | — | 告警与工单 Topic |
| `ONCALL_NOTIFICATION_ENABLED` | `false` | 企业微信通知总开关 |
| `ONCALL_WECOM_WEBHOOK` | — | 企业微信机器人地址 |
| `ONCALL_VECTOR_ENABLED` | `false` | 向量检索总开关 |
| `ONCALL_EMBEDDING_PROVIDER` | `local` | `local` / `external` |
| `ONCALL_LLM_ENABLED` | `false` | AI 诊断总开关 |
| `ONCALL_LLM_PROVIDER` | `local` | `local` / `external` |
| `ONCALL_TOOLS_ENABLED` | `false` | 只读工具采集开关 |
| `ONCALL_TOOLS_ALLOWED_HOSTS` | — | 工具允许访问的主机白名单 |
| `ONCALL_DIAGNOSIS_GRAPH_MAX_TOOLS` | `8` | 编排 Graph 单次诊断工具预算 |
| `ONCALL_DIAGNOSIS_GRAPH_DEADLINE_SECONDS` | `180` | 编排 Graph 总超时 |

完整变量清单与本地模型部署说明见 [.env.example](.env.example) 与 [模型提供方说明](docs/MODEL-PROVIDERS.md)。

### 安全说明

- 平台默认按**单机本地环境**设计，直接暴露到公网前必须完成 TLS 终止、凭据替换与限流，详见 [SECURITY.md](SECURITY.md)。
- 诊断报告会把事件上下文发送给所配置的模型服务商，请确认其数据处理条款符合你的合规要求，或改用本地模型。
- 知识库文档与诊断证据可能包含生产数据，接入真实数据前请评估留存期限与访问范围。

---

## 项目结构

### 平台工程

```text
OnCall_Copilot
├─ oncall-common/                 # 共享异常与通用类型
├─ alert-service/                 # 主应用（Spring Boot）
│  └─ src/main/java/io/oncall/alert
│     ├─ ingest/                  # 告警接入、HMAC、nonce
│     ├─ incident/                # 事件聚合、状态机、备注、关联
│     ├─ messaging/               # Outbox、RocketMQ 收发、死信重放
│     ├─ notification/            # 企业微信通道、频控、DLQ
│     ├─ knowledge/               # 文档切片、版本发布、检索
│     ├─ diagnosis/               # 诊断任务、报告、引用校验、Graph 编排
│     ├─ tools/                   # 只读工具协议与 Evidence
│     ├─ llm/                     # 本地/外部模型适配
│     ├─ tickets/ recovery/       # 审批流与恢复验证
│     ├─ postmortem/              # 复盘与知识回灌
│     ├─ management/ policy/      # 身份、来源、规则、Owner 路由、静默
│     ├─ analytics/               # 运营统计与指标目录
│     └─ platform/ adapter/       # 跨切面与外部适配
├─ oncall-web/                    # 前端（Vue 3 + Vite）
│  ├─ src/
│  │  ├─ api/                     # 接口封装（含单测）
│  │  ├─ components/              # 按领域分组的组件
│  │  ├─ views/                   # 一级页面
│  │  ├─ layouts/                 # 工作台外壳
│  │  ├─ router/ stores/ plugins/ # 路由、状态、插件
│  │  ├─ types/ utils/ assets/    # 类型、工具、样式
│  │  └─ App.vue / main.ts
│  └─ e2e/                        # Playwright 端到端用例
├─ scripts/                       # 本地启停、冒烟与评测脚本
├─ docs/                          # 子系统参考文档与规范（目录与命名见 docs/CONVENTIONS.md）
├─ .env.example                   # 环境变量模板（值为空；本机配置放 .local/.env）
└─ .nvmrc                         # Node 版本
```

### 生成与构建产物

```text
target/                           # Maven 构建输出（忽略）
oncall-web/dist/                  # 前端构建输出（忽略）
.local/                           # 本地日志、测试报告与 .env / .env.compose / .env.mq-validation（忽略）
```

---

## 兼容性与限制

### 兼容性

- 运行环境：JDK 21、Spring Boot 3.5.16、Maven 3.9+、Node 22.23.2。
- 数据库：MySQL 8.0（生产/本地）、H2（快速模式与隔离测试）。
- 消息队列：RocketMQ 5.x（生产）、内存传输（快速模式）。
- 浏览器：Chrome / Edge 最新版本；e2e 默认使用系统 Edge，可切换到 Chrome 或 Playwright 自带 Chromium。

### 已知限制

- 架构上 **Gateway、Nacos、Seata、Redis 主动不引入**（Redis 仅在 SSE 需多实例时作为唯一例外）；数据访问保留 JdbcTemplate，不引入 ORM。
- 当前的结构缺口是模块边界、状态机收敛、一致性断链与可观测空白四项。
- 功能层面未完成：知识检索质量的多策略对比、知识评测 API、DLQ 重放与运营指标 API、三个待开发页面、诊断多轮重规划、token 成本台账、Nacos 配置项。
- MQ 为单机开发配置，**未完成生产高可用、灾备或容量验收**，功能测试结果不能当作生产性能结论。
- 平台没有内置多租户隔离，隔离依赖部署边界与作用域授权。
- 容量压测的原始压缩包（`docs/verification/**/*-raw.zip`，合计 311 MB）不入库，按文档记录的命令可重新生成。

---

## 常见问题

**Q1：没有 MySQL 和 RocketMQ 能跑起来吗？**

可以。`./scripts/dev.ps1 -Profile local` 使用 H2 与内存消息传输，无需任何外部服务。

**Q2：登录提示认证失效怎么办？**

会话令牌只保存在页面内存中，刷新页面即失效，重新登录即可。这是有意设计，避免令牌落入 localStorage。

**Q3：改了 `.local/.env` 里的管理员密码，为什么登录不生效？**

启动时才会把 `.local/.env` 中的密码 bcrypt 入库，且仅在账号不存在时写入。已存在的账号需删除记录或直接更新 `password_hash`。

**Q4：企业微信通知没发出来？**

检查三处：`ONCALL_NOTIFICATION_ENABLED` 是否为 `true`、`ONCALL_WECOM_WEBHOOK` 是否有效、通道是否被管理员暂停（业务管理 → 通知通道）。历史测试通知保留为 SUPPRESSED，不能重试。

**Q5：AI 诊断返回 PARTIAL 是什么情况？**

表示知识证据不足。此时平台不会让模型推断根因，只返回已确认的事实与人工排查建议，这是设计上的正确行为。

**Q6：e2e 跑不起来？**

默认使用系统 Edge。若未安装，设置 `PLAYWRIGHT_CHANNEL=chrome` 复用系统 Chrome，或 `PLAYWRIGHT_CHANNEL=default` 使用 Playwright 自带 Chromium（需先 `npx playwright install chromium`）。

**Q7：端口被占用怎么办？**

后端用 `$env:SERVER_PORT` 指定端口，前端用 `npm run dev -- --port <端口>`。`backend-local.ps1` 会按 JAR 路径精确识别本项目进程，不会误停其他 Java 服务。

---

## 路线图

| 阶段 | 内容 | 状态 |
|---|---|---|
| 第一阶段 | 告警接入、事件聚合、消息可靠性、企业微信通知 | ✅ 已交付 |
| 第二阶段 | 知识库切片入库、向量索引与混合检索 | ✅ 已交付 |
| 第三阶段 | 只读工具与统一 Evidence、AI 辅助诊断 | ✅ 已交付 |
| 第四阶段 | 工单审批、恢复验证、复盘回灌 | ✅ 已交付 |
| 第五阶段 | 业务管理、运营看板、消息可靠性运维视图 | ✅ 已交付 |
| 下一阶段 | 知识评测 API、DLQ 重放与运营指标 API、诊断多轮重规划 | 🚧 规划中 |

已交付能力：

- [x] 原始字节 HMAC + 时间窗 + 持久化 nonce 的告警接入
- [x] 五维聚合、版本控制与完整时间线
- [x] RocketMQ 真实收发、Outbox 租约、死信重放与审计
- [x] 企业微信通知通道与跨实例频控
- [x] 知识库多格式入库、审核发布、BM25/Dense/Hybrid 检索
- [x] 只读工具采集与证据落库
- [x] 基于 LLM 的只读诊断与报告引用校验
- [x] 工单审批、恢复验证与复盘回灌
- [x] 业务管理、运营看板、消息可靠性运维
- [x] 前端迁移到 vue-router 与 Element Plus

---

## 更新日志

### 未发布

**新增**

- 事件关联、业务追踪与独立备注，支持更正备注保留原文
- 工单人工审批流：提交送审、审批、恢复验证与流转记录
- 消息可靠性运维视图：重试、死信重放与消费组状态
- 知识库文档版本管理与混合检索评测
- AI 诊断编排 Graph：工具预算、检查点与中断恢复

**变更**

- 前端由手写 hash 路由迁移到 vue-router，`App.vue` 只保留 `<router-view />`，职责拆分到 `router/`、`stores/`、`layouts/` 与 `views/`
- 前端 UI 全量迁移到 Element Plus，图标经插件全局注册
- 工作台外壳改为可折叠侧边栏 + 面包屑 + 多标签页
- Element Plus 样式覆盖集中到 `src/assets/styles/element-ui.css`，主题色改由 CSS 变量控制
- `BusinessException` 支持携带结构化 `details`

**修复**

- 修复登录页输入框双边框与标签错位
- 修复表格样式被原生选择器污染导致行高异常
- 修复诊断报告证据锚点被前端路由拦截

**移除**

- 执行产物、容量压测原始数据与过程性文档不再纳入版本控制（本地留存）

### 0.1.0 - 2026-11-03

首个可运行切片：告警接入、事件聚合、RocketMQ 真实收发、企业微信通知、知识库、只读工具、AI 诊断与中文事件工作台。详见 [CHANGELOG.md](CHANGELOG.md)。

---

## 贡献指南

1. Fork 本仓库并新建分支：`git checkout -b feature/your-feature`
2. 提交前确保后端 `./mvnw.cmd spotless:check verify` 与前端 `npm run typecheck && npm run lint && npm run test && npm run build` 通过（Linux / macOS 用 `./mvnw`）
3. 涉及界面改动请同步跑 `npx playwright test`
4. 提交信息使用 Conventional Commits 前缀，**中文描述**，与仓库历史一致
5. 发起 Pull Request，描述改动动机、影响范围与验证方式

完整流程、代码约定与验收标准见 [CONTRIBUTING.md](CONTRIBUTING.md)。安全问题请走私有渠道，见 [SECURITY.md](SECURITY.md) —— **不要开公开 issue**。

---

## 开源协议

本项目采用 [MIT + NO CLAUDE License (MITNC-1.0)](LICENSE) 许可发布。该协议在 MIT 条款基础上，排除了 Anthropic, PBC 及其关联方对项目的使用与文本数据挖掘权利。这是源码可用（Source-Available）许可，不是 OSI 认可的开源许可证；完整条款见 [LICENSE](LICENSE)，协议说明见 [the-shop/mitnc](https://github.com/the-shop/mitnc)。

<div align="center">

[⬆ 返回顶部](#top)

</div>
