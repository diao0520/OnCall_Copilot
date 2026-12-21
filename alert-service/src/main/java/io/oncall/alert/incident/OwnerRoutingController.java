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
package io.oncall.alert.incident;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class OwnerRoutingController {
  private final OwnerRouting routing;

  public OwnerRoutingController(OwnerRouting routing) {
    this.routing = routing;
  }

  @GetMapping("/admin/routes")
  Object routes(Authentication auth, HttpServletRequest req) {
    return ok(routing.routes(auth), req);
  }

  @PutMapping("/admin/routes/{id}")
  Object save(
      @PathVariable String id,
      @Valid @RequestBody OwnerRouting.SaveRoute command,
      Authentication auth,
      HttpServletRequest req) {
    return ok(routing.save(id, command, auth), req);
  }

  @GetMapping("/incidents/{id}/owner")
  Object owner(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(routing.owner(id, auth), req);
  }

  @PostMapping("/incidents/{id}/escalations")
  Object escalate(
      @PathVariable String id,
      @Valid @RequestBody OwnerRouting.Escalate command,
      Authentication auth,
      HttpServletRequest req) {
    return ok(routing.escalate(id, command, auth), req);
  }

  private Object ok(Object data, HttpServletRequest req) {
    return ApiResponse.of("OK", "操作成功", data, RequestContext.id(req));
  }
}
