# ADR-0002：保留 JdbcTemplate，通过 Repository 收口与 SQL 约定解决可维护性，不引入 ORM

- 状态：已提议（Proposed）
- 日期：2026-11-30
- 决策者：项目负责人
- 相关文档：[ADR-0001 架构风格](0001-architecture-style.md)、[目标架构](../ARCHITECTURE-TARGET.md)、[改造路线](../ARCHITECTURE-REFACTOR-PLAN.md)

## 1. 背景与问题

项目的数据访问目前是「Spring `JdbcTemplate` + 手写 SQL」，没有引入 JPA、Hibernate、MyBatis、jOOQ、Spring Data JDBC 中的任何一个。`alert-service/pom.xml` 只有 `spring-boot-starter-jdbc`。

这引出一个合理质疑：**JDBC 是"传统老技术"，为了保证项目远瞻性，是否应该换成更先进的数据访问方案？如果项目继续扩大，传统 JDBC 是否支撑不起整个项目？**

本 ADR 回答三个具体问题：

1. `JdbcTemplate` 是否会成为项目扩张的瓶颈；
2. 是否应该换成 ORM / MyBatis / jOOQ；
3. 如果保留，需要补什么才不算"缝缝补补"。

先明确一个前提：**JDBC 不是"老技术"，它是所有 Java 数据访问方案的底层协议。** JPA、Hibernate、MyBatis、jOOQ 全部运行在 JDBC 之上。换掉 JDBC 不会让系统更先进，只会多叠一层抽象。因此真正要评判的不是"用没用 JDBC"，而是"怎么用"。本 ADR 的结论全部建立在后者的实测数据上。

## 2. 实测证据

数据来自对 `alert-service/src/main/java`（125 文件 / 16746 行）的静态扫描，可复现。

### 2.1 数据访问的规模与形态

| 指标 | 实测值 | 说明 |
|---|---|---|
| 直接依赖 `JdbcTemplate` 的类 | 40 个 | 无数据访问层收口 |
| SQL 调用总数 | 475 处 | 见下方方法分布 |
| `jdbc.update` | 222 处 | 写操作 |
| `queryForList` | 103 处 | 列表查询，多数返回裸 `Map` |
| `queryForObject` | 75 处 | 单值/计数 |
| `query` | 49 处 | 带 `RowMapper` 的查询 |
| `queryForMap` | 23 处 | 单行裸 `Map` |
| `execute` | 2 处 | DDL/特殊语句 |
| `batchUpdate` | **1 处** | 仅 `PostmortemService.java:222` |
| `NamedParameterJdbcTemplate` | **0 处** | 全部使用位置参数 `?` |
| `RowMapper` 定义 | 4 处 | 结果映射几乎全靠手写 lambda 与裸 `Map` |
| 类名含 `Repository` 的文件 | **2 个** | `IncidentRepository`、`KnowledgeRepository` |
| `Map<String,Object>` 出现次数 | 79 次 | Service 层直接返回/接收裸 Map |
| `record` 定义数 | 144 个 | 已有大量 DTO，说明类型化能力不缺 |

**关键判断：`batchUpdate` 只有 1 处、`NamedParameterJdbcTemplate` 为 0、`RowMapper` 只有 4 处、Repository 只有 2 个。** 这说明当前的问题不是"JDBC 能力不够"，而是"没有使用 JDBC 已有的能力"——位置参数、裸 Map、无映射层，这三件事换任何框架都要重写，而且换框架后如果团队习惯不变，问题会以另一种形式重现。

### 2.2 SQL 的真实复杂度

| 特征 | 实测 | 含义 |
|---|---|---|
| `JOIN` | 49 行 | 少量，多为 2～3 表 |
| `UNION` | 14 行 | 集中在 `IncidentOperationsController` 的 trace 查询 |
| `GROUP BY` | **1 行** | 几乎不做聚合 |
| 窗口函数（`OVER(...)`） | **0 行** | 没有分析型查询 |
| 同层子查询 | 4 行 | 极少 |
| 最长单条 SQL | 516 字符 | `KnowledgeRepository.java:78` 的 `managedRetrievalSql()` |

这组数据决定性地说明：**本项目的 SQL 属于「点查 + 简单范围查 + 少量 JOIN」形态，正是 `JdbcTemplate` 最合适的场景，而不是 ORM 的对象图导航场景。** ORM 最擅长的复杂关联加载、懒加载、级联持久化，本项目没有需求；反过来，本项目最需要的锁与事务精确控制，恰是 ORM 最不擅长的地方（见 §2.3）。

### 2.3 悲观锁密集：这是决定性证据

