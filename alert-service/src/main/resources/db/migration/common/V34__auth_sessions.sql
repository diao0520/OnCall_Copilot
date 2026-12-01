ALTER TABLE managed_user ADD COLUMN failed_login_count INT NOT NULL DEFAULT 0 COMMENT '连续登录失败次数';
ALTER TABLE managed_user ADD COLUMN locked_until TIMESTAMP(6) NULL COMMENT '账号锁定截止时间';
CREATE TABLE auth_session (
 token_hash VARCHAR(64) PRIMARY KEY COMMENT '访问令牌的SHA256摘要，不保存原令牌',
 username VARCHAR(100) NOT NULL COMMENT '所属账号', user_version BIGINT NOT NULL COMMENT '签发时凭据及授权版本',
 created_at TIMESTAMP(6) NOT NULL COMMENT '令牌签发时间', expires_at TIMESTAMP(6) NOT NULL COMMENT '短期令牌到期时间',
 revoked BOOLEAN NOT NULL DEFAULT FALSE COMMENT '是否已退出或被撤销',
 CONSTRAINT fk_auth_session_user FOREIGN KEY(username) REFERENCES managed_user(username)
) COMMENT '人员短期访问会话';
CREATE INDEX ix_auth_session_user ON auth_session(username,expires_at);
CREATE TABLE auth_audit (
 id VARCHAR(36) PRIMARY KEY COMMENT '认证审计记录标识', username VARCHAR(100) NOT NULL COMMENT '登录账号或操作目标',
 actor_id VARCHAR(100) NOT NULL COMMENT '实际操作账号', event_type VARCHAR(40) NOT NULL COMMENT '认证事件类型',
 request_id VARCHAR(100) NOT NULL COMMENT '请求追踪标识', created_at TIMESTAMP(6) NOT NULL COMMENT '事件发生时间'
) COMMENT '不含密码和访问令牌的认证审计';
CREATE INDEX ix_auth_audit_user ON auth_audit(username,created_at);
