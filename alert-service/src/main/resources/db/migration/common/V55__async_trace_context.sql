ALTER TABLE outbox_event ADD COLUMN trace_id VARCHAR(100) NULL COMMENT '首次有效接入的请求关联ID，历史记录可为空';
ALTER TABLE notification_task ADD COLUMN trace_id VARCHAR(100) NULL COMMENT '创建通知任务时的请求关联ID，历史记录可为空';
