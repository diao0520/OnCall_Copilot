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

import static org.assertj.core.api.Assertions.*;

import io.oncall.alert.recovery.RecoveryModels.*;
import io.oncall.alert.tools.ToolModels.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RecoveryEvaluatorTest {
  final RecoveryEvaluator evaluator = new RecoveryEvaluator();
  final Instant now = Instant.parse("2026-11-07T01:00:00Z");

  Rule rule(String comparator, double threshold) {
    return new Rule(
        "rule",
        0,
        "test",
        "order-service",
        "dev",
        "HEAP_USED_BYTES",
        "bytes",
        comparator,
        threshold,
        60,
        30,
        1.0,
        60,
        120,
        true,
        now);
  }

  List<Observation> samples(Instant end, String value) {
    return List.of(
        new Observation("HEAP_USED_BYTES", value, "bytes", end.minusSeconds(60), null),
        new Observation("HEAP_USED_BYTES", value, "bytes", end.minusSeconds(30), null),
        new Observation("HEAP_USED_BYTES", value, "bytes", end, null));
  }

  ToolOutcome outcome(List<Observation> samples) {
    return new ToolOutcome(
        "SUCCESS", "OK", "METRIC_OBSERVATION", "REAL_REMOTE", "Fixed authorized samples", samples);
  }

  Evaluation evaluate(List<Observation> values) {
    return evaluator.evaluate(rule("LTE", 100), now.minusSeconds(60), now, outcome(values), now);
  }

  @Test
  void continuousWindowAtExactThresholdPasses() {
    assertThat(evaluate(samples(now, "100")).result()).isEqualTo("PASS");
  }

  @Test
  void singleExcursionFailsEvenWhenOtherSamplesAreSafe() {
    var values = new ArrayList<>(samples(now, "1"));
    values.set(1, new Observation("HEAP_USED_BYTES", "101", "bytes", now.minusSeconds(30), null));
    assertThat(evaluate(values).result()).isEqualTo("FAIL");
  }

  @Test
  void lowerBoundComparatorIsNotReversed() {
    assertThat(
            evaluator
                .evaluate(
                    rule("GTE", 100), now.minusSeconds(60), now, outcome(samples(now, "99")), now)
                .result())
        .isEqualTo("FAIL");
  }

  @ParameterizedTest
  @ValueSource(strings = {"NaN", "Infinity", "-1", "not-a-number"})
  void invalidNumericValuesCannotPass(String value) {
    assertThat(evaluate(samples(now, value)).result()).isEqualTo("UNKNOWN");
  }

  @Test
  void duplicateTimestampsCannotInflateCoverage() {
    var values = new ArrayList<>(samples(now, "50"));
    values.add(values.getFirst());
    assertThat(evaluate(values).result()).isEqualTo("UNKNOWN");
  }

  @Test
  void missingMiddleSampleIsUnknown() {
    var values = new ArrayList<>(samples(now, "50"));
    values.remove(1);
    assertThat(evaluate(values).result()).isEqualTo("UNKNOWN");
  }

  @Test
  void staleEntireWindowIsUnknown() {
    Instant end = now.minusSeconds(1000);
    assertThat(
            evaluator
                .evaluate(
                    rule("LTE", 100), end.minusSeconds(60), end, outcome(samples(end, "50")), now)
                .result())
        .isEqualTo("UNKNOWN");
  }

  @Test
  void staleExcursionDoesNotClaimCurrentRecoveryFailure() {
    Instant end = now.minusSeconds(1000);
    assertThat(
            evaluator
                .evaluate(
                    rule("LTE", 100), end.minusSeconds(60), end, outcome(samples(end, "150")), now)
                .result())
        .isEqualTo("UNKNOWN");
  }

  @Test
  void invalidSourceDoesNotPersistSensitiveRawSummary() {
    var result =
        evaluator.evaluate(
            rule("LTE", 100),
            now.minusSeconds(60),
            now,
            new ToolOutcome(
                "FAILED",
                "TOOL_TIMEOUT",
                "METRIC_OBSERVATION",
                "REAL_REMOTE",
                "secret raw endpoint",
                List.of()),
            now);
    assertThat(result.result()).isEqualTo("UNKNOWN");
    assertThat(result.toString()).doesNotContain("secret raw endpoint");
  }

  @Test
  void validExcursionWinsOverMissingOtherSamples() {
    assertThat(
            evaluate(List.of(new Observation("HEAP_USED_BYTES", "150", "bytes", now, null)))
                .result())
        .isEqualTo("FAIL");
  }

  @Test
  void intervalPlusOneNanosecondCannotPassContinuousWindow() {
    var values =
        List.of(
            new Observation("HEAP_USED_BYTES", "50", "bytes", now.minusSeconds(60), null),
            new Observation(
                "HEAP_USED_BYTES", "50", "bytes", now.minusSeconds(30).plusNanos(1), null),
            new Observation("HEAP_USED_BYTES", "50", "bytes", now, null));
    assertThat(evaluate(values).result()).isEqualTo("UNKNOWN");
  }

  @Test
  void invalidErrorRatioCannotPassEvenWithCompleteWindow() {
    var r =
        new Rule(
            "business",
            1,
            "HTTP",
            "orders",
            "dev",
            "HTTP_ERROR_RATIO",
            "ratio",
            "LTE",
            1,
            60,
            5,
            1,
            60,
            120,
            true,
            now);
    var values =
        java.util.stream.IntStream.rangeClosed(0, 12)
            .mapToObj(
                i ->
                    new Observation(
                        "HTTP_ERROR_RATIO", "1.1", "ratio", now.minusSeconds(60 - i * 5), null))
            .toList();
    assertThat(evaluator.evaluate(r, now.minusSeconds(60), now, outcome(values), now).result())
        .isEqualTo("UNKNOWN");
  }

  @Test
  void fiveSecondBusinessWindowRequiresEverySample() {
    var r =
        new Rule(
            "business",
            1,
            "HTTP",
            "orders",
            "dev",
            "HTTP_ERROR_RATIO",
            "ratio",
            "LTE",
            .01,
            60,
            5,
            1,
            60,
            120,
            true,
            now);
    var values =
        java.util.stream.IntStream.rangeClosed(0, 12)
            .mapToObj(
                i ->
                    new Observation(
                        "HTTP_ERROR_RATIO", "0", "ratio", now.minusSeconds(60 - i * 5), null))
            .toList();
    assertThat(evaluator.evaluate(r, now.minusSeconds(60), now, outcome(values), now).result())
        .isEqualTo("PASS");
    assertThat(
            evaluator
                .evaluate(
                    r, now.minusSeconds(60), now, outcome(values.subList(1, values.size())), now)
                .result())
        .isEqualTo("UNKNOWN");
  }
}
