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
@RequestMapping("/api/v1/incidents/{id}/notes")
public class IncidentNotesController {
  private final IncidentNotes notes;

  public IncidentNotesController(IncidentNotes notes) {
    this.notes = notes;
  }

  @GetMapping
  public Object list(
      @PathVariable String id,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "20") int size,
      Authentication auth,
      HttpServletRequest req) {
    return ApiResponse.of("OK", "备注查询成功", notes.list(id, page, size, auth), RequestContext.id(req));
  }

  @PostMapping
  public Object create(
      @PathVariable String id,
      @Valid @RequestBody IncidentNotes.Request body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ApiResponse.of("OK", "备注已保存", notes.create(id, body, key, auth), RequestContext.id(req));
  }
}
