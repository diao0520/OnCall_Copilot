# 目标架构：模块化单体（Modular Monolith）

- 状态：目标形态（Target State），待按 [改造路线](ARCHITECTURE-REFACTOR-PLAN.md) 分阶段落地
- 日期：2026-11-27（2026-11-30 补充 §8.4 数据访问规则）
- 前置决策：[ADR-0001 采用模块化单体](ADR/0001-architecture-style.md)、[ADR-0002 保留 JdbcTemplate](ADR/0002-data-access-technology.md)
- 现状快照：[PRD 完成度报告](PRD-COMPLETION-REPORT.md)、[现有架构说明](ARCHITECTURE.md)

生产容量、迁移回退和灾备演练的准入条件见 [长期交付与验收路线](LONG-TERM-DELIVERY.md)。
本文定义"架构健全"的**目标形态**：模块怎么分、谁拥有哪张表、依赖允许朝哪个方向、什么机制保证不退化。它不描述现状，现状见 [ARCHITECTURE.md](ARCHITECTURE.md)。

---

## 1. 健全性的四个判据

"健全"不是"组件多"，而是四条可被自动化检查的性质。本项目按这四条定义完成：

| 判据 | 含义 | 可执行检查 |
|---|---|---|
| **C1 边界封闭** | 一个模块不能直接读写别的模块拥有的表 | SQL 归属测试（§8.2） |
| **C2 依赖无环** | 模块间依赖构成 DAG，无循环 | ArchUnit 包依赖规则（§8.1） |
| **C3 状态集中** | 每个状态机只有一处定义与一处转换校验 | 枚举 + 转换表存在性检查（§5） |
| **C4 一致性可证** | 每个跨模块协作都有明确的失败语义 | 事务性 Outbox + 消费幂等（§6） |

现状对照（实测）：C1 有 43 处违规、C2 有 3 组循环、C3 是 240 处字符串字面量、C4 有 1 处断链（`ticket_outbox` 只写不读）。**这四项就是"缝缝补补"与"健全"的分界线**，与是否拆微服务无关。

---

## 2. 目标形态总览

单一部署单元（1 个 Spring Boot 进程）、单一数据库（1 个 MySQL schema），内部按限界上下文切 11 个模块 + 1 个共享内核。

```
oncall-common  ──  ApiResponse / BusinessException / ErrorCode（纯协议，无业务）
      ▲
      │
┌─────┴─────────────────────────── platform（共享内核）────────────────────────────┐
│  RequestContext · Digests · Clock · JsonCodec · PageQuery                        │
└──────────────────────────────────┬──────────────────────────────────────────────┘
                                   │ 所有模块可依赖（唯一允许被全员依赖的模块）
   ┌───────────┬───────────┬───────┴────┬───────────┬───────────┬───────────┬──────┐
   ▼           ▼           ▼            ▼           ▼           ▼           ▼      ▼
 ingest      policy     incident    diagnosis   knowledge    tickets   recovery  postmortem
   │           │           │            │           │           │         │         │
   │           │           │            ▼           │           │         │         │
   │           │           │          tools ◄───────┘           │         │         │
   │           │           │            │                       │         │         │
   │           │           │          llm                       │         │         │
   └───────────┴───────────┴────────────┴───────────┴───────────┴─────────┴─────────┘
                                   │  跨模块协作只经 api 接口或领域事件
                                   ▼
                    messaging（传输抽象） · notification（投递） · reliability（运维面）
                                   │
                                   ▼
                    analytics（指标/成本/MTTA-MTTR，只读投影）
```

`messaging`、`notification`、`reliability`、`analytics` 位于底层，**不允许依赖任何业务模块的 `internal`**；它们只消费事件或提供能力。

---

## 3. 模块清单

每个模块的目录形如：

```
io/oncall/alert/<module>/
├── api/          对外暴露：接口、DTO、领域事件（其他模块只能 import 这里）
├── internal/     实现：Service、Repository、Worker、SQL（外部不可见）
└── web/          Controller（只依赖本模块 api + internal）
```

