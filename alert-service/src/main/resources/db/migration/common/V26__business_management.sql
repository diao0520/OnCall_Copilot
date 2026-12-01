CREATE TABLE managed_user (
 username VARCHAR(100) PRIMARY KEY COMMENT 'Business management configuration', display_name VARCHAR(200) NOT NULL COMMENT 'Business management configuration',
 password_hash VARCHAR(200) NOT NULL COMMENT 'Business management configuration', role_name VARCHAR(20) NOT NULL COMMENT 'Business management configuration',
 enabled BOOLEAN NOT NULL COMMENT 'Business management configuration', services_json LONGTEXT NOT NULL COMMENT 'Business management configuration', environments_json LONGTEXT NOT NULL COMMENT 'Business management configuration',
 version BIGINT NOT NULL DEFAULT 0 COMMENT 'Business management configuration', updated_by VARCHAR(100) NOT NULL COMMENT 'Business management configuration', updated_at TIMESTAMP(6) NOT NULL COMMENT 'Business management configuration'
) COMMENT 'Business management persistent state';
ALTER TABLE alert_source ADD COLUMN display_name VARCHAR(200) NOT NULL DEFAULT '' COMMENT 'Managed configuration field';
ALTER TABLE alert_source ADD COLUMN source_type VARCHAR(20) NOT NULL DEFAULT 'GENERIC' COMMENT 'Managed configuration field';
ALTER TABLE alert_source ADD COLUMN environment VARCHAR(20) NOT NULL DEFAULT 'prod' COMMENT 'Managed configuration field';
ALTER TABLE alert_source ADD COLUMN cluster_name VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'Managed configuration field';
ALTER TABLE alert_source ADD COLUMN namespace_name VARCHAR(100) NOT NULL DEFAULT '' COMMENT 'Managed configuration field';
ALTER TABLE alert_source ADD COLUMN version BIGINT NOT NULL DEFAULT 0 COMMENT 'Managed configuration field';
UPDATE alert_source SET display_name=code;
UPDATE alert_source SET source_type='SKYWALKING' WHERE code='skywalking-demo';
UPDATE alert_source SET environment='',cluster_name='',namespace_name='' WHERE code='skywalking-demo';
CREATE TABLE alert_rule (
 id VARCHAR(100) PRIMARY KEY COMMENT 'Business management configuration', name VARCHAR(200) NOT NULL COMMENT 'Business management configuration', enabled BOOLEAN NOT NULL COMMENT 'Business management configuration',
 priority INT NOT NULL COMMENT 'Business management configuration', stop_on_match BOOLEAN NOT NULL COMMENT 'Business management configuration', conditions_json LONGTEXT NOT NULL COMMENT 'Business management configuration',
 severity VARCHAR(8) NOT NULL COMMENT 'Business management configuration', version BIGINT NOT NULL DEFAULT 0 COMMENT 'Business management configuration',
 updated_by VARCHAR(100) NOT NULL COMMENT 'Business management configuration', updated_at TIMESTAMP(6) NOT NULL COMMENT 'Business management configuration'
) COMMENT 'Business management persistent state';
CREATE INDEX ix_alert_rule_priority ON alert_rule(enabled,priority,id);
ALTER TABLE alert_event ADD COLUMN rule_snapshot_json LONGTEXT NULL COMMENT 'Managed configuration field';
CREATE TABLE management_audit (
 id VARCHAR(36) PRIMARY KEY COMMENT 'Business management configuration', resource_type VARCHAR(40) NOT NULL COMMENT 'Business management configuration', resource_id VARCHAR(100) NOT NULL COMMENT 'Business management configuration',
 resource_version BIGINT NOT NULL COMMENT 'Business management configuration', actor_id VARCHAR(100) NOT NULL COMMENT 'Business management configuration', snapshot_json LONGTEXT NOT NULL COMMENT 'Business management configuration',
 created_at TIMESTAMP(6) NOT NULL COMMENT 'Business management configuration'
) COMMENT 'Business management persistent state';
