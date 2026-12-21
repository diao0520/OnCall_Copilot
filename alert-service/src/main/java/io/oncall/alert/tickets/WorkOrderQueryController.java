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