| # | 模块 | 职责 | 拥有表（唯一写入方） | 对外 api（示例） |
|---|---|---|---|---|
| 1 | `platform` | 请求上下文、ID/哈希、时钟、JSON、分页、错误码 | 无 | `RequestContext`、`Digests`、`ApiErrors` |
| 2 | `security` | 认证、会话、权限位、作用域、管理审计 | `managed_user`、`auth_session`、`auth_audit`、`management_audit` | `ScopeAccess`、`ActionPermissions`、`AuthSessions`、`AuditLog.record()` |
| 3 | `ingest` | Webhook 验签、nonce、告警归一化、幂等落库 | `alert_source`、`alert_event`、`alert_delivery`、`webhook_nonce` | `AlertIngestion.accept()`、`AlertAccepted` 事件 |
| 4 | `policy` | 规则求值、抑制、静默、自动关联、通知策略 | `alert_rule`、`dependency_rule`、`maintenance_silence`、`notification_policy_gate`、`notification_policy_audit`、`incident_auto_relation` | `RuleEvaluator.evaluate()`、`SuppressionGate.shouldSuppress()` |
| 5 | `incident` | Incident 聚合、状态机、时间线、备注、关联、Owner 路由、聚合锁 | `incident`、`incident_timeline`、`incident_note`、`incident_relation`、`incident_relation_request`、`incident_alert_rel`、`alert_signal`、`active_incident_group`、`owner_route`、`owner_route_history`、`aggregation_lock`、`aggregation_policy_scope` | `IncidentCommands.*`、`IncidentQueries.*`、`IncidentCreated/Updated/Closed` 事件 |
| 6 | `diagnosis` | 诊断会话、图执行、检查点、报告解析、SSE | `diagnosis_session`、`diagnosis_event`、`diagnosis_request`、`diagnosis_feedback`、`diagnosis_graph_checkpoint`、`diagnosis_graph_step`、`diagnosis_dispatch_lock` | `DiagnosisService.start/cancel`、`DiagnosisEventStream` |
| 7 | `tools` | 六工具白名单、SSRF 防护、执行账本、证据仓 | `tool_target`、`tool_call`、`tool_evidence` | `ToolExecutor.run()`、`EvidenceStore.read()` |
| 8 | `knowledge` | 文档摄取、切片、向量索引、检索、评测 | `kb_document`、`kb_document_version`、`kb_chunk_meta`、`kb_vector_index`、`kb_vector_profile`、`kb_ingestion_task`、`kb_retrieval_session`、`kb_retrieval_hit`、`kb_lock` | `KnowledgeSearch.search()`、`DocumentIngestion.submit()` |
| 9 | `tickets` | 审批单、工单、执行账本 | `approval_request`、`approval_execution`、`work_order`、`work_order_history`、`work_order_disposition`、`active_work_order`、`incident_ticket_rel`、`ticket_request`、`ticket_outbox` | `TicketCommands.create/act`、`ApprovalDecisions.decide` |
| 10 | `recovery` | 恢复规则、连续窗口采样、例外关闭 | `recovery_rule_version`、`recovery_check`、`recovery_observation`、`recovery_override` | `RecoveryChecks.verify()`、`RecoveryClosure.close()` |
| 11 | `postmortem` | 复盘修订、审核、发布、行动项 | `postmortem`、`postmortem_revision`、`postmortem_history`、`postmortem_request`、`postmortem_action_item` | `PostmortemCommands.*`、`PostmortemPublished` 事件 |
| 12 | `notification` | 通知任务、限频、投递、渠道 | `notification_task`、`notification_channel_gate` | `NotificationPort.enqueue()`、`NotificationSender` |
| 13 | `messaging` | 传输抽象、消费者、消费幂等、隔离 | `outbox_event`、`processed_event`、`mq_quarantine`、`dispatcher_lock` | `MessageTransport`、`MessageConsumer` |
| 14 | `reliability` | Outbox 派发、DLQ、重放、运维审计 | `reliability_audit` | `OutboxDispatcher`、`ReplayActions` |
| 15 | `analytics` | MTTA/MTTR、业务指标、成本台账（只读投影） | 新增：`llm_usage`、`incident_daily_metrics` | `MetricsQuery`、`CostLedger` |
| 16 | `llm` | 模型调用、用量采集 | 无（用量写 `analytics` 拥有的表，经 api） | `ChatClient.complete()` 返回 `Completion.usage` |

**表归属**见 Maven 验证的业务表清单。告警信号由 Incident 聚合事务写入，归 Incident 所有。已实施的成本台账表归 Analytics 所有。Flyway 自身的元数据表由框架管理。

---

## 4. 依赖规则

### 4.1 允许的依赖方向（DAG）

```
platform  ← 所有模块（唯一全员可依赖者）

security  ← ingest, incident, diagnosis, knowledge, tickets, recovery, postmortem, reliability, analytics
policy    ← ingest, incident, notification
ingest    ← （无业务模块依赖它；它只发事件）
incident  ← diagnosis, tickets, recovery, postmortem, notification, analytics
diagnosis ← tickets（读诊断结论）, postmortem（草稿引用）
knowledge ← diagnosis, postmortem
tools     ← diagnosis
llm       ← diagnosis
tickets   ← recovery（关闭前查工单）, postmortem
recovery  ← postmortem
notification ← （无业务模块依赖它，只订阅事件）
messaging ← （无业务模块依赖它，只被 reliability 驱动）
reliability ← analytics
```

