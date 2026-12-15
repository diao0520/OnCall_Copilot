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

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:permissions;MODE=MySQL;DB_CLOSE_DELAY=-1",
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
class PermissionFlowTest {
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;

  @Test
  void viewerAndExplicitGrantsAreEnforcedAndRevoked() throws Exception {
    save("viewer", -1, "VIEWER", List.of());
    mvc.perform(get("/api/v1/auth/me").with(httpBasic("viewer", "viewer-password-123")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.permissions").isEmpty());
    mvc.perform(get("/api/v1/incidents").with(httpBasic("viewer", "viewer-password-123")))
        .andExpect(status().isOk());
    for (String path :
        List.of(
            "/incidents/missing/notes",
            "/incidents/missing/transitions",
            "/incidents/missing/diagnoses",
            "/approvals",
            "/work-orders",
            "/knowledge/documents"))
      mvc.perform(
              post("/api/v1" + path)
                  .with(httpBasic("viewer", "viewer-password-123"))
                  .header("X-OnCall-Client", "web")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{}"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value("ACTION_PERMISSION_DENIED"));
    save("viewer", 0, "VIEWER", List.of("note:write"));
    mvc.perform(get("/api/v1/auth/me").with(httpBasic("viewer", "viewer-password-123")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.permissions[0]").value("note:write"));
    save("viewer", 1, "VIEWER", List.of());
    mvc.perform(
            post("/api/v1/incidents/missing/notes")
                .with(httpBasic("viewer", "viewer-password-123"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void invalidPermissionIsRejectedAndCatalogIsAvailable() throws Exception {
    mvc.perform(get("/api/v1/admin/permissions").with(httpBasic("admin", "test-admin-password")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0].id").exists());
    mvc.perform(
            put("/api/v1/admin/users/invalid-grant")
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(body(-1, "ONCALL", List.of("arbitrary:root")))))
        .andExpect(status().isBadRequest());
  }

  private void save(String name, long version, String role, List<String> permissions)
      throws Exception {
    mvc.perform(
            put("/api/v1/admin/users/" + name)
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(body(version, role, permissions))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.permissionOverrides").isArray());
  }

  private Map<String, Object> body(long version, String role, List<String> permissions) {
    return Map.of(
        "expectedVersion",
        version,
        "displayName",
        "Viewer",
        "role",
        role,
        "enabled",
        true,
        "services",
        List.of("order-service"),
        "environments",
        List.of("prod"),
        "password",
        "viewer-password-123",
        "permissions",
        permissions);
  }
}
