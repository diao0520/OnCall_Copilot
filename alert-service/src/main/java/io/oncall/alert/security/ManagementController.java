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


