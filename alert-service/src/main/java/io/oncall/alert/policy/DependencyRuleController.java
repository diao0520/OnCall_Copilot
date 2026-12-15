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
