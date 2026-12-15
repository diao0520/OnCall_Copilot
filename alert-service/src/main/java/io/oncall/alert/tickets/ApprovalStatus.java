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
package io.oncall.alert.tickets;

public enum ApprovalStatus {
  PENDING,
  APPROVED,
  REJECTED,
  CANCELLED,
  EXPIRED;

  boolean matches(String stored) {
    return name().equals(stored);
  }

  enum Execution {
    NOT_STARTED,
    FAILED,
    SUCCEEDED;

    boolean matches(String stored) {
      return name().equals(stored);
    }
  }

  enum Decision {
    APPROVE(APPROVED),
    REJECT(REJECTED),
    CANCEL(CANCELLED);

    private final ApprovalStatus status;

    Decision(ApprovalStatus status) {
      this.status = status;
    }

    ApprovalStatus target() {
      return status;
    }

    ApprovalStatus next(String source) {
      return PENDING.matches(source) ? status : null;
    }

    static Decision parse(String value) {
      for (var decision : values()) {
        if (decision.name().equals(value)) return decision;
      }
      return null;
    }
  }
}
