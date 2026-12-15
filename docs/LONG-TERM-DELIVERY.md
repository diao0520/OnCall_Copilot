# 长期交付与验收路线

更新于 2026-11-30。适用于 PRD V2.0（内部需求文档，未随仓库发布）、[项目路线图](ROADMAP.md)和[架构改造](ARCHITECTURE-REFACTOR-PLAN.md)涉及的后续交付。以下是拟执行的验收基线。具体责任人、试点负载、生产可用性及恢复目标由项目负责人会同业务、测试和 SRE 确认后记入候选发布的验收记录。

## 1. 交付阶段

| 阶段 | 准入条件 | 责任角色 | 当前证据与边界 |
| --- | --- | --- | --- |
| 本地演示 | 在干净环境按文档启动，能重放固定样例，验收告警到 Incident、诊断、人工审批、工单、恢复和复盘闭环。说明模拟依赖、隔离方式和清理步骤。 | 开发、测试 | [本地验收归档](verification/local-release-acceptance.json)和[隔离 Prometheus 验收](verification/isolated-mysql-monitoring-acceptance.json)只适用于各自版本和环境。仍需用当前候选版本补验干净环境启动。 |
| 业务试点 | 指定服务、环境、用户、通知渠道及流量上限。完成适用的 G1–G10，验证业务监控和授权数据，演练暂停接入、停止放量、通知兜底及回退。发布前记录任何试点例外、期限和退出条件。 | 项目负责人、业务负责人、测试、SRE、安全 | 待候选版本验证。隔离演示的恢复结果不能替代试点业务实测。 |
| 生产运行 | 冻结候选产物和接口契约，按批准的流量与拓扑达成适用的 Gate、NFR 和运行目标。容量、故障恢复、数据治理、模型变更及值班交接都有签核记录。 | 项目负责人、业务负责人、SRE、测试、安全 | 待确认生产范围、拓扑及目标，待用候选版本验证。 |

试点流量超过批准上限、发生越权、关键数据对账异常、持续积压或恢复演练失败时，由值班负责人按验收记录里的阈值暂停放量，启用约定的退回路径，处置并复核后再恢复。越权、未审批高风险写操作、工单原子性和关键状态数据正确性属于硬约束。

## 2. 架构范围和扩展条件

- [ADR-0001](ADR/0001-architecture-style.md) 和 [ADR-0002](ADR/0002-data-access-technology.md) 当前为 `Proposed`。以模块化单体、单库本地事务和 JdbcTemplate 为拟议方向。Gateway、Nacos、Seata 的长期交付范围由产品与架构评审确认。
- 每项范围变更登记受影响的 PRD 条款、FR、NFR 或 Gate、替代机制、故障语义、验收证据、批准人和复核条件。工单方案必须保留 FR-028 的回滚、无孤儿工单及幂等约束，通知等提交后副作用通过 Outbox 投递。
- 先测单实例 SSE 容量、连接重建和资源开销。需要多实例时，再验证连接跨实例迁移、事件序号及回放、权限撤销、实例退出和广播不可用时的行为。以单实例瓶颈或已批准的可用性要求作为评估 Redis 等广播方案的依据。
- 独立扩缩容、模块持续争抢资源或必须隔离故障域时，再评估拆分部署。评审记录应包含观测窗口、实测资源瓶颈、预计收益、跨进程失败语义及迁移回退代价。

## 3. 版本验收矩阵

对每个候选版本保留下表对应的证据。发布记录至少包含 Git 提交、后端和前端产物摘要、迁移版本、依赖版本、拓扑、环境类型、数据及负载规模、参数、命令、时间窗口、通过条件、实测结果、证据路径、执行人和复核人。状态用「待测」「通过」「未通过」或「不适用」。范围例外附批准记录，历史结果按原版本引用。

