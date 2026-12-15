# 首轮容量验收 · 2026-11-21

## 判定

| NFR | PRD 阈值 | 本轮结果 |
| --- | --- | --- |
| 001 | Webhook P95 <300 ms | **通过（最高稳定档 100 req/s）**：P95 23.20 ms。250 档 P95 4745.52 ms，不达标。 |
| 003 | 持续接收 ≥500 req/s | **未达标**：最高完成固定窗口为 100 req/s，窗口内 202 速率 99.90/s。250 档退出，500 档未执行。 |
| 004 | 聚合 P95 <2 s | **未达标（100 档）**：4.914 s；默认低载为 0.538 s。两个完整档均无最终未完成事件。 |
| 006 | 诊断创建到首个有效 SSE 事件 <3 s | **通过（受控无知识路径，单样本）**：616.35 ms 到 RETRIEVING，排除心跳和 QUEUED。真实模型和繁忙队列 **未验证**。 |
| 007 | ≥500 个持续 SSE 连接 | **未达标**：64 路各收到两次心跳，第 65 路 503。500 路 **未验证**；不扩大未经测量的连接预算。 |

## 环境与复跑

Windows 同机回环；AMD Ryzen 7 8745H、16 逻辑线程、约 19.81 GiB RAM。Java 21.0.12（应用 `-Xms256m -Xmx1024m`），Node 22.23.2，MySQL 8.0.46（隔离库、`utf8mb4_bin`），RocketMQ 5.5.1（每轮单独 Topic 和消费组，4 读/写队列）。应用按当前工作区构建，归档的 `environment.json` 保存 HEAD 与 JAR SHA-256。真实依赖：MySQL、RocketMQ、HTTP；受控依赖：通知主发送器是仅测试类路径加载的 JVM 内替身，模型关闭。Flyway 从空库应用至 V49，健康检查为 UP。输出 JSON 包含每次运行迁移、配额和配置。

默认 HTTP 每 IP 每自然分钟 1500 次；诊断最多 20 个活动任务、每 Incident 每小时 10 次，SSE 全局 64；Outbox 每轮最多 100 条，默认固定延迟 500 ms，Hikari 上限 10。升档仅把 HTTP 限流放宽到 60000/min；复测另把 Outbox 调至 50 ms。生产默认不变。会话容量、告警来源和数据库独立于现有业务；启动器不会清除旧数据。

PowerShell 从项目根目录运行（先准备本地 RocketMQ，启动隔离 MySQL，按命令里的名字预建独立空库；密码由 `CAPACITY_DB_PASSWORD` 提供）：

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn -o -pl alert-service -am '-Doncall.build.directory=.build-capacity' '-DskipTests' package
pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/rocketmq-local.ps1 -Action start
pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-run.ps1 -Phase webhook -Database oncall_capacity_20261121 -RunId 20261121a -Output .local/recheck/default -Rates 10
pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-run.ps1 -Phase webhook -Database oncall_capacity_20261121 -RunId 20261121b -Output .local/recheck/raised -RequestsPerMinute 60000 -Rates '100,250,500'
pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-run.ps1 -Phase webhook -Database oncall_capacity_tuned -RunId 20261121c -Output .local/recheck/tuned -RequestsPerMinute 60000 -Rates '100,250,500' -OutboxDelayMs 50
pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-run.ps1 -Phase sse -Database oncall_capacity_sse_final -RunId 20261121t -Output .local/recheck/sse
```

## Webhook 与聚合

固定 512 字节 JSON，逐请求 HMAC、新 nonce；每 10 个请求有一次合法重复业务投递，三实例一组。每档 10 req/s 预热 5 秒，开环采样 20 秒；每档按样本错误率 >10%、800 个在途或积压 >5000 退出，停流最多观察约 45 秒。客户端使用单 Node 进程，5 秒请求超时；调度延迟另存。HTTP 指标从调用 fetch 到读完 202 响应体，含连接与客户端读取开销。聚合用入库的 `alert_event.received_at` 到同一消费事务内写入的 `processed_event.processed_at` 估计提交区间，并核对 Incident 关联（前者在入库事务内、后者略早于消费事务提交，并非两个精确提交时刻）。未完成单列，P95 保守处理为排序末端。

| 配置 / 施加 req/s | 202 / 发送；窗口内 202/s | Webhook P50 / P95 / P99（ms） | 聚合 P95（ms） | 首次停流查询积压 / 排空上界 / 最终未完成 |
| --- | --- | --- | --- | --- |
| 默认 / 10 | 200 / 200；10.00 | 25.76 / 29.89 / 33.45 | 538.28 | 0 / 0.053 s / 0 |
| 提升限流 / 100 | 2000 / 2000；99.90 | 14.85 / 23.20 / 25.76 | 4913.84 | 336 / 6.558 s / 0 |
| 提升限流 / 250 | 1465 / 1779；137.64，7.11 s 退出 | 2274.62 / 4745.52 / 4950.58 | 33283.38 | 1461 / 41.558 s / 0 |
| Outbox 50 ms / 100 | 2000 / 2000；99.95 | 15.03 / 23.72 / 26.41 | 4278.21 | 292 / 5.443 s / 0 |
| Outbox 50 ms / 250 | 1379 / 1754；136.00，7.01 s 退出 | 2206.72 / 4728.53 / 4952.98 | 32736.47 | 1403 / 41.683 s / 0 |

正式各档所有 202 均匹配投递记录，每个已聚合 Incident 恰有一个通知任务。250 档的 314/375 次客户端超时也全部在数据库找到投递记录，不能当作未提交，更不能计作 202。重复记录分别为 20、200、177、200、175；新事件分别为 180、1800、1602、1800、1579。100 档已形成队列；缩短 Outbox 调度虽降低积压及聚合 P95，仍不足以消除串行逐条发布/消费链路的吞吐限制。250 档驱动调度 P95 小于 11 ms，客户端开环能施加负载，HTTP 与下游同时退化。单来源事务行锁和 Outbox 每事件认领属于代码中可见的串行点；本轮未做锁等待剖面，不能将贡献精确归因，也不能由同机短跑外推生产吞吐。

## SSE 稳定与生命周期

先真实 POST 一次诊断，无知识、未推理，收到 RETRIEVING 后自然完成为 PARTIAL。另用当前隔离库中的诊断夹具，比较 12 秒应用空载与 12 秒 64 路空闲订阅，再向全部注入业务事件。注入到可见 P95 491.76 ms；预先等待 12 秒的夹具不用于 NFR-006 判定。

- CPU（占单核）约 8.3% → 53.0%；采样 RSS 441–500 MB → 494–512 MB，OS 线程 97–103 → 175–178。MySQL 全局 Queries/s 约 62.5 → 916.4；各采样连接池等待为 0、上限 10，不能据此排除短时等待。
- 超限 503、续传、终态回放、不读 3 秒后恢复、Bearer 撤销后约 492 ms 断流及重连 401 均验证。断开后槽位重获约 18.06 s（含观测和轮询）；不是即时回收。轮询开销随订阅数增加，未冒险尝试 500 路。

## 原始结果

原始 JSON 归档为 `capacity-first-pass-raw.zip`（体积过大且可由上文命令完全复现，未入库），包含每轮环境、逐请求样本、对账事件和队列/排空快照、SSE 采样数据与初次预检失败。早期无 Topic 路由的尝试最终 180 个未聚合，未用于容量判定；首次 SSE 用例先装夹具触发诊断队列 429，修正顺序后复验。应用/Broker 启动日志及未压缩 JSON 在本机 `.local/capacity-20261121/`。
