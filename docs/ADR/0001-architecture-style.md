# ADR-0001：采用模块化单体，不拆微服务、不引入 Nacos / Seata / Gateway

- 状态：已提议（Proposed）
- 日期：2026-11-27
- 决策者：项目负责人
- 相关文档：[目标架构](../ARCHITECTURE-TARGET.md)、[改造路线](../ARCHITECTURE-REFACTOR-PLAN.md)、[PRD 完成度报告](../PRD-COMPLETION-REPORT.md)、[ADR-0002 数据访问技术](0002-data-access-technology.md)

## 1. 背景

项目当前形态是"Maven 两个模块 + 一个 Spring Boot 进程 + 一个 MySQL 库"。PRD V2.0 第 21.2 节的八周计划里出现了 Gateway、Nacos、Seata、独立 Ticket 服务等组件；`docs/ROADMAP.md` 第 7 行、`docs/ARCHITECTURE.md` 第 3 行（本次修正前）也把"Gateway/Nacos、服务拆分"列为后续工作。

这带来一个持续的模糊：**这些组件没做，是"欠债"还是"决策"？** 如果不写清楚，每次对照 PRD 都会被记为"架构组件完成度 0%"，改造方向也会被误导向"补组件"而不是"补边界"。

本 ADR 回答一个问题：为了在项目完成时架构是健全的，是否需要把这些分布式组件补上。

## 2. 现状的实测证据

以下数据来自对 `alert-service/src/main/java`（125 文件 / 16746 行）与 70 个 Flyway 迁移的静态扫描，可复现。

### 2.1 真正的问题是边界缺失，不是部署单元太少

| 指标 | 实测值 | 说明 |
|---|---|---|
| 直接依赖 `JdbcTemplate` 的类 | 40 个 | 无 Repository 层收口 |
| 裸 SQL 调用总数 | 475 处 | `jdbc.update` 222、`queryForList` 103、`queryForObject` 75、`query` 49、`queryForMap` 23、`execute` 2、`batchUpdate` 1 |
| 被 ≥2 个包直接读写的表 | 36 张 | 访问点合计 106 个（对 70 张迁移声明表逐表统计） |
| `incident` 表 | 7 个包访问、3 个包写 | 全项目最热的共享表 |
| 跨模块写违规 | 43 处 | 按"表归属模块"逐文件判定，见 §2.1.1 |
| 包级循环依赖 | 3 组 | `alert ↔ management`、`alert ↔ notification`、`alert ↔ notification ↔ messaging` |
| 端口（interface）总数 | 4 个 | 仅 MessageTransport / NotificationSender / NotificationHoldSource / ToolConnector |
| 状态字符串字面量 | 240 处 | 覆盖 45 个状态值，无任何 `enum *Status` |
| `@Transactional` 类 | 15 个（34 处注解） | 另有 23 个类 / 155 处 `jdbc.update` 无事务边界 |

`incident` 表的写入方分散在 6 个类 11 处语句：

| 类 | 所属包 | 写语句数 |
|---|---|---|
| `IncidentAggregator.java` | io.oncall.alert | 5 |
| `IncidentTransitions.java` | io.oncall.alert | 1 |
| `OwnerRouting.java` | io.oncall.alert | 2 |
| `RecoveryClosureService.java` | io.oncall.alert.recovery | 1 |
| `RecoveryOverrideService.java` | io.oncall.alert.recovery | 1 |
| `TicketService.java` | io.oncall.alert.tickets | 1 |

#### 2.1.1 跨模块写违规的 43 处分布

判定方法：先把每个 Java 文件映射到 `ARCHITECTURE-TARGET.md` §3 的目标模块，再看它写的表归属哪个模块，两者不一致即记一处。`management_audit` 与 `reliability_audit` 是 append-only 审计汇，任何模块都可以追加，不计入违规。

| 表所属模块 | 违规数 | 具体写入方 |
|---|---|---|
| `knowledge` | 10 | `PostmortemService` 8、`PostmortemPublishWorker` 2（都属 postmortem 模块） |
| `incident` | 8 | `AggregationLocks` 2（messaging）、`RecoveryClosureService` 2、`RecoveryOverrideService` 2（recovery）、`AutomaticRelations` 1（policy）、`TicketService` 1（tickets） |
| `messaging` | 7 | `OutboxDispatcher` 5、`ReliabilityActions` 1（reliability）、`AlertIngestion` 1（ingest） |
| `tickets` | 7 | `RecoveryClosureService` 3、`RecoveryOverrideService` 3、`RecoveryService` 1（都属 recovery） |
| `ingest` | 5 | `IncidentAggregator` 2（incident）、`ManagementService` 2（policy）、`ManagedIdentity` 1（security） |
| `security` | 3 | `ManagementService` 3（policy） |
| `notification` | 2 | `OwnerRouting` 1（incident）、`NotificationPolicy` 1（policy） |
| `diagnosis` | 1 | `ToolEvidenceService`（tools） |
| **合计** | **43** | |

