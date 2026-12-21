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

import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class IncidentController {
  private final IncidentRepository repository;
  private final IncidentTransitions transitions;
  private final ScopeAccess scope;

  public IncidentController(
      IncidentRepository repository, IncidentTransitions transitions, ScopeAccess scope) {
    this.repository = repository;
    this.transitions = transitions;
    this.scope = scope;
  }

  @GetMapping("/auth/me")
  Object me(Authentication auth, HttpServletRequest request) {
    return ok(
        Map.of(
            "username",
            auth.getName(),
            "roles",
            auth.getAuthorities().stream().map(a -> a.getAuthority()).toList(),
            "permissions",
            scope.permissions(auth),
            "services",
            scope.services(auth),
            "environments",
            scope.environments(auth)),
        request);
  }

  @GetMapping("/incidents")
  Object list(
      @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
      @RequestParam(required = false) @Size(max = 24) String status,
      @RequestParam(required = false) @Size(max = 20) String environment,
      @RequestParam(required = false) @Size(max = 120) String service,
      Authentication auth,
      HttpServletRequest req) {
    return ok(repository.list(page, size, status, environment, service, auth), req);
  }

  @GetMapping("/incidents/{id}")
  Object get(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(repository.get(id, auth), req);
  }

  @GetMapping("/incidents/{id}/timeline")
  Object timeline(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(repository.timeline(id, auth), req);
  }

  @GetMapping("/incidents/{id}/alerts")
  Object alerts(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(repository.alerts(id, auth), req);
  }

  @PostMapping(value = "/incidents/{id}/transitions", consumes = "application/json")
  Object transition(
      @PathVariable String id,
      @Valid @RequestBody IncidentTransitions.Request command,
      Authentication auth,
      HttpServletRequest req) {
    return ok(transitions.apply(id, command, auth), req);
  }

  private <T> ApiResponse<T> ok(T data, HttpServletRequest req) {
    return ApiResponse.of("OK", "操作成功", data, RequestContext.id(req));
  }
}
