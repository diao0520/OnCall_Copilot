# 第一阶段 HTTP API

> 2026-11-16 更新：知识库新增 multipart 多格式上传，search.strategy 支持 KEYWORD/BM25/SPARSE/DENSE/HYBRID；详见 [多格式上传协议](DOCUMENT-INGESTION.md) 与 [BM25检索](SPARSE-BM25.md)。

前缀 /api/v1。后台采用 Authorization: Basic base64(username:password)，仅本地开发；所有后台写请求还须 X-OnCall-Client: web，Content-Type: application/json。所有响应含 code/message/data/requestId/timestamp，X-Request-Id 可提交1～100位字母数字、点、下划线和短横线。

| 方法 | 路径 | 功能 |
|---|---|---|
| GET | /auth/me | 校验凭据，查询当前用户名角色 |
| POST | /alerts/webhook/generic-demo | HMAC告警接入，提交成功返回202 |
| GET | /incidents | 分页，page≥1、size1～100，支持status/environment/service精确筛选 |
| GET | /incidents/{id} | 事件详情 |
| GET | /incidents/{id}/alerts | 关联告警，当前上限500条 |
| GET | /incidents/{id}/timeline | 追加式时间线，当前上限500条，按库内序号排列 |
| POST | /incidents/{id}/transitions | ACKNOWLEDGE / START_INVESTIGATION / MARK_MITIGATED / RETURN_TO_INVESTIGATION / RELEASE_ACKNOWLEDGEMENT（事件负责人或管理员取消认领，需理由及预期版本） |
| GET | /incidents/{id}/force-close-requests | 查看范围内事件的强制关闭审批历史 |
| POST | /incidents/{id}/force-close-requests | 工单执行权限。提交 `expectedIncidentVersion`、`reason`、`risk`、`customerImpact`，30 分钟有效 |
| POST | /incidents/{id}/force-close-requests/{requestId}/decisions | 独立人员持工单审批权限提交 `decision`（`APPROVE` 或 `REJECT`）及 `reason`，批准时再次校验事件版本和权限 |
| GET | /admin/outbox | 仅admin，最近100条Outbox状态/重试数 |

健康检查 GET /actuator/health 无需认证。

## Webhook 签名

三个头：X-OnCall-Timestamp 为 ISO8601 Instant；X-OnCall-Nonce 为8～100位字母数字/点/下划线/短横线；X-OnCall-Signature 为 sha256= 后接64位十六进制。

签名内容严格为 UTF8(timestamp + LF + nonce + LF) 后拼接原始正文byte[]，HMAC-SHA256使用 ONCALL_WEBHOOK_SECRET，常数时间比较摘要。时间偏差最大300秒，nonce保留600秒；业务幂等独立于nonce。

Generic字段：sourceEventId、status(FIRING/RESOLVED)、title、alertName、service、environment(dev/test/staging/prod)、cluster、startsAt、occurredAt必填；namespace、instance、severity可选。P0/P1/P2分别映射SEV1/SEV2/SEV3，未知未提供写UNKNOWN，不捏造默认正常值。批量和SkyWalking格式尚未支持。

202表示接入事务完成，data为 ingestId/acceptedCount/duplicateDelivery，不承诺Incident、通知或诊断完成。状态命令data为 action/expectedVersion/reason，版本从0开始，重复旧版本请求返回409，无重复写副作用。当前尚未存储Idempotency-Key响应快照。

错误：400字段或JSON错误、401认证/签名/时间窗失败、403作用域/客户端头/来源拒绝、404资源不存在、409nonce重放/事件冲突/非法迁移/版本冲突、413请求体过大、415媒体类型错误、429限流、503数据库不可用。错误不包含原始载荷或SQL堆栈。

## 本次可靠性与SkyWalking扩展

POST /alerts/webhook/skywalking-demo接收Apache AlarmMessage数组，整批最多100条，HMAC对原始整批byte[]校验且nonce仅登记一次，成功acceptedCount等于批次条目数。未知/不完整实体映射拒绝，不把实例名猜成服务。官方静态headers通过本机签名代理转换；本轮未连接真实OAP。

GET /admin/dlq返回本地毒消息隔离摘要(hash、大小、固定原因)，不是Broker DLQ完整列表；Broker DLQ用管理工具或专项脚本查询。GET /admin/notifications返回通知任务状态，POST /admin/notifications/{id}/retry仅允许明确失败DLQ。POST /admin/outbox/{id}/replay仅允许发布DLQ，保持eventId，重置失败计数但保留send_attempts，并记录reliability_audit。两个写接口均要求admin、X-OnCall-Client:web以及JSON {reason}；无理由400，越权403，未知任务404，状态不允许409。