### 4.2 硬性禁止

| 禁止项 | 理由 | 检查方式 |
|---|---|---|
| `*.internal.*` 被其他模块 import | 实现细节泄漏 | ArchUnit `noClasses().that().resideOutsideOfPackage(..).should().dependOnClassesThat().resideInAPackage("..internal..")` 需按模块生成 |
| 未经 ADR 批准依赖 `..nacos..`、`..seata..`、`..gateway..`、`..redis..` | 按 ADR 基线控制中间件依赖，SSE 广播例外需明确归属 | ArchUnit 显式禁包规则与经批准的例外 |
| 业务模块 import `..reliability.internal..`、`..messaging.internal..` | 基础设施细节不得上浮 | 同上 |
| 模块间循环 | C2 | ArchUnit `slices().should().beFreeOfCycles()` |
| Controller 直接依赖 `JdbcTemplate` | 现状 4 处（`IncidentController`/`IncidentOperationsController`/`ReliabilityController`/`WebhookController`） | ArchUnit：`classes().that().haveSimpleNameEndingWith("Controller").should().notDependOnClassesThat().haveSimpleName("JdbcTemplate")` |

### 4.3 允许的跨模块协作方式（仅两种）

1. **调用对方 `api` 包的接口**——同步、同事务、有明确失败语义。
2. **订阅对方发布的领域事件**——异步、最终一致、必须幂等。

**不允许**：直接读写对方拥有的表、直接 import 对方 `internal` 类、跨模块共享可变状态。

---

## 5. 状态机收敛（判据 C3）

现状：无任何 `enum *Status`，240 处状态字符串字面量散落 40 余个类。目标：

每个状态机 = 1 个枚举 + 1 张转换表 + 1 个校验入口。

```java
// io/oncall/alert/incident/api/IncidentStatus.java
public enum IncidentStatus {
  OPEN, ACKNOWLEDGED, INVESTIGATING, MITIGATED, RESOLVED, CLOSED
}
```

```java
// io/oncall/alert/incident/internal/IncidentTransitionTable.java
static final Map<IncidentStatus, Set<IncidentStatus>> ALLOWED = Map.of(
  OPEN,          Set.of(ACKNOWLEDGED, CLOSED),
  ACKNOWLEDGED,  Set.of(OPEN, INVESTIGATING, CLOSED),
  INVESTIGATING, Set.of(MITIGATED, CLOSED),
  MITIGATED,     Set.of(INVESTIGATING, RESOLVED, CLOSED),
  RESOLVED,      Set.of(INVESTIGATING, CLOSED),
  CLOSED,        Set.of());
```

六个状态机与目标枚举：

| 状态机 | 枚举 | 现值来源 | 关键约束（PRD 第 7 章） |
|---|---|---|---|
| Alert Event | `AlertEventStatus` | `alert_event.status` | 乱序水位、`RESOLVED_ORPHAN`、`ORDER_UNCERTAIN` |
| Incident | `IncidentStatus` | `incident.status` | 6 条不变量，`version` 必传 |
| Diagnosis | `DiagnosisStatus` | `diagnosis_session.status` | 保留 `RETRIEVING` / `GENERATING` 阶段，审批节点使用 `RUNNING` / `WAITING_APPROVAL` |
| Work Order | `WorkOrderStatus` | `work_order.status` | `CREATED→CLOSED` 拒绝、`CLOSED` 不可回 |
| Document | `DocumentStatus` | `kb_document_version.status` | 补 `EMBEDDING/INDEXING/READY/DELETING` |
| Approval / Notification / Outbox | `ApprovalStatus` / `NotificationStatus` / `OutboxStatus` | 三张表各自 status | 终态不可变 |

**收敛规则**：任何状态写入必须经枚举，任何转换必须先查表。`grep -c '"[A-Z_]\{4,\}"'` 在 `internal` 包里应当只剩枚举定义与 SQL 绑定值。

---

## 6. 一致性规则（判据 C4）

### 6.1 命令事务边界

- 各模块只通过自己的写入口修改归属表。FR-028 等要求原子提交的操作可在同一数据库事务内通过模块 API 协调，创建、关联和审批执行失败必须整体回滚。
- 逐项核对跨模块调用的读写范围、原子性和失败语义。提交后副作用使用事件，保留需要同步回滚的业务写入。
- 现状 23 个类 / 155 处无事务边界的 `jdbc.update` 必须逐一归类：要么是单语句（无需事务）、要么纳入某个命令的事务、要么改成事件驱动。

### 6.2 提交后副作用走事务性 Outbox

```
命令事务内：写业务表 + 写 outbox_event（同一事务）
事务提交后：OutboxDispatcher 认领 → 发布 → 标记 PUBLISHED
消费侧：processed_event 幂等 → 业务写 → 提交 → ACK
```

