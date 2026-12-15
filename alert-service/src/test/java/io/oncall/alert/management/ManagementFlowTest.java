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

import io.oncall.alert.policy.AlertRules;
import io.oncall.alert.security.ManagedIdentity;
import io.oncall.alert.security.ManagementModels;
import io.oncall.alert.ingest.AlertIngestion;
import io.oncall.alert.ingest.GenericAlert;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.*;
import io.oncall.alert.ingest.AlertSourceBootstrap;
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
      "spring.datasource.url=jdbc:h2:mem:management;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.requests-per-minute=20000",
      "oncall.skywalking.environment=prod",
      "oncall.skywalking.cluster=legacy-cluster",
      "oncall.skywalking.namespace=legacy-ns"
    })
@AutoConfigureMockMvc
class ManagementFlowTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired AlertIngestion ingestion;
  @Autowired AlertSourceBootstrap bootstrap;
  @Autowired ManagedIdentity identities;

  @Test
  void identitiesHaveIndependentScopesAndRevocation() throws Exception {
    var body =
        new ManagementModels.UserRequest(
            -1L,
            "Reader",
            "ONCALL",
            true,
            List.of("billing"),
            List.of("prod"),
            "reader-password-123");
    mvc.perform(
            put("/api/v1/admin/users/reader")
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(body)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.version").value(0))
        .andExpect(jsonPath("$.data.password").doesNotExist());
    mvc.perform(get("/api/v1/auth/me").with(httpBasic("reader", "reader-password-123")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.services[0]").value("billing"));
    mvc.perform(get("/api/v1/admin/users").with(httpBasic("reader", "reader-password-123")))
        .andExpect(status().isForbidden());
    mvc.perform(
            put("/api/v1/admin/users/reader")
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(body)))
        .andExpect(status().isConflict());
    var disabled =
        new ManagementModels.UserRequest(
            0L, "Reader", "ONCALL", false, List.of("billing"), List.of("prod"), null);
    mvc.perform(
            put("/api/v1/admin/users/reader")
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(disabled)))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/auth/me").with(httpBasic("reader", "reader-password-123")))
        .andExpect(status().isUnauthorized());
    assertThat(identities.scope("reader", "services_json")).isEmpty();
  }

  @Test
  void sourceProtocolIsConfiguredAndRulesSnapshotSurvivesEdits() throws Exception {
    var source =
        new ManagementModels.SourceRequest(
            -1L, "Service alerts", true, "GENERIC", "dev", "local", "");
    mvc.perform(
            put("/api/v1/admin/sources/rules-test")
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(source)))
        .andExpect(status().isOk());
    var rule =
        new ManagementModels.RuleRequest(
            -1L,
            "High latency",
            true,
            1,
            true,
            List.of(
                new ManagementModels.Condition("value", "GTE", "10"),
                new ManagementModels.Condition("labels.team", "EXISTS", "")),
            "SEV1");
    mvc.perform(
            put("/api/v1/admin/rules/latency")
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(rule)))
        .andExpect(status().isOk());
    Instant now = Instant.now();
    var alert =
        new GenericAlert(
            UUID.randomUUID().toString(),
            "FIRING",
            "SEV4",
            "Latency",
            "latency",
            "order-service",
            "dev",
            "local",
            "",
            null,
            now,
            now,
            12.0,
            Map.of("team", "payments"));
    ingestion.accept("rules-test", UUID.randomUUID().toString(), alert, "test");
    assertThat(
            jdbc.queryForObject(
                "SELECT severity FROM alert_event WHERE source_event_id=?",
                String.class,
                alert.sourceEventId()))
        .isEqualTo("SEV1");
    String snapshot =
        jdbc.queryForObject(
            "SELECT rule_snapshot_json FROM alert_event WHERE source_event_id=?",
            String.class,
            alert.sourceEventId());
    assertThat(snapshot).contains("High latency", "GTE");
    var edited =
        new ManagementModels.RuleRequest(0L, "Changed", true, 1, true, rule.conditions(), "SEV3");
    mvc.perform(
            put("/api/v1/admin/rules/latency")
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(edited)))
        .andExpect(status().isOk());
    assertThat(
            ingestion
                .accept("rules-test", UUID.randomUUID().toString(), alert, "retry")
                .duplicateDelivery())
        .isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT rule_snapshot_json FROM alert_event WHERE source_event_id=?",
                String.class,
                alert.sourceEventId()))
        .isEqualTo(snapshot);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM management_audit WHERE resource_type='RULE'", Integer.class))
        .isEqualTo(2);
  }

  @Test
  void preservesLegacySkywalkingScopeAndExistingPasswordOnRestart() throws Exception {
    assertThat(
            jdbc.queryForMap(
                "SELECT environment,cluster_name,namespace_name FROM alert_source WHERE code='skywalking-demo'"))
        .containsEntry("environment", "prod")
        .containsEntry("cluster_name", "legacy-cluster")
        .containsEntry("namespace_name", "legacy-ns");
    String password =
        jdbc.queryForObject(
            "SELECT password_hash FROM managed_user WHERE username='admin'", String.class);
    bootstrap.run(null);
    assertThat(
            jdbc.queryForObject(
                "SELECT password_hash FROM managed_user WHERE username='admin'", String.class))
        .isEqualTo(password);
  }

  @Test
  void conditionOperatorsAreDeterministic() {
    assertThat(AlertRules.matches("12", new ManagementModels.Condition("value", "GT", "11")))
        .isTrue();
    assertThat(AlertRules.matches("abc", new ManagementModels.Condition("value", "GT", "11")))
        .isFalse();
    assertThat(
            AlertRules.matches(null, new ManagementModels.Condition("labels.team", "EXISTS", "")))
        .isFalse();
    assertThat(
            AlertRules.matches(
                "prod", new ManagementModels.Condition("environment", "IN", "dev,prod")))
        .isTrue();
  }
}
