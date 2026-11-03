package io.oncall.alert;

import io.oncall.common.ApiResponse;
import io.oncall.common.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class ReliabilityController {
  private final JdbcTemplate jdbc;
  private final ScopeAccess access;
  private final io.oncall.alert.notification.NotificationTasks notifications;
  private final ReliabilityActions actions;

  public ReliabilityController(
      JdbcTemplate jdbc,
      ScopeAccess access,
      io.oncall.alert.notification.NotificationTasks notifications,
      ReliabilityActions actions) {
    this.jdbc = jdbc;
    this.access = access;
    this.notifications = notifications;
    this.actions = actions;
  }

  public record Outbox(
      String id,
      String eventId,
      String status,
      int attempts,
      Instant nextAttemptAt,
      Instant createdAt,
      Instant publishedAt,
      String lastError) {}

  @GetMapping("/outbox")
  Object outbox(Authentication auth, HttpServletRequest request) {
    if (!access.admin(auth)) throw new BusinessException(403, "FORBIDDEN", "仅管理员可查看可靠性记录");
    var data =
        jdbc.query(
            "SELECT id,event_id,status,attempts,next_attempt_at,created_at,published_at,last_error FROM outbox_event ORDER BY created_at DESC,id LIMIT 100",
            (r, n) ->
                new Outbox(
                    r.getString("id"),
                    r.getString("event_id"),
                    r.getString("status"),
                    r.getInt("attempts"),
                    r.getTimestamp("next_attempt_at").toInstant(),
                    r.getTimestamp("created_at").toInstant(),
                    r.getTimestamp("published_at") == null
                        ? null
                        : r.getTimestamp("published_at").toInstant(),
                    r.getString("last_error")));
    return ApiResponse.of("OK", "查询成功", data, RequestContext.id(request));
  }

  public record ReplayRequest(
      @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 1500)
          String reason) {}

  public record Quarantine(
      String id,
      String consumerGroup,
      String reason,
      String messageKey,
      int payloadSize,
      Instant createdAt) {}

  @GetMapping("/dlq")
  Object dlq(Authentication auth, HttpServletRequest request) {
    requireAdmin(auth);
    var rows =
        jdbc.query(
            "SELECT * FROM mq_quarantine ORDER BY created_at DESC LIMIT 100",
            (r, n) ->
                new Quarantine(
                    r.getString("id"),
                    r.getString("consumer_group"),
                    r.getString("reason"),
                    r.getString("message_key"),
                    r.getInt("payload_size"),
                    r.getTimestamp("created_at").toInstant()));
    return ApiResponse.of("OK", "查询成功", rows, RequestContext.id(request));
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
