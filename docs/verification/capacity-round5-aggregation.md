# 第五轮：通知复核与聚合容量（2026-11-22）

**100 req/s 下 Webhook 达标，聚合仍未达标。** 使用 MySQL 8.0.46、RocketMQ 5.5.1、固定 4 线程、四读写队列、独立 Topic/消费组/库和同机 JVM 内通知替身。预热 5 秒、采样 20 秒、512 字节、10% 重复、三实例分组，Outbox 500 ms、每 IP 60000/min 压测限流；通知发送间隔仍为 3 秒。Maven 回归在容量窗口后运行。

| 场景 | Webhook P95 前→后 | 聚合 P95 前→后 | 停流首次未聚合前→后 | 末次窗口采样最老未聚合前→后 |
| --- | ---: | ---: | ---: | ---: |
| 业务配置，无种子 | 24.67→23.51 ms | 12.50→8.14 s | 683→576 | 6.82→5.91 s |
| 初始开放，300 待发种子 | 24.08→27.43 ms | 14.21→10.34 s | 811→667 | 8.05→6.74 s |
| 强制限流，300 待发种子 | 23.90→23.92 ms | 9.32→9.21 s | 633→635 | 6.43→6.53 s |

开放仅指初始可发，之后仍按同一间隔开关；强制限流把第一次允许时刻设为十分钟后，仅为隔离机制的对照。两个对照均无预置 SUPPRESSED；有实际静默与抑制的行为另由回归验证。每组客户端实收 2000 个 202，采样窗内约 99.90–99.95/s，对账 1800 条唯一事件、200 次重复，超时后入库、最终未聚合和重复通知均为 0。采样内积压增长，不能用停流排空代替稳态。

## 通知与位点证据

近似 20 秒窗内，业务开放/限流事务 7/30→7/33 次，300 种子的初始开放组 6/28→7/32，强制限流 0/39→0/39。开放事务最大读行数分别 424/646→32/32；候选实测每事务检查 1 条候选，这不等同 SQL 次数。开放组最大锁返回至事务返回 535→14.46 ms，业务组 501→9.12 ms；强制限流最大 1.87→1.91 ms。CAP_NOTIFY 记录 JDBC 门闩调用、事务返回代理、读取行数、逐任务策略检查数、状态转换及认领耗时；未测策略检查内部精确 SQL 次数。CAP_SEND 为真实调用替身的计时，开放对照窗口 6→7 次，发送 P95 约 0.011→0.011 ms。停止后的待发/已发数量业务组 673/11、开放组 971/13、限流组 984/0，前后相同；按应用日志最后写入时间估算，最老待发分别为 34.48→31.25、40.77→37.15、34.80→36.70 秒。各轮停流时间不同，年龄不是同一绝对窗口，业务通知队列本身不稳。

性能模式按连接 ID 和采样时间重叠匹配 CAP_NOTIFY/CAP_TX。全轮开放基线捕捉的 5 条策略门闩等待边均能关联到通知事务；dispatcher_lock 边从 162 降至 136，候选没有捕捉到通知阻塞边。业务组 4 条通知阻塞边也可匹配。1 秒快照不能证明零等待或逐事件完整锁链；JDBC 锁调用时间包含网络、调度与引擎等待。原始日志留有慢事务。

每约 2 秒的 CAP_MQ 是客户端提交位点、缓存及回调计数；Broker 管理命令约 30 秒一次，含数秒执行窗口，不能与同毫秒客户端值等同，保留实际起止和缺口。开放对照后段快照的 Broker 总位点差从 578 降至 307，不与客户端缓存相加。开放组入库→认领 P95 从 4.65 变为 5.11 秒，确认→回调从 9.57 降至 5.09 秒；业务组分别 5.32→4.54、6.98→3.63 秒。剩余瓶颈是两段排队：先查 Outbox 批次边界与认领空档，再细化拉取→回调。现有位点快照不能精确拆分后者。

## 保留改动、回归及复跑

已抑制任务按 ID 游标每轮最多查 32 条，末尾回绕；开放时按创建时间和 ID 取最多 32 条到期候选，逐一完整判定，被抑制或已恢复的候选不会挡住后续。发送资格仍在认领事务提交时成立；不改发送间隔、线程默认值、SSE 或 Outbox。H2 73 项通过；MySQL 依赖和并发回归 8 项、独立新库静默回归 5 项通过，含抑制队首后认领逾期重试。合用同一 MySQL 库的首跑有一条权限测试返回 401 而非 403，静默套件用空库复跑通过。

- Java 21：`mvn -o -pl alert-service -am '-Doncall.build.directory=.build-capacity-r5-candidate' '-DskipTests' package`。基线目录是 `.build-capacity-r5-base`（仅加同一采样、尚无候选改动）。每组 environment.json 含 JAR SHA 和启动配置。
- 启动项目 RocketMQ 和隔离 MySQL、预建各自 utf8mb4_bin 库；设置 CAP_LOCK_SAMPLE=1、CAP_MQ_HOME 为项目 RocketMQ runtime 路径、CAP_MQ_JAVA 为 Java 17。分别以 CAP_SEED_GATE=business/open/limited 运行：`pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-run.ps1 -BuildDirectory .build-capacity-r5-candidate -SampleStages -Output .local/r5-newopen -Database oncall_capacity_r5_newopen -RunId r5newopen -Rates 100 -RequestsPerMinute 60000 -ConsumeThreadsMin 4 -ConsumeThreadsMax 4`。每组换新库/RunId/目录；测量顺序为基线业务/开放/限流，再候选同顺序。
- 常规测试用同构建目录加 `-Dtest=AlertFlowTest,MessagingFlowTest,OwnerRoutingFlowTest,DependencySuppressionFlowTest,MaintenanceSilenceFlowTest,NotificationFlowTest,RecurrenceFlowTest -Dsurefire.failIfNoSpecifiedTests=false test`；MySQL 分别用 `-Dspring.profiles.active=mysql -Dtest=DependencySuppressionFlowTest`（P1_TEST_DB_URL/USER/PASSWORD）及 `-Dtest=MaintenanceSilenceFlowTest`（maintenance-test.datasource.url/username/password），两套用新库。
- NFR-001：100 档通过（此前 10 档通过，本轮未测）。NFR-004：100 档未达标。NFR-003：未验证；未触发长测和 250/500 档。原始样本见 `capacity-round5-aggregation-raw.zip`。
