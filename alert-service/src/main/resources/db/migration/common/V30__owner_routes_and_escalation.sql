CREATE TABLE owner_route (
 id VARCHAR(100) PRIMARY KEY COMMENT 'Route identifier', service VARCHAR(120) NOT NULL COMMENT 'Service scope',
 environment VARCHAR(20) NOT NULL COMMENT 'Environment scope', owner_id VARCHAR(100) NOT NULL COMMENT 'Responsible user',
 owner_team VARCHAR(100) NOT NULL COMMENT 'Responsible team', enabled BOOLEAN NOT NULL COMMENT 'Route enabled',
 version BIGINT NOT NULL COMMENT 'Optimistic version', updated_by VARCHAR(100) NOT NULL COMMENT 'Authenticated editor',
 updated_at TIMESTAMP(6) NOT NULL COMMENT 'Last update UTC', UNIQUE(service,environment)
) COMMENT 'Default owner routes by service and environment';
ALTER TABLE incident ADD COLUMN owner_id VARCHAR(100) COMMENT 'Default responsible user snapshot';
ALTER TABLE incident ADD COLUMN owner_team VARCHAR(100) COMMENT 'Default responsible team snapshot';
ALTER TABLE incident ADD COLUMN severity_source VARCHAR(20) NOT NULL DEFAULT 'ALERT' COMMENT 'ALERT or MANUAL severity provenance';
CREATE TABLE owner_route_history (
 id VARCHAR(36) PRIMARY KEY COMMENT 'Immutable revision ID', route_id VARCHAR(100) NOT NULL COMMENT 'Route identifier', version BIGINT NOT NULL COMMENT 'Route revision',
 service VARCHAR(120) NOT NULL COMMENT 'Service snapshot', environment VARCHAR(20) NOT NULL COMMENT 'Environment snapshot',
 owner_id VARCHAR(100) NOT NULL COMMENT 'Owner snapshot', owner_team VARCHAR(100) NOT NULL COMMENT 'Team snapshot',
 enabled BOOLEAN NOT NULL COMMENT 'Enabled snapshot', actor_id VARCHAR(100) NOT NULL COMMENT 'Authenticated editor', created_at TIMESTAMP(6) NOT NULL COMMENT 'Revision timestamp UTC',
 UNIQUE(route_id,version)
) COMMENT 'Append only route audit snapshots';
