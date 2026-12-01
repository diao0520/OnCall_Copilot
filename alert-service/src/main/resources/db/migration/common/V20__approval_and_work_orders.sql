CREATE TABLE approval_request (
 id VARCHAR(36) PRIMARY KEY COMMENT '人工审批ID',
 incident_id VARCHAR(36) NOT NULL COMMENT '审批关联事件ID',
 session_id VARCHAR(36) NULL COMMENT '可选诊断来源ID',
 status VARCHAR(24) NOT NULL COMMENT 'PENDING APPROVED REJECTED EXPIRED CANCELLED',
 execution_status VARCHAR(24) NOT NULL COMMENT 'NOT_STARTED SUCCEEDED FAILED业务执行状态',
 version BIGINT NOT NULL COMMENT '审批乐观版本',
 approved_version BIGINT NULL COMMENT '最终批准版本与执行幂等绑定',
 requested_by VARCHAR(100) NOT NULL COMMENT '申请人账号',
 approver_id VARCHAR(100) NULL COMMENT '最终决定人账号',
 reason VARCHAR(1500) NULL COMMENT '审批意见保留原始决定',
 risk_level VARCHAR(10) NOT NULL COMMENT 'LOW MEDIUM HIGH风险等级',
 purpose VARCHAR(32) NOT NULL COMMENT '首版PRIMARY主处置任务',
 incident_version BIGINT NOT NULL COMMENT '申请时事件版本执行前复核',
 original_payload LONGTEXT NOT NULL COMMENT '原始人工或AI建议快照JSON',
 approved_payload LONGTEXT NULL COMMENT '人工最终批准内容JSON',
 payload_hash VARCHAR(64) NOT NULL COMMENT '原始内容SHA256',
 approved_payload_hash VARCHAR(64) NULL COMMENT '最终批准内容SHA256',
 created_at TIMESTAMP(6) NOT NULL COMMENT '申请时间UTC',
 expires_at TIMESTAMP(6) NOT NULL COMMENT '执行有效期UTC批准不续期',
 decided_at TIMESTAMP(6) NULL COMMENT '决定时间UTC',
 work_order_id VARCHAR(36) NULL COMMENT '成功创建或复用的工单ID',
 error_code VARCHAR(80) NULL COMMENT '最近执行安全错误码',
 FOREIGN KEY(incident_id) REFERENCES incident(id)
) COMMENT '人工审批与不可变批准内容';
CREATE INDEX ix_approval_incident ON approval_request(incident_id,created_at);
CREATE TABLE approval_execution (
 id VARCHAR(36) PRIMARY KEY COMMENT '一次业务执行尝试ID',
 approval_id VARCHAR(36) NOT NULL COMMENT '关联审批ID',
 approved_version BIGINT NOT NULL COMMENT '执行所用批准版本',
 requested_by VARCHAR(100) NOT NULL COMMENT '本次执行人',
 status VARCHAR(24) NOT NULL COMMENT 'SUCCEEDED FAILED',
 error_code VARCHAR(80) NULL COMMENT '独立保留事务失败安全码',
 work_order_id VARCHAR(36) NULL COMMENT '成功执行结果ID',
 occurred_at TIMESTAMP(6) NOT NULL COMMENT '尝试结束UTC',
 FOREIGN KEY(approval_id) REFERENCES approval_request(id)
) COMMENT '审批执行尝试失败后仍独立留存';
CREATE TABLE work_order (
 id VARCHAR(36) PRIMARY KEY COMMENT '工单ID',
 incident_id VARCHAR(36) NOT NULL COMMENT '关联事件ID',
 approval_id VARCHAR(36) NOT NULL UNIQUE COMMENT '创建审批唯一业务来源',
 order_no VARCHAR(50) NOT NULL UNIQUE COMMENT '展示工单编号',
 title VARCHAR(200) NOT NULL COMMENT '人工批准标题',
 severity VARCHAR(20) NOT NULL COMMENT '创建时事件严重度快照',
 service VARCHAR(120) NOT NULL COMMENT '授权服务范围',
 environment VARCHAR(20) NOT NULL COMMENT '授权环境范围',
 purpose VARCHAR(32) NOT NULL COMMENT 'PRIMARY任务目的',
 assignee_id VARCHAR(100) NOT NULL COMMENT '当前处理人账号',
 solution_proposal LONGTEXT NOT NULL COMMENT '批准的建议不等于实际执行',
 status VARCHAR(24) NOT NULL COMMENT 'CREATED ASSIGNED IN_PROGRESS WAITING_VERIFY',
 version BIGINT NOT NULL COMMENT '工单乐观版本',
 actual_actions LONGTEXT NULL COMMENT '人工实际处置措施',
 action_result LONGTEXT NULL COMMENT '实际处置结果',
 evidence LONGTEXT NULL COMMENT '人工处置证明摘要',
 performed_at TIMESTAMP(6) NULL COMMENT '实际处置时间UTC',
 created_by VARCHAR(100) NOT NULL COMMENT '创建执行人',
 created_at TIMESTAMP(6) NOT NULL COMMENT '创建时间UTC',
 updated_at TIMESTAMP(6) NOT NULL COMMENT '更新时间UTC',
 FOREIGN KEY(incident_id) REFERENCES incident(id),
 FOREIGN KEY(approval_id) REFERENCES approval_request(id)
) COMMENT '人工审批后的本地处置工单';
CREATE TABLE incident_ticket_rel (
 incident_id VARCHAR(36) NOT NULL COMMENT '事件ID',
 work_order_id VARCHAR(36) NOT NULL COMMENT '工单ID',
 purpose VARCHAR(32) NOT NULL COMMENT '关联任务目的',
 created_at TIMESTAMP(6) NOT NULL COMMENT '关联创建UTC',
 PRIMARY KEY(incident_id,work_order_id),
 FOREIGN KEY(incident_id) REFERENCES incident(id),
 FOREIGN KEY(work_order_id) REFERENCES work_order(id)
) COMMENT '事件与工单原子关联';
CREATE TABLE active_work_order (
 incident_id VARCHAR(36) NOT NULL COMMENT '事件主工单槽位',
 purpose VARCHAR(32) NOT NULL COMMENT '任务目的PRIMARY',
 work_order_id VARCHAR(36) NOT NULL UNIQUE COMMENT '唯一活动工单ID',
 PRIMARY KEY(incident_id,purpose),
 FOREIGN KEY(incident_id) REFERENCES incident(id),
 FOREIGN KEY(work_order_id) REFERENCES work_order(id)
) COMMENT '并发保护同一事件仅一个活动主工单';
CREATE TABLE work_order_history (
 id VARCHAR(36) PRIMARY KEY COMMENT '流转历史ID',
 work_order_id VARCHAR(36) NOT NULL COMMENT '关联工单ID',
 action VARCHAR(40) NOT NULL COMMENT '明确动作不是任意状态覆盖',
 from_status VARCHAR(24) NULL COMMENT '原状态创建时为空',
 to_status VARCHAR(24) NOT NULL COMMENT '动作后状态',
 actor_id VARCHAR(100) NOT NULL COMMENT '操作者账号',
 reason VARCHAR(1500) NOT NULL COMMENT '动作原因',
 occurred_at TIMESTAMP(6) NOT NULL COMMENT '动作发生UTC',
 FOREIGN KEY(work_order_id) REFERENCES work_order(id)
) COMMENT '工单追加式流转历史';
CREATE TABLE ticket_request (
 request_key VARCHAR(64) PRIMARY KEY COMMENT '用户动作幂等键SHA256',
 payload_hash VARCHAR(64) NOT NULL COMMENT '规范请求内容SHA256',
 resource_id VARCHAR(36) NOT NULL COMMENT '请求成功结果ID',
 created_at TIMESTAMP(6) NOT NULL COMMENT '请求提交UTC'
) COMMENT '审批与工单写请求幂等结果';
CREATE TABLE ticket_outbox (
 id VARCHAR(36) PRIMARY KEY COMMENT '工单业务事件ID',
 incident_id VARCHAR(36) NOT NULL COMMENT '关联事件ID',
 work_order_id VARCHAR(36) NOT NULL COMMENT '关联工单ID',
 event_type VARCHAR(40) NOT NULL COMMENT 'TICKET_CREATED或TICKET_UPDATED',
 status VARCHAR(24) NOT NULL COMMENT 'NEW待后续独立投递不接正式通知',
 created_at TIMESTAMP(6) NOT NULL COMMENT '业务提交UTC',
 FOREIGN KEY(incident_id) REFERENCES incident(id),
 FOREIGN KEY(work_order_id) REFERENCES work_order(id)
) COMMENT '工单短事务Outbox本轮不接消息投递';
