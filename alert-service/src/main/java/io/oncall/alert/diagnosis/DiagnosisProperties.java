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
package io.oncall.alert.diagnosis;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("oncall.diagnosis")
public record DiagnosisProperties(
    @DefaultValue("true") boolean workerEnabled, @Valid @DefaultValue Graph graph) {
  public record Graph(
      @DefaultValue("false") boolean adaptiveEnabled,
      @DefaultValue("8") @Min(1) @Max(8) int maxTools,
      @DefaultValue("3") @Min(1) @Max(3) int maxModels,
      @DefaultValue("8") @Min(1) @Max(8) int maxSteps,
      @DefaultValue("180") @Min(1) @Max(180) int deadlineSeconds) {
    public Graph {
      if (maxTools < 1
          || maxTools > 8
          || maxModels < 1
          || maxModels > 3
          || maxSteps < 1
          || maxSteps > 8
          || deadlineSeconds < 1
          || deadlineSeconds > 180)
        throw new IllegalArgumentException("Invalid diagnosis graph budget");
    }
  }

  public DiagnosisProperties {
    if (graph == null) graph = new Graph(false, 8, 3, 8, 180);
  }

  public static DiagnosisProperties defaults() {
    return new DiagnosisProperties(true, new Graph(false, 8, 3, 8, 180));
  }
}
