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
