# 第二批独立 SSE 实测 · 2026-11-21

64 路前后两版均通过。改进版满载 MySQL 全局查询量下降 41.8%，应用 CPU 从单核的 56.44% 降到 45.65%，四路同时断连后全部重连所需时间下降 78.8%。

## 64 路对照

| 指标 | 基线 | 改进 |
| --- | ---: | ---: |
| 空载 MySQL Queries/s | 61.10 | 65.13 |
| 满载 MySQL Queries/s | 915.91 | 533.30 |
| 满载 MySQL SELECT/s | 884.87 | 503.01 |
| 满载应用 CPU（占单核） | 56.44% | 45.65% |
| 满载应用 RSS 采样范围（十进制 MB） | 462.50–503.04 | 476.90–515.07 |
| 满载应用 OS 线程采样范围 | 170–172 | 171–174 |
| SSE 首个 QUEUED P95（ms） | 93.59 | 134.27 |
| 批量注入到收到 GENERATING P95（ms） | 502.88 | 419.98 |
| 四路同时断连至全部重连（s） | 18.13 | 3.84 |
| Bearer 撤销至 EOF（ms） | 488.13 | 485.62 |
| 单次真实 POST 至首个有效事件（ms） | 639.03 | 1147.62 |

两版的第 65 路均返回 HTTP 503 和 `DIAGNOSIS_STREAM_BUSY`。四路重连分别使用查询参数和 `Last-Event-ID` 合并游标，重连后只收到终态事件。其余 60 路依序收到 QUEUED、GENERATING、CANCELLED，合计 64 路正常收到终态并 EOF。查询游标回放与终态游标空回放均通过。撤销 Bearer 后注入进度事件，原连接未收到该事件，重连返回 401。暂停读取 3 秒的客户端恢复后按序收齐事件，此用例覆盖客户端暂停，写侧发生背压的程度未知。两版夹具清理通过。

改进版满载三个采样点均为 64 个活跃槽位，终态全部结束后回到 0。满载窗口约 122.53 次事件分页/秒、58.60 次鉴权与范围复核/秒。两版 Hikari 上限为 10，采样点 pending 和 timeout 均为 0。

## 改动与测量口径

- 保留 500 ms 事件分页轮询，空页时将鉴权和范围复核改为每 1 秒到期后检查。发送事件前复核，心跳从 10 秒缩短到 2 秒，便于写入时发现断开的连接并回收槽位。新增活跃槽位、拒绝、分页和权限复核四个 Actuator 指标。
- Windows 同机串行，回环端口 18130，真实 MySQL 13328 与 RocketMQ 19876，使用两个预建隔离库。JVM 均为 `-Xms256m -Xmx1024m`，HTTP 1500 请求/分钟，诊断 worker 开启，模型关闭，通知使用进程内测试实现。每版各有约 12 秒空载和 12 秒满载窗口，满载期间 64 路都保持订阅。
- 单次真实 POST 走无知识诊断路径，首个有效事件均为 RETRIEVING，最终均为 PARTIAL。改进版该样本更慢，两次均低于 3 秒。稳定性与真实模型耗时需要更多样本。批量注入延迟包含夹具写入（基线 86.02 ms，改进 60.52 ms），MySQL 速率来自实例全局计数器，断连恢复以 250 ms 间隔尝试重连。
- 本轮保留生产入口的 64 路上限。满载仍有约 533 次/秒 MySQL 查询，且单次真实 POST 的首事件耗时上升。现有样本只支持 64 路结论，500 路真实稳态未验证。
- 独立 Maven 构建、Node 语法及离线自检通过。诊断回归 `DiagnosisFlowTest` 通过 39 项。

## 产物与复现

- 原始 JSON 与环境记录归档：`capacity-sse-r2-raw.zip`（311 MB，按下方命令可完全复现，故不入库）。
- 基线原始 JSON 与环境：`.local/capacity-r2/sse-base/sse.json`、`.local/capacity-r2/sse-base/environment.json`（本机运行时产物）。
- 改进原始 JSON 与环境：`.local/capacity-r2/sse-opt/sse.json`、`.local/capacity-r2/sse-opt/environment.json`（本机运行时产物）。

从 `.build-capacity-r2-base` 取得原始 SSE 类，替换进改进版 JAR 的副本，生成 `.build-sse-r2-control`。逐条比对两个 ZIP 的条目 CRC，只有 `DiagnosisEventStream.class` 不同。基线 SHA-256 为 `115FF9D2BB8179977B39E2D6CDBDAF07DADE938C18DDC20DDCA8D56A8AD4B24D`，改进版为 `6C187D5402804214578028C3359634A428E7567458C5787E10084E5E5A48CB97`。

```powershell
mvn -o -pl alert-service -am '-Doncall.build.directory=.build-sse-r2' '-DskipTests' package
node scripts/capacity-sse.mjs --self-test
pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-run.ps1 -Phase sse -BuildDirectory .build-sse-r2-control -Database oncall_capacity_r2_ssebase -RunId r2ssebase -Port 18130 -Output .local/capacity-r2/sse-base
pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/capacity-run.ps1 -Phase sse -BuildDirectory .build-sse-r2 -Database oncall_capacity_r2_sseopt -RunId r2sseopt -Port 18130 -Output .local/capacity-r2/sse-opt
```

复测时为 `-Output` 使用新的目录，并串行执行两版。
