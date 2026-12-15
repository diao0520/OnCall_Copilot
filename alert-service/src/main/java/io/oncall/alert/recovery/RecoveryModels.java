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

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class RecoveryModels {
  private RecoveryModels() {}

  public record RuleRequest(
      String ruleId,
      @PositiveOrZero Long expectedVersion,
      @NotBlank @Size(max = 200) String name,
      @NotBlank String service,
      @NotBlank String environment,
      @NotBlank String selector,
      @NotBlank String unit,
      @Pattern(regexp = "LTE|GTE") String comparator,
      @NotNull Double threshold,
      @Min(30) @Max(1800) int windowSeconds,
      @Min(5) @Max(300) int sampleIntervalSeconds,
      @DecimalMin("0.8") @DecimalMax("1.0") double minCoverage,
      @Min(5) @Max(3600) int maxSampleAgeSeconds,
      @Min(30) @Max(3600) int validSeconds,
      boolean enabled) {}

  public record Rule(
      String ruleId,
      long version,
      String name,
      String service,
      String environment,
      String selector,
      String unit,
      String comparator,
      double threshold,
      int windowSeconds,
      int sampleIntervalSeconds,
      double minCoverage,
      int maxSampleAgeSeconds,
      int validSeconds,
      boolean enabled,
      Instant updatedAt) {}

  public record Start(
      @NotBlank String ruleId, @NotNull @PositiveOrZero Long expectedWorkOrderVersion) {}

  public record Action(
      @NotBlank @Pattern(regexp = "RESOLVE|CLOSE") String action,
      @NotNull @PositiveOrZero Long expectedVersion,
      @NotBlank String checkId,
      @NotBlank @Size(max = 1500) String reason,
      @NotBlank @Size(max = 1500) String customerImpact,
      @NotNull Instant resolvedAt) {}

  public record Sample(
      String evidenceId,
      String name,
      double value,
      String unit,
      Instant observedAt,
      String origin) {}

  public record Check(
      String checkId,
      String workOrderId,
      String incidentId,
      String ruleId,
      long ruleVersion,
      String status,
      String result,
      String errorCode,
      Instant windowStart,
      Instant windowEnd,
      Instant createdAt,
      Instant completedAt,
      Instant validUntil,
      List<Sample> observations,
      boolean current) {}

  public record Evaluation(String result, String code, List<Sample> samples) {}
}
