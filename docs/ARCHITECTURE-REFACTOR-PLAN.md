# 架构改造路线：从目录式单体到模块化单体

- 日期：2026-11-27（2026-11-30 补充与 ADR-0002 的对应关系）
- 目标形态：[ARCHITECTURE-TARGET.md](ARCHITECTURE-TARGET.md)
- 前置决策：[ADR-0001 架构风格](ADR/0001-architecture-style.md)、[ADR-0002 数据访问技术](ADR/0002-data-access-technology.md)

候选发布按 [长期交付与验收路线](LONG-TERM-DELIVERY.md) 验证业务正确性、容量及恢复。本文各阶段的结构性验收用于跟踪重构进度。

## 0. 这份路线的前提

改造只针对**结构缺陷**（目标文档 §12 的 C 类 4 项）。31 项 FR 的功能缺口（A 类）与范围裁剪（B 类）不在本路线内，可并行推进。

**排序原则**：
1. **先可观测，后性能**——没有指标就无法证明任何性能改造是否达标。13 轮容量报告之所以陷入反复，根因是缺标准化指标。
2. **先防债，后清债**——`ticket_outbox` 断链只有一天工作量，但拖到拆服务之后要重做一致性模型。
3. **先护栏，后搬动**——没有 ArchUnit + SQL 归属测试就搬包，等于把违规也一起搬走，且无法证明减少。
4. **每一步独立可验收、独立可回滚**，不合并成大爆炸式重构。

每个阶段给出：范围、具体动作、验收命令、预计工时、风险与回滚。

---

## 阶段 0：可观测与预算隔离（1 周）

**为什么排第一**：后面三个阶段都需要"改造前后对比"，没有指标就没有对比。同时它是**唯一一个不改变任何业务逻辑**的阶段，风险最低。

### 0.1 开 Prometheus 端点

- `application.properties:13` 从 `health,info` 改为 `health,info,prometheus`。
- `alert-service/pom.xml` 增加 `io.micrometer:micrometer-registry-prometheus`。
- 安全：`SecurityConfiguration` 对 `/actuator/prometheus` 单独放行（仅本机或内网），不得走用户 Bearer 认证。

**验收**：`curl -s localhost:8080/actuator/prometheus | grep oncall_` 有输出。

### 0.2 补 11 类业务指标

按目标文档 §7.1 的表实现。关键实现点：

| 指标 | 埋点位置 | 注意 |
|---|---|---|
| `oncall.ingest.requests` / `.latency` / `.duplicate` | `WebhookController.ingest()` 入口与出口 | 用 `Timer.Sample` 包住整个方法，标签 `source` |
| `oncall.ingest.rejected{reason}` | `ApiErrors` 统一出口 | 从 `BusinessException.code()` 取 reason |
| `oncall.outbox.backlog` / `.age_seconds` | `OutboxDispatcher.backlog()` | **必须从条件打日志改为常驻 Gauge**（现状 `:250-272` 只在 `CapacityStages.enabled() && Boolean.getBoolean("oncall.capacity.outbox-rounds")` 时执行） |
| `oncall.mq.consume.latency` / `.failure` | `MessageConsumer.consume()` | 标签 `reason` 用既有 5 类白名单 |
| `oncall.incident.aggregation.latency` | `IncidentAggregator.consume()` | 已有 `CapacityStages.elapsed("fr008_relation")` 埋点，改为 Micrometer |
| `oncall.diagnosis.first_event.latency` | `DiagnosisEventStream` | 从 session 创建到首个事件发出 |
| `oncall.tool.calls` / `.latency` | `ToolEvidenceService.run()` | 标签 `tool`、`outcome` |
| `oncall.rag.retrieval.latency{strategy}` | `KnowledgeSearch.search()` | 标签 `strategy`（KEYWORD/SPARSE/BM25/DENSE/HYBRID） |
| `oncall.llm.tokens{kind}` / `.cost` | `ChatClient.complete()` 返回处 | 见 0.3 |
| `oncall.incident.list.latency` | `IncidentRepository.list()` | NFR-017 |

**验收**：按 [目标架构 §7.1](ARCHITECTURE-TARGET.md) 核对每个指标族。分别触发接入、聚合、诊断、检索和失败场景，验证指标值随负载变化并可用于定位故障。

### 0.3 模型用量和成本

