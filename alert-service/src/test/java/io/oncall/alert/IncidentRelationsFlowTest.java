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

import io.oncall.alert.incident.IncidentView;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(
    properties = {
      "spring.datasource.url=${fr008.datasource.url:jdbc:h2:mem:fr008-relations;MODE=MySQL;DB_CLOSE_DELAY=-1}",
      "spring.datasource.username=${fr008.datasource.username:sa}",
      "spring.datasource.password=${fr008.datasource.password:}",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.vector.worker-enabled=false",
      "oncall.diagnosis.worker-enabled=false",
      "oncall.recovery.worker-enabled=false",
      "oncall.postmortem.worker-enabled=false"
    })
@AutoConfigureMockMvc
class IncidentRelationsFlowTest {
  private static final String INCIDENT = "/api/v1/incidents/{id}";
  private static final String RELATIONS = INCIDENT + "/relations";
  private static final String ADMIN = "admin";
  private static final String ADMIN_PASSWORD = "test-admin-password";
  private static final String USER_PASSWORD = "fr008-test-user-password";
  private static final String RELATED = "INCIDENT_RELATED";
  private static final String REMOVED = "INCIDENT_RELATION_REMOVED";
  private static final String NOT_FOUND = "RELATION_NOT_FOUND";
  private static final String DENIED = "ACTION_PERMISSION_DENIED";

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;

  @Test
  void createsListsUnlinksAndRebuildsAcrossBothEndpointsWithoutSideEffects() throws Exception {
    var source = incident("prod", "OPEN");
    var target = incident("prod", "ACKNOWLEDGED");
    jdbc.update(
        """
        INSERT INTO notification_task
          (id,incident_id,kind,status,message_text,attempts,next_attempt_at,created_at)
        VALUES (?,?,'INCIDENT_CREATED','PENDING','existing notification',2,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
        """,
        uuid(),
        source.id());
    var before = sideEffects(source, target);
    var sourceView = incidentView(source);
    var targetView = incidentView(target);
    String key = uuid();

    var created = ok(create(source, target.id(), "shared dependency", key, ADMIN));
    String relationId = id(created);
    assertRelation(created, relationId, targetView, "shared dependency", null);
    assertThat(ok(create(source, target.id(), "shared dependency", key, ADMIN))).isEqualTo(created);
    assertThat(list(source, false, ADMIN, 1, 20, 1)).containsExactly(created);
    assertRelation(
        list(target, false, ADMIN, 1, 20, 1).getFirst(),
        relationId,
        sourceView,
        "shared dependency",
        null);
    assertEvents(source, RELATED);
    assertEvents(target, RELATED);
    assertThat(sideEffects(source, target)).isEqualTo(before);

    var removed = ok(unlink(target, relationId, "dependency separated", ADMIN));
    assertRelation(removed, relationId, sourceView, "shared dependency", "dependency separated");
    assertThat(removed.path("createdAt")).isEqualTo(created.path("createdAt"));
    assertThat(list(source, false, ADMIN, 1, 20, 0)).isEmpty();
    assertThat(list(target, false, ADMIN, 1, 20, 0)).isEmpty();
    assertRelation(
        list(source, true, ADMIN, 1, 20, 1).getFirst(),
        relationId,
        targetView,
        "shared dependency",
        "dependency separated");
    assertThat(list(target, true, ADMIN, 1, 20, 1)).containsExactly(removed);
    assertThat(sideEffects(source, target)).isEqualTo(before);

    var rebuilt = ok(create(target, source.id(), "dependency returned", uuid(), ADMIN));
    assertThat(id(rebuilt)).isNotEqualTo(relationId);
    assertRelation(rebuilt, id(rebuilt), sourceView, "dependency returned", null);
    assertRelation(
        list(source, false, ADMIN, 1, 20, 1).getFirst(),
        id(rebuilt),
        targetView,
        "dependency returned",
        null);
    assertThat(list(target, false, ADMIN, 1, 20, 1)).containsExactly(rebuilt);
    assertThat(list(target, true, ADMIN, 1, 20, 2)).containsExactlyInAnyOrder(removed, rebuilt);
    assertThat(
            List.of(
                list(target, true, ADMIN, 1, 1, 2).getFirst(),
                list(target, true, ADMIN, 2, 1, 2).getFirst()))
        .containsExactlyInAnyOrder(removed, rebuilt);
    assertThat(list(target, true, ADMIN, 3, 1, 2)).isEmpty();
    assertEvents(source, RELATED, REMOVED, RELATED);
    assertEvents(target, RELATED, REMOVED, RELATED);
    assertThat(sideEffects(source, target)).isEqualTo(before);
  }

