package io.oncall.alert.messaging;

public enum OutboxStatus {
  NEW,
  PENDING,
  PUBLISHING,
  PUBLISHED,
  DLQ;

  public boolean matches(String stored) {
    return name().equals(stored);
  }

  public static OutboxStatus afterFailure(int failures, int maxAttempts) {
    return failures >= maxAttempts ? DLQ : PENDING;
  }
}
