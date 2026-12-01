package io.oncall.alert.tools;

/** Records a tool target change within the caller's transaction. */
public interface ToolTargetAudit {
  void recordUsingDatabaseClock(String actor, String action, String target, String reason);
}
