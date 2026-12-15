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
package io.oncall.alert.recovery;

public enum RecoveryCheckStatus {
  QUEUED,
  RUNNING,
  COMPLETED,
  FAILED;

  public boolean canTransitionTo(RecoveryCheckStatus target) {
    return switch (this) {
      case QUEUED -> target == RUNNING;
      case RUNNING -> target == COMPLETED || target == FAILED;
      case COMPLETED, FAILED -> false;
    };
  }

  String sourceFor(RecoveryCheckStatus target) {
    if (!canTransitionTo(target))
      throw new IllegalArgumentException("Illegal recovery check transition");
    return name();
  }
}