告警发布链路已实现事务外发送与消费侧事务幂等，隔离 MySQL 回归证据见 [第十三轮容量报告](verification/capacity-round13-readiness.md)。工单发布方案由 [重构计划](ARCHITECTURE-REFACTOR-PLAN.md) 明确事件路由及迁移方式。

### 6.3 必须修的三处断链

| 断链 | 证据 | 目标 |
|---|---|---|
| 工单事件投递 | `TicketOutboxDispatcher` 通过专用发布接口写入独立 Topic | 维持状态对账、退避、DLQ 重放和订阅端按事件 ID 幂等的契约 |
| MQ 消息不带 Trace Context | `MessageEnvelope.java:5-13` 无 `traceId`/`traceparent` | `MessageEnvelope` 增 `traceId`，由 `RequestContext` 注入，消费侧写回 MDC |
| 除 SSE 外零业务指标 | `application.properties:13` 只暴露 `health,info`；Micrometer 仅 `DiagnosisEventStream` 4 个 | 开 `/actuator/prometheus`，按 §7 命名补 8 类指标 |

---

## 7. 可观测与预算（`analytics` 模块）

### 7.1 必须有的指标（按命名约定）

前缀 `oncall.`，标签只允许低基数（`service`、`environment`、`outcome`、`tool`、`kind`）。

| 指标 | 类型 | 对应 NFR |
|---|---|---|
| `oncall.ingest.requests` / `.latency` / `.duplicate` | Counter / Timer | NFR-001、NFR-002 |
| `oncall.ingest.rejected{reason}` | Counter | NFR-019/020 |
| `oncall.outbox.backlog` / `oncall.outbox.oldest.pending.age` / `oncall.outbox.publish.attempts` | Gauge / Gauge / Counter | 发布积压与失败率。MQ 消费成功率独立验证 |
| `oncall.mq.consume.latency` / `.failure{reason}` | Timer / Counter | NFR-008 |
| `oncall.incident.aggregation.latency` | Timer | NFR-004 |
| `diagnosis.sse.connections.active` / `.rejected` | Gauge / Counter | NFR-007（已有） |
| `oncall.diagnosis.first_event.latency` | Timer | NFR-006 |
| `oncall.tool.calls{outcome,tool}` / `.latency` | Counter / Timer | NFR-012 |
| `oncall.rag.retrieval.latency{strategy}` | Timer | NFR-005 |
| `oncall.llm.tokens{kind}` / `oncall.llm.cost` | Counter | FR-035 |
| `oncall.incident.list.latency` | Timer | NFR-017 |

告警和工单 Outbox 积压指标已常驻采样，容量压测的就绪队列专项日志保留。采样范围及失败率查询见 [消息可靠性](MESSAGING.md)。

### 7.2 诊断模型成本台账

Analytics 将实际返回的模型用量写入 llm_usage，按会话与模型保留输入、输出 token，分别记录配置估算和供应商回执。GET /api/v1/analytics/cost 仅管理员可访问，聚合保留币种和用量缺失信息。实际回执缺失时保持空值。

### 7.3 连接池与调度器隔离

已将投递和后台任务分组，默认各 2 个线程。通过 `ONCALL_WORKER_POOL_ENABLED=true` 可选择 Web（默认最大 14）和 Worker（默认最大 6）双池，生产默认沿用单池。两个池连接同一业务库，共享连接初始化设置，由同一个事务管理器保证嵌套调用固定在外层事务连接。普通 HTTP 与 SSE 使用 Web 池。Flyway 默认使用 Web 池，迁移专用连接参数或初始化 SQL 由独立非池化连接执行。

调度器、Worker 池参数和 H2 / 隔离 MySQL 的验证范围见 [重构计划](ARCHITECTURE-REFACTOR-PLAN.md)。生产默认开关及容量验收按候选版本负载和数据库连接预算确认。

---

## 8. 强制机制

### 8.1 ArchUnit（Java 依赖）

已接入 `ArchitectureTest`。它按逻辑模块检查循环依赖和跨模块访问 `internal`，同时记录遗留 Controller 的 JDBC 依赖并禁止新增。禁止依赖和模块规则见 §4。混合包的过渡映射、基线和运行命令见 [重构计划](ARCHITECTURE-REFACTOR-PLAN.md)。

### 8.2 SQL 写入归属测试

已接入 `SqlOwnershipTest`。检查 Flyway 声明的表都有唯一归属，按类、方法、操作和目标表比对 Java 源码中的静态写入。每完成一处收口，同步删除已解决的基线条目。动态生成的 SQL 和跨模块读依赖仍需结合代码评审。

### 8.3 状态迁移约束

