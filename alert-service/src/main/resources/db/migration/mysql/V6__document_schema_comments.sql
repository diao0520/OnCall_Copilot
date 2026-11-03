-- MySQL-only forward migration. Preserve all deployed migration checksums.
-- Comments only; keep types, collations, nullability, defaults and AUTO_INCREMENT.
-- Restore comments through a new forward migration if necessary.

ALTER TABLE `alert_source`
  COMMENT = '告警来源配置',
  MODIFY COLUMN `code` varchar(40) COLLATE utf8mb4_bin NOT NULL COMMENT '来源唯一编码；Webhook路径使用此值',
  MODIFY COLUMN `enabled` tinyint(1) NOT NULL COMMENT '启用标记：1允许接入，0拒绝接入';

ALTER TABLE `dispatcher_lock`
  COMMENT = '消息消费和隔离的短事务互斥锁',
  MODIFY COLUMN `id` int(11) NOT NULL COMMENT '锁记录主键；当前固定1，通过FOR UPDATE串行化短事务';

ALTER TABLE `webhook_nonce`
  COMMENT = 'Webhook请求防重放记录；与业务幂等分开',
  MODIFY COLUMN `source_code` varchar(40) COLLATE utf8mb4_bin NOT NULL COMMENT '来源编码；与nonce组成防重放联合主键',
  MODIFY COLUMN `nonce` varchar(100) COLLATE utf8mb4_bin NOT NULL COMMENT '一次HTTP请求的随机令牌；同批次仅登记一次',
  MODIFY COLUMN `expires_at` timestamp(6) NOT NULL COMMENT '防重放记录到期时间（UTC）；当前保留600秒';

