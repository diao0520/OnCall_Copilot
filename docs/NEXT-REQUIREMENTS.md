# 后续需求细化：受控诊断与处置闭环

更新日期：2026-11-06  
状态：待开发需求草案；本文件不代表功能已经实现。  
依据：[PRD V2.0](../OnCall_Copilot_智能运维告警助手_PRD_详细版_V2.0.md)、[进度核对](PRD-PROGRESS.md)、[工具基础层](READONLY-TOOLS.md)。

## 1. 范围与开发顺序

保留用户点击启动诊断、Incident 快照、只读工具、结构化报告与逐次鉴权。企业微信已正式开启，开发验收使用隔离库与测试通知出口，不能向正式库注入合成告警。

| 批次 | 交付内容 | 对应原需求 | 放行条件 |
|---|---|---|---|
| A | 业务监控接入与受控诊断编排 | FR-023、FR-024、FR-025、FR-026 | 工具选择、预算、检查点、SSE及故障恢复可验证 |
| B | 人工审批与幂等工单 | FR-027、FR-028、FR-029 | 无审批不创建、重复请求唯一结果、失败无部分提交 |
| C | 恢复验证与关闭约束 | FR-030及Incident状态机 | 连续窗口通过才常规恢复；FAIL/UNKNOWN阻止关闭 |
| D | 复盘审核与知识回灌 | FR-031 | 审核与索引就绪后才可召回；撤回立即不可检索 |

本轮细化上述需求，不新增自动Shell、SQL、重启、部署或回滚执行。PDF/DOCX、至少50题RAG评测、完整RBAC、基础设施拆分和性能验收仍保留在原PRD范围，不能被本文件视为已完成或取消。

## 2. A批：受控诊断编排

### 2.1 真实数据前提

- 业务目标必须登记服务、环境、工具提供方、允许端点与版本；SELF仅能代表OnCall自身。
- Prometheus、SkyWalking OAP、Loki未接通时明确NOT_CONFIGURED；连接器契约通过不等于真实联调通过。
- 使用隔离演示服务验证正常、异常、恢复三个阶段，记录指标单位、样本时间与查询窗口；MOCK来源必须显著标记。
- 当前JVM快照不充当历史指标，单次健康UP不充当恢复验证PASS。数据不足时仍允许PARTIAL并说明限制。

### 2.2 图节点与选择约束

节点按原PRD定义：LOAD_INCIDENT → QUERY_REWRITE → RETRIEVE_KB → PLAN → SELECT_TOOL → RUN_TOOL → CHECK_EVIDENCE → SUMMARIZE → FINALIZE。

SELECT_TOOL只输出白名单工具、受限参数和公开任务摘要；后端重新校验当前用户、服务环境范围、目标版本、预算、时间窗与取消状态。模型不能选择URL、自由SQL或执行命令。

CHECK_EVIDENCE决定继续、停止或生成部分报告；继续必须有新的允许查询。相同标准化参数不可无限重查，重复选择、无新增证据或预算耗尽均进入有界退出。工具失败可选择其他工具，但不得偷偷扩大授权、时间窗或重试次数。

stepCount定义为SELECT_TOOL → RUN_TOOL → CHECK_EVIDENCE的一次选择迭代，包含拒绝或无效选择；最多8次，基础加载/总结节点不占该计数但受总期限限制。工具外呼数、模型请求数、重试数分别计账。现有每Session每工具唯一约束需通过新迁移升级为节点、标准化参数摘要与attempt去重，保留稳定逻辑调用ID；不能直接删除幂等保护。

建议首版预算：每会话最多8次工具执行（含知识工具及重试），同一工具参数最多1次额外重试，仅限瞬时超时；模型请求最多3次（规划、选择、总结共用），总执行期限180秒。每次实际外呼前原子预占预算，崩溃恢复不退还已经预占的调用额度。沿用现有远程工具5秒与256KiB上限；其他节点独立超时且不得超过剩余期限。默认值属于拟定产品配置，实施时需结合本地模型耗时验证，变更应记录配置版本，不得运行中无限放宽。

无授权知识时继续沿用人工排查清单与PARTIAL，不让图编排绕过现有无知识降级策略。任何证据缺口不能被高置信表述掩盖。图结束不等于每个工具均成功：未选择且不影响计划必要证据的工具未配置，不自动导致PARTIAL；已选择的必要证据失败、只得到当前快照或证据不足时标明PARTIAL。Evidence需补齐sensitivity、expiryAt及支持/反驳证据关系，矛盾证据不能被筛掉。

### 2.3 持久化与恢复

