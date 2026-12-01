# OnCall Copilot

面向Java微服务的运维告警助手，业务规格见根目录PRD V2.0。当前部署为Maven common模块与单Spring Boot应用，已形成告警接入、Incident、知识检索、受控诊断、人工审批/工单、恢复验证及复盘回灌的本地业务切片，尚未完成完整MVP验收。**当前完成度以[PRD 完成度量化评估](docs/PRD-COMPLETION-REPORT.md)为准**（`docs/REQUIREMENTS-AUDIT.md` 是 2026-11-13 的历史口径，多项判定已被源码复核推翻）。全部文档入口见[文档索引](docs/README.md)。

后端Java21 / Spring Boot3.5.16，前端Vue3 / TypeScript / Vite，Node通过nvm使用根目录.nvmrc版本22.23.2；终端优先PowerShell7。本机使用phpStudy Pro MySQL8.0.12，应用使用oncall专用库和账号，凭据在被忽略的.env中，管理员密码不保存。

## 已实现

- 原始字节HMAC、时间窗和持久化nonce；单条Generic及最多100条SkyWalking整批校验/事务接入。
- 业务幂等、环境/集群/命名空间/服务/告警名聚合；版本控制、时间线及源恢复水位。
- RocketMQ5.5.1真实发布/消费，Outbox短事务租约认领、事务外发送、稳定eventId和同消费组幂等。
- 发布重试/死信、消费毒消息隔离、管理员原因审计重放；消费事务与MySQL会话锁等待时限。
- Incident同事务生成去重通知任务；企业微信官方HTTPS通道、跨实例频控、重试、DLQ及送达不确定停发。
- 中文事件工作台：内存Bearer会话认证、权限作用域、筛选分页、详情、关联告警、认领/调查/缓解。
- MySQL迁移治理：InnoDB、外键、会话UTC，保持phpStudy全局默认配置不变。

**本机企业微信自动通知已获授权开启。** 真实群收件与自动链路已验证；10条历史测试通知保留为SUPPRESSED，没有补发。SkyWalking协议和签名代理已实现，真实OAP对接尚需运行对应监控环境。

## 启动（PowerShell7）

本机.env和MQ运行依赖已准备。启动Broker并检查状态：

~~~powershell
./scripts/rocketmq-local.ps1 -Action start
./scripts/rocketmq-local.ps1 -Action status
~~~

首次在其他环境准备依赖可执行./scripts/prepare-rocketmq.ps1，首次建库执行node scripts/setup-mysql.mjs（管理员密码只在本机交互输入）。已有库/账号或.env时初始化会停止，不覆盖。Broker使用本机已有JDK17，可通过-JavaHome指定路径；应用仍使用Java21。

启动后端；如8080已有服务，可选择独立端口：

~~~powershell
$env:SERVER_PORT = '18085'
./scripts/dev.ps1 -Profile mysql
~~~

另开PowerShell7终端启动前端，代理目标与后端端口一致：

~~~powershell
nvm use 22.23.2
$env:ONCALL_BACKEND_URL = 'http://127.0.0.1:18085'
cd oncall-web
npm ci
npm run dev
~~~

登录用户名admin或operator，对应密码在本机.env查看。operator默认仅有dev/order-service作用域。凭据不写localStorage或Cookie，刷新后重新登录。

dev.ps1会读取.env，已有进程环境变量优先。本机.env已选择真实rocketmq模式；若只运行H2快速模式，可执行./scripts/dev.ps1 -Profile local，该脚本显式选择local消息传输，避免不同数据库误用同一MQ消费组。消息组相同的应用实例必须连接同一权威数据库；隔离测试使用独立Topic和消费组。

## 演示和验证

向运行中的后端发送签名Generic告警：

~~~powershell
. ./scripts/load-env.ps1
$env:ONCALL_API_URL = 'http://127.0.0.1:18085'
node scripts/demo-alert.mjs
~~~

自动验证：

