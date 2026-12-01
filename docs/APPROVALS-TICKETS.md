# 人工审批与幂等工单

本轮交付FR-027～029的本地事务切片：人工申请、独立批准、幂等创建及工单基础流转。未引入跨服务Seata、生产修复执行或恢复验证后的关闭能力。

## 人与权限

使用当前admin/operator本地账号演示：operator可申请，admin审核；默认禁止申请人自批。工单读写均强制现有服务/环境配置范围，admin角色不绕过此范围。审批与执行每次重新加载有效账号与当前权限，申请人、批准人及责任人均须有效。

这属于现有角色的显式动作能力映射，不等于完整用户中心、团队或RBAC。界面通过ticket-capabilities显示可用动作及有效责任人，隐藏按钮不能代替服务端校验。

## 审批与执行分离

审批状态PENDING → APPROVED / REJECTED / CANCELLED / EXPIRED；默认30分钟，过期后批准不可执行。批准绑定最终payload、摘要、Incident版本及可选诊断Session；原建议与人工修改稿分别保存。批准后的payload不可直接修改，变更需重新申请。

批准只表示内容通过审核。执行状态与业务结果独立呈现，只有事务成功才显示workOrderId。拒绝、取消或过期不创建工单；批准后目标变更、Incident版本变化、用户撤权或诊断证据失效均阻止执行。

申请/决定/创建/动作使用Idempotency-Key，完整内容摘要检验相同请求；同键异参409。重复成功请求重新鉴权后返回原结果，不能因首次成功已改变Incident版本而再次创建。

## 创建与事务

工单创建以approvalId + approvedVersion作为稳定业务键。锁定Incident后在同一短事务提交工单、PRIMARY占位、关联、历史、Timeline、Incident更新与工单专用Outbox，避免并发产生两个活动主工单。不同批准请求争用同一PRIMARY时返回既有活动工单，并保存本次执行关联。

任何创建或关联失败均整体回滚；失败执行记录在业务事务之外保留。模型、HTTP、Milvus、SSE与消息发送不进入事务。

### 工单事件投递

RocketMQ 模式下，启用 Worker 后由工单 Outbox 独立投递到 `oncall-ticket-event`，可通过 `ONCALL_MQ_TICKET_TOPIC` 配置。上线前先创建 Topic，且必须与告警 Topic 不同。执行 `./scripts/rocketmq-local.ps1 -Action start` 可重复配置本机两个 Topic，自定义名称时传入同值的 `-TicketTopic`。本地传输模式下保留待发记录。

工单状态变更（包括恢复确认、正常关闭及人工例外关闭）与更新事件在同一事务提交。

V52 保留历史 `NEW` 行与稳定事件 ID。启用 RocketMQ Worker 后，历史待发和新事件都会进入独立 Topic。消息 Key 为 `eventId`，Tag 为 `TICKET_CREATED` 或 `TICKET_UPDATED`，JSON 含事件 ID、类型、schemaVersion、Incident ID、工单 ID 和发生时间。Broker 确认后状态才变为 `PUBLISHED`。租约到期会用相同 ID 重试，Topic 消费者需以 ID 去重。企业微信通知由独立的订阅和交付策略管理。

管理员可用 `GET /api/v1/admin/ticket-outbox` 查询最近 100 条记录，以及用 `POST /api/v1/admin/ticket-outbox/{id}/replay` 重放 DLQ 记录。重放要求 `X-OnCall-Client: web` 和 JSON `reason`，保留原事件 ID 和累计认领数，并写可靠性审计。

## 状态与操作

本轮支持CREATED → ASSIGNED → IN_PROGRESS → WAITING_VERIFY及有理由退回调查。分配需有效责任人，写操作携带expectedVersion；冲突409，不能静默覆盖。

提交验证必须记录真实实际处置、执行时间、操作结果与证据。AI建议不作为已执行事实，输入中的命令只作为文本，不执行。缺少恢复验证时禁止RESOLVED/CLOSED，继续调查不代表恢复通过。

