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

import io.oncall.common.BusinessException;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class ScopeAccess {
  private final ManagedIdentity identities;

  public ScopeAccess(ManagedIdentity identities) {
    this.identities = identities;
  }

  public boolean admin(Authentication auth) {
    if (auth == null) return false;
    var row = identities.find(auth.getName());
    return row != null
        && row.enabled()
        && "ADMIN".equals(row.role())
        && (row.lockedUntil() == null || !row.lockedUntil().isAfter(java.time.Instant.now()));
  }

  public boolean hasPermission(Authentication auth, String permission) {
    return auth != null && identities.permissions(auth.getName()).contains(permission);
  }

  public Set<String> permissions(Authentication auth) {
    return auth == null ? Set.of() : identities.permissions(auth.getName());
  }

  public boolean permits(Authentication auth, String service, String environment) {
    return auth != null
        && (admin(auth)
            || (services(auth).contains(service) && environments(auth).contains(environment)));
  }

  public void require(Authentication auth, String service, String environment) {
    if (!permits(auth, service, environment))
      throw new BusinessException(403, "SCOPE_DENIED", "无权访问该服务或环境");
  }

  public Set<String> services() {
    return services(SecurityContextHolder.getContext().getAuthentication());
  }

  public Set<String> environments() {
    return environments(SecurityContextHolder.getContext().getAuthentication());
  }

  public Set<String> services(Authentication auth) {
    return auth == null ? Set.of() : identities.scope(auth.getName(), "services_json");
  }

  public Set<String> environments(Authentication auth) {
    return auth == null ? Set.of() : identities.scope(auth.getName(), "environments_json");
  }

  public Set<String> services(String username) {
    return identities.scope(username, "services_json");
  }

  public Set<String> environments(String username) {
    return identities.scope(username, "environments_json");
  }
}
