CREATE TABLE IF NOT EXISTS notification_task (
 id VARCHAR(36) PRIMARY KEY, incident_id VARCHAR(36) NOT NULL, kind VARCHAR(40) NOT NULL,
 status VARCHAR(30) NOT NULL, message_text VARCHAR(2000) NOT NULL, attempts INT NOT NULL DEFAULT 0,
 next_attempt_at TIMESTAMP(6) NOT NULL, created_at TIMESTAMP(6) NOT NULL, sent_at TIMESTAMP(6),
 lease_until TIMESTAMP(6), claim_token VARCHAR(36), last_error VARCHAR(60),
 UNIQUE(incident_id,kind), FOREIGN KEY(incident_id) REFERENCES incident(id),
 INDEX ix_notification_pending (status,next_attempt_at,created_at)
);
CREATE TABLE IF NOT EXISTS notification_channel_gate (channel VARCHAR(40) PRIMARY KEY,next_allowed_at TIMESTAMP(6) NOT NULL);
INSERT INTO notification_channel_gate(channel,next_allowed_at) SELECT 'WECOM','2000-01-01 00:00:00' WHERE NOT EXISTS (SELECT channel FROM notification_channel_gate WHERE channel='WECOM');
