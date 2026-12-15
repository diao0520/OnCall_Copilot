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

import io.micrometer.core.instrument.MeterRegistry;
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
      "spring.datasource.url=jdbc:h2:mem:toolcore;MODE=MySQL;DB_CLOSE_DELAY=-1",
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
class ToolCoreTest {
  @Autowired ToolTargetRegistry registry;
  @Autowired ToolEvidenceService evidence;
  @Autowired ToolGuard guard;
  @Autowired JdbcTemplate jdbc;
  @Autowired MeterRegistry meters;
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
  void targetsRequireAdminAndOptimisticVersion() {
    assertThatThrownBy(() -> registry.save(target(true, null), operator))
        .isInstanceOf(BusinessException.class);
    var stored = registry.save(target(true, null), admin);
    assertThat(stored.version()).isZero();
    assertThatThrownBy(() -> registry.save(target(false, 1L), admin))
        .isInstanceOf(BusinessException.class);
    assertThat(registry.save(target(false, 0L), admin).version()).isEqualTo(1);
  }

  @Test
  void selfCannotImpersonateAnotherServiceAndSensitiveUrlsAreRejected() {
    var wrong =
        new TargetRequest(
            "order-service",
            "dev",
            "wrong",
            true,
            "SELF",
            null,
            null,
            null,
            "http://127.0.0.1:8080/actuator/health",
            null,
            null,
            null);
    assertThatThrownBy(() -> registry.save(wrong, admin)).isInstanceOf(BusinessException.class);
    for (String url :
        List.of(
            "http://169.254.169.254/health",
            "http://127.0.0.1:8080/actuator/env",
            "http://user:pass@127.0.0.1/health",
            "http://127.0.0.1/health?token=secret")) {
      var invalid =
          new TargetRequest(
              "oncall-alert-service",
              "dev",
              "invalid",
              true,
              "HTTP",
              null,
              null,
              null,
              url,
              null,
              null,
              null);
      assertThatThrownBy(() -> registry.save(invalid, admin))
          .isInstanceOf(BusinessException.class)
          .hasMessageNotContaining("token=secret")
          .hasMessageNotContaining("user:pass");
    }
  }

  @Test
  void toolGuardRejectsUnboundedInputs() {
    var stored = registry.save(target(true, null), admin);
    Instant now = Instant.now();
    for (var request :
        List.of(
            new ToolRequest(
                stored.service(),
                "dev",
                "query_metrics",
                now.minusSeconds(1801),
                now,
                10,
                "HEAP_USED_BYTES",
                null),
            new ToolRequest(
                stored.service(),
                "dev",
                "query_metrics",
                now,
                now.plusSeconds(120),
                10,
                "HEAP_USED_BYTES",
                null),
            new ToolRequest(
                stored.service(),
                "dev",
                "query_metrics",
                now.minusSeconds(60),
                now,
                101,
                "HEAP_USED_BYTES",
                null),
            new ToolRequest(
                stored.service(),
                "dev",
                "query_metrics",
                now.minusSeconds(60),
                now,
                10,
                "arbitrary-query",
                null),
            new ToolRequest(
                stored.service(),
                "dev",
                "execute_shell",
                now.minusSeconds(60),
                now,
                10,
                null,
                null))) {
      assertThatThrownBy(() -> guard.validate(stored, request, admin))
          .isInstanceOf(BusinessException.class);
    }
  }

  @Test
  void collectionPersistsFiveCallsAndEvidenceWithDurableStages() {
    registry.save(target(true, null), admin);
    var metricsCalls =
        meters.counter("oncall.tool.calls", "tool", "query_metrics", "outcome", "SUCCESS");
    var metricsLatency = meters.timer("oncall.tool.latency", "tool", "query_metrics");
    double previousCalls = metricsCalls.count();
    long previousSamples = metricsLatency.count();
    var collected = evidence.collect(session, incident, admin, () -> true);
    assertThat(metricsCalls.count()).isEqualTo(previousCalls + 1);
    assertThat(metricsLatency.count()).isEqualTo(previousSamples + 1);
    assertThat(collected).hasSize(5);
    verify(connector, times(5)).execute(any(), any());
    assertThat(evidence.calls(session, admin)).hasSize(5);
    assertThat(evidence.list(session, admin)).hasSize(5);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM diagnosis_event WHERE session_id=?", Integer.class, session))
        .isEqualTo(10);
    assertThat(collected)
        .allMatch(item -> item.current() && item.resultHash().matches("[a-f0-9]{64}"));
  }

  @Test
  void cancellationPreventsFurtherCalls() {
    registry.save(target(true, null), admin);
    var counter = new java.util.concurrent.atomic.AtomicInteger();
    var collected = evidence.collect(session, incident, admin, () -> counter.getAndIncrement() < 2);
    verify(connector, atMost(1)).execute(any(), any());
    assertThat(collected).hasSizeLessThanOrEqualTo(1);
  }

  @Test
  void revocationHidesPreviouslyVisibleObservations() {
    registry.save(target(true, null), admin);
    var items = evidence.collect(session, incident, admin, () -> true);
    registry.save(target(false, 0L), admin);
    assertThat(evidence.current(items.getFirst(), admin)).isFalse();
    assertThat(evidence.list(session, admin))
        .allMatch(
            item -> !item.current() && item.observations().isEmpty() && item.summary() == null);
    assertThat(evidence.calls(session, admin))
        .allMatch(
            item -> !item.current() && item.observations().isEmpty() && item.summary() == null);
  }

