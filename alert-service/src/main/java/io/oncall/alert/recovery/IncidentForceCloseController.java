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
@RequestMapping("/api/v1/incidents/{incidentId}/force-close-requests")
public class IncidentForceCloseController {
  private final IncidentForceCloseService service;

  public IncidentForceCloseController(IncidentForceCloseService service) {
    this.service = service;
  }

  @GetMapping
  public Object list(@PathVariable String incidentId, Authentication auth, HttpServletRequest req) {
    return ok(service.list(incidentId, auth), req);
  }

  @PostMapping
  public Object request(
      @PathVariable String incidentId,
      @Valid @RequestBody IncidentForceCloseService.Request body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.request(incidentId, body, key, auth), req);
  }

  @PostMapping("/{id}/decisions")
  public Object decide(
      @PathVariable String incidentId,
      @PathVariable String id,
      @Valid @RequestBody IncidentForceCloseService.Decision body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.decide(incidentId, id, body, key, auth), req);
  }

  private Object ok(Object result, HttpServletRequest req) {
    return ApiResponse.of("OK", "已读取强制关闭审批状态", result, RequestContext.id(req));
  }
}
