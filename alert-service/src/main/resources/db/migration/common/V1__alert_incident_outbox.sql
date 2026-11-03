CREATE TABLE alert_source (
 code VARCHAR(40) PRIMARY KEY, enabled BOOLEAN NOT NULL
);
INSERT INTO alert_source(code,enabled) VALUES ('generic-demo',TRUE);
CREATE TABLE dispatcher_lock (id INT PRIMARY KEY);
INSERT INTO dispatcher_lock(id) VALUES (1);
CREATE TABLE webhook_nonce (
 source_code VARCHAR(40) NOT NULL, nonce VARCHAR(100) NOT NULL, expires_at TIMESTAMP(6) NOT NULL,
 PRIMARY KEY(source_code,nonce)
);
CREATE TABLE alert_event (
 id VARCHAR(36) PRIMARY KEY, source_code VARCHAR(40) NOT NULL, dedupe_key VARCHAR(64) NOT NULL,
 signal_key VARCHAR(64) NOT NULL, group_key VARCHAR(64) NOT NULL, payload_hash VARCHAR(64) NOT NULL,
 source_event_id VARCHAR(200) NOT NULL, status VARCHAR(12) NOT NULL, severity VARCHAR(8) NOT NULL,
 title VARCHAR(500) NOT NULL, alert_name VARCHAR(160) NOT NULL, service VARCHAR(120) NOT NULL,
 environment VARCHAR(20) NOT NULL, cluster_name VARCHAR(100) NOT NULL, namespace_name VARCHAR(100) NOT NULL,
 instance VARCHAR(160), occurred_at TIMESTAMP(6) NOT NULL, received_at TIMESTAMP(6) NOT NULL,
 UNIQUE(source_code,dedupe_key)
);
CREATE INDEX ix_alert_signal ON alert_event(signal_key);
CREATE TABLE alert_delivery (
 id VARCHAR(36) PRIMARY KEY, source_code VARCHAR(40) NOT NULL, event_id VARCHAR(36) NOT NULL,
 request_id VARCHAR(100) NOT NULL, duplicate_delivery BOOLEAN NOT NULL, received_at TIMESTAMP(6) NOT NULL,
 FOREIGN KEY(event_id) REFERENCES alert_event(id)
);
CREATE TABLE outbox_event (
 id VARCHAR(36) PRIMARY KEY, event_id VARCHAR(36) NOT NULL UNIQUE, alert_event_id VARCHAR(36) NOT NULL,
 status VARCHAR(20) NOT NULL, attempts INT NOT NULL DEFAULT 0, next_attempt_at TIMESTAMP(6) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL, published_at TIMESTAMP(6), last_error VARCHAR(100),
 FOREIGN KEY(alert_event_id) REFERENCES alert_event(id)
);
CREATE INDEX ix_outbox_pending ON outbox_event(status,next_attempt_at,created_at);
CREATE TABLE processed_event (event_id VARCHAR(36) PRIMARY KEY, processed_at TIMESTAMP(6) NOT NULL);
CREATE TABLE incident (
 id VARCHAR(36) PRIMARY KEY, group_key VARCHAR(64) NOT NULL, title VARCHAR(500) NOT NULL,
 severity VARCHAR(8) NOT NULL, status VARCHAR(24) NOT NULL, service VARCHAR(120) NOT NULL,
 environment VARCHAR(20) NOT NULL, cluster_name VARCHAR(100) NOT NULL, namespace_name VARCHAR(100) NOT NULL,
 alert_count INT NOT NULL DEFAULT 0, version BIGINT NOT NULL DEFAULT 0, assignee_id VARCHAR(100),
 first_occurred_at TIMESTAMP(6) NOT NULL, last_observed_at TIMESTAMP(6) NOT NULL,
 acknowledged_at TIMESTAMP(6)
);
CREATE INDEX ix_incident_scope ON incident(environment,service,status,last_observed_at);
CREATE TABLE active_incident_group (
 group_key VARCHAR(64) PRIMARY KEY, incident_id VARCHAR(36) NOT NULL UNIQUE,
 FOREIGN KEY(incident_id) REFERENCES incident(id)
);
CREATE TABLE alert_signal (
 signal_key VARCHAR(64) PRIMARY KEY, latest_status VARCHAR(12) NOT NULL,
 latest_occurred_at TIMESTAMP(6) NOT NULL, incident_id VARCHAR(36),
 FOREIGN KEY(incident_id) REFERENCES incident(id)
);
CREATE TABLE incident_alert_rel (
 incident_id VARCHAR(36) NOT NULL, event_id VARCHAR(36) NOT NULL UNIQUE,
 PRIMARY KEY(incident_id,event_id), FOREIGN KEY(incident_id) REFERENCES incident(id),
 FOREIGN KEY(event_id) REFERENCES alert_event(id)
);
CREATE TABLE incident_timeline (
 id VARCHAR(36) PRIMARY KEY, sequence_id BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
 incident_id VARCHAR(36) NOT NULL, event_type VARCHAR(60) NOT NULL, summary VARCHAR(2000) NOT NULL,
 actor_id VARCHAR(100) NOT NULL, occurred_at TIMESTAMP(6) NOT NULL,
 FOREIGN KEY(incident_id) REFERENCES incident(id)
);
CREATE INDEX ix_timeline_incident ON incident_timeline(incident_id,sequence_id);
