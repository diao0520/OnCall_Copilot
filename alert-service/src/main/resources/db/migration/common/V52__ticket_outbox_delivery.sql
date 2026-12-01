ALTER TABLE ticket_outbox ADD COLUMN attempts INT NOT NULL DEFAULT 0 COMMENT '已确认的发布失败次数';
ALTER TABLE ticket_outbox ADD COLUMN send_attempts INT NOT NULL DEFAULT 0 COMMENT '累计发布认领次数，重放不清零';
ALTER TABLE ticket_outbox ADD COLUMN next_attempt_at TIMESTAMP(6) NULL COMMENT '下次重试时间UTC';
ALTER TABLE ticket_outbox ADD COLUMN published_at TIMESTAMP(6) NULL COMMENT 'Broker确认发布的时间UTC';
ALTER TABLE ticket_outbox ADD COLUMN last_error VARCHAR(120) NULL COMMENT '最近发布异常类型';
ALTER TABLE ticket_outbox ADD COLUMN claim_token VARCHAR(36) NULL COMMENT '当前投递认领令牌';
ALTER TABLE ticket_outbox ADD COLUMN lease_until TIMESTAMP(6) NULL COMMENT '当前投递租约到期时间UTC';
CREATE INDEX ix_ticket_outbox_ready ON ticket_outbox(status,next_attempt_at,created_at,id);
CREATE INDEX ix_ticket_outbox_lease ON ticket_outbox(status,lease_until);
