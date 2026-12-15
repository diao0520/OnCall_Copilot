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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.platform.OnCallProperties;
import java.time.Instant;
import java.util.*;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ManagedIdentity implements UserDetailsService {
  private final SecurityPersistence db;
  private final ObjectMapper mapper;
  private final OnCallProperties properties;

  public ManagedIdentity(SecurityPersistence db, ObjectMapper mapper, OnCallProperties properties) {
    this.db = db;
    this.mapper = mapper;
    this.properties = properties;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void initializeUsers() {
    bootstrap("admin", "ADMIN", properties.adminPassword());
    bootstrap("operator", "ONCALL", properties.operatorPassword());
  }

  private void bootstrap(String name, String role, String password) {
    if (db.userExists(name)) return;
    db.seed(
        name,
        encodePassword(password),
        role,
        json(split(properties.scopeServices())),
        json(split(properties.scopeEnvironments())),
        Instant.now());
  }

  public static String encodePassword(String password) {
    return "{bcrypt}" + new BCryptPasswordEncoder().encode(password);
  }

  public SecurityPersistence.UserRow find(String name) {
    return db.user(name);
  }

  public List<String> usernames() {
    return db.enabledUsernames();
  }

  @Override
  public UserDetails loadUserByUsername(String name) {
    var row = find(name);
    if (row == null) throw new UsernameNotFoundException("Unknown user");
    return User.withUsername(name)
        .password(row.passwordHash())
        .roles(row.role())
        .disabled(!row.enabled())
        .accountLocked(row.lockedUntil() != null && row.lockedUntil().isAfter(Instant.now()))
        .build();
  }

  public Set<String> scope(String name, String column) {
    var row = find(name);
    if (row == null
        || !row.enabled()
        || (row.lockedUntil() != null && row.lockedUntil().isAfter(Instant.now()))) return Set.of();
    try {
      String scope =
          switch (column) {
            case "services_json" -> row.services();
            case "environments_json" -> row.environments();
            case "permissions_json" -> row.permissions();
            default -> null;
          };
      return Set.copyOf(mapper.readValue(scope, new TypeReference<List<String>>() {}));
    } catch (Exception e) {
      throw new IllegalStateException("Invalid stored user scope", e);
    }
  }

  public Set<String> permissions(String name) {
    var row = find(name);
    if (row == null
        || !row.enabled()
        || (row.lockedUntil() != null && row.lockedUntil().isAfter(Instant.now()))) return Set.of();
    if ("ADMIN".equals(row.role())) return ActionPermissions.all();
    if (row.permissions() == null) return ActionPermissions.defaults(row.role());
    return scope(name, "permissions_json");
  }

  public String json(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private List<String> split(String value) {
    return Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
  }
}