Incident 和工单使用类型化状态与操作转换定义。诊断、审批、通知、Outbox、文档和向量索引已定义状态枚举，在当前业务分支、租约或数据库条件下执行关键状态写入。既有 API 和数据库值继续兼容。现有持久化诊断 Graph 已接入人工审批中断及恢复。其余状态写点和状态字面量归零继续按阶段 3 验收。

### 8.4 数据访问规则（ADR-0002 的执行者）

[ADR-0002](ADR/0002-data-access-technology.md) 提议保留 `JdbcTemplate`。数据访问规则以自动化测试落实，待 ADR 评审确认。

| 规则 | 现状 | 目标 | 检查方式 |
|---|---|---|---|
| 每个模块只有一处持有 `JdbcTemplate` | 40 个类直接依赖 | 每模块 1 个 `internal/*Repository` | `SqlOwnershipTest` 扩展：`internal` 包内 `JdbcTemplate` 字段数 > 1 即失败 |
| `internal` 包外不得出现裸 `Map<String,Object>` | 79 处 | 0（按模块递减基线） | 同一测试：扫描 `api`/`web` 包，命中即失败 |
| 参数占位符 | 全部位置参数 `?` | 三参数以上用 `NamedParameterJdbcTemplate` + `:name` | Code Review + 新增代码扫描 |
| 禁止表名/列名拼接 | 1 处（`TicketService.row()`，参数为常量） | 0 | 测试：SQL 字符串内出现 `+ table` 形态即失败 |
| 方言函数集中 | 24 处分散（`ON DUPLICATE KEY UPDATE` 2、`TIMESTAMPDIFF` 3、`SKIP LOCKED` 1、`LIMIT ? OFFSET ?` 7、`CURRENT_TIMESTAMP` 11） | 全部经由 `platform/SqlDialect` 常量类 | 测试：`internal` 包外出现方言关键字即失败 |
| 批量写 | 仅 1 处 `batchUpdate` | 循环内 `jdbc.update` > 20 次必须改 `batchUpdate` | Code Review |

**为什么这节必须存在**：ADR-0002 的核心论点是「问题不是 JDBC，而是怎么用」。如果只写"保留 JdbcTemplate"而不写这些规则，本决策就变成了"什么都不做"的借口。规则是可执行的，才是真正的架构约束。

---

## 9. 前端目标结构

前端已支持 URL 深链、登录后跳回目标页面、浏览器前进后退以及按工作区拆分加载。事件总览和可靠性页面接入真实后端接口。11 个 PRD 页面与 URL 的对应关系、角色及剩余功能见 [前端 README](../oncall-web/README.md)。

目标：

```
oncall-web/src/
├── app/            App.vue（只保留布局与路由出口）、router.ts、session.ts
├── shared/         api/（client.ts、types.ts）、ui/（通用组件）、format.ts
├── features/
│   ├── incidents/  列表、详情、时间线、备注、关联
│   ├── diagnosis/  诊断面板、SSE 客户端、证据、图
│   ├── knowledge/  文档工作区、索引进度、评测
│   ├── tickets/    工单、审批
│   ├── recovery/   恢复验证、例外关闭
│   ├── postmortem/ 复盘编辑、行动项
│   ├── admin/      告警源、规则、通知渠道（UI-09 缺口）
│   ├── reliability/ Outbox / DLQ / 重放（UI-10 缺口）
│   └── dashboard/  概览与 MTTA/MTTR（UI-02 缺口）
└── styles/
```

规则：
- 每个 `features/<x>` 只通过 `shared/api` 访问后端，不直接写 `fetch`。
- 路由即深链：`/incidents/:id`、`/diagnosis/:id`、`/admin/rules` 等，刷新可恢复。
- 会话状态集中在 `app/session.ts`（仍是内存 Bearer，不落 localStorage——这是既有安全决策，保持不变）。

---

## 10. 配置规则

现状：7 个 `@ConfigurationProperties` + 11 个类里 21 处 `@Value`，两种风格并存；PRD 点名的 8 个配置键只有 1 个存在。

目标：
1. **只用 `@ConfigurationProperties`**，`@Value` 全部迁走（21 处）。
2. 按模块分组前缀：`oncall.ingest.*`、`oncall.incident.*`、`oncall.diagnosis.*`、`oncall.rag.*`、`oncall.notification.*`、`oncall.sse.*`。
3. 补齐 PRD 第 6.32 节点名的配置键（当前缺失 7 个，均为硬编码字面量）：

