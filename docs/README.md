# 文档索引

本目录是 OnCall Copilot 的设计、决策与验证文档。**先读哪一篇取决于你要做什么**：

| 你想做什么 | 读这篇 |
|---|---|
| 知道项目离 PRD V2.0 还差多少 | [PRD-COMPLETION-REPORT.md](PRD-COMPLETION-REPORT.md) |
| 知道架构为什么长这样、要不要改 | [ADR-0001](ADR/0001-architecture-style.md) → [ARCHITECTURE-TARGET.md](ARCHITECTURE-TARGET.md) → [ARCHITECTURE-REFACTOR-PLAN.md](ARCHITECTURE-REFACTOR-PLAN.md) |
| 知道为什么还在用手写 SQL | [ADR-0002](ADR/0002-data-access-technology.md) |
| 上手跑起来 | 根目录 [README.md](../README.md) |
| 查目录结构、命名与个人文件边界 | [CONVENTIONS.md](CONVENTIONS.md) |
| 查某个功能的实现边界 | 下方"按领域"表 |
| 规划业务试点、生产准入与长期运维 | [长期交付与验收路线](LONG-TERM-DELIVERY.md) |
| 查历史验收证据 | [VERIFICATION.md](VERIFICATION.md)、[`verification/`](verification/) |

---

## 1. 决策记录（ADR）

架构级决策的唯一权威来源。每条决策都写明**备选方案与被否原因**，避免后来者重复论证。

| 编号 | 标题 | 状态 | 一句话结论 |
|---|---|---|---|
| [ADR-0001](ADR/0001-architecture-style.md) | 采用模块化单体 | Proposed | 不拆微服务、不引入 Nacos/Seata/Gateway；Redis 仅 SSE 多实例时为唯一例外 |
| [ADR-0002](ADR/0002-data-access-technology.md) | 保留 JdbcTemplate | Proposed | 不引入 ORM/MyBatis/jOOQ；用 Repository 收口 + SQL 约定解决可维护性 |

**ADR 的写法约定**：状态取 `Proposed` / `Accepted` / `Superseded`；被取代时不删除旧文件，在新 ADR 里写明 `Supersedes: ADR-XXXX`，并把旧文件状态改为 `Superseded by ADR-YYYY`。

---

## 2. 架构

| 文档 | 性质 | 内容 |
|---|---|---|
| [ARCHITECTURE.md](ARCHITECTURE.md) | **现状** | 告警链路流程图、一致性与故障边界、数据库与迁移、安全与范围 |
| [ARCHITECTURE-TARGET.md](ARCHITECTURE-TARGET.md) | **目标** | 健全性四判据（C1 边界封闭 / C2 依赖无环 / C3 状态集中 / C4 一致性可证）、16 个模块与 70 张表的唯一归属、依赖 DAG、状态机收敛、可观测指标、强制机制（ArchUnit + SQL 归属测试） |
| [ARCHITECTURE-REFACTOR-PLAN.md](ARCHITECTURE-REFACTOR-PLAN.md) | **路线** | 阶段 0 可观测（1 周）→ 阶段 1 断链与护栏（1.5 周）→ 阶段 2 模块收口（4 周）→ 阶段 3 状态机收敛（1.5 周）；每阶段给验收命令、工时、风险与回滚 |

三者的关系：`ARCHITECTURE.md` 描述**现在是什么**，`ARCHITECTURE-TARGET.md` 描述**应该是什么**，`ARCHITECTURE-REFACTOR-PLAN.md` 描述**怎么过去**。任何"现状与目标不一致"的地方，都在路线文档里有对应阶段。

---

## 3. 需求与进度