诊断会话将可用的模型请求用量写入 V57 的 llm_usage；供应商回执缺失时实际成本保持为空。估算按 oncall.analytics.cost 下的模型、供应商、币种和每百万 token 单价。可使用管理员接口 GET /api/v1/analytics/cost?groupBy=session 按会话和模型核对。实际回执与估算分列，指标按币种区分。

### 0.4 连接池与调度器隔离

已将投递任务和后台任务分别放到两个独立调度器。告警投递、RocketMQ 管理、工单 Outbox 和通知使用 `oncall-delivery-`。诊断、知识、向量、恢复、复盘和检索维护使用 `oncall-background-`。两组默认各 2 个线程，可通过 `ONCALL_SCHEDULING_DELIVERY_THREADS`、`ONCALL_SCHEDULING_BACKGROUND_THREADS` 调整。任务周期保持原配置。

生产默认沿用单池。设置 `ONCALL_WORKER_POOL_ENABLED=true` 启用同库双池，默认 Web 最大 14、Worker 最大 6，最小空闲数分别为 5 和 1。使用 `ONCALL_WEB_POOL_MAX`、`ONCALL_WEB_POOL_MIN_IDLE`、`ONCALL_WORKER_POOL_MAX`、`ONCALL_WORKER_POOL_MIN_IDLE` 按实例调整。Flyway 默认走 Web 池，因此 Web 最大连接数至少为 2。设置 Flyway 专用连接参数或初始化 SQL 时，迁移使用独立非池化连接。应用两池共享 JDBC 连接参数和 Hikari 连接初始化配置。

同一个事务管理器使用路由数据源。调度任务、RocketMQ 消费、Outbox 批量发送线程和诊断续租线程在事务开始前选择 Worker 池。HTTP 和 SSE 默认使用 Web 池，嵌套调用保持原事务连接。

`WorkerSchedulersTest` 验证后台池占满时投递线程仍可执行。`WorkerDataSourceFlowTest` 在 H2 和隔离 MySQL 8.0.12 均通过 3 项，覆盖 Flyway 走 Web 池、双向连接耗尽隔离、嵌套事务连接及回滚。生产启用前按实际负载验证 Hikari 等待指标、MySQL 连接预算和端到端时延。

### 0.5 阶段 0 的风险

| 风险 | 缓解 |
|---|---|
| 双 DataSource 导致事务管理器歧义 | 显式将路由数据源设为主数据源，事务管理器及 JdbcTemplate 统一通过该入口。Flyway 默认使用 Web 物理池，有迁移专用配置时使用独立连接。事务开始后禁止切换连接范围。 |
| 指标标签基数爆炸 | 严格限制标签集合（`source`、`tool`、`strategy`、`outcome` 均为低基数枚举）；`incidentId` 绝不作为标签 |
| 埋点影响 P95 | 全部用 Micrometer 的 `Timer.Sample` / `Counter.builder` 缓存实例，不在热路径上 `String.format` |

**回滚**：先恢复旧包或关闭新增功能，保留已写入的成本台账。发布前在迁移后的 schema 上验证旧包可启动且关键读写通过。

---

## 阶段 1：补断链与护栏（1.5 周）

**为什么排第二**：`ticket_outbox` 是唯一"现在约一天、将来要重做"的债；护栏是后面两个阶段的安全网。

### 1.1 工单 Outbox 发布

已接入独立工单发布路径。V52 在原表增加认领、状态和重试字段，事务内保留工单、关联、审批执行与事件记录的一致性。

方案对照：

| 方案 | 动作 | 优点 | 缺点 |
|---|---|---|---|
| A 并入 `outbox_event` | 保留事件 ID、实际类型及关联字段，补发布和消费的类型路由。现有 Dispatcher 固定构造告警消息，改造后才可承接工单事件 | 复用认领、退避、DLQ、重放 | 需要一次数据迁移并回归既有告警链路 |
| **B（本次实现）** 保留工单账本 | 由 `TicketOutboxDispatcher` 独立认领，复用 RocketMQ Producer，发往工单 Topic | 保留原事件 ID、数据库外键和告警发送链路 | 维护工单账本的重试与租约 |

Broker 确认后按认领令牌更新已发布状态。管理员可查看及重放发布 DLQ。运行配置和历史待发行为见 [工单文档](APPROVALS-TICKETS.md)。