| 指标 | 实测值 |
|---|---|
| `FOR UPDATE` | **75 处，分布在 31 个类** |
| `SKIP LOCKED` | 1 处（`OutboxDispatcher.java:199`） |
| `TransactionTemplate` 显式事务 | 44 处，14 个类 |
| `@Transactional` | 15 个类 / 34 处注解 |

`FOR UPDATE` 密集意味着这个系统的正确性依赖**精确的锁顺序与事务边界**：告警接入按来源行加锁、聚合按 Incident 父行加锁避免锁升级、Outbox 认领用 `SKIP LOCKED`、知识库与向量索引按 `kb_lock` 串行化、诊断图 checkpoint 用 fencing token 防并发。

在 JPA/Hibernate 下，这类代码会出现三个具体问题：

1. **托管对象的 flush 时机不可控**——`FOR UPDATE` 必须发生在特定顺序，而 Hibernate 的脏检查与 flush 顺序由内部决定，需要用 `flush()`/`clear()` 手工干预，反而比手写 SQL 更啰嗦。
2. **锁升级不可见**——父行 `FOR UPDATE` 之后再取外键共享锁会触发锁升级，本项目已在 `docs/ARCHITECTURE.md` 明确记录并刻意规避。ORM 生成的 SQL 无法保证这个顺序。
3. **生产排障看不见 SQL**——`FOR UPDATE` 加错行、事务开得过宽导致的等待，只能看慢查询日志；而手写 SQL 在代码里直接可读。

**结论：75 处 `FOR UPDATE` 是"不该上 ORM"的决定性证据，而不是"JDBC 太土"的证据。**

### 2.4 数据库方言绑定程度（影响未来换库/分片）

| 方言特性 | 出现次数 | 位置 |
|---|---|---|
| `ON DUPLICATE KEY UPDATE` | 2 | `AggregationLocks.java:61,72` |
| `TIMESTAMPDIFF` | 3 | `IncidentOperationsController.java:74,77`、`OutboxDispatcher.java:255` |
| `LIMIT ? OFFSET ?` 分页 | 7 | `IncidentRepository.java:64`、`IncidentNotes.java:59`、`IncidentOperationsController.java:154`、`IncidentRelations.java:78` 等 |
| `CURRENT_TIMESTAMP` | 11 | 各迁移与写入语句 |
| `SKIP LOCKED` | 1 | `OutboxDispatcher.java:199` |
| 窗口函数 / JSON 函数 / `INSERT IGNORE` | 0 | 无 |

方言耦合点合计 **24 处**（`ON DUPLICATE KEY UPDATE` 2 + `TIMESTAMPDIFF` 3 + `SKIP LOCKED` 1 + `LIMIT ? OFFSET ?` 7 + `CURRENT_TIMESTAMP` 11），且集中、可枚举。**这属于"可迁移"级别，不是"深绑死"级别。** 换库的真实成本是这 24 处加迁移脚本，与选 JdbcTemplate 还是 ORM 无关——ORM 也不解决方言差异（Hibernate 的 `Dialect` 只是换了一组 SQL 生成规则，`ON DUPLICATE KEY UPDATE` 这种语句仍要写原生 SQL）。

### 2.5 测试层的真实约束（容易被忽略）

| 指标 | 实测值 |
|---|---|
| 测试类总数 | 51 个 |
| 使用 H2 `MODE=MySQL` 的测试 | 30 个 |
| 使用真实 MySQL 的测试 | 2 个，且需显式开启环境变量 |
| `MySqlReliabilityTest` 门槛 | `@EnabledIfEnvironmentVariable(named="ONCALL_MYSQL_RELIABILITY_TEST", matches="true")`（`MySqlReliabilityTest.java:32`） |
| `MySqlOutboxReliabilityTest` 门槛 | 数据源来自 `${OUTBOX_TEST_DB_URL}`（`MySqlOutboxReliabilityTest.java:31`） |

即 **51 个测试里有 30 个跑在 H2 上**。这是保留 `JdbcTemplate` 的一个隐性理由：手写 SQL 可以在 H2 与 MySQL 之间做逐条对照，出了问题能定位到具体语句；换成 ORM 后，Hibernate 生成的 SQL 在两个方言下不同，H2 上的绿灯对 MySQL 的保证会变弱，而项目当前的容量与一致性验证恰恰依赖「同一批语句在两个库上行为一致」这个前提（`docs/verification/` 下 13 轮容量报告的回归基线是「隔离 MySQL 28/28、H2 158/158 通过」）。

### 2.6 动态 SQL 与拼接点（真正的可维护性痛点）