~~~powershell
mvn '-Doncall.build.directory=.build-verification' spotless:check verify
# 可选：同时执行3项真实MySQL非破坏性检查
. ./scripts/load-env.ps1
$env:ONCALL_MYSQL_RELIABILITY_TEST = 'true'
mvn spotless:check verify
node scripts/smoke.mjs --mysql --rocketmq --stress
# 专项环境本机已准备；其他机器首次需node scripts/setup-mq-validation.mjs
node scripts/mq-reliability.mjs
~~~

专项环境使用独立oncall_mq_validation账号/库、Topic和消费组；配置在.env.mq-validation。测试数据采用随机服务标识，不截断业务表。实际结果、覆盖率与限制见[验证记录](docs/VERIFICATION.md)，启动/消息可靠性细节见[消息文档](docs/MESSAGING.md)。

日常回归用低噪声入口（日志落盘，控制台只回显统计与失败根因）：

~~~powershell
./scripts/test-quick.ps1                     # 全量后端
./scripts/test-quick.ps1 -Changed            # 只跑 git 改动影响到的测试类
./scripts/test-quick.ps1 -Test DiagnosisFlowTest,MarkdownChunkerTest
./scripts/test-quick.ps1 -Suite all -Plan    # 只看将要执行的命令
~~~

每次运行写入`.local/test-quick/<时间戳>/`（backend.log、summary.txt），默认保留最近20轮。构建目录固定`.build-quick`，与正在运行的后端target隔离。前端`npm run test`与e2e需在终端直接运行：应用内执行环境禁止子进程捕获管道时会报`spawn EPERM`。Mockito内联mock依赖JVM self-attach，受限环境会报`Could not initialize plugin: MockMaker`，需在完整权限终端重跑。

## 通知与SkyWalking

通知默认关闭，企业微信配置和任务状态见[通知文档](docs/NOTIFICATIONS.md)。本机已抑制历史测试任务并开启正式通知，新环境仍默认关闭。

SkyWalking官方Webhook仅支持静态headers，本机代理使用独立Bearer令牌接收，再转成后端动态HMAC。启动前运行. ./scripts/load-env.ps1，并设置ONCALL_SKYWALKING_BACKEND指向后端，然后运行node scripts/skywalking-forwarder.mjs。其入口为127.0.0.1:18082/skywalking，仅适合同机可信集成。协议/服务映射限制见[SkyWalking文档](docs/SKYWALKING.md)。

## 当前边界

Gateway、Nacos、Seata、Redis 经逐组件论证后**主动不引入**（Redis 仅在 SSE 需多实例时作为唯一例外），理由见 [ADR-0001](docs/ADR/0001-architecture-style.md)；数据访问保留 JdbcTemplate，不引入 ORM，理由见 [ADR-0002](docs/ADR/0002-data-access-technology.md)。真正的结构缺口是模块边界、状态机收敛、一致性断链与可观测空白四项，目标形态见[架构目标](docs/ARCHITECTURE-TARGET.md)，分阶段执行见[重构计划](docs/ARCHITECTURE-REFACTOR-PLAN.md)。

功能层面仍未完成：知识检索质量评测的多策略对比、知识评测 API、DLQ 重放与运营指标 API、UI-02/09/10 三个页面、诊断多轮重规划、token 成本台账、Nacos 配置项。普通接口不能直接进入 RESOLVED/CLOSED。MQ 为单机开发配置，未完成生产高可用、灾备或容量验收，不能把功能测试结果写成生产性能结论。

接口见[API](docs/API.md)，现状设计见[架构](docs/ARCHITECTURE.md)，后续任务见[路线图](docs/ROADMAP.md)，全部文档入口见[文档索引](docs/README.md)。停止本项目MQ可执行./scripts/rocketmq-local.ps1 -Action stop，不影响其他服务。

## 数据库注释与字段字典

本机oncall库的33张项目表、279个字段已补齐中文注释，涵盖状态、计数、幂等、租约及UTC时间口径，详见[数据库字段字典](docs/database/SCHEMA.md)。MySQL专属V6/V7迁移仅补充元数据，历史迁移不变；flyway_schema_history继续由框架管理。

## 知识库（I2第一切片）

