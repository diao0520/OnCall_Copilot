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

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("oncall.sse")
public record SseProperties(
    @DefaultValue("2") @Min(1) @Max(30) int heartbeatSeconds,
    @DefaultValue("0") @Min(0) int replayTtlSeconds) {
  public SseProperties {
    if (heartbeatSeconds < 1 || heartbeatSeconds > 30)
      throw new IllegalArgumentException("Invalid SSE heartbeat interval");
    if (replayTtlSeconds < 0)
      throw new IllegalArgumentException("Replay retention must be non-negative");
  }
}