`recovery`、`tools`、`postmortem`、`policy` 作为**写入方**出现，但作为**表所有者**没有违规——它们的表只有自己写。这也说明收口应从"被多方写"的表开始，而不是从"写多方"的模块开始。

**这些数字说明的是"模块边界没有机制保障"，而不是"进程太少"。** 把同样的 475 处裸 SQL 搬到 8 个进程里，问题不会减少，只会多出 8 倍的分布式事务和网络故障面。

### 2.2 分布式组件要解决的三个问题，本项目是否真的存在

| 组件 | 它解决的问题 | 本项目的实际情况 | 结论 |
|---|---|---|---|
| Gateway | 多前端/多服务统一入口、路由、跨域、鉴权下沉 | 只有 1 个后端进程、1 个前端，同源反代已由 Vite/前置代理完成；`SecurityConfiguration.java:36-51` 已做统一鉴权 | 无需求 |
| Nacos 服务发现 | 多实例动态寻址 | 单实例部署；`application.properties` 无任何服务注册需求 | 无需求 |
| Nacos 配置中心 | 多环境配置热更新、灰度 | 只有 local/mysql 两个 profile；`@ConfigurationProperties` 7 个 + `@Value` 21 处已能覆盖；单实例重启成本 = 发布成本 | 无收益 |
| Seata AT | 跨库/跨服务事务 | 单库单数据源。工单创建已在 `TicketService.java:404-486` 用单个本地事务覆盖 10 张表（`work_order` / `incident_ticket_rel` / `active_work_order` / `incident` / `work_order_history` / `incident_timeline` / `ticket_outbox` / `approval_request` / `approval_execution` / `ticket_request`），含 incident 乐观锁推进与审批执行账本 | 功能等价已具备 |
| Redis | 缓存、分布式锁、SSE 跨实例广播 | 幂等已由 MySQL 唯一键实现（`AlertIngestion.java:74-102`）；**唯一真实缺口是 SSE 水平扩展** | 仅 SSE 场景有需求，见 §4 |

### 2.3 PRD 分阶段交付与范围确认

- 第 21.4 节第 7 条原文：**"Seata 集成遇组件问题时可先完成短本地事务主链路，再单独开发对照分支"**。
- 第 21.4 节第 8 条：必须保留幂等、权限、Agent 只读边界、状态机、证据引用、可靠重试、真实验收报告——**这些与是否微服务化无关**。
- 第 4260 行原文：第 23.1 节的最小交付件目录"是建议的**未来仓库交付结构**，不是当前已经生成的目录或文件"。
- 第 24.2 节规定 Seata 或 Redis 不可用时的降级行为。长期范围调整需按 [长期交付与验收路线](../LONG-TERM-DELIVERY.md) 登记受影响的需求与验收条款，经评审确认。

## 3. 拟议决策

**采用模块化单体（Modular Monolith）：单一部署单元、单一数据库，但模块边界由代码结构和自动化测试强制执行。**

具体含义：

1. **不拆微服务。** 保持一个 Spring Boot 进程、一个 MySQL 库。
2. **不引入 Nacos、Seata、Gateway、Redis（SSE 场景除外，见 §4）。**
3. **模块边界必须是可执行的断言**，而不是目录命名。引入 ArchUnit + SQL 归属测试，把 §2.1 的 43 处违规变成编译期/测试期失败。
4. **跨模块协作只允许两种方式**：调用对方 `api` 包的接口，或订阅对方发布的领域事件。禁止直接读写对方拥有的表。
5. **同步事务与异步副作用分别定义**。FR-028 等要求原子写入的操作在同一数据库事务内通过模块 API 协调。允许最终一致的提交后副作用通过事务性 Outbox 投递。

## 4. 单实例 SSE 容量与多实例续流

按 NFR-007 核验单实例连接容量，另行验证多实例续流。

