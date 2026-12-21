/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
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
