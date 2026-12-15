# 第三轮容量：RocketMQ 消费线程对照

**100 req/s：Webhook 达标，聚合延迟和积压稳定性未达标。** 增加核心线程能够缩短确认至回调的等待，但把部分等待转移到消费事务内。保留可配置参数和容量诊断；不改变生产 1/4 默认值、Outbox 发布、数据库锁、SSE 实现或连接上限。

## 可比条件

同一 JAR：工作区基于 `03cdb86`，SHA-256 `F8B90BA90FA7BDD36EC638DE727F45392D023DD0188281C6DDBC7A9F5B2CCFCF`。Windows 同机；隔离 MySQL 8.0.46，RocketMQ 5.5.1，独立库、Topic 和消费组，均为 4 个读写队列；应用测试通知发送器，无外部通知。默认 Outbox 500 ms，JVM 256 MiB 初始堆 / 1024 MiB 最大堆。放宽压测 IP 限流为 60000/min（产品默认 1500/min）。512 字节、10% 重复、三实例分组、每档 5 秒预热和 20 秒采样；运行顺序如下，Maven 回归在全部容量窗口之后开始。

## 结果

| 顺序 / 配置 | 10 档 Webhook / 聚合 P95（ms） | 100 档 Webhook / 聚合 P95（ms） | 100 档窗口内 202/s | 停流首次未聚合 |
| --- | ---: | ---: | ---: | ---: |
| base1 · 1/4 | 28.11 / 538.22 | 23.79 / 14649.17 | 99.90 | 684 |
| two1 · 2/2 | 28.79 / 548.12 | 24.07 / 10521.00 | 99.90 | 546 |
| four1 · 4/4 | 35.33 / 570.10 | 24.45 / 9532.82 | 99.95 | 534 |
| four2 · 4/4 | 28.99 / 560.15 | 23.66 / 9123.57 | 99.95 | 499 |
| two2 · 2/2 | 28.57 / 541.02 | 23.96 / 9871.01 | 99.90 | 583 |
| base2 · 1/4 | 28.77 / 564.15 | 23.36 / 12993.64 | 99.95 | 657 |

全部 100 档每轮收到 2000 个 202，匹配 2000 条投递、200 条重复和 1800 条唯一告警；666 个 Incident 包含多个实例，通知任务无重复；超时后入库、202 无投递及最终未完成均为 0。4/4 两轮 2 秒采样中的积压分别从 92 升至 460、94 升至 428，最老未处理约 5.13/4.76 秒，停流后 10.82/9.73 秒内排空。不能用排空后的完整对账替代持续窗口趋稳。

| 运行 | 四段 P95（ms）：入库→认领 / →确认 / →回调 / →提交 | 回调完成/s¹ | 锁查询 P95（ms） | 事务 P95/P99（ms） | 单队列缓存峰值 |
| --- | --- | ---: | ---: | ---: | ---: |
| base1 | 3216 / 3 / 11448 / 15 | 57.35 | 0.60 | 14.66 / 371.90 | 89 |
| two1 | 3427 / 3 / 6955 / 29 | 63.80 | 11.36 | 29.68 / 477.45 | 60 |
| four1 | 3539 / 3 / 5829 / 270 | 66.06 | 162.23 | 270.93 / 507.83 | 55 |
| four2 | 2880 / 3 / 6125 / 260 | 66.90 | 130.74 | 259.84 / 546.01 | 60 |
| two2 | 3324 / 4 / 6658 / 31 | 63.77 | 11.19 | 28.46 / 445.32 | 80 |
| base2 | 2669 / 3 / 10510 / 14 | 58.25 | 0.60 | 14.36 / 327.16 | 95 |

¹ 从容量窗口内首末客户端快照计算；它包含该客户端同 Topic 的回调，不是端到端 202 速率。实测核心/最高活跃回调分别为 1/1、2/2、4/4；本地 5.5.1 客户端字节码显示并发执行器使用无界队列，积压不会仅凭较大的 max 扩容。一次 four1 停流附近的 RocketMQ `consumerProgress` 显示四个 Broker 末端位点 518/518/517/517，提交位点 495/494/494/494、差 23/24/23/23，报表在途总计 93；这不是全过程 Broker 位点序列，不用于其他轮次推断。应用约每 2 秒记录本地进程队列提交位点和缓存（含正在执行回调的消息）。未直接测到单消息「拉取完成→回调」；Broker 到回调仍包含拉取和客户端等待。锁 SQL 包含 JDBC 往返，不等同引擎等待；未取得可比较的逐阶段连接池等待或引擎行锁采样。

阶段端点按共同事件 ID 配对；入库和 processed_at 属于提交前代理点，commit 标记在消费事务返回之后。端到端表按独立事件的 receive→processed 分布计算，不相加分段 P95。下一步应剖析 `dispatcher_lock` 持锁时间、数据库提交慢尾及连接池等待，并持续采集 Broker/客户端位点；**先不要加线程或降低锁粒度**。同步 Broker 确认只有 3–4 ms，当前证据不足以优先改发布路径。

## 判定和复跑

- NFR-001：10 和 100 档通过。NFR-004：10 档通过，100 档六轮均未达标。NFR-003：500 req/s 未验证，100 档聚合不稳定未触发延长窗口、250 或 500 档。
- 原始结果：`capacity-round3-aggregation-raw.zip`。每轮包含环境、逐请求/告警/投递、最老任务年龄、日志和每秒阶段计数。各轮应用日志原位在 `.local/capacity-r3/`。
- Java 21：`mvn -o -pl alert-service -am '-Doncall.build.directory=.build-capacity-r3' '-DskipTests' package`。启动回环隔离 MySQL 与 `scripts/rocketmq-local.ps1 -Action start`，随后 `pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-mq-matrix.ps1 -Output .local/capacity-r3-repeat -RunId r3repeat`。数据库账户需要创建独立库，密码可通过 `CAPACITY_DB_PASSWORD` 传入。
- 汇总：`node scripts/capacity-mq-summary.mjs .local/capacity-r3-repeat/base1 100`；Broker 位点使用 5.5.1 管理工具的 `consumerProgress -n 127.0.0.1:19876 -g oncall-capacity-r3four1-consumer`。
- 回归使用 `mvn -o -pl alert-service -am '-Doncall.build.directory=.build-capacity-r3' '-Dtest=AlertFlowTest,MessagingFlowTest,DependencySuppressionFlowTest,MaintenanceSilenceFlowTest,NotificationFlowTest,RecurrenceFlowTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`，63 项通过。
