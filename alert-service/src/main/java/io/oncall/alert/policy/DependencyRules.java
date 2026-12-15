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

import io.oncall.alert.security.ManagementAudit;
import io.oncall.alert.security.ScopeAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.common.BusinessException;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DependencyRules {
  public static final String CREATED = "INCIDENT_CREATED";

  public record Request(
      @Size(max = 36) String id,
      @PositiveOrZero Long expectedVersion,
      @NotNull Boolean enabled,
      @NotBlank @Pattern(regexp = "[a-z0-9._-]{1,120}") String primaryService,
      @NotBlank @Size(max = 160) String primaryAlert,
      @NotBlank @Pattern(regexp = "[a-z0-9._-]{1,120}") String dependentService,
      @NotBlank @Size(max = 160) String dependentAlert,
      @NotBlank @Pattern(regexp = "dev|test|staging|prod") String environment,
      @NotBlank @Size(max = 100) String cluster,
      @NotNull @Min(1) @Max(3600) Integer windowSeconds,
      @Pattern(regexp = "[A-Za-z0-9._/-]{1,100}") String resourceLabel,
      @NotNull @Size(max = 1) List<@NotNull @Pattern(regexp = CREATED) String> notificationKinds) {}

  public record Rule(
      String id,
      long version,
      boolean enabled,
      String primaryService,
      String primaryAlert,
      String dependentService,
      String dependentAlert,
      String environment,
      String cluster,
      int windowSeconds,
      String resourceLabel,
      List<String> notificationKinds) {}

  private final AlertRuleWrites repository;
  private final io.oncall.alert.security.ManagementAudit managementAudit;
  private final ScopeAccess scope;
  private final ObjectMapper mapper;

  public DependencyRules(
      AlertRuleWrites repository,
      ScopeAccess scope,
      ObjectMapper mapper,
      io.oncall.alert.security.ManagementAudit managementAudit) {
    this.repository = repository;
    this.managementAudit = managementAudit;
    this.scope = scope;
    this.mapper = mapper;
  }

  public void lock() {
    repository.lockPolicy();
  }

  public List<Rule> list(Authentication auth) {
    requireAdmin(auth);
    return repository.dependencyRules();
  }

  List<Rule> inScope(String environment, String cluster) {
    return repository.dependencyRules(environment, cluster).stream()
        .filter(rule -> rule.cluster().equals(cluster))
        .toList();
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  public Rule save(Request request, Authentication auth) {
    requireAdmin(auth);
    lock();
    requireAdmin(auth);
    if (request.primaryService().equals(request.dependentService())
        && request.primaryAlert().equals(request.dependentAlert()))
      throw new BusinessException(400, "DEPENDENCY_RULE_SELF", "主告警和衍生告警不能相同");
    String id = request.id() == null ? UUID.randomUUID().toString() : request.id();
    long version = 0;
    if (request.id() != null) {
      var current = repository.dependencyRule(id);
      if (current == null) throw new BusinessException(404, "DEPENDENCY_RULE_NOT_FOUND", "依赖规则不存在");
      if (!Objects.equals(current.version(), request.expectedVersion()))
        throw new BusinessException(409, "DEPENDENCY_RULE_VERSION_CONFLICT", "依赖规则已更新，请刷新");
      version = current.version() + 1;
    }
    var saved =
        new Rule(
            id,
            version,
            request.enabled(),
            request.primaryService(),
            request.primaryAlert(),
            request.dependentService(),
            request.dependentAlert(),
            request.environment(),
            request.cluster(),
            request.windowSeconds(),
            request.resourceLabel(),
            List.copyOf(request.notificationKinds()));
    repository.saveDependencyRule(saved, request.id() == null);
    managementAudit.record(
        "DEPENDENCY_RULE", id, version, auth.getName(), json(saved), Instant.now());
    return saved;
  }

  String json(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException("无法序列化通知策略", exception);
    }
  }

  private void requireAdmin(Authentication auth) {
    if (!scope.admin(auth))
      throw new BusinessException(403, "ACTION_PERMISSION_DENIED", "仅管理员可管理依赖规则");
  }
}
