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
import io.oncall.common.BusinessException;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OwnerRouting {
  public record Route(
      String id,
      String service,
      String environment,
      String ownerId,
      String ownerTeam,
      boolean enabled,
      long version) {}

  public record SaveRoute(
      @NotBlank @Pattern(regexp = "[a-z0-9._-]{1,120}") String service,
      @NotBlank @Pattern(regexp = "dev|test|staging|prod") String environment,
      @NotBlank @Size(max = 100) String ownerId,
      @NotBlank @Size(max = 100) String ownerTeam,
      boolean enabled,
      @NotNull @PositiveOrZero Long expectedVersion) {}

  public record Escalate(
      @NotBlank @Pattern(regexp = "SEV1|SEV2|SEV3|SEV4") String severity,
      @NotBlank @Size(max = 1500) String reason,
      @NotNull @PositiveOrZero Long expectedVersion) {}

  public record Owner(String ownerId, String ownerTeam, String severitySource) {}

  private final ScopeAccess scope;
  private final IncidentRepository incidents;
  private final UserDetailsService users;
  private final io.oncall.alert.notification.NotificationTasks notifications;

  public OwnerRouting(
      ScopeAccess scope,
      IncidentRepository incidents,
      UserDetailsService users,
      io.oncall.alert.notification.NotificationTasks notifications) {
    this.scope = scope;
    this.incidents = incidents;
    this.users = users;
    this.notifications = notifications;
  }

  private void admin(Authentication auth) {
    if (!scope.admin(auth)) throw new BusinessException(403, "ADMIN_REQUIRED", "需要管理员权限");
  }

  public List<Route> routes(Authentication auth) {
    admin(auth);
    return incidents.ownerRoutes();
  }

  private boolean eligible(String owner, String service, String environment) {
    try {
      var user = users.loadUserByUsername(owner);
      if (!user.isEnabled()
          || !user.isAccountNonLocked()
          || !user.isAccountNonExpired()
          || !user.isCredentialsNonExpired()) return false;
      var authentication =
          new UsernamePasswordAuthenticationToken(user.getUsername(), null, user.getAuthorities());
      return scope.hasPermission(authentication, "incident:write")
          && scope.permits(authentication, service, environment);
    } catch (org.springframework.security.core.userdetails.UsernameNotFoundException e) {
      return false;
    }
  }

  @Transactional
  public Route save(String id, SaveRoute command, Authentication auth) {
    incidents.lockRouteManagement();
    admin(auth);
    if (!id.matches("[A-Za-z0-9._-]{1,100}"))
      throw new BusinessException(400, "INVALID_ROUTE_ID", "路由标识不合法");
    if (command.enabled() && !eligible(command.ownerId(), command.service(), command.environment()))
      throw new BusinessException(400, "OWNER_SCOPE_INVALID", "负责人不存在、已停用或没有目标服务权限");
    boolean exists = incidents.lockOwnerRoute(id);
    long version = command.expectedVersion();
    if (!exists) {
      if (version != 0) throw conflict();
      try {
        incidents.insertOwnerRoute(id, command, auth.getName());
      } catch (org.springframework.dao.DuplicateKeyException e) {
        throw conflict();
      }
    } else {
      int updated;
      try {
        updated = incidents.updateOwnerRoute(id, command, auth.getName(), version);
      } catch (org.springframework.dao.DuplicateKeyException e) {
        throw conflict();
      }
      if (updated != 1) throw conflict();
    }
    incidents.ownerRouteHistory(id, command, auth.getName(), version + 1);
    return new Route(
        id,
        command.service(),
        command.environment(),
        command.ownerId(),
        command.ownerTeam(),
        command.enabled(),
        version + 1);
  }

  public Owner owner(String id, Authentication auth) {
    incidents.get(id, auth);
    return incidents.ownerDetails(id);
  }

  public void routeNew(String id, String service, String environment) {
    var route = incidents.routeFor(service, environment);
    if (route == null) return;
    String owner = route.ownerId();
    if (!eligible(owner, service, environment)) {
      incidents.timeline(id, "OWNER_ROUTE_UNAVAILABLE", "路由负责人已失效，等待手动认领", "system");
      return;
    }
    incidents.assignOwner(id, owner, route.ownerTeam());
    incidents.timeline(
        id,
        "OWNER_ROUTED",
        "路由到 "
            + route.ownerTeam()
            + " / "
            + owner
            + "（路由 "
            + route.id()
            + " v"
            + route.version()
            + "）",
        "system");
  }

  @Transactional
  public IncidentView escalate(String id, Escalate command, Authentication auth) {
    var before = incidents.get(id, auth);
    if (before.version() != command.expectedVersion()) throw conflict();
    if (before.status().equals(IncidentStatus.CLOSED.name())
        || before.status().equals(IncidentStatus.RESOLVED.name()))
      throw new BusinessException(409, "ESCALATION_NOT_ALLOWED", "已恢复或关闭的事件不能升级");
    if (rank(command.severity()) >= rank(before.severity()))
      throw new BusinessException(409, "SEVERITY_NOT_HIGHER", "只能升级到更高严重级别");
    if (!incidents.escalateSeverity(id, command.severity(), command.expectedVersion()))
      throw conflict();
    incidents.timeline(
        id,
        "MANUAL_ESCALATION",
        before.severity() + " → " + command.severity() + "；" + command.reason().trim(),
        auth.getName());
    var owner = owner(id, auth);
    String message =
        "[OnCall 升级 "
            + command.severity()
            + "] "
            + before.title()
            + "\n事件："
            + id
            + "\n负责人："
            + Objects.toString(owner.ownerTeam(), "未分配")
            + " / "
            + Objects.toString(owner.ownerId(), "未分配")
            + "\n升级人："
            + auth.getName();
    notifications.enqueueEscalation(id, command.expectedVersion() + 1, message);
    return incidents.get(id, auth);
  }

  private int rank(String severity) {
    return switch (severity) {
      case "SEV1" -> 1;
      case "SEV2" -> 2;
      case "SEV3" -> 3;
      case "SEV4" -> 4;
      default -> 5;
    };
  }

  private BusinessException conflict() {
    return new BusinessException(409, "VERSION_CONFLICT", "数据已更新，请刷新后重试");
  }
}
