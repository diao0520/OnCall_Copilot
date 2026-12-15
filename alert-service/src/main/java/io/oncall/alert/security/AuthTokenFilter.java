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
