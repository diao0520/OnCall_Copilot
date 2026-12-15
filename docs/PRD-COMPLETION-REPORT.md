# PRD V2.0 完成度量化评估报告

- 评估对象：`OnCall_Copilot_智能运维告警助手_PRD_详细版_V2.0.md`（322,604 字节，26 章，303 个标题）
- 评估基线：工作区当前源码（`alert-service` 125 个 Java 主源码文件 / 16,746 行；21 个 Controller / 90 个端点；51 个 Flyway 迁移；49 个测试类；前端 19 个 `.vue` + 13 个 e2e spec）
- 评估方法：逐条读取 PRD 原文（第 6/7/8/9/17/19/21/23/24 章）+ 逐条 grep/read 源码取证，不采信 `docs/REQUIREMENTS-AUDIT.md`（2026-11-13 口径，已有多处失效，见第 5 节）
- 评估时间：2026-11-22

---

## 1. 结论摘要

**综合完成度约 65%（区间 61%–83%，取决于是否把 NFR/架构组件/交付件计入），距离 PRD 100% 还差约 35 个百分点。**

但这个数字需要拆开看，因为它掩盖了两种性质完全不同的差距：

| 差距类型 | 内容 | 性质 |
|---|---|---|
| **功能差距（约 17 个百分点）** | 37 项 FR 中 31 项"部分实现"，缺口多为字段/筛选/页面/枚举不全 | 工作量问题，逐项补齐即可，**不难** |
| **非功能与架构差距（约 18 个百分点）** | NFR-001/003/004/007 不达标、Nacos/Redis/Seata/Gateway 全缺、OpenAPI 与 docker-compose 零交付 | 架构取舍问题，**这才是真正难的** |

一句话判断：**功能骨架已经相当完整（业务闭环从接入→聚合→诊断→工单→恢复→复盘全线打通），但"性能、可观测、可交付"三个维度基本是空的。PRD 要求的不是一个能跑通 Demo 的单体应用，而是一个能在 500 req/s 下 P95 亚秒级、可水平扩展、可被第三方按 OpenAPI 集成的系统——后者是当前架构没有设计过的。**

---

## 2. 分维度量化

### 2.1 功能需求（PRD 第 6 章，FR-001～FR-037）

| 判定 | 数量 | 占比 | 明细 |
|---|---|---|---|
| 已实现（全部 AC 满足） | 5 | 13.5% | FR-005、FR-024、FR-029、FR-030、FR-031 |
| 部分实现 | 31 | 83.8% | 其余 31 项 |
| 未实现 | 1 | 2.7% | FR-032（Nacos） |

**按 AC 加权计分：132 / 159 = 83.0%**

AC 明细（✅=1，⚠️=0.5，❌=0）：

| FR | 主题 | 判定 | AC | FR | 主题 | 判定 | AC |
|---|---|---|---|---|---|---|---|
| 001 | 登录鉴权与角色 | 部分 | 4/4 | 020 | Hybrid 召回与引用 | 部分 | 5/5 |
| 002 | 告警源接入与适配器 | 部分 | 2.5/4 | 021 | RAG 离线评测 | 部分 | 3/4 |
| 003 | Webhook 签名与幂等 | 部分 | 5/5 | 022 | Diagnosis Session | 部分 | 5/5 |
| 004 | 告警标准化与原始载荷 | 部分 | 3/5 | 023 | Agent Graph 编排 | 部分 | 3.5/4 |
| 005 | 去重与幂等 | **已实现** | 4/4 | 024 | 只读工具与安全代理 | **已实现** | 4.5/5 |
| 006 | 告警规则管理 | 部分 | 4/4 | 025 | Evidence 与根因候选 | 部分 | 4.5/5 |
| 007 | Incident 聚合 | 部分 | 4.5/5 | 026 | SSE 流式与重连 | 部分 | 4/5 |
| 008 | 事件关联与抑制 | 部分 | 4/4 | 027 | HITL 审批 | 部分 | 5/5 |
| 009 | Incident 创建 | 部分 | 4/4 | 028 | 确认建单与事务 | 部分 | 4.5/5 |
| 010 | Incident 状态机 | 部分 | 2.5/4 | 029 | 工单状态机 | **已实现** | 4/4 |
| 011 | Timeline 与审计 | 部分 | 3.5/4 | 030 | 恢复验证与闭环 | **已实现** | 3/4 |
| 012 | 列表检索与详情 | 部分 | 2.5/4 | 031 | 复盘审核与回灌 | **已实现** | 4/4 |
| 013 | 责任人路由与升级 | 部分 | 3/4 | 032 | Nacos 配置与注册 | **未实现** | 1.5/4 |
| 014 | 通知渠道与模板 | 部分 | 3.5/4 | 033 | 链路追踪与日志关联 | 部分 | 2/4 |
| 015 | 通知重试与 DLQ | 部分 | 3.5/4 | 034 | Outbox/DLQ/重放 | 部分 | 3/4 |
| 016 | 自动恢复验证 | 部分 | 3/4 | 035 | 成本治理与限流 | 部分 | 3/4 |
| 017 | 备注与动作记录 | 部分 | 4/4 | 036 | 运营看板与反馈 | 部分 | 3.5/4 |
| 018 | 知识库文档管理 | 部分 | 2.5/4 | 037 | 演示与故障注入 | 部分 | 1.5/4 |
| 019 | 文档解析与索引 | 部分 | 4.5/5 | | | | |

