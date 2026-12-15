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
package io.oncall.alert.tools;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.oncall.alert.tools.ToolModels.*;
import io.oncall.common.BusinessException;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:toolselected;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.scope-services=oncall-alert-service",
      "oncall.scope-environments=dev",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.diagnosis.worker-enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.vector.worker-enabled=false",
      "oncall.tools.enabled=true",
      "oncall.tools.allowed-hosts=127.0.0.1"
    })
class ToolSelectionTest {
  @Autowired ToolTargetRegistry registry;
  @Autowired ToolEvidenceService evidence;
  @Autowired ToolGuard guard;
  @Autowired JdbcTemplate jdbc;
  @MockitoBean ToolConnector connector;
  final Authentication admin =
      UsernamePasswordAuthenticationToken.authenticated(
          "admin", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
  final Authentication operator =
      UsernamePasswordAuthenticationToken.authenticated(
          "operator", null, List.of(new SimpleGrantedAuthority("ROLE_ONCALL")));
  String incident, session;

  @BeforeEach
  void setup() {
    jdbc.update("DELETE FROM tool_evidence");
    jdbc.update("DELETE FROM tool_call");
    jdbc.update("DELETE FROM tool_target");
    incident = UUID.randomUUID().toString();
    session = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at) VALUES(?,?,'工具测试','SEV2','OPEN','oncall-alert-service','dev','local','default',0,0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
        incident,
        UUID.randomUUID().toString());
    jdbc.update(
        "INSERT INTO diagnosis_session(id,incident_id,requested_by,status,stage,snapshot_json,evidence_json,model,provider,prompt_version,attempt,created_at) VALUES(?,?,'admin','RETRIEVING','RETRIEVING','{}','[]','fixture','LOCAL','v1',1,CURRENT_TIMESTAMP)",
        session,
        incident);
    when(connector.execute(any(), any()))
        .thenAnswer(
            call -> {
              ToolRequest request = call.getArgument(1);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  switch (request.tool()) {
                    case "query_metrics" -> "METRIC_OBSERVATION";
                    case "query_traces" -> "TRACE_OBSERVATION";
                    case "search_logs" -> "LOG_SAMPLE";
                    case "get_deployment" -> "DEPLOYMENT_INFO";
                    default -> "HEALTH_RESULT";
                  },
                  "REAL_LOCAL",
                  "真实受控摘要",
                  List.of(new Observation("sample", "1", "count", Instant.now(), null)));
            });
  }

  TargetRequest target(boolean enabled, Long version) {
    return new TargetRequest(
        "oncall-alert-service",
        "dev",
        "本机后端",
        enabled,
        "SELF",
        null,
        null,
        null,
        "http://127.0.0.1:8080/actuator/health",
        null,
        null,
        version);
  }

  @Test
  void selectedToolRunsOnlyOnce() {
    registry.save(target(true, null), admin);
    assertThat(
            evidence.collectSelected(session, incident, admin, () -> true, List.of("health_check")))
        .hasSize(1);
    evidence.collectSelected(session, incident, admin, () -> true, List.of("health_check"));
    verify(connector, times(1)).execute(any(), argThat(r -> r.tool().equals("health_check")));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM tool_call WHERE session_id=?", Integer.class, session))
        .isEqualTo(1);
  }

  @Test
  void emptySelectionHasNoCalls() {
    assertThat(evidence.collectSelected(session, incident, admin, () -> true, List.of())).isEmpty();
    verifyNoInteractions(connector);
  }

  @Test
  void invalidSelectionHasNoSideEffects() {
    List<List<String>> invalid = new ArrayList<>();
    invalid.add(null);
    invalid.add(Arrays.asList("health_check", null));
    invalid.add(List.of("health_check", "health_check"));
    invalid.add(
        List.of(
            "query_metrics",
            "health_check",
            "search_logs",
            "query_traces",
            "get_deployment",
            "health_check"));
    invalid.add(List.of("health_check", "http://169.254.169.254"));
    invalid.add(List.of("search_knowledge"));
    invalid.add(List.of("shell"));
    for (var selection : invalid)
      assertThatThrownBy(
              () -> evidence.collectSelected(session, incident, admin, () -> true, selection))
          .isInstanceOf(BusinessException.class)
          .satisfies(
              e -> assertThat(((BusinessException) e).code()).isEqualTo("TOOL_SELECTION_INVALID"));
    verifyNoInteractions(connector);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM tool_call WHERE session_id=?", Integer.class, session))
        .isZero();
  }

  @Test
  void inactiveSelectionDoesNotCallConnector() {
    assertThat(
            evidence.collectSelected(
                session, incident, admin, () -> false, List.of("health_check")))
        .isEmpty();
    verifyNoInteractions(connector);
  }

  @Test
  void selectedToolDiscardsRevokedTarget() {
    registry.save(target(true, null), admin);
    doAnswer(
            call -> {
              jdbc.update("UPDATE tool_target SET enabled=FALSE,version=version+1");
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  "HEALTH_RESULT",
                  "REAL_LOCAL",
                  "revoked",
                  List.of(new Observation("status", "UP", null, Instant.now(), null)));
            })
        .when(connector)
        .execute(any(), any());
    assertThat(
            evidence.collectSelected(session, incident, admin, () -> true, List.of("health_check")))
        .isEmpty();
    assertThat(
            jdbc.queryForObject(
                "SELECT error_code FROM tool_call WHERE session_id=?", String.class, session))
        .isEqualTo("TOOL_TARGET_CHANGED");
  }

  @Test
  void httpErrorAlertSelectsBusinessErrorRatioEvidence() {
    registry.save(
        new TargetRequest(
            "oncall-alert-service",
            "dev",
            "业务监控",
            true,
            "HTTP",
            "http://127.0.0.1:19090",
            null,
            null,
            null,
            "orders",
            null,
            null),
        admin);
    jdbc.update("UPDATE incident SET title='订单错误率升高' WHERE id=?", incident);
    evidence.collectSelected(session, incident, admin, () -> true, List.of("query_metrics"));
    verify(connector)
        .execute(
            any(),
            argThat(
                r -> r.tool().equals("query_metrics") && r.selector().equals("HTTP_ERROR_RATIO")));
  }

  @Test
  void selfErrorAlertKeepsJvmSnapshotSelector() {
    registry.save(target(true, null), admin);
    jdbc.update("UPDATE incident SET title='订单错误率升高' WHERE id=?", incident);
    evidence.collectSelected(session, incident, admin, () -> true, List.of("query_metrics"));
    verify(connector)
        .execute(
            any(),
            argThat(
                r -> r.tool().equals("query_metrics") && r.selector().equals("HEAP_USED_BYTES")));
  }
}
