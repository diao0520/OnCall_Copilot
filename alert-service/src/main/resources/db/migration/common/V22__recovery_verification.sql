CREATE TABLE recovery_rule_version (
 rule_id VARCHAR(36) NOT NULL COMMENT '恢复规则稳定ID', version BIGINT NOT NULL COMMENT '不可变规则版本',
 name VARCHAR(200) NOT NULL COMMENT '人工登记规则名', service VARCHAR(120) NOT NULL COMMENT '授权服务', environment VARCHAR(20) NOT NULL COMMENT '授权环境',
 selector VARCHAR(40) NOT NULL COMMENT '固定指标选择器', unit VARCHAR(40) NOT NULL COMMENT '严格指标单位', comparator VARCHAR(8) NOT NULL COMMENT 'LTE或GTE',
 threshold DOUBLE NOT NULL COMMENT '人工配置有限数阈值', window_seconds INT NOT NULL COMMENT '连续观察窗口秒', sample_interval_seconds INT NOT NULL COMMENT '预期采样间隔秒',
 min_coverage DOUBLE NOT NULL COMMENT '最低完整覆盖率', max_sample_age_seconds INT NOT NULL COMMENT '最新样本最大年龄秒', valid_seconds INT NOT NULL COMMENT '通过结果有效秒',
 enabled BOOLEAN NOT NULL COMMENT '当前版本是否可用于验证', updated_by VARCHAR(100) NOT NULL COMMENT '登记人', updated_at TIMESTAMP(6) NOT NULL COMMENT '登记UTC',
 PRIMARY KEY(rule_id,version)
) COMMENT '版本化恢复规则不接受客户端伪造样本';
CREATE TABLE recovery_check (
 id VARCHAR(36) PRIMARY KEY COMMENT '恢复任务ID', work_order_id VARCHAR(36) NOT NULL COMMENT '关联工单', incident_id VARCHAR(36) NOT NULL COMMENT '关联事件',
 rule_id VARCHAR(36) NOT NULL COMMENT '冻结规则ID', rule_version BIGINT NOT NULL COMMENT '冻结规则版本', work_order_version BIGINT NOT NULL COMMENT '开始验证的工单版本',
 incident_firing_count BIGINT NOT NULL COMMENT '开始时关联FIRING计数用于作废旧PASS', service VARCHAR(120) NOT NULL COMMENT '冻结服务', environment VARCHAR(20) NOT NULL COMMENT '冻结环境', severity VARCHAR(20) NOT NULL COMMENT '冻结严重度',
 target_id VARCHAR(36) NULL COMMENT '登记监控目标ID', target_version BIGINT NULL COMMENT '登记监控目标版本',
 requested_by VARCHAR(100) NOT NULL COMMENT '请求人每次重新鉴权', status VARCHAR(24) NOT NULL COMMENT 'QUEUED RUNNING COMPLETED FAILED CANCELLED',
 result VARCHAR(12) NOT NULL COMMENT 'PASS FAIL UNKNOWN独立业务结论', error_code VARCHAR(80) NULL COMMENT '固定安全原因码',
 window_start TIMESTAMP(6) NOT NULL COMMENT '查询起点必须实际处置之后UTC', window_end TIMESTAMP(6) NOT NULL COMMENT '固定查询终点UTC',
 created_at TIMESTAMP(6) NOT NULL COMMENT '创建UTC', completed_at TIMESTAMP(6) NULL COMMENT '完成UTC', valid_until TIMESTAMP(6) NULL COMMENT '通过有效截止UTC',
 claim_token VARCHAR(36) NULL COMMENT '异步工作令牌', lease_until TIMESTAMP(6) NULL COMMENT '崩溃租约截止UTC', result_hash VARCHAR(64) NULL COMMENT '安全数字观测摘要',
 FOREIGN KEY(work_order_id) REFERENCES work_order(id), FOREIGN KEY(incident_id) REFERENCES incident(id),
 FOREIGN KEY(rule_id,rule_version) REFERENCES recovery_rule_version(rule_id,version)
) COMMENT '异步恢复验证及版本化输入快照';
CREATE TABLE recovery_observation (
 id VARCHAR(36) PRIMARY KEY COMMENT '恢复证据ID', check_id VARCHAR(36) NOT NULL COMMENT '验证任务ID', metric_name VARCHAR(40) NOT NULL COMMENT '固定指标名',
 metric_value DOUBLE NOT NULL COMMENT '安全有限数字观测', unit VARCHAR(40) NOT NULL COMMENT '指标单位', observed_at TIMESTAMP(6) NOT NULL COMMENT '观测UTC', origin VARCHAR(24) NOT NULL COMMENT 'REAL_REMOTE真实远程或显式其他来源',
 FOREIGN KEY(check_id) REFERENCES recovery_check(id)
) COMMENT '恢复验证独立数值证据账本不保存原始响应';
CREATE INDEX ix_recovery_queue ON recovery_check(status,created_at);
ALTER TABLE work_order ADD COLUMN recovery_check_id VARCHAR(36) NULL COMMENT '实际采用的PASS验证ID';
ALTER TABLE work_order ADD COLUMN resolved_at TIMESTAMP(6) NULL COMMENT '人工确认实际恢复UTC';
ALTER TABLE work_order ADD COLUMN closed_at TIMESTAMP(6) NULL COMMENT '关闭UTC不因复发改写';
ALTER TABLE work_order ADD COLUMN customer_impact VARCHAR(1500) NULL COMMENT '人工确认客户影响';
ALTER TABLE incident ADD COLUMN resolved_at TIMESTAMP(6) NULL COMMENT '人工确认实际恢复UTC';
ALTER TABLE incident ADD COLUMN closed_at TIMESTAMP(6) NULL COMMENT '关闭UTC不因复发改写';
ALTER TABLE incident ADD COLUMN customer_impact VARCHAR(1500) NULL COMMENT '人工确认客户影响';

ALTER TABLE incident ADD COLUMN recurrence_of VARCHAR(36) NULL COMMENT '复发关联旧事件ID保留旧结束时间';
ALTER TABLE incident ADD CONSTRAINT fk_incident_recurrence FOREIGN KEY(recurrence_of) REFERENCES incident(id);
