/*
 * Copyright 2026 mumu
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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

  public boolean permitsTransition(NotificationStatus next) {
    return switch (this) {
      case PENDING -> next == CLAIMED || permitsPolicyTransition(next);
      case CLAIMED -> next == PENDING || next == SENT || next == DELIVERY_UNCERTAIN || next == DLQ;
      case DLQ -> next == PENDING;
      case SUPPRESSED -> permitsPolicyTransition(next);
      case SENT, DELIVERY_UNCERTAIN, CANCELLED -> false;
    };
  }

  public boolean permitsPolicyTransition(NotificationStatus next) {
    return switch (this) {
      case PENDING -> next == SUPPRESSED || next == CANCELLED;
      case SUPPRESSED -> next == SUPPRESSED || next == PENDING || next == CANCELLED;
      default -> false;
    };
  }
}
