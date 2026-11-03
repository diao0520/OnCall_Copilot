CREATE TABLE diagnosis_dispatch_lock (
 id INT PRIMARY KEY COMMENT '诊断队列串行化锁，固定值1',
 running_session_id VARCHAR(36) NULL COMMENT '正在执行模型调用的会话ID，取消后仍占用至工作线程结束',
 lease_until TIMESTAMP(6) NULL COMMENT '执行占用截止时间UTC，进程故障后安全恢复'
) COMMENT '诊断队列短事务锁及本地模型单并发租约';
INSERT INTO diagnosis_dispatch_lock(id) VALUES(1);
CREATE TABLE diagnosis_session (
 id VARCHAR(36) PRIMARY KEY COMMENT '诊断会话ID，每次重新诊断创建新记录',
 incident_id VARCHAR(36) NOT NULL COMMENT '关联事件ID',
 requested_by VARCHAR(100) NOT NULL COMMENT '发起用户，后台根据当前用户目录重新鉴权',
 status VARCHAR(24) NOT NULL COMMENT 'QUEUED RETRIEVING GENERATING COMPLETED FAILED PARTIAL CANCELLED',
 stage VARCHAR(40) NOT NULL COMMENT '当前安全阶段码，不包含模型原始输出',
 snapshot_json LONGTEXT NOT NULL COMMENT '触发时事件版本与告警上下文的不可变JSON快照',
 evidence_json LONGTEXT NOT NULL COMMENT '本次授权检索结果快照，读取时再次复核权限与有效版本',
 report_json LONGTEXT NULL COMMENT '已完成结构与引用校验的人工参考报告JSON',
 model VARCHAR(200) NOT NULL COMMENT '本次配置选择的模型名称',
 provider VARCHAR(24) NOT NULL COMMENT '明确选择的LOCAL或EXTERNAL提供方',
 prompt_version VARCHAR(80) NOT NULL COMMENT '诊断Prompt协议版本',
 retry_of VARCHAR(36) NULL COMMENT '上次会话ID，仅同一事件允许重试',
 attempt INT NOT NULL COMMENT '重试链尝试序号，从1开始，最多3次',
 error_code VARCHAR(80) NULL COMMENT '白名单安全错误码，不保存原始响应或密钥',
 claim_token VARCHAR(36) NULL COMMENT '后台执行认领标识，阻止迟到结果覆盖取消状态',
 lease_until TIMESTAMP(6) NULL COMMENT '后台任务执行租约UTC，超期失败不自动重复调用模型',
 created_at TIMESTAMP(6) NOT NULL COMMENT '创建时间UTC',
 completed_at TIMESTAMP(6) NULL COMMENT '终态完成时间UTC',
 FOREIGN KEY(incident_id) REFERENCES incident(id)
) COMMENT 'Incident人工辅助诊断会话与不可变输入快照';
CREATE INDEX ix_diagnosis_incident ON diagnosis_session(incident_id,created_at);
CREATE INDEX ix_diagnosis_queue ON diagnosis_session(status,created_at);
CREATE TABLE diagnosis_request (
 request_key VARCHAR(64) PRIMARY KEY COMMENT '用户与幂等请求头SHA256，避免记录原始请求标识',
 payload_hash VARCHAR(64) NOT NULL COMMENT '事件版本与重试参数SHA256，同键不同参数拒绝',
 session_id VARCHAR(36) NOT NULL COMMENT '该幂等请求绑定的诊断会话',
 FOREIGN KEY(session_id) REFERENCES diagnosis_session(id)
) COMMENT '诊断幂等请求绑定，重复点击复用活动任务后仍持久绑定';
CREATE TABLE diagnosis_event (
 sequence_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '持久化事件序号，SSE断线续传游标',
 session_id VARCHAR(36) NOT NULL COMMENT '所属诊断会话ID',
 status VARCHAR(24) NOT NULL COMMENT '阶段对应状态',
 stage VARCHAR(40) NOT NULL COMMENT '安全阶段码',
 occurred_at TIMESTAMP(6) NOT NULL COMMENT '发生时间UTC',
 FOREIGN KEY(session_id) REFERENCES diagnosis_session(id)
) COMMENT '可恢复诊断阶段事件流，重连不会重新启动任务';
CREATE INDEX ix_diagnosis_events ON diagnosis_event(session_id,sequence_id);
CREATE TABLE diagnosis_feedback (
 session_id VARCHAR(36) NOT NULL COMMENT '反馈对应诊断会话ID',
 user_id VARCHAR(100) NOT NULL COMMENT '提交反馈用户，当前权限校验通过后才可提交',
 feedback_value VARCHAR(32) NOT NULL COMMENT 'HELPFUL INACCURATE INSUFFICIENT_EVIDENCE',
 updated_at TIMESTAMP(6) NOT NULL COMMENT '最后反馈更新时间UTC',
 PRIMARY KEY(session_id,user_id), FOREIGN KEY(session_id) REFERENCES diagnosis_session(id)
) COMMENT '人工诊断质量反馈，每用户每会话一份，可修改';
