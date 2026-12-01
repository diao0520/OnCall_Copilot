package io.oncall.alert.policy;

import java.sql.Timestamp;

/** Records a maintenance policy change within its current transaction. */
public interface MaintenanceAudit {
  void record(String actor, String action, String target, String reason, Timestamp occurredAt);
}
