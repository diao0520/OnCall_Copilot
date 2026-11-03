CREATE TABLE kb_lock (
 id INT NOT NULL PRIMARY KEY COMMENT '知识库短事务互斥锁主键；固定为1'
) COMMENT '知识库上传幂等与任务认领专用锁；不占用告警消费锁';
INSERT INTO kb_lock(id) VALUES(1);
CREATE TABLE kb_document (
 id VARCHAR(36) PRIMARY KEY COMMENT '知识主题ID（UUID）',
 title VARCHAR(300) NOT NULL COMMENT '文档标题，不是可执行指令',
 doc_type VARCHAR(40) NOT NULL COMMENT '来源类型：RUNBOOK、POSTMORTEM、FAQ、ARCHITECTURE、CHANGELOG或INCIDENT_SOLUTION',
 service VARCHAR(120) NOT NULL COMMENT '所属服务编码；本阶段单服务范围',
 environment VARCHAR(20) NOT NULL COMMENT '所属环境；权限及检索过滤条件',
 component VARCHAR(120) NOT NULL DEFAULT '' COMMENT '组件名称；未提供为空字符串',
 tags_json VARCHAR(1500) NOT NULL COMMENT '受限标签JSON数组，不执行标签文本',
 owner_id VARCHAR(100) NOT NULL COMMENT '上传所有者账号',
 visibility VARCHAR(16) NOT NULL COMMENT 'SCOPE按服务环境授权；OWNER仅所有者和管理员',
 version_range VARCHAR(100) NOT NULL DEFAULT '' COMMENT '适用组件版本范围的文字说明；未提供为空',
 effective_from TIMESTAMP(6) NULL COMMENT '内容生效起点（UTC），空表示不限',
 effective_to TIMESTAMP(6) NULL COMMENT '内容失效时间（UTC），空表示不限',
 active_version_id VARCHAR(36) NULL COMMENT '当前人工发布的有效版本ID；未发布为空',
 latest_version_id VARCHAR(36) NOT NULL COMMENT '最新上传版本ID；未审核时不覆盖有效版本',
 deprecated BOOLEAN NOT NULL DEFAULT FALSE COMMENT '弃用标记；正式检索必须排除',
 deleted_at TIMESTAMP(6) NULL COMMENT '逻辑删除时间（UTC）；设置后所有正文入口立即不可见',
 version BIGINT NOT NULL DEFAULT 0 COMMENT '主题乐观锁版本；版本上传、发布、删除或重试时递增',
 created_at TIMESTAMP(6) NOT NULL COMMENT '主题创建时间（UTC）',
 updated_at TIMESTAMP(6) NOT NULL COMMENT '主题元数据最近变更时间（UTC）'
) COMMENT '知识主题元数据与生效版本指针；正文存于独立版本';
CREATE INDEX ix_kb_scope ON kb_document(service,environment,deleted_at);
CREATE INDEX ix_kb_listing ON kb_document(doc_type,updated_at);
CREATE TABLE kb_document_version (
 id VARCHAR(36) PRIMARY KEY COMMENT '文档不可变版本ID（UUID）',
 document_id VARCHAR(36) NOT NULL COMMENT '所属知识主题ID，关联kb_document.id',
 version_no INT NOT NULL COMMENT '主题内递增版本号，从1开始',
 content_sha256 VARCHAR(64) NOT NULL COMMENT '上传正文UTF-8字节SHA-256；用于内容幂等',
 filename VARCHAR(160) NOT NULL COMMENT '无路径Markdown文件名；不用于拼接文件系统路径',
 content_text MEDIUMTEXT NOT NULL COMMENT '原始Markdown正文；只存储和切片，不执行命令或HTML',
 status VARCHAR(24) NOT NULL COMMENT 'UPLOADED/PARSING/CHUNKING/CHUNKED/FAILED；CHUNKED不表示向量READY',
 review_status VARCHAR(24) NOT NULL COMMENT 'DRAFT或PUBLISHED；人工发布后才参与正式关键词查询',
 chunk_count INT NOT NULL DEFAULT 0 COMMENT '全部切片原子写入成功后的片段数',
 error_code VARCHAR(80) NULL COMMENT '固定脱敏解析或切片错误码，失败时可供重试',
 published_at TIMESTAMP(6) NULL COMMENT '人工审核发布时间（UTC）；未发布为空',
 created_at TIMESTAMP(6) NOT NULL COMMENT '版本上传时间（UTC）',
 UNIQUE(document_id,version_no),
 FOREIGN KEY(document_id) REFERENCES kb_document(id)
) COMMENT '知识正文版本；尚未接入Embedding，不将切片完成宣称向量可用';
CREATE INDEX ix_kb_version_hash ON kb_document_version(content_sha256);
CREATE TABLE kb_chunk_meta (
 id VARCHAR(36) PRIMARY KEY COMMENT '切片ID（UUID）；引用必须关联该版本和源位置',
 document_version_id VARCHAR(36) NOT NULL COMMENT '所属不可变文档版本ID',
 chunk_no INT NOT NULL COMMENT '版本内切片顺序，从1开始',
 section_title VARCHAR(300) NOT NULL COMMENT '来源标题或章节；无标题为空字符串',
 start_line INT NOT NULL COMMENT '原始Markdown起始行号，从1开始',
 end_line INT NOT NULL COMMENT '原始Markdown结束行号，包含边界',
 text_content MEDIUMTEXT NOT NULL COMMENT '切片正文；作为不可信资料存储和显示，不执行内容',
 text_sha256 VARCHAR(64) NOT NULL COMMENT '该切片UTF-8正文SHA-256',
 created_at TIMESTAMP(6) NOT NULL COMMENT '切片落库时间（UTC）',
 UNIQUE(document_version_id,chunk_no),
 FOREIGN KEY(document_version_id) REFERENCES kb_document_version(id)
) COMMENT '版本化Markdown切片及真实源行位置；无虚构页码和向量ID';
CREATE TABLE kb_ingestion_task (
 id VARCHAR(36) PRIMARY KEY COMMENT '异步解析切片任务ID（UUID）',
 document_id VARCHAR(36) NOT NULL COMMENT '所属知识主题ID；每次读取再次授权',
 document_version_id VARCHAR(36) NOT NULL COMMENT '本任务处理的正文版本ID',
 status VARCHAR(24) NOT NULL COMMENT 'PENDING/PROCESSING/SUCCEEDED/FAILED/CANCELLED；删除后取消未完成任务',
 attempts INT NOT NULL DEFAULT 0 COMMENT '认领处理次数；过期租约最多恢复3次',
 claim_token VARCHAR(36) NULL COMMENT '本轮认领令牌；过期处理者不得覆盖新任务结果',
 lease_until TIMESTAMP(6) NULL COMMENT '解析切片租约到期时间（UTC）',
 error_code VARCHAR(80) NULL COMMENT '固定脱敏失败原因，不包含原始Markdown或凭据',
 created_at TIMESTAMP(6) NOT NULL COMMENT '任务创建时间（UTC）',
 completed_at TIMESTAMP(6) NULL COMMENT '成功、失败或取消完成时间（UTC）',
 FOREIGN KEY(document_id) REFERENCES kb_document(id),
 FOREIGN KEY(document_version_id) REFERENCES kb_document_version(id)
) COMMENT '可恢复知识库解析任务；切片写入与完成状态同事务';
CREATE INDEX ix_kb_task_pending ON kb_ingestion_task(status,lease_until,created_at);
