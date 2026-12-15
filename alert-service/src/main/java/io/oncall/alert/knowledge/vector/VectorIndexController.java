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
