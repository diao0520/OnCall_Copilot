# 第六轮：Outbox 轮间隔对照（2026-11-22）

**50 ms 大幅缩短认领等待，但消费未跟上；不调整生产默认。**
第五轮业务通知基线，同一 JAR SHA-256 F043E53E248DA77BB08F7BA28CD55D9284E36605AC67804DF48BCA80F8A1D151；真实隔离 MySQL 8.0.46 / RocketMQ 5.5.1，四队列、固定 4 消费线程、独立 Topic/组/库、JVM 内通知替身。512 字节、10% 重复、三实例、5 秒预热和 20 秒采样；仅放宽容量 IP 限流至 60000/min。串行顺序如下，Maven 回归在所有压测之后执行。

| 轮次 | Webhook P95 ms | 入库→认领 P95 ms | 确认→回调 P95 ms | 聚合 P95 ms | 停流首次未聚合 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 500 ms 基线 | 23.28 | 6274 | 1508 | 7815.86 | 556 |
| 50 ms 首轮 | 23.36 | 401 | 7819 | 8141.39 | 599 |
| 50 ms 复测 | 24.17 | 478 | 8011 | 8348.22 | 646 |
| 500 ms 关闭轮次探针 | 23.45 | 见原始汇总 | 见原始汇总 | 7949.10 | 见逐请求结果 |

各轮 2000/2000 实收 202，唯一事件 1800、重复投递 200、超时后已入库 0、202 无投递 0、最终未聚合 0、重复通知任务 0。各轮停流排空上界约 8.6–8.7 秒。端到端 P95 从每个事件的入库时间至消费写入标记计算，两个时点均为事务内代理，不加总分段百分位。关闭轮次探针仅关闭双端快照及轮次日志，仍保留逐事件及外部采样；一次对照不足以估出探针的因果开销。

## 轮次与下游

近似施压窗口中，500 ms 基线 14 轮、12 轮取满、14 轮末仍有可认领任务；两组 50 ms 为 58/52 轮、均未取满。轮末有积压时，下轮间隔 P95 约 511.4→51.9/52.0 ms；其超过配置的部分约 11.4→1.9/2.0 ms。轮内耗时 P95 1005→369/441 ms，候选查询 P95 1.06→0.60/0.83 ms。逐条认领、同步确认、写回 P95 基线为 3.75/2.58/3.02 ms，候选为 3.97/2.12/3.20 与 4.15/2.24/3.37 ms。保留每轮成功认领、确认、写回及轮首/末四元组（可认领数、最老毫秒、未到期重试数、有效/无到期租约数）；逐消息可按时间匹配慢轮。总体未验证调度线程占用预算，未尝试扩大批次或连续认领。

末次窗口采样中，基线待发布 441、已发布未消费标记 70；候选待发布 27/27、已发布未消费标记 518/571。最老待发布 4.90→0.30/0.29 秒，最老未处理反而 5.65→6.04/6.64 秒。后段 Broker 采样总位点差 120→250/242，Broker 管理命令约 30 秒一次且需数秒，不能作瞬时差值对比或与客户端缓存相加。CAP_MQ 保留客户端提交位点、缓存及回调计数；拉取完成到回调仍未独立观测。应用停流附近最后一次通知采样待发 673→671/668、最老约 29.52→29.89/29.93 秒；配额未变，通知队列不稳定，未观察到候选导致待发数增加。

**下一步**保持 500 ms 默认，独立测客户端拉取→回调与消费事务锁等待、提交慢尾；只有消费跟上时再试缩短轮间延迟。当前结果不支持改认领令牌、租约、写回条件或发布路径。

## 复跑与可靠性

- Java 21：`mvn -o -pl alert-service -am '-Doncall.build.directory=.build-capacity-r6' '-DskipTests' package`。
- 启动本地隔离 MySQL 和 RocketMQ；各轮新建 utf8mb4_bin 库，设置 CAP_LOCK_SAMPLE=1、CAP_OUTBOX_SAMPLE=1、CAP_SEED_GATE=business、CAP_MQ_HOME 为 runtime 路径、CAP_MQ_JAVA 为本地 Java 17。以 `pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-run.ps1 -BuildDirectory .build-capacity-r6 -SampleStages -SampleOutboxRounds -Output .local/r6-base -Database oncall_capacity_r6_base -RunId r6base -Rates 100 -RequestsPerMinute 60000 -ConsumeThreadsMin 4 -ConsumeThreadsMax 4 -OutboxDelayMs 500` 启动。两个候选各自换库、RunId、目录及延迟 50；探针对照用 500 并移除 SampleOutboxRounds。
- `node scripts/capacity-outbox-summary.mjs .local/r6-base` 生成逐轮、分阶段和每秒计数。原始归档：`capacity-round6-aggregation-raw.zip`。
- `mvn -o -pl alert-service -am '-Doncall.build.directory=.build-capacity-r6' '-Dtest=AlertFlowTest,MessagingFlowTest,OwnerRoutingFlowTest,DependencySuppressionFlowTest,MaintenanceSilenceFlowTest,NotificationFlowTest,RecurrenceFlowTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`：73 项通过。受控回归覆盖确认丢失重放、到期租约和重试、重复消费、事务回滚、乱序与 FR-008。**没有**对真实 Broker 注入确认后写回失败或旧认领者迟到写回；真实依赖用于四轮容量，未修改业务认领、发布或写回资格。
- NFR-001：100 档通过（10 档本轮未测）。NFR-004：100 档未达标、窗口积压增长。NFR-003：未验证；没有触发长测或 250/500。