**验收**：创建和更新均可在账本和 MQ 按同一事件 ID、原类型和关联 ID 追踪。重放同一事件不重复产生工单副作用或通知。对账覆盖切换前在途记录与回退后的待发、已发状态。

### 1.2 MQ 请求关联

首次有效告警接入把请求关联 ID 写入 Outbox 和告警消息信封，聚合按账本登记值恢复日志上下文，并传给通知任务。V55 允许历史行和旧信封省略该字段。隔离联调时可将 io.oncall.alert 的日志级别设为 DEBUG，沿同一请求 ID 核查接入、发布、聚合和通知。

### 1.3 模块依赖护栏

`ArchitectureTest` 通过 ArchUnit 扫描产品编译产物。按目标模块划分检查禁止依赖、跨模块访问 `internal`、Controller 到 Spring JDBC 的依赖，以及参与模块循环的依赖边。过渡期的类和包划分在 `java-module-overrides.txt` 登记，其余类按一级包名归属。未知模块会导致测试失败。

初始基线包含 4 项 Controller JDBC 依赖和 18 条参与循环的模块依赖边。基线按实际违规精确比对。修改依赖后，新增违规需要修复，已经消除的基线条目同步删除。

### 1.4 SQL 写入归属护栏

`SqlOwnershipTest` 对照 Flyway 的 70 张现有表检查 `table-ownership.txt`，用 JDK 语法树读取 Java 中的 SQL 字符串和静态拼接，并按源类、方法、操作、表和出现次数核对跨模块写入。初始基线包含 43 个写入点。静态检查覆盖直接写入语句，查询、运行时生成的 SQL 和其他数据访问技术另行评审。

两个护栏都在 Maven 的测试阶段运行。可用以下命令单独验收。

~~~powershell
mvn -pl alert-service -am '-Dtest=ArchitectureTest,SqlOwnershipTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
~~~

### 1.5 阶段 1 的风险

| 风险 | 缓解 |
|---|---|
| `ticket_outbox` 迁移丢事件或重复投递 | 保留旧表，按稳定事件 ID、类型和状态对账。切换前核对在途记录及发布责任，发布前验证旧版本兼容与回退后的补发和幂等。 |
| ArchUnit 冻结基线被误更新 | 冻结文件进 git，CI 里加 `git diff --exit-code` 检查基线文件是否被意外修改 |

---

## 阶段 2：模块收口（4 周，可拆成 4 个独立 PR）

这是工作量最大但**收益最直接**的阶段。核心动作是"把表的所有权落到唯一写入方"。

本轮已收口工单创建时的 Incident 确认，以及恢复验证、正常关闭和人工例外关闭中的工单与 Incident 写入。相关写入口要求调用方已有同库事务，资格校验仍由恢复流程负责。工单历史、活动占位、事件状态、Outbox 和审批继续按同一事务提交。静态跨模块写入基线由 43 处减至 32 处。

本轮继续清理 32 处静态跨模块写入。消息、告警来源、策略审计、通知、知识库回灌、诊断进度和工单幂等记录均经所属模块入口处理。涉及同库原子性的业务写入继续使用原事务。

类型化查询已覆盖工单、知识文档、复盘和恢复验证的核心读取。工单、通知和复盘模块分别由一个 JDBC 模板持有者执行自有 SQL。SqlDialect 集中 MySQL 锁与时钟、索引提示和分页片段。SQL 门禁检查动态表名以及已列出的方言片段。其余模块按阶段 2 继续收口。

### 2.1 收口顺序（按依赖倒序，从叶子开始）

每完成一个模块，从 SQL 归属基线里删掉对应违规条目，`SqlOwnershipTest` 仍须通过。

