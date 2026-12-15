# Incident AI 辅助诊断

诊断由有权查看 Incident 的用户手动触发。流程为 QUEUED → RETRIEVING → GENERATING → COMPLETED；失败为 FAILED，知识不足为 PARTIAL，用户取消为 CANCELLED。系统只生成供人工参考的排查建议，不执行模型输出的命令，不自动通知企业微信。

## 使用

在事件详情选择「AI 诊断」，先核对服务、环境、告警数量、时间范围和 Incident 版本，然后点击「开始诊断」。刷新页面可读取历史，关闭页面不取消后台任务。重新诊断创建新 Session；旧结果、错误和尝试链保留。「有帮助」「不准确」「证据不足」反馈按当前用户保存。

管理者可在诊断区域展开模型状态。GET 状态只读取本进程最近实际调用结果，UNKNOWN 不等于不可用；显式点击「检测模型连接」才发起一次探测。模型状态记录不是持久监控，也不提供自动巡检。

## 任务与预算

- 每次触发记录不可变 Incident 版本、严重度、服务/环境、首次和最后观察时间，以及最近最多30条关联告警与实际总数；预览和快照记录截断。当前告警协议未持久化独立 errorCode，保留原告警名和标题，不推测缺失错误码。
- POST 必须携带 Idempotency-Key，同一用户相同键和请求返回同一 Session；同键不同请求409。相同 Incident 的活动任务复用，即使使用不同键也不会重复排队。
- 全局活动队列最多20；同一 Incident 每小时最多10个新任务；retryOf链最多3次。重试和取消均重新鉴权。已恢复/关闭 Incident 不接受新任务。
- 数据库调度锁、执行令牌和180秒租约限制后台并发。模型调用不占数据库事务；过期执行转 FAILED，不自动重放模型请求，需手动创建新尝试。取消后的迟到结果不覆盖 CANCELLED。
- 同进程模型网关用非阻塞锁防止诊断与健康探测重叠；跨实例诊断调度使用数据库租约。

## 工单审批节点

发起诊断时可选工单责任人。API 在 `POST /api/v1/incidents/{id}/diagnoses` 接收 `approvalAssigneeId`。请求者须具备工单申请权限，指定账号须具备工单执行权限。生成包含排查步骤的结构化报告后，现有 Graph 写入 `APPROVAL_GATE` 检查点，在同一事务内创建待审批工单草稿，并释放工作租约。审批 ID、诊断状态和 SSE 进度持久化。审批入口继续使用 `/approvals/{id}/decisions`。

独立审批者通过后，Graph 记录 `WAITING_APPROVAL → RUNNING → COMPLETED/PARTIAL`，复核当前证据及双方权限，无需重复调用模型或工具。驳回或过期时保留可用报告并进入 `PARTIAL`，取消诊断时同步取消待审批草稿。工单创建继续使用 `POST /api/v1/work-orders`，校验审批版本、有效期、批准稿哈希与当前权限，并由现有工单事务负责幂等、Incident 状态、审计和 Outbox。默认诊断请求继续走原只读流程。该节点由本仓库持久化 Graph 执行。使用 JDK 21、Node 22 和 `node scripts/diagnosis-approval-restart-smoke.mjs` 可复验独立 H2 中的暂停、跨 JVM 重启、批准及幂等工单创建。

## 知识与报告

从 FR-025 起，新诊断报告独立展示 `confirmedFacts`、`possibleCauses`、`troubleshootingSteps` 和 `missingEvidence`。指标观测可按 Evidence ID 回查，知识引文使用已授权的活动版本和切片。仅有一般参考材料或仍需验证根因时返回 `PARTIAL`。历史报告继续使用原有读取规则。详见 [FR-025 验收记录](verification/fr-025-incident-grounding.md)。

检索复用现有授权知识检索：仅当前已发布、有效、未弃用且可访问的活动版本。优先 HYBRID，向量服务故障可明确降级到关键词；无证据直接 PARTIAL，返回人工核查清单而不调用 LLM。

报告要求 JSON Schema 结构化输出。服务端拒绝重复键、尾随 JSON、未知字段、错误枚举、过长字段、不连续步骤和虚构 chunkId。模型只返回 summary、possibleCauses、troubleshootingSteps、limitations；knowledgeSources 由服务端根据本次授权证据生成，包含文档/版本/切片 ID 和原始行号。可能原因的置信等级最高 MEDIUM，统一附加「尚未通过实时指标验证」提示。

告警和知识均作为不可信数据放入独立消息，不能改变系统指令。输入上下文与知识文本有长度预算；模型输入可能截断，持久快照仍保留完整选定范围。结构化请求最少1536个输出token预算，最大仍受模型配置上限4096约束；不足或非 stop 结束视为 LLM_INCOMPLETE_OUTPUT，不把部分 JSON 保存为成功报告。不执行工具调用，不保存模型 reasoning 字段，不自动切换外部提供方。

