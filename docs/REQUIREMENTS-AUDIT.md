> 2026-11-16 P0 业务管理补齐：身份与用户范围、来源管理、基础分级规则、Owner 路由/手动升级、独立备注和完整处置历史已实现；本轮验证与边界见 [P0 业务管理](P0-BUSINESS-MANAGEMENT.md)。下方历史核查中对应“待补齐”项已由本次实现更新，其他需求缺口继续保留。

# 项目需求对照核查（2026-11-13）

## 结论与核查口径

项目已经具备告警接入、Incident、知识检索、受控诊断、人工审批、工单、恢复验证与复盘回灌的本地业务切片；尚未完成完整PRD验收，剩余工作包含功能缺口、实机联调、架构取舍和质量/容量证明，不能概括为仅剩部署。

依据根目录PRD V2.0第4、6、15～19、21、23、27节，逐项核对现有源码、接口、测试文件和docs/verification。未修改PRD范围。本轮仅静态对照，未重新运行测试、启动服务或查询生产数据。最近一次清理已删除可再生构建缓存，因此历史通过记录不代表当前进程在线、当前版本重新全量通过或所有AC通过。

“部分”指已有真实代码，但整条FR仍有功能或验收差距；“基础具备”不等于完整FR签字通过；“待实测/BLOCKED”单独说明外部验证状态。未按测试条数换算FR/AC完成率，也未给无依据的百分比。

## 四阶段对照

| 阶段 | 现有成果 | 主要缺口 |
|---|---|---|
| I1 告警链路 | Generic/SkyWalking适配、HMAC/幂等、DB/Outbox/真实MQ历史联调、聚合、企微历史实测 | 来源/规则管理、关联、Owner路由/升级、标准化完整字段 |
| I2 知识库 | Markdown、版本/权限、真实Embedding/Milvus历史实测、Dense/关键词RRF、真实引用 | PDF/DOCX/TXT文件入库、版本匹配、Sparse/BM25、≥50条标准RAG评测 |
| I3 诊断 | 只读工具/Evidence、检查点/预算、一次规划和证据分支、进度回放 | 持续SSE与事件契约、完整Graph分支、证据字段、真实业务Metrics/Trace/Logs |
| I4 处置闭环 | 独立审批/PRIMARY幂等工单、连续窗口/关闭守卫、复盘审核与向量回灌 | MANUAL_OVERRIDE、完整工单记录/并行purpose、行动项治理、真实恢复PASS、事务架构取舍 |

## FR-001～FR-037逐项矩阵

下表源码缩写均相对 alert-service/src/main/java/io/oncall/alert；前端相对 oncall-web/src；docs/scripts路径相对仓库根。