| PRD Gate | 最小验收证据 | 责任角色 |
| --- | --- | --- |
| G1 接入可靠 | 正常、异常、重放回执及数据库、Outbox 对账。每个 202 对应可恢复记录。 | 后端、测试 |
| G2 告警降噪 | 1,000 次重复和 50 个实例样本，核对 Incident、关联及副作用数量。 | 后端、测试 |
| G3 状态与审计 | 合法、非法和并发状态迁移，包含版本冲突和 Timeline 对账。 | 后端、测试 |
| G4 知识可追溯 | 知识版本、真实 Chunk 引用和授权过滤，包含撤回后新查询和旧会话回放。 | 知识库、测试、安全 |
| G5 Agent 安全 | 只读边界、SSRF 防护、提示注入、步数及超时预算、无证据降级。 | 诊断、测试、安全 |
| G6 SSE 可用 | 经目标代理验证业务事件、终态、断连重放和状态同步。并发容量另按 NFR-007 验证。 | 前后端、测试、SRE |
| G7 工单一致性 | 人工审批、重复执行、创建和关联故障注入，全量核对回滚和孤儿工单。按批准的事务方案验收。 | 工单、测试 |
| G8 故障闭环 | 使用目标环境获准的业务监控，验证失败到通过、证据不足、关闭约束、复盘审核和回灌追踪。 | 业务负责人、测试 |
| G9 运维质量 | Outbox、DLQ、Trace 和结构化日志能定位故障、追踪受影响业务并完成有审计的重放。 | 后端、SRE |
| G10 交付完整 | 干净环境依 README、冻结的 OpenAPI、自动化脚本和真实报告复现适用链路。当前 [Compose](../compose.yaml) 覆盖 MySQL，其他依赖按候选版本提供可复现入口。 | 开发、测试、SRE |

### 性能与可靠性验收

| PRD 指标 | 目标及测量范围 |
| --- | --- |
| NFR-001–004 | Webhook 到持久化并返回 202 的 P95 <300 ms。去重判断 P95 <100 ms。持续接入 ≥500 HTTP req/s。有效告警到 Incident 创建或关联 P95 <2 s，包含 MQ 等待。 |
| NFR-005–007 | RAG 检索 P95 <800 ms，不含外部 LLM。诊断到首个非心跳业务 SSE 事件 <3 s。≥500 路同时在线并维持心跳，单独记录并行真实诊断负载。 |
| NFR-008–010 | MQ 消费成功率 ≥99.9%，分母为窗口内应处理消息，报告注明重试及排空口径。记录受测重放的重复副作用和故障演练中的关键状态丢失，二者目标均为 0。 |
| NFR-011–016 | 记录 Agent 默认最多 8 步、单 Tool 5–10 s 超时预算、查询范围 ≤30 min。复盘审核到入库可追踪。越权和未审批高风险写操作成功样本均为 0。 |
| NFR-017–020 | 授权用户首次加载 20 条/页的 Incident 列表 P95 <1.5 s。索引故障后可追踪并重试。100% 关键状态事件带业务 ID。关键错误返回 code 和 requestId。 |

复测先跑基线和低档负载，再逐级增加。每档事先约定预热、稳态和排空窗口，分别记录发出请求数、HTTP 202、有效唯一事件、聚合提交、积压增长趋势、最老事件年龄及失败分母。只有当前档达到门槛才进入下一档。试点上限和偏离 PRD 的部分单独记录。历史上 [第十三轮](verification/capacity-round13-readiness.md)在 100 req/s 稳态下仍有积压，未进入 250/500 档。[SSE 隔离验证](verification/capacity-sse-r2.md)覆盖 64 路，500 路容量待验证。

## 4. 发布、回退与灾备

1. **发布前**由 SRE 和业务负责人确认服务可用性目标、测量窗口、RTO、RPO、故障域、备份保留范围及各依赖恢复责任。覆盖 MySQL、RocketMQ、Milvus、文件存储，以及实际启用的 Redis、监控、模型和通知依赖。记录依赖故障时的降级和人工处置入口。
2. **数据库变更**需要用当前数据快照验证旧包与新 schema 的兼容窗口、迁移时长和回退路径。先回退应用或关闭功能，保留已写数据。存在不可逆变更时，发布前给出前向修复、恢复点和演练结果。
3. **Outbox 切换**需要按稳定事件 ID、事件类型和投递状态对账。覆盖 `TICKET_CREATED`、`TICKET_UPDATED`、切换前在途记录、重复投递及回退到旧版本。确认单一发布责任后切换，验收消息可达、消费幂等及无重复通知。
4. **恢复演练**在隔离环境核验所用备份可以恢复及可达到的 RTO/RPO。先恢复权威数据和版本关系，核对 Outbox 与 MQ，再在关闭实际通知的条件下重放。MySQL 与 Milvus 或文件存储恢复点不一致时，核验文档权限、撤回状态及索引重建，完成对账后恢复流量。
5. **上线交接**保存告警阈值、值班和升级联系人、操作权限、停止放量步骤、恢复命令、恢复点与验证证据。生产首发及拓扑或备份策略变化后重做相关演练，常规演练频率记入运行计划。