读取历史报告时重新核对 Incident 权限及知识当前版本/发布/有效期/可见性。任一证据失效即隐藏整份报告与证据正文，返回 DIAGNOSIS_EVIDENCE_REVOKED；已完成报告对外呈 PARTIAL，原始审计记录仍保留。不能只移除来源列表而继续展示由撤回资料生成的结论。

## HTTP 接口

统一前缀 `/api/v1`，采用现有 Basic 认证；写操作需 `X-OnCall-Client: web`。

| 方法 | 路径 | 用途 |
|---|---|---|
| GET | `/incidents/{id}/diagnosis-preview` | 本次上下文预览 |
| POST | `/incidents/{id}/diagnoses` | `{expectedVersion,retryOf?}`，202返回Session |
| GET | `/incidents/{id}/diagnoses` | 最近50条历史 |
| GET | `/diagnoses/{id}` | 重新鉴权的当前视图 |
| GET | `/diagnoses/{id}/events?after=0` | 持久SSE进度事件 |
| POST | `/diagnoses/{id}/cancel` | 取消活动会话 |
| POST | `/diagnoses/{id}/feedback` | `{value:HELPFUL/INACCURATE/INSUFFICIENT_EVIDENCE}` |
| GET | `/diagnosis-model` | 管理者最近模型状态 |
| POST | `/diagnosis-model/check` | 管理者显式模型检测 |

SSE 保持连接并发送持久化进度、工具和终态事件，分别使用 progress、tool 和 terminal 事件名。空闲时每 10 秒发送无游标心跳。fetch 通过认证头访问，断线时使用 after 和 Last-Event-ID 续读。终态后关闭连接，页面重新读取已持久化的报告。单连接上限为 5 分钟，续连只读取进度。

## 配置与验证

沿用 `ONCALL_LLM_ENABLED/PROVIDER` 和对应 LOCAL/EXTERNAL 模型配置。本机选择 LOCAL；外部API未实际调用。可用 `ONCALL_DIAGNOSIS_WORKER_ENABLED=false` 暂停队列执行，`ONCALL_DIAGNOSIS_WORKER_DELAY_MS` 调整轮询间隔（默认1000）。暂停不会取消既有会话。

后台测试覆盖状态机、幂等、限额、快照、失败、取消、权限和撤回；前端覆盖认证SSE分段/去重/恢复、历史、重试、反馈和安全文本展示。真实验收脚本为 `node scripts/diagnosis-real-smoke.mjs`，使用独立端口、随机知识/集合和真实本地服务，另用不可用本地端点验证离线错误，不停止用户Ollama。只有成功并清理资源后才在本地产生 `docs/verification/diagnosis-real-smoke.json`（执行产物，不入库）。该记录用于工程链路验收，不代表诊断准确率评测或生产容量验收。

当前不包含实时监控工具、自动修复、工单流转、人工审批、真实根因确认或恢复验证。下一阶段再以独立授权和证据协议接入。
## 结构化输出可靠性（Prompt v2）

新增12类固定安全失败码、前端中文说明和本次真实引用ID的生成约束。新版本三轮24/24硬检查通过，原23/24与旧失败记录保留；未放宽原Parser，不自动修复或隐式重试。固定步骤整数溢出与空异常码降级问题已覆盖测试。细节见[报告校验说明](DIAGNOSIS-REPORT-VALIDATION.md)和[新版三轮结果](evals/reliability-v2/analysis.md)。最新应用包已同步，重启后端后生效。
## 工具基础层进度更新（2026-10-31）

上述I3缺口中的六工具协议、Tool Guard、受控目标目录、统一Evidence、审计和工具SSE基础已补齐；SELF指标/健康/构建版本及知识路径已实测，HTTP监控连接器本地契约测试通过。外部Prometheus/OAP/Loki实际联调、多轮自适应Graph与检查点恢复仍待完成。现有诊断为固定安全计划，不能称完整Agent Graph。数据库现为33表279字段24外键；阶段仍为I3推进中，I4核心业务尚未开始。见[工具说明](READONLY-TOOLS.md)。

## SSE 回放保留配置

心跳间隔可通过 ONCALL_SSE_HEARTBEAT_SECONDS 设置，默认 2 秒。ONCALL_SSE_REPLAY_TTL_SECONDS 默认 0，保留既有回放记录。采用正值时，后台分批清理超过保留期的终态会话历史事件，活动会话和终态报告仍可查询。旧连接如果已超出回放保留期，可以从诊断详情接口读取最终状态与报告。
