package io.oncall.alert.notification;

import java.time.Instant;

public interface NotificationHoldSource {
  String activeHold(String incidentId, String kind, Instant now);
}