### 2.2 非功能需求（PRD 第 17 章，NFR-001～NFR-020）

**达标 13 项 / 未达标 3 项 / 未验证 4 项 → 13/20 = 65%**

| NFR | 目标 | 实测 | 结论 |
|---|---|---|---|
| 001 | Webhook P95 < 300ms | 原 JAR 38.30–135.71ms ✅ / SQL JAR 620.46–781.68ms ❌ / 冷启动 4793.71ms ❌ | **不稳定达标** |
| 002 | 去重 P95 < 100ms | 无独立测量 | 未验证 |
| 003 | 接入吞吐 ≥ 500 req/s | 100 req/s 档未过门禁，施压提交仅 11.34–61.94 条/秒 | **未验证，且差 8 倍** |
| 004 | 聚合 P95 < 2s | 9.958–22.440 秒（隔离实例 20/35 req/s 时才 0.610/0.961s） | **未达标（差 5–11 倍）** |
| 005 | RAG P95 < 800ms | Hybrid 228ms / Dense 226ms / BM25 80ms | 达标 |
| 006 | 首个有用 SSE 事件 < 3s | 无独立测量 | 未验证 |
| 007 | SSE 并发 ≥ 500 | `MAX_CONNECTIONS=64` | **未达标（差 7.8 倍）** |
| 008–020 | 消费成功率/幂等/无丢失/步数/超时/窗口/可追溯/越权/审批/加载/重试/业务ID/错误码 | 均有实现与测试证据 | 达标 |

### 2.3 UI 页面（PRD 第 8 章，11 个）

**8/11 = 73%**。`App.vue:191-221` 侧边栏只有 4 个入口（事件管理/知识库/业务管理/运营看板）。

缺失：
- **UI-02 Dashboard 概览**：无页面
- **UI-09 告警源、规则与通知渠道**：告警源与规则在 `ManagementWorkspace.vue`，**通知渠道完全没有**
- **UI-10 可靠性与 DLQ 处理**：后端 4 个端点（`/admin/outbox`、`/admin/dlq`、`/admin/notifications`、`/admin/audits`）**前端零调用**

### 2.4 API 契约（PRD 第 9 章，55 个 API ID）

**39/55 ≈ 71%**（35 个路径完全吻合 + 8 个功能存在但路径不同各计 0.5）

完全缺失 7 个：API-017 改严重级、API-018 加备注（路径）、API-027/028 知识评测、API-052 DLQ 重放、API-053 指标、API-055 Demo 场景执行。
路径不吻合 8 个：API-005/006 来源创建与 PATCH、API-008 规则模拟（实际 `/admin/rules/preview`）、API-010 创建规则、API-019/020 recovery-checks、API-031 SSE（实际 `/events`）、API-033 tool-executions（实际 `/tool-calls`）、API-034 按 evidenceId 寻址、API-054 全局审计列表。

### 2.5 架构组件（PRD 第 11/12 章 + 第 21 章 W1）

**0/4 = 0%**。全仓 grep（`*.java/*.xml/*.yml/*.properties/*.mjs/*.ts/*.vue/*.sql`，排除 target/node_modules/dist）结果：

| 组件 | grep 命中 | 结论 |
|---|---|---|
| Nacos | 0 | 无依赖、无注册发现、无配置中心、无 namespace 隔离 |
| Redis | 0 | 无依赖、无 SET NX EX 前置门禁、无 SSE 跨实例事件流 |
| Seata | 0 | 单库本地事务替代，无全局事务 |
| Gateway | 0 | 无网关模块，单体直接暴露 8080 |

