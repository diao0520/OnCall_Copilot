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
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/incidents/{id}/relations")
public class IncidentRelationsController {
  private final IncidentRelations relations;

  public IncidentRelationsController(IncidentRelations relations) {
    this.relations = relations;
  }

  @GetMapping
  Object list(
      @PathVariable String id,
      @RequestParam(defaultValue = "false") boolean history,
      @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
      Authentication auth,
      HttpServletRequest request) {
    return ok(relations.list(id, history, page, size, auth), request);
  }

  @PostMapping
  Object create(
      @PathVariable String id,
      @Valid @RequestBody IncidentRelations.Create body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest request) {
    return ok(relations.create(id, body, key, auth), request);
  }

  @PostMapping("/{relationId}/unlink")
  Object unlink(
      @PathVariable String id,
      @PathVariable String relationId,
      @Valid @RequestBody IncidentRelations.Unlink body,
      Authentication auth,
      HttpServletRequest request) {
    return ok(relations.unlink(id, relationId, body, auth), request);
  }

  private <T> ApiResponse<T> ok(T result, HttpServletRequest request) {
    return ApiResponse.of("OK", "请求成功", result, RequestContext.id(request));
  }
}
