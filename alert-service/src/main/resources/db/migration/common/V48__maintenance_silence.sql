CREATE TABLE maintenance_silence (
 id VARCHAR(36) PRIMARY KEY COMMENT 'Maintenance silence identifier',
 service VARCHAR(120) NOT NULL COMMENT 'Normalized service scope',
 environment VARCHAR(20) NOT NULL COMMENT 'Environment scope',
 cluster_name VARCHAR(100) NOT NULL COMMENT 'Exact cluster scope',
 alert_name VARCHAR(160) COMMENT 'Optional exact alert name in scope',
 starts_at DATETIME(6) NOT NULL COMMENT 'Inclusive window start in UTC',
 ends_at DATETIME(6) NOT NULL COMMENT 'Exclusive window end in UTC',
 reason VARCHAR(1500) NOT NULL COMMENT 'Reason for muting notifications',
 version BIGINT NOT NULL COMMENT 'Optimistic version',
 created_by VARCHAR(100) NOT NULL COMMENT 'Administrator who created the silence',
 created_at TIMESTAMP(6) NOT NULL COMMENT 'Creation time',
 cancelled_by VARCHAR(100) COMMENT 'Administrator who cancelled the silence',
 cancelled_at TIMESTAMP(6) NULL COMMENT 'Cancellation time',
 cancel_reason VARCHAR(1500) COMMENT 'Reason for cancellation'
) COMMENT 'Maintenance windows for notification suppression';
CREATE INDEX ix_maintenance_silence_active ON maintenance_silence(cancelled_at,ends_at);
CREATE INDEX ix_alert_signal_incident_status ON alert_signal(incident_id,latest_status);
