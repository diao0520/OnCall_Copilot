-- Preserve V1 checksum; repair phpStudy servers whose default engine is MyISAM.
-- All tables are converted before any missing foreign keys are added.
-- Foreign-key creation fails on orphan data; never delete data or disable FK checks.
ALTER TABLE alert_source ENGINE=InnoDB;
ALTER TABLE dispatcher_lock ENGINE=InnoDB;
ALTER TABLE webhook_nonce ENGINE=InnoDB;
ALTER TABLE alert_event ENGINE=InnoDB;
ALTER TABLE alert_delivery ENGINE=InnoDB;
ALTER TABLE outbox_event ENGINE=InnoDB;
ALTER TABLE processed_event ENGINE=InnoDB;
ALTER TABLE incident ENGINE=InnoDB;
ALTER TABLE active_incident_group ENGINE=InnoDB;
ALTER TABLE alert_signal ENGINE=InnoDB;
ALTER TABLE incident_alert_rel ENGINE=InnoDB;
ALTER TABLE incident_timeline ENGINE=InnoDB;
ALTER TABLE flyway_schema_history ENGINE=InnoDB;

SET @oncall_fk_sql = IF((SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='alert_delivery' AND COLUMN_NAME='event_id' AND REFERENCED_TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME='alert_event' AND REFERENCED_COLUMN_NAME='id') > 0, 'SELECT 1', 'ALTER TABLE alert_delivery ADD CONSTRAINT fk_delivery_event FOREIGN KEY (event_id) REFERENCES alert_event (id)');
PREPARE oncall_fk_statement FROM @oncall_fk_sql;
EXECUTE oncall_fk_statement;
DEALLOCATE PREPARE oncall_fk_statement;

SET @oncall_fk_sql = IF((SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='outbox_event' AND COLUMN_NAME='alert_event_id' AND REFERENCED_TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME='alert_event' AND REFERENCED_COLUMN_NAME='id') > 0, 'SELECT 1', 'ALTER TABLE outbox_event ADD CONSTRAINT fk_outbox_alert FOREIGN KEY (alert_event_id) REFERENCES alert_event (id)');
PREPARE oncall_fk_statement FROM @oncall_fk_sql;
EXECUTE oncall_fk_statement;
DEALLOCATE PREPARE oncall_fk_statement;

SET @oncall_fk_sql = IF((SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='active_incident_group' AND COLUMN_NAME='incident_id' AND REFERENCED_TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME='incident' AND REFERENCED_COLUMN_NAME='id') > 0, 'SELECT 1', 'ALTER TABLE active_incident_group ADD CONSTRAINT fk_active_incident FOREIGN KEY (incident_id) REFERENCES incident (id)');
PREPARE oncall_fk_statement FROM @oncall_fk_sql;
EXECUTE oncall_fk_statement;
DEALLOCATE PREPARE oncall_fk_statement;

SET @oncall_fk_sql = IF((SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='alert_signal' AND COLUMN_NAME='incident_id' AND REFERENCED_TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME='incident' AND REFERENCED_COLUMN_NAME='id') > 0, 'SELECT 1', 'ALTER TABLE alert_signal ADD CONSTRAINT fk_signal_incident FOREIGN KEY (incident_id) REFERENCES incident (id)');
PREPARE oncall_fk_statement FROM @oncall_fk_sql;
EXECUTE oncall_fk_statement;
DEALLOCATE PREPARE oncall_fk_statement;

SET @oncall_fk_sql = IF((SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='incident_alert_rel' AND COLUMN_NAME='incident_id' AND REFERENCED_TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME='incident' AND REFERENCED_COLUMN_NAME='id') > 0, 'SELECT 1', 'ALTER TABLE incident_alert_rel ADD CONSTRAINT fk_relation_incident FOREIGN KEY (incident_id) REFERENCES incident (id)');
PREPARE oncall_fk_statement FROM @oncall_fk_sql;
EXECUTE oncall_fk_statement;
DEALLOCATE PREPARE oncall_fk_statement;

SET @oncall_fk_sql = IF((SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='incident_alert_rel' AND COLUMN_NAME='event_id' AND REFERENCED_TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME='alert_event' AND REFERENCED_COLUMN_NAME='id') > 0, 'SELECT 1', 'ALTER TABLE incident_alert_rel ADD CONSTRAINT fk_relation_event FOREIGN KEY (event_id) REFERENCES alert_event (id)');
PREPARE oncall_fk_statement FROM @oncall_fk_sql;
EXECUTE oncall_fk_statement;
DEALLOCATE PREPARE oncall_fk_statement;

SET @oncall_fk_sql = IF((SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='incident_timeline' AND COLUMN_NAME='incident_id' AND REFERENCED_TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME='incident' AND REFERENCED_COLUMN_NAME='id') > 0, 'SELECT 1', 'ALTER TABLE incident_timeline ADD CONSTRAINT fk_timeline_incident FOREIGN KEY (incident_id) REFERENCES incident (id)');
PREPARE oncall_fk_statement FROM @oncall_fk_sql;
EXECUTE oncall_fk_statement;
DEALLOCATE PREPARE oncall_fk_statement;
