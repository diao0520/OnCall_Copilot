# 第四轮聚合容量验收 · 2026-11-22

同机串行，隔离 MySQL 8.0.46、RocketMQ 5.5.1、四读写队列及独立消费组，测试通知发送器。512 字节、10% 重复、三实例、5 秒预热、20 秒采样，Outbox 500 ms、压测限流 60000/min。Maven 回归在压测之后。JAR SHA 和配置在各轮 environment.json。

| 顺序 / 线程 | 10 档 HTTP / 聚合 P95 ms | 100 档 HTTP / 聚合 P95 ms | 100 档停流首次未聚合 / 排空上界 |
| --- | ---: | ---: | ---: |
| base 1/4 | 未测 | 24.53 / 24397.84 | 991 / 26.72 s |
| four 4/4 | 未测 | 23.49 / 17417.74 | 819 / 19.31 s |
| candidate 4/4 | 26.84 / 543.91 | 23.09 / 9813.43 | 630 / 10.75 s |
| repeat 4/4 | 27.85 / 537.28 | 23.07 / 9346.97 | 622 / 10.74 s |

各轮 100 档均收到 2000 个 202（窗口 99.90–99.95/s），投递全部匹配；1800 个唯一事件、200 次重复，超时后已入库、最终未聚合、重复通知任务均为 0。候选负载内未处理从 105 升至 577，最老从 1.16 升至 6.41 秒。因此 NFR-001 通过；NFR-004 在 10 档通过、100 档未达标；NFR-003 未验证，未延长或升至 250/500。

## 归因

| 同批 100 档事件 P95/P99 ms | 1/4 基线 | 4/4 基线 | 4/4 候选 | 4/4 复测 |
| --- | ---: | ---: | ---: | ---: |
| 事务准备，含借连接 | 1.47/1.88 | 2.22/2.53 | 2.26/2.62 | 见日志 |
| SET SESSION 调用 | 0.29/0.37 | 0.27/0.34 | 0.25/0.29 | 见日志 |
| dispatcher_lock SQL | 0.38/0.47 | 235.52/426.10 | 46.67/226.45 | 46.41/255.06 |
| 锁返回至 beforeCommit | 14.74/301.39 | 15.25/307.55 | 14.38/16.55 | 14.34/16.20 |
| beforeCommit 至 afterCommit | 3.32/3.96 | 3.36/3.99 | 3.41/4.14 | 3.43/4.04 |
| 聚合，含策略锁获取 | 10.29/298.39 | 9.93/302.37 | 9.01/10.83 | 见日志 |

4/4 基线中，身份核对、去重、FR-008 关联、通知、processed_event 写入 P99 分别为 0.54、0.49、0.44、3.14、0.71 ms。最慢提交前持锁约 437 ms，候选仍偶发 485–492 ms。提交段含 Spring 钩子，不是纯数据库 COMMIT；事务准备不是独立借连接时长。Hikari 的 pending 和 timeout 快照为 0，不排除采样间隔内等待。端到端 P95 以逐事件 receive→processed 计算，二者为事务内代理点。

1 秒采样的 dispatcher_lock 等待边为 186→144/139，notification_policy_gate 为 10→3/3（不是独立等待次数）。拍到 117 等 121 的策略门闩，其他消费连接同时等 117 的 dispatcher_lock。CAP_TX 按连接 ID 及时间窗配对，例：等待事件 ddfa6581-bfeb-43c1-a868-ed1dabb455e2，阻塞事件 17c5d96f-7a2d-45ff-8970-9b70c68c2761。121 未与消费事件配对，阻塞 SQL 未测。客户端提交位点、缓存、核心和回调速率在 CAP_MQ 日志；四轮未启用 Broker 末端位点采集，无法计算完整 Broker lag。

原通知 Worker 即使通道限流也扫待发送及已抑制任务。停流后的 EXPLAIN 显示 PRIMARY 索引遍历、估计 613 行，实有 671 待发送、0 已抑制。候选只在限流期跳过待发送复核，仍复核已抑制任务，认领前仍完整复核。消费继续按 dispatcher_lock→策略锁；Worker 仍先持策略锁。保留改动，不改生产线程、SSE 或 Outbox。下一步优先量化通道开放时的全量扫描和策略持锁，并连续采 Broker 末端与客户端位点；不直接提高并发或缩小锁粒度。

## 复跑

- Java 21 打包：`mvn -o -pl alert-service -am '-Doncall.build.directory=.build-capacity-r4-candidate' '-DskipTests' package`。基线 JAR .build-capacity-r4 构建于候选改动前，两版均带相同阶段采样。
- 启动本地隔离 MySQL、RocketMQ 并预建 utf8mb4_bin 空库。设置 `$env:CAP_LOCK_SAMPLE='1'`。例如 `pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-run.ps1 -BuildDirectory .build-capacity-r4 -SampleStages -Output .local/r4-base -Database oncall_capacity_r4_base -RunId r4base -Rates 100 -RequestsPerMinute 60000 -ConsumeThreadsMin 1 -ConsumeThreadsMax 4`。固定 4 将 min 设为 4 并换新库/目录/RunId；候选换候选 JAR 和 `-Rates '10,100'`。可用 CAP_MQ_HOME/CAP_MQ_JAVA 启用额外 Broker 采样。
- `node scripts/capacity-mq-summary.mjs .local/r4-base 100` 汇总每秒 202 和各阶段计数；年龄、深度为约两秒快照。原始数据和测试日志见 `capacity-round4-aggregation-raw.zip`。
- 同一 Maven 构建目录以 `-Dtest=AlertFlowTest,MessagingFlowTest,OwnerRoutingFlowTest,DependencySuppressionFlowTest,MaintenanceSilenceFlowTest,NotificationFlowTest,RecurrenceFlowTest -Dsurefire.failIfNoSpecifiedTests=false test` 跑 72 项通过；隔离 MySQL 设 P1_TEST_DB_URL/USER/PASSWORD，以 `-Dtest=DependencySuppressionFlowTest -Dspring.profiles.active=mysql` 跑 8 项通过，含并发消费与重放、FR-008 叠加和解除。未注入 MySQL 死锁，未做 Owner 变更与消费的专门并发实验。
