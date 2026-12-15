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
package io.oncall.alert.analytics.web;

import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.platform.RequestContext;
import io.oncall.alert.analytics.internal.AnalyticsRepository;
import io.oncall.common.ApiResponse;
import io.oncall.common.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/analytics")
public class CostController {
  private final AnalyticsRepository costs;
  private final ScopeAccess access;

  public CostController(AnalyticsRepository costs, ScopeAccess access) {
    this.costs = costs;
    this.access = access;
  }

  @GetMapping("/cost")
  Object totals(
      @RequestParam(defaultValue = "model") @Pattern(regexp = "model|session") String groupBy,
      @RequestParam(defaultValue = "7") @Min(1) @Max(31) int days,
      @RequestParam(defaultValue = "100") @Min(1) @Max(100) int limit,
      @RequestParam(required = false)
          @Pattern(regexp = "[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")
          String sessionId,
      Authentication authentication,
      HttpServletRequest request) {
    if (!access.admin(authentication)) throw new BusinessException(403, "FORBIDDEN", "仅管理员可查看模型成本");
    return ApiResponse.of(
        "OK",
        "查询成功",
        costs.totals(
            Instant.now().minus(days, ChronoUnit.DAYS),
            sessionId,
            "session".equals(groupBy),
            limit),
        RequestContext.id(request));
  }
}
