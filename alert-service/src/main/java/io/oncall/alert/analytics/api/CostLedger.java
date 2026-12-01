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
