# 数据库表与字段字典

覆盖25张项目表、194字段；flyway_schema_history由框架维护。V10新增向量配置/索引任务，V11新增检索会话与引用绑定；所有新字段带中文注释。已成功执行迁移保持不可变。

## alert_source

告警来源配置。

| 字段 | 含义 |
|---|---|
| code | 来源唯一编码；Webhook路径使用此值 |
| enabled | 启用标记：1允许接入，0拒绝接入 |

## dispatcher_lock

消息消费和隔离的短事务互斥锁。

| 字段 | 含义 |
|---|---|
| id | 锁记录主键；当前固定1，通过FOR UPDATE串行化短事务 |

## webhook_nonce

Webhook请求防重放记录；与业务幂等分开。

| 字段 | 含义 |
|---|---|
| source_code | 来源编码；与nonce组成防重放联合主键 |
| nonce | 一次HTTP请求的随机令牌；同批次仅登记一次 |
| expires_at | 防重放记录到期时间（UTC）；当前保留600秒 |

## alert_event

标准化有效告警事件；重复投递不重复创建。

| 字段 | 含义 |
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

| 字段 | 含义 |
|---|---|
| id | 投递条目ID（UUID）；同一HTTP批次内各条目独立 |
| source_code | 告警来源编码，由服务端来源路径识别 |
| event_id | 关联有效告警事件ID，对应alert_event.id |
| request_id | HTTP请求追踪ID；同批次条目可共享 |
| duplicate_delivery | 业务重复标记：1复用已有事件，0创建新事件 |
| received_at | 服务端接收时间（UTC），区别于来源发生时间 |

## outbox_event

事务发件箱；可靠发布、租约和失败恢复。

| 字段 | 含义 |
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

## processed_event

消费组级幂等标记；与业务处理同事务提交。

| 字段 | 含义 |
|---|---|
| event_id | 已处理消息业务ID；与consumer_group组成联合主键 |
| processed_at | 消费组成功处理的事务内记录时间（UTC）；提交后才ACK |
| consumer_group | 消费者组；与事件ID组成组级幂等范围 |

## incident

故障事件；聚合有效告警并支持人工认领处置。

| 字段 | 含义 |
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

## active_incident_group

活动聚合键与Incident唯一映射。

| 字段 | 含义 |
|---|---|
| group_key | 活动聚合键主键；同一范围仅有一个活动Incident |
| incident_id | 唯一关联Incident ID；对应incident.id |

## alert_signal

来源告警周期的最新状态水位；保护乱序事件。

| 字段 | 含义 |
|---|---|
| signal_key | 信号周期SHA-256主键；与alert_event.signal_key一致 |
| latest_status | 水位对应来源状态FIRING/RESOLVED；相同时间优先保留RESOLVED |
| latest_occurred_at | 最新可信来源时间水位（UTC）；旧事件不得倒退状态 |
| incident_id | 信号关联Incident，可空；孤立恢复信号不创建Incident |

## incident_alert_rel

Incident与有效告警事件关联；业务事件再次防重。

| 字段 | 含义 |
|---|---|
| incident_id | 关联故障事件ID，对应incident.id |
| event_id | 关联alert_event.id；全表唯一，防止跨消费组重复关联 |

## incident_timeline

追加式故障时间线；与业务变更同事务提交。

| 字段 | 含义 |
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

| 字段 | 含义 |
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

| 字段 | 含义 |
|---|---|
| id | 内部记录ID（UUID） |
| incident_id | 关联故障事件ID，对应incident.id |
| kind | 通知业务类型；当前INCIDENT_CREATED，与incident_id联合唯一 |
| status | PENDING待发/CLAIMED发送中/SENT确认/DELIVERY_UNCERTAIN送达未知/DLQ死信；未知态不自动重发 |
| message_text | 受控通知文本快照；生成器限制1800个UTF-8字节，不含机器人密钥 |
| attempts | 认领发送次数，发送前递增，包含送达不确定；不是仅失败次数 |
| next_attempt_at | 下一次允许重试时间（UTC）；用于有限退避 |
| created_at | 记录创建时间（UTC） |
| sent_at | HTTP及平台业务码均确认成功的时间（UTC）；未确认为空 |
| lease_until | 发送租约到期时间（UTC）；过期转送达未知，不能假定未发送 |
| claim_token | 本轮租约所有权令牌；回写必须匹配，防止过期持有者覆盖 |
| last_error | 脱敏错误类型或固定错误码；不保存凭据或原始报文 |

