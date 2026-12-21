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
package io.oncall.alert.recovery;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/work-orders/{orderId}/recovery-overrides")
public class RecoveryOverrideController {
  private final RecoveryOverrideService overrides;

  public RecoveryOverrideController(RecoveryOverrideService overrides) {
    this.overrides = overrides;
  }

  @GetMapping
  Object list(@PathVariable String orderId, Authentication auth, HttpServletRequest req) {
    return ok(overrides.list(orderId, auth), req);
  }

  @PostMapping
  Object request(
      @PathVariable String orderId,
      @Valid @RequestBody RecoveryOverrideService.Request body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(overrides.request(orderId, body, key, auth), req);
  }

  @PostMapping("/{id}/decisions")
  Object decide(
      @PathVariable String orderId,
      @PathVariable String id,
      @Valid @RequestBody RecoveryOverrideService.Decision body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(overrides.decide(orderId, id, body, key, auth), req);
  }

  private static Object ok(Object value, HttpServletRequest req) {
    return ApiResponse.of("OK", "例外关闭记录已读取", value, RequestContext.id(req));
  }
}