ALTER TABLE `alert_event`
  COMMENT = '标准化有效告警事件；重复投递不重复创建',
  MODIFY COLUMN `id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '有效告警事件ID（UUID）；区别于Outbox消息业务ID',
  MODIFY COLUMN `source_code` varchar(40) COLLATE utf8mb4_bin NOT NULL COMMENT '告警来源编码，由服务端来源路径识别',
  MODIFY COLUMN `dedupe_key` varchar(64) COLLATE utf8mb4_bin NOT NULL COMMENT '业务幂等SHA-256；包含来源、源事件、周期起点及状态',
  MODIFY COLUMN `signal_key` varchar(64) COLLATE utf8mb4_bin NOT NULL COMMENT '信号周期SHA-256；来源、源事件ID和周期起点，不含状态',
  MODIFY COLUMN `group_key` varchar(64) COLLATE utf8mb4_bin NOT NULL COMMENT '聚合SHA-256；环境、集群、命名空间、服务、告警名，不含临时实例',
  MODIFY COLUMN `payload_hash` varchar(64) COLLATE utf8mb4_bin NOT NULL COMMENT '规范化字段序列化SHA-256；检测同业务事件内容冲突',
  MODIFY COLUMN `source_event_id` varchar(200) COLLATE utf8mb4_bin NOT NULL COMMENT '上游稳定事件ID；SkyWalking按范围、实体、规则、起点生成',
  MODIFY COLUMN `status` varchar(12) COLLATE utf8mb4_bin NOT NULL COMMENT '来源状态：FIRING触发、RESOLVED源恢复；不代表Incident恢复',
  MODIFY COLUMN `severity` varchar(8) COLLATE utf8mb4_bin NOT NULL COMMENT '标准严重性：SEV1至SEV4或UNKNOWN',
  MODIFY COLUMN `title` varchar(500) COLLATE utf8mb4_bin NOT NULL COMMENT '受长度限制的显示标题；不作为可执行指令',
  MODIFY COLUMN `alert_name` varchar(160) COLLATE utf8mb4_bin NOT NULL COMMENT '告警规则或指标名称，参与默认聚合键',
  MODIFY COLUMN `service` varchar(120) COLLATE utf8mb4_bin NOT NULL COMMENT '规范化服务编码；用于聚合和作用域授权',
  MODIFY COLUMN `environment` varchar(20) COLLATE utf8mb4_bin NOT NULL COMMENT '环境编码：dev/test/staging/prod；不同环境禁止合并',
  MODIFY COLUMN `cluster_name` varchar(100) COLLATE utf8mb4_bin NOT NULL COMMENT '所属集群；参与聚合范围隔离',
  MODIFY COLUMN `namespace_name` varchar(100) COLLATE utf8mb4_bin NOT NULL COMMENT '命名空间；缺省为空字符串，参与聚合范围隔离',
  MODIFY COLUMN `instance` varchar(160) COLLATE utf8mb4_bin DEFAULT NULL COMMENT '来源实例标识，可空；默认不参与多实例聚合键',
  MODIFY COLUMN `occurred_at` timestamp(6) NOT NULL COMMENT '来源或业务事件发生时间（UTC）',
  MODIFY COLUMN `received_at` timestamp(6) NOT NULL COMMENT '服务端接收时间（UTC），区别于来源发生时间';

ALTER TABLE `alert_delivery`
  COMMENT = '告警投递条目；批次内逐条记录，包含业务重复投递',
  MODIFY COLUMN `id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '投递条目ID（UUID）；同一HTTP批次内各条目独立',
  MODIFY COLUMN `source_code` varchar(40) COLLATE utf8mb4_bin NOT NULL COMMENT '告警来源编码，由服务端来源路径识别',
  MODIFY COLUMN `event_id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '关联有效告警事件ID，对应alert_event.id',
  MODIFY COLUMN `request_id` varchar(100) COLLATE utf8mb4_bin NOT NULL COMMENT 'HTTP请求追踪ID；同批次条目可共享',
  MODIFY COLUMN `duplicate_delivery` tinyint(1) NOT NULL COMMENT '业务重复标记：1复用已有事件，0创建新事件',
  MODIFY COLUMN `received_at` timestamp(6) NOT NULL COMMENT '服务端接收时间（UTC），区别于来源发生时间';

ALTER TABLE `outbox_event`
  COMMENT = '事务发件箱；可靠发布、租约和失败恢复',
  MODIFY COLUMN `id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '内部记录ID（UUID）',
  MODIFY COLUMN `event_id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '稳定消息业务ID；发布重试及人工重放保持不变',
  MODIFY COLUMN `alert_event_id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '关联有效告警事件ID，对应alert_event.id',
  MODIFY COLUMN `status` varchar(20) COLLATE utf8mb4_bin NOT NULL COMMENT 'PENDING待发/PUBLISHING租约处理中/PUBLISHED传输确认/DLQ发布死信；确认不等于已消费',
  MODIFY COLUMN `attempts` int(11) NOT NULL DEFAULT '0' COMMENT '当前发布失败计数；到上限进DLQ，人工重放可重置',
  MODIFY COLUMN `next_attempt_at` timestamp(6) NOT NULL COMMENT '下一次允许重试时间（UTC）；用于有限退避',
  MODIFY COLUMN `created_at` timestamp(6) NOT NULL COMMENT '记录创建时间（UTC）',
  MODIFY COLUMN `published_at` timestamp(6) NULL DEFAULT NULL COMMENT '传输确认时间（UTC）；MQ模式仅SEND_OK后记录，未确认为空',
  MODIFY COLUMN `last_error` varchar(100) COLLATE utf8mb4_bin DEFAULT NULL COMMENT '脱敏错误类型或固定错误码；不保存凭据或原始报文',
  MODIFY COLUMN `claim_token` varchar(36) COLLATE utf8mb4_bin DEFAULT NULL COMMENT '本轮租约所有权令牌；回写必须匹配，防止过期持有者覆盖',
  MODIFY COLUMN `lease_until` timestamp(6) NULL DEFAULT NULL COMMENT '发布租约到期时间（UTC）；过期可重领，不代表未发送',
  MODIFY COLUMN `send_attempts` int(11) NOT NULL DEFAULT '0' COMMENT '累计发布认领或发送尝试次数，含过期重领；不是失败计数';