GET /admin/notification-channels/wecom 返回管理员可见的全局启用标志、暂停状态、版本与最后修改信息。PUT 同一路径接受 {paused,expectedVersion,reason}，需要管理员认证及 X-OnCall-Client:web，版本冲突返回 409。暂停后停止认领新通知，已经认领的发送可能继续。恢复可能发送满足条件的积压，两项操作均写审计。机器人连接地址和密钥由部署配置管理。

Outbox现在PUBLISHED表示所选消息传输已成功确认：rocketmq模式为Broker SEND_OK，local模式为本地事务消费者提交。请求202仍只承诺已持久化接入，不承诺已经消费或通知送达。

## I2知识库第一切片

POST /knowledge/documents(JSON Markdown)返回202 docId/versionId/taskId；GET /knowledge/documents支持分页及service/environment/docType/component过滤；GET /knowledge/documents/{id}含版本列表，GET /knowledge/documents/{id}/versions/{vid}/chunks返回真实行号片段。GET /knowledge/tasks/{id}用于任务轮询。

POST /knowledge/documents/{id}/versions必须expectedVersion且只能更换正文，主题元数据改变409；POST /knowledge/documents/{id}/publish {versionId,expectedVersion}由admin人工发布CHUNKED版本；DELETE /knowledge/documents/{id}?expectedVersion=N逻辑删除，202后所有正文读取及搜索隐藏；POST /knowledge/documents/{id}/reindex {expectedVersion}仅重试FAILED最新版本。全部写操作admin+客户端头，所有读操作当前作用域二次鉴权。

POST /knowledge/search {query,service,environment,docType?,component?,limit?}返回strategy=KEYWORD_V1、embeddingStatus=NOT_CONFIGURED和items，包含docId/versionId/chunkId/sectionTitle/startLine/endLine/textContent/versionNo/score。只查询已人工发布的当前CHUNKED有效版本；草稿、过期、弃用、删除及越权资料排除，无命中时返回空items。尚无Embedding、向量相似度或AI推理。

## 向量索引与可追溯混合检索

- GET /knowledge/retrieval-capabilities：公开vectorEnabled、支持策略、模型/修订/维度/集合；不公开端点与密钥。
- POST /knowledge/documents/{id}/vector-index：JSON {versionId,expectedVersion}，仅admin，202返回indexId/docId/versionId/status/profileId。配置关闭503；未切片或模型集合配置冲突409。
- GET /knowledge/vector-indexes/{indexId}：根据关联文档二次授权，返回独立索引状态PENDING/EMBEDDING/INDEXING/READY/FAILED/DELETED及安全模型元数据。
- POST /knowledge/search：新增strategy KEYWORD/DENSE/HYBRID、allowFallback（缺省true）。响应strategy为实际路径，并含requestedStrategy/degraded/degradedReason/embeddingStatus/retrievalSessionId；命中保留keywordRank/denseRank。默认仍KEYWORD。
- GET /knowledge/retrieval-sessions/{id}：仅发起用户可读且24小时到期，重新校验引用的当前授权、active版本和有效期，旧内容不可通过会话绕过撤权或删除。

向量路径无配置/索引/可用服务时，允许降级则显式KEYWORD_V1和原因，不允许则503。部分索引覆盖会标PARTIAL_VECTOR_INDEX，不伪装为完整召回。RRF得分不是概率。所有后台写/搜索POST仍要求X-OnCall-Client:web。真实服务本轮未接入。

## AI 辅助诊断

新增 Incident 手动异步诊断、结构化报告、历史记录、可恢复 SSE 和人工反馈，详见 [诊断接口与约束](DIAGNOSIS.md)。写操作沿用 Idempotency-Key 与 X-OnCall-Client 校验，诊断本身不执行修复命令。

## 账号、规则预览与审计补全

浏览器改用 `POST /auth/login` 的 `accessToken`，后续发送 `Authorization: Bearer <token>`；脚本兼容 Basic。登录、退出和管理动作仍须 `X-OnCall-Client: web`。完整请求字段、角色默认与显式权限覆盖语义见 [业务管理说明](P0-BUSINESS-MANAGEMENT.md)。

| 方法 | 路径 | 用途 |
|---|---|---|
| POST | /auth/login | username/password 换取 30 分钟令牌 |
| POST | /auth/logout | 撤销当前令牌 |
| POST | /auth/users/{name}/revoke | 管理员撤销账号所有会话 |
| POST | /auth/users/{name}/unlock | 管理员携 expectedVersion 解锁并撤销旧会话 |
| GET | /admin/permissions | 操作权限目录 |
| POST | /admin/rules/preview | source/alert 模拟当前启用规则，不创建事件 |
| GET | /admin/audits | kind/id/page/size 查询配置历史 |

用户写入新增 `permissions`：null 为角色默认、空数组为只读、非空数组为显式集合；读取新增 permissions/permissionOverrides/lockedUntil/failedLoginCount。角色支持 VIEWER。`ACTION_PERMISSION_DENIED` 表示未授权该动作，`INVALID_PERMISSION` 表示配置了未知权限。
