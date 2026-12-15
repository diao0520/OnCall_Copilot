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
package io.oncall.alert.postmortem;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.knowledge.KnowledgeWorker;
import io.oncall.alert.knowledge.vector.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:postmortemflow;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.diagnosis.worker-enabled=false",
      "oncall.recovery.worker-enabled=false",
      "oncall.postmortem.worker-enabled=false",
      "oncall.tools.enabled=false",
      "oncall.requests-per-minute=20000",
      "oncall.scope-services=order-service",
      "oncall.scope-environments=dev",
      "oncall.vector.enabled=true",
      "oncall.embedding.provider=CUSTOM",
      "oncall.vector.worker-enabled=false",
      "oncall.vector.embedding-endpoint=http://127.0.0.1:19191/v1/embeddings",
      "oncall.vector.embedding-model=test-embed",
      "oncall.vector.model-revision=test-r1",
      "oncall.vector.dimension=3",
      "oncall.vector.collection=postmortem_test_vectors"
    })
@AutoConfigureMockMvc
class PostmortemFlowTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired UserDetailsService users;
  @Autowired ApplicationContext context;
  @Autowired KnowledgeWorker chunks;
  @Autowired VectorIndexWorker vectors;
  @MockitoBean EmbeddingClient embeddings;
  @MockitoBean MilvusVectorStore store;
  @MockitoSpyBean VectorProperties vectorProperties;
  String incident;
  UserDetails admin, operator;

  record Reply(int status, JsonNode root) {
    JsonNode data() {
      return root.path("data");
    }

    String code() {
      return root.path("code").asText();
    }
  }

  @BeforeEach
  void setup() {
    var manager = users;
    admin = manager.loadUserByUsername("admin");
    operator = manager.loadUserByUsername("operator");
    jdbc.update("UPDATE managed_user SET enabled=TRUE WHERE username IN ('admin','operator')");
    jdbc.update("UPDATE managed_user SET role_name='ONCALL' WHERE username='operator'");
    doAnswer(
            call -> {
              List<String> texts = call.getArgument(0);
              return texts.stream().map(x -> List.of(1f, 0f, 0f)).toList();
            })
        .when(embeddings)
        .embed(anyList());
    incident = UUID.randomUUID().toString();
    var now = Timestamp.from(Instant.now().minusSeconds(120));
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at,resolved_at,closed_at,customer_impact) VALUES(?,?,?,'SEV2','CLOSED','order-service','dev','isolated','postmortem',0,0,?,?,?,?,?)",
        incident,
        UUID.randomUUID().toString(),
        "Postmortem " + incident,
        now,
        now,
        now,
        now,
        "Isolated test impact");
    jdbc.update(
        "INSERT INTO incident_timeline(id,incident_id,event_type,summary,actor_id,occurred_at) VALUES(?,?,?,'Actual human observation','operator',?)",
        UUID.randomUUID().toString(),
        incident,
        "HUMAN_NOTE",
        now);
  }

  @AfterEach
  void restore() {
    jdbc.update("UPDATE managed_user SET enabled=TRUE WHERE username IN ('admin','operator')");
    jdbc.update("UPDATE managed_user SET role_name='ONCALL' WHERE username='operator'");
  }

  String key() {
    return UUID.randomUUID().toString();
  }

  Reply call(String path, String method, Object body, String user, String key) throws Exception {
    var request =
        switch (method) {
          case "POST" -> post("/api/v1" + path);
          case "PUT" -> put("/api/v1" + path);
          case "DELETE" -> delete("/api/v1" + path);
          default ->
              org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                  "/api/v1" + path);
        };
    if (user != null)
      request.with(
          httpBasic(user, user.equals("admin") ? "test-admin-password" : "test-operator-password"));
    request.header("X-OnCall-Client", "web");
    if (key != null) request.header("Idempotency-Key", key);
    if (body != null)
      request.contentType("application/json").content(mapper.writeValueAsBytes(body));
    var response = mvc.perform(request).andReturn().getResponse();
    return new Reply(response.getStatus(), mapper.readTree(response.getContentAsString()));
  }

  JsonNode ok(String path, String method, Object body, String user, String key, int status)
      throws Exception {
    var response = call(path, method, body, user, key);
    assertThat(response.status()).as(response.root().toString()).isEqualTo(status);
    return response.data();
  }

  JsonNode draft() throws Exception {
    return ok(
        "/incidents/" + incident + "/postmortems",
        "POST",
        Map.of("expectedIncidentVersion", 0),
        "operator",
        key(),
        200);
  }

  String id(JsonNode pm) {
    return pm.path("postmortemId").asText();
  }

  JsonNode get(JsonNode pm) throws Exception {
    return ok("/postmortems/" + id(pm), "GET", null, "operator", null, 200);
  }

  JsonNode action(JsonNode pm, String action, String user) throws Exception {
    return ok(
        "/postmortems/" + id(pm) + "/actions",
        "POST",
        Map.of(
            "action",
            action,
            "expectedVersion",
            pm.path("version").asLong(),
            "reason",
            "Human review: " + action),
        user,
        key(),
        200);
  }

  Map<String, Object> content(JsonNode pm) {
    var map = new LinkedHashMap<String, Object>();
    map.put("expectedVersion", pm.path("version").asLong());
    map.put("title", "Reviewed incident " + incident);
    map.put("summary", "Human reviewed incident summary");
    map.put("rootCause", "Insufficient evidence: unconfirmed hypothesis");
    map.put("rootCauseConfirmed", false);
    map.put("impact", "Isolated customer impact");
    map.put("actualActions", "Human checked logs; no commands executed by platform");
    map.put(
        "recoverySummary", "Recovery evidence referenced; details must be independently verified");
    map.put("limitations", "No confirmed root cause");
    map.put("actionItems", "Owner operator: manually investigate remaining questions");
    return map;
  }

  JsonNode edited() throws Exception {
    var pm = draft();
    return ok("/postmortems/" + id(pm), "PUT", content(pm), "operator", key(), 200);
  }

  JsonNode approved() throws Exception {
    return action(action(edited(), "SUBMIT", "operator"), "APPROVE", "admin");
  }

  JsonNode published() throws Exception {
    return action(approved(), "PUBLISH", "admin");
  }

  void dispatchPublish() throws Exception {
    context
        .getBean("postmortemPublishWorker")
        .getClass()
        .getMethod("dispatch")
        .invoke(context.getBean("postmortemPublishWorker"));
  }

  void makeReady(JsonNode pm) throws Exception {
    for (int i = 0; i < 50; i++) {
      chunks.dispatch();
      dispatchPublish();
      vectors.dispatch();
      if ("READY".equals(get(pm).path("indexStatus").asText())) break;
    }
    dispatchPublish();
  }

  JsonNode search(String strategy) throws Exception {
    return ok(
        "/knowledge/search",
        "POST",
        Map.of(
            "query",
            incident,
            "service",
            "order-service",
            "environment",
            "dev",
            "strategy",
            strategy,
            "allowFallback",
            true,
            "limit",
            20),
        "operator",
        null,
        200);
  }

  long rows(String table, String column, String value) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM " + table + " WHERE " + column + "=?", Long.class, value);
  }

  @Test
  void draftUsesActualIncidentAndTimelineWithoutConfirmingRootCause() throws Exception {
    var pm = draft();
    assertThat(pm.path("status").asText()).isEqualTo("DRAFT");
    assertThat(pm.path("snapshot").toString()).contains(incident, "Actual human observation");
    assertThat(pm.path("content").path("rootCauseConfirmed").asBoolean()).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"OPEN", "INVESTIGATING", "MITIGATED"})
  void unresolvedIncidentCannotGenerateDraft(String status) throws Exception {
    jdbc.update("UPDATE incident SET status=? WHERE id=?", status, incident);
    assertThat(
            call(
                    "/incidents/" + incident + "/postmortems",
                    "POST",
                    Map.of("expectedIncidentVersion", 0),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void resolvedIncidentCanCreateDraft() throws Exception {
    jdbc.update("UPDATE incident SET status='RESOLVED' WHERE id=?", incident);
    assertThat(draft().path("status").asText()).isEqualTo("DRAFT");
  }

  @Test
  void createRequestSameKeyReturnsSameDraftAndDifferentPayloadConflicts() throws Exception {
    String key = key();
    var a =
        ok(
            "/incidents/" + incident + "/postmortems",
            "POST",
            Map.of("expectedIncidentVersion", 0),
            "operator",
            key,
            200);
    var b =
        ok(
            "/incidents/" + incident + "/postmortems",
            "POST",
            Map.of("expectedIncidentVersion", 0),
            "operator",
            key,
            200);
    assertThat(id(a)).isEqualTo(id(b));
    assertThat(
            call(
                    "/incidents/" + incident + "/postmortems",
                    "POST",
                    Map.of("expectedIncidentVersion", 1),
                    "operator",
                    key)
                .status())
        .isEqualTo(409);
  }

  @Test
  void adminCannotBypassServiceScope() throws Exception {
    var pm = draft();
    jdbc.update("UPDATE incident SET service='private-service' WHERE id=?", incident);
    assertThat(call("/postmortems/" + id(pm), "GET", null, "admin", null).status()).isEqualTo(403);
    assertThat(call("/incidents/" + incident + "/postmortems", "GET", null, "admin", null).status())
        .isEqualTo(403);
  }

  @Test
  void authorCannotApproveOwnRevisionEvenAfterGainingAdminRole() throws Exception {
    var pm = action(edited(), "SUBMIT", "operator");
    jdbc.update("UPDATE managed_user SET role_name='ADMIN' WHERE username='operator'");
    assertThat(
            call(
                    "/postmortems/" + id(pm) + "/actions",
                    "POST",
                    Map.of(
                        "action",
                        "APPROVE",
                        "expectedVersion",
                        pm.path("version").asLong(),
                        "reason",
                        "self review"),
                    "operator",
                    key())
                .status())
        .isEqualTo(403);
  }

  @Test
  void nonAdminCannotReviewAndAdminCannotSubmitAnotherAuthorsDraft() throws Exception {
    var pm = edited();
    assertThat(
            call(
                    "/postmortems/" + id(pm) + "/actions",
                    "POST",
                    Map.of(
                        "action",
                        "SUBMIT",
                        "expectedVersion",
                        pm.path("version").asLong(),
                        "reason",
                        "Not author"),
                    "admin",
                    key())
                .status())
        .isEqualTo(403);
    pm = action(pm, "SUBMIT", "operator");
    assertThat(
            call(
                    "/postmortems/" + id(pm) + "/actions",
                    "POST",
                    Map.of(
                        "action",
                        "APPROVE",
                        "expectedVersion",
                        pm.path("version").asLong(),
                        "reason",
                        "No review role"),
                    "operator",
                    key())
                .status())
        .isEqualTo(403);
  }

  @Test
  void rejectRequiresRevisionAndResubmissionBeforeApproval() throws Exception {
    var pm = action(action(edited(), "SUBMIT", "operator"), "REJECT", "admin");
    assertThat(pm.path("status").asText()).isEqualTo("CHANGES_REQUESTED");
    pm = ok("/postmortems/" + id(pm), "PUT", content(pm), "operator", key(), 200);
    pm = action(action(pm, "SUBMIT", "operator"), "APPROVE", "admin");
    assertThat(pm.path("status").asText()).isEqualTo("APPROVED");
    assertThat(pm.path("reviewedHash")).isEqualTo(pm.path("contentHash"));
  }

  @Test
  void staleEditVersionConflictsWithoutOverwritingContent() throws Exception {
    var pm = edited();
    var body = content(pm);
    body.put("expectedVersion", 0);
    body.put("summary", "stale overwrite");
    assertThat(call("/postmortems/" + id(pm), "PUT", body, "operator", key()).status())
        .isEqualTo(409);
    assertThat(get(pm).path("content").path("summary").asText()).isNotEqualTo("stale overwrite");
  }

  @Test
  void approvedContentCannotBeEditedAndRequiresNewRevision() throws Exception {
    var pm = approved();
    assertThat(call("/postmortems/" + id(pm), "PUT", content(pm), "operator", key()).status())
        .isEqualTo(409);
    var revised = action(pm, "REVISE", "operator");
    assertThat(revised.path("revision").asInt()).isGreaterThan(pm.path("revision").asInt());
    assertThat(revised.path("status").asText()).isEqualTo("DRAFT");
    assertThat(
            call(
                    "/postmortems/" + id(pm) + "/actions",
                    "POST",
                    Map.of(
                        "action",
                        "PUBLISH",
                        "expectedVersion",
                        revised.path("version").asLong(),
                        "reason",
                        "Old approval"),
                    "admin",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void unreviewedDraftCannotPublish() throws Exception {
    var pm = edited();
    assertThat(
            call(
                    "/postmortems/" + id(pm) + "/actions",
                    "POST",
                    Map.of(
                        "action",
                        "PUBLISH",
                        "expectedVersion",
                        pm.path("version").asLong(),
                        "reason",
                        "skip review"),
                    "admin",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void failedPublicationRollsBackKnowledgeAndCanRetrySameRequest() throws Exception {
    var pm = approved();
    String postmortemId = id(pm);
    String path = "/postmortems/" + postmortemId + "/actions";
    String requestKey = key();
    var body =
        Map.of(
            "action",
            "PUBLISH",
            "expectedVersion",
            pm.path("version").asLong(),
            "reason",
            "Publish approved revision");
    long before = jdbc.queryForObject("SELECT COUNT(*) FROM kb_ingestion_task", Long.class);
    jdbc.execute(
        "ALTER TABLE postmortem ADD CONSTRAINT injected_publication_failure "
            + "CHECK (status <> 'PUBLISHED' OR id <> '"
            + postmortemId
            + "')");
    try {
      assertThat(call(path, "POST", body, "admin", requestKey).status()).isEqualTo(503);
      var rolledBack = get(pm);
      assertThat(rolledBack.path("status").asText()).isEqualTo("APPROVED");
      assertThat(rolledBack.path("version").asLong()).isEqualTo(pm.path("version").asLong());
      assertThat(rows("kb_document", "managed_postmortem_id", postmortemId)).isZero();
      assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_ingestion_task", Long.class))
          .isEqualTo(before);
    } finally {
      jdbc.execute("ALTER TABLE postmortem DROP CONSTRAINT injected_publication_failure");
    }
    var retried = ok(path, "POST", body, "admin", requestKey, 200);
    assertThat(retried.path("status").asText()).isEqualTo("PUBLISHED");
    assertThat(rows("kb_document", "managed_postmortem_id", postmortemId)).isEqualTo(1);
    assertThat(rows("kb_document_version", "document_id", retried.path("kbDocumentId").asText()))
        .isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_ingestion_task", Long.class))
        .isEqualTo(before + 1);
  }

  @Test
  void publicationCreatesOneManagedKnowledgeVersionUnderConcurrentRetries() throws Exception {
    var pm = approved();
    final String postmortemId = id(pm);
    var gate = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    var body =
        Map.of(
            "action",
            "PUBLISH",
            "expectedVersion",
            pm.path("version").asLong(),
            "reason",
            "Publish approved revision");
    try {
      var a =
          pool.submit(
              () -> {
                gate.await();
                return call(
                    "/postmortems/" + postmortemId + "/actions",
                    "POST",
                    body,
                    "admin",
                    "same-publish-" + postmortemId);
              });
      var b =
          pool.submit(
              () -> {
                gate.await();
                return call(
                    "/postmortems/" + postmortemId + "/actions",
                    "POST",
                    body,
                    "admin",
                    "same-publish-" + postmortemId);
              });
      gate.countDown();
      assertThat(a.get(15, TimeUnit.SECONDS).status()).isEqualTo(200);
      assertThat(b.get(15, TimeUnit.SECONDS).status()).isEqualTo(200);
    } finally {
      pool.shutdownNow();
    }
    pm = get(pm);
    assertThat(pm.path("kbDocumentId").asText()).isNotBlank();
    assertThat(rows("kb_document", "managed_postmortem_id", id(pm))).isEqualTo(1);
    assertThat(rows("kb_document_version", "document_id", pm.path("kbDocumentId").asText()))
        .isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"KEYWORD", "DENSE", "HYBRID"})
  void publishedButUnindexedRevisionCannotEnterAnySearch(String strategy) throws Exception {
    var pm = published();
    chunks.dispatch();
    var hits = search(strategy).path("items");
    assertThat(hits.toString()).doesNotContain(pm.path("kbDocumentId").asText());
  }

  @Test
  void readyIndexAllowsRecallWithRealVersionAndChunkReferences() throws Exception {
    var pm = published();
    makeReady(pm);
    pm = get(pm);
    assertThat(pm.path("indexStatus").asText()).isEqualTo("READY");
    var result = search("KEYWORD").path("items");
    assertThat(result.toString())
        .contains(pm.path("kbDocumentId").asText(), pm.path("kbVersionId").asText());
  }

  @Test
  void failedIndexRemainsUnsearchableAndRetryUsesSameKnowledgeVersion() throws Exception {
    var pm = published();
    doThrow(new IllegalStateException("simulated offline")).when(embeddings).embed(anyList());
    for (int i = 0; i < 5; i++) {
      chunks.dispatch();
      dispatchPublish();
      vectors.dispatch();
    }
    var after = get(pm);
    assertThat(after.path("indexStatus").asText()).isNotEqualTo("READY");
    assertThat(search("KEYWORD").path("items").toString())
        .doesNotContain(after.path("kbDocumentId").asText());
    String version = after.path("kbVersionId").asText();
    action(after, "RETRY_INDEX", "admin");
    doAnswer(
            call -> {
              List<String> texts = call.getArgument(0);
              return texts.stream().map(x -> List.of(1f, 0f, 0f)).toList();
            })
        .when(embeddings)
        .embed(anyList());
    makeReady(pm);
    assertThat(get(pm).path("indexStatus").asText()).isEqualTo("READY");
    assertThat(get(pm).path("kbVersionId").asText()).isEqualTo(version);
  }

  @Test
  void withdrawalFiltersImmediatelyEvenWhenMilvusDeleteIsUnavailable() throws Exception {
    var pm = published();
    makeReady(pm);
    pm = get(pm);
    doThrow(new IllegalStateException("simulated vector delete offline"))
        .when(store)
        .deleteVersion(anyString());
    action(pm, "WITHDRAW", "admin");
    vectors.dispatch();
    assertThat(search("KEYWORD").path("items").toString())
        .doesNotContain(pm.path("kbDocumentId").asText());
    assertThat(get(pm).path("status").asText()).isEqualTo("WITHDRAWN");
  }

  @Test
  void managedKnowledgeCannotBePublishedThroughGenericEndpoint() throws Exception {
    var pm = published();
    String doc = pm.path("kbDocumentId").asText();
    assertThat(
            call(
                    "/knowledge/documents/" + doc + "/publish",
                    "POST",
                    Map.of("versionId", pm.path("kbVersionId").asText(), "expectedVersion", 0),
                    "admin",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void managedKnowledgeCannotReceiveGenericContentVersion() throws Exception {
    var pm = published();
    var upload =
        Map.of(
            "title",
            "Bypass",
            "docType",
            "POSTMORTEM",
            "service",
            "order-service",
            "environment",
            "dev",
            "visibility",
            "SCOPE",
            "filename",
            "bypass.md",
            "content",
            "# unauthorized overwrite",
            "expectedVersion",
            0);
    assertThat(
            call(
                    "/knowledge/documents/" + pm.path("kbDocumentId").asText() + "/versions",
                    "POST",
                    upload,
                    "admin",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void managedKnowledgeCannotBeDeletedOrReindexedThroughGenericEndpoints() throws Exception {
    var pm = published();
    String doc = pm.path("kbDocumentId").asText();
    assertThat(
            call(
                    "/knowledge/documents/" + doc + "?expectedVersion=0",
                    "DELETE",
                    null,
                    "admin",
                    key())
                .status())
        .isEqualTo(409);
    assertThat(
            call(
                    "/knowledge/documents/" + doc + "/reindex",
                    "POST",
                    Map.of("expectedVersion", 0),
                    "admin",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void disabledReviewerCannotPublishPreviouslyApprovedRevision() throws Exception {
    var pm = approved();
    jdbc.update("UPDATE managed_user SET enabled=FALSE WHERE username='admin'");
    assertThat(
            call(
                    "/postmortems/" + id(pm) + "/actions",
                    "POST",
                    Map.of(
                        "action",
                        "PUBLISH",
                        "expectedVersion",
                        pm.path("version").asLong(),
                        "reason",
                        "Disabled reviewer"),
                    "operator",
                    key())
                .status())
        .isIn(401, 403);
  }

  @Test
  void creatingRequestCannotInjectApprovedStateOrConfirmedRootCause() throws Exception {
    var pm =
        ok(
            "/incidents/" + incident + "/postmortems",
            "POST",
            Map.of("expectedIncidentVersion", 0, "status", "APPROVED", "rootCauseConfirmed", true),
            "operator",
            key(),
            200);
    assertThat(pm.path("status").asText()).isEqualTo("DRAFT");
    assertThat(pm.path("content").path("rootCauseConfirmed").asBoolean()).isFalse();
  }

  @Test
  void cachedRetrievalAndDiagnosisHideWithdrawnPostmortem() throws Exception {
    var pm = published();
    makeReady(pm);
    pm = get(pm);
    var retrieval = search("KEYWORD");
    assertThat(retrieval.path("items")).isNotEmpty();
    var hit = retrieval.path("items").get(0);
    String session = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO diagnosis_session(id,incident_id,requested_by,status,stage,snapshot_json,evidence_json,report_json,model,provider,prompt_version,attempt,created_at,completed_at) VALUES(?,?,?,'COMPLETED','COMPLETED','{}',?,?,?,?,?,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
        session,
        incident,
        "operator",
        mapper.writeValueAsString(List.of(hit)),
        "{\"summary\":\"historical diagnosis\",\"possibleCauses\":[],\"troubleshootingSteps\":[],\"knowledgeSources\":[],\"limitations\":[]}",
        "fixture",
        "LOCAL",
        "fixture-v1");
    var before = ok("/diagnoses/" + session, "GET", null, "operator", null, 200);
    assertThat(before.path("report").isNull()).isFalse();
    action(pm, "WITHDRAW", "admin");
    var cached =
        ok(
            "/knowledge/retrieval-sessions/" + retrieval.path("retrievalSessionId").asText(),
            "GET",
            null,
            "operator",
            null,
            200);
    assertThat(cached.path("items")).isEmpty();
    var after = ok("/diagnoses/" + session, "GET", null, "operator", null, 200);
    assertThat(after.path("report").isNull()).isTrue();
    assertThat(after.path("evidenceCurrent").asBoolean()).isFalse();
  }

  @Test
  void vectorConfigurationDisabledNeverLeaksManagedPostmortemThroughKeywordFallback()
      throws Exception {
    doReturn(false).when(vectorProperties).enabled();
    var pm = published();
    chunks.dispatch();
    dispatchPublish();
    assertThat(get(pm).path("indexStatus").asText()).isNotEqualTo("READY");
    assertThat(search("KEYWORD").path("items").toString())
        .doesNotContain(pm.path("kbDocumentId").asText());
  }

  @Test
  void publishedRevisionRemainsImmutableAndNewRevisionDoesNotInheritReviewHash() throws Exception {
    var pm = published();
    makeReady(pm);
    pm = get(pm);
    int previous = pm.path("revision").asInt();
    var revised = action(pm, "REVISE", "operator");
    assertThat(revised.path("revision").asInt()).isEqualTo(previous + 1);
    assertThat(revised.path("reviewedHash").isNull()).isTrue();
    assertThat(revised.path("kbVersionId").isNull()).isTrue();
    assertThat(rows("postmortem_revision", "postmortem_id", id(pm))).isEqualTo(2);
  }

  @Test
  void managedVectorIndexCannotBeEnqueuedThroughGenericEndpoint() throws Exception {
    var pm = published();
    assertThat(
            call(
                    "/knowledge/documents/" + pm.path("kbDocumentId").asText() + "/vector-index",
                    "POST",
                    Map.of("versionId", pm.path("kbVersionId").asText(), "expectedVersion", 0),
                    "admin",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void alteredContentHashCannotReusePriorApprovalToPublish() throws Exception {
    var pm = approved();
    jdbc.update(
        "UPDATE postmortem_revision SET content_hash=? WHERE postmortem_id=? AND revision=?",
        "0".repeat(64),
        id(pm),
        pm.path("revision").asInt());
    assertThat(
            call(
                    "/postmortems/" + id(pm) + "/actions",
                    "POST",
                    Map.of(
                        "action",
                        "PUBLISH",
                        "expectedVersion",
                        pm.path("version").asLong(),
                        "reason",
                        "Attempt stale approval"),
                    "admin",
                    key())
                .status())
        .isEqualTo(409);
    assertThat(rows("kb_document", "managed_postmortem_id", id(pm))).isZero();
  }

  @Test
  void draftRevisionCanWithdrawPriorPublishedKnowledge() throws Exception {
    var pm = published();
    makeReady(pm);
    pm = get(pm);
    String doc = pm.path("kbDocumentId").asText();
    pm = action(pm, "REVISE", "operator");
    pm = action(pm, "WITHDRAW", "admin");
    assertThat(pm.path("status").asText()).isEqualTo("WITHDRAWN");
    assertThat(search("KEYWORD").path("items").toString()).doesNotContain(doc);
  }

  @Test
  void chunkingFailureRetryCreatesTaskForSameKnowledgeVersion() throws Exception {
    var pm = published();
    String version = pm.path("kbVersionId").asText();
    jdbc.update(
        "UPDATE kb_document_version SET status='FAILED',error_code='SIMULATED_CHUNK_FAILURE' WHERE id=?",
        version);
    jdbc.update(
        "UPDATE kb_ingestion_task SET status='FAILED' WHERE document_version_id=?", version);
    dispatchPublish();
    pm = get(pm);
    assertThat(pm.path("indexStatus").asText()).isEqualTo("FAILED");
    action(pm, "RETRY_INDEX", "admin");
    makeReady(pm);
    assertThat(get(pm).path("indexStatus").asText()).isEqualTo("READY");
    assertThat(get(pm).path("kbVersionId").asText()).isEqualTo(version);
  }

  @Test
  void structuredActionsAreVersionedAndLegacyEditsRetainThem() throws Exception {
    var draft = draft();
    var path = "/postmortems/" + id(draft);
    var changes = content(draft);
    changes.put(
        "actionRegister",
        List.of(
            Map.of(
                "title", "Review queue timeouts",
                "ownerId", "operator",
                "dueDate", "2027-02-01",
                "status", "OPEN")));
    String requestKey = key();
    var saved = ok(path, "PUT", changes, "operator", requestKey, 200);
    var first = saved.path("content").path("actionRegister").get(0);
    String itemId = first.path("itemId").asText();
    assertThat(UUID.fromString(itemId)).isNotNull();
    assertThat(first.path("dueDate").asText()).isEqualTo("2027-02-01");
    var replay = ok(path, "PUT", changes, "operator", requestKey, 200);
    assertThat(replay.path("contentHash")).isEqualTo(saved.path("contentHash"));
    assertThat(replay.path("content").path("actionRegister").get(0)).isEqualTo(first);
    assertThat(rows("postmortem_action_item", "item_id", itemId)).isEqualTo(1);

    var legacy = content(saved);
    legacy.put("actionItems", "Legacy notes unchanged across revisions");
    var legacySaved = ok(path, "PUT", legacy, "operator", key(), 200);
    assertThat(legacySaved.path("content").path("actionRegister").get(0)).isEqualTo(first);
    var approved = action(action(legacySaved, "SUBMIT", "operator"), "APPROVE", "admin");
    assertThat(approved.path("reviewedHash")).isEqualTo(approved.path("contentHash"));
    var revised = action(approved, "REVISE", "operator");
    assertThat(revised.path("content").path("actionRegister").get(0)).isEqualTo(first);

    var amended = content(revised);
    var adjusted = first.deepCopy();
    ((com.fasterxml.jackson.databind.node.ObjectNode) adjusted).put("status", "DONE");
    amended.put("actionRegister", List.of(adjusted));
    var completed = ok(path, "PUT", amended, "operator", key(), 200);
    assertThat(completed.path("contentHash")).isNotEqualTo(revised.path("contentHash"));
    var revisions = ok(path + "/revisions", "GET", null, "operator", null, 200);
    assertThat(revisions.get(0).path("content").path("actionRegister").get(0)).isEqualTo(adjusted);
    assertThat(revisions.get(1).path("content").path("actionRegister").get(0)).isEqualTo(first);
    assertThat(revisions.get(1).path("content").path("actionItems").asText())
        .isEqualTo("Legacy notes unchanged across revisions");
    assertThat(
            jdbc.queryForList(
                "SELECT status FROM postmortem_action_item WHERE item_id=? ORDER BY status",
                String.class,
                itemId))
        .containsExactly("DONE", "OPEN");

    amended = content(completed);
    amended.put("actionRegister", List.of());
    var cleared = ok(path, "PUT", amended, "operator", key(), 200);
    assertThat(cleared.path("content").has("actionRegister")).isFalse();
    assertThat(rows("postmortem_action_item", "item_id", itemId)).isEqualTo(1);
  }

  @Test
  void structuredActionsRejectUnscopedOwnersInvalidDatesAndUnauthorizedEdits() throws Exception {
    var draft = draft();
    var path = "/postmortems/" + id(draft);
    var changes = content(draft);
    var item =
        new LinkedHashMap<String, Object>(
            Map.of(
                "title",
                "Check logs",
                "ownerId",
                "absent-owner",
                "dueDate",
                "2027-02-01",
                "status",
                "OPEN"));
    changes.put("actionRegister", List.of(item));
    assertThat(call(path, "PUT", changes, "operator", key()).code())
        .isEqualTo("POSTMORTEM_ACTION_OWNER_INVALID");
    item.put("ownerId", "operator");
    item.put("dueDate", "2027-02-30");
    assertThat(call(path, "PUT", changes, "operator", key()).status()).isEqualTo(400);
    item.put("dueDate", "2027-02-01");
    assertThat(call(path, "PUT", changes, "admin", key()).status()).isEqualTo(403);
    assertThat(get(draft).path("version").asLong()).isEqualTo(draft.path("version").asLong());
  }

  @Test
  void revisionHistoryPreservesPriorApprovedContentAndReviewer() throws Exception {
    var pm = approved();
    String hash = pm.path("contentHash").asText();
    pm = action(pm, "REVISE", "operator");
    var revisions = ok("/postmortems/" + id(pm) + "/revisions", "GET", null, "operator", null, 200);
    assertThat(revisions).hasSize(2);
    assertThat(revisions.toString()).contains(hash, "admin");
  }

  @Test
  void newerPublishedVersionReplacesOldRetrievalWithoutErasingHistory() throws Exception {
    var first = published();
    makeReady(first);
    first = get(first);
    var retrieval = search("KEYWORD");
    String originalVersion = first.path("kbVersionId").asText();
    assertThat(retrieval.path("items").toString()).contains(originalVersion);
    var revision = action(first, "REVISE", "operator");
    var changed = content(revision);
    changed.put("summary", "Second approved revision " + incident);
    revision = ok("/postmortems/" + id(revision), "PUT", changed, "operator", key(), 200);
    revision =
        action(
            action(action(revision, "SUBMIT", "operator"), "APPROVE", "admin"), "PUBLISH", "admin");
    makeReady(revision);
    revision = get(revision);
    assertThat(revision.path("kbVersionId").asText()).isNotEqualTo(originalVersion);
    var cached =
        ok(
            "/knowledge/retrieval-sessions/" + retrieval.path("retrievalSessionId").asText(),
            "GET",
            null,
            "operator",
            null,
            200);
    assertThat(cached.path("items")).isEmpty();
    assertThat(search("KEYWORD").path("items").toString())
        .contains(revision.path("kbVersionId").asText())
        .doesNotContain(originalVersion);
    assertThat(rows("kb_document_version", "document_id", revision.path("kbDocumentId").asText()))
        .isEqualTo(2);
  }

  @Test
  void readyWorkerDoesNotDuplicateAuditOrIndexes() throws Exception {
    var pm = published();
    makeReady(pm);
    pm = get(pm);
    long before =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM postmortem_history WHERE postmortem_id=? AND action='INDEX_READY'",
            Long.class,
            id(pm));
    dispatchPublish();
    dispatchPublish();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM postmortem_history WHERE postmortem_id=? AND action='INDEX_READY'",
                Long.class,
                id(pm)))
        .isEqualTo(before)
        .isEqualTo(1);
    assertThat(rows("kb_vector_index", "document_version_id", pm.path("kbVersionId").asText()))
        .isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"SUBMIT", "APPROVE", "PUBLISH"})
  void reopenedSourceCannotAdvanceReviewOrPublish(String transition) throws Exception {
    var pm = edited();
    if (!transition.equals("SUBMIT")) pm = action(pm, "SUBMIT", "operator");
    if (transition.equals("PUBLISH")) pm = action(pm, "APPROVE", "admin");
    jdbc.update(
        "UPDATE incident SET status='INVESTIGATING',version=version+1 WHERE id=?", incident);
    assertThat(
            call(
                    "/postmortems/" + id(pm) + "/actions",
                    "POST",
                    Map.of(
                        "action",
                        transition,
                        "expectedVersion",
                        pm.path("version").asLong(),
                        "reason",
                        "Attempt after reopened"),
                    transition.equals("SUBMIT") ? "operator" : "admin",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void maximumIncidentTitleProducesBoundedValidDraftTitle() throws Exception {
    jdbc.update("UPDATE incident SET title=? WHERE id=?", "x".repeat(500), incident);
    var pm = draft();
    assertThat(pm.path("content").path("title").asText())
        .hasSizeLessThanOrEqualTo(300)
        .startsWith("复盘：");
  }
}
