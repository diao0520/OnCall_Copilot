CREATE TABLE incident_relation (
 id VARCHAR(36) PRIMARY KEY,
 left_incident_id VARCHAR(36) NOT NULL,
 right_incident_id VARCHAR(36) NOT NULL,
 relation_type VARCHAR(16) NOT NULL CHECK (relation_type = 'RELATED'),
 active_slot SMALLINT,
 create_reason VARCHAR(1500) NOT NULL,
 created_by VARCHAR(100) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL,
 unlink_reason VARCHAR(1500),
 unlinked_by VARCHAR(100),
 unlinked_at TIMESTAMP(6),
 CONSTRAINT ck_incident_relation_order CHECK (left_incident_id < right_incident_id),
 CONSTRAINT ck_incident_relation_active CHECK (
   (active_slot IS NOT NULL AND active_slot = 1 AND unlink_reason IS NULL AND unlinked_by IS NULL AND unlinked_at IS NULL)
   OR (active_slot IS NULL AND unlink_reason IS NOT NULL AND unlinked_by IS NOT NULL AND unlinked_at IS NOT NULL)
 ),
 CONSTRAINT uq_incident_relation_active UNIQUE (left_incident_id,right_incident_id,active_slot),
 FOREIGN KEY (left_incident_id) REFERENCES incident(id),
 FOREIGN KEY (right_incident_id) REFERENCES incident(id)
);
CREATE INDEX ix_incident_relation_right ON incident_relation(right_incident_id,active_slot,created_at);

CREATE TABLE incident_relation_request (
 request_key VARCHAR(64) PRIMARY KEY,
 payload_hash VARCHAR(64) NOT NULL,
 relation_id VARCHAR(36) NOT NULL,
 FOREIGN KEY (relation_id) REFERENCES incident_relation(id)
);

ALTER TABLE incident_timeline ADD COLUMN relation_id VARCHAR(36);
ALTER TABLE incident_timeline ADD CONSTRAINT fk_timeline_relation
 FOREIGN KEY (relation_id) REFERENCES incident_relation(id);
