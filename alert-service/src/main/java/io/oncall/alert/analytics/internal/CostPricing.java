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
