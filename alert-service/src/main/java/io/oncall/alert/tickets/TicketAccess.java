package io.oncall.alert.tickets;

import io.oncall.alert.*;
import io.oncall.common.BusinessException;
import java.util.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.stereotype.Component;

@Component
public class TicketAccess {
  private final UserDetailsService users;
  private final ScopeAccess scope;

  public TicketAccess(UserDetailsService users, ScopeAccess scope) {
    this.users = users;
    this.scope = scope;
  }

  public Authentication current(String name) {
    try {
      var u = users.loadUserByUsername(name);
      if (!u.isEnabled()
          || !u.isAccountNonExpired()
          || !u.isAccountNonLocked()
          || !u.isCredentialsNonExpired()) throw error(403, "TICKET_PERMISSION_REVOKED");
      return UsernamePasswordAuthenticationToken.authenticated(
          u.getUsername(), null, u.getAuthorities());
    } catch (BusinessException e) {
      throw e;
    } catch (RuntimeException e) {
      throw error(403, "TICKET_PERMISSION_REVOKED");
    }
  }

  public Authentication require(Authentication supplied, String action) {
    if (supplied == null) throw error(401, "UNAUTHORIZED");
    Authentication auth = current(supplied.getName());
    String permission =
        switch (action) {
          case "READ" -> null;
          case "REQUEST" -> "ticket:request";
          case "APPROVE" -> "ticket:approve";
          case "ASSIGN" -> "ticket:assign";
          case "EXECUTE" -> "ticket:execute";
          default -> throw error(403, "TICKET_ACTION_DENIED");
        };
    if (permission != null && !scope.hasPermission(auth, permission))
      throw error(403, "TICKET_ACTION_DENIED");
    return auth;
  }

  public boolean permits(Authentication auth, String action) {
    try {
      require(auth, action);
      return true;
    } catch (BusinessException denied) {
      return false;
    }
  }

  public void scope(IncidentView incident, Authentication auth) {
    if (!scope.services(auth).contains(incident.service())
        || !scope.environments(auth).contains(incident.environment()))
      throw error(403, "TICKET_SCOPE_DENIED");
  }

  public void assignee(String name) {
    require(current(name), "EXECUTE");
  }

  public TicketModels.Capabilities capabilities(Authentication auth) {
    Authentication user = require(auth, "READ");
    List<String> available = new ArrayList<>();
    for (String name :
        users instanceof io.oncall.alert.management.ManagedIdentity managed
            ? managed.usernames()
            : List.of("admin", "operator"))
      try {
        assignee(name);
        available.add(name);
      } catch (BusinessException ignored) {
      }
    return new TicketModels.Capabilities(
        scope.hasPermission(user, "ticket:request"),
        scope.hasPermission(user, "ticket:approve"),
        scope.hasPermission(user, "ticket:execute"),
        scope.hasPermission(user, "ticket:assign"),
        scope.services(auth),
        scope.environments(auth),
        List.copyOf(available));
  }

  static boolean role(Authentication auth, String role) {
    return auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals(role));
  }

  static BusinessException error(int status, String code) {
    return new BusinessException(status, code, "工单操作未完成，请刷新状态并核对权限、审批有效期与操作条件");
  }
}
