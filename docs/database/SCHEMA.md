# 数据库表与字段字典

V24/V25目标结构：50张项目表、473字段、47外键。实际迁移以验收记录为准，成功迁移不可变。

## alert_source

告警来源配置。

| 字段 | 说明 |
|---|---|
| code | 来源唯一编码；Webhook路径使用此值 |
| enabled | 启用标记：1允许接入，0拒绝接入 |

## dispatcher_lock

消息消费和隔离的短事务互斥锁。

| 字段 | 说明 |
|---|---|
| id | 锁记录主键；当前固定1，通过FOR UPDATE串行化短事务 |

## webhook_nonce

Webhook请求防重放记录；与业务幂等分开。

| 字段 | 说明 |
|---|---|
| source_code | 来源编码；与nonce组成防重放联合主键 |
| nonce | 一次HTTP请求的随机令牌；同批次仅登记一次 |
| expires_at | 防重放记录到期时间（UTC）；当前保留600秒 |

## alert_event

标准化有效告警事件；重复投递不重复创建。

| 字段 | 说明 |
|---|---|
| id | 有效告警事件ID（UUID）；区别于Outbox消息业务ID |
| source_code | 告警来源编码，由服务端来源路径识别 |
| dedupe_key | 业务幂等SHA-256；包含来源、源事件、周期起点及状态 |
| signal_key | 信号周期SHA-256；来源、源事件ID和周期起点，不含状态 |
| group_key | 聚合SHA-256；环境、集群、命名空间、服务、告警名，不含临时实例 |
| payload_hash | 规范化字段序列化SHA-256；检测同业务事件内容冲突 |
| source_event_id | 上游稳定事件ID；SkyWalking按范围、实体、规则、起点生成 |
| status | 来源状态：FIRING触发、RESOLVED源恢复；不代表Incident恢复 |
| severity | 标准严重性：SEV1至SEV4或UNKNOWN |
| title | 受长度限制的显示标题；不作为可执行指令 |
| alert_name | 告警规则或指标名称，参与默认聚合键 |
| service | 规范化服务编码；用于聚合和作用域授权 |
| environment | 环境编码：dev/test/staging/prod；不同环境禁止合并 |
| cluster_name | 所属集群；参与聚合范围隔离 |
| namespace_name | 命名空间；缺省为空字符串，参与聚合范围隔离 |
| instance | 来源实例标识，可空；默认不参与多实例聚合键 |
| occurred_at | 来源或业务事件发生时间（UTC） |
| received_at | 服务端接收时间（UTC），区别于来源发生时间 |

## alert_delivery

告警投递条目；批次内逐条记录，包含业务重复投递。

| 字段 | 说明 |
|---|---|
| id | 投递条目ID（UUID）；同一HTTP批次内各条目独立 |
| source_code | 告警来源编码，由服务端来源路径识别 |
| event_id | 关联有效告警事件ID，对应alert_event.id |
| request_id | HTTP请求追踪ID；同批次条目可共享 |
| duplicate_delivery | 业务重复标记：1复用已有事件，0创建新事件 |
| received_at | 服务端接收时间（UTC），区别于来源发生时间 |

## outbox_event

事务发件箱；可靠发布、租约和失败恢复。

| 字段 | 说明 |
|---|---|
| id | 内部记录ID（UUID） |
| event_id | 稳定消息业务ID；发布重试及人工重放保持不变 |
| alert_event_id | 关联有效告警事件ID，对应alert_event.id |
| status | PENDING待发/PUBLISHING租约处理中/PUBLISHED传输确认/DLQ发布死信；确认不等于已消费 |
| attempts | 当前发布失败计数；到上限进DLQ，人工重放可重置 |
| next_attempt_at | 下一次允许重试时间（UTC）；用于有限退避 |
| created_at | 记录创建时间（UTC） |
| published_at | 传输确认时间（UTC）；MQ模式仅SEND_OK后记录，未确认为空 |
| last_error | 脱敏错误类型或固定错误码；不保存凭据或原始报文 |
| claim_token | 本轮租约所有权令牌；回写必须匹配，防止过期持有者覆盖 |
| lease_until | 发布租约到期时间（UTC）；过期可重领，不代表未发送 |
| send_attempts | 累计发布认领或发送尝试次数，含过期重领；不是失败计数 |
| trace_id | 首次有效接入的请求关联ID，历史记录可为空 |

## processed_event

消费组级幂等标记；与业务处理同事务提交。

| 字段 | 说明 |
|---|---|
| event_id | 已处理消息业务ID；与consumer_group组成联合主键 |
| processed_at | 消费组成功处理的事务内记录时间（UTC）；提交后才ACK |
| consumer_group | 消费者组；与事件ID组成组级幂等范围 |

## incident

故障事件；聚合有效告警并支持人工认领处置。

