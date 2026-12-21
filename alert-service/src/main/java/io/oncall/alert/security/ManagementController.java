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
package io.oncall.alert.security;

import static io.oncall.alert.security.ManagementModels.*;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class ManagementController {
  private final ManagementService service;

  public ManagementController(ManagementService service) {
    this.service = service;
  }

  @GetMapping("/audits")
  Object audits(
      @RequestParam @jakarta.validation.constraints.Pattern(regexp = "USER|SOURCE|RULE")
          String kind,
      @RequestParam @jakarta.validation.constraints.Size(max = 100) String id,
      @RequestParam(defaultValue = "1")
          @jakarta.validation.constraints.Min(1)
          @jakarta.validation.constraints.Max(1000000)
          int page,
      @RequestParam(defaultValue = "20")
          @jakarta.validation.constraints.Min(1)
          @jakarta.validation.constraints.Max(100)
          int size,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.audits(kind, id, page, size, auth), req);
  }

  @GetMapping("/permissions")
  Object permissions(Authentication auth, HttpServletRequest req) {
    service.requireAdmin(auth);
    return ok(ActionPermissions.CATALOG, req);
  }

  @GetMapping("/users")
  Object users(Authentication auth, HttpServletRequest req) {
    return ok(service.users(auth), req);
  }

  @PutMapping("/users/{name}")
  Object user(
      @PathVariable String name,
      @Valid @RequestBody UserRequest body,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.saveUser(name, body, auth), req);
  }

  private Object ok(Object data, HttpServletRequest req) {
    return ApiResponse.of("OK", "操作成功", data, RequestContext.id(req));
  }
}


