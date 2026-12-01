CREATE TABLE incident_note (
 id VARCHAR(36) PRIMARY KEY COMMENT 'Immutable note identifier',
 incident_id VARCHAR(36) NOT NULL COMMENT 'Authorized incident identifier',
 body VARCHAR(8000) NOT NULL COMMENT 'Human note body; append only',
 actor_id VARCHAR(100) NOT NULL COMMENT 'Authenticated note author',
 created_at TIMESTAMP(6) NOT NULL COMMENT 'Submission timestamp UTC',
 correction_of VARCHAR(36) NULL COMMENT 'Original note retained by this correction',
 reason VARCHAR(1500) NULL COMMENT 'Required explanation for correction',
 request_key VARCHAR(64) NOT NULL UNIQUE COMMENT 'Hashed user incident idempotency key',
 payload_hash VARCHAR(64) NOT NULL COMMENT 'Submitted content fingerprint',
 FOREIGN KEY(incident_id) REFERENCES incident(id),
 FOREIGN KEY(correction_of) REFERENCES incident_note(id)
) COMMENT 'Append-only incident human notes and corrections';
CREATE INDEX ix_incident_note_page ON incident_note(incident_id,created_at,id);
CREATE TABLE work_order_disposition (
 id VARCHAR(36) PRIMARY KEY COMMENT 'Immutable disposition snapshot identifier',
 work_order_id VARCHAR(36) NOT NULL COMMENT 'Parent manual work order',
 work_order_version BIGINT NOT NULL COMMENT 'Version created by submission or legacy baseline',
 actual_actions LONGTEXT NOT NULL COMMENT 'Full actual procedure body',
 action_result LONGTEXT NULL COMMENT 'Full result body',
 evidence LONGTEXT NULL COMMENT 'Full submitted evidence',
 performed_at TIMESTAMP(6) NULL COMMENT 'Human-reported execution timestamp UTC',
 actor_id VARCHAR(100) NOT NULL COMMENT 'Authenticated submitter or migration when unknown',
 reason VARCHAR(1500) NOT NULL COMMENT 'Submission reason or baseline provenance',
 created_at TIMESTAMP(6) NOT NULL COMMENT 'Snapshot timestamp UTC',
 UNIQUE(work_order_id,work_order_version),
 FOREIGN KEY(work_order_id) REFERENCES work_order(id) ON DELETE CASCADE
) COMMENT 'Append-only work order actual disposition versions';
CREATE INDEX ix_disposition_page ON work_order_disposition(work_order_id,work_order_version);
INSERT INTO work_order_disposition(id,work_order_id,work_order_version,actual_actions,action_result,evidence,performed_at,actor_id,reason,created_at)
 SELECT id,id,version,actual_actions,action_result,evidence,performed_at,'migration','Legacy baseline; original submitter is unavailable',updated_at
 FROM work_order WHERE actual_actions IS NOT NULL;