  @Test
  void rejectsSelfCrossEnvironmentAndMissingIdempotencyKey() throws Exception {
    var source = incident("prod", "OPEN");
    var differentEnvironment = incident("dev", "OPEN");
    var sameEnvironment = incident("prod", "OPEN");

    error(create(source, source.id(), "self", uuid(), ADMIN), 400, "INCIDENT_RELATION_SELF");
    error(
        create(source, differentEnvironment.id(), "cross environment", uuid(), ADMIN),
        409,
        "INCIDENT_RELATION_ENVIRONMENT_MISMATCH");
    create(source, sameEnvironment.id(), "missing key", null, ADMIN)
        .andExpect(status().isBadRequest());
    assertThat(list(source, true, ADMIN, 1, 20, 0)).isEmpty();
    assertEvents(source);
    assertEvents(differentEnvironment);
    assertEvents(sameEnvironment);
  }

  @Test
  void unreadableEndpointLooksLikeMissingTargetForCreateAndUnlink() throws Exception {
    var source = incident("prod", "OPEN");
    var target = incident("prod", "OPEN");
    String writer = user(List.of(source.service()), List.of("incident:write"));

    var hiddenTarget =
        error(create(source, target.id(), "private", uuid(), writer), 404, NOT_FOUND);
    var missingTarget = error(create(source, uuid(), "private", uuid(), writer), 404, NOT_FOUND);
    assertThat(hiddenTarget.path("message")).isEqualTo(missingTarget.path("message"));
    assertThat(list(source, true, ADMIN, 1, 20, 0)).isEmpty();
    String relationId = id(ok(create(source, target.id(), "private", uuid(), ADMIN)));
    var hiddenRelation =
        error(unlink(source, relationId, "private unlink", writer), 404, NOT_FOUND);
    var missingRelation = error(unlink(source, uuid(), "private unlink", writer), 404, NOT_FOUND);
    assertThat(hiddenRelation.path("message")).isEqualTo(missingRelation.path("message"));
    assertThat(list(source, false, ADMIN, 1, 20, 1)).hasSize(1);
    assertEvents(source, RELATED);
    assertEvents(target, RELATED);
  }

  @Test
  void bothMutationsRequireIncidentWriteEvenWithReadAccessToBothEndpoints() throws Exception {
    var source = incident("prod", "OPEN");
    var target = incident("prod", "OPEN");
    String reader = user(List.of(source.service(), target.service()), List.of());

    error(create(source, target.id(), "denied", uuid(), reader), 403, DENIED);
    assertThat(list(source, true, reader, 1, 20, 0)).isEmpty();
    var created = ok(create(source, target.id(), "permitted", uuid(), ADMIN));
    assertThat(list(source, false, reader, 1, 20, 1)).containsExactly(created);
    error(unlink(source, id(created), "denied", reader), 403, DENIED);
    assertThat(list(source, false, ADMIN, 1, 20, 1)).containsExactly(created);
    assertEvents(source, RELATED);
    assertEvents(target, RELATED);
  }

  @Test
  void revokedScopeFiltersCurrentRowsHistoryTotalsAndTimelineBeforePagination() throws Exception {
    var source = incident("prod", "OPEN");
    var hidden = incident("prod", "OPEN");
    var visible = incident("prod", "OPEN");
    var permissions = List.of("incident:write");
    String writer =
        user(List.of(source.service(), hidden.service(), visible.service()), permissions);
    String key = uuid();

    var historical = ok(create(source, hidden.id(), "hidden old", uuid(), writer));
    ok(unlink(source, id(historical), "hidden removal", writer));
    var retained = ok(create(source, visible.id(), "visible relation", uuid(), writer));
    var active = ok(create(source, hidden.id(), "hidden active", key, writer));
    assertThat(list(source, false, writer, 1, 20, 2)).containsExactlyInAnyOrder(active, retained);
    assertThat(list(source, true, writer, 1, 20, 3)).hasSize(3);
    var timeline = timeline(source, writer);
    assertThat(timeline.stream().map(event -> event.path("eventType").asText()))
        .containsExactly(RELATED, REMOVED, RELATED, RELATED);

    saveUser(writer, 0, List.of(source.service(), visible.service()), permissions);

    for (boolean history : List.of(false, true)) {
      assertThat(list(source, history, writer, 1, 1, 1)).containsExactly(retained);
      assertThat(list(source, history, writer, 2, 1, 1)).isEmpty();
    }
    assertThat(timeline(source, writer)).containsExactly(timeline.get(2));
    error(create(source, hidden.id(), "hidden active", key, writer), 404, NOT_FOUND);
    error(unlink(source, id(active), "hidden unlink", writer), 404, NOT_FOUND);
    assertThat(list(source, true, ADMIN, 1, 20, 3)).hasSize(3);
    assertThat(timeline(source, ADMIN)).containsExactlyElementsOf(timeline);
  }

