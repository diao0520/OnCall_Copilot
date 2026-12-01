package io.oncall.alert.notification;

import io.oncall.alert.policy.NotificationStatus;

/** Notification writes needed by the policy evaluator's current transaction. */
public interface NotificationPolicyTasks {
  boolean transition(
      String id, NotificationStatus expected, NotificationStatus next, String failureReason);
}
