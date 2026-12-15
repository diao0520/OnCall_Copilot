# 复盘审核与知识回灌

本轮实现从真实Incident、工单、恢复验证和时间线生成确定性复盘草稿，经独立人工审核后发布到现有知识链路。草稿由模板生成，不伪装模型输出；平台不自动确认根因。

## 版本与审核

Incident进入RESOLVED或CLOSED后可创建草稿。内容包含概述、根因及是否人工确认、影响、实际处置、恢复验证、限制与行动项；来源快照保存真实时间和记录ID，缺失项明确留待补全。

状态为DRAFT → IN_REVIEW → APPROVED → PUBLISHED；拒绝进入CHANGES_REQUESTED，撤回为WITHDRAWN。作者不能审核自己版本，审核角色与服务环境范围每次重新校验，管理员不跨作用域。修改已发布内容必须创建新修订并重新审核，审核绑定内容hash和具体版本，不能沿用旧批准。

写请求要求expectedVersion与Idempotency-Key，同键异参返回409。原稿、修订和审核历史保留；审批成功不等于知识已经可召回。

## 发布与索引

审核通过后显式发布，创建受管理POSTMORTEM知识文档、版本和异步任务，保存postmortemId → kbDocumentId → kbVersionId。切片、向量化与索引复用既有worker，外部Embedding/Milvus调用不进入长事务。失败保留错误码并允许受控重试，重复发布不能重复创建文档/版本/索引。

复盘PUBLISHED、修订审核状态有效、关联知识版本正确，且复盘索引状态及实际向量索引均READY时才参与KEYWORD、DENSE或HYBRID召回。向量关闭、未配置或失败均不可借关键词路径提前进入诊断。

已发布旧版本在新修订审核/索引期间可继续检索；新版本成功后切换活动版本。撤回先在权威数据库禁用所有关联版本，再异步清理向量。即使Milvus离线也须立刻排除新检索，历史检索和诊断引用按当前门禁复核。

## 防绕过与隔离

受管理复盘不能通过通用知识版本/发布/重建/删除接口绕过审核，发布worker通过受控内部路径管理。普通独立上传的知识仍按原知识治理策略处理，不能把手工上传同名POSTMORTEM当作本流程审核完成。

知识详情允许在授权范围内查看索引进度，检索与历史引用另有严格READY门禁；两者不能混淆。所有内容按Vue文本渲染，模型或文档中的命令不执行。复盘不会自动发送企业微信消息。

## 接口

POST /api/v1/incidents/{id}/postmortems创建草稿；GET同路径列出历史；GET /api/v1/postmortems/{id}读取内容、来源快照及修订记录。

PUT /api/v1/postmortems/{id}修订草稿；POST /api/v1/postmortems/{id}/actions执行SUBMIT、APPROVE、REJECT、PUBLISH、WITHDRAW、REVISE、RETRY_INDEX。发布与索引状态分别展示，不能将PUBLISHED标签当READY。

## 本轮范围

仍为单库实现，未增加自动根因确认、复杂行动项督办、完整组织RBAC或跨服务Seata。真实回灌验收应使用独立H2和随机Milvus集合，明确关闭通知，不读取正式.env；模拟索引测试不能代替真实Embedding/Milvus记录。

## 实现细节

GET /postmortems/{id}/revisions在当前作用域内提供已保存历史修订正文与审核摘要；草稿编辑保留当前修订，显式REVISE新建修订，已审核/已发布内容不可原地编辑。行动项首版为人工填写的结构化区域文本，尚未实现独立负责人/截止日期/督办状态表。

PUBLISH后先等待切片和索引；FAILED或WAITING_CONFIGURATION需显式RETRY_INDEX，重试复用原文档与版本并重新调度底层任务，不自动无限循环。WITHDRAW覆盖全部历史发布版本，即使当前新修订仍为DRAFT也必须撤旧内容。

V24/V25目标50张项目表、473字段、47外键，全部新增字段保留中文注释。现有独立手工POSTMORTEM知识上传兼容，其来源与审核属性不等于本复盘流程；受管理复盘的原文档不能通过通用接口被覆盖。

回灌Markdown附源Incident/Postmortem/修订ID及原始时间线摘要，保留真实时间戳而非生成虚构时间。草稿标题按知识文档长度约束截断，完整Incident仍保留在来源快照。真实脚本scripts/postmortem-real-smoke.mjs用显式模拟HTTP监控完成恢复前置，Embedding/Milvus均真实本机服务；不得把模拟监控PASS称为生产恢复实测。

## 最终验收（2026-11-07）

后端474项测试全部通过，0失败/错误/跳过；JaCoCo行覆盖90.19%。新增39项复盘集成测试；前端103单测、33模拟Edge浏览器、类型/lint/build通过。真实MySQL V24/V25已迁移，总50表473字段47外键，中文注释与InnoDB及5项可靠性检查通过。

隔离HTTP真实验收完成：显式模拟监控用于关闭前置，人工审核后真实本地Embedding生成1024维向量并写入随机Milvus集合；READY后KEYWORD和DENSE可召回，通用publish被拒，WITHDRAW后三种策略均不可召回。应用、模拟监控与随机集合已清理，未写正式业务记录或发送通知。

首轮完整回归暴露旧恢复窗口的微秒边界问题，统一数据库精度及完整端点采样后完整重跑通过；真实脚本首轮使用不同startsAt信号被RECOVERY_ACTIVE_ALERTS正确拦截，修正同一信号后重跑成功。失败日志保留，不计作成功。

[开发验收](verification/postmortem-knowledge-development.json)、[真实Embedding/Milvus回灌](verification/postmortem-real-smoke.json)。新运行包尚未替换，模板草稿不称AI生成，模拟监控PASS不称真实生产恢复。
