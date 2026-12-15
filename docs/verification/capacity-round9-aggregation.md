# 第九轮聚合并行改造与容量验证（2026-11-22）

同一环境和集群内的独立告警组已在隔离 MySQL 上证明能够重叠执行并独立提交。100 req/s 两种 Outbox 工况均未达到聚合门禁，最终候选的主要积压位于入库至 RocketMQ 发布前。

## 锁范围、顺序和提交边界

| 锁 | 调用者与作用域 | 获取顺序与事务边界 |
| --- | --- | --- |
| dispatcher_lock(1) | MessageConsumer.consume、quarantine 共享。ManagedIdentity.run、ManagementService.saveUser/saveSource/saveRule、OwnerRouting.save 独占 | 消费先取此锁，再查数据库路由。管理在各自事务内先独占，再改配置、身份或路由。OwnerRouting.routeNew 随消费事务读取配置。初始化也使用独占入口 |
| notification_policy_gate(1) | MessageConsumer 普通聚合共享，历史 signal_key 跨组记录使用独占。IncidentAggregator.consume 的直接入口、DependencyRules.save、IncidentRelations.create/unlink、MaintenanceSilences.create/cancel、NotificationWorker.claim、RecoveryClosureService.incidentAction、RecoveryOverrideService.decide 独占 | 消费在 dispatcher 之后获取。人工关系先取策略门，再按 Incident ID 锁端点，支持同环境跨集群。恢复入口先取 diagnosis_dispatch_lock，再取策略门及 Incident/工单行。通知领取先取策略门，再取 WECOM channel gate 和任务行 |
| aggregation_policy_scope | MySQL 环境和集群组合。域中存在启用的依赖规则，或存在历史自动关联时，该域的消费互斥 | 消费在策略门之后、告警组锁之前获取。规则迁移、禁用、静默修改和人工关系受独占策略门保护。历史关系参与判定，保留规则迁移或解除关联后的通知复核 |
| aggregation_lock | MySQL GROUP 以持久化 alert_event.group_key 为键。QUARANTINE 以消息载荷 SHA-256 为键 | 消费获取组锁后做 MQ 幂等查询，再写 Incident、信号、关系、通知及 processed_event。无可信事件组的隔离路径从共享 dispatcher 进入独立哈希锁，再沿原 consumer_group 和消息哈希去重 |

MySQL 在 READ COMMITTED 消费事务结束时释放这些行锁。组锁独立于活动组表，恢复关闭仍能按 Incident 锁定后删除活动组。组内顺序以互斥和事件水位约束，恢复时间及状态优先级处理乱序。业务写入、隔离写入及去重标记各自在对应消费事务内原子提交，失败由 RocketMQ 重试。RocketMQ 在监听调用返回后确认成功。通知任务在领取提交后外发，企微频控继续使用 channel gate。H2 使用原独占路径验证业务兼容性。

历史抽查覆盖第七到九轮隔离容量库及两份 FR-008 库，18,508 条事件中未发现 signal_key 映射多个 group_key。运行时从持久化数据查同信号的异组记录；检测到时该消费在获取策略门时直接走独占路径。入库继续拒绝同信号跨组写入。历史结果仅代表这些隔离库。

## 并发与业务回归

- 隔离 MySQL 22 项通过，另有真实恢复关闭 API 1 项通过。第一个事务写完后由闩锁暂停提交，第二个同组事务在 performance_schema 中被确认等待 aggregation_lock，同为 dev/mysql-validation 的第三个事务先提交。释放闩锁后，同组两事务依次提交，Incident 聚合计数为 2。
- MySQL 覆盖同组多实例、消息重投、FIRING/RESOLVED 乱序、关闭复发、跨组自动关联、同环境跨集群人工关联、依赖规则作用域迁移、静默取消与通知认领并发。恢复关闭 API 验证保留既有恢复事实，复发用例验证重新创建、旧 Incident 及历史水位语义。
- H2 130 项通过，包含消息回滚、隔离去重、路由及恢复用例。测试通知发送器验证了静默释放后的外发与去重。

## 真实 MySQL 与 RocketMQ 容量复测

沿用第八轮 MySQL 8.0.46、RocketMQ 5.5.1、dev/capacity、四队列、四个固定消费线程、进程内通知测试发送器、512 字节请求、10% 重复、5 秒预热和 20 秒施压。每轮独立 utf8mb4_bin 库、Topic 和 Consumer Group。各轮 Maven 与压测串行。聚合 P95 从 alert_event.received_at 计到 CAP_STAGE commit，含 Outbox、Broker 和消费事务提交返回。速率为施压首末数据库快照差分。