| FR | 需求 | 判断 | 已有能力 | 未满足内容/验收缺口 | 主要证据 |
|---|---|---|---|---|---|
| FR-001 | 身份与授权 | 部分 | Basic、admin/operator、BCrypt及对象作用域校验 | 用户/团队/RBAC、Token撤销、登录失败审计与细粒度权限 | SecurityConfiguration.java；ScopeAccess.java |
| FR-002 | 告警源配置 | 部分 | 固定Generic/SkyWalking入口与停用检查 | 来源CRUD/管理页、每源准入与独立密钥、轮换审计 | WebhookController.java；adapter/SourceConfiguration.java |
| FR-003 | Webhook鉴权 | 部分，基础链路具备 | 原始字节HMAC、nonce、时间窗、批次/体积上限、提交后202 | 按来源限流/策略及目标环境异常验收 | WebhookSignature.java；AlertIngestion.java |
| FR-004 | 原始投递/标准化 | 部分 | Delivery、事件核心字段、hash和来源适配 | 原始脱敏Payload及失败载荷管理、完整指标/标签字段、源时区及映射版本 | GenericAlert.java；adapter/SkyWalkingAdapter.java |
| FR-005 | 投递与业务幂等 | 部分，基础链路具备 | 数据库唯一约束、状态区分、Delivery计数、消费幂等；历史1000次重投记录 | 无稳定源ID退化策略、Redis前置门禁及计数口径展示 | AlertIngestion.java；messaging/MessageConsumer.java |
| FR-006 | 告警规则管理 | 未实现管理功能 | 只有硬编码分组/严重性映射 | 规则实体、CRUD、优先级/版本、模拟与生产变更审计；恢复规则不能替代告警规则 | GenericAlert.java；adapter/SkyWalkingSourceSettings.java |
| FR-007 | 指纹/聚合 | 部分 | 环境/集群/命名空间/服务/告警名组键、唯一活动组、乱序水位、关系和复发 | 可配置指纹与时间窗、命中快照/ruleVersion；历史50实例不替代100并发全项验收 | IncidentAggregator.java；GenericAlert.java |
| FR-008 | 关联/抑制 | P0 手动关联与 P1 两批已实现 | AC-008-01：显式依赖命中后抑制指定通知；AC-008-02：主事件展示授权范围内的衍生关联，保留独立告警和事件；AC-008-03：静默取消、到期和重启通过同一判定恢复路由；AC-008-04：关联解除及规则变更保留审计 | 本地隔离库与受控发送验证；未向真实企业微信投递 | [P0 验收](verification/fr-008-incident-relations.md) · [P1 验收](verification/fr-008-p1.md) |
| FR-009 | 自动创建Incident | 部分 | OPEN创建、Alert关联、唯一性、待认领、Timeline | 服务目录/ownerTeam、Owner兜底路由、编号/规则快照及自动诊断触发 | IncidentAggregator.java；IncidentView.java |
| FR-010 | Incident状态机 | 部分 | ACK/调查/缓解/恢复关闭、版本冲突、原子审计 | 完整撤销/重分配矩阵、例外关闭、409返回允许动作 | IncidentTransitions.java；recovery/RecoveryClosureService.java |
| FR-011 | Timeline | 部分 | 追加序列、对象授权、状态/审批/工单/恢复/复盘记录 | 工具事件完整汇入、requestId/traceId/detailRef、分页与类型过滤；目前上限500 | IncidentController.java；IncidentRepository.java |
| FR-012 | 工作台 | 部分 | 服务/环境/状态过滤、分页及详情聚合 | 严重性/责任人/时间/来源/未认领等筛选、Alert/Timeline续页和更多摘要字段 | IncidentController.java；前端App.vue、IncidentDrawer.vue |
| FR-013 | 责任路由/升级 | 部分 | 聚合保留更高严重性；认领当前用户 | 默认Owner路由、手动升级与原因、升级通知；P1排班/ACK超时/升级上限 | IncidentAggregator.java；notification/NotificationTasks.java |
| FR-014 | 通知渠道/模板 | 部分，企微有历史实测 | 企微HTTPS、异步持久任务、长度限制、创建去重 | 渠道管理/路由/订阅、模板版本、升级与恢复通知、详情链接等完整字段 | notification/WeComSender.java；NotificationTasks.java |
| FR-015 | 通知可靠性 | 部分，核心切片具备 | 唯一任务、频控/租约、退避、DLQ、不确定送达停重发、管理员重试审计 | 抖动/可重试错误分类、配置次数、多渠道/优先级与变更版本任务键 | notification/NotificationWorker.java；NotificationTasks.java |
| FR-016 | 告警恢复验证 | 部分，真实远端待验 | 单指标连续窗口、单位/时效/覆盖率、PASS/FAIL/UNKNOWN及关闭守卫 | 多指标/依赖组合、自动稳定计时/重置；真实业务PASS仍未验证 | recovery/RecoveryEvaluator.java；RecoveryService.java |
| FR-017 | 人工记录 | 部分 | 状态原因、工单实际处置/结果/证据/时间 | 独立Incident备注/手工建事件/附件、更正引用；再次提交工单处置会覆盖主表旧正文，历史只存动作/理由 | tickets/TicketService.java；IncidentTransitions.java |
| FR-018 | 知识元数据/权限 | 部分 | 知识类型、Owner/可见范围、发布、有效期、弃用/历史版本 | 多服务/环境范围、当前业务版本与versionRange实际匹配 | knowledge/KnowledgeModels.java；KnowledgeSearch.java |
| FR-019 | 文档解析/索引 | 部分 | Markdown正文、hash/版本、异步切片、Embedding/Milvus、撤回/重试 | TXT/PDF/DOCX及批量文件上传、文件存储/20MB契约、tokenizer/重叠切片 | knowledge/KnowledgeService.java；MarkdownChunker.java |
| FR-020 | 混合召回/引用 | 部分 | Dense+SQL关键词+RRF、授权过滤、持久检索会话及引用回读 | Sparse/BM25与业务版本匹配；Reranker为可选增强，不能把SQL LIKE称BM25 | knowledge/KnowledgeSearch.java；knowledge/vector/MilvusVectorStore.java |
| FR-021 | RAG评测 | 部分，标准评测未达标 | 8条诊断案例、重复运行与策略比较脚本 | 至少50条独立问题、Incident划分、Recall@K/MRR/nDCG等；重复轮次不能凑样本数 | docs/evals/diagnosis-cases.v1.json；scripts/lib/diagnosis-eval.mjs |
| FR-022 | 诊断会话 | 部分 | 幂等/快照、会话复用、重试/队列/频率限制、授权与取消 | AUTO触发、用户/团队日配额、部分阈值配置化 | diagnosis/DiagnosisService.java |
| FR-023 | Agent编排 | 部分 | 持久检查点、租约/fencing、预算、SELECT/RUN/CHECK、一次模型规划和PARTIAL | 多轮基于新证据重规划、原生WAITING_APPROVAL中断恢复、原PRD框架集成；当前每工具至多一次 | diagnosis/DiagnosisGraphService.java；DiagnosisWorker.java |
| FR-024 | 只读工具 | 部分，外部待实测 | 六工具分层、白名单/IP/窗口/超时/脱敏、目标版本授权、三HTTP业务指标 | 生产Prometheus/OAP/Loki实测、远程deployment、下游Trace汇总；不能把契约桩当平台接通 | tools/ToolGuard.java；tools/connectors/ReadOnlyToolConnector.java；MetricCatalog.java |
| FR-025 | Evidence/候选 | 部分 | 证据ID、来源/时间窗/单位/hash、引用校验、撤权隐藏 | sensitivity/expiryAt、HUMAN_NOTE、hypothesisId及显式支持/反驳关系 | tools/ToolModels.java；diagnosis/model/DiagnosisReportParser.java |
| FR-026 | SSE诊断交互 | 部分 | 持久序列、Last-Event-ID有限回读、重连不启动新任务 | 现为一次性ResponseEntity<String>后前端重连；缺持续连接、token流、独立工具/引用/终态事件及周期心跳 | diagnosis/DiagnosisController.java；前端diagnosis.ts |
| FR-027 | 人工审批 | 部分 | 独立审批、过期/拒绝/取消、payload/hash/version、幂等及执行复核 | 细粒度ticket权限、组织RBAC、P1 Graph原生审批中断/恢复 | tickets/TicketService.java；TicketAccess.java |
| FR-028 | 建单一致性 | 部分，本地事务具备 | Incident确认/工单/关联/历史/Outbox原子提交，PRIMARY唯一/幂等/版本 | 非PRIMARY并行工单；跨服务/Seata没有实现或验收，需按PRD允许的本地替代正式确认取舍 | tickets/TicketService.java；TicketModels.java |
| FR-029 | 工单流转 | 部分 | 分配/开始/待验证/退回/恢复关闭、乐观锁、历史与处置记录 | 独立意见/评论历史、组织执行人管理、完整rootCause/solution及旧处置正文审计 | tickets/TicketService.java；TicketController.java |
| FR-030 | 恢复闭环 | 部分，真实远端待验 | 连续验证、PASS失效、FIRING/活动工单守卫、影响与恢复时间、关闭后复发 | MANUAL_OVERRIDE专门审批/权限/审计流程、真实业务恢复PASS实测 | recovery/RecoveryClosureService.java；IncidentAggregator.java |
| FR-031 | 复盘回灌 | 部分，基础回灌有历史实测 | 事实模板草稿、修订hash/独立审核、发布撤回、索引READY召回门禁 | 行动项结构化负责人/截止日/状态/证明与督办、自动建议/质量检查 | postmortem/PostmortemService.java；PostmortemPublishWorker.java |
| FR-032 | Nacos配置/注册 | 未实现Nacos能力 | 现有properties/env及数据库工具目标登记 | Nacos依赖、发现/注册、namespace、5服务、配置审核/灰度/回退 | pom.xml；alert-service/pom.xml；application.properties |
| FR-033 | 可观测性 | 部分 | requestId/MDC、业务ID、安全错误码、工具失败分类 | MQ Trace Context传播、SkyWalking Java Agent实机链路、统一结构日志/工具和检索运营指标 | RequestContext.java；messaging/MessageEnvelope.java |
| FR-034 | 可靠性运营 | 部分，核心链路具备 | Outbox租约重试、消费事务幂等、隔离/DLQ、管理员回放审计 | Broker DLQ全量运营视图、积压/延迟/失败/重复命中统计与自身告警 | OutboxDispatcher.java；messaging/MessageConsumer.java；ReliabilityController.java |
| FR-035 | 预算/成本 | 部分 | 工具/模型/时间/窗口/条数上限、队列/频控/取消，模型usage可解析 | 输入token完整预算、用户/团队日配额、实际用量/估算成本台账及面板 | diagnosis/DiagnosisGraphService.java；llm/ChatClient.java |
| FR-036 | 运营看板/反馈 | 部分，反馈已有 | Session级三类反馈 | MTTA/MTTR及统一分母看板/API、服务/环境/时间筛选；候选级原因/最终根因与历史修订 | diagnosis/DiagnosisService.java；前端DiagnosisPanel.vue、App.vue |
| FR-037 | 演示/故障隔离 | 部分 | 隔离H2/禁通知脚本、MQ故障验收、loopback真实HTTP/JVM演示 | 完整订单连接池耗尽/支付下游传播等三类核心场景、统一seed/重置与跨服务故障演练 | demo-service/MonitorDemo.java；scripts/*-real-smoke.mjs |

## NFR与验收Gate

第七轮：NFR-001 在 100 req/s 通过；NFR-004 未达标（50 ms 基线 P95 9.50 秒，候选 9.68/9.42 秒且积压继续增长）；NFR-003 未验证，未触发长测及 250/500。10 档本轮未测。见 [逐消息消费等待诊断](verification/capacity-round7-aggregation.md)。

第六轮：NFR-001 在 100 req/s 通过；NFR-004 未达标，50 ms Outbox 认领等待下降但消费排队上升（聚合 P95 8.14/8.35 秒）；NFR-003 未验证，未触发长测及 250/500 档。10 档本轮未测。见 [第六轮 Outbox 对照](verification/capacity-round6-aggregation.md)。

第五轮：NFR-001 在 100 req/s 通过；NFR-004 的 100 档聚合未达标（业务组优化后 8.14 秒，积压仍增长）；NFR-003 未验证，未触发长测或 250/500 档。10 档沿用第四轮结论，未在第五轮复测。见 [第五轮通知复核与聚合容量](verification/capacity-round5-aggregation.md)。

第四轮聚合验收：NFR-001 在实测 10/100 req/s 档通过；NFR-004 在 10 档通过，100 档仍未达标（固定 4 线程候选两轮 9.81/9.35 秒，积压仍增长）；NFR-003 未验证，未触发 250/500 档。见 [持锁诊断与复测](verification/capacity-round4-aggregation.md)。

第三轮聚合验收：NFR-001 在 10/100 req/s 两档通过；NFR-004 在 10 档通过、100 档未达标（固定 4 线程两轮 9.53/9.12 秒，积压持续增长）；NFR-003 未验证至 500 req/s，未触发升档。见 [RocketMQ 消费线程对照](verification/capacity-round3-aggregation.md)。

第二轮容量验收：NFR-001 在 100 req/s 通过；NFR-003 未达标，500 req/s 未验证；NFR-004 在 100 req/s 未达标，主要等待位于 Broker 确认至消费回调；NFR-006 无模型路径通过，真实模型未验证；NFR-007 在 64 路改善查询量和回收时长，500 路未验证且当前配置不达标。见 [聚合复测](verification/capacity-round2-aggregation.md) 与 [SSE 复测](verification/capacity-sse-r2.md)。

首轮容量验收（2026-11-21）：NFR-001 在最高稳定档 100 req/s 通过（P95 23.20 ms）；NFR-003 本机未达标（250 档提前退出、500 未执行）；NFR-004 低速通过、100 档未达标（P95 4.91 s）；NFR-006 无模型诊断路径通过（单样本 616 ms，真实模型未验证）；NFR-007 未达标（64 路通过、第 65 路 503，未放宽上限）。完整口径及数据见 [首轮容量验收](verification/capacity-first-pass.md)。

| NFR | 对照结果 |
|---|---|
| 001～008、017：时延/吞吐/SSE容量/MQ成功率/列表性能 | 未找到覆盖原目标和当前版本的完整可复现容量报告；不能宣称500req/s、500 SSE连接或各P95目标达标。连接器5秒超时不是业务P95压测。 |
| 009～010：幂等副作用/状态不丢失 | 有历史1000次重投、50实例及事务故障记录；只证明记录中的拓扑与故障范围，当前版本及更大规模仍需复验。 |
| 011～013：8步、Tool超时、≤30分钟窗口 | 服务器代码与契约测试具备硬约束；相关历史定向回归已记录，不能推导出所有性能指标达标。 |
| 014、018：审核入库/索引可靠性 | 有异步任务状态、重试及真实Embedding/Milvus历史记录；跨组件备份恢复与完整重启故障矩阵仍需核对。 |
| 015～016：越权/未审批写入为零 | 有对象鉴权、只读/SSRF/审批边界用例；完整40随机资源权限矩阵及生产权限体系未在本轮复验。 |
| 019～020：业务ID追踪/可操作错误 | 有requestId/业务ID/错误码基础；MQ跨进程Trace Context、完整日志口径及所有错误分叉尚未覆盖。 |

G1接入、G2降噪、G3状态审计、G4知识引用、G5安全、G7本地工单事务均已有代码与历史测试证据；本轮不补签完整Gate。G6有回放/刷新而缺持续流式交互；G8缺真实业务恢复验证；G9缺完整Trace/运营指标；G10缺冻结OpenAPI及完整新环境/压测交付证明。逐项Gate定义仍以PRD第23.2节为准。

当前是common+一个Spring Boot业务应用；Gateway、Nacos、Redis、Spring AI Alibaba Graph、独立Ticket/其他微服务及Seata未实现。PRD第15节和第21.2节允许在适用范围使用合理本地事务替代，故未引入Seata不等于现有单库事务错误；但不能称已经通过跨服务Seata回滚。若保持当前部署方式，应正式记录范围和验收口径变更。

## 历史验证证据与当前限制

| 记录 | 能证明什么 | 不能证明什么 |
|---|---|---|
| [早期MySQL链路](verification/history-first-slice.md) | 当时1000次重投/50实例聚合及重启/事务检查 | 当前全量版本容量达标；文中MQ/通知未实现是当时状态 |
| [本地整体验收](verification/local-release-acceptance.json)（11月7日） | 当时474后端、103前端、33模拟浏览器及本地包检查 | 当前进程仍在线；这些条数不是96个TC逐项通过 |
| [业务监控开发验证](verification/business-monitoring-development.json)（11月13日） | 119项定向后端、103前端、18项真实HTTP/JVM测试 | 最新全量后端重新通过；生产监控连接或恢复PASS |
| [真实恢复链路](verification/recovery-real-smoke.json) | SELF返回UNKNOWN且拒绝恢复符合设计 | realRemotePassVerified=false，不能称真实业务恢复通过 |
| [复盘回灌](verification/postmortem-real-smoke.json) | 真实Embedding/Milvus、审核/READY/撤回门禁 | mockMonitoring=true，realBusinessRecovery=false |
| [HTTP监控隔离验收](verification/http-monitoring-real-smoke.json) | 如实记录BLOCKED及未启动正式副作用 | 缺本地安装清单/二进制；下载另遇DNS问题，尚无真实Prometheus通过结果 |

用户暂不提供外部业务地址，生产Prometheus/OAP/Loki实测暂不可完成；可继续推进本地功能。自动Alertmanager转发属于PRD P1扩展，未接入不能被描述为P0 Generic/SkyWalking协议完全缺失。自动生产修复、任意Shell/SQL、OCR等不是本期必做项，不计入本期缺陷。

## 建议后续顺序

1. 补P0业务管理：身份/服务范围、来源管理、基础告警规则、Owner路由/手动升级、Incident独立备注；重交实际处置需保存旧正文，避免覆盖后无法审计。
2. 补P0知识与交互：PDF/DOCX/TXT安全解析和异步索引；持续SSE及明确工具/终态事件，同时保留幂等游标回放。
3. 补恢复例外与证据约束：MANUAL_OVERRIDE独立权限/审批/审计、证据敏感等级和有效期；生产监控地址可用后完成真实故障→恢复→关闭证明。
4. 完善最终展示/质量：≥50独立RAG样本、标准指标与Sparse/BM25对比，结构化行动项、MTTA/MTTR与业务口径看板。
5. 冻结架构取舍、API/OpenAPI与完整FR→AC→测试证据映射，执行容量、安全、重启/回滚及新环境复现验收；不要为补架构名词直接打散已稳定本地事务。

## 文档一致性修正

PRD-PROGRESS原顶部同时出现“I4切片已完成”和“整个I4未开始”，并把早期测试数量当最新；README仍称工单闭环属于后续阶段。本轮修正这两处当前摘要，历史阶段记录保留并明确标识为历史。ARCHITECTURE、API等文件含早期快照（如17表、早期通知状态/关键词检索描述），不能独立作为当前交付范围依据；完整文档版本同步仍属交付收尾工作。
