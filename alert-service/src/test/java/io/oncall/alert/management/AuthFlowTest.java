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
package io.oncall.alert.management;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:auth-flow;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.requests-per-minute=20000"
    })
@AutoConfigureMockMvc
class AuthFlowTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;

  String login(String name, String password) throws Exception {
    var response =
        mvc.perform(
                post("/api/v1/auth/login")
                    .header("X-OnCall-Client", "web")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        mapper.writeValueAsBytes(Map.of("username", name, "password", password))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    return mapper.readTree(response).path("data").path("accessToken").asText();
  }

  @Test
  void bearerLogoutAndAuthorizationVersionInvalidateSessions() throws Exception {
    String token = login("admin", "test-admin-password");
    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk());
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM auth_session WHERE token_hash=?", Integer.class, token))
        .isZero();
    mvc.perform(
            post("/api/v1/auth/logout")
                .header("X-OnCall-Client", "web")
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isUnauthorized());
    String stale = login("admin", "test-admin-password");
    jdbc.update("UPDATE managed_user SET version=version+1 WHERE username='admin'");
    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + stale))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer malformed"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void expiredDisabledAndKickedSessionsCannotAccessResources() throws Exception {
    String token = login("operator", "test-operator-password");
    mvc.perform(
            post("/api/v1/auth/users/operator/revoke")
                .with(httpBasic("operator", "test-operator-password"))
                .header("X-OnCall-Client", "web"))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/api/v1/auth/users/operator/revoke")
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web"))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isUnauthorized());
    String expired = login("operator", "test-operator-password");
    jdbc.update(
        "UPDATE auth_session SET expires_at=? WHERE username='operator'",
        Timestamp.from(Instant.now().minusSeconds(5)));
    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + expired))
        .andExpect(status().isUnauthorized());
    String disabled = login("operator", "test-operator-password");
    jdbc.update("UPDATE managed_user SET enabled=FALSE WHERE username='operator'");
    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + disabled))
        .andExpect(status().isUnauthorized());
    jdbc.update("UPDATE managed_user SET enabled=TRUE WHERE username='operator'");
  }

  @Test
  void failuresAreAuditedAndLockAccountWithoutLeakingCredentials() throws Exception {
    for (int i = 0; i < 5; i++)
      mvc.perform(
              post("/api/v1/auth/login")
                  .header("X-OnCall-Client", "web")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"username\":\"operator\",\"password\":\"wrong-secret\"}"))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    mvc.perform(
            post("/api/v1/auth/login")
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"operator\",\"password\":\"test-operator-password\"}"))
        .andExpect(status().isUnauthorized());
    assertThat(
            jdbc.queryForObject(
                "SELECT failed_login_count FROM managed_user WHERE username='operator'",
                Integer.class))
        .isGreaterThanOrEqualTo(5);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM auth_audit WHERE event_type='LOGIN_FAILED'", Integer.class))
        .isGreaterThanOrEqualTo(5);
    assertThat(jdbc.queryForList("SELECT * FROM auth_audit").toString())
        .doesNotContain("wrong-secret", "test-operator-password");
    jdbc.update(
        "UPDATE managed_user SET locked_until=NULL,failed_login_count=0 WHERE username='operator'");
    login("operator", "test-operator-password");
    mvc.perform(
            post("/api/v1/auth/login")
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"unknown-auth-user\",\"password\":\"wrong-secret\"}"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void basicFailuresLockAndVersionedAdminUnlockRestoresAccount() throws Exception {
    String token = login("operator", "test-operator-password");
    for (int i = 0; i < 5; i++)
      mvc.perform(get("/api/v1/auth/me").with(httpBasic("operator", "incorrect-basic-password")))
          .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/auth/me").with(httpBasic("operator", "test-operator-password")))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isUnauthorized());
    long version =
        jdbc.queryForObject(
            "SELECT version FROM managed_user WHERE username='operator'", Long.class);
    mvc.perform(
            post("/api/v1/auth/users/operator/unlock")
                .header("X-OnCall-Client", "web")
                .with(httpBasic("admin", "test-admin-password"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(Map.of("expectedVersion", version + 100))))
        .andExpect(status().isConflict());
    mvc.perform(
            post("/api/v1/auth/users/operator/unlock")
                .header("X-OnCall-Client", "web")
                .with(httpBasic("admin", "test-admin-password"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(Map.of("expectedVersion", version))))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/auth/me").with(httpBasic("operator", "test-operator-password")))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isUnauthorized());
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM auth_audit WHERE event_type='ACCOUNT_UNLOCKED'",
                Integer.class))
        .isPositive();
  }

  @Test
  void mixedAuthenticationFailuresShareCounterAndBasicSuccessResetsIt() throws Exception {
    jdbc.update(
        "UPDATE managed_user SET locked_until=NULL,failed_login_count=0 WHERE username='operator'");
    for (int i = 0; i < 2; i++)
      mvc.perform(get("/api/v1/auth/me").with(httpBasic("operator", "wrong-basic")))
          .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/auth/me").with(httpBasic("operator", "test-operator-password")))
        .andExpect(status().isOk());
    assertThat(
            jdbc.queryForObject(
                "SELECT failed_login_count FROM managed_user WHERE username='operator'",
                Integer.class))
        .isZero();
    for (int i = 0; i < 3; i++)
      mvc.perform(get("/api/v1/auth/me").with(httpBasic("operator", "wrong-basic")))
          .andExpect(status().isUnauthorized());
    for (int i = 0; i < 2; i++)
      mvc.perform(
              post("/api/v1/auth/login")
                  .header("X-OnCall-Client", "web")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"username\":\"operator\",\"password\":\"wrong-password\"}"))
          .andExpect(status().isUnauthorized());
    assertThat(
            jdbc.queryForObject(
                "SELECT failed_login_count FROM managed_user WHERE username='operator'",
                Integer.class))
        .isEqualTo(5);
    mvc.perform(get("/api/v1/auth/me").with(httpBasic("operator", "test-operator-password")))
        .andExpect(status().isUnauthorized());
    jdbc.update(
        "UPDATE managed_user SET locked_until=NULL,failed_login_count=0 WHERE username='operator'");
  }
}