- 保存graphVersion、promptVersion、模型标识、Incident快照、节点、检查点版本、累计预算、截止时间及公开决策摘要；不保存或展示模型私有推理。
- 节点尝试记录包含stepId、attempt、租约、fencingToken、开始/结束、输入摘要、证据ID、状态和安全错误码。
- 多worker通过租约和单调fencingToken隔离；旧worker返回结果不能覆盖新检查点。状态提交与可回放SSE事件在同一事务写入。
- 已完成节点恢复后复用结果；执行中外呼若结果未知，记为INTERRUPTED，不伪称从未执行。只读重试消耗剩余预算并保留原尝试。
- 恢复前逐次重新鉴权，重验知识与目标版本；证据撤回时沿用整份受影响报告隐藏策略，重新诊断创建新Session。
- 取消后不再调度新节点，迟到结果不发布为可用报告；失败、取消、超时均收束RUNNING工具记录。
- SSE断线只恢复读取，不能启动新任务；可回放窗口之外返回当前状态与历史入口。

首版A批不引入审批等待。B批提供独立审批工作流；Graph原生WAITING_APPROVAL中断/恢复按原PRD的P1单独交付，不将独立审批页面等同于原生Graph能力。

## 3. B批：审批与工单

### 3.1 审批约束

审批对象保存incidentId、可选sessionId、actionType、原始建议、最终payload、payloadHash、风险、申请人、到期时间、决定人、理由及version。人工手动创建同样经过明确确认与服务端授权。

审批状态严格为PENDING → APPROVED / REJECTED / EXPIRED / CANCELLED。终态不可改写，驳回或过期后重新申请生成新approvalId。首版拟定有效期30分钟；执行时必须再次校验expiresAt，批准不会无限续期。

执行状态另存NOT_STARTED / EXECUTING / SUCCEEDED / FAILED，避免将“已批准”显示为“已创建工单”。使用approvalId + approvedVersion作为稳定业务幂等键。批准后的payload不可修改；修改内容需重新形成审批版本。执行重试必须使用相同已批准payload。

审批与执行均检查当前权限和服务/环境范围，包括申请人、批准人及目标责任人的有效性；异步worker不以自身系统身份扩大人的权限。权限撤销、证据撤回、Incident版本变化或已关闭时阻止执行并给出重新确认入口。Incident版本变化不得自动沿用旧审批。

首版不默认赋予admin跨服务工单权限。沿用现有认证方式映射显式ticket:create、ticket:assign等动作能力；完整用户中心/RBAC仍是独立缺口。自批规则作为显式策略保存，默认禁止申请人批准自己的请求，不能用模型调用者身份自动充当审核人。

### 3.2 创建、事务与幂等

- 同一Incident已有PRIMARY活动工单时返回现有工单；并行任务需显式purpose与权限。并发请求锁定Incident并结合唯一业务键检查，不能只靠前端按钮防重。
- 同一Idempotency-Key及同内容返回原结果；同键不同内容返回409。幂等查询也需鉴权，不能泄露旧结果。
- 一个短事务原子完成Incident版本校验及迁移、工单、关联、历史、Timeline和Outbox。审批的失败执行尝试独立保留，事务回滚不抹去失败原因。
- AI、Milvus、HTTP通知与SSE推送不进入数据库事务；提交成功后通知失败只影响通知状态。
- 本地单库阶段可先以本地事务交付，必须标记“本地一致性切片”；原PRD的跨服务Ticket/Seata分支回滚验收保留，只有完成真实跨进程故障注入后才可宣称AC-028整体通过。
- 提交后响应丢失，重试或查询必须得到相同workOrderId；不得将审批已批准等同于业务执行成功。

### 3.3 状态机与前端

工单主路径：CREATED → ASSIGNED → IN_PROGRESS → WAITING_VERIFY → RESOLVED → CLOSED。ASSIGNED → CREATED需取消指派理由；WAITING_VERIFY → IN_PROGRESS需失败/未知验证或有效人工退回说明。其余迁移均按原PRD矩阵逐项实现，拒绝任意status覆盖。

提交WAITING_VERIFY需实际操作、执行时间、结果与证据；AI建议不能当实际操作。每次动作带expectedVersion，冲突返回409与当前状态、允许动作。历史追加保存，不覆盖评论或处置记录。

页面展示原建议与人工修改差异、授权范围、审批剩余时间、执行状态、稳定工单链接及冲突刷新入口。拒绝、过期、撤权均提供确定提示；多次点击和刷新不会重复创建。

## 4. C批：恢复验证与关闭

验证任务使用QUEUED / RUNNING / COMPLETED / FAILED / CANCELLED表示执行状态，独立使用PASS / FAIL / UNKNOWN表示业务结论；采集失败的业务结论只能UNKNOWN，不能自动PASS。

