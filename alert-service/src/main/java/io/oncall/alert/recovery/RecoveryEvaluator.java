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

import static io.oncall.alert.recovery.RecoveryModels.*;

import io.oncall.alert.tools.MetricCatalog;
import io.oncall.alert.tools.ToolModels.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class RecoveryEvaluator {
  public Evaluation evaluate(
      Rule rule, Instant from, Instant to, ToolOutcome outcome, Instant now) {
    if (outcome == null
        || outcome.observations().size() > 100
        || !"REAL_REMOTE".equals(outcome.origin())
        || !"SUCCESS".equals(outcome.status())
        || !"METRIC_OBSERVATION".equals(outcome.sourceType()))
      return new Evaluation("UNKNOWN", "RECOVERY_SOURCE_UNAVAILABLE", List.of());
    var sorted = new TreeMap<Instant, Sample>();
    boolean bad = false, fail = false;
    for (var item : outcome.observations()) {
      if (item == null
          || !rule.selector().equals(item.name())
          || !rule.unit().equals(item.unit())
          || item.observedAt() == null
          || item.observedAt().isBefore(from)
          || item.observedAt().isAfter(to)
          || item.observedAt().isAfter(now)) {
        bad = true;
        continue;
      }
      try {
        double value = Double.parseDouble(item.value());
        if (!MetricCatalog.validValue(rule.selector(), value)) {
          bad = true;
          continue;
        }
        if (sorted.containsKey(item.observedAt())) {
          bad = true;
          continue;
        }
        sorted.put(
            item.observedAt(),
            new Sample(
                UUID.randomUUID().toString(),
                rule.selector(),
                value,
                rule.unit(),
                item.observedAt(),
                outcome.origin()));
        if (rule.comparator().equals("LTE") ? value > rule.threshold() : value < rule.threshold())
          fail = true;
      } catch (RuntimeException e) {
        bad = true;
      }
    }
    var samples = List.copyOf(sorted.values());
    if (!samples.isEmpty()
        && Duration.between(samples.getLast().observedAt(), now)
                .compareTo(Duration.ofSeconds(rule.maxSampleAgeSeconds()))
            > 0) return new Evaluation("UNKNOWN", "RECOVERY_SAMPLES_STALE", samples);
    if (fail) return new Evaluation("FAIL", "RECOVERY_THRESHOLD_FAILED", samples);
    if (bad
        || samples.isEmpty()
        || Duration.between(from, to).compareTo(Duration.ofSeconds(rule.windowSeconds())) < 0)
      return new Evaluation("UNKNOWN", "RECOVERY_SAMPLES_INCOMPLETE", samples);
    long interval = rule.sampleIntervalSeconds();
    int expected = (int) (Duration.between(from, to).getSeconds() / interval) + 1;
    if (samples.size() < 2
        || samples.size() / (double) expected < rule.minCoverage()
        || Duration.between(from, samples.getFirst().observedAt())
                .compareTo(Duration.ofSeconds(interval))
            > 0
        || Duration.between(samples.getLast().observedAt(), to)
                .compareTo(Duration.ofSeconds(interval))
            > 0) return new Evaluation("UNKNOWN", "RECOVERY_SAMPLES_INCOMPLETE", samples);
    for (int i = 1; i < samples.size(); i++)
      if (Duration.between(samples.get(i - 1).observedAt(), samples.get(i).observedAt())
              .compareTo(Duration.ofSeconds(interval))
          > 0) return new Evaluation("UNKNOWN", "RECOVERY_SAMPLES_INCOMPLETE", samples);
    return new Evaluation("PASS", "RECOVERY_WINDOW_PASSED", samples);
  }
}