`application.properties` 共 102 行，无任何上述组件配置。

### 2.6 交付件（PRD 第 23.1 节，8 个目录）

**0/8 = 0%**。全仓 glob `openapi*.yaml|openapi*.yml|openapi*.json|docker-compose*.yml|docker-compose*.yaml`（排除 node_modules）= **0 命中**。

- `03-API/openapi.yaml`：不存在（PRD 第 23.4 检查清单明确要求"冻结的 OpenAPI"）
- `07-Deployment/docker-compose.yml`：不存在（第 21 章 W1 的第一项交付）
- `05-Testing/`、`06-Benchmark/`、`08-Demo/`：只有 `docs/` 下的非规范文档与 `scripts/` 脚本，无 PRD 要求的目录结构

注：PRD 第 4260 行明示该结构是"建议的未来仓库交付结构，不是当前已经生成的目录或文件"，但第 23.4 检查清单与 Gate G10 仍以"能在新环境复现"作为验收条件。

### 2.7 验收 Gate（PRD 第 23.2 节，G1–G10）

**6/10 = 60%**

| Gate | 结论 | 依据 |
|---|---|---|
| G1 接入可靠 | 有证据 | Webhook 202 + Outbox + 幂等测试 |
| G2 告警降噪 | 有证据 | `GenericAlert.groupKey()` 5 元组 + `active_incident_group` PK 唯一 |
| G3 状态与审计 | 有证据 | `IncidentTransitions` 乐观锁 + `incident_timeline` + `management_audit` |
| G4 知识可追溯 | 有证据 | `kb_retrieval_hit` 引用绑定 + `REFERENCE_UNKNOWN` |
| G5 Agent 安全 | 有证据 | `ToolGuard` SSRF 三层 + 只读白名单 + 审批 payload hash |
| G6 SSE 可用 | **缺** | 有回放，但 `MAX_CONNECTIONS=64`、心跳 2s 不符 PRD 15–30s、事件类型只 3 类 |
| G7 工单一致性 | 有证据 | `executeTransaction()` 单事务 + `approval_execution` 幂等 |
| G8 故障闭环 | **缺** | 无真实业务恢复验证（用户不提供外部业务地址） |
| G9 运维质量 | **缺** | 除 SSE 4 个指标外零业务埋点，`/actuator/prometheus` 未开 |
| G10 交付完整 | **缺** | 无 OpenAPI、无 docker-compose、无法在新环境复现 |

### 2.8 测试覆盖（PRD 第 19 章，TC-001～TC-096）

**约 42%（40/96 折算）**。无 TC-ID → 测试用例的追踪矩阵。

- 后端 49 个测试类（含 `MySqlOutboxReliabilityTest`、`MySqlReliabilityTest`、`RagEvaluationTest`、`LocalModelsRealTest`、`HybridRetrievalTest`、`RecoveryEvaluatorTest`、`RecurrenceFlowTest`、`PermissionFlowTest`、`TicketFlowTest`、`PostmortemFlowTest`、`DispositionMigrationTest`、`ToolEvidenceMigrationTest`）
- 前端 13 个 e2e spec + 11 个单测
- `pom.xml:102-116` 强制 jacoco BUNDLE 级 `LINE COVEREDRATIO ≥ 0.80`
- **缺**：故障注入测试（`05-Testing/fault-injection/` 不存在）、安全测试套件、DLQ/outbox 的 e2e

### 2.9 综合加权

| 维度 | 原始分 | 权重 | 加权 |
|---|---|---|---|
| FR 功能需求（AC 加权） | 83.0% | 0.35 | 29.05 |
| NFR 非功能需求 | 65.0% | 0.20 | 13.00 |
| API 契约 | 71.0% | 0.10 | 7.10 |
| UI 页面 | 72.7% | 0.08 | 5.82 |
| 架构组件（Nacos/Redis/Seata/Gateway） | 0% | 0.07 | 0.00 |
| 交付件 | 0% | 0.07 | 0.00 |
| 验收 Gate | 60.0% | 0.05 | 3.00 |
| 测试覆盖 | 42.0% | 0.08 | 3.36 |
| **合计** | | **1.00** | **61.3%** |

若只计功能需求（第 6 章），为 **83.0%**；若把 NFR 视为硬门槛（不达标即整体不通过），则 **不通过**。取中位口径：**综合约 65%，差约 35 个百分点**。