| 位置 | 形态 | 风险 |
|---|---|---|
| `IncidentRepository.java:47-68` | `StringBuilder where` + `appendFilter` 累加 | 条件一多就难读，参数顺序与占位符靠人工对齐 |
| `KnowledgeRepository.java:55-73` | `Filter filter(...)` 返回 `(sql, args)` 记录 | 同上，且 `args` 与 `sql` 分离易错配 |
| `KnowledgeRepository.java:77-79` | `managedRetrievalSql()` 返回 516 字符固定 SQL | 可读性差，但语义固定、无注入面 |
| `KnowledgeSearch.java:179-183` | `baseSql()` / `validSql()` | 固定片段，风险低 |
| `TicketService.java:77-78` | `"SELECT * FROM " + table + " WHERE id=?"` | **表名拼接**，已核实 11 处调用全部传常量（`"approval_request"` / `"work_order"`），当前无注入面，但形态脆弱 |
| `DependencyRules.java:78` | `"SELECT * FROM dependency_rule" + where` | `where` 为内部构造，参数化 |
| `DiagnosisWorker.java:420` | `"SELECT_TOOL_" + suffix` | 非 SQL，是节点名拼接 |

**动态 SQL 拼接点共 7 处，其中 2 处（`IncidentRepository`、`KnowledgeRepository.filter`）是真正需要治理的。** 其余 5 处是固定片段或常量表名。

注意：`RecoveryEvaluator` 的 `INTERVAL`、`DiagnosisReportParser` 的 `CONCAT` 经核实是 Java 变量与 `Stream.concat`，**不是 SQL**，属统计假阳性。

## 3. 决策

**保留 `JdbcTemplate` 作为唯一数据访问技术，不引入 JPA/Hibernate/MyBatis/jOOQ/Spring Data JDBC。**

同时，可维护性问题的解决不靠换框架，而靠以下四项措施，与 [改造路线](../ARCHITECTURE-REFACTOR-PLAN.md) 的阶段 2、阶段 3 合并执行：

1. **Repository 收口**：每个模块的 `internal` 包内只允许一个数据访问类持有该模块表的 `JdbcTemplate`；其余类通过该 Repository 或模块 `api` 访问数据。这消除 43 处跨模块写违规（见 ADR-0001 §2.1.1），也是 SQL 归属测试（`SqlOwnershipTest`）的执行前提。
2. **SQL 写法约定**（见 §3.1）：位置参数改为命名参数、结果映射从裸 `Map` 改为 `record`、动态条件禁止手工拼接。
3. **方言点集中**：把 §2.4 的 24 处方言耦合收敛到 3～5 个常量/工具方法，未来换库或上分片时只改这些点。
4. **类型化返回**：Service 层的 79 处 `Map<String,Object>` 逐步改为 `record`（项目已有 144 个 `record`，能力具备，缺的是纪律）。

### 3.1 SQL 写法约定（可执行、可测试）

| 约定 | 现状 | 目标 | 强制手段 |
|---|---|---|---|
| 参数占位符 | 全部位置参数 `?` | 三参数以上一律用 `NamedParameterJdbcTemplate` + `:name` | ArchUnit：禁止 `JdbcTemplate` 直接出现在 Controller；Code Review 检查 |
| 结果映射 | 79 处裸 `Map<String,Object>` | 每个查询返回 `record`；`RowMapper` 集中定义在 Repository 内 | `SqlOwnershipTest` 扩展规则：`internal` 包外不得出现 `Map<String,Object>` |
| 动态条件 | 2 处 `StringBuilder` 拼接 | 统一走 `SqlFilter` 构造器：只允许追加 `" AND col = :p"` 形式的固定模板 + 命名参数 | 测试：`grep` 白名单，新增拼接点即失败 |
| 表名/列名拼接 | 1 处（`TicketService.row()`，参数为常量） | 改为两个独立方法或枚举驱动的固定 SQL | 测试：SQL 字符串内不得出现 `+ table` 形态 |
| 分页 | 多处 `LIMIT ? OFFSET ?` | 收敛到 `Paging` 工具方法，未来换库只改一处 | 同上 |
| 方言函数 | 24 处分散 | 收敛到 `SqlDialect` 常量类（`upsert`、`secondsBetween`、`now`） | 同上 |
| 批量写 | 仅 1 处 `batchUpdate` | 循环内 `jdbc.update` 超过 20 次时必须改 `batchUpdate` | Code Review |

### 3.2 明确不做的事

| 方案 | 不做理由 |
|---|---|
| **Spring Data JPA / Hibernate** | 与 75 处 `FOR UPDATE`、44 处 `TransactionTemplate` 的显式锁模型冲突；flush 时机与锁升级顺序不可控；生产排障看不见 SQL；H2/MySQL 双库测试的可比性下降 |
| **MyBatis** | 能改善动态 SQL，但需重写 475 处并维护 XML/注解双份；收益集中在 2 处拼接点，成本是全域重写 |
| **jOOQ** | 编译期表名/列名校验确有价值，但代码生成体积大、需引入 codegen 构建步骤；当前 SQL 复杂度（GROUP BY 1 行、窗口函数 0 行）不足以摊薄这项成本 |
| **Spring Data JDBC** | 只是 `JdbcTemplate` 的 Aggregate 映射封装，解决的是"实体聚合持久化"，本项目没有这个需求，反而会藏起 SQL |
| **ShardingSphere 分库分表** | 当前单表规模未达触发条件（见 §4）；且其前提是"所有 SQL 经过同一层"，即先完成 Repository 收口 |

