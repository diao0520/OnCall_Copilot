ALTER TABLE incident_relation
 COMMENT='值班人员手动建立的双向关联事件及解除历史',
 MODIFY COLUMN id VARCHAR(36) NOT NULL COMMENT '关联记录ID；重新关联创建新记录',
 MODIFY COLUMN left_incident_id VARCHAR(36) NOT NULL COMMENT '规范排序后的第一端事件ID',
 MODIFY COLUMN right_incident_id VARCHAR(36) NOT NULL COMMENT '规范排序后的第二端事件ID',
 MODIFY COLUMN relation_type VARCHAR(16) NOT NULL COMMENT '固定为RELATED，不表示因果',
 MODIFY COLUMN active_slot SMALLINT NULL COMMENT '有效时为1；解除后为NULL以保留历史',
 MODIFY COLUMN create_reason VARCHAR(1500) NOT NULL COMMENT '关联事件理由',
 MODIFY COLUMN created_by VARCHAR(100) NOT NULL COMMENT '建立关联的操作者',
 MODIFY COLUMN created_at TIMESTAMP(6) NOT NULL COMMENT '建立关联的时间',
 MODIFY COLUMN unlink_reason VARCHAR(1500) NULL COMMENT '解除关联理由',
 MODIFY COLUMN unlinked_by VARCHAR(100) NULL COMMENT '解除关联的操作者',
 MODIFY COLUMN unlinked_at TIMESTAMP(6) NULL COMMENT '解除关联的时间';

ALTER TABLE incident_relation_request
 COMMENT='手动关联事件的创建请求幂等记录',
 MODIFY COLUMN request_key VARCHAR(64) NOT NULL COMMENT '事件、操作者和客户端键的摘要',
 MODIFY COLUMN payload_hash VARCHAR(64) NOT NULL COMMENT '目标事件与关联理由的摘要',
 MODIFY COLUMN relation_id VARCHAR(36) NOT NULL COMMENT '该请求对应的关联记录ID';

ALTER TABLE incident_timeline
 MODIFY COLUMN relation_id VARCHAR(36) NULL COMMENT '关联事件记录ID；为空表示非手动关联事件条目';
