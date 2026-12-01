package io.oncall.alert.incident;

import io.oncall.alert.IncidentRepository;
import io.oncall.alert.RequestContext;
import io.oncall.alert.notification.MaintenanceSilences;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class IncidentMaintenanceController {
  private final IncidentRepository incidents;
  private final MaintenanceSilences silences;

  public IncidentMaintenanceController(IncidentRepository incidents, MaintenanceSilences silences) {
    this.incidents = incidents;
    this.silences = silences;
  }

  @GetMapping("/api/v1/incidents/{id}/maintenance-silences")
  ApiResponse<List<MaintenanceSilences.Active>> active(
      @PathVariable String id, Authentication auth, HttpServletRequest request) {
    var incident = incidents.get(id, auth);
    return ApiResponse.of(
        "OK", "成功", silences.current(incident.incidentId()), RequestContext.id(request));
  }
}