| 字段 | 说明 |
|---|---|
| id | 内部记录ID（UUID） |
| group_key | 聚合SHA-256；环境、集群、命名空间、服务、告警名，不含临时实例 |
| title | 受长度限制的显示标题；不作为可执行指令 |
| severity | 标准严重性：SEV1至SEV4或UNKNOWN |
| status | OPEN/ACKNOWLEDGED/INVESTIGATING/MITIGATED；RESOLVED/CLOSED需后续恢复验证流程 |
| service | 规范化服务编码；用于聚合和作用域授权 |
| environment | 环境编码：dev/test/staging/prod；不同环境禁止合并 |
| cluster_name | 所属集群；参与聚合范围隔离 |
| namespace_name | 命名空间；缺省为空字符串，参与聚合范围隔离 |
| alert_count | 已关联有效Alert Event数，包含关联RESOLVED；不是投递次数或活跃实例数 |
| version | 乐观锁版本从0起；状态变更及首条之后的有效事件追加递增 |
| assignee_id | 当前责任人账号；未认领可空 |
| first_occurred_at | 已关联事件发生时间最小值（UTC）；不是首次HTTP接收时间 |
| last_observed_at | 已关联事件发生时间最大值（UTC）；迟到事件不使其倒退 |
| acknowledged_at | 首次人工认领时间（UTC）；未认领为空，不覆盖首次时间 |
| resolved_at | 人工确认实际恢复UTC |
| closed_at | 关闭UTC不因复发改写 |
| customer_impact | 人工确认客户影响 |
| recurrence_of | 复发关联旧事件ID保留旧结束时间 |

## active_incident_group

活动聚合键与Incident唯一映射。

| 字段 | 说明 |
|---|---|
| group_key | 活动聚合键主键；同一范围仅有一个活动Incident |
| incident_id | 唯一关联Incident ID；对应incident.id |

## alert_signal

来源告警周期的最新状态水位；保护乱序事件。

| 字段 | 说明 |
|---|---|
| signal_key | 信号周期SHA-256主键；与alert_event.signal_key一致 |
| latest_status | 水位对应来源状态FIRING/RESOLVED；相同时间优先保留RESOLVED |
| latest_occurred_at | 最新可信来源时间水位（UTC）；旧事件不得倒退状态 |
| incident_id | 信号关联Incident，可空；孤立恢复信号不创建Incident |

## incident_alert_rel

Incident与有效告警事件关联；业务事件再次防重。

| 字段 | 说明 |
|---|---|
| incident_id | 关联故障事件ID，对应incident.id |
| event_id | 关联alert_event.id；全表唯一，防止跨消费组重复关联 |

## incident_timeline

追加式故障时间线；与业务变更同事务提交。

| 字段 | 说明 |
|---|---|
| id | 内部记录ID（UUID） |
| sequence_id | 数据库自增顺序号；按服务端因果顺序展示，不作业务幂等键 |
| incident_id | 关联故障事件ID，对应incident.id |
| event_type | 事件类型，如INCIDENT_CREATED/ALERT_GROUPED/ALERT_RESOLVED/STATUS_CHANGED |
| summary | 可展示的操作摘要；不含密钥或模型私有推理 |
| actor_id | 操作者账号或明确的系统身份 |
| occurred_at | 时间线记录时间（UTC），区别于告警源发生时间 |

## mq_quarantine

永久无效MQ消息隔离摘要；不保存原始正文。

| 字段 | 说明 |
|---|---|
| id | 内部记录ID（UUID） |
| consumer_group | 隔离所属消费组；与message_key消息哈希组成隔离去重范围 |
| event_id | 预留消息业务ID，可空；当前隔离实现不填充 |
| message_key | 收到的原始消息字节SHA-256；不是发送方声明的业务Key |
| reason | 固定原因：INVALID_SCHEMA/UNKNOWN_EVENT/PAYLOAD_MISMATCH/INVALID_JSON/PAYLOAD_TOO_LARGE |
| broker_message_id | 可安全记录的Broker消息ID，可空；不是稳定业务ID |
| payload_size | 原始消息字节数；正文不存入此表 |
| created_at | 记录创建时间（UTC） |

## notification_task

通知任务；业务去重，网络发送在事务外执行。

| 字段 | 说明 |
|---|---|
| id | 内部记录ID（UUID） |
| incident_id | 关联故障事件ID，对应incident.id |
| kind | 通知业务类型；当前INCIDENT_CREATED，与incident_id联合唯一 |
| status | PENDING待发/CLAIMED发送中/SENT确认/DELIVERY_UNCERTAIN送达未知/DLQ死信/SUPPRESSED已抑制；抑制及未知态不自动重发 |
| message_text | 受控通知文本快照；生成器限制1800个UTF-8字节，不含机器人密钥 |
| attempts | 认领发送次数，发送前递增，包含送达不确定；不是仅失败次数 |
| next_attempt_at | 下一次允许重试时间（UTC）；用于有限退避 |
| created_at | 记录创建时间（UTC） |
| sent_at | HTTP及平台业务码均确认成功的时间（UTC）；未确认为空 |
| lease_until | 发送租约到期时间（UTC）；过期转送达未知，不能假定未发送 |
| claim_token | 本轮租约所有权令牌；回写必须匹配，防止过期持有者覆盖 |
| last_error | 脱敏错误类型或固定错误码；不保存凭据或原始报文 |
| trace_id | 创建通知任务时的请求关联ID，历史记录可为空 |

