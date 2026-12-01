# 第二轮容量：告警聚合

## 实测

真实隔离 MySQL 8.0.46、RocketMQ 5.5.1、独立 Topic/组，应用内受控通知发送器，负载机与依赖同机。使用首轮 512 字节、10% 重复、三实例分组、5 秒预热、20 秒采样。每轮环境 JSON 记录独立 JAR SHA、配置及依赖版本；默认限流 1500/min，100/250 档使用 60000/min，Outbox 周期保持 500 ms。

| 运行 | 施加速率 | Webhook P95 | 聚合 P95 | 停流首次积压 | 排空上界 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 默认配置 | 10 | 33.34 ms | 0.583 s | 2 | 1.139 s |
| 放宽限流基线 | 10 | 27.48 ms | 0.552 s | 1 | 1.112 s |
| 放宽限流基线 | 100 | 21.78 ms | 14.917 s | 727 | 16.146 s |
| 减少事务内重复查询试验 | 10 | 28.11 ms | 0.538 s | 2 | 1.118 s |
| 减少事务内重复查询试验 | 100 | 79.88 ms | 34.434 s | 927 | 36.559 s |

100 两轮均发送 2,000 请求、全部返回 202，窗口内均为 99.90 个 202/s，均完成 1,800 条唯一事件对账、无超时、无最终未完成。基线测试窗口中的未关联数从 97 涨至 636，不稳定。第二轮曾同机并跑 JVM 回归，因此不是干净的因果 A/B；结果未支持保留减少重复读取的试验改动，已撤回。

早期驱动错误地在未达到 100 档延迟门槛时尝试了 250；试验提前触发 800 在途保护，约 130.16 个窗口内 202/s，397 次超时但有投递记录，采集结束仍有 252 个未聚合。未当作稳定档。驱动现已加入延迟、未完成数及积压趋势升档门禁。500 未执行。

## 分段证据

100 档 1,800/1,800 事件有完整阶段记录。基线分段 P95：入库至认领 **3309 ms**、认领至确认 **8 ms**、确认至消费回调 **11682 ms**、回调至提交 **18 ms**。事务总耗时以单调钟计 P95 **14.85 ms**（P99 **377.36 ms**）；认领 **3.62 ms**，同步 Broker 发送 **1.98 ms**，消费者 `dispatcher_lock` SQL 调用 **0.65 ms**。锁 SQL 时间包含 JDBC 往返，不等同引擎行锁等待。采样绝对时间是同机 Java/数据库毫秒时钟；入库及 `processed_at` 为提交前代理点，认领/消费 commit 记录在事务返回后。Broker 确认与回调可以交错；原始汇总保留反序标志。

确认后的排队是主导等待，不能归因为 Broker 发送调用或已测到的 `dispatcher_lock` 等待。消费端在抢锁以前的客户端排队、慢事务尾部和同机调度影响尚不能拆开。来源行锁、同组行锁和 FR-008 策略锁保留原语义；没有独立引擎锁等待剖面或逐段连接池等待数。现有数据不足以安全缩小锁粒度，也不能支持并发 Outbox 发布。

回归：`AlertFlowTest,MessagingFlowTest,DependencySuppressionFlowTest,MaintenanceSilenceFlowTest,NotificationFlowTest,RecurrenceFlowTest`，63 项通过，覆盖乱序、重放、租约、失败及 FR-008 恢复/抑制。

## 判定与复跑

- NFR-001：100 档通过，250 尝试未达标。NFR-003：未达标，500 未验证。NFR-004：10 档通过，100 档未达标。
- 用 Java 21 运行 `mvn -o -pl alert-service -am '-Doncall.build.directory=.build-capacity-r2-base' '-DskipTests' package`；隔离 MySQL 预建 `utf8mb4_bin` 的独立 `oncall_capacity_*` 库，启动项目本地 RocketMQ。
- 默认档用 `scripts/capacity-run.ps1 -BuildDirectory .build-capacity-r2-base -SampleStages -Output .local/r2-default -Database oncall_capacity_r2_default -RunId r2default -Rates 10`；对照用独立库、新 RunId，并指定 `-Rates '10,100' -RequestsPerMinute 60000`。
- `node scripts/capacity-aggregate-stages.mjs --log .local/r2-default/app.stdout.log .local/r2-default/r10.json` 生成每事件耗时、缺失率、每秒阶段通过量。脚本现支持积压最老年龄和超时入库统计；历史本轮采样未保存年龄快照。
- 原始结果见同目录 `capacity-round2-aggregation-raw.zip`；应用原日志与回归记录在 `.local/capacity-r2/` 和 `.local/capacity-r2-aggregate-regression.log`。
