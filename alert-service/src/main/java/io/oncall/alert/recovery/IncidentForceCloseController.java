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
package io.oncall.alert.recovery;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/incidents/{incidentId}/force-close-requests")
public class IncidentForceCloseController {
  private final IncidentForceCloseService service;

  public IncidentForceCloseController(IncidentForceCloseService service) {
    this.service = service;
  }

  @GetMapping
  public Object list(@PathVariable String incidentId, Authentication auth, HttpServletRequest req) {
    return ok(service.list(incidentId, auth), req);
  }

  @PostMapping
  public Object request(
      @PathVariable String incidentId,
      @Valid @RequestBody IncidentForceCloseService.Request body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.request(incidentId, body, key, auth), req);
  }

  @PostMapping("/{id}/decisions")
  public Object decide(
      @PathVariable String incidentId,
      @PathVariable String id,
      @Valid @RequestBody IncidentForceCloseService.Decision body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.decide(incidentId, id, body, key, auth), req);
  }

  private Object ok(Object result, HttpServletRequest req) {
    return ApiResponse.of("OK", "已读取强制关闭审批状态", result, RequestContext.id(req));
  }
}
