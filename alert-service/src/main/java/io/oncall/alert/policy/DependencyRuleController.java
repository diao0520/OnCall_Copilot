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

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/dependency-rules")
public class DependencyRuleController {
  private final DependencyRules rules;

  public DependencyRuleController(DependencyRules rules) {
    this.rules = rules;
  }

  @GetMapping
  ApiResponse<List<DependencyRules.Rule>> list(Authentication auth, HttpServletRequest request) {
    return ApiResponse.of("OK", "请求成功", rules.list(auth), RequestContext.id(request));
  }

  @PostMapping
  ApiResponse<DependencyRules.Rule> save(
      @Valid @RequestBody DependencyRules.Request body,
      Authentication auth,
      HttpServletRequest request) {
    return ApiResponse.of("OK", "请求成功", rules.save(body, auth), RequestContext.id(request));
  }
}
