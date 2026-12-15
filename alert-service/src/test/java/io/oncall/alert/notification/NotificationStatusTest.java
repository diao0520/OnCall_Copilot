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
package io.oncall.alert.notification;

import io.oncall.alert.policy.NotificationStatus;
import static io.oncall.alert.policy.NotificationStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class NotificationStatusTest {
  private static final Map<NotificationStatus, Set<NotificationStatus>> TRANSITIONS =
      Map.of(
          PENDING, Set.of(CLAIMED, SUPPRESSED, CANCELLED),
          CLAIMED, Set.of(PENDING, SENT, DELIVERY_UNCERTAIN, DLQ),
          DLQ, Set.of(PENDING),
          SUPPRESSED, Set.of(PENDING, SUPPRESSED, CANCELLED));
  private static final Map<NotificationStatus, Set<NotificationStatus>> POLICY_TRANSITIONS =
      Map.of(
          PENDING,
          Set.of(SUPPRESSED, CANCELLED),
          SUPPRESSED,
          Set.of(PENDING, SUPPRESSED, CANCELLED));

  @ParameterizedTest
  @EnumSource(NotificationStatus.class)
  void validatesEveryTarget(NotificationStatus source) {
    for (var target : values()) {
      assertThat(source.permitsTransition(target))
          .as("%s -> %s", source, target)
          .isEqualTo(TRANSITIONS.getOrDefault(source, Set.of()).contains(target));
      assertThat(source.permitsPolicyTransition(target))
          .as("policy %s -> %s", source, target)
          .isEqualTo(POLICY_TRANSITIONS.getOrDefault(source, Set.of()).contains(target));
    }
    assertThat(source.permitsTransition(null)).isFalse();
    assertThat(source.permitsPolicyTransition(null)).isFalse();
  }

  @Test
  void retryableFailuresGoToDeadLetterQueueAtFifthAttempt() {
    assertThat(afterRetryableFailure(1)).isEqualTo(PENDING);
    assertThat(afterRetryableFailure(4)).isEqualTo(PENDING);
    assertThat(afterRetryableFailure(5)).isEqualTo(DLQ);
    assertThat(afterRetryableFailure(6)).isEqualTo(DLQ);
  }
}
