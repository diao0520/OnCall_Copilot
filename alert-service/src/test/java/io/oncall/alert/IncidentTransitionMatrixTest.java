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
package io.oncall.alert;

import static io.oncall.alert.incident.IncidentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.oncall.alert.incident.IncidentStatus;
import io.oncall.alert.incident.IncidentStatus.Transition;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class IncidentTransitionMatrixTest {
  record Rule(
      Transition action, IncidentStatus target, boolean manual, Set<IncidentStatus> sources) {}

  static Stream<Rule> rules() {
    return Stream.of(
        new Rule(Transition.ACKNOWLEDGE, ACKNOWLEDGED, true, Set.of(OPEN)),
        new Rule(Transition.START_INVESTIGATION, INVESTIGATING, true, Set.of(ACKNOWLEDGED)),
        new Rule(Transition.RELEASE_ACKNOWLEDGEMENT, OPEN, true, Set.of(ACKNOWLEDGED)),
        new Rule(Transition.MARK_MITIGATED, MITIGATED, true, Set.of(INVESTIGATING)),
        new Rule(Transition.RETURN_TO_INVESTIGATION, INVESTIGATING, true, Set.of(MITIGATED)),
        new Rule(Transition.REOPEN_ON_FIRING, INVESTIGATING, false, Set.of(RESOLVED)),
        new Rule(Transition.VERIFIED_RESOLVE, RESOLVED, false, Set.of(MITIGATED)),
        new Rule(Transition.VERIFIED_CLOSE, CLOSED, false, Set.of(RESOLVED)),
        new Rule(Transition.RECOVERY_OVERRIDE, CLOSED, false, Set.of(MITIGATED)),
        new Rule(
            Transition.FORCE_CLOSE,
            CLOSED,
            false,
            Set.of(OPEN, ACKNOWLEDGED, INVESTIGATING, MITIGATED, RESOLVED)));
  }

  @ParameterizedTest
  @MethodSource("rules")
  void onlyDeclaredSourcesCanTransition(Rule rule) {
    assertThat(rules().map(Rule::action)).containsExactlyInAnyOrder(Transition.values());
    assertThat(rule.action().target()).isEqualTo(rule.target());
    assertThat(rule.action().manual()).isEqualTo(rule.manual());
    assertThat(
            Arrays.stream(IncidentStatus.values())
                .filter(source -> rule.action().allows(source.name())))
        .containsExactlyInAnyOrderElementsOf(rule.sources());
    assertThat(rule.action().allows(null)).isFalse();
    assertThat(rule.action().allows("OTHER")).isFalse();
  }
}
