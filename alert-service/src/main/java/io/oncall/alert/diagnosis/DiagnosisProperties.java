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
