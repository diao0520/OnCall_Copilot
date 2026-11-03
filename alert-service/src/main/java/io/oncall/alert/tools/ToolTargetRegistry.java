package io.oncall.alert.tools;

import io.oncall.alert.ScopeAccess;
import io.oncall.alert.tools.ToolModels.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ToolTargetRegistry {
  private final JdbcTemplate jdbc;
  private final ScopeAccess access;
  private final ToolGuard guard;

  public ToolTargetRegistry(JdbcTemplate jdbc, ScopeAccess access, ToolGuard guard) {
    this.jdbc = jdbc;
    this.access = access;
    this.guard = guard;
  }

  public List<ServiceTarget> list(Authentication auth) {
    admin(auth);
    return jdbc.query(
        "SELECT * FROM tool_target ORDER BY service,environment",
        (r, n) ->
            new ServiceTarget(
                r.getString("id"),
                r.getString("service"),
                r.getString("environment"),
                r.getString("display_name"),
                r.getBoolean("enabled"),
                r.getString("provider"),
                r.getString("metrics_url"),
                r.getString("traces_url"),
                r.getString("logs_url"),
                r.getString("health_url"),
                r.getString("external_service_name"),
                r.getString("log_label"),
                r.getLong("version")));
  }

  public ServiceTarget find(String service, String environment) {
    var rows =
        jdbc.query(
            "SELECT * FROM tool_target WHERE service=? AND environment=?",
            (r, n) ->
                new ServiceTarget(
                    r.getString("id"),
                    r.getString("service"),
                    r.getString("environment"),
                    r.getString("display_name"),
                    r.getBoolean("enabled"),
                    r.getString("provider"),
                    r.getString("metrics_url"),
                    r.getString("traces_url"),
                    r.getString("logs_url"),
                    r.getString("health_url"),
                    r.getString("external_service_name"),
                    r.getString("log_label"),
                    r.getLong("version")),
            service,
            environment);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  @Transactional
  public ServiceTarget save(TargetRequest request, Authentication auth) {
    admin(auth);
    if (request == null) throw ToolGuard.error(400, "TOOL_TARGET_INVALID");
    var proposed =
        new ServiceTarget(
            "",
            request.service(),
            request.environment(),
            request.displayName(),
            request.enabled(),
            request.provider(),
            optional(request.metricsUrl()),
            optional(request.tracesUrl()),
            optional(request.logsUrl()),
            optional(request.healthUrl()),
            optional(request.externalServiceName()),
            optional(request.logLabel()),
            0);
    guard.validateTarget(proposed);
    jdbc.queryForObject(
        "SELECT id FROM diagnosis_dispatch_lock WHERE id=1 FOR UPDATE", Integer.class);
    var current = find(request.service(), request.environment());
    String id = current == null ? UUID.randomUUID().toString() : current.id();
    if (current == null) {
      if (request.expectedVersion() != null && request.expectedVersion() != 0)
        throw ToolGuard.error(409, "TOOL_TARGET_VERSION_CONFLICT");
      jdbc.update(
          "INSERT INTO tool_target(id,service,environment,display_name,enabled,provider,metrics_url,traces_url,logs_url,health_url,external_service_name,log_label,version,updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,0,?,CURRENT_TIMESTAMP)",
          id,
          proposed.service(),
          proposed.environment(),
          proposed.displayName(),
          proposed.enabled(),
          proposed.provider(),
          proposed.metricsUrl(),
          proposed.tracesUrl(),
          proposed.logsUrl(),
          proposed.healthUrl(),
          proposed.externalServiceName(),
          proposed.logLabel(),
          auth.getName());
    } else {
      if (request.expectedVersion() == null || request.expectedVersion() != current.version())
        throw ToolGuard.error(409, "TOOL_TARGET_VERSION_CONFLICT");
      jdbc.update(
          "UPDATE tool_target SET display_name=?,enabled=?,provider=?,metrics_url=?,traces_url=?,logs_url=?,health_url=?,external_service_name=?,log_label=?,version=version+1,updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
          proposed.displayName(),
          proposed.enabled(),
          proposed.provider(),
          proposed.metricsUrl(),
          proposed.tracesUrl(),
          proposed.logsUrl(),
          proposed.healthUrl(),
          proposed.externalServiceName(),
          proposed.logLabel(),
          auth.getName(),
          id);
    }
    jdbc.update(
        "INSERT INTO reliability_audit(id,actor_id,action,target_id,reason,created_at) VALUES(?,?,?,?,?,CURRENT_TIMESTAMP)",
        UUID.randomUUID().toString(),
        auth.getName(),
        "TOOL_TARGET_UPDATED",
        id,
        "Registered read-only tool target configuration version");
    return find(request.service(), request.environment());
  }

  private void admin(Authentication auth) {
    if (!access.admin(auth)) throw ToolGuard.error(403, "TOOL_TARGET_ADMIN_REQUIRED");
  }

  private String optional(String text) {
    return text == null || text.isBlank() ? null : text;
  }
}