| PRD 键 | 现状 | 目标位置 |
|---|---|---|
| `agent.maxSteps` | `oncall.diagnosis.graph.max-steps=8`（已存在，改名） | `oncall.diagnosis.max-steps` |
| `agent.toolTimeoutMs` | 硬编码 5s（`SafeToolHttp`） | `oncall.tools.timeout-ms` |
| `rag.topK` | 默认 5，可配置 | `oncall.rag.top-k` |
| `rag.rrfK` | 默认 60，可配置 | `oncall.rag.rrf-k` |
| `alert.dedupeWindowSeconds` | 不存在（幂等靠唯一键，无窗口） | `oncall.ingest.dedupe-window-seconds` |
| `notification.rateLimitPerMinute` | 渠道门闸已按最小发送间隔配置 | `oncall.notification.min-interval-seconds` |
| `sse.heartbeatSeconds` | 默认 2s，可配置 | `oncall.sse.heartbeat-seconds` |
| `sse.replayTtlSeconds` | 默认不清理；正值只清理过期终态回放事件 | `oncall.sse.replay-ttl-seconds` |

4. 每个 `@ConfigurationProperties` 必须有 `@Validated` + 边界校验（`DiagnosisGraphService.java:78-86` 的构造器校验是正确范例，推广到全部）。

---

## 11. 现状 → 目标映射

| 现状包 | 目标模块 | 迁移要点 |
|---|---|---|
| `io.oncall.alert`（27 文件） | **拆到 6 个模块** | 见下表 |
| `io.oncall.alert.adapter` | `ingest` | SkyWalking 归一化属于接入 |
| `io.oncall.alert.diagnosis` | `diagnosis` | 补 `RUNNING`/`WAITING_APPROVAL`，接 `llm`/`tools` api |
| `io.oncall.alert.diagnosis.model` | `diagnosis.internal` + `llm` | `DiagnosisModelGateway` 留 diagnosis，`ChatClient` 归 llm |
| `io.oncall.alert.knowledge` | `knowledge` | `Bm25Index` 需改持久化倒排（见 §12） |
| `io.oncall.alert.knowledge.vector` | `knowledge.internal.vector` | 不单独成模块 |
| `io.oncall.alert.llm` | `llm` | `Usage` 必须被 `analytics` 消费 |
| `io.oncall.alert.management` | **拆到 `security` + `policy`** | `AlertRules` → policy；Auth/Identity → security |
| `io.oncall.alert.messaging` | `messaging` | `AggregationLocks` 归 incident（它是聚合锁） |
| `io.oncall.alert.notification` | **拆到 `notification` + `policy`** | `DependencyRules`/`MaintenanceSilences`/`AutomaticRelations`/`NotificationPolicy` → policy |
| `io.oncall.alert.postmortem` | `postmortem` | 经知识模块接口写入 `kb_*`；知识与复盘审批状态在同库事务内保持一致 |
| `io.oncall.alert.recovery` | `recovery` | 关闭前查工单改调 `tickets.api`，不直接写 `work_order` |
| `io.oncall.alert.tickets` | `tickets` | 写 `incident` 改为调 `incident.api`；`ticket_outbox` 接入 dispatcher |
| `io.oncall.alert.tools` | `tools` | 直接写 `diagnosis_event` 改为调 `diagnosis.api` |
| `io.oncall.alert.tools.connectors` | `tools.internal.connector` | 不单独成模块 |

根包 27 个文件的归属：

| 类 | 目标模块 |
|---|---|
| `RequestContext`、`ApiErrors`、`Digests` | `platform` |
| `OnCallProperties`、`OnCallApplication`、`SecurityConfiguration` | `platform`（配置）/ 应用入口 |
| `ScopeAccess`、`ActionPermissions`、`ActionAuthorization`、`ManagedIdentity`、`AuthSessions`、`AuthTokenFilter`、`AuthController`、`AuthFailureListener` | `security` |
| `WebhookController`、`WebhookSignature`、`WebhookCapacityProbe`、`AlertIngestion`、`GenericAlert` | `ingest` |
| `IncidentAggregator`、`IncidentRepository`、`IncidentTransitions`、`IncidentController`、`IncidentView`、`IncidentNotes`、`IncidentNotesController`、`IncidentRelations`、`IncidentRelationsController`、`OwnerRouting`、`OwnerRoutingController` | `incident` |
| `IncidentOperationsController` | `analytics`（只读统计）+ `incident`（trace） |
| `OutboxDispatcher`、`ReliabilityController`、`ReliabilityActions` | `reliability` |

---

## 12. 与 PRD 缺口的关系

本目标架构**不直接补齐任何 FR 功能缺口**。它做的是让补齐变得可持续。对应关系：

| PRD 缺口类别 | 是否需先做架构改造 | 说明 |
|---|---|---|
| A 类：字段/筛选/页面不全（31 项 FR 的约 80%） | **否** | 加 SQL where、DTO 字段、Vue 页面即可，架构改造反而拖慢 |
| B 类：范围决策 | 由产品和架构评审 | Gateway、Nacos、Seata 的裁剪需登记替代验收。七类规则、多轮重规划按各自需求跟踪。 |
| C 类：真正的结构缺陷（4 项） | **是** | 边界（本文 §4/§8）、状态（§5）、`ticket_outbox` 断链（§6.3）、可观测空白（§7） |

