# 恢复验证与关闭约束

本轮实现连续窗口恢复验证、工单及Incident正常恢复/关闭，以及关闭后复发关联。平台只读取登记的监控目标，不执行生产修复命令。人工例外关闭MANUAL_OVERRIDE尚未交付，不能绕过验证。

## 规则与输入

规则按服务、环境和版本保存，管理员登记固定指标、单位、LTE/GTE阈值、窗口、预期间隔、覆盖率、新鲜度及PASS有效期。指标仅限HEAP_USED_BYTES（bytes）、THREAD_COUNT（threads）、PROCESS_CPU_LOAD（ratio）。规则不接收URL或自由PromQL，实际查询沿用已登记目标和Tool Guard。

窗口30～1800秒，覆盖率至少80%，单次最多100样本；Prometheus现有连接器固定30秒步长，规则宜选择30秒间隔。不同采样规则可能因覆盖不足返回UNKNOWN，不宣称监控源自动按任意间隔采样。

用户只能提交ruleId与工单版本，不能提交自动验证的样本或PASS结论。窗口必须在真实处置performedAt之后；尚未覆盖完整窗口时返回UNKNOWN并说明等待原因，后续重试创建新验证任务与新幂等键。

## 异步任务与结论

任务状态QUEUED/RUNNING/COMPLETED/FAILED/CANCELLED与业务结果PASS/FAIL/UNKNOWN分别保存。GET刷新和轮询只读取，不重新启动任务。短事务领取后在锁外外呼，设置期限、租约和有界线程；进程中断不能误判PASS。

仅受控REAL_REMOTE、SUCCESS的历史数值指标进入自动通过判断。SELF瞬时快照、健康UP、部署版本、MOCK数据、未配置或监控离线均不能产生真实PASS。

- 可信且新鲜的越界样本给FAIL。
- 缺样、陈旧、错误单位、未来时间、重复冲突、间隙过大或来源不完整给UNKNOWN。
- 全部必要样本在连续窗口满足阈值、覆盖和新鲜度才PASS；不把平均值正常当连续恢复。

样本只保存安全数值、指标名、单位、观察时间、来源与Evidence ID，结果摘要带hash；不存原始敏感响应。规则、目标、服务环境、严重度、处置版本和新增FIRING基线参与当前性核验，旧PASS不允许在上下文变化后继续关闭。

## 恢复与关闭

独立recovery-actions接口承接RESOLVE/CLOSE，原工单/Incident普通状态接口继续拒绝绕过验证。所有动作需要当前权限、作用域、expectedVersion、稳定Idempotency-Key、有效checkId、客户影响、理由和恢复时间。

工单WAITING_VERIFY → RESOLVED → CLOSED，绑定对应PASS与处置版本；Incident须先进入MITIGATED，所有关联工单已恢复才可RESOLVED，全部已关闭才可CLOSED。必须没有未处理FIRING与待处理关键告警。FAIL/UNKNOWN、已过期PASS、目标或规则变更、新告警、处置更新均阻止常规关闭。

恢复时间不能晚于验证窗口终点，也不能早于实际处置/故障开始。关闭记录保留客户影响、恢复与关闭时间；复盘发布作为后续独立任务，不与关闭互为前置。

## 复发

Incident关闭后释放活动聚合槽。同类新FIRING创建新Incident，以recurrence_of关联最近关闭记录，保留旧恢复/关闭时间。发生时间不晚于旧关闭时间的迟到告警不当作新复发；旧记录收到迟到RESOLVED也不改写历史。

RESOLVED观察期收到新FIRING则回到INVESTIGATING，并重新要求恢复验证。复发通知沿用已有新Incident通知机制；开发验收关闭通知，不向正式群发送合成消息。

## 接口与边界

- GET/POST /api/v1/recovery-rules：规则查询和登记新版本。
- POST /api/v1/work-orders/{id}/recovery-checks：创建异步验证。
- GET /api/v1/work-orders/{id}/recovery-checks；GET /api/v1/recovery-checks/{id}：历史与状态。
- POST /api/v1/work-orders/{id}/recovery-actions：工单恢复/关闭。
- POST /api/v1/incidents/{id}/recovery-actions：事件恢复/关闭。

本轮仍为单库事务，未实现跨服务Seata、例外审批、完整多指标规则组合或真实业务Prometheus部署。真实外部数据联调与模拟连接器判定测试必须分别记账；本机只有SELF时UNKNOWN是正确结果。

## 采样与事实保护细节

为保证连续性，最大相邻间隙不得超过规则采样间隔，首尾也须落在一个间隔以内；这是在覆盖率下限之外的保守限制。比较使用完整时间精度，间隙多出纳秒也不能绕过。陈旧样本不会当作当前故障FAIL，而给UNKNOWN。

RESOLVE确认恢复时间和客户影响；CLOSE读取并保留数据库原值，不用关闭请求覆盖恢复事实。当前兼容Action请求仍要求这些字段，CLOSE仅将其作为表单兼容输入，服务端忽略业务写值。所有规则、样本和关闭动作受既有工单作用域限制。

Prometheus实际未接通时只验证连接器契约或显式模拟数据，不能宣称真实远程PASS。scripts/recovery-real-smoke.mjs将使用真实SELF观察并等待30秒窗口，预期UNKNOWN且拒绝恢复，是本机环境下诚实的真实验收场景。

## 过期后重新验证

Incident尚未关闭时，已RESOLVED或CLOSED的工单允许新增只读验证任务，不重开工单、不修改处置和历史恢复事实。关闭资格取该工单最新验证，最新任务仍在运行、FAIL或UNKNOWN时不能跳过它选择更早PASS。工单关闭和Incident恢复/关闭均重新核对最新证据；Incident已关闭后不再创建验证任务。

## 最终验收（2026-11-07）

后端435项测试通过，0失败/错误/跳过；行覆盖89.95%。新增61项恢复专项（43集成、14判定、4复发），真实MySQL5项可靠性检查通过。前端94单测、28模拟Edge浏览器、类型/lint/build全部通过。V22/V23已实际迁移，46张项目表、437字段、42外键，中文注释与InnoDB验证通过。

最终包真实SELF验收等待31秒后给COMPLETED/UNKNOWN（RECOVERY_SOURCE_UNAVAILABLE），重复请求同checkId，恢复操作409且工单保持WAITING_VERIFY；隔离H2进程清理完成，未写正式业务数据或发送通知。远程PASS、FAIL与完整关闭由显式模拟连接器测试覆盖，不当作真实外部监控联调成果。

[开发验收](verification/recovery-closure-development.json)、[真实SELF验收](verification/recovery-real-smoke.json)。末轮补齐过期重验与最新结果优先后，完整回归和真实脚本均重跑；新运行包尚未替换。下一需求切片为复盘草稿、人工审核及知识回灌。
