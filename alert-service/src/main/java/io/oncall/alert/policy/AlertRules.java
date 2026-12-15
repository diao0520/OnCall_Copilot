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
import io.oncall.alert.security.ManagementModels;
import io.oncall.alert.security.ScopeAccess;
import static io.oncall.alert.security.ManagementModels.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.common.BusinessException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertRules {
  private final AlertRuleWrites ruleWrites;
  private final ScopeAccess access;
  private final ManagementAudit audit;
  private final ObjectMapper mapper;

  public AlertRules(
      AlertRuleWrites ruleWrites, ScopeAccess access, ManagementAudit audit, ObjectMapper mapper) {
    this.ruleWrites = ruleWrites;
    this.access = access;
    this.audit = audit;
    this.mapper = mapper;
  }

  public record Result(String severity, String snapshotJson) {}

  public Result apply(Map<String, String> fields, String severity) {
    List<ManagementModels.RuleView> matched = new ArrayList<>();
    for (var rule : activeRules(true)) {
      if (rule.conditions().stream().allMatch(c -> matches(fields.get(c.field()), c))) {
        matched.add(rule);
        severity = rule.severity();
        if (rule.stopOnMatch()) break;
      }
    }
    Map<String, String> input = new TreeMap<>(fields);
    input.values().removeIf(Objects::isNull);
    return new Result(
        severity, json(Map.of("rules", matched, "input", input, "severity", severity)));
  }

  public static boolean matches(String actual, ManagementModels.Condition c) {
    if (c.operator().equals("EXISTS")) return actual != null && !actual.isBlank();
    if (actual == null) return false;
    return switch (c.operator()) {
      case "EQ" -> actual.equals(c.value());
      case "IN" -> Arrays.stream(c.value().split(",")).map(String::trim).anyMatch(actual::equals);
      case "GT", "GTE", "LT", "LTE" -> {
        try {
          int comparison = new BigDecimal(actual).compareTo(new BigDecimal(c.value()));
          yield switch (c.operator()) {
            case "GT" -> comparison > 0;
            case "GTE" -> comparison >= 0;
            case "LT" -> comparison < 0;
            default -> comparison <= 0;
          };
        } catch (NumberFormatException e) {
          yield false;
        }
      }
      default -> false;
    };
  }

  public void requireAdmin(Authentication auth) {
    if (!access.admin(auth)) throw error(403, "ADMIN_REQUIRED", "仅管理员可修改业务管理配置");
  }

  public List<RuleView> rules(Authentication auth) {
    requireAdmin(auth);
    return activeRules(false);
  }

  public List<RuleView> activeRules(boolean onlyEnabled) {
    return ruleWrites.alertRules(onlyEnabled).stream()
        .map(
            row ->
                new RuleView(
                    row.id(),
                    row.name(),
                    row.enabled(),
                    row.priority(),
                    row.stopOnMatch(),
                    conditions(row.conditions()),
                    row.severity(),
                    row.version()))
        .toList();
  }

  @Transactional
  public RuleView saveRule(String id, RuleRequest body, Authentication auth) {
    ruleWrites.lockManagement();
    requireAdmin(auth);
    identifier(id);
    for (var condition : body.conditions())
      if (Set.of("GT", "GTE", "LT", "LTE").contains(condition.operator()))
        try {
          new BigDecimal(condition.value());
        } catch (NumberFormatException e) {
          throw error(400, "INVALID_THRESHOLD", "阈值必须是有限数值");
        }
    Long current = ruleWrites.lockAlertRuleVersion(id);
    checkVersion(current, body.expectedVersion());
    long version = body.expectedVersion() + 1;
    ruleWrites.save(
        id,
        body.name().trim(),
        body.enabled(),
        body.priority(),
        body.stopOnMatch(),
        json(body.conditions()),
        body.severity(),
        version,
        auth.getName(),
        now(),
        current == null);
    var view =
        new RuleView(
            id,
            body.name().trim(),
            body.enabled(),
            body.priority(),
            body.stopOnMatch(),
            List.copyOf(body.conditions()),
            body.severity(),
            version);
    audit("RULE", id, version, auth, view);
    return view;
  }

  private void checkVersion(Long old, long expected) {
    if ((old == null && expected != -1) || (old != null && old.longValue() != expected))
      throw error(409, "MANAGEMENT_VERSION_CONFLICT", "配置已变化，请刷新后重试");
  }

  private void identifier(String id) {
    if (!id.matches("[A-Za-z0-9._-]{1,100}")) throw error(400, "INVALID_IDENTIFIER", "标识不合法");
  }

  private List<Condition> conditions(String value) {
    try {
      return mapper.readValue(value, new TypeReference<List<Condition>>() {});
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private Timestamp now() {
    return Timestamp.from(Instant.now());
  }

  private String json(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
      throw new IllegalStateException(invalid);
    }
  }

  private void audit(String kind, String id, long version, Authentication auth, Object snapshot) {
    audit.record(kind, id, version, auth.getName(), json(snapshot), Instant.now());
  }

  private BusinessException error(int status, String code, String message) {
    return new BusinessException(status, code, message);
  }
}


