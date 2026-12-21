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
