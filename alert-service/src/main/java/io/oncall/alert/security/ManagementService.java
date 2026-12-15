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
package io.oncall.alert.security;

import io.oncall.alert.security.ScopeAccess;
import static io.oncall.alert.security.ManagementModels.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.common.BusinessException;
import java.time.Instant;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ManagementService {
  private final SecurityPersistence db;
  private final ScopeAccess access;
  private final ManagedIdentity identities;
  private final ObjectMapper mapper;

  public ManagementService(
      SecurityPersistence db, ScopeAccess access, ManagedIdentity identities, ObjectMapper mapper) {
    this.db = db;
    this.access = access;
    this.identities = identities;
    this.mapper = mapper;
  }

  public void requireAdmin(Authentication auth) {
    if (!access.admin(auth)) throw error(403, "ADMIN_REQUIRED", "仅管理员可修改业务管理配置");
  }

  public List<UserView> users(Authentication auth) {
    requireAdmin(auth);
    return db.users().stream()
        .map(
            row ->
                new UserView(
                    row.username(),
                    row.displayName(),
                    row.role(),
                    row.enabled(),
                    strings(row.services()),
                    strings(row.environments()),
                    row.version(),
                    identities.permissions(row.username()).stream().sorted().toList(),
                    row.permissions() == null ? null : strings(row.permissions()),
                    row.lockedUntil(),
                    row.failures()))
        .toList();
  }

  @Transactional
  public UserView saveUser(String name, UserRequest body, Authentication auth) {
    db.lockManagement();
    requireAdmin(auth);
    identifier(name);
    if (body.permissions() != null && !ActionPermissions.all().containsAll(body.permissions()))
      throw error(400, "INVALID_PERMISSION", "操作权限不受支持");
    // Serialize changes to admin membership, preventing concurrent removal of the last admin.
    db.lockUsers();
    var old = identities.find(name);
    checkVersion(old, body.expectedVersion());
    boolean passwordProvided = body.password() != null && !body.password().isEmpty();
    if ((old == null && !passwordProvided) || (passwordProvided && body.password().length() < 12))
      throw error(400, "INVALID_PASSWORD", "密码至少 12 个字符");
    if (old != null
        && old.enabled()
        && "ADMIN".equals(old.role())
        && (!body.enabled() || !body.role().equals("ADMIN"))
        && db.enabledAdmins() <= 1) throw error(409, "LAST_ADMIN_REQUIRED", "必须保留至少一名启用的管理员");
    if (name.equals(auth.getName()) && (!body.enabled() || !body.role().equals("ADMIN")))
      throw error(409, "SELF_ACCESS_CHANGE_DENIED", "不能停用或降级当前管理员");
    long version = body.expectedVersion() + 1;
    String password =
        passwordProvided ? ManagedIdentity.encodePassword(body.password()) : old.passwordHash();
    db.saveUser(
        name,
        body.displayName().trim(),
        password,
        body.role(),
        body.enabled(),
        json(body.services()),
        json(body.environments()),
        body.permissions() == null ? null : json(body.permissions()),
        version,
        auth.getName(),
        Instant.now(),
        old == null);
    var view =
        new UserView(
            name,
            body.displayName().trim(),
            body.role(),
            body.enabled(),
            List.copyOf(body.services()),
            List.copyOf(body.environments()),
            version,
            identities.permissions(name).stream().sorted().toList(),
            body.permissions() == null ? null : List.copyOf(body.permissions()),
            old == null ? null : old.lockedUntil(),
            old == null ? 0 : old.failures());
    audit("USER", name, version, auth, view);
    return view;
  }

  public record Audit(
      String id,
      String resourceType,
      String resourceId,
      long version,
      String actorId,
      com.fasterxml.jackson.databind.JsonNode snapshot,
      Instant createdAt) {}

  public record AuditPage(List<Audit> items, long total, int page, int size) {}

  public AuditPage audits(String kind, String id, int page, int size, Authentication auth) {
    requireAdmin(auth);
    var items =
        db.audits(kind, id, size, (page - 1) * size).stream()
            .map(
                row ->
                    new Audit(
                        row.id(),
                        row.type(),
                        row.resource(),
                        row.version(),
                        row.actor(),
                        snapshot(row.snapshot()),
                        row.createdAt()))
            .toList();
    long total = db.auditCount(kind, id);
    return new AuditPage(items, total, page, size);
  }

  private com.fasterxml.jackson.databind.JsonNode snapshot(String value) {
    try {
      return mapper.readTree(value);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("Invalid audit snapshot", e);
    }
  }

  private void checkVersion(SecurityPersistence.UserRow old, long expected) {
    if ((old == null && expected != -1) || (old != null && old.version() != expected))
      throw error(409, "MANAGEMENT_VERSION_CONFLICT", "配置已变化，请刷新后重试");
  }

  private void identifier(String id) {
    if (!id.matches("[A-Za-z0-9._-]{1,100}")) throw error(400, "INVALID_IDENTIFIER", "标识不合法");
  }

  private void audit(String kind, String id, long version, Authentication auth, Object snapshot) {
    db.managementAudit(kind, id, version, auth.getName(), json(snapshot), Instant.now());
  }

  private String json(Object value) {
    return identities.json(value);
  }

  private List<String> strings(String value) {
    try {
      return mapper.readValue(value, new TypeReference<List<String>>() {});
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private BusinessException error(int status, String code, String message) {
    return new BusinessException(status, code, message);
  }
}


