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
import io.oncall.common.BusinessException;
import jakarta.servlet.http.*;
import java.util.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

/**
 * Central mutation gate; services still enforce resource scope and workflow-specific permissions.
 */
@Configuration
public class ActionAuthorization implements WebMvcConfigurer {
  private final ScopeAccess scope;

  public ActionAuthorization(ScopeAccess scope) {
    this.scope = scope;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry
        .addInterceptor(
            new HandlerInterceptor() {
              @Override
              public boolean preHandle(
                  HttpServletRequest request, HttpServletResponse response, Object handler) {
                String method = request.getMethod();
                String path = request.getServletPath();
                if (path.isEmpty())
                  path = request.getRequestURI().substring(request.getContextPath().length());
                if (Set.of("GET", "HEAD", "OPTIONS").contains(method)
                    || path.startsWith("/api/v1/alerts/webhook/")
                    || path.startsWith("/api/v1/auth/")
                    || path.equals("/api/v1/knowledge/search")) return true;
                var auth = SecurityContextHolder.getContext().getAuthentication();
                if (path.startsWith("/api/v1/admin/")) {
                  if (!scope.admin(auth)) throw denied();
                  return true;
                }
                Set<String> required = permissions(path);
                if (required.stream().noneMatch(p -> scope.hasPermission(auth, p))) throw denied();
                return true;
              }
            })
        .addPathPatterns("/api/v1/**");
  }

  static Set<String> permissions(String path) {
    if (path.endsWith("/notes")) return Set.of("note:write");
    if (path.contains("/diagnos")) return Set.of("diagnosis:run");
    if (path.startsWith("/api/v1/knowledge/")) return Set.of("knowledge:write");
    if (path.startsWith("/api/v1/tool-targets")) return Set.of("tool:run");
    if (path.startsWith("/api/v1/approvals/")) return Set.of("ticket:request", "ticket:approve");
    if (path.equals("/api/v1/approvals")) return Set.of("ticket:request");
    if (path.contains("/postmortems")) return Set.of("ticket:request", "ticket:approve");
    if (path.contains("/work-orders/") && path.endsWith("/actions"))
      return Set.of("ticket:execute", "ticket:assign");
    if (path.contains("/force-close-requests/") && path.endsWith("/decisions"))
      return Set.of("ticket:approve");
    if (path.endsWith("/force-close-requests")) return Set.of("ticket:execute");
    if (path.equals("/api/v1/recovery-rules")) return Set.of("ticket:approve");
    if (path.contains("/work-orders") || path.endsWith("/recovery-actions"))
      return Set.of("ticket:execute");
    return Set.of("incident:write");
  }

  private static BusinessException denied() {
    return new BusinessException(403, "ACTION_PERMISSION_DENIED", "当前账号没有执行此操作的权限");
  }
}
