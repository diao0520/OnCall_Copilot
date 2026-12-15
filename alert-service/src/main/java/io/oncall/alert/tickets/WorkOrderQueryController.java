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
package io.oncall.alert.tickets;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/work-orders")
public class WorkOrderQueryController {
  private final WorkOrderQueries queries;

  public WorkOrderQueryController(WorkOrderQueries queries) {
    this.queries = queries;
  }

  @GetMapping("/queue")
  Object queue(
      @RequestParam(defaultValue = "1") @Min(1) @Max(10000) int page,
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
      @RequestParam(required = false) @Size(max = 24) String status,
      @RequestParam(defaultValue = "false") boolean mine,
      @RequestParam(required = false) @Size(max = 120) String service,
      @RequestParam(required = false) @Size(max = 20) String environment,
      Authentication auth,
      HttpServletRequest request) {
    return ApiResponse.of(
        "OK",
        "工单列表已读取",
        queries.queue(page, size, status, mine, service, environment, auth),
        RequestContext.id(request));
  }
}
