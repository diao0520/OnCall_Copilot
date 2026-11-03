package io.oncall.alert;

import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class IncidentController {
  private final IncidentRepository repository;
  private final IncidentTransitions transitions;
  private final JdbcTemplate jdbc;

  public IncidentController(
      IncidentRepository repository, IncidentTransitions transitions, JdbcTemplate jdbc) {
    this.repository = repository;
    this.transitions = transitions;
    this.jdbc = jdbc;
  }

  @GetMapping("/auth/me")
  Object me(Authentication auth, HttpServletRequest request) {
    return ok(
        Map.of(
            "username",
            auth.getName(),
            "roles",
            auth.getAuthorities().stream().map(a -> a.getAuthority()).toList()),
        request);
  }

  @GetMapping("/incidents")
  Object list(
      @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
      @RequestParam(required = false) @Size(max = 24) String status,
      @RequestParam(required = false) @Size(max = 20) String environment,
      @RequestParam(required = false) @Size(max = 120) String service,
      Authentication auth,
      HttpServletRequest req) {
    return ok(repository.list(page, size, status, environment, service, auth), req);
  }

  @GetMapping("/incidents/{id}")
  Object get(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(repository.get(id, auth), req);
  }

  public record Timeline(
      String id, String eventType, String summary, String actorId, Instant occurredAt) {}

  @GetMapping("/incidents/{id}/timeline")
  Object timeline(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    repository.get(id, auth);
    return ok(
        jdbc.query(
            "SELECT * FROM incident_timeline WHERE incident_id=? ORDER BY sequence_id LIMIT 500",
            (r, n) ->
                new Timeline(
                    r.getString("id"),
                    r.getString("event_type"),
                    r.getString("summary"),
                    r.getString("actor_id"),
                    r.getTimestamp("occurred_at").toInstant()),
            id),
        req);
  }

  public record Alert(
      String eventId,
      String sourceEventId,
      String status,
      String severity,
      String instance,
      Instant occurredAt) {}

  @GetMapping("/incidents/{id}/alerts")
  Object alerts(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    repository.get(id, auth);
    return ok(
        jdbc.query(
            "SELECT e.* FROM alert_event e JOIN incident_alert_rel rel ON rel.event_id=e.id WHERE rel.incident_id=? ORDER BY e.received_at,e.id LIMIT 500",
            (r, n) ->
                new Alert(
                    r.getString("id"),
                    r.getString("source_event_id"),
                    r.getString("status"),
                    r.getString("severity"),
                    r.getString("instance"),
                    r.getTimestamp("occurred_at").toInstant()),
            id),
        req);
  }

  @PostMapping(value = "/incidents/{id}/transitions", consumes = "application/json")
  Object transition(
      @PathVariable String id,
      @Valid @RequestBody IncidentTransitions.Request command,
      Authentication auth,
      HttpServletRequest req) {
    return ok(transitions.apply(id, command, auth), req);
  }

  private <T> ApiResponse<T> ok(T data, HttpServletRequest req) {
    return ApiResponse.of("OK", "操作成功", data, RequestContext.id(req));
  }
}