### 2026-12-07 本地候选验证

- MSI PowerShell 7、JDK 21.0.12 下执行 `mvn -B -o verify`，605 项通过、17 项跳过。Flyway V60 在隔离 H2 中应用，ArchitectureTest、SqlOwnershipTest、消息回滚与重放、诊断审批和向量撤回回归均有覆盖。
- Node 22.23.2 下执行 `npm.cmd run lint`、`npm.cmd run build`、`npm.cmd test`、`npm.cmd run e2e`，111 项单测、60 项 Edge 用例通过。新增审批深链接用例使用模拟 API。
- `node scripts/smoke.mjs --stress --metrics` 在独立 H2 文件数据库上执行，1,000 次重复投递、50 个实例聚合、Prometheus HTTP 抓取、Edge 认领、应用重启后持久化通过。属于 G2、G3、G9、G10 的本地证据。
- `node scripts/diagnosis-approval-restart-smoke.mjs` 使用两次独立 JVM 启动和回环模型契约服务，核验 Graph 保留检查点、独立批准、SSE 恢复和唯一工单。属于 G3、G7 的本地证据。

- 隔离 MySQL 8.0.12 的 `mvn -B -o -Doncall.build.directory=.build-architecture-mysql-current -Dtest=MySqlReliabilityTest,MySqlOutboxReliabilityTest -Dsurefire.failIfNoSpecifiedTests=false test` 共 13 项通过。两个临时 schema 均应用 56 条迁移至 V60，验证 InnoDB、注释、并发分组锁、回滚、Outbox 失败注入及重放。证据为 `.local/architecture-mysql-b44a57f4-365b-4dba-82c0-cb3be635cf99/maven.log`。
- `ONCALL_REAL_MODEL_TEST=true` 下以 `mvn -B -o -Doncall.build.directory=.build-architecture-real-model -Dtest=LocalModelsRealTest,DiagnosisToolPlanRealTest,DiagnosisToolsFlowTest -Dsurefire.failIfNoSpecifiedTests=false test` 验证本地 Ollama 的模型与 Embedding，25 项通过。证据为 `.local/architecture-real-model-verify.log`。

### V61 候选产物复验

- Windows PowerShell 7、JDK 21.0.12 下执行 `mvn -B -o verify`，721 项通过、17 项默认跳过。日志见 `.local/architecture-state-v61-verify.log`。
- 隔离 MySQL 8.0.12 的两个临时 schema 各应用 57 条迁移至 V61，13 项可靠性测试通过。日志见 `.local/architecture-force-close-mysql-c94e47b5-edcc-4909-bbdc-072498e5da8b/maven.log`。
- Node 22.23.2 上复跑 `node scripts/smoke.mjs --stress --metrics` 与 `node scripts/diagnosis-approval-restart-smoke.mjs`，通过签名接入、聚合、Prometheus、Edge 认领、审批跨 JVM 恢复和幂等工单。使用隔离 H2，审批烟测使用回环模型契约。日志见 `.local/architecture-state-v61-smoke.log` 和 `.local/architecture-state-v61-restart.log`。

### 状态与数据访问补充验证