## 4. 重新评估的触发条件

本决策不是永久结论。出现以下任一信号时应重新评估，**不要用"技术新旧"作为判据**：

| 触发条件 | 建议动作 |
|---|---|
| 同一份 SQL 在 3 个以上模块重复出现 | 收口到 Repository，**不是换框架** |
| 单表行数 > 5000 万且查询需要跨分片 | 完成 Repository 收口后引入 ShardingSphere |
| 动态查询条件组合 > 5 个且需要类型安全 | 该查询改 jOOQ（局部，不是全域） |
| 团队 > 5 人且需非 Java 背景成员改 SQL | MyBatis 的 XML 分离开始有收益 |
| 需同时支持 MySQL + PostgreSQL | 先收敛方言点（§2.4 的 24 处），**换框架不解决方言** |
| `FOR UPDATE` 数量显著下降（< 20 处）且事务模型简化为声明式 | JPA 的阻碍消失，可重新评估 |

截至 2026-11-30，**上述六条一条都未触发**。

## 5. 后果

### 正面

- **零抽象泄漏**：SQL 与代码一一对应，慢查询、锁等待、执行计划可直接定位。
- **性能最优**：`JdbcTemplate` 是薄封装，接近原生 JDBC；对比 JPA 省去脏检查、一级缓存、SQL 生成三层开销。对 NFR-001（Webhook P95 < 300ms）这类硬指标不引入额外不确定性。
- **双库测试可比**：手写 SQL 在 H2 与 MySQL 上可逐条对照，维持现有 13 轮容量报告的回归基线。
- **换库/分片路径清晰**：方言点已收敛到 24 处（目标 3～5 处），迁移成本可估算。
- **不增加依赖**：`pom.xml` 不变，无 codegen 构建步骤，无额外启动开销。

### 负面

- **无编译期 SQL 校验**：表名/列名拼错只在运行时暴露。缓解：`SqlOwnershipTest` 覆盖表名，集成测试覆盖列名。
- **结果映射手写**：79 处裸 `Map` 需逐步改 `record`，是纯体力活，约 2 周（已计入改造路线阶段 2）。
- **动态 SQL 仍靠约定**：没有框架级 DSL，靠测试白名单约束。缓解：拼接点只有 2 处需治理，白名单测试成本极低。
- **团队门槛**：新人需理解 `FOR UPDATE` 与事务边界，比"用 JPA 注解"门槛高。缓解：`docs/ARCHITECTURE.md` 的"一致性和故障边界"节已是必读材料。

## 6. 与"法拉利外壳拖拉机内核"这一质疑的对应

该比喻需要校准，因为它会导向错误的处方。

- **外壳确实是法拉利级**：37 项 FR、RocketMQ、Milvus、Ollama 本地模型、SSE 长连接、审批流、复盘回灌。
- **内核不是拖拉机，是手工打造的定制发动机**：75 处 `FOR UPDATE`、手写租约与 fencing token、手写幂等、手写状态机，每个零件按需加工，49 个测试类覆盖，跑得起来。
- **它缺的是装配图纸与总装线**：单台能跑，但没法量产、没法换零件、没法让别人接手——475 个零件散在地上，谁都能改任何一个。

对应的处方因此不是"换发动机"，而是"补图纸"：Repository 收口、SQL 约定、状态机收敛、架构守护测试。**这也是未来换框架、拆服务、分库分表三者共同的唯一前置条件**——在收口之前，换任何技术都是全量重写；收口之后，换任何技术都是局部替换。

## 7. 验收本决策的方式

1. `alert-service/pom.xml` 中不出现 `spring-boot-starter-data-jpa`、`mybatis`、`jooq`、`spring-data-jdbc`、`sharding-*` 依赖（ArchUnit 或构建脚本可校验）。
2. `NamedParameterJdbcTemplate` 使用数从 0 提升到「三参数以上的查询全覆盖」，且 `SqlOwnershipTest` 通过。
3. `internal` 包外的 `Map<String,Object>` 出现次数从 79 降到 0（按模块分批，每批递减并记录基线）。
4. 动态 SQL 拼接点从 7 处降到 2 处以内（仅保留固定片段），且有白名单测试防止新增。
5. 方言函数调用全部经由 `SqlDialect` 常量类，`grep "ON DUPLICATE KEY UPDATE"` 在 `internal` 包外零命中。
