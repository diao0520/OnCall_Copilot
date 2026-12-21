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
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class TicketController {
  private final TicketService service;

  public TicketController(TicketService service) {
    this.service = service;
  }

  private <T> ApiResponse<T> ok(T value, HttpServletRequest req) {
    return ApiResponse.of("OK", "人工审批与工单状态已更新", value, RequestContext.id(req));
  }

  @GetMapping("/ticket-capabilities")
  public Object capabilities(Authentication auth, HttpServletRequest req) {
    return ok(service.capabilities(auth), req);
  }

  @PostMapping("/approvals")
  public Object create(
      @Valid @RequestBody TicketModels.CreateApproval body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.create(body, key, auth), req);
  }

  @GetMapping("/approvals")
  public Object approvals(
      @RequestParam String incidentId, Authentication auth, HttpServletRequest req) {
    return ok(service.approvals(incidentId, auth), req);
  }

  @GetMapping("/incidents/{id}/approvals")
  public Object incidentApprovals(
      @PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.approvals(id, auth), req);
  }

  @GetMapping("/approvals/{id}")
  public Object approval(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.getApproval(id, auth), req);
  }

  @GetMapping("/approvals/{id}/executions")
  public Object executions(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.executions(id, auth), req);
  }

  @PostMapping("/approvals/{id}/decisions")
  public Object decide(
      @PathVariable String id,
      @Valid @RequestBody TicketModels.Decision body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.decide(id, body, key, auth), req);
  }

  @PostMapping("/work-orders")
  public Object execute(
      @Valid @RequestBody TicketModels.Execute body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.execute(body, key, auth), req);
  }

  @GetMapping("/work-orders")
  public Object orders(
      @RequestParam String incidentId, Authentication auth, HttpServletRequest req) {
    return ok(service.orders(incidentId, auth), req);
  }

  @GetMapping("/incidents/{id}/work-orders")
  public Object incidentOrders(
      @PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.orders(id, auth), req);
  }

  @GetMapping("/work-orders/{id}")
  public Object order(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.getOrder(id, auth), req);
  }

  @GetMapping("/work-orders/{id}/history")
  public Object history(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(service.history(id, auth), req);
  }

  @PostMapping("/work-orders/{id}/actions")
  public Object act(
      @PathVariable String id,
      @Valid @RequestBody TicketModels.Action body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.act(id, body, key, auth), req);
  }

  @GetMapping("/work-orders/{id}/dispositions")
  public Object dispositions(
      @PathVariable String id,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "20") int size,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.dispositions(id, page, size, auth), req);
  }
}
