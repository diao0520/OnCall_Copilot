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
import io.oncall.alert.platform.Digests;
import io.oncall.common.BusinessException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthSessions {
  private static final int MAX_FAILURES = 5;
  private static final int LOCK_SECONDS = 900;
  private static final int SESSION_SECONDS = 1800;
  private static final SecureRandom RANDOM = new SecureRandom();
  private final SecurityPersistence db;
  private final ManagedIdentity identities;
  private final ScopeAccess scope;
  private final PasswordEncoder passwords =
      PasswordEncoderFactories.createDelegatingPasswordEncoder();
  private final String dummyHash = ManagedIdentity.encodePassword(UUID.randomUUID().toString());

  public record Session(String accessToken, String tokenType, Instant expiresAt) {}

  public AuthSessions(SecurityPersistence db, ManagedIdentity identities, ScopeAccess scope) {
    this.db = db;
    this.identities = identities;
    this.scope = scope;
  }

  @Transactional(noRollbackFor = BusinessException.class)
  public Session login(String name, String password, String requestId) {
    var user = db.lockUser(name);
    boolean correct = passwords.matches(password, user == null ? dummyHash : user.passwordHash());
    Instant now = Instant.now();
    Instant locked = user == null ? null : user.lockedUntil();
    boolean unavailable =
        user == null || !user.enabled() || (locked != null && locked.isAfter(now));
    if (!correct || unavailable) {
      if (user != null && user.enabled() && (locked == null || !locked.isAfter(now))) {
        int count = locked == null ? user.failures() + 1 : 1;
        db.updateFailure(name, count, count >= MAX_FAILURES ? now.plusSeconds(LOCK_SECONDS) : null);
      }
      if (user != null && user.failures() < MAX_FAILURES) db.revokeIfLocked(name, MAX_FAILURES);
      audit(name, name, "LOGIN_FAILED", requestId);
      throw unauthorized();
    }
    db.clearFailures(name);
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    Instant expires = now.plusSeconds(SESSION_SECONDS);
    db.createSession(Digests.sha256(token), name, user.version(), now, expires);
    audit(name, name, "LOGIN_SUCCEEDED", requestId);
    return new Session(token, "Bearer", expires);
  }

  public Authentication authenticate(String token) {
    if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) throw unauthorized();
    var session = db.activeSession(Digests.sha256(token), Instant.now());
    if (session == null) throw unauthorized();
    var row = identities.find(session.name());
    if (row == null || row.version() != session.version()) throw unauthorized();
    var user = identities.loadUserByUsername(session.name());
    if (!user.isEnabled()
        || !user.isAccountNonLocked()
        || !user.isAccountNonExpired()
        || !user.isCredentialsNonExpired()) throw unauthorized();
    return UsernamePasswordAuthenticationToken.authenticated(
        user.getUsername(), null, user.getAuthorities());
  }

  @Transactional
  public void logout(String token, Authentication auth, String requestId) {
    if (token != null) db.revokeSession(Digests.sha256(token), auth.getName());
    audit(auth.getName(), auth.getName(), "LOGOUT", requestId);
  }

  @Transactional
  public void revoke(String name, Authentication auth, String requestId) {
    if (!scope.admin(auth)) throw new BusinessException(403, "ADMIN_REQUIRED", "需要管理员权限");
    if (!db.bumpVersion(name)) throw new BusinessException(404, "USER_NOT_FOUND", "账号不存在");
    db.revokeSessions(name);
    audit(name, auth.getName(), "SESSIONS_REVOKED", requestId);
  }

  @Transactional
  public void basicFailure(String name) {
    var user = db.lockUser(name);
    if (user != null) {
      Instant locked = user.lockedUntil();
      if (user.enabled() && (locked == null || !locked.isAfter(Instant.now()))) {
        int count = locked == null ? user.failures() + 1 : 1;
        db.updateFailure(
            name, count, count >= MAX_FAILURES ? Instant.now().plusSeconds(LOCK_SECONDS) : null);
      }
    }
    db.revokeIfLocked(name, MAX_FAILURES);
    audit(name, name, "LOGIN_FAILED", "basic");
  }

  @Transactional
  public void unlock(String name, long expectedVersion, Authentication auth, String requestId) {
    if (!scope.admin(auth)) throw new BusinessException(403, "ADMIN_REQUIRED", "需要管理员权限");
    if (!db.unlock(name, expectedVersion))
      throw new BusinessException(409, "MANAGEMENT_VERSION_CONFLICT", "账号已变化，请刷新后重试");
    db.revokeSessions(name);
    audit(name, auth.getName(), "ACCOUNT_UNLOCKED", requestId);
  }

  @Transactional
  public void basicSuccess(String name) {
    db.clearExpiredFailures(name, Instant.now());
  }

  private void audit(String name, String actor, String event, String requestId) {
    db.authenticationAudit(name, actor, event, requestId);
  }

  static BusinessException unauthorized() {
    return new BusinessException(401, "UNAUTHORIZED", "账号或凭据无效，请重新登录");
  }
}
