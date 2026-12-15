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