ALTER TABLE `processed_event`
  COMMENT = '消费组级幂等标记；与业务处理同事务提交',
  MODIFY COLUMN `event_id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '已处理消息业务ID；与consumer_group组成联合主键',
  MODIFY COLUMN `processed_at` timestamp(6) NOT NULL COMMENT '消费组成功处理的事务内记录时间（UTC）；提交后才ACK',
  MODIFY COLUMN `consumer_group` varchar(80) COLLATE utf8mb4_bin NOT NULL DEFAULT 'incident-alert-consumer' COMMENT '消费者组；与事件ID组成组级幂等范围';

ALTER TABLE `incident`
  COMMENT = '故障事件；聚合有效告警并支持人工认领处置',
  MODIFY COLUMN `id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '内部记录ID（UUID）',
  MODIFY COLUMN `group_key` varchar(64) COLLATE utf8mb4_bin NOT NULL COMMENT '聚合SHA-256；环境、集群、命名空间、服务、告警名，不含临时实例',
  MODIFY COLUMN `title` varchar(500) COLLATE utf8mb4_bin NOT NULL COMMENT '受长度限制的显示标题；不作为可执行指令',
  MODIFY COLUMN `severity` varchar(8) COLLATE utf8mb4_bin NOT NULL COMMENT '标准严重性：SEV1至SEV4或UNKNOWN',
  MODIFY COLUMN `status` varchar(24) COLLATE utf8mb4_bin NOT NULL COMMENT 'OPEN/ACKNOWLEDGED/INVESTIGATING/MITIGATED；RESOLVED/CLOSED需后续恢复验证流程',
  MODIFY COLUMN `service` varchar(120) COLLATE utf8mb4_bin NOT NULL COMMENT '规范化服务编码；用于聚合和作用域授权',
  MODIFY COLUMN `environment` varchar(20) COLLATE utf8mb4_bin NOT NULL COMMENT '环境编码：dev/test/staging/prod；不同环境禁止合并',
  MODIFY COLUMN `cluster_name` varchar(100) COLLATE utf8mb4_bin NOT NULL COMMENT '所属集群；参与聚合范围隔离',
  MODIFY COLUMN `namespace_name` varchar(100) COLLATE utf8mb4_bin NOT NULL COMMENT '命名空间；缺省为空字符串，参与聚合范围隔离',
  MODIFY COLUMN `alert_count` int(11) NOT NULL DEFAULT '0' COMMENT '已关联有效Alert Event数，包含关联RESOLVED；不是投递次数或活跃实例数',
  MODIFY COLUMN `version` bigint(20) NOT NULL DEFAULT '0' COMMENT '乐观锁版本从0起；状态变更及首条之后的有效事件追加递增',
  MODIFY COLUMN `assignee_id` varchar(100) COLLATE utf8mb4_bin DEFAULT NULL COMMENT '当前责任人账号；未认领可空',
  MODIFY COLUMN `first_occurred_at` timestamp(6) NOT NULL COMMENT '已关联事件发生时间最小值（UTC）；不是首次HTTP接收时间',
  MODIFY COLUMN `last_observed_at` timestamp(6) NOT NULL COMMENT '已关联事件发生时间最大值（UTC）；迟到事件不使其倒退',
  MODIFY COLUMN `acknowledged_at` timestamp(6) NULL DEFAULT NULL COMMENT '首次人工认领时间（UTC）；未认领为空，不覆盖首次时间';

