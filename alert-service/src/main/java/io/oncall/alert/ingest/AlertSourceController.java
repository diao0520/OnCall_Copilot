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
package io.oncall.alert.ingest;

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
public class AlertSourceController {
  private final AlertSourceManagement service;
  private final AlertIngestion ingestion;

  public AlertSourceController(AlertSourceManagement service, AlertIngestion ingestion) {
    this.service = service;
    this.ingestion = ingestion;
  }

  public record Preview(
      @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 40)
          String source,
      @jakarta.validation.constraints.NotNull @Valid io.oncall.alert.ingest.GenericAlert alert) {}

  @PostMapping("/rules/preview")
  Object preview(@Valid @RequestBody Preview body, Authentication auth, HttpServletRequest req) {
    service.requireAdmin(auth);
    return ok(ingestion.evaluateRules(body.source(), body.alert()), req);
  }

  @GetMapping("/sources")
  Object sources(Authentication auth, HttpServletRequest req) {
    return ok(service.sources(auth), req);
  }

  @PutMapping("/sources/{code}")
  Object source(
      @PathVariable String code,
      @Valid @RequestBody SourceRequest body,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.saveSource(code, body, auth), req);
  }

  private Object ok(Object data, HttpServletRequest req) {
    return ApiResponse.of("OK", "操作成功", data, RequestContext.id(req));
  }
}
