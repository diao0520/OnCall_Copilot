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

import io.oncall.alert.security.ManagementModels;
import io.oncall.alert.ingest.GenericAlert;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:preview;MODE=MySQL;DB_CLOSE_DELAY=-1",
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
class ManagementPreviewTest {
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;

  @Test
  void previewUsesRulesWithoutCreatingEventsAndAuditsRetainVersions() throws Exception {
    var rule =
        new ManagementModels.RuleRequest(
            -1L,
            "Preview rule",
            true,
            1,
            true,
            List.of(new ManagementModels.Condition("value", "GT", "10")),
            "SEV1");
    mvc.perform(
            put("/api/v1/admin/rules/preview-test")
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(rule)))
        .andExpect(status().isOk());
    var now = Instant.now();
    var alert =
        new io.oncall.alert.ingest.GenericAlert(
            "preview-event",
            "FIRING",
            "SEV4",
            "Latency",
            "latency",
            "order-service",
            "prod",
            "local",
            "",
            null,
            now,
            now,
            11.0,
            Map.of());
    long count = jdbc.queryForObject("SELECT COUNT(*) FROM alert_event", Long.class);
    mvc.perform(
            post("/api/v1/admin/rules/preview")
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    mapper.writeValueAsBytes(Map.of("source", "generic-demo", "alert", alert))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.severity").value("SEV1"));
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM alert_event", Long.class))
        .isEqualTo(count);
    mvc.perform(
            get("/api/v1/admin/audits")
                .param("kind", "RULE")
                .param("id", "preview-test")
                .with(httpBasic("admin", "test-admin-password")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.total").value(1))
        .andExpect(jsonPath("$.data.items[0].snapshot.name").value("Preview rule"));
    mvc.perform(
            get("/api/v1/admin/audits")
                .param("kind", "RULE")
                .param("id", "preview-test")
                .with(httpBasic("operator", "test-operator-password")))
        .andExpect(status().isForbidden());
  }
}
