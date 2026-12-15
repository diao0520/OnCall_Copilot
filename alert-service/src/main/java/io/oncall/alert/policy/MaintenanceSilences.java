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
package io.oncall.alert.policy;

import io.oncall.alert.reliability.ReliabilityAudit;
import io.oncall.alert.security.ScopeAccess;
import io.oncall.common.BusinessException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MaintenanceSilences implements NotificationHoldSource {
  private static final Instant MIN_WINDOW_TIME = Instant.parse("1000-01-01T00:00:00Z");
  private static final Instant MAX_WINDOW_TIME = Instant.parse("9999-12-31T23:59:59.499999Z");

  public record Create(
      @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{1,120}") String service,
      @NotBlank @Pattern(regexp = "dev|test|staging|prod") String environment,
      @NotBlank @Size(max = 100) String cluster,
      @Size(max = 160) String alertName,
      @NotNull Instant startsAt,
      @NotNull Instant endsAt,
      @NotBlank @Size(max = 1500) String reason) {}

  public record Cancel(@NotNull @Positive Long expectedVersion, @Size(max = 1500) String reason) {}

  public record Silence(
      String id,
      String service,
      String environment,
      String cluster,
      String alertName,
      Instant startsAt,
      Instant endsAt,
      String reason,
      long version,
      String createdBy,
      Instant createdAt,
      String cancelledBy,
      Instant cancelledAt,
      String cancelReason) {}

  public record Active(String id, String reason, Instant endsAt) {}

  private final AlertRuleWrites storage;
  private final MaintenanceAudit reliabilityAudit;
  private final ScopeAccess scope;

  public MaintenanceSilences(
      AlertRuleWrites storage, ScopeAccess scope, MaintenanceAudit reliabilityAudit) {
    this.storage = storage;
    this.reliabilityAudit = reliabilityAudit;
    this.scope = scope;
  }

  public List<Silence> list(Authentication auth) {
    requireAdmin(auth);
    return storage.silences();
  }

  public List<Active> current(String incidentId) {
    return active(incidentId, databaseNow());
  }

  public List<Active> active(String incidentId, Instant now) {
    return storage.activeSilences(incidentId, now);
  }

  @Override
  public String activeHold(String incidentId, String kind, Instant now) {
    var matches = active(incidentId, now);
    return matches.isEmpty() ? null : matches.getFirst().id();
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  public Silence create(Create command, Authentication auth) {
    requireAdmin(auth);
    lockPolicy();
    requireAdmin(auth);
    Instant now = databaseNow();
    Instant start = command.startsAt().truncatedTo(ChronoUnit.MICROS);
    Instant end = command.endsAt().truncatedTo(ChronoUnit.MICROS);
    if (start.isBefore(MIN_WINDOW_TIME)
        || end.isAfter(MAX_WINDOW_TIME)
        || !start.isBefore(end)
        || !now.isBefore(end)) {
      throw new BusinessException(400, "INVALID_MAINTENANCE_WINDOW", "维护静默时间区间无效");
    }
    String alertName = command.alertName();
    if (alertName != null && alertName.isBlank()) {
      throw new BusinessException(400, "INVALID_ALERT_NAME", "告警名称不得为空白");
    }
    String id = UUID.randomUUID().toString();
    String reason = command.reason().strip();
    storage.insertSilence(
        id,
        command.service().toLowerCase(Locale.ROOT),
        command.environment(),
        command.cluster(),
        alertName,
        start,
        end,
        reason,
        auth.getName(),
        now);
    audit(auth.getName(), "MAINTENANCE_SILENCE_CREATE", id, reason, now);
    return get(id);
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  public Silence cancel(String id, Cancel command, Authentication auth) {
    requireAdmin(auth);
    lockPolicy();
    requireAdmin(auth);
    Silence existing = get(id);
    if (existing.cancelledAt() != null) return existing;
    if (existing.version() != command.expectedVersion()) {
      throw new BusinessException(409, "VERSION_CONFLICT", "维护静默版本冲突");
    }
    Instant now = databaseNow();
    String reason = command.reason();
    reason = reason == null || reason.isBlank() ? "取消维护静默" : reason.strip();
    storage.cancelSilence(existing.id(), auth.getName(), reason, now);
    audit(auth.getName(), "MAINTENANCE_SILENCE_CANCEL", existing.id(), reason, now);
    return get(existing.id());
  }

  private void requireAdmin(Authentication auth) {
    if (!scope.admin(auth)) {
      throw new BusinessException(403, "ADMIN_REQUIRED", "需要管理员权限");
    }
  }

  private void lockPolicy() {
    storage.lockPolicy();
  }

  private Instant databaseNow() {
    return storage.databaseNow();
  }

  private Silence get(String id) {
    Silence row = storage.silence(id);
    if (row == null) {
      throw new BusinessException(404, "MAINTENANCE_SILENCE_NOT_FOUND", "维护静默不存在");
    }
    return row;
  }

  private void audit(String actor, String action, String id, String reason, Instant at) {
    reliabilityAudit.record(actor, action, id, reason, Timestamp.from(at));
  }
}
