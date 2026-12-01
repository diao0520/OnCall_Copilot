ALTER TABLE notification_channel_gate ADD COLUMN paused BOOLEAN NOT NULL DEFAULT FALSE COMMENT '管理员暂停新通知认领';
ALTER TABLE notification_channel_gate ADD COLUMN version BIGINT NOT NULL DEFAULT 0 COMMENT '通道控制乐观锁版本';
ALTER TABLE notification_channel_gate ADD COLUMN updated_by VARCHAR(100) NULL COMMENT '最近修改通道控制的操作者';
ALTER TABLE notification_channel_gate ADD COLUMN updated_at TIMESTAMP(6) NULL COMMENT '最近修改通道控制时间UTC';