  @Test
  void missingTargetProducesExplicitUnavailableCallsWithoutNetwork() {
    assertThat(evidence.collect(session, incident, admin, () -> true)).isEmpty();
    verifyNoInteractions(connector);
    assertThat(evidence.calls(session, admin))
        .hasSize(5)
        .allMatch(call -> call.status().equals("NOT_CONFIGURED"));
  }

  @Test
  void unsafeConnectorOutputIsNotPersisted() {
    registry.save(target(true, null), admin);
    doReturn(
            new ToolOutcome(
                "SUCCESS",
                "OK",
                "METRIC_OBSERVATION",
                "REAL_LOCAL",
                "Authorization: Bearer secret-token",
                List.of(new Observation("password", "secret", "", Instant.now(), null))))
        .when(connector)
        .execute(any(), any());
    var result = evidence.collect(session, incident, admin, () -> true);
    assertThat(result.toString()).doesNotContain("secret-token", "secret");
    assertThat(evidence.calls(session, admin).toString()).doesNotContain("secret-token");
  }

  @Test
  void repeatCollectionNeverRepeatsExternalReads() {
    registry.save(target(true, null), admin);
    evidence.collect(session, incident, admin, () -> true);
    evidence.collect(session, incident, admin, () -> true);
    verify(connector, times(5)).execute(any(), any());
    assertThat(evidence.calls(session, admin)).hasSize(5);
  }

  @Test
  void cancelDuringReadDoesNotRegressSseOrSaveEvidence() {
    registry.save(target(true, null), admin);
    doAnswer(
            call -> {
              jdbc.update(
                  "UPDATE diagnosis_session SET status='CANCELLED',stage='CANCELLED' WHERE id=?",
                  session);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  "METRIC_OBSERVATION",
                  "REAL_LOCAL",
                  "must be discarded",
                  List.of(new Observation("value", "1", "count", Instant.now(), null)));
            })
        .when(connector)
        .execute(any(), any());
    assertThat(evidence.collect(session, incident, admin, () -> true)).isEmpty();
    verify(connector, times(1)).execute(any(), any());
    assertThat(evidence.calls(session, admin))
        .hasSize(1)
        .allMatch(call -> call.status().equals("CANCELLED"));
    assertThat(
            jdbc.queryForList(
                "SELECT status FROM diagnosis_event WHERE session_id=? ORDER BY sequence_id",
                String.class,
                session))
        .containsExactly("RETRIEVING", "CANCELLED");
  }

  @Test
  void terminationIsExactAndLateTerminationCannotOverwrite() {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO tool_call(id,session_id,incident_id,requested_by,service,environment,tool_name,status,observations_json,query_start_at,query_end_at,started_at) VALUES(?,?,?,'admin','oncall-alert-service','dev','query_metrics','RUNNING','[]',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
        id,
        session,
        incident);
    assertThatThrownBy(() -> evidence.finishRunning(session, "FAILED", "SECRET_RAW"))
        .isInstanceOf(BusinessException.class);
    evidence.finishRunning(session, "FAILED", "TOOL_LEASE_EXPIRED");
    evidence.finishRunning(session, "CANCELLED", "TOOL_CANCELLED");
    assertThat(jdbc.queryForObject("SELECT status FROM tool_call WHERE id=?", String.class, id))
        .isEqualTo("FAILED");
    assertThat(jdbc.queryForObject("SELECT error_code FROM tool_call WHERE id=?", String.class, id))
        .isEqualTo("TOOL_LEASE_EXPIRED");
  }

  @Test
  void changedTargetDropsInFlightObservation() {
    registry.save(target(true, null), admin);
    doAnswer(
            call -> {
              registry.save(target(false, 0L), admin);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  "METRIC_OBSERVATION",
                  "REAL_LOCAL",
                  "discard",
                  List.of(new Observation("value", "1", "count", Instant.now(), null)));
            })
        .when(connector)
        .execute(any(), any());
    assertThat(evidence.collect(session, incident, admin, () -> true)).isEmpty();
    verify(connector, times(1)).execute(any(), any());
    assertThat(evidence.calls(session, admin).getFirst().errorCode())
        .isEqualTo("TOOL_TARGET_CHANGED");
  }

  @Test
  void unknownConnectorCodeCannotBecomeTrustedEvidence() {
    registry.save(target(true, null), admin);
    doReturn(
            new ToolOutcome(
                "SUCCESS",
                "SECRET_RAW",
                "METRIC_OBSERVATION",
                "REAL_LOCAL",
                "bad",
                List.of(new Observation("v", "1", "count", Instant.now(), null))))
        .when(connector)
        .execute(any(), any());
    assertThat(evidence.collect(session, incident, admin, () -> true)).isEmpty();
    assertThat(evidence.calls(session, admin))
        .allMatch(
            call ->
                call.status().equals("FAILED") && call.errorCode().equals("TOOL_OUTPUT_INVALID"));
  }
}
