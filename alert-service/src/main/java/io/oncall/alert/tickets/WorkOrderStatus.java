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

import java.util.Map;

public enum WorkOrderStatus {
  CREATED,
  ASSIGNED,
  IN_PROGRESS,
  WAITING_VERIFY,
  RESOLVED,
  CLOSED;

  boolean matches(String stored) {
    return name().equals(stored);
  }

  static boolean requiresRecoveryVerification(String requestedAction) {
    return RecoveryTransition.RESOLVE.name().equals(requestedAction)
        || RecoveryTransition.CLOSE.name().equals(requestedAction)
        || "MARK_RESOLVED".equals(requestedAction)
        || "MARK_CLOSED".equals(requestedAction);
  }

  public enum RecoveryTransition {
    RESOLVE(WAITING_VERIFY, RESOLVED),
    CLOSE(RESOLVED, CLOSED),
    MANUAL_OVERRIDE(WAITING_VERIFY, CLOSED);

    private final WorkOrderStatus from;
    private final WorkOrderStatus to;

    RecoveryTransition(WorkOrderStatus from, WorkOrderStatus to) {
      this.from = from;
      this.to = to;
    }

    public static RecoveryTransition verified(boolean close) {
      return close ? CLOSE : RESOLVE;
    }

    public boolean allows(String current) {
      return from.matches(current);
    }

    public WorkOrderStatus to() {
      return to;
    }

    WorkOrderStatus from() {
      return from;
    }
  }

  enum Action {
    ASSIGN("ASSIGN", Map.of(CREATED, ASSIGNED, ASSIGNED, ASSIGNED, IN_PROGRESS, IN_PROGRESS)),
    START("EXECUTE", Map.of(ASSIGNED, IN_PROGRESS)),
    SUBMIT_FOR_VERIFICATION("EXECUTE", Map.of(IN_PROGRESS, WAITING_VERIFY)),
    RETURN_TO_PROGRESS("EXECUTE", Map.of(WAITING_VERIFY, IN_PROGRESS));

    final String permission;
    private final Map<WorkOrderStatus, WorkOrderStatus> transitions;

    Action(String permission, Map<WorkOrderStatus, WorkOrderStatus> transitions) {
      this.permission = permission;
      this.transitions = transitions;
    }

    static Action parse(String value) {
      for (var action : values()) {
        if (action.name().equals(value)) return action;
      }
      return null;
    }

    WorkOrderStatus next(String current) {
      for (var entry : transitions.entrySet()) {
        if (entry.getKey().name().equals(current)) return entry.getValue();
      }
      return null;
    }
  }
}
