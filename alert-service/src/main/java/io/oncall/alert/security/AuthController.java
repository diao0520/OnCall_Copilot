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

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
  private final AuthSessions sessions;

  public AuthController(AuthSessions sessions) {
    this.sessions = sessions;
  }

  public record Login(
      @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{1,100}") String username,
      @NotBlank @Size(max = 256) String password) {}

  @PostMapping("/login")
  Object login(@Valid @RequestBody Login body, HttpServletRequest req) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            ApiResponse.of(
                "OK",
                "登录成功",
                sessions.login(body.username(), body.password(), RequestContext.id(req)),
                RequestContext.id(req)));
  }

  @PostMapping("/logout")
  Object logout(Authentication auth, HttpServletRequest req) {
    String header = req.getHeader("Authorization");
    sessions.logout(
        header != null && header.startsWith("Bearer ") ? header.substring(7) : null,
        auth,
        RequestContext.id(req));
    return ApiResponse.of("OK", "已退出", Map.of("revoked", true), RequestContext.id(req));
  }

  public record Unlock(
      @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.PositiveOrZero
          Long expectedVersion) {}

  @PostMapping("/users/{name}/unlock")
  Object unlock(
      @PathVariable String name,
      @Valid @RequestBody Unlock body,
      Authentication auth,
      HttpServletRequest req) {
    sessions.unlock(name, body.expectedVersion(), auth, RequestContext.id(req));
    return ApiResponse.of(
        "OK", "账号已解锁", Map.of("username", name, "unlocked", true), RequestContext.id(req));
  }

  @PostMapping("/users/{name}/revoke")
  Object revoke(@PathVariable String name, Authentication auth, HttpServletRequest req) {
    sessions.revoke(name, auth, RequestContext.id(req));
    return ApiResponse.of(
        "OK", "会话已撤销", Map.of("username", name, "revoked", true), RequestContext.id(req));
  }
}
