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
package io.oncall.alert.tools;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.ZoneId;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("oncall.tools")
public record ToolsProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("5000") @Min(5000) @Max(10000) int timeoutMs,
    @DefaultValue("") @Size(max = 2000) String allowedHosts,
    @DefaultValue("dev") @Pattern(regexp = "dev|test|staging|prod") String selfEnvironment,
    @DefaultValue("UTC") String skywalkingZone) {
  public ToolsProperties {
    if (timeoutMs < 5000 || timeoutMs > 10000)
      throw new IllegalArgumentException("Tool timeout must be 5 to 10 seconds");
    allowedHosts = allowedHosts == null ? "" : allowedHosts;
    if (allowedHosts.length() > 2000)
      throw new IllegalArgumentException("Tool allowed hosts are too long");
    if (selfEnvironment == null
        || !Set.of("dev", "test", "staging", "prod").contains(selfEnvironment))
      throw new IllegalArgumentException("Invalid tool self environment");
    if (skywalkingZone == null || skywalkingZone.isBlank())
      throw new IllegalArgumentException("SkyWalking zone is required");
    ZoneId.of(skywalkingZone);
  }

  public static ToolsProperties defaults() {
    return new ToolsProperties(false, 5000, "", "dev", "UTC");
  }
}