## notification_channel_gate

通知通道跨实例频控门禁。

| 字段 | 说明 |
|---|---|
| channel | 通道唯一编码；当前WECOM企业微信 |
| next_allowed_at | 通道下一次允许认领发送时间（UTC）；数据库行锁协调 |
| paused | 管理员暂停新通知认领 |
| version | 通道控制乐观锁版本 |
| updated_by | 最近修改通道控制的操作者 |
| updated_at | 最近修改通道控制时间UTC |

## reliability_audit

可靠性管理操作审计；保留重放与重试原因。

| 字段 | 说明 |
|---|---|
| id | 内部记录ID（UUID） |
| actor_id | 操作者账号或明确的系统身份 |
| action | 审计动作：OUTBOX_REPLAY/NOTIFICATION_RETRY/BROKER_DLQ_REPLAY_TEST/NOTIFICATION_SUPPRESS |
| target_id | 目标发布任务、通知任务或消息业务ID；类型由action确定 |
| reason | 原因说明；不得包含密钥或敏感原始正文 |
| created_at | 审计创建时间（UTC）；管理操作同事务，验证程序另行标记 |

## kb_lock

知识库上传幂等与任务认领专用锁；不占用告警消费锁。

| 字段 | 说明 |
|---|---|
| id | 知识库短事务互斥锁主键；固定为1 |

## kb_document

知识主题元数据与生效版本指针；正文存于独立版本。

| 字段 | 说明 |
|---|---|
| id | 知识主题ID（UUID） |
| title | 文档标题，不是可执行指令 |
| doc_type | 来源类型：RUNBOOK、POSTMORTEM、FAQ、ARCHITECTURE、CHANGELOG或INCIDENT_SOLUTION |
| service | 所属服务编码；本阶段单服务范围 |
| environment | 所属环境；权限及检索过滤条件 |
| component | 组件名称；未提供为空字符串 |
| tags_json | 受限标签JSON数组，不执行标签文本 |
| owner_id | 上传所有者账号 |
| visibility | SCOPE按服务环境授权；OWNER仅所有者和管理员 |
| version_range | 适用组件版本范围的文字说明；未提供为空 |
| effective_from | 内容生效起点（UTC），空表示不限 |
| effective_to | 内容失效时间（UTC），空表示不限 |
| active_version_id | 当前人工发布的有效版本ID；未发布为空 |
| latest_version_id | 最新上传版本ID；未审核时不覆盖有效版本 |
| deprecated | 弃用标记；正式检索必须排除 |
| deleted_at | 逻辑删除时间（UTC）；设置后所有正文入口立即不可见 |
| version | 主题乐观锁版本；版本上传、发布、删除或重试时递增 |
| created_at | 主题创建时间（UTC） |
| updated_at | 主题元数据最近变更时间（UTC） |
| managed_postmortem_id | 受复盘审核管控的来源ID通用写接口不可绕过 |

## kb_document_version

知识正文版本；尚未接入Embedding，不将切片完成宣称向量可用。

| 字段 | 说明 |
|---|---|
| id | 文档不可变版本ID（UUID） |
| document_id | 所属知识主题ID，关联kb_document.id |
| version_no | 主题内递增版本号，从1开始 |
| content_sha256 | 上传正文UTF-8字节SHA-256；用于内容幂等 |
| filename | 无路径Markdown文件名；不用于拼接文件系统路径 |
| content_text | 原始Markdown正文；只存储和切片，不执行命令或HTML |
| status | UPLOADED/PARSING/CHUNKING/CHUNKED/FAILED；CHUNKED不表示向量READY |
| review_status | DRAFT或PUBLISHED；人工发布后才参与正式关键词查询 |
| chunk_count | 全部切片原子写入成功后的片段数 |
| error_code | 固定脱敏解析或切片错误码，失败时可供重试 |
| published_at | 人工审核发布时间（UTC）；未发布为空 |
| created_at | 版本上传时间（UTC） |

## kb_chunk_meta

版本化Markdown切片及真实源行位置；无虚构页码和向量ID。

| 字段 | 说明 |
|---|---|
| id | 切片ID（UUID）；引用必须关联该版本和源位置 |
| document_version_id | 所属不可变文档版本ID |
| chunk_no | 版本内切片顺序，从1开始 |
| section_title | 来源标题或章节；没有标题时标记为正文 |
| start_line | 原始Markdown起始行号，从1开始 |
| end_line | 原始Markdown结束行号，包含边界 |
| text_content | 切片正文；作为不可信资料存储和显示，不执行内容 |
| text_sha256 | 该切片UTF-8正文SHA-256 |
| created_at | 切片落库时间（UTC） |

## kb_ingestion_task

可恢复知识库解析任务；切片写入与完成状态同事务。

