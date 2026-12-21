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
package io.oncall.alert.analytics.internal;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("oncall.analytics.cost")
public record CostPricing(
    @Size(max = 200) String model,
    @Pattern(regexp = "LOCAL|EXTERNAL|") String provider,
    @Pattern(regexp = "[A-Z]{3}|") String currency,
    @DecimalMin("0") @Digits(integer = 10, fraction = 8) BigDecimal inputPerMillion,
    @DecimalMin("0") @Digits(integer = 10, fraction = 8) BigDecimal outputPerMillion) {

  public CostPricing {
    if (currency != null && !currency.isBlank()) Currency.getInstance(currency);
  }

  BigDecimal estimate(String measuredModel, String measuredProvider, Long input, Long output) {
    if (!measuredModel.equals(model)
        || !measuredProvider.equals(provider)
        || currency == null
        || currency.isBlank()
        || inputPerMillion == null
        || outputPerMillion == null
        || input == null
        || output == null) return null;
    return inputPerMillion
        .multiply(BigDecimal.valueOf(input))
        .add(outputPerMillion.multiply(BigDecimal.valueOf(output)))
        .movePointLeft(6)
        .setScale(12, RoundingMode.HALF_UP);
  }
}