ALTER TABLE `active_incident_group`
  COMMENT = '活动聚合键与Incident唯一映射',
  MODIFY COLUMN `group_key` varchar(64) COLLATE utf8mb4_bin NOT NULL COMMENT '活动聚合键主键；同一范围仅有一个活动Incident',
  MODIFY COLUMN `incident_id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '唯一关联Incident ID；对应incident.id';

ALTER TABLE `alert_signal`
  COMMENT = '来源告警周期的最新状态水位；保护乱序事件',
  MODIFY COLUMN `signal_key` varchar(64) COLLATE utf8mb4_bin NOT NULL COMMENT '信号周期SHA-256主键；与alert_event.signal_key一致',
  MODIFY COLUMN `latest_status` varchar(12) COLLATE utf8mb4_bin NOT NULL COMMENT '水位对应来源状态FIRING/RESOLVED；相同时间优先保留RESOLVED',
  MODIFY COLUMN `latest_occurred_at` timestamp(6) NOT NULL COMMENT '最新可信来源时间水位（UTC）；旧事件不得倒退状态',
  MODIFY COLUMN `incident_id` varchar(36) COLLATE utf8mb4_bin DEFAULT NULL COMMENT '信号关联Incident，可空；孤立恢复信号不创建Incident';

ALTER TABLE `incident_alert_rel`
  COMMENT = 'Incident与有效告警事件关联；业务事件再次防重',
  MODIFY COLUMN `incident_id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '关联故障事件ID，对应incident.id',
  MODIFY COLUMN `event_id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '关联alert_event.id；全表唯一，防止跨消费组重复关联';

ALTER TABLE `incident_timeline`
  COMMENT = '追加式故障时间线；与业务变更同事务提交',
  MODIFY COLUMN `id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '内部记录ID（UUID）',
  MODIFY COLUMN `sequence_id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT '数据库自增顺序号；按服务端因果顺序展示，不作业务幂等键',
  MODIFY COLUMN `incident_id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '关联故障事件ID，对应incident.id',
  MODIFY COLUMN `event_type` varchar(60) COLLATE utf8mb4_bin NOT NULL COMMENT '事件类型，如INCIDENT_CREATED/ALERT_GROUPED/ALERT_RESOLVED/STATUS_CHANGED',
  MODIFY COLUMN `summary` varchar(2000) COLLATE utf8mb4_bin NOT NULL COMMENT '可展示的操作摘要；不含密钥或模型私有推理',
  MODIFY COLUMN `actor_id` varchar(100) COLLATE utf8mb4_bin NOT NULL COMMENT '操作者账号或明确的系统身份',
  MODIFY COLUMN `occurred_at` timestamp(6) NOT NULL COMMENT '时间线记录时间（UTC），区别于告警源发生时间';