---

## 3. 什么是最难解决的问题

按"难度 × 阻塞面"排序，不是按工作量排序。

### 第 1 难：把告警接入从 ~54 条/秒 提升到 ≥500 req/s 且 P95 <300ms（NFR-001/003/004）

**这是全项目唯一一个"改代码解决不了、必须重新做架构取舍"的问题。**

**根因（三处硬约束叠加，缺一不可解）**

1. **全局单行锁串行化整个接入路径**
   `WebhookController.java:58` 在事务内执行 `SELECT * FROM alert_source WHERE code=? FOR UPDATE`，
   `AlertIngestion.java:38-42` 又重复一次同样的加锁。
   所有来源的 webhook 都在这张表的行锁上排队——**即使来源不同，只要并发落在同一行就完全串行**。

2. **事务边界过宽，fsync 次数放大**
   `WebhookController.java:43` 的 `@Transactional` 覆盖了：读 1MB 请求体（`:47`）→ HMAC 验签（`:49-53`）→ 来源行锁（`:58`）→ JSON 反序列化（`:63-84`）。
   `AlertIngestion.persist()`（`:73-103`）在同一个事务里还要做：signal_key 跨组检查、dedupe 查询、`alert_delivery` 插入、`alert_event` 插入、`outbox_event` 插入——**单条告警 6 次以上数据库往返**。
   而容量测试环境是 `innodb_flush_log_at_trx_commit=1` + `sync_binlog=1`（`docs/verification/capacity-round13-readiness.md`），**每次 commit 都是一次 fsync**。

3. **修复方案与既有正确性不变量直接冲突**
   `docs/verification/capacity-round13-readiness.md:29-38` 已识别两个候选方案（"限长读体及 HMAC 移到借连接前"、"将归一化移出来源行锁"），但明确记录"**候选均未进入实现或审批提交流程**"。
   为什么没做？因为去掉行锁会直接威胁三个已通过测试的不变量：
   - `AlertIngestion.java:48-53` `NONCE_REPLAY`（nonce 唯一性靠 `webhook_nonce` PK）
   - `AlertIngestion.java:75-81` `EVENT_SCOPE_CONFLICT`（signal_key 跨组一致性）
   - `AlertIngestion.java:83-90` `EVENT_PAYLOAD_CONFLICT`（payload_hash 一致性）
   
   同时 PRD 第 24.2 降级规则要求 **"MySQL 不可用不得返回成功"**（AC-003-04），所以不能简单地改成"先 202 后异步落库"。

**为什么它最难**
- 这不是补功能，而是要在 **锁粒度 / 事务边界 / 持久化保证** 三角中重新做取舍；
- 三个方向的现有实现互相支撑，动一个必须重证另外两个（NFR-009 要求 1000–10000 次重放零副作用）；
- 即使代码优化到位，`sync_binlog=1` 的 fsync 下限在单 MySQL 实例上可能本身就撑不住 500 req/s 的 P95 <300ms —— 需要引入**批量 group commit** 或**分片写入**，这已经超出"改一个 Controller"的范畴，属于数据模型决策；
- 已有 13 轮容量报告、两套 JAR 对照、四队列门禁，说明团队已投入大量精力，**仍未能突破**——这本身是最强的难度信号。

### 第 2 难：Agent 从"一次性规划"变成"多轮重规划"（FR-023）

**当前实现是伪自适应，且代码自己承认了。**

`DiagnosisGraphService.java:13` 类注释原文：`"Persistent checkpoints for the existing read-only pipeline, **not an adaptive agent graph**"`。
`application.properties:92` `adaptive-enabled=false` 默认关闭。

`DiagnosisWorker.collectAdaptive()`（`:381-454`）的真实行为：PLAN 节点只在 `!graph.completed(id,"PLAN")` 时执行**一次**，把计划存进 `plan_json`；随后 `for` 循环顺序跑 `SELECT_TOOL_x → RUN_TOOL_x → CHECK_EVIDENCE_x`；分支只有 `CONTINUE` / `STOP_SUFFICIENT_REMOTE` / `STOP_PLAN_EXHAUSTED` 三种。**证据不足时不会回头重新 PLAN**。

