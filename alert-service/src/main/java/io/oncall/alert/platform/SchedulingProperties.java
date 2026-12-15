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
package io.oncall.alert.platform;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("oncall.scheduling")
public record SchedulingProperties(
    @DefaultValue("2") @Min(1) @Max(16) int deliveryThreads,
    @DefaultValue("2") @Min(1) @Max(16) int backgroundThreads) {
  public SchedulingProperties {
    if (deliveryThreads < 1
        || deliveryThreads > 16
        || backgroundThreads < 1
        || backgroundThreads > 16)
      throw new IllegalArgumentException("Invalid scheduler thread count");
  }

  public static SchedulingProperties defaults() {
    return new SchedulingProperties(2, 2);
  }
}
