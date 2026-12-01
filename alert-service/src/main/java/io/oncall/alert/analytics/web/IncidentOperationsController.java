package io.oncall.alert.analytics.web;

import io.oncall.alert.IncidentRepository;
import io.oncall.alert.RequestContext;
import io.oncall.alert.analytics.internal.AnalyticsRepository;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class IncidentOperationsController {
  private final AnalyticsRepository queries;
  private final IncidentRepository incidents;

  public IncidentOperationsController(AnalyticsRepository queries, IncidentRepository incidents) {
    this.queries = queries;
    this.incidents = incidents;
  }

  @GetMapping("/operations/incidents")
  Object operations(
      @RequestParam(required = false) Instant from,
      @RequestParam(required = false) Instant to,
      @RequestParam(required = false) String service,
      @RequestParam(required = false) String environment,
      Authentication auth,
      HttpServletRequest request) {
    return ok(queries.operations(from, to, service, environment, auth), request);
  }

  @GetMapping("/incidents/{id}/trace")
  Object trace(
      @PathVariable String id,
      @RequestParam(defaultValue = "1") int page,
      Authentication auth,
      HttpServletRequest request) {
    incidents.get(id, auth);
    return ok(queries.trace(id, page), request);
  }

  private static Object ok(Object value, HttpServletRequest request) {
    return ApiResponse.of("OK", "运营记录已读取", value, RequestContext.id(request));
  }
}
