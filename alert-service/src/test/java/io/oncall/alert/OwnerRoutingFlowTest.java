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
package io.oncall.alert;

import io.oncall.alert.incident.IncidentAggregator;
import io.oncall.alert.incident.IncidentNotes;
import io.oncall.alert.incident.OwnerRouting;
import io.oncall.alert.ingest.AlertIngestion;
import io.oncall.alert.ingest.GenericAlert;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:ownerrouting;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.notification.enabled=false",
      "oncall.messaging.mode=local",
      "oncall.diagnosis.worker-enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.vector.enabled=false",
      "oncall.recovery.worker-enabled=false"
    })
@AutoConfigureMockMvc
@Transactional
class OwnerRoutingFlowTest {
  @Autowired OwnerRouting routing;
  @Autowired IncidentNotes notes;
  @Autowired AlertIngestion ingestion;
  @Autowired IncidentAggregator aggregator;
  @Autowired JdbcTemplate jdbc;
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  Authentication admin =
      new UsernamePasswordAuthenticationToken(
          "admin", null, AuthorityUtils.createAuthorityList("ROLE_ADMIN"));
  Authentication operator =
      new UsernamePasswordAuthenticationToken(
          "operator", null, AuthorityUtils.createAuthorityList("ROLE_ONCALL"));

  String incident(String service) {
    String unique = UUID.randomUUID().toString();
    var now = Instant.now();
    ingestion.accept(
        "generic-demo",
        unique,
        new GenericAlert(
            unique,
            "FIRING",
            "SEV3",
            "Pool exhausted",
            "POOL",
            service,
            "dev",
            "local",
            unique,
            "pod",
            now,
            now),
        unique);
    String event =
        jdbc.queryForObject(
            "SELECT id FROM alert_event WHERE source_event_id=?", String.class, unique);
    aggregator.consume(event);
    return jdbc.queryForObject(
        "SELECT incident_id FROM incident_alert_rel WHERE event_id=?", String.class, event);
  }