## notification_channel_gate

通知通道跨实例频控门禁。

| 字段 | 含义 |
|---|---|
| channel | 通道唯一编码；当前WECOM企业微信 |
| next_allowed_at | 通道下一次允许认领发送时间（UTC）；数据库行锁协调 |

## reliability_audit

可靠性管理操作审计；保留重放与重试原因。

| 字段 | 含义 |
|---|---|
| id | 内部记录ID（UUID） |
| actor_id | 操作者账号或明确的系统身份 |
| action | 审计动作：OUTBOX_REPLAY/NOTIFICATION_RETRY/BROKER_DLQ_REPLAY_TEST |
| target_id | 目标发布任务、通知任务或消息业务ID；类型由action确定 |
| reason | 原因说明；不得包含密钥或敏感原始正文 |
| created_at | 审计创建时间（UTC）；管理操作同事务，验证程序另行标记 |

## kb_lock

知识库上传幂等与任务认领专用锁；不占用告警消费锁。

| 字段 | 含义 |
|---|---|
| id | 知识库短事务互斥锁主键；固定为1 |

## kb_document

知识主题元数据与生效版本指针；正文存于独立版本。

| 字段 | 含义 |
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

## kb_document_version

知识正文版本；尚未接入Embedding，不将切片完成宣称向量可用。

| 字段 | 含义 |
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

| 字段 | 含义 |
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

| 字段 | 含义 |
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

| 字段 | 含义 |
|---|---|
| id | 模型、修订、维度和集合配置的SHA-256标识 |
| collection_name | Milvus集合名；同一集合只能绑定一个模型配置 |
| embedding_model | Embedding模型编码，不存接口凭据 |
| model_revision | 模型修订版本；变更必须使用独立集合 |
| dimension | 向量维度；同一集合不可混合不同维度 |
| created_at | 模型配置登记时间（UTC） |

## kb_vector_index

版本化向量索引任务；向量状态独立于Markdown切片和审核发布状态。

| 字段 | 含义 |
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

| 字段 | 含义 |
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

| 字段 | 含义 |
|---|---|
| session_id | 所属检索会话ID |
| rank_position | 本次返回排名，从1开始 |
| document_id | 引用所属知识主题ID；不保存正文副本 |
| document_version_id | 引用的不可变文档版本ID |
| chunk_id | 实际命中的切片ID；读取时再核验当前可见性 |
| score | 策略排序分值；RRF分值不是概率或置信度 |
| keyword_rank | 关键词路径的名次，未命中为空 |
| dense_position | 向量路径的名次，未命中为空 |


## V12/V13 诊断数据

新增 diagnosis_dispatch_lock、diagnosis_session、diagnosis_request、diagnosis_event、diagnosis_feedback 五张表，保存执行租约、不可变上下文/证据/报告、幂等键绑定、持久SSE事件及按用户反馈。V13在MySQL显式保证InnoDB；不修改phpStudy全局引擎。当前项目表30张、字段227个、外键20个；均有中文注释，实时验证见 `docs/verification/diagnosis-database.json`。完整新字段已同步 `schema-comments.json`。
## V14 通知抑制状态

notification_task.status追加SUPPRESSED含义：已抑制的历史测试通知保留消息和事件关联，不参与发送或DLQ重试；reliability_audit.action记录NOTIFICATION_SUPPRESS。V14仅修改中文注释，字段类型/排序规则/空值约束保持原样，项目表30张/字段227个未变。
## V15/V16 只读工具与证据

新增tool_target（版本化服务/环境目标）、tool_call（每会话每工具一次的调用审计）、tool_evidence（观测/来源/时间/hash/知识绑定）。共33张项目表、279字段、24外键；工具目标变更追加reliability_audit的TOOL_TARGET_UPDATED动作，原审计动作列为可扩展字符串。所有新字段中文注释已同步schema-comments.json。