- 当前连接上限为 64，[隔离验证](../verification/capacity-sse-r2.md)覆盖 64 路。PRD NFR-007 的 ≥500 路待用候选版本和代表性负载验证。
- 当前按连接轮询事件。调整上限前测量数据库查询与连接池、Web 与 Worker 资源和首个业务事件延迟。
- 多实例部署需要验证持久会话、事件序号、跨实例重连回放和依赖故障时的降级。

评估 Redis 等广播方案的依据是单实例实测瓶颈或已批准的生产可用性需求。若采用 Redis，将其限定于 SSE 事件广播，核心幂等及业务数据继续依赖数据库。

## 5. 后果

### 正面

- **改造范围收敛**：从"3 个月微服务化"收敛为"补 4 类边界"，且每一类都能独立验收（见 [改造路线](../ARCHITECTURE-REFACTOR-PLAN.md)）。
- **Gate G10 更容易达成**：把"不做"写清楚之后，"架构组件 0%"从"缺陷"变为"决策"，剩余差距变成可枚举的交付件（openapi.yaml、docker-compose.yml 等）。
- **风险不增加**：不引入分布式事务、不引入服务发现，保留现有的"MySQL 唯一键幂等 + Outbox + 消费幂等"三件套（这套已被 13 轮容量报告和 28/28 隔离 MySQL 回归验证过）。
- **未来可拆**：模块边界与 `api`/`internal` 分离做好之后，任何单模块拆成独立进程都只需替换 `api` 包的实现为 HTTP/RPC 客户端。**先补边界，再谈拆分，顺序不能反。**

### 负面

- **需要一次性投入建护栏**：ArchUnit + SQL 归属测试 + 领域事件机制，约 1 周，期间无功能产出。
- **单进程仍有单点**：进程崩溃会中断所有 Worker。缓解手段是 Worker 幂等 + 租约（已具备：`claim_token` / `lease_until` / `fencing_token`），重启后自动续跑。
- **无法独立扩缩容**：诊断 Worker 是 CPU/IO 混合负载，Web 是 IO 密集，同进程共享连接池。缓解手段是连接池与调度器分组预算（见改造路线阶段 0）。

### 需要同步修正的文档（已于 2026-11-27 落地）

- [现状架构](../ARCHITECTURE.md)说明当前单体部署，并链接本提议。
- ✅ `docs/ARCHITECTURE.md:38`（原第 36 行）的"当前 17 张表均 InnoDB、8 个外键"已改为实测口径：49 个迁移文件、70 张表声明、67 个外键、版本最高 V51、本机库已到 V35 / 59 张业务表。
- [路线图](../ROADMAP.md)说明 Gateway、Nacos、Seata 的长期范围待评审确认。

## 6. 替代方案与被否原因

| 方案 | 投入 | 收益 | 否决原因 |
|---|---|---|---|
| 全量微服务化（8 服务 + Gateway + Nacos + Seata） | ~3 个月 | 架构组件维度 0% → 100% | 37 项 FR 的完成度一项都不会因此提升；新增分布式事务、跨服务调试、部署复杂度三重风险；与 PRD 21.4 授权方向相反 |
| 只加 Nacos 配置中心 | ~2 周 | 配置热更新 | 单实例部署下重启成本等于发布成本，热更新无实际收益；且 PRD 点名的 8 个配置键（`agent.maxSteps`/`rag.topK`/`rag.rrfK`/`sse.heartbeatSeconds` 等）缺失是**代码里写死字面量**的问题，不是配置中心能解决的 |
| 只加 Redis 做幂等门禁 | ~2 周 | 可能改善接入 P95 | 现有 MySQL 唯一键幂等已满足 FR-005 全部 4 条 AC；引入 Redis 反而增加一个"不可用时要降级"的正确性依赖，与 PRD 24.2"Redis 不可用不依赖缓存做核心正确性"冲突 |
| 只加 Seata 做跨服务事务 | ~3 周 | 无 | 单库单数据源，`TicketService.executeTransaction()` 已功能等价；纯属为组件而组件 |

## 7. 验收本决策的方式

本 ADR 是否被正确执行，用三条可检查的标准衡量：

1. `docs/ADR/` 下每条"不引入"都有对应的替代机制说明（本文 §3.5、§4）。
2. ArchUnit 测试中存在显式规则：`noClasses().should().dependOnClassesThat(resideInAPackage("..nacos.."))` 等，使"误引入"会立即失败。
3. 改造路线阶段 0 完成后，`/actuator/prometheus` 可访问，且 §2.1 的 43 处违规被固化为基线清单（只减不增）。
