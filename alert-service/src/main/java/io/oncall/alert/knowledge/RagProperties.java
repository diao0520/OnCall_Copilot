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
package io.oncall.alert.knowledge;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("oncall.rag")
public record RagProperties(
    @DefaultValue("5") @Min(1) @Max(20) int topK, @DefaultValue("60") @Min(1) @Max(1000) int rrfK) {
  public RagProperties {
    if (topK < 1 || topK > 20 || rrfK < 1 || rrfK > 1000)
      throw new IllegalArgumentException("Invalid RAG top-k or rrf-k");
  }
}