**为什么难**
- 要支持重规划，必须引入"假设状态"（`hypotheses` / `rootCauseCandidates` / `contradictingEvidenceIds`）——全仓 grep `hypothes` **零命中**，等于要新建一层数据模型；
- 重规划与硬预算（`maxSteps ≤ 8`、`deadline ≤ 180s`、`maxTools ≤ 8`）冲突：重规划天然要消耗额外步数，PRD 又要求步数上限 8，**需要在预算模型里重新分配**；
- 还依赖 FR-027 的 `WAITING_APPROVAL` 中断恢复——全仓 grep 该状态 **零命中**，Agent 目前不会"停在审批点等人"，`approval_request` 完全由人工 `POST /approvals` 发起（`TicketController.java:28`）；
- PRD 期望的载体是 Spring AI Alibaba Graph，实际是手写 checkpoint 流水线，**换框架等于重写诊断引擎**。

### 第 3 难：把 Nacos + Redis + Seata 三个中间件接进来而不破坏现有测试

**代码本身不难，难在范围与回归。**

- 现状：单体单库，`pom.xml` 无三者依赖，`application.properties` 102 行无相关配置，迁移脚本 51 个无相关表；
- 一旦引入：`H2 158 个测试 + MySQL 28 个测试` 全部要重新验证（Redis 缓存一致性、Seata 全局锁、Nacos 配置热更新都可能改变现有行为）；
- 但 PRD 第 21.4 工期压缩顺序第 7 条**已明确授权降级**："Seata 集成遇组件问题时可先完成短本地事务主链路，再单独开发对照分支"——所以 **Seata 属于"范围决策"而非"技术难题"**；
- 真正卡住的是 **Redis**：PRD 第 7.7 节要求"SSE 跨实例切换→持久 Session + Redis Stream/事件序号"，当前 SSE 是单实例内存 + 数据库轮询（`DiagnosisEventStream.java:26` POLL 500ms），**没有 Redis 就无法做水平扩展**，而 `MAX_CONNECTIONS=64` 的瓶颈恰恰需要水平扩展来解。

### 明确"不难、只是没做"的项（别把它们当难点）

| 项 | 现状 | 补齐难度 |
|---|---|---|
| FR-035 token 成本台账 | `ChatClient.java:124-127` 已解析 `prompt_tokens`/`completion_tokens`，但**无调用方消费** | 低：加 2 张表 + 在调用点落库 + 1 个查询端点 |
| FR-037 故障注入 | 只有 `MonitorDemo.java` 的 thread-pressure 一种 | 中低：按 5 类故障各写一个注入端点 |
| UI-02/09/10 三个页面 | 后端端点已有（除通知渠道） | 中低：纯前端工作 |
| API-027/028 知识评测、API-052/053/055 | 无端点 | 低-中：评测已有 `scripts/rag-comparison.mjs` 可复用 |
| 第 23.1 交付件 | 0/8 目录 | 低：写文档 + 冻结 OpenAPI + 写 compose |
| FR-012 列表筛选（3→9 项）、`IncidentView` 补 6 字段 | `IncidentController.java:49-59` 只有 status/environment/service | 低：SQL 加 where + DTO 加字段 |
| FR-013 ACK 超时自动升级 | 无 `ack_deadline` 列、无值班表 | 中：加列 + 定时扫描 + 升级链表 |

---

## 4. 两个跨项系统性缺口（建议单列跟踪）

### 4.1 `ticket_outbox` 只写不读 —— FR-028 最终一致链断裂

`TicketService.java:736` 是全仓**唯一**的 `INSERT INTO ticket_outbox`。
对比 `outbox_event` 由 `OutboxDispatcher.java` 消费，**`ticket_outbox` 没有任何 Dispatcher/Worker 读取它**。

后果：`TICKET_CREATED` 事件实际永不投递到 RocketMQ，AC-028-05 的最终一致链路是断的。这个缺口在单库事务下不会暴露（本地事务已保证一致性），**一旦按 PRD 拆微服务就会立刻炸**。

### 4.2 除 SSE 外零业务指标埋点，`/actuator/prometheus` 未开

- 全仓 Micrometer 只有 `DiagnosisEventStream.java:45-52` 四个 SSE 指标；
- `application.properties:13` 只暴露 `health,info`，**连 Prometheus 端点都没开**；
- 告警接入数、去重数、MQ 消费延迟、Tool 失败率、RAG 时延、工单创建数——**全部无埋点**。

后果：FR-033（链路追踪）、FR-034（可靠性与积压告警）、FR-036（运营看板）三个 FR 的"可观测"诉求**共同受阻**。`OutboxDispatcher.backlog()`（`:250-272`）只在 `CapacityStages.enabled() && Boolean.getBoolean("oncall.capacity.outbox-rounds")` 时打日志，**生产环境没有积压指标**——这意味着 PRD 第 24.2 条"RocketMQ 不可用须有积压告警"无法实现。