- 规则集版本化，绑定service、environment、指标、单位、阈值、采样间隔、连续观察窗、最低覆盖率、最大样本年龄与有效期；窗口必须位于实际处置之后。规则同时定义迟到数据容忍期限；连续窗口内出现关键失败或复发时重置稳定计时，不能只统计平均值。
- 示例演示规则可采用5分钟窗口与30秒采样，但阈值由演示服务配置，不能将示例作为全部业务的默认恢复标准。
- 必要指标有可信且新鲜的失败样本时为FAIL；无失败但缺样、过期、监控不可用或覆盖不足时为UNKNOWN；全部必要规则连续满足才PASS。记录原始Evidence引用与规则判定。
- PASS绑定工单、Incident与规则版本。新增关键FIRING、处置更新、目标版本变化或验证过期使旧PASS不能用于当前关闭。
- 工单恢复与Incident恢复分别校验；并行工单未完成、关键子告警未处理或客户影响/恢复时间未确认时阻止常规关闭。
- Incident遵循OPEN → ACKNOWLEDGED → INVESTIGATING → MITIGATED → RESOLVED → CLOSED及原PRD补充分支。告警RESOLVED不自动将Incident标为CLOSED。
- 例外关闭需单独MANUAL_OVERRIDE审批，记录权限、理由、风险、未完成检查与批准人；保留原FAIL/UNKNOWN，不能伪造PASS。首版若未交付例外审批则关闭入口继续拒绝。
- 已关闭后同类FIRING生成新Incident并关联recurrenceOf，保持旧结束时间；未关闭的观察期复发按原矩阵回到调查。

为避免“关闭后生成复盘”与“关闭必须已有已发布复盘”互相等待：首版关闭要求处置总结、影响/恢复时间及恢复验证或有效例外审批，复盘审核发布作为后续独立任务；不将复盘已发布设为首版关闭前置。

## 5. D批：复盘与知识回灌

复盘使用DRAFT → IN_REVIEW → APPROVED → PUBLISHED；退回为CHANGES_REQUESTED，可修订后再提交。每次修订记录版本，审核绑定具体内容摘要，修改后旧审核失效。

- Incident进入RESOLVED后即可起草，CLOSED后仍可补充；从真实Incident、工单、时间线、Evidence和恢复验证生成草稿；区分事实、候选假设、人工确认根因，未知时间留空并标明缺失。
- 模型不可自动批准；审核人需服务范围与review能力。首版默认作者不得审核自己版本，后续团队策略必须明确记录。
- APPROVED只代表内容审核，PUBLISHED代表发布动作完成；索引状态独立记录PENDING / RUNNING / READY / FAILED。只有审核通过、已发布、索引READY且当前授权有效的版本可参与检索。
- 保存postmortemId → kbDocumentId → docVersionId及来源Incident关系。发布/索引消息按复盘版本幂等，索引失败可重试，不重复建文档或向量。
- 撤回先在权威库禁止检索，再异步清理向量；即使Milvus暂不可用也不能继续暴露。历史诊断引用按现有撤回策略复核。
- 已发布修订创建新版本，旧审批与旧内容保留。行动项首版记录负责人、截止日和状态，复杂督办属于P1。

## 6. 拟定接口与数据契约

下列为后续接口提案，不代表当前已存在；实施前需与原PRD第9节API编号和现有路由核对。

| 资源 | 拟定接口 | 关键约束 |
|---|---|---|
| 编排记录 | GET /api/v1/diagnoses/{id}/steps | 逐次鉴权，仅公开摘要、预算和尝试记录 |
| 审批申请/决定 | POST /api/v1/approvals；POST /api/v1/approvals/{id}/decisions | Idempotency-Key、expectedVersion、最终payloadHash |
| 审批执行查询 | GET /api/v1/approvals/{id} | 审批状态、执行状态、结果ID分别返回 |
| 工单列表/详情 | GET /api/v1/work-orders；GET /api/v1/work-orders/{id} | 按服务环境过滤，分页，包含version与允许动作 |
| 批准后创建 | POST /api/v1/work-orders | 必须绑定有效approvalId与approvedVersion |
| 工单动作/历史 | POST /api/v1/work-orders/{id}/actions；GET /api/v1/work-orders/{id}/history | 明确动作，不接受任意状态字段写入 |
| 恢复任务 | POST /api/v1/work-orders/{id}/recovery-checks；GET /api/v1/recovery-checks/{id} | 规则版本、实际窗口、Evidence与判定理由 |
| 复盘草稿/查询 | POST /api/v1/incidents/{id}/postmortems；GET /api/v1/postmortems/{id} | 来源快照、内容版本及缺失项 |
| 复盘修订/动作 | PUT /api/v1/postmortems/{id}；POST /api/v1/postmortems/{id}/actions | expectedVersion；提交、审核、发布、撤回动作分别校验 |