ALTER TABLE `mq_quarantine`
  COMMENT = '永久无效MQ消息隔离摘要；不保存原始正文',
  MODIFY COLUMN `id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '内部记录ID（UUID）',
  MODIFY COLUMN `consumer_group` varchar(80) COLLATE utf8mb4_bin NOT NULL COMMENT '消费者组；与事件ID组成组级幂等范围',
  MODIFY COLUMN `event_id` varchar(36) COLLATE utf8mb4_bin DEFAULT NULL COMMENT '预留消息业务ID，可空；当前隔离实现不填充',
  MODIFY COLUMN `message_key` varchar(64) COLLATE utf8mb4_bin NOT NULL COMMENT '收到的原始消息字节SHA-256；不是发送方声明的业务Key',
  MODIFY COLUMN `reason` varchar(80) COLLATE utf8mb4_bin NOT NULL COMMENT '固定原因：INVALID_SCHEMA/UNKNOWN_EVENT/PAYLOAD_MISMATCH/INVALID_JSON/PAYLOAD_TOO_LARGE',
  MODIFY COLUMN `broker_message_id` varchar(128) COLLATE utf8mb4_bin DEFAULT NULL COMMENT '可安全记录的Broker消息ID，可空；不是稳定业务ID',
  MODIFY COLUMN `payload_size` int(11) NOT NULL COMMENT '原始消息字节数；正文不存入此表',
  MODIFY COLUMN `created_at` timestamp(6) NOT NULL COMMENT '记录创建时间（UTC）';

ALTER TABLE `notification_task`
  COMMENT = '通知任务；业务去重，网络发送在事务外执行',
  MODIFY COLUMN `id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '内部记录ID（UUID）',
  MODIFY COLUMN `incident_id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '关联故障事件ID，对应incident.id',
  MODIFY COLUMN `kind` varchar(40) COLLATE utf8mb4_bin NOT NULL COMMENT '通知业务类型；当前INCIDENT_CREATED，与incident_id联合唯一',
  MODIFY COLUMN `status` varchar(30) COLLATE utf8mb4_bin NOT NULL COMMENT 'PENDING待发/CLAIMED发送中/SENT确认/DELIVERY_UNCERTAIN送达未知/DLQ死信；未知态不自动重发',
  MODIFY COLUMN `message_text` varchar(2000) COLLATE utf8mb4_bin NOT NULL COMMENT '受控通知文本快照；生成器限制1800个UTF-8字节，不含机器人密钥',
  MODIFY COLUMN `attempts` int(11) NOT NULL DEFAULT '0' COMMENT '认领发送次数，发送前递增，包含送达不确定；不是仅失败次数',
  MODIFY COLUMN `next_attempt_at` timestamp(6) NOT NULL COMMENT '下一次允许重试时间（UTC）；用于有限退避',
  MODIFY COLUMN `created_at` timestamp(6) NOT NULL COMMENT '记录创建时间（UTC）',
  MODIFY COLUMN `sent_at` timestamp(6) NULL DEFAULT NULL COMMENT 'HTTP及平台业务码均确认成功的时间（UTC）；未确认为空',
  MODIFY COLUMN `lease_until` timestamp(6) NULL DEFAULT NULL COMMENT '发送租约到期时间（UTC）；过期转送达未知，不能假定未发送',
  MODIFY COLUMN `claim_token` varchar(36) COLLATE utf8mb4_bin DEFAULT NULL COMMENT '本轮租约所有权令牌；回写必须匹配，防止过期持有者覆盖',
  MODIFY COLUMN `last_error` varchar(60) COLLATE utf8mb4_bin DEFAULT NULL COMMENT '脱敏错误类型或固定错误码；不保存凭据或原始报文';

ALTER TABLE `notification_channel_gate`
  COMMENT = '通知通道跨实例频控门禁',
  MODIFY COLUMN `channel` varchar(40) COLLATE utf8mb4_bin NOT NULL COMMENT '通道唯一编码；当前WECOM企业微信',
  MODIFY COLUMN `next_allowed_at` timestamp(6) NOT NULL COMMENT '通道下一次允许认领发送时间（UTC）；数据库行锁协调';

ALTER TABLE `reliability_audit`
  COMMENT = '可靠性管理操作审计；保留重放与重试原因',
  MODIFY COLUMN `id` varchar(36) COLLATE utf8mb4_bin NOT NULL COMMENT '内部记录ID（UUID）',
  MODIFY COLUMN `actor_id` varchar(100) COLLATE utf8mb4_bin NOT NULL COMMENT '操作者账号或明确的系统身份',
  MODIFY COLUMN `action` varchar(80) COLLATE utf8mb4_bin NOT NULL COMMENT '审计动作：OUTBOX_REPLAY/NOTIFICATION_RETRY/BROKER_DLQ_REPLAY_TEST',
  MODIFY COLUMN `target_id` varchar(100) COLLATE utf8mb4_bin NOT NULL COMMENT '目标发布任务、通知任务或消息业务ID；类型由action确定',
  MODIFY COLUMN `reason` varchar(1500) COLLATE utf8mb4_bin NOT NULL COMMENT '原因说明；不得包含密钥或敏感原始正文',
  MODIFY COLUMN `created_at` timestamp(6) NOT NULL COMMENT '审计创建时间（UTC）；管理操作同事务，验证程序另行标记';

