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

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import io.oncall.common.BusinessException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public final class AuthTokenFilter extends OncePerRequestFilter {
  private final AuthSessions sessions;
  private final ObjectMapper mapper;

  public AuthTokenFilter(AuthSessions sessions, ObjectMapper mapper) {
    this.sessions = sessions;
    this.mapper = mapper;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    String header = req.getHeader("Authorization");
    if (header != null && header.startsWith("Bearer ")) {
      try {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(sessions.authenticate(header.substring(7)));
        SecurityContextHolder.setContext(context);
      } catch (BusinessException e) {
        SecurityContextHolder.clearContext();
        res.setStatus(401);
        res.setContentType("application/json;charset=UTF-8");
        mapper.writeValue(
            res.getOutputStream(),
            ApiResponse.of("UNAUTHORIZED", "账号或凭据无效，请重新登录", null, RequestContext.id(req)));
        return;
      }
    }
    chain.doFilter(req, res);
  }
}
