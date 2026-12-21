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
package io.oncall.alert.policy;

import io.oncall.alert.security.ManagementModels;
import static io.oncall.alert.security.ManagementModels.*;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class AlertRuleController {
  private final AlertRules service;

  public AlertRuleController(AlertRules service) {
    this.service = service;
  }

  @GetMapping("/rules")
  Object rules(Authentication auth, HttpServletRequest req) {
    return ok(service.rules(auth), req);
  }

  @PutMapping("/rules/{id}")
  Object rule(
      @PathVariable String id,
      @Valid @RequestBody RuleRequest body,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.saveRule(id, body, auth), req);
  }

  private Object ok(Object data, HttpServletRequest req) {
    return ApiResponse.of("OK", "操作成功", data, RequestContext.id(req));
  }
}
