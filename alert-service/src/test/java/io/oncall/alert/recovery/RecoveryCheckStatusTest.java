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
package io.oncall.alert.recovery;

import static io.oncall.alert.recovery.RecoveryCheckStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class RecoveryCheckStatusTest {
  static Stream<Arguments> transitions() {
    return Arrays.stream(values())
        .flatMap(from -> Arrays.stream(values()).map(to -> Arguments.of(from, to)));
  }

  @ParameterizedTest
  @MethodSource("transitions")
  void onlyExplicitTransitionsAreAllowed(RecoveryCheckStatus from, RecoveryCheckStatus to) {
    assertThat(from.canTransitionTo(to))
        .isEqualTo(
            from == QUEUED && to == RUNNING
                || from == RUNNING && (to == COMPLETED || to == FAILED));
    assertThat(from.canTransitionTo(null)).isFalse();
  }
}
