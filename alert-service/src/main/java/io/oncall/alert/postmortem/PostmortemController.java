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
package io.oncall.alert.postmortem;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class PostmortemController {
  private final PostmortemService service;

  public PostmortemController(PostmortemService service) {
    this.service = service;
  }

  private Object ok(Object data, HttpServletRequest req) {
    return ApiResponse.of("OK", "复盘状态已读取或更新", data, RequestContext.id(req));
  }

  @PostMapping("/incidents/{id}/postmortems")
  public Object create(
      @PathVariable String id,
      @Valid @RequestBody PostmortemModels.Create body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.create(id, body, key, auth), req);
  }

  @GetMapping("/incidents/{id}/postmortems")
  public Object list(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.list(id, auth), req);
  }

  @GetMapping("/postmortems/{id}")
  public Object get(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.get(id, auth), req);
  }

  @GetMapping("/postmortems/{id}/revisions")
  public Object revisions(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.revisions(id, auth), req);
  }

  @PutMapping("/postmortems/{id}")
  public Object edit(
      @PathVariable String id,
      @Valid @RequestBody PostmortemModels.Edit body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.edit(id, body, key, auth), req);
  }

  @PostMapping("/postmortems/{id}/actions")
  public Object act(
      @PathVariable String id,
      @Valid @RequestBody PostmortemModels.Action body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.act(id, body, key, auth), req);
  }
}
