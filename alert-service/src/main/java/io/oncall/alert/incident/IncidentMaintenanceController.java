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
package io.oncall.alert.incident;

import io.oncall.alert.policy.MaintenanceSilences;
import io.oncall.alert.platform.RequestContext;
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