| 文档 | 口径日期 | 说明 |
|---|---|---|
| [PRD-COMPLETION-REPORT.md](PRD-COMPLETION-REPORT.md) | 2026-11-22 | 阶段性完成度快照。API 与 NFR 汇总待逐项核对，生产验收以候选版本证据为准。 |
| [REQUIREMENTS-AUDIT.md](REQUIREMENTS-AUDIT.md) | 2026-11-13 | **历史口径**，37 项 FR 逐项矩阵。多项判定已被源码复核推翻（详见完成度报告第 5 节），保留作演进记录 |
| [PRD-PROGRESS.md](PRD-PROGRESS.md) | 2026-11-16 | I1–I4 四阶段进度摘要，历史记录 |
| [NEXT-REQUIREMENTS.md](NEXT-REQUIREMENTS.md) | — | A/B/C/D 四批后续需求细化（受控诊断编排、审批与工单、恢复验证、复盘回灌），可作需求拆解模板 |
| [ROADMAP.md](ROADMAP.md) | 2026-11-27 | 分领域"当前状态 + 后续缺口"表 + 按日期的历史追加记录 |

> **口径提醒**：需求审计、进度摘要与完成度报告记录各自时点。当前候选版本按 [长期交付与验收路线](LONG-TERM-DELIVERY.md) 登记可复核的验收结论。

---

## 4. 按领域

### 接入与消息

| 文档 | 内容 |
|---|---|
| [MESSAGING.md](MESSAGING.md) | RocketMQ 可靠链路：Outbox、租约、DLQ、消费幂等、毒消息隔离 |
| [SKYWALKING.md](SKYWALKING.md) | SkyWalking 告警适配与本机签名代理的协议限制 |
| [PROMETHEUS-DEMO.md](PROMETHEUS-DEMO.md) / [PROMETHEUS-LOCAL.md](PROMETHEUS-LOCAL.md) | Prometheus 演示业务接入 / 本机 Prometheus |
| [BUSINESS-MONITORING.md](BUSINESS-MONITORING.md) | 受控 HTTP 速率、5xx 错误率、P99 时延接入与指标目录 |

### 通知与 Incident 闭环

| 文档 | 内容 |
|---|---|
| [NOTIFICATIONS.md](NOTIFICATIONS.md) | 企业微信通道：限频门闸、租约、送达不确定的处置 |
| [P0-BUSINESS-MANAGEMENT.md](P0-BUSINESS-MANAGEMENT.md) | 身份与范围、来源与分级规则、Owner 路由、手动升级、备注与处置历史 |
| [APPROVALS-TICKETS.md](APPROVALS-TICKETS.md) | 人工审批与幂等工单：双稿审计、payload hash 校验、单事务执行 |
| [RECOVERY-CLOSURE.md](RECOVERY-CLOSURE.md) | 恢复验证与关闭约束：连续窗口采样、PASS 门禁、例外关闭 |
| [POSTMORTEM-KNOWLEDGE.md](POSTMORTEM-KNOWLEDGE.md) | 复盘审核与知识回灌：DRAFT→IN_REVIEW→APPROVED→PUBLISHED、行动项 |
| [BUSINESS-CLOSURE.md](BUSINESS-CLOSURE.md) | 本地业务闭环验收记录 |

### 知识库与检索

| 文档 | 内容 |
|---|---|
| [KNOWLEDGE.md](KNOWLEDGE.md) | 知识库第一切片（历史，仅 Markdown） |
| [DOCUMENT-INGESTION.md](DOCUMENT-INGESTION.md) | PDF / DOCX / TXT / MD 入库与解析 |
| [SPARSE-BM25.md](SPARSE-BM25.md) | BM25 / SPARSE 稀疏检索实现 |
| [VECTOR-CONNECTORS.md](VECTOR-CONNECTORS.md) | Embedding 与 Milvus HTTP 连接器 |
| [VECTOR-INDEXING.md](VECTOR-INDEXING.md) | 版本化向量索引任务与 READY 门禁 |
| [RETRIEVAL.md](RETRIEVAL.md) | 可追溯检索与 Hybrid RRF |
| [RAG-EVALUATION.md](RAG-EVALUATION.md) | RAG 标准评测：数据集构成、Recall@5/MRR@5/nDCG@5 |

### 诊断与工具

