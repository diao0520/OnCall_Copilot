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
