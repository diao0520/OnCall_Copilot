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

import static io.oncall.alert.tickets.WorkOrderStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TicketStatusTest {
  private static final Map<Action, Map<WorkOrderStatus, WorkOrderStatus>> ORDER_TRANSITIONS =
      Map.of(
          Action.ASSIGN, Map.of(CREATED, ASSIGNED, ASSIGNED, ASSIGNED, IN_PROGRESS, IN_PROGRESS),
          Action.START, Map.of(ASSIGNED, IN_PROGRESS),
          Action.SUBMIT_FOR_VERIFICATION, Map.of(IN_PROGRESS, WAITING_VERIFY),
          Action.RETURN_TO_PROGRESS, Map.of(WAITING_VERIFY, IN_PROGRESS));

  private static final Map<RecoveryTransition, WorkOrderStatus> RECOVERY_SOURCES =
      Map.of(
          RecoveryTransition.RESOLVE, WAITING_VERIFY,
          RecoveryTransition.CLOSE, RESOLVED,
          RecoveryTransition.MANUAL_OVERRIDE, WAITING_VERIFY);

  private static final Map<RecoveryTransition, WorkOrderStatus> RECOVERY_TARGETS =
      Map.of(
          RecoveryTransition.RESOLVE, RESOLVED,
          RecoveryTransition.CLOSE, CLOSED,
          RecoveryTransition.MANUAL_OVERRIDE, CLOSED);

  private static final Map<ApprovalStatus.Decision, ApprovalStatus> APPROVAL_TARGETS =
      Map.of(
          ApprovalStatus.Decision.APPROVE, ApprovalStatus.APPROVED,
          ApprovalStatus.Decision.REJECT, ApprovalStatus.REJECTED,
          ApprovalStatus.Decision.CANCEL, ApprovalStatus.CANCELLED);

  @ParameterizedTest
  @EnumSource(Action.class)
  void enforcesEachWorkOrderActionAgainstEveryState(Action action) {
    for (var source : WorkOrderStatus.values())
      assertThat(action.next(source.name()))
          .as("%s from %s", action, source)
          .isEqualTo(ORDER_TRANSITIONS.get(action).get(source));
    assertThat(action.next(null)).isNull();
    assertThat(action.next("UNKNOWN")).isNull();
  }

  @ParameterizedTest
  @EnumSource(RecoveryTransition.class)
  void permitsRecoveryTransitionsOnlyFromTheirDesignatedSource(RecoveryTransition transition) {
    for (var source : WorkOrderStatus.values())
      assertThat(transition.allows(source.name()))
          .as("%s from %s", transition, source)
          .isEqualTo(source == RECOVERY_SOURCES.get(transition));
    assertThat(transition.to()).isEqualTo(RECOVERY_TARGETS.get(transition));
    assertThat(transition.allows(null)).isFalse();
    assertThat(transition.allows("UNKNOWN")).isFalse();
  }

  @ParameterizedTest
  @EnumSource(ApprovalStatus.Decision.class)
  void permitsEachDecisionOnlyWhilePending(ApprovalStatus.Decision decision) {
    for (var source : ApprovalStatus.values())
      assertThat(decision.next(source.name()))
          .as("%s from %s", decision, source)
          .isEqualTo(source == ApprovalStatus.PENDING ? APPROVAL_TARGETS.get(decision) : null);
    assertThat(decision.next(null)).isNull();
    assertThat(decision.next("UNKNOWN")).isNull();
  }
}
