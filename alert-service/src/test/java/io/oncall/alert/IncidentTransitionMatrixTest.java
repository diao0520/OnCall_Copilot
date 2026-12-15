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
