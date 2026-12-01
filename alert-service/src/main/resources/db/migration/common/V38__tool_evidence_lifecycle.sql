ALTER TABLE tool_evidence ADD COLUMN sensitivity VARCHAR(24) NOT NULL DEFAULT 'RESTRICTED' COMMENT '证据敏感等级 INTERNAL 为授权范围内可读 RESTRICTED 仅管理员可读';
ALTER TABLE tool_evidence ADD COLUMN expiry_at TIMESTAMP(6) NULL COMMENT '证据读取截止时间UTC 知识引用受原文有效期约束';
UPDATE tool_evidence SET sensitivity='INTERNAL'
WHERE source_type IN ('METRIC_OBSERVATION', 'HEALTH_RESULT', 'DEPLOYMENT_INFO', 'KB_REFERENCE');
UPDATE tool_evidence SET expiry_at=TIMESTAMPADD(HOUR, 24, query_end_at)
WHERE source_type<>'KB_REFERENCE';