  @Test
  void concurrentReverseCreatesAndRepeatedUnlinksPersistOneChangePerEndpoint() throws Exception {
    var source = incident("prod", "OPEN");
    var target = incident("prod", "OPEN");
    var relations =
        race(
            () -> ok(create(source, target.id(), "forward", uuid(), ADMIN)),
            () -> ok(create(target, source.id(), "reverse", uuid(), ADMIN)));
    String relationId = id(relations.getFirst());
    assertThat(id(relations.getLast())).isEqualTo(relationId);
    assertThat(list(source, true, ADMIN, 1, 20, 1)).containsExactly(relations.getFirst());
    assertThat(list(target, true, ADMIN, 1, 20, 1)).containsExactly(relations.getLast());
    assertEvents(source, RELATED);
    assertEvents(target, RELATED);

    var removals =
        race(
            () -> ok(unlink(source, relationId, "forward removal", ADMIN)),
            () -> ok(unlink(target, relationId, "reverse removal", ADMIN)));
    var stored = list(source, true, ADMIN, 1, 20, 1).getFirst();
    assertThat(stored.path("unlinkReason").asText()).isIn("forward removal", "reverse removal");
    assertThat(stored.path("unlinkedAt").asText()).isNotBlank();
    assertThat(removals).containsExactly(stored, list(target, true, ADMIN, 1, 20, 1).getFirst());
    assertThat(ok(unlink(source, relationId, "later retry", ADMIN))).isEqualTo(stored);
    assertThat(list(source, false, ADMIN, 1, 20, 0)).isEmpty();
    assertThat(list(target, false, ADMIN, 1, 20, 0)).isEmpty();
    assertEvents(source, RELATED, REMOVED);
    assertEvents(target, RELATED, REMOVED);
  }

  private Incident incident(String environment, String status) {
    String id = uuid();
    String service = "fr008-" + id;
    jdbc.update(
        """
        INSERT INTO incident
          (id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,
           alert_count,version,first_occurred_at,last_observed_at)
        VALUES (?,?,?,'SEV2',?,?,?,'cluster','namespace',3,7,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
        """,
        id,
        id,
        "Incident " + id,
        status,
        service,
        environment);
    return new Incident(id, service);
  }

  private List<List<Map<String, Object>>> sideEffects(Incident source, Incident target) {
    return List.of(
        jdbc.queryForList(
            "SELECT * FROM incident WHERE id IN (?,?) ORDER BY id", source.id(), target.id()),
        jdbc.queryForList(
            "SELECT * FROM notification_task WHERE incident_id IN (?,?) ORDER BY id",
            source.id(),
            target.id()),
        jdbc.queryForList(
            "SELECT * FROM work_order WHERE incident_id IN (?,?) ORDER BY id",
            source.id(),
            target.id()),
        jdbc.queryForList(
            "SELECT * FROM incident_ticket_rel WHERE incident_id IN (?,?) ORDER BY incident_id,work_order_id",
            source.id(),
            target.id()));
  }

  private String user(List<String> services, List<String> permissions) throws Exception {
    String username = "fr008-" + uuid().substring(0, 12);
    saveUser(username, -1, services, permissions);
    return username;
  }

