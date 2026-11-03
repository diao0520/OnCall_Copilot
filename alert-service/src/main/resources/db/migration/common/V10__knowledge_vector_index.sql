CREATE TABLE kb_vector_profile (
 id VARCHAR(64) PRIMARY KEY COMMENT '模型、修订、维度和集合配置的SHA-256标识',
 collection_name VARCHAR(100) NOT NULL UNIQUE COMMENT 'Milvus集合名；同一集合只能绑定一个模型配置',
 embedding_model VARCHAR(120) NOT NULL COMMENT 'Embedding模型编码，不存接口凭据',
 model_revision VARCHAR(120) NOT NULL COMMENT '模型修订版本；变更必须使用独立集合',
 dimension INT NOT NULL COMMENT '向量维度；同一集合不可混合不同维度',
 created_at TIMESTAMP(6) NOT NULL COMMENT '模型配置登记时间（UTC）'
) COMMENT '不可变向量索引模型配置注册表；保护集合内模型一致性';
CREATE TABLE kb_vector_index (
 id VARCHAR(36) PRIMARY KEY COMMENT '向量索引任务ID（UUID）',
 document_id VARCHAR(36) NOT NULL COMMENT '知识主题ID；读取和完成时再次检查权限或删除状态',
 document_version_id VARCHAR(36) NOT NULL COMMENT '待索引不可变正文版本ID',
 profile_id VARCHAR(64) NOT NULL COMMENT '模型配置ID，关联kb_vector_profile.id',
 embedding_model VARCHAR(120) NOT NULL COMMENT '本次索引使用的Embedding模型快照',
 model_revision VARCHAR(120) NOT NULL COMMENT '本次模型修订快照，不可混用其他版本向量',
 dimension INT NOT NULL COMMENT '本次向量维度快照',
 collection_name VARCHAR(100) NOT NULL COMMENT '目标Milvus集合名快照；仅处理本配置集合',
 status VARCHAR(24) NOT NULL COMMENT 'PENDING/EMBEDDING/INDEXING/READY/FAILED/DELETED；READY要求全部远端写入成功',
 chunk_count INT NOT NULL DEFAULT 0 COMMENT '已全部成功写入并通过本地核对的切片数',
 attempts INT NOT NULL DEFAULT 0 COMMENT '任务认领次数；过期最多自动恢复3次，显式失败重试可重置',
 claim_token VARCHAR(36) NULL COMMENT '本轮租约所有权令牌；陈旧处理者不得回写READY',
 lease_until TIMESTAMP(6) NULL COMMENT '处理租约到期时间（UTC）；每批远端调用后续租',
 error_code VARCHAR(80) NULL COMMENT '固定脱敏错误码；删除补偿失败以DELETE_PENDING保留',
 created_at TIMESTAMP(6) NOT NULL COMMENT '索引任务创建时间（UTC）',
 completed_at TIMESTAMP(6) NULL COMMENT '成功、失败或删除状态完成时间（UTC）',
 UNIQUE(document_version_id,profile_id),
 FOREIGN KEY(document_id) REFERENCES kb_document(id),
 FOREIGN KEY(document_version_id) REFERENCES kb_document_version(id),
 FOREIGN KEY(profile_id) REFERENCES kb_vector_profile(id)
) COMMENT '版本化向量索引任务；向量状态独立于Markdown切片和审核发布状态';
CREATE INDEX ix_kb_vector_pending ON kb_vector_index(profile_id,status,lease_until,created_at);
