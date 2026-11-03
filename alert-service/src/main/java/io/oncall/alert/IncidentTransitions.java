package io.oncall.alert;

import io.oncall.common.BusinessException;
import jakarta.validation.constraints.*;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IncidentTransitions {
  public record Request(
      @NotBlank @Size(max = 40) String action,
      @NotNull @PositiveOrZero Long expectedVersion,
      @NotBlank @Size(max = 1500) String reason) {}

  private final JdbcTemplate jdbc;
  private final IncidentRepository repository;

  public IncidentTransitions(JdbcTemplate jdbc, IncidentRepository repository) {
    this.jdbc = jdbc;
    this.repository = repository;
  }

  @Transactional
  public IncidentView apply(String id, Request request, Authentication auth) {
    var before = repository.get(id, auth);
    if (before.version() != request.expectedVersion())
      throw conflict("INCIDENT_VERSION_CONFLICT", "事件已更新，请刷新后操作");
    String target =
        switch (request.action()) {
          case "ACKNOWLEDGE" -> require(before.status(), "OPEN", "ACKNOWLEDGED");
          case "START_INVESTIGATION" -> {
            if (before.assigneeId() == null) throw conflict("ASSIGNEE_REQUIRED", "请先认领事件");
            yield require(before.status(), "ACKNOWLEDGED", "INVESTIGATING");
          }
          case "MARK_MITIGATED" -> require(before.status(), "INVESTIGATING", "MITIGATED");
          case "RETURN_TO_INVESTIGATION" -> require(before.status(), "MITIGATED", "INVESTIGATING");
          default -> throw conflict("TRANSITION_NOT_ALLOWED", "该动作尚不可用；恢复与关闭需后续验证流程");
        };
    boolean ack = target.equals("ACKNOWLEDGED");
    int updated =
        jdbc.update(
            "UPDATE incident SET status=?,version=version+1,assignee_id=?,acknowledged_at=COALESCE(acknowledged_at,?) WHERE id=? AND version=?",
            target,
            ack ? auth.getName() : before.assigneeId(),
            ack ? Timestamp.from(Instant.now()) : null,
            id,
            request.expectedVersion());
    if (updated != 1) throw conflict("INCIDENT_VERSION_CONFLICT", "事件已更新，请刷新后操作");
    repository.timeline(
        id,
        "STATUS_CHANGED",
        before.status() + " → " + target + "；" + request.reason().trim(),
        auth.getName());
    return repository.get(id, auth);
  }

  private String require(String current, String required, String next) {
    if (!current.equals(required)) throw conflict("TRANSITION_NOT_ALLOWED", "当前状态不允许该操作");
    return next;
  }

  private BusinessException conflict(String code, String message) {
    return new BusinessException(409, code, message);
  }
}
