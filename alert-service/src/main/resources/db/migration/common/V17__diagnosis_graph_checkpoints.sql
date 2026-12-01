CREATE TABLE diagnosis_graph_checkpoint (
 session_id VARCHAR(36) PRIMARY KEY COMMENT '诊断会话及检查点主键',
 graph_version VARCHAR(80) NOT NULL COMMENT '持久编排协议版本',
 node VARCHAR(40) NOT NULL COMMENT '最近开始或完成的公开节点',
 status VARCHAR(24) NOT NULL COMMENT 'READY RUNNING或诊断终态',
 fencing_token BIGINT NOT NULL COMMENT '领取时递增的栅栏版本防迟到覆盖',
 claim_token VARCHAR(36) NOT NULL COMMENT '当前领取令牌不对外展示',
 tool_reserved INT NOT NULL COMMENT '已预占工具调用额度含未知结果不退还',
 model_reserved INT NOT NULL COMMENT '已预占模型请求额度不等于成功数',
 step_count INT NOT NULL COMMENT '已预占安全计划批次数',
 max_tools INT NOT NULL COMMENT '会话冻结的工具额度上限',
 max_models INT NOT NULL COMMENT '会话冻结的模型请求上限',
 max_steps INT NOT NULL COMMENT '会话冻结的计划批次上限',
 deadline_at TIMESTAMP(6) NOT NULL COMMENT '会话执行绝对期限UTC恢复不重置',
 version BIGINT NOT NULL COMMENT '检查点更新版本',
 updated_at TIMESTAMP(6) NOT NULL COMMENT '最近检查点更新时间UTC',
 result_json LONGTEXT NULL COMMENT '已校验模型输出供恢复使用读取须重新鉴权',
 FOREIGN KEY(session_id) REFERENCES diagnosis_session(id) ON DELETE CASCADE
) COMMENT '只读诊断固定流水线的持久检查点与硬预算';
CREATE TABLE diagnosis_graph_step (
 id VARCHAR(36) PRIMARY KEY COMMENT '节点执行尝试ID',
 session_id VARCHAR(36) NOT NULL COMMENT '所属诊断会话',
 node VARCHAR(40) NOT NULL COMMENT '公开安全节点名称',
 attempt INT NOT NULL COMMENT '该节点尝试序号',
 status VARCHAR(24) NOT NULL COMMENT 'RUNNING COMPLETED FAILED INTERRUPTED CANCELLED',
 fencing_token BIGINT NOT NULL COMMENT '开始执行时领取栅栏版本',
 started_at TIMESTAMP(6) NOT NULL COMMENT '节点开始UTC',
 completed_at TIMESTAMP(6) NULL COMMENT '节点完成或中断UTC',
 error_code VARCHAR(80) NULL COMMENT '固定安全错误码不保存原始异常',
 UNIQUE(session_id,node,attempt),
 FOREIGN KEY(session_id) REFERENCES diagnosis_session(id) ON DELETE CASCADE
) COMMENT '诊断节点尝试账本保留中断和失败不重复外呼';
CREATE INDEX ix_diagnosis_graph_steps ON diagnosis_graph_step(session_id,started_at);
ALTER TABLE diagnosis_dispatch_lock ADD COLUMN claim_token VARCHAR(36) NULL COMMENT '队列领取令牌防旧worker释放新租约';
