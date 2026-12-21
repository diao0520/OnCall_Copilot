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
package io.oncall.alert.knowledge.vector;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/knowledge")
public class VectorIndexController {
  private final VectorIndexService service;

  public VectorIndexController(VectorIndexService service) {
    this.service = service;
  }

  @PostMapping(value = "/documents/{docId}/vector-index", consumes = "application/json")
  Object enqueue(
      @PathVariable String docId,
      @Valid @RequestBody VectorIndexService.Request request,
      Authentication auth,
      HttpServletRequest http) {
    return ResponseEntity.accepted()
        .body(
            ApiResponse.of(
                "OK",
                "向量索引任务已登记，远端完成前不可用于Dense检索",
                service.enqueue(docId, request, auth),
                RequestContext.id(http)));
  }

  @GetMapping("/vector-indexes/{id}")
  Object get(@PathVariable String id, Authentication auth, HttpServletRequest http) {
    return ApiResponse.of("OK", "查询成功", service.get(id, auth), RequestContext.id(http));
  }
}