| 序 | 模块 | 收口动作 | 消除违规数 | 工时 |
|---|---|---|---|---|
| 1 | `security` | 把 `managed_user` 的写入从 `ManagementService`（3 处）统一到 `security.internal.SecurityRepository`；`AuthSessions`/`ManagedIdentity` 本就属 security，只需归位不改逻辑 | 3 | 1 天 |
| 2 | `incident` | 定义 `IncidentCommands`（`acknowledge`/`startInvestigation`/`mitigate`/`resolve`/`close`/`reopen`/`forceClose`/`assign`/`escalate`/`changeSeverity`），把 6 个类 11 处写语句收进 1 个写入口；消除 `AggregationLocks`(2)、`RecoveryClosureService`(2)、`RecoveryOverrideService`(2)、`AutomaticRelations`(1)、`TicketService`(1) 共 8 处跨模块写 | 8 | 4 天 |
| 3 | `knowledge` | `PostmortemService`(8)/`PostmortemPublishWorker`(2) 对 `kb_*` 的 10 处写入改为发 `PostmortemPublished` 事件，由 `knowledge` 侧消费 | 10 | 4 天 |
| 4 | `tickets` | `RecoveryClosureService`(3)/`RecoveryOverrideService`(3)/`RecoveryService`(1) 对 `work_order`/`active_work_order`/`work_order_history` 的 7 处写入改为调 `tickets.api.WorkOrderCommands` | 7 | 3 天 |
| 5 | `messaging` | `OutboxDispatcher`(5)/`ReliabilityActions`(1) 对 `outbox_event` 的写入收进 `messaging.api.Outbox`；`AlertIngestion`(1) 改为调该 api 而非直接 INSERT | 7 | 2 天 |
| 6 | `ingest` | `IncidentAggregator`(2) 对 `alert_signal` 的写入改调 `ingest.api`；`ManagementService`(2)/`ManagedIdentity`(1) 对 `alert_source` 的写入改调 `ingest.api.SourceRegistry` | 5 | 3 天 |
| 7 | `notification` | `OwnerRouting`(1) 对 `notification_task` 改为调 `notification.api`；`NotificationPolicy`(1) 归位到 notification 模块 | 2 | 1 天 |
| 8 | `diagnosis` | `ToolEvidenceService`(1) 对 `diagnosis_event` 的写入改调 `diagnosis.api` | 1 | 1 天 |

**合计消除 43 处，工时约 19 人日；加上联调与回归，约 4 周（1 人）或 2 周（2 人并行，注意 2↔4、3 与 6 有依赖）。**

注：`recovery`、`tools`、`postmortem`、`policy` 作为写入方出现，但它们的表没有跨模块写违规，因此不在收口表里单列——它们的违规已计入上表被写的模块。

### 2.2 每个模块收口的统一手法

以 `incident` 为例：

1. 在 `incident/api` 定义命令接口与 DTO，签名带 `expectedVersion` 与 `reason`。
2. 在 `incident/internal` 实现：唯一一处 `UPDATE incident`，内嵌乐观锁、Timeline 写入、事件发布。
3. 改造调用方：把 `jdbc.update("UPDATE incident ...")` 换成 `incidentCommands.xxx(...)`。
4. 保留需要原子提交的同库事务，使用模块 API 协调。工单创建、关联、审批执行写入须通过故障注入验证整体回滚。
5. 允许最终一致的提交后副作用使用事务性 Outbox。为每个消费者定义幂等键、重试和失败后的人工恢复方式。
6. 从基线删除对应条目，跑 `SqlOwnershipTest`。

### 2.3 按场景确认事务与依赖

按实际写入和失败语义评审以下协作。

| 类 | 现状 | 目标 |
|---|---|---|
| `MaintenanceSilences` | 写静默及审计，读取告警信号 | 明确静默状态和补发判定的可见性与一致性 |
| `OwnerRouting` | 涉及归属更新、路由记录和升级通知 | 保留必须同事务的归属及审计写入，通知交付遵循 Outbox 与幂等规则 |
| `NotificationTasks` | 读取 Incident，写通知任务 | 保持任务幂等和需保留的事务语义，明确事件快照与实时回查各自用途 |
| `VectorIndexService` | 写知识索引相关表 | 定义复盘读取索引进度的契约，验证撤回、失败及重试行为 |

### 2.4 阶段 2 的风险

| 风险 | 缓解 |
|---|---|
| 收口后性能下降（多一层调用） | 同进程同库的方法调用开销可忽略；真正的风险是**多一次查询**——收口时把调用方已查到的数据作为参数传入，避免重复查询 |
| 最终一致引入新故障模式 | 每个事件消费都必须幂等（复用 `processed_event` 模式）；每个事件都要有"未消费"的可见性（`outbox` 运维接口） |
| 事务拆开后出现"半成功" | 明确每个拆点的语义：要么本模块先提交再发事件（可能事件丢失，靠 outbox 兜底），要么事件在事务内写入（推荐，即事务性 Outbox） |

---

## 阶段 3：状态机收敛（1.5 周）

### 3.1 动作

