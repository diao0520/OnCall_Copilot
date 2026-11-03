ALTER TABLE outbox_event ADD COLUMN claim_token VARCHAR(36);
ALTER TABLE outbox_event ADD COLUMN lease_until TIMESTAMP(6) NULL;
ALTER TABLE outbox_event ADD COLUMN send_attempts INT NOT NULL DEFAULT 0;
ALTER TABLE processed_event ADD COLUMN consumer_group VARCHAR(80) NOT NULL DEFAULT 'incident-alert-consumer';
ALTER TABLE processed_event DROP PRIMARY KEY;
ALTER TABLE processed_event ADD PRIMARY KEY(consumer_group,event_id);
CREATE TABLE mq_quarantine (
 id VARCHAR(36) PRIMARY KEY, consumer_group VARCHAR(80) NOT NULL, event_id VARCHAR(36),
 message_key VARCHAR(64) NOT NULL, reason VARCHAR(80) NOT NULL, broker_message_id VARCHAR(128),
 payload_size INT NOT NULL, created_at TIMESTAMP(6) NOT NULL,
 UNIQUE(consumer_group,message_key)
);
