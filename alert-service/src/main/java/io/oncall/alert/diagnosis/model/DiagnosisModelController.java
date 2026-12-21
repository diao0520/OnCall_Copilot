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
package io.oncall.alert.diagnosis.model;

import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.platform.RequestContext;
import io.oncall.alert.*;
import io.oncall.common.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/diagnosis-model")
public class DiagnosisModelController {
  private final DiagnosisModelGateway gateway;
  private final ScopeAccess access;

  public DiagnosisModelController(DiagnosisModelGateway gateway, ScopeAccess access) {
    this.gateway = gateway;
    this.access = access;
  }

  @GetMapping
  public ApiResponse<DiagnosisModelGateway.Health> health(
      Authentication auth, HttpServletRequest request) {
    requireAdmin(auth);
    return ok(gateway.health(), request);
  }

  @PostMapping("/check")
  public ApiResponse<DiagnosisModelGateway.Health> check(
      Authentication auth, HttpServletRequest request) {
    requireAdmin(auth);
    return ok(gateway.check(), request);
  }

  private void requireAdmin(Authentication auth) {
    if (!access.admin(auth))
      throw new BusinessException(403, "DIAGNOSIS_MODEL_ADMIN_REQUIRED", "仅管理员可查看或检测模型状态");
  }

  private <T> ApiResponse<T> ok(T data, HttpServletRequest req) {
    return ApiResponse.of("OK", "操作成功", data, RequestContext.id(req));
  }
}
