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
package io.oncall.alert.messaging;

import static io.oncall.alert.messaging.OutboxStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class OutboxStatusTest {
  private static final Map<OutboxStatus, Set<OutboxStatus>> EXPECTED =
      Map.of(
          NEW, Set.of(PUBLISHING),
          PENDING, Set.of(PUBLISHING),
          PUBLISHING, Set.of(PUBLISHING, PENDING, PUBLISHED, DLQ),
          PUBLISHED, Set.of(),
          DLQ, Set.of(PENDING));

  static Stream<Arguments> transitions() {
    return Arrays.stream(values())
        .flatMap(source -> Arrays.stream(values()).map(target -> Arguments.of(source, target)));
  }

  @ParameterizedTest
  @MethodSource("transitions")
  void validatesAllPersistedStatePairs(OutboxStatus source, OutboxStatus target) {
    assertThat(source.canTransitionTo(target)).isEqualTo(EXPECTED.get(source).contains(target));
  }

  @ParameterizedTest
  @CsvSource({"1,3,PENDING", "2,3,PENDING", "3,3,DLQ", "4,3,DLQ"})
  void failureLimitDeterminesWhetherToRetryOrDeadLetter(
      int failures, int maxAttempts, OutboxStatus expected) {
    assertThat(afterFailure(failures, maxAttempts)).isEqualTo(expected);
    assertThat(PUBLISHING.canTransitionTo(expected)).isTrue();
  }
}