| 字段 | 说明 |
|---|---|
| id | 异步解析切片任务ID（UUID） |
| document_id | 所属知识主题ID；每次读取再次授权 |
| document_version_id | 本任务处理的正文版本ID |
| status | PENDING/PROCESSING/SUCCEEDED/FAILED/CANCELLED；删除后取消未完成任务 |
| attempts | 认领处理次数；过期租约最多恢复3次 |
| claim_token | 本轮认领令牌；过期处理者不得覆盖新任务结果 |
| lease_until | 解析切片租约到期时间（UTC） |
| error_code | 固定脱敏失败原因，不包含原始Markdown或凭据 |
| created_at | 任务创建时间（UTC） |
| completed_at | 成功、失败或取消完成时间（UTC） |

## kb_vector_profile

不可变向量索引模型配置注册表；保护集合内模型一致性。

| 字段 | 说明 |
|---|---|
| id | 模型、修订、维度和集合配置的SHA-256标识 |
| collection_name | Milvus集合名；同一集合只能绑定一个模型配置 |
| embedding_model | Embedding模型编码，不存接口凭据 |
| model_revision | 模型修订版本；变更必须使用独立集合 |
| dimension | 向量维度；同一集合不可混合不同维度 |
| created_at | 模型配置登记时间（UTC） |

## kb_vector_index

版本化向量索引任务；向量状态独立于Markdown切片和审核发布状态。

| 字段 | 说明 |
|---|---|
| id | 向量索引任务ID（UUID） |
| document_id | 知识主题ID；读取和完成时再次检查权限或删除状态 |
| document_version_id | 待索引不可变正文版本ID |
| profile_id | 模型配置ID，关联kb_vector_profile.id |
| embedding_model | 本次索引使用的Embedding模型快照 |
| model_revision | 本次模型修订快照，不可混用其他版本向量 |
| dimension | 本次向量维度快照 |
| collection_name | 目标Milvus集合名快照；仅处理本配置集合 |
| status | PENDING/EMBEDDING/INDEXING/READY/FAILED/DELETED；READY要求全部远端写入成功 |
| chunk_count | 已全部成功写入并通过本地核对的切片数 |
| attempts | 任务认领次数；过期最多自动恢复3次，显式失败重试可重置 |
| claim_token | 本轮租约所有权令牌；陈旧处理者不得回写READY |
| lease_until | 处理租约到期时间（UTC）；每批远端调用后续租 |
| error_code | 固定脱敏错误码；删除补偿失败以DELETE_PENDING保留 |
| created_at | 索引任务创建时间（UTC） |
| completed_at | 成功、失败或删除状态完成时间（UTC） |

## kb_retrieval_session

可追溯检索会话；读取时重新鉴权、有效期和当前发布版本校验。

| 字段 | 说明 |
|---|---|
| id | 检索会话ID；用于将返回引用绑定到本次真实检索 |
| user_id | 发起检索的认证账号；历史引用读取限本人 |
| query_sha256 | 问题UTF-8 SHA-256；不保存原始检索问题 |
| requested_strategy | 请求策略：KEYWORD、DENSE或HYBRID |
| actual_strategy | 实际策略：KEYWORD_V1、DENSE_V1或HYBRID_RRF_V1 |
| embedding_status | 本次向量路径状态，不代表模型诊断正确率 |
| degraded | 是否因配置、索引或外部故障降级 |
| degraded_reason | 固定安全降级原因码，不含外部响应或密钥 |
| created_at | 检索会话创建时间（UTC） |
| expires_at | 引用会话到期时间（UTC）；当前保留24小时 |

## kb_retrieval_hit

检索引用绑定；历史文档删除或权限撤销后不通过会话泄露正文。

| 字段 | 说明 |
|---|---|
| session_id | 所属检索会话ID |
| rank_position | 本次返回排名，从1开始 |
| document_id | 引用所属知识主题ID；不保存正文副本 |
| document_version_id | 引用的不可变文档版本ID |
| chunk_id | 实际命中的切片ID；读取时再核验当前可见性 |
| score | 策略排序分值；RRF分值不是概率或置信度 |
| keyword_rank | 关键词路径的名次，未命中为空 |
| dense_position | 向量路径的名次，未命中为空 |

## diagnosis_dispatch_lock

诊断队列短事务锁及本地模型单并发租约。

| 字段 | 说明 |
|---|---|
| id | 诊断队列串行化锁，固定值1 |
| running_session_id | 正在执行模型调用的会话ID，取消后仍占用至工作线程结束 |
| lease_until | 执行占用截止时间UTC，进程故障后安全恢复 |
| claim_token | 队列领取令牌防旧worker释放新租约 |

## diagnosis_event

可恢复诊断阶段事件流，重连不会重新启动任务。

| 字段 | 说明 |
|---|---|
| sequence_id | 持久化事件序号，SSE断线续传游标 |
| session_id | 所属诊断会话ID |
| status | 阶段对应状态 |
| stage | 安全阶段码 |
| occurred_at | 发生时间UTC |

## diagnosis_feedback

人工诊断质量反馈，每用户每会话一份，可修改。

| 字段 | 说明 |
|---|---|
| session_id | 反馈对应诊断会话ID |
| user_id | 提交反馈用户，当前权限校验通过后才可提交 |
| feedback_value | HELPFUL INACCURATE INSUFFICIENT_EVIDENCE |
| updated_at | 最后反馈更新时间UTC |

