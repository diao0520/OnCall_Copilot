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
package io.oncall.alert.reliability;

import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.platform.RequestContext;
import io.oncall.alert.messaging.AlertOutbox;
import io.oncall.alert.tickets.TicketOutbox;
import io.oncall.common.ApiResponse;
import io.oncall.common.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class ReliabilityController {
  private final AlertOutbox messaging;
  private final ScopeAccess access;
  private final io.oncall.alert.notification.NotificationTasks notifications;
  private final ReliabilityActions actions;
  private final TicketOutbox ticketOutbox;

  public ReliabilityController(
      AlertOutbox messaging,
      ScopeAccess access,
      io.oncall.alert.notification.NotificationTasks notifications,
      ReliabilityActions actions,
      TicketOutbox ticketOutbox) {
    this.messaging = messaging;
    this.access = access;
    this.notifications = notifications;
    this.actions = actions;
    this.ticketOutbox = ticketOutbox;
  }

  @GetMapping("/outbox")
  Object outbox(Authentication auth, HttpServletRequest request) {
    if (!access.admin(auth)) throw new BusinessException(403, "FORBIDDEN", "仅管理员可查看可靠性记录");
    return ApiResponse.of("OK", "查询成功", messaging.recentOutbox(), RequestContext.id(request));
  }

  public record ReplayRequest(
      @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 1500)
          String reason) {}

  @GetMapping("/ticket-outbox")
  Object ticketOutbox(Authentication auth, HttpServletRequest request) {
    requireAdmin(auth);
    return ApiResponse.of("OK", "查询成功", ticketOutbox.recent(), RequestContext.id(request));
  }

  @PostMapping(value = "/ticket-outbox/{id}/replay", consumes = "application/json")
  Object replayTicketOutbox(
      @PathVariable String id,
      @jakarta.validation.Valid @RequestBody ReplayRequest body,
      Authentication auth,
      HttpServletRequest request) {
    requireAdmin(auth);
    actions.replayTicketOutbox(id, auth.getName(), body.reason());
    return ApiResponse.of("OK", "已安排重放", null, RequestContext.id(request));
  }

  @GetMapping("/dlq")
  Object dlq(Authentication auth, HttpServletRequest request) {
    requireAdmin(auth);
    return ApiResponse.of("OK", "查询成功", messaging.recentQuarantine(), RequestContext.id(request));
  }

  @GetMapping("/notifications")
  Object notifications(Authentication auth, HttpServletRequest request) {
    requireAdmin(auth);
    return ApiResponse.of("OK", "查询成功", notifications.queryTasks(), RequestContext.id(request));
  }

  @PostMapping(value = "/outbox/{id}/replay", consumes = "application/json")
  Object replay(
      @PathVariable String id,
      @jakarta.validation.Valid @RequestBody ReplayRequest body,
      Authentication auth,
      HttpServletRequest request) {
    requireAdmin(auth);
    actions.replayOutbox(id, auth.getName(), body.reason());
    return ApiResponse.of("OK", "已安排重放", null, RequestContext.id(request));
  }

  @PostMapping(value = "/notifications/{id}/retry", consumes = "application/json")
  Object retry(
      @PathVariable String id,
      @jakarta.validation.Valid @RequestBody ReplayRequest body,
      Authentication auth,
      HttpServletRequest request) {
    requireAdmin(auth);
    actions.retryNotification(id, auth.getName(), body.reason());
    return ApiResponse.of("OK", "已安排重试", null, RequestContext.id(request));
  }

  private void requireAdmin(Authentication auth) {
    if (!access.admin(auth)) throw new BusinessException(403, "FORBIDDEN", "仅管理员可操作可靠性记录");
  }
}