---

## 5. `docs/REQUIREMENTS-AUDIT.md` 的失效判定（需更正）

该文档为 2026-11-13 口径（顶部有 2026-11-16 P0 补丁），**以下 7 项结论已被源码推翻**，不应再作为进度依据：

| 文档原判定 | 源码实况 | 证据 |
|---|---|---|
| FR-001 缺 Token 撤销/登录失败审计 | 已实现 | `AuthSessions.java:21-23,89,122,155,176` + `V34/V35` |
| FR-002 缺来源 CRUD 管理页 | 已实现（无 POST/DELETE） | `ManagementController.java:72-84` + `ManagementWorkspace.vue` |
| FR-006 未实现管理功能 | 已实现 | `V26` `alert_rule` + `GET/PUT /admin/rules` + `POST /admin/rules/preview` |
| FR-013 缺默认 Owner 路由/手动升级 | 已实现 | `OwnerRouting.java:93-244` + `V30/V31` |
| FR-017 缺独立备注/更正引用 | 已实现（**缺手工建事件仍成立**） | `V28` `incident_note` + `IncidentNotes.java:89-110` |
| FR-026 一次性 `ResponseEntity<String>` 后前端重连 | 已是真 `SseEmitter` 长连接 | `DiagnosisEventStream.java:26-30,81-154` |
| FR-019 缺 TXT/PDF/DOCX | 已支持 4 种格式 | `DocumentTextExtractor.java:38-42,103-181` + `pdfbox:3.0.8` |
| FR-020 缺 Sparse/BM25 | 已有真实 BM25 | `Bm25Index.java:9-13,46,68-84` + `KnowledgeSearch.java:230-247` |
| FR-021 只有 8 条 | 已有 57 + 20 + 36 = 113 条 | `src/test/resources/rag-eval*.json` |
| FR-030/031 缺 MANUAL_OVERRIDE 与行动项 | 均已实现 | `RecoveryOverrideService.java:63-184` + `V40` `postmortem_action_item` |
| FR-036 缺 MTTA/MTTR | 已实现 | `IncidentOperationsController.java:50-108` |

**仍成立的硬缺口**：FR-032 Nacos、Redis、Seata、UI-02/09/10、知识评测 API、DLQ replay API、metrics API、demo scenarios API、多轮重规划、七类规则建模、token 成本台账、MQ Trace Context、`ticket_outbox` 消费端。

---

## 6. 建议的补齐顺序（按"解锁阻塞面"排序）

1. **先做交付件与可观测**（低难度、高杠杆）：冻结 OpenAPI、写 docker-compose、开 `/actuator/prometheus`、补 6 类核心业务指标、把 `OutboxDispatcher.backlog()` 变成常驻指标 + 积压告警。**这一步能同时解锁 G9/G10 与 FR-033/034/036。**
2. **再做功能字段类缺口**（低难度、可并行）：FR-012 九项筛选、`IncidentView` 六字段、FR-010 的 `currentStatus/allowedActions` 409 体、FR-025 的 `HIGH`/`INSUFFICIENT` 置信度、FR-014 通知渠道实体表、FR-035 token 台账。
3. **然后补 UI-02/09/10 三个页面 + 知识评测 API**（中低难度）：后端除通知渠道外端点已在。
4. **`ticket_outbox` 消费端**（中难度、防未来架构债）：现在补成本最低，拆微服务后再补要重做一致性。
5. **最后攻坚 NFR-001/003/004**（高难度）：按第 3 节的三处根因重做接入路径——先做"读体与验签移出事务 + 去掉重复来源行锁"（不改正确性，只缩事务），再评估是否需要 group commit 或分片写入。**这一步不要和其他改动混在一起，它需要独立的容量回归。**
6. **FR-023 多轮重规划 + FR-027 WAITING_APPROVAL**（高难度、可延后）：这两项互为依赖，且 PRD 第 21.4 已给出"先固定安全工具路径再加模型选工具"的降级授权，可以作为 v2 范围。
7. **Nacos/Redis/Seata**（范围决策）：建议按 PRD 第 21.4 第 7 条，只做 Redis（因为 SSE 水平扩展必需），Nacos 与 Seata 明确写入"不实现及原因"，避免 Gate G10 变成永久未完成项。
