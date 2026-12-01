CREATE TABLE notification_policy_gate (
 id INT PRIMARY KEY COMMENT '通知策略串行判定锁'
) COMMENT '通知策略事务门闩';
INSERT INTO notification_policy_gate(id) VALUES(1);

CREATE TABLE dependency_rule (
 id VARCHAR(36) PRIMARY KEY COMMENT '依赖规则ID',
 version BIGINT NOT NULL COMMENT '配置版本',
 enabled BOOLEAN NOT NULL COMMENT '规则是否启用',
 primary_service VARCHAR(120) NOT NULL COMMENT '疑似主故障服务',
 primary_alert VARCHAR(160) NOT NULL COMMENT '疑似主告警名',
 dependent_service VARCHAR(120) NOT NULL COMMENT '衍生服务',
 dependent_alert VARCHAR(160) NOT NULL COMMENT '衍生告警名',
 environment VARCHAR(20) NOT NULL COMMENT '共同环境',
 cluster_name VARCHAR(100) NOT NULL COMMENT '共同集群',
 window_seconds INT NOT NULL COMMENT '最大事件时间差秒数',
 resource_label VARCHAR(100) COMMENT '可选的共享资源标签键',
 suppress_created BOOLEAN NOT NULL COMMENT '是否抑制事件创建通知'
) COMMENT '管理员配置的显式告警依赖规则';
CREATE INDEX ix_dependency_rule_scope ON dependency_rule(environment,cluster_name,enabled);

CREATE TABLE incident_auto_relation (
 relation_id VARCHAR(36) PRIMARY KEY COMMENT '关联事件记录ID',
 primary_incident_id VARCHAR(36) NOT NULL COMMENT '疑似主故障事件ID',
 dependent_incident_id VARCHAR(36) NOT NULL COMMENT '衍生事件ID',
 primary_event_id VARCHAR(36) NOT NULL COMMENT '匹配时主告警事件ID',
 dependent_event_id VARCHAR(36) NOT NULL COMMENT '匹配时衍生告警事件ID',
 primary_signal_key VARCHAR(64) NOT NULL COMMENT '主告警周期键',
 dependent_signal_key VARCHAR(64) NOT NULL COMMENT '衍生告警周期键',
 rule_id VARCHAR(36) NOT NULL COMMENT '命中规则ID',
 rule_version BIGINT NOT NULL COMMENT '命中规则版本',
 delta_millis BIGINT NOT NULL COMMENT '衍生与主告警事件时间差',
 match_json TEXT NOT NULL COMMENT '判定条件与匹配依据快照',
 FOREIGN KEY (relation_id) REFERENCES incident_relation(id),
 FOREIGN KEY (rule_id) REFERENCES dependency_rule(id)
) COMMENT '自动关联的方向及不可变匹配依据';
CREATE INDEX ix_auto_relation_dependent ON incident_auto_relation(dependent_incident_id,dependent_event_id);

CREATE TABLE notification_policy_audit (
 id VARCHAR(36) PRIMARY KEY COMMENT '策略状态变更ID',
 task_id VARCHAR(36) NOT NULL COMMENT '通知任务ID',
 previous_status VARCHAR(24) NOT NULL COMMENT '变更前任务状态',
 new_status VARCHAR(24) NOT NULL COMMENT '变更后任务状态',
 reason_code VARCHAR(60) NOT NULL COMMENT '策略判定原因',
 reason_ref VARCHAR(36) COMMENT '关联记录或维护静默ID',
 occurred_at TIMESTAMP(6) NOT NULL COMMENT '策略状态变更时间'
) COMMENT '通知抑制及恢复的状态审计';
CREATE INDEX ix_notification_policy_task ON notification_policy_audit(task_id,occurred_at);
