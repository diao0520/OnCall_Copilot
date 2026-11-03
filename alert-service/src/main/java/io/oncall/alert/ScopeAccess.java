package io.oncall.alert;

import io.oncall.common.BusinessException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component
public class ScopeAccess {
  private final Set<String> services;
  private final Set<String> environments;

  public ScopeAccess(OnCallProperties p) {
    services = split(p.scopeServices());
    environments = split(p.scopeEnvironments());
  }

  private Set<String> split(String text) {
    return Arrays.stream(text.split(","))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .collect(Collectors.toUnmodifiableSet());
  }

  public boolean admin(Authentication auth) {
    return auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
  }

  public boolean permits(Authentication auth, String service, String environment) {
    return admin(auth) || (services.contains(service) && environments.contains(environment));
  }

  public void require(Authentication auth, String service, String environment) {
    if (!permits(auth, service, environment))
      throw new BusinessException(403, "SCOPE_DENIED", "无权访问该服务或环境");
  }

  public Set<String> services() {
    return services;
  }

  public Set<String> environments() {
    return environments;
  }
}