- `mvn -B -o -Doncall.build.directory=target/incident-states -Dtest=IncidentTransitionMatrixTest,AlertFlowTest,RecoveryFlowTest,RecurrenceFlowTest,ArchitectureTest,SqlOwnershipTest -Dsurefire.failIfNoSpecifiedTests=false test`，93 项通过，日志 `.local/architecture-incident-states.log`。
- `mvn -B -o -Doncall.build.directory=target/notification-states -Dtest=NotificationStatusTest,NotificationFlowTest,DependencySuppressionFlowTest,MaintenanceSilenceFlowTest,ArchitectureTest,SqlOwnershipTest -Dsurefire.failIfNoSpecifiedTests=false test`，38 项通过，日志 `.local/architecture-notification-states.log`。
- `mvn -B -o -Doncall.build.directory=target/outbox-states -Dtest=OutboxStatusTest,OutboxMetricsTest,MessagingFlowTest,TicketFlowTest,TicketOutboxMigrationTest,ArchitectureTest,SqlOwnershipTest -Dsurefire.failIfNoSpecifiedTests=false test`，84 项通过，日志 `.local/architecture-outbox-states.log`。隔离 MySQL 8.0.12 的 Outbox 专项 6 项通过，覆盖并发认领、失败注入、租约替换和重放。
- `mvn -B -o -Doncall.build.directory=.build-architecture-analytics-named -Dtest=CostLedgerFlowTest,RecoveryFlowTest,ArchitectureTest,SqlOwnershipTest -Dsurefire.failIfNoSpecifiedTests=false test`，56 项通过，日志 `.local/architecture-analytics-named-test.log`。
- `mvn -B -o -Doncall.build.directory=.build-architecture-tools-named -Dtest=DiagnosisToolsFlowTest,ToolCoreTest,ToolSelectionTest,NotificationFlowTest,MaintenanceSilenceFlowTest,ArchitectureTest,SqlOwnershipTest -Dsurefire.failIfNoSpecifiedTests=false test`，59 项通过、1 项默认跳过，日志 `.local/architecture-tools-named-test.log`。
- 整合工作树在隔离 MySQL 8.0.12 上复跑 `mvn -B -o -Doncall.build.directory=target/integrated-mysql-states -Dtest=MySqlReliabilityTest,MySqlOutboxReliabilityTest -Dsurefire.failIfNoSpecifiedTests=false test`，13 项通过，日志 `.local/architecture-integrated-mysql-3c8d583a-b3a6-4474-9d1e-cc68c8226713/maven.log`。

- 当前整合候选在 JDK 21 下运行 `mvn -B -o verify`，769 项通过、17 项默认跳过，日志 `.local/architecture-states-metrics-verify.log`。Node 22 下复跑 `node scripts/smoke.mjs --stress --metrics` 和 `node scripts/diagnosis-approval-restart-smoke.mjs` 均通过。回环模型契约的 42 个输入 token、21 个输出 token 与 USD 估算值均可从 Prometheus 样本复核。采样范围为隔离 H2，证据见 `.local/architecture-states-metrics-ingest.log` 及 `.local/graph-approval-restart-dSzgRM/evidence.json`。

### 候选版外部环境待补证据

| 验收项 | 尚需提供的条件和证据 |
| --- | --- |
| 真实计费 | 目标模型、计费账号、供应商用量及账单回执、价格及币种版本、按会话与模型的对账记录。 |
| 目标拓扑与容量 | 目标部署和资源配额、MQ、MySQL、Milvus、监控抓取及业务样本。记录 500 req/s、500 SSE 与故障注入的压测窗口、采样、延迟分位数、积压和失败分母。 |
| 升级与回退 | 旧版和候选版、隔离发布窗口、在途消息和故障注入，保留按事件 ID 的 Outbox、MQ 和业务副作用对账。 |
| 灾备 | SRE 确认的 RTO/RPO、可用备份、隔离恢复环境、密钥及依赖恢复权限，记录恢复耗时、数据差异、补偿和回放结果。 |
| 业务与架构签收 | 业务样本、目标角色账号、值班与回退负责人，记录 G4–G8 目标验证和 ADR 范围签署。 |

## 5. 真实数据与模型变更

- 业务负责人和安全负责人在接入真实数据前确认告警原始载荷、诊断证据、知识原文及索引、审计记录的分级、可见范围、脱敏、保留期和删除责任。删除与撤回需覆盖检索索引、缓存或导出副本，恢复备份后重放应继续生效的撤回或删除记录。
- 模型、Prompt、Embedding 或检索策略变更时，固定记录版本、数据集和配置摘要，运行确定性验证、权限和注入回归、无证据弃答与引用校验。人工复核引用是否支持结论，并记录时延、成本、失败样本和回退版本。试点真实样本需经业务授权和脱敏。 [诊断评测](DIAGNOSIS-EVALUATION.md) · [RAG 评测](RAG-EVALUATION.md)