## diagnosis_request

诊断幂等请求绑定，重复点击复用活动任务后仍持久绑定。

| 字段 | 说明 |
|---|---|
| request_key | 用户与幂等请求头SHA256，避免记录原始请求标识 |
| payload_hash | 事件版本与重试参数SHA256，同键不同参数拒绝 |
| session_id | 该幂等请求绑定的诊断会话 |

## llm_usage

诊断模型用量和成本台账。

| 字段 | 说明 |
|---|---|
| id | 模型调用台账记录ID |
| session_id | 关联诊断会话ID |
| model | 完成调用返回的模型名称 |
| provider | 模型提供方LOCAL或EXTERNAL |
| input_tokens | 供应商报告的输入令牌数，缺失为空 |
| output_tokens | 供应商报告的输出令牌数，缺失为空 |
| cost_estimate | 按匹配的配置单价估算，缺失为空 |
| estimate_currency | 估算币种 |
| cost_actual | 供应商明确回执金额，无回执为空 |
| actual_currency | 供应商回执币种 |
| recorded_at | 用量记录时间UTC |

## diagnosis_session

Incident人工辅助诊断会话与不可变输入快照。

| 字段 | 说明 |
|---|---|
| id | 诊断会话ID，每次重新诊断创建新记录 |
| incident_id | 关联事件ID |
| requested_by | 发起用户，后台根据当前用户目录重新鉴权 |
| status | QUEUED RETRIEVING GENERATING COMPLETED FAILED PARTIAL CANCELLED |
| stage | 当前安全阶段码，不包含模型原始输出 |
| snapshot_json | 触发时事件版本与告警上下文的不可变JSON快照 |
| evidence_json | 本次授权检索结果快照，读取时再次复核权限与有效版本 |
| report_json | 已完成结构与引用校验的人工参考报告JSON |
| model | 本次配置选择的模型名称 |
| provider | 明确选择的LOCAL或EXTERNAL提供方 |
| prompt_version | 诊断Prompt协议版本 |
| retry_of | 上次会话ID，仅同一事件允许重试 |
| attempt | 重试链尝试序号，从1开始，最多3次 |
| error_code | 白名单安全错误码，不保存原始响应或密钥 |
| claim_token | 后台执行认领标识，阻止迟到结果覆盖取消状态 |
| lease_until | 后台任务执行租约UTC，超期失败不自动重复调用模型 |
| created_at | 创建时间UTC |
| completed_at | 终态完成时间UTC |

## tool_target

服务环境级只读工具目标白名单。

| 字段 | 说明 |
|---|---|
| id | 受控服务目标ID |
| service | 授权服务标识 |
| environment | 环境作用域 |
| display_name | 管理员登记的显示名 |
| enabled | 是否允许新的只读查询 |
| provider | SELF当前应用或HTTP受控连接器 |
| metrics_url | 管理员配置指标基址仅管理接口可见 |
| traces_url | 管理员配置Trace基址仅管理接口可见 |
| logs_url | 管理员配置日志基址仅管理接口可见 |
| health_url | 管理员配置固定健康探针仅管理接口可见 |
| external_service_name | 监控系统内固定服务名不可由模型修改 |
| log_label | 预先登记日志标签名称 |
| version | 乐观锁版本与历史证据撤回依据 |
| updated_by | 变更管理员账号 |
| updated_at | 最近配置变更时间UTC |

## tool_call

只读工具执行审计无网络长事务。

| 字段 | 说明 |
|---|---|
| id | 一次只读工具调用ID |
| session_id | 所属诊断会话 |
| incident_id | 所属Incident |
| requested_by | 当前权限复核的请求用户 |
| target_id | 执行时目标ID无配置时为空 |
| target_version | 执行时目标配置版本 |
| service | 实际授权服务 |
| environment | 实际授权环境 |
| tool_name | 固定白名单工具名称 |
| status | RUNNING SUCCESS PARTIAL TIMEOUT FAILED DENIED NOT_CONFIGURED CANCELLED |
| error_code | 固定安全错误码不含上游原文 |
| source_type | METRIC TRACE LOG HEALTH DEPLOYMENT或KB证据类型 |
| origin | REAL_LOCAL REAL_REMOTE CONFIGURATION MOCK明确标记来源 |
| summary | 脱敏安全摘要非原始响应 |
| observations_json | 有界脱敏观测不包含原始报文或凭据 |
| query_start_at | 请求窗口开始UTC |
| query_end_at | 请求窗口结束UTC不表示覆盖整个窗口 |
| started_at | 实际开始UTC |
| completed_at | 实际结束UTC |
| duration_ms | 单次工具实际耗时毫秒 |

## tool_evidence

统一证据仓仅保存授权脱敏观测。

