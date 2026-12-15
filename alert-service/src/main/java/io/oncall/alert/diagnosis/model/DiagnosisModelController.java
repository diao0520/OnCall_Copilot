/*
 * Copyright 2026 mumu
 *
 * Licensed u

nder the Apache License, Version 2.0 (the "License");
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
