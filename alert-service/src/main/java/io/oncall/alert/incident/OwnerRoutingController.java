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
