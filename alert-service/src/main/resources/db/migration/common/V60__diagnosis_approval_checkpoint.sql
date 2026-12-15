ALTER TABLE diagnosis_session
    ADD COLUMN approval_assignee_id VARCHAR(100) COMMENT '可选诊断工单草稿的指定责任人';
ALTER TABLE diagnosis_session
    ADD COLUMN graph_approval_id VARCHAR(36) COMMENT '诊断审批检查点绑定的审批申请标识';
ALTER TABLE diagnosis_session
    ADD COLUMN graph_report_status VARCHAR(24) COMMENT '审批通过后恢复的诊断报告状态';

-- 原 V61：事件专用强制关闭审批及审计。
CREATE TABLE incident_force_close_request (
    id VARCHAR(36) PRIMARY KEY COMMENT '强制关闭申请标识',
    incident_id VARCHAR(36) NOT NULL COMMENT '待关闭事件标识',
    incident_version BIGINT NOT NULL COMMENT '申请时的事件版本',
    status VARCHAR(24) NOT NULL COMMENT '审批状态',
    requester VARCHAR(100) NOT NULL COMMENT '申请人',
    reviewer VARCHAR(100) NULL COMMENT '审批人',
    request_reason VARCHAR(1500) NOT NULL COMMENT '申请强制关闭的原因',
    risk VARCHAR(1500) NOT NULL COMMENT '风险说明',
    customer_impact VARCHAR(1500) NOT NULL COMMENT '用户影响说明',
    review_reason VARCHAR(1500) NULL COMMENT '审批理由',
    created_at TIMESTAMP(6) NOT NULL COMMENT '申请时间UTC',
    expires_at TIMESTAMP(6) NOT NULL COMMENT '审批有效期截止时间UTC',
    decided_at TIMESTAMP(6) NULL COMMENT '审批时间UTC',
    CONSTRAINT fk_incident_force_close_incident FOREIGN KEY (incident_id) REFERENCES incident(id)
) COMMENT='事件专用强制关闭审批及审计';
CREATE INDEX ix_incident_force_close_requests ON incident_force_close_request(incident_id,created_at,id);
