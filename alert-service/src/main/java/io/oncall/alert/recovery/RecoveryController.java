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
@RequestMapping("/api/v1")
public class RecoveryController {
  private final RecoveryService service;
  private final RecoveryClosureService closure;

  public RecoveryController(RecoveryService service, RecoveryClosureService closure) {
    this.service = service;
    this.closure = closure;
  }

  private Object ok(Object value, HttpServletRequest req) {
    return ApiResponse.of("OK", "恢复验证状态已读取", value, RequestContext.id(req));
  }

  @GetMapping("/recovery-rules")
  Object rules(
      @RequestParam String service,
      @RequestParam String environment,
      Authentication auth,
      HttpServletRequest req) {
    return ok(this.service.rules(service, environment, auth), req);
  }

  @PostMapping("/recovery-rules")
  Object save(
      @Valid @RequestBody RecoveryModels.RuleRequest body,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.saveRule(body, auth), req);
  }

  @PostMapping("/work-orders/{id}/recovery-checks")
  Object start(
      @PathVariable String id,
      @Valid @RequestBody RecoveryModels.Start body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.start(id, body, key, auth), req);
  }

  @GetMapping("/work-orders/{id}/recovery-checks")
  Object list(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.list(id, auth), req);
  }

  @GetMapping("/recovery-checks/{id}")
  Object get(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.get(id, auth), req);
  }

  @PostMapping("/work-orders/{id}/recovery-actions")
  Object order(
      @PathVariable String id,
      @Valid @RequestBody RecoveryModels.Action body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(closure.orderAction(id, body, key, auth), req);
  }

  @PostMapping("/incidents/{id}/recovery-actions")
  Object incident(
      @PathVariable String id,
      @Valid @RequestBody RecoveryModels.Action body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(closure.incidentAction(id, body, key, auth), req);
  }
}
