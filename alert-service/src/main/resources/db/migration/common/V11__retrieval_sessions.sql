CREATE TABLE IF NOT EXISTS kb_retrieval_session (
 id VARCHAR(36) PRIMARY KEY COMMENT '检索会话ID；用于将返回引用绑定到本次真实检索',
 user_id VARCHAR(100) NOT NULL COMMENT '发起检索的认证账号；历史引用读取限本人',
 query_sha256 VARCHAR(64) NOT NULL COMMENT '问题UTF-8 SHA-256；不保存原始检索问题',
 requested_strategy VARCHAR(24) NOT NULL COMMENT '请求策略：KEYWORD、DENSE或HYBRID',
 actual_strategy VARCHAR(32) NOT NULL COMMENT '实际策略：KEYWORD_V1、DENSE_V1或HYBRID_RRF_V1',
 embedding_status VARCHAR(32) NOT NULL COMMENT '本次向量路径状态，不代表模型诊断正确率',
 degraded BOOLEAN NOT NULL COMMENT '是否因配置、索引或外部故障降级',
 degraded_reason VARCHAR(80) NULL COMMENT '固定安全降级原因码，不含外部响应或密钥',
 created_at TIMESTAMP(6) NOT NULL COMMENT '检索会话创建时间（UTC）',
 expires_at TIMESTAMP(6) NOT NULL COMMENT '引用会话到期时间（UTC）；当前保留24小时'
) COMMENT '可追溯检索会话；读取时重新鉴权、有效期和当前发布版本校验';
CREATE TABLE IF NOT EXISTS kb_retrieval_hit (
 session_id VARCHAR(36) NOT NULL COMMENT '所属检索会话ID',
 rank_position INT NOT NULL COMMENT '本次返回排名，从1开始',
 document_id VARCHAR(36) NOT NULL COMMENT '引用所属知识主题ID；不保存正文副本',
 document_version_id VARCHAR(36) NOT NULL COMMENT '引用的不可变文档版本ID',
 chunk_id VARCHAR(36) NOT NULL COMMENT '实际命中的切片ID；读取时再核验当前可见性',
 score DOUBLE NOT NULL COMMENT '策略排序分值；RRF分值不是概率或置信度',
 keyword_rank INT NULL COMMENT '关键词路径的名次，未命中为空',
 dense_position INT NULL COMMENT '向量路径的名次，未命中为空',
 PRIMARY KEY(session_id,rank_position),
 FOREIGN KEY(session_id) REFERENCES kb_retrieval_session(id)
) COMMENT '检索引用绑定；历史文档删除或权限撤销后不通过会话泄露正文';
