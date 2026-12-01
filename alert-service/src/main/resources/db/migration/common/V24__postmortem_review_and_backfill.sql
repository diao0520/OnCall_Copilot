CREATE TABLE postmortem (
 id VARCHAR(36) PRIMARY KEY COMMENT '复盘主记录ID',
 incident_id VARCHAR(36) NOT NULL COMMENT '源事件ID',
 author_id VARCHAR(100) NOT NULL COMMENT '作者账号不得自审',
 status VARCHAR(24) NOT NULL COMMENT '当前修订DRAFT IN_REVIEW APPROVED PUBLISHED CHANGES_REQUESTED WITHDRAWN',
 current_revision INT NOT NULL COMMENT '当前编辑修订号',
 version BIGINT NOT NULL COMMENT '乐观锁版本',
 created_at TIMESTAMP(6) NOT NULL COMMENT '创建UTC',
 updated_at TIMESTAMP(6) NOT NULL COMMENT '更新UTC',
 FOREIGN KEY(incident_id) REFERENCES incident(id)
) COMMENT '人工复盘生命周期与来源事件';
CREATE TABLE postmortem_revision (
 id VARCHAR(36) PRIMARY KEY COMMENT '不可覆盖历史修订ID',
 postmortem_id VARCHAR(36) NOT NULL COMMENT '复盘主记录ID',
 revision INT NOT NULL COMMENT '复盘内修订序号',
 status VARCHAR(24) NOT NULL COMMENT '独立修订审核发布状态',
 content_json LONGTEXT NOT NULL COMMENT '人工结构化复盘正文',
 snapshot_json LONGTEXT NOT NULL COMMENT '真实事件工单时间线与恢复验证快照',
 content_hash VARCHAR(64) NOT NULL COMMENT '当前内容SHA256',
 reviewer_id VARCHAR(100) NULL COMMENT '独立审核人',
 review_reason VARCHAR(1500) NULL COMMENT '人工审核理由',
 reviewed_hash VARCHAR(64) NULL COMMENT '审核绑定内容SHA256',
 kb_document_id VARCHAR(36) NULL COMMENT '回灌知识文档ID',
 kb_version_id VARCHAR(36) NULL COMMENT '回灌知识不可变版本ID',
 index_id VARCHAR(36) NULL COMMENT '向量索引任务ID',
 index_status VARCHAR(32) NOT NULL COMMENT 'PENDING CHUNKING INDEXING READY FAILED WAITING_CONFIGURATION REVOKED',
 error_code VARCHAR(80) NULL COMMENT '固定安全失败代码',
 created_at TIMESTAMP(6) NOT NULL COMMENT '修订创建UTC',
 UNIQUE(postmortem_id,revision),
 FOREIGN KEY(postmortem_id) REFERENCES postmortem(id),
 FOREIGN KEY(kb_document_id) REFERENCES kb_document(id),
 FOREIGN KEY(kb_version_id) REFERENCES kb_document_version(id)
) COMMENT '复盘正文修订审核绑定与知识来源关系';
CREATE TABLE postmortem_history (
 id VARCHAR(36) PRIMARY KEY COMMENT '复盘历史ID',
 postmortem_id VARCHAR(36) NOT NULL COMMENT '复盘ID',
 revision INT NOT NULL COMMENT '动作所属修订',
 action VARCHAR(40) NOT NULL COMMENT '明确人工或索引动作',
 actor_id VARCHAR(100) NOT NULL COMMENT '动作账号',
 reason VARCHAR(1500) NOT NULL COMMENT '人工理由或固定说明',
 occurred_at TIMESTAMP(6) NOT NULL COMMENT '动作UTC',
 FOREIGN KEY(postmortem_id) REFERENCES postmortem(id)
) COMMENT '复盘追加式审计历史';
CREATE TABLE postmortem_request (
 request_key VARCHAR(64) PRIMARY KEY COMMENT '用户动作幂等键摘要',
 payload_hash VARCHAR(64) NOT NULL COMMENT '完整动作内容摘要',
 resource_id VARCHAR(36) NOT NULL COMMENT '原成功复盘ID',
 created_at TIMESTAMP(6) NOT NULL COMMENT '提交UTC'
) COMMENT '复盘写请求幂等结果';
ALTER TABLE kb_document ADD COLUMN managed_postmortem_id VARCHAR(36) NULL COMMENT '受复盘审核管控的来源ID通用写接口不可绕过';
CREATE INDEX ix_postmortem_incident ON postmortem(incident_id,updated_at);
CREATE INDEX ix_postmortem_publish ON postmortem_revision(status,index_status);
