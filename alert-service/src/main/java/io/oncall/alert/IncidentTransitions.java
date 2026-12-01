package io.oncall.alert;

import io.oncall.alert.incident.IncidentStatus;
import io.oncall.common.BusinessException;
import jakarta.validation.constraints.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IncidentTransitions {
  public record Request(
      @NotBlank @Size(max = 40) String action,
      @NotNull @PositiveOrZero Long expectedVersion,
      @NotBlank @Size(max = 1500) String reason) {}

  private enum Action {
    ACKNOWLEDGE(IncidentStatus.OPEN, IncidentStatus.ACKNOWLEDGED),
    START_INVESTIGATION(IncidentStatus.ACKNOWLEDGED, IncidentStatus.INVESTIGATING),
    MARK_MITIGATED(IncidentStatus.INVESTIGATING, IncidentStatus.MITIGATED),
    RETURN_TO_INVESTIGATION(IncidentStatus.MITIGATED, IncidentStatus.INVESTIGATING);

    final IncidentStatus from;
    final IncidentStatus to;

    Action(IncidentStatus from, IncidentStatus to) {
      this.from = from;
      this.to = to;
    }
  }

  private final IncidentRepository repository;

  public IncidentTransitions(IncidentRepository repository) {
    this.repository = repository;
  }

  @Transactional
  public IncidentView apply(String id, Request request, Authentication auth) {
    var before = repository.get(id, auth);
    if (before.version() != request.expectedVersion())
      throw conflict(before, "INCIDENT_VERSION_CONFLICT", "事件已更新，请刷新后操作");
    var action = parseAction(request.action(), before);
    if (action == Action.START_INVESTIGATION && before.assigneeId() == null)
      throw conflict(before, "ASSIGNEE_REQUIRED", "请先指派事件");
    if (!action.from.name().equals(before.status()))
      throw conflict(before, "TRANSITION_NOT_ALLOWED", "当前状态不允许此操作");
    String target = action.to.name();
    boolean ack = action.to == IncidentStatus.ACKNOWLEDGED;
    int updated =
        repository.writeTransition(
            id,
            action.to,
            ack ? auth.getName() : before.assigneeId(),
            ack ? Timestamp.from(Instant.now()) : null,
            request.expectedVersion());
    if (updated != 1)
      throw conflict(
          repository.getForUpdate(id, auth), "INCIDENT_VERSION_CONFLICT", "事件已更新，请刷新后操作");
    repository.timeline(
        id,
        "STATUS_CHANGED",
        before.status() + " → " + target + "；" + request.reason().trim(),
        auth.getName());
    return repository.get(id, auth);
  }

  private Action parseAction(String value, IncidentView current) {
    try {
      if (value != null) return Action.valueOf(value);
    } catch (IllegalArgumentException ignored) {
      // Unknown API action.
    }
    throw conflict(current, "TRANSITION_NOT_ALLOWED", "该动作不可用，恢复关闭需要验证流程");
  }

  public record ConflictDetails(
      String currentStatus, long currentVersion, List<String> allowedActions) {}

  private BusinessException conflict(IncidentView current, String code, String message) {
    var actions =
        Arrays.stream(Action.values())
            .filter(action -> action.from.name().equals(current.status()))
            .filter(action -> action != Action.START_INVESTIGATION || current.assigneeId() != null)
            .map(Enum::name)
            .toList();
    return new BusinessException(
        409, code, message, new ConflictDetails(current.status(), current.version(), actions));
  }
}