即：**架构改造只服务 C 类 4 项，A/B 类并行推进，互不阻塞。**

两个需要架构支撑才能做好的 A 类项，单独标注：

1. **FR-020 BM25 持久化**：`Bm25Index.java` 是 "Request-scoped sparse inverted index"（类注释原文），每次查询把授权范围内全部 chunk 拉内存重建，`CANDIDATE_LIMIT=1000` 超限直接 503。这既是性能问题也是正确性问题（静默收窄召回）。目标：`knowledge` 模块内建持久化倒排表（`kb_term_index` / `kb_postings`），IDF 可缓存。
2. **FR-026 SSE 扩容**：现有证据覆盖单实例 64 路，NFR-007 的 500 路待验证。先测单实例和代理下的容量，跨实例续流及广播方案按 [长期交付与验收路线](LONG-TERM-DELIVERY.md) 独立验收。

---

## 13. 完成判据

目标架构达成的可验收标准（每项都能用命令验证）：

1. `mvn verify` 通过，且 `ArchitectureTest` 与 `SqlOwnershipTest` 均在测试集内。
2. `SqlOwnershipTest` 基线清单为空（静态写入剩余违规必须为零）。
3. 无任何 `public enum` 缺失的状态机；状态字面量基线清零。
4. ArchUnit 禁止依赖未经批准的中间件组件。
5. 在代表性负载下逐项验证 §7.1 的指标名称、样本和关键标签。验收故障场景中指标能反映积压或失败。
6. `llm_usage` 表有真实数据，`GET /api/v1/analytics/cost` 返回按模型/会话聚合的成本，且区分估算与实际。
7. 工单创建和更新事件都有可追踪的投递状态，迁移、重放与回退按事件 ID 对账，重复投递无重复副作用。
8. 前端有路由，11 个 UI 页面中每一个都能通过 URL 直达。
9. 数据访问符合 §8.4：每模块 1 个 `JdbcTemplate` 持有者、`internal` 包外零裸 `Map<String,Object>`、零表名拼接、方言函数全部经由 `SqlDialect`（ADR-0002 §7）。


### 当前验收进度