  @Test
  void routesOwnerWithoutAcknowledgingAndRecordsSnapshot() {
    routing.save(
        "orders",
        new OwnerRouting.SaveRoute("order-service", "dev", "operator", "订单组", true, 0L),
        admin);
    String id = incident("order-service");
    assertThat(routing.owner(id, operator).ownerId()).isEqualTo("operator");
    assertThat(jdbc.queryForMap("SELECT status,assignee_id FROM incident WHERE id=?", id))
        .containsEntry("status", "OPEN")
        .containsEntry("assignee_id", null);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident_timeline WHERE incident_id=? AND event_type='OWNER_ROUTED'",
                Integer.class,
                id))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM owner_route_history WHERE route_id='orders'", Integer.class))
        .isEqualTo(1);
  }

  @Test
  void forbidsUnauthorizedRouteChangesAndInvalidOwners() throws Exception {
    mvc.perform(get("/api/v1/admin/routes").with(httpBasic("operator", "test-operator-password")))
        .andExpect(status().isForbidden());
    assertThatThrownBy(
            () ->
                routing.save(
                    "bad",
                    new OwnerRouting.SaveRoute(
                        "other-service", "prod", "operator", "ops", true, 0L),
                    admin))
        .hasMessageContaining("负责人");
    routing.save(
        "good",
        new OwnerRouting.SaveRoute("order-service", "dev", "operator", "ops", true, 0L),
        admin);
    assertThatThrownBy(
            () ->
                routing.save(
                    "good",
                    new OwnerRouting.SaveRoute(
                        "order-service", "dev", "operator", "ops", false, 0L),
                    admin))
        .hasMessageContaining("更新");
  }

  @Test
  void escalationsAreVersionedAuditedAndEachGetsNewNotification() throws Exception {
    String id = incident("order-service");
    var first = routing.escalate(id, new OwnerRouting.Escalate("SEV2", "扩大影响", 0L), operator);
    var second =
        routing.escalate(
            id, new OwnerRouting.Escalate("SEV1", "核心业务中断", first.version()), operator);
    assertThat(second.severity()).isEqualTo("SEV1");
    assertThat(routing.owner(id, operator).severitySource()).isEqualTo("MANUAL");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification_task WHERE incident_id=?", Integer.class, id))
        .isEqualTo(3);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident_timeline WHERE incident_id=? AND event_type='MANUAL_ESCALATION'",
                Integer.class,
                id))
        .isEqualTo(2);
    mvc.perform(
            post("/api/v1/incidents/" + id + "/escalations")
                .with(httpBasic("operator", "test-operator-password"))
                .header("X-OnCall-Client", "web")
                .contentType("application/json")
                .content("{\"severity\":\"SEV1\",\"reason\":\"重试\",\"expectedVersion\":0}"))
        .andExpect(status().isConflict());
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification_task WHERE incident_id=?", Integer.class, id))
        .isEqualTo(3);
  }

  @Test
  void cannotEscalateOutOfScopeOrClosedOrDowngrade() {
    String id = incident("other-service");
    assertThatThrownBy(
            () -> routing.escalate(id, new OwnerRouting.Escalate("SEV1", "处理", 0L), operator))
        .isInstanceOf(io.oncall.common.BusinessException.class);
    String own = incident("order-service");
    assertThatThrownBy(
            () -> routing.escalate(own, new OwnerRouting.Escalate("SEV4", "降级", 0L), operator))
        .hasMessageContaining("更高");
    jdbc.update("UPDATE incident SET status='CLOSED' WHERE id=?", own);
    assertThatThrownBy(
            () -> routing.escalate(own, new OwnerRouting.Escalate("SEV1", "关闭后升级", 0L), operator))
        .hasMessageContaining("关闭");
  }

  @Test
  void viewerCannotBeConfiguredAsResponsibleOwner() {
    jdbc.update("UPDATE managed_user SET role_name='VIEWER' WHERE username='operator'");
    assertThatThrownBy(
            () ->
                routing.save(
                    "viewer",
                    new OwnerRouting.SaveRoute("order-service", "dev", "operator", "ops", true, 0L),
                    admin))
        .isInstanceOf(io.oncall.common.BusinessException.class)
        .hasMessageContaining("负责人");
  }

  @Test
  void disabledOrRevokedOwnersLeaveNewIncidentsUnassigned() {
    routing.save(
        "orders",
        new OwnerRouting.SaveRoute("order-service", "dev", "operator", "ops", true, 0L),
        admin);
    jdbc.update("UPDATE managed_user SET enabled=FALSE WHERE username='operator'");
    String id = incident("order-service");
    assertThat(routing.owner(id, admin).ownerId()).isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident_timeline WHERE incident_id=? AND event_type='OWNER_ROUTE_UNAVAILABLE'",
                Integer.class,
                id))
        .isEqualTo(1);
    jdbc.update(
        "UPDATE managed_user SET enabled=TRUE,environments_json='[]' WHERE username='operator'");
    String revoked = incident("order-service");
    assertThat(routing.owner(revoked, admin).ownerId()).isNull();
  }

  @Test
  void routeEditsPreserveIncidentOwnerAndHistoricalSnapshots() {
    routing.save(
        "orders",
        new OwnerRouting.SaveRoute("order-service", "dev", "operator", "first-team", true, 0L),
        admin);
    String original = incident("order-service");
    routing.save(
        "orders",
        new OwnerRouting.SaveRoute("order-service", "dev", "admin", "next-team", true, 1L),
        admin);
    assertThat(routing.owner(original, admin).ownerTeam()).isEqualTo("first-team");
    assertThat(routing.owner(incident("order-service"), admin).ownerTeam()).isEqualTo("next-team");
    assertThat(
            jdbc.queryForList(
                "SELECT owner_team FROM owner_route_history WHERE route_id='orders' ORDER BY version",
                String.class))
        .containsExactly("first-team", "next-team");
    routing.save(
        "orders",
        new OwnerRouting.SaveRoute("order-service", "dev", "admin", "next-team", false, 2L),
        admin);
    assertThat(routing.owner(incident("order-service"), admin).ownerId()).isNull();
  }

  @Test
  void notesRejectCrossIncidentCorrectionsAndReauthorizeBeforeReplay() {
    String first = incident("order-service"), second = incident("order-service");
    var request = new IncidentNotes.Request("Original note", null, null);
    var original = notes.create(first, request, "same-key", operator);
    assertThat(notes.create(first, request, "same-key", operator).noteId())
        .isEqualTo(original.noteId());
    assertThat(notes.create(first, request, "same-key", admin).noteId())
        .isNotEqualTo(original.noteId());
    assertThat(notes.create(second, request, "same-key", operator).noteId())
        .isNotEqualTo(original.noteId());
    assertThatThrownBy(
            () ->
                notes.create(
                    second,
                    new IncidentNotes.Request("Correction", original.noteId(), "Wrong event"),
                    "correction",
                    operator))
        .isInstanceOf(io.oncall.common.BusinessException.class)
        .hasMessageContaining("备注");
    assertThat(notes.list(second, 1, 20, operator).total()).isEqualTo(1);
    jdbc.update("UPDATE managed_user SET services_json='[]' WHERE username='operator'");
    assertThatThrownBy(() -> notes.create(first, request, "same-key", operator))
        .isInstanceOf(io.oncall.common.BusinessException.class);
    assertThatThrownBy(() -> notes.list(first, 1, 20, operator))
        .isInstanceOf(io.oncall.common.BusinessException.class);
  }

  @Test
  void notesAreIndependentOfIncidentVersionAndPageWithoutLosingOriginal() {
    String id = incident("order-service");
    var original =
        notes.create(id, new IncidentNotes.Request("First finding", null, null), "first", operator);
    notes.create(
        id,
        new IncidentNotes.Request("Corrected finding", original.noteId(), "Log verification"),
        "second",
        operator);
    var firstPage = notes.list(id, 1, 1, operator);
    var secondPage = notes.list(id, 2, 1, operator);
    assertThat(firstPage.total()).isEqualTo(2);
    assertThat(firstPage.items()).hasSize(1);
    assertThat(secondPage.items()).hasSize(1);
    assertThat(firstPage.items().getFirst().noteId())
        .isNotEqualTo(secondPage.items().getFirst().noteId());
    assertThat(jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Long.class, id))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT body FROM incident_note WHERE id=?", String.class, original.noteId()))
        .isEqualTo("First finding");
    assertThatThrownBy(() -> notes.list(id, 0, 20, operator))
        .isInstanceOf(io.oncall.common.BusinessException.class);
    assertThatThrownBy(() -> notes.list(id, 1, 101, operator))
        .isInstanceOf(io.oncall.common.BusinessException.class);
  }
}
