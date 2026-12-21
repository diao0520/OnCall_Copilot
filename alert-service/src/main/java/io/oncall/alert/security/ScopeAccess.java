/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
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
