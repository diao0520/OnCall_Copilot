package io.oncall.alert.notification;

public interface NotificationSender {
  enum Outcome {
    SENT,
    RETRYABLE_FAILURE,
    DELIVERY_UNCERTAIN
  }

  record Result(Outcome outcome, String code) {}

  Result send(String message);
}
