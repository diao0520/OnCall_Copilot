CREATE TABLE llm_usage (
  id VARCHAR(36) PRIMARY KEY COMMENT '模型调用台账记录ID',
  session_id VARCHAR(36) NOT NULL COMMENT '关联诊断会话ID',
  model VARCHAR(200) NOT NULL COMMENT '完成调用返回的模型名称',
  provider VARCHAR(24) NOT NULL COMMENT '模型提供方LOCAL或EXTERNAL',
  input_tokens BIGINT NULL COMMENT '供应商报告的输入令牌数，缺失为空',
  output_tokens BIGINT NULL COMMENT '供应商报告的输出令牌数，缺失为空',
  cost_estimate DECIMAL(38,12) NULL COMMENT '按匹配的配置单价估算，缺失为空',
  estimate_currency VARCHAR(3) NULL COMMENT '估算币种',
  cost_actual DECIMAL(38,12) NULL COMMENT '供应商明确回执金额，无回执为空',
  actual_currency VARCHAR(3) NULL COMMENT '供应商回执币种',
  recorded_at TIMESTAMP(6) NOT NULL COMMENT '用量记录时间UTC',
  FOREIGN KEY(session_id) REFERENCES diagnosis_session(id)
) COMMENT '诊断模型用量和成本台账';
CREATE INDEX ix_llm_usage_time ON llm_usage(recorded_at);
CREATE INDEX ix_llm_usage_session ON llm_usage(session_id,recorded_at);