| 判据 | 可复核的当前结果 | 仍需验证 |
| --- | --- | --- |
| 1–2，依赖和表写入 | 两项架构门禁已接入。跨模块静态写入 43 项、历史依赖循环边 18 条及 Controller 直连 JDBC 4 项已逐项解决，基线为空。2026-12-07 在 Windows 使用 JDK 21.0.12 执行 `mvn -B -o verify`，候选产物对应的默认套件 769 项通过、17 项跳过，包含 ArchitectureTest、SqlOwnershipTest 和 Flyway V61。另行启用的 13 项隔离 MySQL 用例已通过。上轮 4 项本地模型条件用例已另行验证。日志见 `.local/architecture-states-metrics-verify.log`。 | 每次整合继续执行 Maven verify。 |
| 3，状态机 | V60 持久化诊断审批检查点。JDK 21 的 `mvn -B -o verify` 已覆盖审批中断、恢复、授权、过期、驳回、撤权与幂等，Incident 取消认领及 409 响应，向量清理 DELETING 与复盘撤回后的迟到写入补偿。聚焦向量回归 21 项全过，见 `.local/architecture-vector-withdrawal-test.log`。`node scripts/diagnosis-approval-restart-smoke.mjs` 使用独立 H2 及回环模型，双 JVM 验收确认检查点和审批 ID 保留，SSE 回放恢复状态，模型只调用一次，最终仅创建一张工单。候选 JAR SHA-256 为 `0f5171f01b595b1e31a18cee0c27b6cc4fcd65c7ad9eba97256a98da5003e051`，验收证据见 `.local/graph-approval-restart-dSzgRM/evidence.json`。 知识文档与向量索引的 74 个矩阵组合和聚焦集成已验证，命令为 `mvn -B -o -Doncall.build.directory=.build-architecture-knowledge-states -Dtest=DocumentStatusTest,VectorIndexStatusTest,KnowledgeFlowTest,DocumentUploadFlowTest,VectorIndexFlowTest,PostmortemFlowTest,ArchitectureTest,SqlOwnershipTest -Dsurefire.failIfNoSpecifiedTests=false test`，102 项通过，日志见 `.local/architecture-knowledge-states-test.log`。诊断会话的 81 个转换组合、SQL 状态绑定门禁与诊断、架构聚焦测试共 154 项通过，见 `.local/architecture-diagnosis-states-final.log`。文档解析状态与向量索引状态分列。Incident 专用强制关闭已新增 V61 和申请、查询、独立审批 API。`mvn -B -o -Doncall.build.directory=.build-architecture-force-close -Dtest=RecoveryFlowTest,ArchitectureTest,SqlOwnershipTest -Dsurefire.failIfNoSpecifiedTests=false test` 通过 55 项，覆盖审批权限、幂等、版本、过期、活跃告警/工单以及事务回滚。日志见 `.local/architecture-force-close-test.log`。 工单操作、恢复操作及审批决定的 57 个状态组合已覆盖，定向回归 90 项通过，日志见 `.local/architecture-ticket-states-test.log`。 本轮 Incident 聚焦 93 项、通知聚焦 38 项、Outbox 聚焦 84 项通过，分别覆盖 60、98、25 个状态或策略组合。Incident 手动、聚合重开、自动恢复及例外关闭共用迁移表。诊断会话、Incident、通知、告警 Outbox 与工单 Outbox 的写入状态字面量门禁已覆盖。 | 其余状态值与转换仍按全仓归零核对。补目标角色的强制关闭验收。 |
| 4，中间件边界 | ArchUnit 检查禁止引入的组件。 | ADR 范围正式确认。 |
| 5，指标 | `node scripts/smoke.mjs --stress --metrics` 在隔离 H2 和本地传输上通过。签名接入、1,000 次重复投递、50 个实例并发聚合、拒绝、重复、聚合与 Outbox 指标、Edge 认领及重启持久化均有实测。诊断重启脚本新增对 SSE 连接、首事件、检索策略、输入输出 token 和估算成本的 Prometheus 数值及标签断言，证据见 `.local/graph-approval-restart-dSzgRM/evidence.json`。接入烟测见 `.local/architecture-states-metrics-ingest.log`。 | 目标环境仍需提供候选产物、监控抓取配置、批准的负载窗口和故障注入权限，按 §7.1 核对指标及标签。 |
| 6，模型成本 | 台账与管理员查询已在隔离集成测试验证。使用本地 Ollama 运行 `mvn -B -o -Doncall.build.directory=.build-architecture-real-model -Dtest=LocalModelsRealTest,DiagnosisToolPlanRealTest,DiagnosisToolsFlowTest -Dsurefire.failIfNoSpecifiedTests=false test` ，共 25 项通过，含本地聊天、Embedding、工具规划与诊断报告契约，见 `.local/architecture-real-model-verify.log`。 | 需目标模型、正式计费账户、供应商用量与账单回执，以及价格版本和会话 ID 的对账记录。 |
| 7，工单消息 | 独立 Topic、死信重放和幂等有历史隔离证据。本轮隔离 MySQL 8.0.12 执行 `mvn -B -o -Doncall.build.directory=.build-architecture-mysql-current -Dtest=MySqlReliabilityTest,MySqlOutboxReliabilityTest -Dsurefire.failIfNoSpecifiedTests=false test` ，共 13 项通过，覆盖租约、回滚、故障重试与去重。该测试使用本地传输。 | 需目标 RocketMQ 拓扑、旧版与候选版、可控故障及回退窗口，并按事件 ID 对账。 |
| 8，前端入口 | Node 22.23.2 下 `npm.cmd run lint`、`npm.cmd run build`、`npm.cmd test`、`npm.cmd run e2e` 通过，含 111 项单测与 60 项 Edge 浏览器用例。新增诊断审批用例使用模拟 API。11 类页面及别名已核对路由注册。 | 目标账号及角色按 PRD 复核。 |
| 9，数据访问 | 动态表名已移除、分页和数据库方言已集中，SQL 归属有门禁。14 个持久化模块均由 ArchitectureTest 检查单一 JDBC 持有类并随本轮构建通过。本轮隔离 MySQL 8.0.12 的两套 schema 各应用 57 条迁移至 V61，72 张项目表均为 InnoDB，695 列、62 个外键，无缺失注释。运行 `mvn -B -o -Doncall.build.directory=target/integrated-mysql-states -Dtest=MySqlReliabilityTest,MySqlOutboxReliabilityTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 项通过。日志见 `.local/architecture-integrated-mysql-3c8d583a-b3a6-4474-9d1e-cc68c8226713/maven.log`。运营统计、事件追踪与 7 条工具调用及证据写入已改用命名参数，聚焦验证分别为 56 项通过及 59 项通过、1 项默认跳过。数据库时钟统一经 SqlDialect，并补齐对 API、Web 及 Controller、Service 的裸 Map 和内联数据库时间、位置分页的防回退检查。 | 旧位置参数、其他动态列名和批量写规则仍需逐项核对。外部 JSON 协议使用的 Map 按协议处理。 |