| 字段 | 说明 |
|---|---|
| id | 服务端产生真实证据UUID |
| tool_call_id | 来源工具调用ID |
| session_id | 所属诊断会话 |
| incident_id | 所属Incident快照 |
| target_id | 受控目标ID知识证据为空 |
| target_version | 目标配置版本知识证据为0 |
| service | 证据授权服务 |
| environment | 证据授权环境 |
| source_type | 观测种类含KB_REFERENCE |
| origin | 真实本地远程配置或MOCK明确标签 |
| status | 只有SUCCESS PARTIAL产生可用证据 |
| summary | 脱敏摘要读取时再次验证权限 |
| observed_at | 实际观测时间UTC |
| query_start_at | 查询窗口开始UTC |
| query_end_at | 查询窗口结束UTC |
| result_hash | 脱敏结果SHA256供关联核对 |
| observations_json | 有界观测或知识文档版本切片ID绑定 |

## diagnosis_graph_checkpoint

只读诊断固定流水线的持久检查点与硬预算。

| 字段 | 说明 |
|---|---|
| session_id | 诊断会话及检查点主键 |
| graph_version | 持久编排协议版本 |
| node | 最近开始或完成的公开节点 |
| status | READY RUNNING或诊断终态 |
| fencing_token | 领取时递增的栅栏版本防迟到覆盖 |
| claim_token | 当前领取令牌不对外展示 |
| tool_reserved | 已预占工具调用额度含未知结果不退还 |
| model_reserved | 已预占模型请求额度不等于成功数 |
| step_count | 已预占安全计划批次数 |
| max_tools | 会话冻结的工具额度上限 |
| max_models | 会话冻结的模型请求上限 |
| max_steps | 会话冻结的计划批次上限 |
| deadline_at | 会话执行绝对期限UTC恢复不重置 |
| version | 检查点更新版本 |
| updated_at | 最近检查点更新时间UTC |
| result_json | 已校验模型输出供恢复使用读取须重新鉴权 |
| plan_json | 受控工具计划与公开证据分支摘要不含模型私有推理 |

## diagnosis_graph_step

诊断节点尝试账本保留中断和失败不重复外呼。

| 字段 | 说明 |
|---|---|
| id | 节点执行尝试ID |
| session_id | 所属诊断会话 |
| node | 公开安全节点名称 |
| attempt | 该节点尝试序号 |
| status | RUNNING COMPLETED FAILED INTERRUPTED CANCELLED |
| fencing_token | 开始执行时领取栅栏版本 |
| started_at | 节点开始UTC |
| completed_at | 节点完成或中断UTC |
| error_code | 固定安全错误码不保存原始异常 |

## approval_request

人工审批与不可变批准内容。

| 字段 | 说明 |
|---|---|
| id | 人工审批ID |
| incident_id | 审批关联事件ID |
| session_id | 可选诊断来源ID |
| status | PENDING APPROVED REJECTED EXPIRED CANCELLED |
| execution_status | NOT_STARTED SUCCEEDED FAILED业务执行状态 |
| version | 审批乐观版本 |
| approved_version | 最终批准版本与执行幂等绑定 |
| requested_by | 申请人账号 |
| approver_id | 最终决定人账号 |
| reason | 审批意见保留原始决定 |
| risk_level | LOW MEDIUM HIGH风险等级 |
| purpose | 首版PRIMARY主处置任务 |
| incident_version | 申请时事件版本执行前复核 |
| original_payload | 原始人工或AI建议快照JSON |
| approved_payload | 人工最终批准内容JSON |
| payload_hash | 原始内容SHA256 |
| approved_payload_hash | 最终批准内容SHA256 |
| created_at | 申请时间UTC |
| expires_at | 执行有效期UTC批准不续期 |
| decided_at | 决定时间UTC |
| work_order_id | 成功创建或复用的工单ID |
| error_code | 最近执行安全错误码 |

## approval_execution

审批执行尝试失败后仍独立留存。

| 字段 | 说明 |
|---|---|
| id | 一次业务执行尝试ID |
| approval_id | 关联审批ID |
| approved_version | 执行所用批准版本 |
| requested_by | 本次执行人 |
| status | SUCCEEDED FAILED |
| error_code | 独立保留事务失败安全码 |
| work_order_id | 成功执行结果ID |
| occurred_at | 尝试结束UTC |

## work_order

人工审批后的本地处置工单。

| 字段 | 说明 |
|---|---|
| id | 工单ID |
| incident_id | 关联事件ID |
| approval_id | 创建审批唯一业务来源 |
| order_no | 展示工单编号 |
| title | 人工批准标题 |
| severity | 创建时事件严重度快照 |
| service | 授权服务范围 |
| environment | 授权环境范围 |
| purpose | PRIMARY任务目的 |
| assignee_id | 当前处理人账号 |
| solution_proposal | 批准的建议不等于实际执行 |
| status | CREATED ASSIGNED IN_PROGRESS WAITING_VERIFY |
| version | 工单乐观版本 |
| actual_actions | 人工实际处置措施 |
| action_result | 实际处置结果 |
| evidence | 人工处置证明摘要 |
| performed_at | 实际处置时间UTC |
| created_by | 创建执行人 |
| created_at | 创建时间UTC |
| updated_at | 更新时间UTC |
| recovery_check_id | 实际采用的PASS验证ID |
| resolved_at | 人工确认实际恢复UTC |
| closed_at | 关闭UTC不因复发改写 |
| customer_impact | 人工确认客户影响 |

