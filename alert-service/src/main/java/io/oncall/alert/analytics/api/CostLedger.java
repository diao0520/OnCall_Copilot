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
package io.oncall.alert.analytics.api;

import java.math.BigDecimal;

public interface CostLedger {
  void record(
      String sessionId,
      String model,
      String provider,
      Long inputTokens,
      Long outputTokens,
      BigDecimal actualAmount,
      String actualCurrency);
}
