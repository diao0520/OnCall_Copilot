CREATE TABLE aggregation_lock (
 lock_type VARCHAR(16) NOT NULL COMMENT '锁类别',
 lock_key VARCHAR(64) NOT NULL COMMENT '聚合组键或隔离消息哈希',
 PRIMARY KEY(lock_type,lock_key)
) COMMENT '消费事务的持久化互斥行';

CREATE TABLE aggregation_policy_scope (
 environment VARCHAR(20) NOT NULL COMMENT '环境',
 cluster_name VARCHAR(100) NOT NULL COMMENT '集群',
 PRIMARY KEY(environment,cluster_name)
) COMMENT '自动关联作用域的持久化互斥行';

CREATE INDEX ix_auto_relation_primary ON incident_auto_relation(primary_incident_id,dependent_incident_id);