审批、执行失败与工单流转均保留操作者、时间、版本和安全错误码。前端提供原文与批准稿、到期、执行结果、工单详情与历史；权限失效清空缓存，页面切换不会显示迟到请求结果。

## 验收

必须覆盖operator申请/admin批准、禁止自批、admin跨范围拒绝、过期/拒绝/取消、批准与执行分离、幂等与并发、Incident版本冲突、证据撤回、失败回滚和失败审计留存、工单状态冲突以及无恢复验证禁止关闭。

开发验证使用隔离H2或事务回滚MySQL测试，关闭通知；不向正式库注入可发送的合成告警。新增数据库表字段含中文注释，既有成功迁移不可修改。真实迁移、测试数量与最终范围以本轮验收记录为准。

## 首版实现约定

当前只支持PRIMARY主工单，明确purpose的并行多工单仍是原PRD缺口。列表最多100条，尚非完整工单运营检索。PENDING到期持久转EXPIRED并追加一次Timeline；已APPROVED的历史决定不改写，执行时单独检查原有效期并拒绝过期动作。

审批原稿与批准稿是人类提交的独立审计记录，当前工单作用域内可读；来源知识撤回会阻止基于关联Session的新执行，诊断正文沿用原撤回策略。此版本不自动把人工批准记录删除或当作已审核知识回灌，敏感内容分级撤销需后续治理策略。

接口支持GET /approvals?incidentId=...和GET /work-orders?incidentId=...及Incident路径别名；GET /approvals/{id}/executions提供独立失败/成功尝试，审批状态与执行状态分别展示。创建、决定、执行和动作成功均HTTP200，写接口要求Idempotency-Key和X-OnCall-Client。

数据库V20/V21新增8表75字段11外键，迁移目标总计43张项目表、381字段、37外键。字段字典已同步，实际迁移结果以最终验收为准。

## 事务与运维限制

本地执行HTTP入口在业务短事务回滚之后另开事务记录失败尝试；此版本不承诺被其他外层事务调用时失败审计也能独立提交。统一使用现有队列互斥锁串行化审批/工单写入，再锁Incident，优先保证正确性；高并发容量需后续压测和锁粒度调整，不宣称已满足PRD吞吐NFR。

新增字段首次MySQL验证发现VARCHAR大文本超过行宽，尚未成功的V20改为LONGTEXT并保留4000字符接口限制；只清理了此次失败迁移的两张空表和失败历史行，不修改成功迁移或业务记录。

## 最终验收（2026-11-06）

后端374项测试通过，0失败/错误/跳过；JaCoCo行覆盖89.83%。包含新增28项审批工单集成测试，真实MySQL5项（新增审批/工单原子回滚验证），前端83项单测、24项模拟Edge浏览器、类型/lint/build均通过。V20/V21已在本机MySQL实际迁移，43张项目表、381字段、37外键，中文注释与InnoDB验证通过。

隔离HTTP实测operator申请、admin批准、批准时无工单、并发执行同一批准只建1张工单；完成指派/开始/真实处置记录后进入WAITING_VERIFY，缺验证CLOSE返回409。4条历史保留，进程已清理，未写正式业务记录或发送通知。

[开发验收](verification/approvals-tickets-development.json)、[隔离HTTP记录](verification/tickets-real-smoke.json)。前端首轮发现事件表达式与同Incident刷新触发生命周期重置问题，修正后完整重跑通过；MySQL首轮行宽失败修正后亦完整重跑通过。保留早期失败日志，不将其算作成功。运行包尚未替换，本轮无自动通知或修复命令。

使用流程：operator提交草案 → 退出并以admin审核 → 显式创建工单 → admin指派 → 执行人记录处置并提交验证。下一切片为连续窗口恢复验证与Incident/工单关闭约束，然后复盘审核回灌。