| 文档 | 内容 |
|---|---|
| [DIAGNOSIS.md](DIAGNOSIS.md) | Incident AI 辅助诊断总览 |
| [ADAPTIVE-DIAGNOSIS.md](ADAPTIVE-DIAGNOSIS.md) | 受控工具规划与证据分支 |
| [DIAGNOSIS-CHECKPOINTS.md](DIAGNOSIS-CHECKPOINTS.md) | 持久检查点、fencing token、执行预算 |
| [DIAGNOSIS-REPORT-VALIDATION.md](DIAGNOSIS-REPORT-VALIDATION.md) | 结构化输出校验与 12 类安全失败码 |
| [DIAGNOSIS-EVALUATION.md](DIAGNOSIS-EVALUATION.md) | 诊断质量评测（固定 8 案题库） |
| [DIAGNOSIS-REPEAT-EVALUATION.md](DIAGNOSIS-REPEAT-EVALUATION.md) | 重复评测与基线比较 |
| [READONLY-TOOLS.md](READONLY-TOOLS.md) | 六工具白名单、SSRF 防护、统一 Evidence |

### 模型运行时

| 文档 | 内容 |
|---|---|
| [MODEL-PROVIDERS.md](MODEL-PROVIDERS.md) | 本地与外部模型提供方的完整切换说明 |
| [LLM-PROVIDERS.md](LLM-PROVIDERS.md) | LLM 提供方配置 |
| [LOCAL-MODELS.md](LOCAL-MODELS.md) | 本机 Ollama 运行时 |

### 接口与运行

| 文档 | 内容 |
|---|---|
| [API.md](API.md) | HTTP API 清单。**注意**：标题为"第一阶段"，内容早于当前 21 个 Controller / 90 个端点，路径与字段以代码为准；PRD 第 9 章的 55 个 API ID 与实际的对照见完成度报告 §2.4 |
| [LOCAL-RELEASE.md](LOCAL-RELEASE.md) | 本地运行包升级与验收 |
| [VERIFICATION.md](VERIFICATION.md) | 历史分阶段验证及其适用范围 |
| [RELEASING.md](RELEASING.md) | 推 GitHub 前必须人工完成的清单：占位符替换、仓库设置、打 tag 发布、维护节奏 |

---

## 5. 验证证据

| 位置 | 内容 |
|---|---|
| [`verification/`](verification/) | 12 份容量报告（`capacity-round2` ～ `capacity-round13-readiness` 加首轮基线，均为 `.md` 文字报告；原始数据 `-raw.zip` 体积达数百 MB，不入库，需本地复现时按报告内的命令重跑）、FR-008 关联验证、恢复/复盘/HTTP 监控的 real-smoke JSON、本地发布验收 |
| [`evals/`](evals/) | 评测数据集与结果：`diagnosis-cases.v1.json`（8 案题库）、`results/rag-eval-latest.json`（57 案 RAG 评测）、`results/diagnosis-eval-latest.md`、`results/diagnosis-repeat-analysis.md`（三轮重复）、`reliability-v2/analysis.md`（Prompt v2 后三轮 24/24） |

**引用证据的约定**：报告里每个"通过"都要能指向具体文件与时间戳；无法复现的结论写 `BLOCKED` 并说明缺什么，不写"基本通过"。

---

## 6. 文档维护约定

1. **现状文档与目标文档分开**。不要在 `ARCHITECTURE.md` 里写"将来会怎样"，也不要在 `ARCHITECTURE-TARGET.md` 里写"现在是怎样"。
2. **历史记录不改写**。`ROADMAP.md` 按日期追加的小节、`REQUIREMENTS-AUDIT.md` 的旧判定都保留原文；要更正就在顶部加"口径更新"说明并指向新文档。
3. **数字必须可复现**。文档里出现的统计值（如"475 处 SQL 调用""43 处跨模块写违规"）都要能用一个明确命令重新算出来；口径变了要同步改所有引用处。
4. **决策进 ADR，方案进设计文档**。凡是有备选方案且需要长期遵守的选择，写 ADR；只是描述实现方式的，写普通设计文档。
5. **新增文档时更新本索引**。
