# 第七轮：逐消息拆分消费等待（2026-11-22）

**100 req/s 的 Webhook 达标；聚合延迟与积压稳定性未达标。** 保留默认关闭的诊断探针，撤回 Incident 锁读复用候选。生产 Outbox 周期、消费线程及顺序、FR-008 和 SSE 均未变更。

## 环境和结果

串行顺序：off → base → fast → candidate1 → candidate2，全部容量窗口结束之后才跑 Maven。MySQL 8.0.46、RocketMQ 5.5.1、四个读写队列、固定四个消费线程、原业务通知配置与进程内测试发送器。独立库/主题/组；512 字节、10% 重复、三实例分组、5 秒预热、20 秒施压。基线 JAR SHA-256 为 FCD122741D2CE5E7166B4B9179BC84A41FC6ED9B1450CEB4A71E4870D05F9038；候选为 0118B19A342BB8328543CCD5225108147E88142FB3133F965BA1A73901053D3E。各轮配置见 environment.json。

| 组 | Outbox | Webhook P95 ms | 聚合 P95 s | 窗内新增/成功聚合每秒¹ | 停流首次未聚合 |
| --- | ---: | ---: | ---: | ---: | ---: |
| off，仅关逐消息探针 | 500 ms | 32.79 | 10.11 | 90.00 / 57.82 | 681 |
| base | 500 ms | 23.41 | 9.31 | 89.96 / 61.28 | 620 |
| fast | 50 ms | 25.02 | 9.50 | 89.95 / 57.56 | 663 |
| candidate1 | 50 ms | 25.20 | 9.68 | 89.88 / 57.08 | 669 |
| candidate2 | 50 ms | 25.09 | 9.42 | 89.96 / 56.83 | 684 |

¹ 窗内首末积压快照的差量/秒；完整逐秒阶段次数含排空期，另见归档。每轮实收 2000 个 202、1800 条唯一事件，超时后入库、最终未聚合、重复通知任务均为 0。fast、候选两轮的最老未处理事件在末次快照仍有 6.69/6.75/6.91 秒，积压约增加 32–33 条/秒。末次快照已发布未聚合由 base 的 55 增至 fast 的 509；通知队列的任务数/年龄原始采样在 lock-samples.jsonl。单次 off/base 对照未显示可见退化，但不能把差异解释成探针收益或零成本，对照和候选均用相同探针。

## 同一消息的阶段

| 组 | 确认→解码后过滤钩子 P95 | 钩子→监听器 P95 | 监听器→调用业务前 P95 | 事务入口→提交返回 均值/P95/P99/最大（ms） | dispatcher_lock SQL P95 |
| --- | ---: | ---: | ---: | ---: | ---: |
| base | 3.01 ms | 1.240 s | 0.154 ms | 61.41/74.74/81.09/90.58 | 49.73 ms |
| fast | 18.69 ms | 8.452 s | 0.175 ms | 63.59/75.17/81.65/102.64 | 50.39 ms |
| candidate1 | 2.81 ms | 8.366 s | 0.165 ms | 64.21/76.71/82.68/164.76 | 51.20 ms |
| candidate2 | 2.82 ms | 8.277 s | 0.185 ms | 63.39/77.86/90.98/109.11 | 51.94 ms |

RocketMQ 5.5.1 的 PullAPIWrapper 在解码及客户端初步过滤后调用 FilterMessageHook，早于设置最终 found list 及提交消费执行器。钩子用消息对象身份关联同 JVM 单调钟，监听器解析后记录 Topic/Broker/队列/offset、重试次数和业务 eventId；确认以 SEND_OK 返回为准。按同业务 ID 和物理队列键关联，四个开启组各 1800/1800 匹配，无缺失、重复 ACK 或重复投递；确认至钩子反序数为 0/1/2/7，未裁剪。钩子至监听器包括缓存插入及调度，不是纯执行器队列计时。监听器至业务前是日志前边界，不含日志开销；真正的业务入口和事务返回另见 CAP_STAGE。独立连接借出时间未知，tx_begin 包含事务初始化。fast 持锁至提交前 P95/P99 16.17/18.30 ms，提交返回代理段 3.90/4.80 ms。

末段 Broker 总滞后快照 base/fast/候选为 77/279/332/273，单队列进程缓存观测峰值 26/151/143/150。Broker 管理命令约 30 秒调用一次，有启动与 RPC 时间及采样缺口；客户端约每 2 秒采样，以日志时间对照，不把 offset 差与缓存相加。数据确认主要等待在解码后、监听器之前；同时全局锁序列化使成功提交速率低于输入。尚不能区分队列与执行器内部的各子段，也不能把 JDBC 等锁耗时全部当作引擎锁等待。

候选仅复用 Incident 锁内读记录，避免重复 JDBC 锁读，不改变锁顺序；两轮未改善提交吞吐或积压，已撤回。下一步先用锁内业务分段定位较大的 SQL 往返集合，或在核对策略锁全局语义后验证分组并行；不建议继续调快 Outbox、调拉取或盲目加消费线程。

## 复跑和判定

- Java 21：`mvn -o -pl alert-service -am '-Doncall.build.directory=.build-capacity-r7' '-DskipTests' package`。候选运行时另用 .build-capacity-r7-candidate（撤回前的锁读复用版本）。设置 CAP_LOCK_SAMPLE=1、CAP_OUTBOX_SAMPLE=1、CAP_SEED_GATE=business、CAP_MQ_HOME 为本地 RocketMQ runtime、CAP_MQ_JAVA 为本机 Java 17；启动隔离 MySQL 和 RocketMQ 并新建 utf8mb4_bin 库。
- 例：`pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-run.ps1 -BuildDirectory .build-capacity-r7 -SampleStages -SampleOutboxRounds -SampleMqDelivery -Output .local/r7-base -Database oncall_capacity_r7_base -RunId r7base -Rates 100 -RequestsPerMinute 60000 -ConsumeThreadsMin 4 -ConsumeThreadsMax 4 -OutboxDelayMs 500`。off 去掉 SampleMqDelivery；fast 和两轮候选使用 50 及各自的新库、主题和目录。
- 离线 `node scripts/capacity-mq-delivery-summary.mjs .local/r7-base`。逐消息、每秒计数、Broker/客户端位点及原始回归日志在 capacity-round7-aggregation-raw.zip。
- `mvn -o -pl alert-service -am '-Doncall.build.directory=.build-capacity-r7-candidate' '-Dtest=AlertFlowTest,MessagingFlowTest,OwnerRoutingFlowTest,DependencySuppressionFlowTest,MaintenanceSilenceFlowTest,NotificationFlowTest,RecurrenceFlowTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`：73 项通过。真实 MySQL/RocketMQ 用于容量；未做真实 Broker 故障注入，未保留消费语义变更。
- NFR-001：100 档通过；10 档本轮未测。NFR-004：100 档未达标。NFR-003：未验证，未触发长测与 250/500。
