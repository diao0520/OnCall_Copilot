package io.oncall.alert.policy;

public enum NotificationStatus {
  PENDING,
  CLAIMED,
  SENT,
  DELIVERY_UNCERTAIN,
  DLQ,
  SUPPRESSED,
  CANCELLED;

  public boolean matches(String stored) {
    return name().equals(stored);
  }

  public static NotificationStatus afterRetryableFailure(int attempts) {
    return attempts >= 5 ? DLQ : PENDING;
  }

  public boolean permitsPolicyTransition(NotificationStatus next) {
    return switch (this) {
      case PENDING -> next == SUPPRESSED || next == CANCELLED;
      case SUPPRESSED -> next == SUPPRESSED || next == PENDING || next == CANCELLED;
      default -> false;
    };
  }
}
