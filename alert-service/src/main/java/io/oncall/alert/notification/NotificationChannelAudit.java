package io.oncall.alert.notification;

public interface NotificationChannelAudit {
  void recordUsingDatabaseClock(String actor, String action, String target, String reason);
}