## incident_ticket_rel

事件与工单原子关联。

| 字段 | 说明 |
|---|---|
| incident_id | 事件ID |
| work_order_id | 工单ID |
| purpose | 关联任务目的 |
| created_at | 关联创建UTC |

## active_work_order

并发保护同一事件仅一个活动主工单。

| 字段 | 说明 |
|---|---|
| incident_id | 事件主工单槽位 |
| purpose | 任务目的PRIMARY |
| work_order_id | 唯一活动工单ID |

## work_order_history

工单追加式流转历史。

| 字段 | 说明 |
|---|---|
| id | 流转历史ID |
| work_order_id | 关联工单ID |
| action | 明确动作不是任意状态覆盖 |
| from_status | 原状态创建时为空 |
| to_status | 动作后状态 |
| actor_id | 操作者账号 |
| reason | 动作原因 |
| occurred_at | 动作发生UTC |

## ticket_request

审批与工单写请求幂等结果。

| 字段 | 说明 |
|---|---|
| request_key | 用户动作幂等键SHA256 |
| payload_hash | 规范请求内容SHA256 |
| resource_id | 请求成功结果ID |
| created_at | 请求提交UTC |

## ticket_outbox

工单领域事件Outbox与投递账本。

| 字段 | 说明 |
|---|---|
| id | 工单业务事件ID |
| incident_id | 关联事件ID |
| work_order_id | 关联工单ID |
| event_type | TICKET_CREATED或TICKET_UPDATED |
| status | 投递状态NEW、PENDING、PUBLISHING、PUBLISHED或DLQ |
| created_at | 业务提交UTC |
| attempts | 已确认的发布失败次数 |
| send_attempts | 累计发布认领次数，重放不清零 |
| next_attempt_at | 下次重试时间UTC |
| published_at | Broker确认发布的时间UTC |
| last_error | 最近发布异常类型 |
| claim_token | 当前投递认领令牌 |
| lease_until | 当前投递租约到期时间UTC |

## recovery_rule_version

版本化恢复规则不接受客户端伪造样本。

| 字段 | 说明 |
|---|---|
| rule_id | 恢复规则稳定ID |
| version | 不可变规则版本 |
| name | 人工登记规则名 |
| service | 授权服务 |
| environment | 授权环境 |
| selector | 固定指标选择器 |
| unit | 严格指标单位 |
| comparator | LTE或GTE |
| threshold | 人工配置有限数阈值 |
| window_seconds | 连续观察窗口秒 |
| sample_interval_seconds | 预期采样间隔秒 |
| min_coverage | 最低完整覆盖率 |
| max_sample_age_seconds | 最新样本最大年龄秒 |
| valid_seconds | 通过结果有效秒 |
| enabled | 当前版本是否可用于验证 |
| updated_by | 登记人 |
| updated_at | 登记UTC |

## recovery_check

异步恢复验证及版本化输入快照。

| 字段 | 说明 |
|---|---|
| id | 恢复任务ID |
| work_order_id | 关联工单 |
| incident_id | 关联事件 |
| rule_id | 冻结规则ID |
| rule_version | 冻结规则版本 |
| work_order_version | 开始验证的工单版本 |
| incident_firing_count | 开始时关联FIRING计数用于作废旧PASS |
| service | 冻结服务 |
| environment | 冻结环境 |
| severity | 冻结严重度 |
| target_id | 登记监控目标ID |
| target_version | 登记监控目标版本 |
| requested_by | 请求人每次重新鉴权 |
| status | QUEUED RUNNING COMPLETED FAILED CANCELLED |
| result | PASS FAIL UNKNOWN独立业务结论 |
| error_code | 固定安全原因码 |
| window_start | 查询起点必须实际处置之后UTC |
| window_end | 固定查询终点UTC |
| created_at | 创建UTC |
| completed_at | 完成UTC |
| valid_until | 通过有效截止UTC |
| claim_token | 异步工作令牌 |
| lease_until | 崩溃租约截止UTC |
| result_hash | 安全数字观测摘要 |

## recovery_observation

恢复验证独立数值证据账本不保存原始响应。

| 字段 | 说明 |
|---|---|
| id | 恢复证据ID |
| check_id | 验证任务ID |
| metric_name | 固定指标名 |
| metric_value | 安全有限数字观测 |
| unit | 指标单位 |
| observed_at | 观测UTC |
| origin | REAL_REMOTE真实远程或显式其他来源 |

## postmortem

人工复盘生命周期与来源事件。

| 字段 | 说明 |
|---|---|
| id | 复盘主记录ID |
| incident_id | 源事件ID |
| author_id | 作者账号不得自审 |
| status | 当前修订DRAFT IN_REVIEW APPROVED PUBLISHED CHANGES_REQUESTED WITHDRAWN |
| current_revision | 当前编辑修订号 |
| version | 乐观锁版本 |
| created_at | 创建UTC |
| updated_at | 更新UTC |

## postmortem_revision

复盘正文修订审核绑定与知识来源关系。