1. 按目标文档 §5 建 6 个枚举（放各模块 `api` 包，因为状态要被其他模块读）。
2. 每个模块建 1 张转换表 + 1 个 `assertTransition(from, to)` 校验入口。
3. 替换 240 处字面量：先替换写入侧（`UPDATE ... SET status=?` 的实参），再替换判断侧（`if ("CLOSED".equals(...))`）。
4. 顺带补齐 PRD 第 7 章缺失的状态与约束：
   - Diagnosis 补 `RUNNING`、`WAITING_APPROVAL`（FR-027 P1 的 Graph 原生审批中断依赖它）。
   - Document 补 `EMBEDDING`/`INDEXING`/`READY`/`DELETING`（现状断在 `CHUNKED`，FR-019 AC-019-01～05 不达标）。
   - Incident 补 `forceClose` 与 `ACKNOWLEDGED→OPEN`（取消认领），并在 409 响应体加 `currentStatus`/`allowedActions`（AC-010-01 明确要求）。

### 3.2 验收

- `SqlOwnershipTest` 同款的状态字面量测试：基线从 240 递减到 0。
- 每个状态机有一个参数化测试覆盖转换表的全部合法与非法组合。

2026-12-07 工作树复核结果见 [目标架构 §13 验收表](ARCHITECTURE-TARGET.md#当前验收进度)。已验证诊断审批节点、Incident 取消认领及向量清理状态。保留现有诊断阶段与文档解析契约，从各自持久化状态继续增量迁移。诊断会话、文档与向量索引转换矩阵和 Incident 独立强制关闭已有聚焦实测。后续切片已覆盖 Incident、通知和两条 Outbox 路径。全仓剩余字面量和转换矩阵继续收口。

诊断框架复核沿用本路线的模块化单体选择。现有 Graph 已满足 FR-027 人工中断和恢复行为。Spring AI Alibaba Graph 构件 `1.1.2.0` 和 `1.1.2.4-security-fix` 在两处本地 Maven 缓存均缺失，离线 `dependency:get` 失败。若后续单独验证框架接入，需确认构件可获取，并通过审批、检查点同事务回滚及跨 JVM 恢复验证。

### 3.3 风险

| 风险 | 缓解 |
|---|---|
| 枚举与数据库 VARCHAR 不一致 | 迁移里加 `CHECK` 约束或保留应用层校验；`mysql/` 迁移目录已有强约束风格，沿用 |
| 状态集合变更影响既有数据 | 先 `SELECT DISTINCT status` 核对实际取值，再定义枚举；发现"表里有但代码里没有"的值需单独处理 |

---

## 阶段 4：可选的拆分（仅在前置条件满足后）

**这不是必须做的**。ADR-0001 的立场是"先补边界，拆不拆部署单元是后续可选步骤"。前置条件：

1. 阶段 0-3 全部完成，`SqlOwnershipTest` 基线为空，ArchUnit 无冻结。
2. 以实测资源上限、持续争抢或已确认的故障隔离要求证明现有部署需要独立扩缩容，按长期路线分别验证单实例容量和跨实例续流。
3. 有独立部署与链路追踪能力（阶段 1.2 的 traceId 已具备）。

满足后可拆的优先级：

| 序 | 拆什么 | 理由 | 代价 |
|---|---|---|---|
| 1 | `diagnosis` + `tools` + `llm` 作为诊断执行器 | CPU/IO 混合、需独立扩容和失败隔离 | 验证诊断进度与 SSE 跨实例续流，按 ADR-0001 §4 评审广播方式 |
| 2 | `knowledge` + `vector` 作为"检索服务" | 向量检索资源特征独立 | 需处理 `PostmortemPublished` 跨服务事件 |
| 3 | 其余保持单体 | 无独立扩容需求 | — |

**明确不拆**：`incident`（全项目最热的共享聚合，拆出去会把 7 个包的调用变成 7 个远程调用）。

---

## 总体时间与优先级

| 阶段 | 工时（1 人） | 解决什么 | 是否阻塞 FR 补齐 |
|---|---|---|---|
| 0 可观测与预算隔离 | 1 周 | C4 部分 + FR-035 成本台账 + 为后续提供度量 | 不阻塞 |
| 1 断链与护栏 | 1.5 周 | C4 断链 + C1/C2 的执行机制 | 不阻塞 |
| 2 模块收口 | 4 周 | C1 全部 43 处 + C2 循环消除 + 数据访问规则（ADR-0002 §3.1） | 不阻塞（但收口后补 A 类更快） |
| 3 状态机收敛 | 1.5 周 | C3 全部 240 处 + 顺带补 3 个 PRD 状态缺口 | 不阻塞 |
| 4 可选拆分 | 视需求 | 扩容能力 | — |

**合计 8 周（1 人）完成阶段 0-3**，达成目标文档 §13 的 9 条完成判据中的 1-7、9 条。

### 与 ADR-0002（数据访问技术）的对应

阶段 2 的模块收口同时就是 ADR-0002 的落地过程，两者不是两件事：

| ADR-0002 要求 | 在哪个阶段完成 |
|---|---|
| 每模块 1 个 `JdbcTemplate` 持有者 | 阶段 2（随收口自然达成） |
| `internal` 包外零裸 `Map<String,Object>`（79 处 → 0） | 阶段 2（每个模块收口时把该模块的 Map 改 record，约 2 周体力活，已计入 4 周） |
| 命名参数替代位置参数 | 阶段 2（重写该模块 SQL 时顺手改） |
| 消除表名拼接（1 处） | 阶段 2（`TicketService.row()` 拆为两个固定方法） |
| 方言函数收敛到 `SqlDialect` | 阶段 2 结束后单独 0.5 周（24 处，机械替换） |
| 批量写规范 | Code Review 约定，无需专门阶段 |

**因此不需要为数据访问技术单开一个改造阶段**——ADR-0002 的结论是"不换技术、只加纪律"，纪律恰好可以搭阶段 2 的顺风车。这也是选择"保留 JdbcTemplate"的实际收益之一：如果是换 ORM，就必须单开一个 4-6 周的全量重写阶段，且与阶段 2 的收口互斥（收口后的代码会被重写一遍）。

### 与 FR 补齐的关系

架构改造**不占用** FR 补齐的关键路径。建议并行：

- 1 人做阶段 0-3（架构）。
- 1 人做 A 类 FR 缺口（按 [PRD 完成度报告](PRD-COMPLETION-REPORT.md) 第 6 节的顺序：交付件 → 可观测 → 字段/筛选/页面）。
- 两条线在阶段 2 的模块收口处汇合：收口后的模块结构会让 A 类补齐更快（新增字段只需改一个模块的 DTO 与一处 SQL）。

### 不建议做的事（重申 ADR-0001、ADR-0002）

| 事项 | 投入 | 为什么不建议 |
|---|---|---|
| 全量微服务化 | 3 个月 | FR 完成度一项都不提升，新增分布式事务与部署复杂度 |
| 引入 Nacos | 2 周 | 单实例无收益；PRD 点名的 8 个配置键缺失是硬编码问题，不是配置中心能解决 |
| 引入 Seata | 3 周 | 单库单数据源，`TicketService.executeTransaction()` 已功能等价 |
| 重写诊断引擎为 Spring AI Alibaba Graph | 1 个月 | 收益仅 FR-023 一项；且 FR-023 的"多轮重规划"可以在现有 `DiagnosisGraphService` 上加一轮 PLAN 重入实现，无需换框架 |
| 换 JPA/Hibernate | 4-6 周 | 与 75 处 `FOR UPDATE`、44 处 `TransactionTemplate` 的显式锁模型冲突；且需重写 475 处 SQL，与阶段 2 的收口互斥（收口后代码会被再重写一遍）。详见 [ADR-0002](ADR/0002-data-access-technology.md) |
| 换 MyBatis / jOOQ | 3-5 周 | 收益集中在 2 处动态 SQL 拼接点，成本是全域重写。动态 SQL 问题用 §8.4 的规则约束即可 |

**最后一条值得展开**：FR-023 的缺口不是"框架不够强"，而是 `DiagnosisWorker.collectAdaptive()` 的 PLAN 节点只在 `!graph.completed(id,"PLAN")` 时执行一次，之后从 checkpoint 读回固定 plan 顺序执行（`:384-403`）。补法是：在 `CHECK_EVIDENCE` 之后增加一个 `REPLAN` 分支——若证据不足且预算未耗尽，则允许再调一次 `gateway.plan()` 并把新 plan 追加到 `plan_json`。这需要 `diagnosis_graph_checkpoint` 支持多版本 plan（加 `plan_version` 列），但**不需要换框架**。属阶段 3 之后的独立小项，约 1 周。