重新启动后端并刷新前端后可从侧栏或移动端顶部进入“知识库”。admin可上传Markdown、查看历史版本/切片、审核发布和删除；operator只能读取授权范围。上传只表示持久化，异步切片完成后为CHUNKED，草稿需审核发布才进入关键词检索。新版本发布前旧版保持有效，删除立即不可检索。页面根据实际配置展示可用检索策略。

当前仅支持JSON携带Markdown正文（.md、512KB/200000字符），正文按纯文本展示、不执行HTML和命令。详见[知识库文档](docs/KNOWLEDGE.md)。真实MySQL/浏览器演练：node scripts/knowledge-smoke.mjs（需先有alert-service/.build-knowledge的exec包和前端依赖）。V8/V9迁移新增知识表和注释；现在33张项目表279字段都有中文注释。

## 向量适配与混合检索

本机已部署 Milvus v2.6.14（Docker standalone）及 Ollama，真实 MySQL + qwen3-embedding:0.6b（1024维）+ Milvus 全链路已通过索引 READY、Dense/Hybrid-RRF、草稿排除、权限与引用行号、删除补偿验收。测试资源已清理，验收记录留存于本地 `docs/verification/vector-real-smoke.json`（执行产物，不入库）。本机 `.env` 已开启 `ONCALL_VECTOR_ENABLED=true`；其他环境默认仍关闭，本机企业微信已获授权开启。

上传文档需完成切片、人工发布并创建向量索引；只有 READY 且模型/修订/维度/集合匹配的已发布版本参与向量召回。已存在文档不会自动补建索引。详见[连接器](docs/VECTOR-CONNECTORS.md)、[索引任务](docs/VECTOR-INDEXING.md)和[检索策略](docs/RETRIEVAL.md)。链路通过不代表语义召回质量达标，固定数据集评测仍待后续完成。

## 本机模型部署与提供方切换

本地模型为 qwen3-embedding:0.6b 与 qwen3:1.7b，当前使用 CPU 推理。Embedding、LLM 均可独立选择 LOCAL/EXTERNAL；外部 API 需配置自己的 HTTPS 端点、模型和密钥，未执行真实外部 API 调用。LLM 适配器已可用，Incident 诊断/SSE 已完成，实时工具与工单闭环尚待开发。

在 Docker Desktop Linux 引擎就绪后运行：

~~~powershell
./scripts/ollama-local.ps1 -Action start
./scripts/milvus-local.ps1 -Action start
./scripts/verify-local-models.ps1
node scripts/vector-real-smoke.mjs
~~~

Milvus 健康检查为 `http://127.0.0.1:19091/healthz`，REST 为 `http://127.0.0.1:19530`，仅绑定本机。MinIO 官方容器标签已失效，启动脚本使用同版本官方二进制与 SHA256 构建本地依赖镜像。详细来源、运行维护及切换说明见[模型部署说明](docs/MODEL-PROVIDERS.md)。停止 Milvus 使用 `./scripts/milvus-local.ps1 -Action stop`，保留数据。脚本不会自动重启 Windows。
## Incident AI 辅助诊断

在事件详情选择「AI 诊断」，核对上下文后手动开始。异步任务保存不可变快照、模型/Prompt/知识版本与结构化报告；SSE展示排队、检索、生成与终态，刷新后可查看历史。支持幂等提交、取消、新会话重试以及「有帮助/不准确/证据不足」反馈。知识不足时返回 PARTIAL，不调用模型推断根因；引用撤回或权限失效后隐藏报告。

本机已完成真实 MySQL + Milvus + Ollama + 浏览器联调以及隔离离线端点失败、重复提交、知识撤回验收。仅供人工排查，不执行修复命令，本机企业微信已获授权开启。后端215项测试、前端31项单测和15项浏览器测试通过。使用与接口见[诊断说明](docs/DIAGNOSIS.md)，真实验收记录留存于本地 `docs/verification/diagnosis-real-smoke.json`（执行产物，不入库）。
## 诊断评测