  private void saveUser(
      String username, long version, List<String> services, List<String> permissions)
      throws Exception {
    var body =
        Map.of(
            "expectedVersion",
            version,
            "displayName",
            username,
            "role",
            "VIEWER",
            "enabled",
            true,
            "services",
            services,
            "environments",
            List.of("prod"),
            "password",
            USER_PASSWORD,
            "permissions",
            permissions);
    mvc.perform(
            put("/api/v1/admin/users/{username}", username)
                .with(httpBasic(ADMIN, ADMIN_PASSWORD))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(body)))
        .andExpect(status().isOk());
  }

  private ResultActions create(
      Incident source, String target, String reason, String key, String actor) throws Exception {
    var request =
        post(RELATIONS, source.id())
            .with(httpBasic(actor, password(actor)))
            .header("X-OnCall-Client", "web")
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                mapper.writeValueAsBytes(Map.of("targetIncidentId", target, "reason", reason)));
    if (key != null) request.header("Idempotency-Key", key);
    return mvc.perform(request);
  }

  private ResultActions unlink(Incident source, String relationId, String reason, String actor)
      throws Exception {
    return mvc.perform(
        post(RELATIONS + "/{relationId}/unlink", source.id(), relationId)
            .with(httpBasic(actor, password(actor)))
            .header("X-OnCall-Client", "web")
            .contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(Map.of("reason", reason))));
  }

  private List<JsonNode> list(
      Incident incident, boolean history, String actor, int page, int size, int total)
      throws Exception {
    var result =
        mvc.perform(
                get(RELATIONS, incident.id())
                    .with(httpBasic(actor, password(actor)))
                    .param("page", Integer.toString(page))
                    .param("size", Integer.toString(size))
                    .param("history", Boolean.toString(history)))
            .andExpect(jsonPath("$.data.items").isArray())
            .andExpect(jsonPath("$.data.total").value(total))
            .andExpect(jsonPath("$.data.page").value(page))
            .andExpect(jsonPath("$.data.size").value(size));
    return elements(ok(result).path("items"));
  }

  private JsonNode incidentView(Incident incident) throws Exception {
    return ok(mvc.perform(get(INCIDENT, incident.id()).with(httpBasic(ADMIN, ADMIN_PASSWORD))));
  }

  private List<JsonNode> timeline(Incident incident, String actor) throws Exception {
    return elements(
        ok(
            mvc.perform(
                    get(INCIDENT + "/timeline", incident.id())
                        .with(httpBasic(actor, password(actor))))
                .andExpect(jsonPath("$.data").isArray())));
  }

  private void assertEvents(Incident incident, String... expected) throws Exception {
    assertThat(timeline(incident, ADMIN).stream().map(event -> event.path("eventType").asText()))
        .containsExactly(expected);
  }

  private void assertRelation(
      JsonNode relation, String relationId, JsonNode other, String reason, String unlinkReason) {
    assertThat(id(relation)).isEqualTo(relationId);
    assertThat(relation.path("type").asText()).isEqualTo("RELATED");
    assertThat(relation.path("otherIncident")).isEqualTo(other);
    assertThat(relation.path("reason").asText()).isEqualTo(reason);
    assertThat(relation.path("createdBy").asText()).isEqualTo(ADMIN);
    assertThat(relation.path("createdAt").asText()).isNotBlank();
    if (unlinkReason == null) {
      assertThat(relation.path("unlinkReason").isNull()).isTrue();
      assertThat(relation.path("unlinkedBy").isNull()).isTrue();
      assertThat(relation.path("unlinkedAt").isNull()).isTrue();
    } else {
      assertThat(relation.path("unlinkReason").asText()).isEqualTo(unlinkReason);
      assertThat(relation.path("unlinkedBy").asText()).isEqualTo(ADMIN);
      assertThat(relation.path("unlinkedAt").asText()).isNotBlank();
    }
  }

  private JsonNode ok(ResultActions result) throws Exception {
    return response(result.andExpect(status().isOk())).path("data");
  }

  private JsonNode error(ResultActions result, int statusCode, String code) throws Exception {
    return response(
        result.andExpect(status().is(statusCode)).andExpect(jsonPath("$.code").value(code)));
  }

  private JsonNode response(ResultActions result) throws Exception {
    return mapper.readTree(result.andReturn().getResponse().getContentAsByteArray());
  }

  private static List<JsonNode> elements(JsonNode array) {
    return StreamSupport.stream(array.spliterator(), false).toList();
  }

  private static List<JsonNode> race(Callable<JsonNode> forward, Callable<JsonNode> reverse)
      throws Exception {
    var executor = Executors.newFixedThreadPool(2);
    var start = new CyclicBarrier(2);
    try {
      var first =
          executor.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return forward.call();
              });
      var second =
          executor.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return reverse.call();
              });
      return List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
    } finally {
      executor.shutdownNow();
    }
  }

  private static String id(JsonNode relation) {
    String id = relation.path("relationId").asText();
    assertThat(id).isNotBlank();
    return id;
  }

  private static String password(String actor) {
    return ADMIN.equals(actor) ? ADMIN_PASSWORD : USER_PASSWORD;
  }

  private static String uuid() {
    return UUID.randomUUID().toString();
  }

  private record Incident(String id, String service) {}
}
