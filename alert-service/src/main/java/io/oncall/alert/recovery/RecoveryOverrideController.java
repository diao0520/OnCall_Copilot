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
@RequestMapping("/api/v1/work-orders/{orderId}/recovery-overrides")
public class RecoveryOverrideController {
  private final RecoveryOverrideService overrides;

  public RecoveryOverrideController(RecoveryOverrideService overrides) {
    this.overrides = overrides;
  }

  @GetMapping
  Object list(@PathVariable String orderId, Authentication auth, HttpServletRequest req) {
    return ok(overrides.list(orderId, auth), req);
  }

  @PostMapping
  Object request(
      @PathVariable String orderId,
      @Valid @RequestBody RecoveryOverrideService.Request body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(overrides.request(orderId, body, key, auth), req);
  }

  @PostMapping("/{id}/decisions")
  Object decide(
      @PathVariable String orderId,
      @PathVariable String id,
      @Valid @RequestBody RecoveryOverrideService.Decision body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(overrides.decide(orderId, id, body, key, auth), req);
  }

  private static Object ok(Object value, HttpServletRequest req) {
    return ApiResponse.of("OK", "例外关闭记录已读取", value, RequestContext.id(req));
  }
}