拟新增逻辑实体：graph_checkpoint、graph_step_attempt、approval_request、approval_execution、work_order、incident_ticket_rel、work_order_history、recovery_rule_version、recovery_check、recovery_check_item、postmortem、postmortem_version。实施前决定复用现有事件/证据/幂等表，避免重复建账。所有新增表/字段必须含中文注释；不修改已执行Flyway迁移。当前33张项目表统计不因本需求文档变化。

写接口统一校验身份、作用域、请求体上限、幂等与乐观版本。错误使用稳定code和requestId，禁止返回原始模型响应、端点密钥或数据库异常。关键码至少区分VERSION_CONFLICT、IDEMPOTENCY_CONFLICT、APPROVAL_EXPIRED、APPROVAL_NOT_EXECUTABLE、EVIDENCE_REVOKED、VERIFICATION_REQUIRED、VERIFICATION_FAILED、VERIFICATION_UNKNOWN及BUDGET_EXHAUSTED；403/404策略沿用当前防资源枚举规则。

## 7. 验收矩阵

以下为待执行用例。证据需附构建版本、配置摘要、隔离环境、步骤、预期/实际、日志或数据库记录；禁止把文档写完计为测试通过。

| 新用例 | 场景与验收结果 | 原需求/测试 |
|---|---|---|
| NEXT-01 | 模型重复选工具、所有工具失败：预算内退出，PARTIAL/FAILED，有完整尝试记录 | AC-023-01/02、TC-055/056 |
| NEXT-02 | RUN_TOOL时重启worker：租约恢复，无状态覆盖，预算不重置，原调用可追溯 | AC-023-03/04 |
| NEXT-03 | 权限/目标/知识撤回：后续调用拒绝，受影响报告隐藏，SSE无泄露 | FR-024/025、TC-059/060 |
| NEXT-04 | SSE断线/过期重连：同步现状或有限回放，不启动新Session | AC-026-02/03、TC-063/064 |
| NEXT-05 | 无审批/越权/过期/延迟MQ：不创建工单，记录确定原因 | AC-027-01/02/04、TC-067～069 |
| NEXT-06 | 并发批准、响应丢失重试、同键异参：一个工单或409，无重复副作用 | AC-027-03、AC-028-04、TC-070/075 |
| NEXT-07 | 工单创建/关联写失败：Incident、工单、关联整体回滚；审批失败尝试仍可查 | AC-028-02/03、TC-073/074 |
| NEXT-08 | 并发迁移、直接关闭、无实际处置：409或校验失败，不覆盖历史 | AC-029-01/03、TC-076～078 |
| NEXT-09 | 瞬时健康、缺样、监控离线、样本陈旧：不误PASS，FAIL/UNKNOWN不能常规关闭 | AC-030-01/02、TC-079～081 |
| NEXT-10 | 新FIRING、目标变更、PASS过期：关闭前旧验证失效；例外审批独立审计 | FR-030 |
| NEXT-11 | 关闭后复发：新Incident关联旧事件，旧恢复/关闭时间不变 | AC-030-04 |
| NEXT-12 | 草稿/未审/索引失败：不可召回；审核发布且READY后可真实检索 | AC-031-01～03、TC-082～084 |
| NEXT-13 | 发布重试/索引重复/撤回时Milvus离线：无重复版本，撤回立即过滤 | FR-031、TC-085 |
| NEXT-14 | 无权限用户分别读取审批、工单、验证、复盘与SSE：隔离一致、无摘要泄露 | FR-027～031 |
| NEXT-15 | 隔离演示服务正常→异常→恢复，工具来源和连续窗口可追溯 | FR-024/025/030/033 |

NEXT-07先验证本地事务，跨服务实现后必须追加真实Seata分支失败、协调器异常和提交后断连测试；本地测试不能替代TC-074。

## 8. 开发交付要求

每批先落地最小后端切片与故障用例，再接前端和隔离联调，更新PRD追踪表。下一开发项为A批的图状态、预算、节点尝试与检查点恢复；业务监控接入可独立准备，未接通时保留PARTIAL。A批不能仅把现有固定六工具循环改名为Graph。

正式企业微信开关保持现状。新增事件通知先在隔离通知出口验证；只有明确授权的真实业务通知才进入正式群。验收记录不得包含Webhook、密码或完整敏感观测。
