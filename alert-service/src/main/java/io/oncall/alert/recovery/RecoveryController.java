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
@RequestMapping("/api/v1")
public class RecoveryController {
  private final RecoveryService service;
  private final RecoveryClosureService closure;

  public RecoveryController(RecoveryService service, RecoveryClosureService closure) {
    this.service = service;
    this.closure = closure;
  }

  private Object ok(Object value, HttpServletRequest req) {
    return ApiResponse.of("OK", "恢复验证状态已读取", value, RequestContext.id(req));
  }

  @GetMapping("/recovery-rules")
  Object rules(
      @RequestParam String service,
      @RequestParam String environment,
      Authentication auth,
      HttpServletRequest req) {
    return ok(this.service.rules(service, environment, auth), req);
  }

  @PostMapping("/recovery-rules")
  Object save(
      @Valid @RequestBody RecoveryModels.RuleRequest body,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.saveRule(body, auth), req);
  }

  @PostMapping("/work-orders/{id}/recovery-checks")
  Object start(
      @PathVariable String id,
      @Valid @RequestBody RecoveryModels.Start body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.start(id, body, key, auth), req);
  }

  @GetMapping("/work-orders/{id}/recovery-checks")
  Object list(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.list(id, auth), req);
  }

  @GetMapping("/recovery-checks/{id}")
  Object get(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.get(id, auth), req);
  }

  @PostMapping("/work-orders/{id}/recovery-actions")
  Object order(
      @PathVariable String id,
      @Valid @RequestBody RecoveryModels.Action body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(closure.orderAction(id, body, key, auth), req);
  }

  @PostMapping("/incidents/{id}/recovery-actions")
  Object incident(
      @PathVariable String id,
      @Valid @RequestBody RecoveryModels.Action body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(closure.incidentAction(id, body, key, auth), req);
  }
}
