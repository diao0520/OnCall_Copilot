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
package io.oncall.alert.incident;

import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.incident.IncidentStatus;
import io.oncall.alert.incident.IncidentStatus.Transition;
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

  private final IncidentRepository repository;
  private final ScopeAccess access;

  public IncidentTransitions(IncidentRepository repository, ScopeAccess access) {
    this.repository = repository;
    this.access = access;
  }

  @Transactional
  public IncidentView apply(String id, Request request, Authentication auth) {
    boolean release = Transition.RELEASE_ACKNOWLEDGEMENT.name().equals(request.action());
    var before = release ? repository.getForUpdate(id, auth) : repository.get(id, auth);
    if (release && !canRelease(before, auth))
      throw new BusinessException(403, "ACTION_PERMISSION_DENIED", "仅事件负责人或管理员可以取消认领");
    if (before.version() != request.expectedVersion())
      throw conflict(before, auth, "INCIDENT_VERSION_CONFLICT", "事件已更新，请刷新后操作");
    var action = parseAction(request.action(), before, auth);
    if (action == Transition.START_INVESTIGATION && before.assigneeId() == null)
      throw conflict(before, auth, "ASSIGNEE_REQUIRED", "请先指派事件");
    if (!action.allows(before.status()))
      throw conflict(before, auth, "TRANSITION_NOT_ALLOWED", "当前状态不允许此操作");
    String target = action.target().name();
    boolean ack = action.target() == IncidentStatus.ACKNOWLEDGED;
    int updated =
        repository.writeTransition(
            before,
            action,
            release ? null : ack ? auth.getName() : before.assigneeId(),
            ack ? Timestamp.from(Instant.now()) : null,
            request.expectedVersion());
    if (updated != 1)
      throw conflict(
          repository.getForUpdate(id, auth), auth, "INCIDENT_VERSION_CONFLICT", "事件已更新，请刷新后操作");
    repository.timeline(
        id,
        release ? "ACK_RELEASED" : "STATUS_CHANGED",
        before.status() + " → " + target + "；" + request.reason().trim(),
        auth.getName());
    return repository.get(id, auth);
  }

  private Transition parseAction(String value, IncidentView current, Authentication auth) {
    try {
      if (value != null) {
        var action = Transition.valueOf(value);
        if (action.manual()) return action;
      }
    } catch (IllegalArgumentException ignored) {
      // Unknown API action.
    }
    throw conflict(current, auth, "TRANSITION_NOT_ALLOWED", "该动作不可用，恢复关闭需要验证流程");
  }

  public record ConflictDetails(
      String currentStatus, long currentVersion, List<String> allowedActions) {}

  private boolean canRelease(IncidentView current, Authentication auth) {
    return access.hasPermission(auth, "incident:write")
        && (access.admin(auth)
            || auth.getName().equals(repository.ownerDetails(current.incidentId()).ownerId()));
  }

  private BusinessException conflict(
      IncidentView current, Authentication auth, String code, String message) {
    var actions =
        Arrays.stream(Transition.values())
            .filter(Transition::manual)
            .filter(action -> action.allows(current.status()))
            .filter(
                action -> action != Transition.START_INVESTIGATION || current.assigneeId() != null)
            .filter(
                action -> action != Transition.RELEASE_ACKNOWLEDGEMENT || canRelease(current, auth))
            .map(Enum::name)
            .toList();
    return new BusinessException(
        409, code, message, new ConflictDetails(current.status(), current.version(), actions));
  }
}
