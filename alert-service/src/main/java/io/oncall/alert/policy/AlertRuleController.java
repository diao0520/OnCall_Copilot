/*
 * Copyright 2026 mumu
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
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