| 字段 | 说明 |
|---|---|
| id | 不可覆盖历史修订ID |
| postmortem_id | 复盘主记录ID |
| revision | 复盘内修订序号 |
| status | 独立修订审核发布状态 |
| content_json | 人工结构化复盘正文 |
| snapshot_json | 真实事件工单时间线与恢复验证快照 |
| content_hash | 当前内容SHA256 |
| reviewer_id | 独立审核人 |
| review_reason | 人工审核理由 |
| reviewed_hash | 审核绑定内容SHA256 |
| kb_document_id | 回灌知识文档ID |
| kb_version_id | 回灌知识不可变版本ID |
| index_id | 向量索引任务ID |
| index_status | PENDING CHUNKING INDEXING READY FAILED WAITING_CONFIGURATION REVOKED |
| error_code | 固定安全失败代码 |
| created_at | 修订创建UTC |

## postmortem_history

复盘追加式审计历史。

| 字段 | 说明 |
|---|---|
| id | 复盘历史ID |
| postmortem_id | 复盘ID |
| revision | 动作所属修订 |
| action | 明确人工或索引动作 |
| actor_id | 动作账号 |
| reason | 人工理由或固定说明 |
| occurred_at | 动作UTC |

## postmortem_request

复盘写请求幂等结果。

| 字段 | 说明 |
|---|---|
| request_key | 用户动作幂等键摘要 |
| payload_hash | 完整动作内容摘要 |
| resource_id | 原成功复盘ID |
| created_at | 提交UTC |

## P0 业务管理增量（V26–V31）

新增用户、规则、管理审计、独立备注、处置版本、Owner 路由和路由审计表。已有 alert_source、alert_event、incident 新增管理及审计字段，详见 schema-comments.json。

### managed_user

Business management persistent state

| 字段 | 说明 |
|---|---|
| username | Business management configuration |
| display_name | Business management configuration |
| password_hash | Business management configuration |
| role_name | Business management configuration |
| enabled | Business management configuration |
| services_json | Business management configuration |
| environments_json | Business management configuration |
| version | Business management configuration |
| updated_by | Business management configuration |
| updated_at | Business management configuration |

### alert_rule

Business management persistent state

| 字段 | 说明 |
|---|---|
| id | Business management configuration |
| name | Business management configuration |
| enabled | Business management configuration |
| priority | Business management configuration |
| stop_on_match | Business management configuration |
| conditions_json | Business management configuration |
| severity | Business management configuration |
| version | Business management configuration |
| updated_by | Business management configuration |
| updated_at | Business management configuration |

### management_audit

Business management persistent state

| 字段 | 说明 |
|---|---|
| id | Business management configuration |
| resource_type | Business management configuration |
| resource_id | Business management configuration |
| resource_version | Business management configuration |
| actor_id | Business management configuration |
| snapshot_json | Business management configuration |
| created_at | Business management configuration |

### incident_note

Append-only incident human notes and corrections

| 字段 | 说明 |
|---|---|
| id | Immutable note identifier |
| incident_id | Authorized incident identifier |
| body | Human note body; append only |
| actor_id | Authenticated note author |
| created_at | Submission timestamp UTC |
| correction_of | Original note retained by this correction |
| reason | Required explanation for correction |
| request_key | Hashed user incident idempotency key |
| payload_hash | Submitted content fingerprint |

### work_order_disposition

Append-only work order actual disposition versions

| 字段 | 说明 |
|---|---|
| id | Immutable disposition snapshot identifier |
| work_order_id | Parent manual work order |
| work_order_version | Version created by submission or legacy baseline |
| actual_actions | Full actual procedure body |
| action_result | Full result body |
| evidence | Full submitted evidence |
| performed_at | Human-reported execution timestamp UTC |
| actor_id | Authenticated submitter or migration when unknown |
| reason | Submission reason or baseline provenance |
| created_at | Snapshot timestamp UTC |

### owner_route

Default owner routes by service and environment

| 字段 | 说明 |
|---|---|
| id | Route identifier |
| service | Service scope |
| environment | Environment scope |
| owner_id | Responsible user |
| owner_team | Responsible team |
| enabled | Route enabled |
| version | Optimistic version |
| updated_by | Authenticated editor |
| updated_at | Last update UTC |

### owner_route_history

Append only route audit snapshots

| 字段 | 说明 |
|---|---|
| id | Immutable revision ID |
| route_id | Route identifier |
| version | Route revision |
| service | Service snapshot |
| environment | Environment snapshot |
| owner_id | Owner snapshot |
| owner_team | Team snapshot |
| enabled | Enabled snapshot |
| actor_id | Authenticated editor |
| created_at | Revision timestamp UTC |


### V32 / V34 账号授权与认证

`managed_user.permissions_json` 保存可选操作权限覆盖，NULL 使用角色默认；failed_login_count / locked_until 保存连续失败与锁定期限。`auth_session` 保存令牌摘要、用户、签发时用户版本、有效期与撤销标记；`auth_audit` 追加认证及会话管理事件。令牌原文和密码不进入审计。更新账号版本会使已有会话失效。
