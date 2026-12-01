CREATE TABLE recovery_override (
 id VARCHAR(36) PRIMARY KEY COMMENT 'Manual exception approval identifier',
 work_order_id VARCHAR(36) NOT NULL COMMENT 'Target work order',
 incident_id VARCHAR(36) NOT NULL COMMENT 'Target incident',
 order_version BIGINT NOT NULL COMMENT 'Work order version at request',
 incident_version BIGINT NOT NULL COMMENT 'Incident version at request',
 firing_count BIGINT NOT NULL COMMENT 'Firing signal count at request',
 check_hash VARCHAR(64) NOT NULL COMMENT 'Frozen latest verification identity and outcome',
 requester VARCHAR(100) NOT NULL COMMENT 'Person accepting operational risk',
 reviewer VARCHAR(100) NULL COMMENT 'Independent decision maker',
 status VARCHAR(12) NOT NULL COMMENT 'PENDING APPROVED REJECTED',
 reason VARCHAR(1500) NOT NULL COMMENT 'Exception rationale',
 risk VARCHAR(1500) NOT NULL COMMENT 'Risk and safeguards',
 incomplete_checks VARCHAR(1500) NOT NULL COMMENT 'Checks unresolved at request',
 customer_impact VARCHAR(1500) NOT NULL COMMENT 'Reported customer impact',
 resolved_at TIMESTAMP(6) NOT NULL COMMENT 'Human reported recovery time',
 review_reason VARCHAR(1500) NULL COMMENT 'Independent decision rationale',
 created_at TIMESTAMP(6) NOT NULL COMMENT 'Request time',
 expires_at TIMESTAMP(6) NOT NULL COMMENT 'Decision deadline',
 reviewed_at TIMESTAMP(6) NULL COMMENT 'Decision time',
 FOREIGN KEY(work_order_id) REFERENCES work_order(id),
 FOREIGN KEY(incident_id) REFERENCES incident(id)
) COMMENT 'Auditable dual-approval exception closure';
CREATE INDEX ix_recovery_override_order ON recovery_override(work_order_id,created_at);
