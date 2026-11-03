INSERT INTO alert_source(code,enabled) VALUES('skywalking-demo',TRUE);
CREATE TABLE reliability_audit (
 id VARCHAR(36) PRIMARY KEY, actor_id VARCHAR(100) NOT NULL, action VARCHAR(80) NOT NULL,
 target_id VARCHAR(100) NOT NULL, reason VARCHAR(1500) NOT NULL, created_at TIMESTAMP(6) NOT NULL
);