| 工况 | Webhook P95 | 聚合 P95 | 唯一输入 / 成功提交（条/s） | 积压增长（条/s） | 最老未提交事件（首拍 → 末拍） | 停压首拍未发布 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 第八轮 JAR 50 ms | 23.81 ms | 7.805 s | 89.97 / 60.60 | +29.37 | 0.903 → 6.131 s | 112 |
| 第九轮 JAR 50 ms | 23.83 ms | 6.884 s | 89.88 / 65.69 | +24.18 | 0.816 → 5.139 s | 501 |
| 第八轮 JAR 500 ms | 23.20 ms | 8.842 s | 89.95 / 62.77 | +27.18 | 1.194 → 6.027 s | 568 |
| 第九轮 JAR 500 ms | 23.90 ms | 14.318 s | 89.97 / 51.41 | +38.57 | 1.355 → 8.215 s | 810 |

四轮 HTTP 投递逐条匹配，均有 2,000 个 202、200 个重复投递、1,800 条唯一事件及 1,800 条已提交聚合。各轮 667 个 Incident 分别对应一条通知任务，666 个 Incident 有多条实例事件。所有 Outbox 均在排空后 PUBLISHED。测量批次的通知任务仍为 PENDING，发送尝试为 0；发送与补发行为在 FR-008 回归对账。压测候选最终两轮无采到 MySQL SQL 错误。

| 工况 | 入库 → 发布确认 P95 | 发布确认 → 消费入口 P95 | 消费入口 → 提交返回 P95 | alert_source 锁定 SQL P95 / P99 |
| --- | ---: | ---: | ---: | ---: |
| 基线 50 ms | 1,272 ms | 6,498 ms | 71 ms | 6.19 / 13.56 ms |
| 候选 50 ms | 6,839 ms | 18 ms | 67 ms | 6.67 / 16.24 ms |
| 基线 500 ms | 8,269 ms | 618 ms | 71 ms | 5.66 / 9.65 ms |
| 候选 500 ms | 14,255 ms | 22 ms | 66 ms | 6.75 / 19.88 ms |

发布确认至消费入口按应用阶段日志时戳对齐，包含 Broker 与客户端调度。组锁 SQL P95 为 23.13 / 22.78 ms，策略共享锁 SQL P95 为 4.25 / 2.80 ms，含语句执行及等待。500 ms 复测没有重现第八轮的入口大面积超时，alert_source 入口 SQL 仍有低毫秒级等待。候选 500 ms 完成采样的 11 轮 Outbox 中，10 轮达到 100 条批上限，批处理墙钟中位数 1,437 ms，之后仍有约 500 ms 调度间隔。候选 50 ms 的 18 轮中 12 轮达到上限，批次墙钟中位数 1,413 ms。发布采用串行领取、发送确认和状态回写，最终容量受发布阶段限制。候选发布墙钟变慢的具体资源开销没有在本轮进一步拆分。

初版候选路由 SQL 投影遗漏，MySQL 1064 导致消费重试。修正后保留第八轮通知锁定查询的候选 50 / 500 ms 分别捕获 20 / 17 次 1213。最终候选限定目标表在前、用通知 incident_id 索引锁行，并给自动关联的主 Incident 增加索引。执行计划与失败样本均随原始包交付。

## 验收

- **NFR-001 通过本轮 100 req/s 短窗**。两种 Outbox 周期的候选 Webhook P95 均小于 300 ms。
- **NFR-004 未通过**。两种周期的候选聚合 P95 超过 2 秒，提交速率低于唯一事件输入，积压与最老事件年龄持续增长。
- **NFR-003 未验证**。100 档门禁未通过，按条件止于短窗，未进入长窗或 250、500 req/s。

基线 JAR SHA-256 为 `697E217B8B618EC6A965227BDE7A4EE2A6AB9A7E3909319379E08D9476EA9EAA`。最终候选为 `59B8EA0C1D96FAB06CA8715C254E125A2CCD4A4AE5CD5F1427F8924E44C5E5F8`。各版 JAR SHA、实际参数、逐条请求与事件、单秒积压、锁探针、SQL 历史、通知对账和执行命令见原始包。解压后执行 `node analyze.mjs .` 可重算聚合结果。

