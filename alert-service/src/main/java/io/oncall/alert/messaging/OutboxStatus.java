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

  public boolean canTransitionTo(OutboxStatus target) {
    return switch (this) {
      case NEW, PENDING -> target == PUBLISHING;
      case PUBLISHING ->
          target == PUBLISHING || target == PENDING || target == PUBLISHED || target == DLQ;
      case DLQ -> target == PENDING;
      case PUBLISHED -> false;
    };
  }

  public static OutboxStatus afterFailure(int failures, int maxAttempts) {
    return failures >= maxAttempts ? DLQ : PENDING;
  }
}