固定8案题库和自动评测脚本已完成首轮本地模型基线，硬检查8/8通过；概念覆盖为规则启发式，诊断语义质量仍需人工复核。运行 `node scripts/diagnosis-eval.mjs`，详见[评测说明](docs/DIAGNOSIS-EVALUATION.md)与本地留存的结果报告 `docs/evals/results/diagnosis-eval-latest.md`。
三轮重复评测与基线比较已完成：24次案例检查23次通过，保留1次结构化报告拒绝，未宣称全部稳定。运行 `node scripts/diagnosis-eval-repeat.mjs --trials 3`；详见[使用说明](docs/DIAGNOSIS-REPEAT-EVALUATION.md)，三轮分析留存于本地 `docs/evals/results/diagnosis-repeat-analysis.md`。
结构化诊断已升级Prompt v2，细分12类安全失败码并限定真实引用；新三轮24/24硬检查通过，旧失败完整保留。详见[校验说明](docs/DIAGNOSIS-REPORT-VALIDATION.md)，新版结果留存于本地 `docs/evals/reliability-v2/analysis.md`。本轮239项后端、33项前端单测及15项浏览器测试通过，本机企业微信已获授权开启。
## 正式通知运行状态

本机后端与RocketMQ已启动，后端地址 `http://127.0.0.1:8080`。新Incident自动触发企业微信；历史10条测试通知保留为SUPPRESSED且不能重试。查看/停止/启动项目后端使用 `scripts/backend-local.ps1 -Action status|stop|start`；构建前先停止本项目后端以释放应用包。切换证据与使用说明见[通知文档](docs/NOTIFICATIONS.md)。

正式通知开启时，共享业务库的合成告警smoke会提前拒绝执行，以免由正在运行的正式worker发送测试通知；诊断评测继续使用隔离H2。
## 只读工具与证据

已接入六类工具协议及统一Evidence、固定安全采集计划、执行审计和SSE。真实本机JVM/健康/构建版本可读，Trace/日志外部源未配置时明确返回NOT_CONFIGURED。新诊断可查看“只读工具证据”和来源；细节见[只读工具说明](docs/READONLY-TOOLS.md)。本机工具已开启，企业微信正式通知保持开启，隔离验证未新增群消息。当前仍不是完整自主选工具Graph或工单闭环。
## 业务监控接入更新（2026-11-13）

新增受控 HTTP 请求速率、5xx 错误率、P99 时延，统一指标目录/单位/值域、环境标签隔离，并修复恢复规则采样间隔透传。演示服务记录真实 HTTP 计数与直方图，SELF 不代替业务监控。外部业务端点暂未提供；真实 Prometheus 验收因本地依赖缺失及下载 DNS 失败记录为 BLOCKED，未宣称生产、OAP、Loki 或自动告警接入完成。详见[接入与验证说明](docs/BUSINESS-MONITORING.md)。

## P0 业务管理（2026-11-16）

工作台新增业务管理入口：持久化身份/范围、告警来源与分级规则、默认 Owner 路由。Incident 支持手动升级、独立备注和追加更正；工单实际处置保留每次完整正文及证据。升级通过 V26–V31 增量迁移。使用说明与验证边界见 [P0 业务管理](docs/P0-BUSINESS-MANAGEMENT.md)。


账号现已支持只读角色、按账号操作授权、失败锁定与管理员解锁、退出和会话撤销。来源/规则管理增加规则预览及配置审计 API；Owner 路由拒绝无处置权限的账号。完整接口和本轮验证边界见 [业务管理说明](docs/P0-BUSINESS-MANAGEMENT.md)。新增迁移为 V32、V34、V35；部署前升级数据库并重启后端及前端。


## 多格式入库、Sparse/BM25 与 RAG 评测（2026-11-16）

知识库已支持 MD/PDF/DOCX/TXT 二进制上传、异步切片、人工发布和引用溯源。新增 BM25/SPARSE 稀疏检索，HYBRID 使用 BM25 与 Dense 的 RRF 融合。固定评测含 25 篇语料、57 条问答（单证据/双证据/无证据），通过实际入库和检索计算 Recall@5、MRR@5、nDCG@5；生成质量单独标记未评测。详情见 [文件入库](docs/DOCUMENT-INGESTION.md)、[BM25](docs/SPARSE-BM25.md)、[RAG评测](docs/RAG-EVALUATION.md)。前文仅 Markdown、没有 BM25 等说明为历史实现边界，以本节为准。
