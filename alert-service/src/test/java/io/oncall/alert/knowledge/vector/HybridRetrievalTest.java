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
package io.oncall.alert.knowledge.vector;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.knowledge.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.*;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:hybrid;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.vector.enabled=true",
      "oncall.embedding.provider=CUSTOM",
      "oncall.vector.embedding-model=fixture",
      "oncall.vector.model-revision=v1",
      "oncall.vector.dimension=3",
      "oncall.vector.collection=fixture_vectors",
      "oncall.vector.worker-enabled=false"
    })
@AutoConfigureMockMvc
class HybridRetrievalTest {
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired KnowledgeWorker chunks;
  @Autowired VectorIndexWorker vectors;
  @MockBean EmbeddingClient embedding;
  @MockBean MilvusVectorStore store;

  @BeforeEach
  void clear() {
    for (String table :
        List.of(
            "kb_retrieval_hit",
            "kb_retrieval_session",
            "kb_vector_index",
            "kb_vector_profile",
            "kb_ingestion_task",
            "kb_chunk_meta",
            "kb_document_version",
            "kb_document")) jdbc.update("DELETE FROM " + table);
    when(embedding.embed(anyList()))
        .thenAnswer(
            call -> {
              List<String> input = call.getArgument(0);
              return input.stream().map(v -> List.of(1f, 0f, 0f)).toList();
            });
    when(store.search(anyList(), anySet(), anyInt()))
        .thenAnswer(
            call -> {
              Set<String> ids = call.getArgument(1);
              return ids.stream()
                  .sorted()
                  .map(id -> new MilvusVectorStore.ScoredId(id, 0.9))
                  .toList();
            });
  }

  JsonNode request(String path, String method, Object body, String user, int expected)
      throws Exception {
    var b =
        switch (method) {
          case "POST" -> post(path);
          case "DELETE" -> delete(path);
          default -> get(path);
        };
    b.with(httpBasic(user, "test-" + user + "-password")).header("X-OnCall-Client", "web");
    if (body != null) b.contentType("application/json").content(mapper.writeValueAsBytes(body));
    var response = mvc.perform(b).andReturn().getResponse();
    assertThat(response.getStatus()).as(path).isEqualTo(expected);
    return mapper.readTree(response.getContentAsString()).path("data");
  }

  String document(String text, String service, String env, String visibility, boolean index)
      throws Exception {
    var accepted =
        request(
            "/api/v1/knowledge/documents",
            "POST",
            Map.of(
                "title",
                "Guide " + UUID.randomUUID(),
                "docType",
                "RUNBOOK",
                "service",
                service,
                "environment",
                env,
                "visibility",
                visibility,
                "filename",
                "guide.md",
                "content",
                text),
            "admin",
            202);
    String id = accepted.get("docId").asText();
    chunks.dispatch();
    var d = request("/api/v1/knowledge/documents/" + id, "GET", null, "admin", 200);
    request(
        "/api/v1/knowledge/documents/" + id + "/publish",
        "POST",
        Map.of(
            "versionId",
            accepted.get("versionId").asText(),
            "expectedVersion",
            d.get("version").asLong()),
        "admin",
        200);
    if (index) {
      d = request("/api/v1/knowledge/documents/" + id, "GET", null, "admin", 200);
      request(
          "/api/v1/knowledge/documents/" + id + "/vector-index",
          "POST",
          Map.of(
              "versionId",
              accepted.get("versionId").asText(),
              "expectedVersion",
              d.get("version").asLong()),
          "admin",
          202);
      vectors.dispatch();
      assertThat(
              jdbc.queryForObject(
                  "SELECT status FROM kb_vector_index WHERE document_id=?", String.class, id))
          .isEqualTo("READY");
    }
    return id;
  }

  JsonNode search(String strategy, boolean fallback, String user) throws Exception {
    return request(
        "/api/v1/knowledge/search",
        "POST",
        Map.of(
            "query",
            "connections saturated",
            "service",
            "order-service",
            "environment",
            "dev",
            "strategy",
            strategy,
            "allowFallback",
            fallback),
        user,
        200);
  }

  @Test
  void denseAndHybridReturnActualChunkBoundCitations() throws Exception {
    String id = document("# Pool\nHikariPool exhausted", "order-service", "dev", "SCOPE", true);
    var result = search("DENSE", false, "operator");
    assertThat(result.get("strategy").asText()).isEqualTo("DENSE_V1");
    assertThat(result.get("items")).hasSize(1);
    assertThat(result.get("items").get(0).get("docId").asText()).isEqualTo(id);
    assertThat(result.get("items").get(0).get("denseRank").asInt()).isEqualTo(1);
    var session =
        request(
            "/api/v1/knowledge/retrieval-sessions/" + result.get("retrievalSessionId").asText(),
            "GET",
            null,
            "operator",
            200);
    assertThat(session.get("items")).hasSize(1);
    assertThat(search("HYBRID", false, "operator").get("strategy").asText())
        .isEqualTo("HYBRID_RRF_V1");
  }

  @Test
  void permissionsAreAppliedBeforeExternalVectorSearch() throws Exception {
    String allowed = document("# Allowed\nHikariPool", "order-service", "dev", "SCOPE", true);
    document("# Private\nsecret", "order-service", "dev", "OWNER", true);
    document("# Prod\nsecret", "payment-service", "prod", "SCOPE", true);
    clearInvocations(store);
    search("DENSE", false, "operator");
    @SuppressWarnings("unchecked")
    var captor = org.mockito.ArgumentCaptor.forClass(Set.class);
    verify(store).search(anyList(), captor.capture(), anyInt());
    Set<String> expected =
        Set.copyOf(
            jdbc.queryForList(
                "SELECT c.id FROM kb_chunk_meta c JOIN kb_document_version v ON v.id=c.document_version_id WHERE v.document_id=?",
                String.class,
                allowed));
    assertThat(captor.getValue()).isEqualTo(expected);
  }

  @Test
  void vectorOutageFallsBackOnlyWhenExplicitlyAllowed() throws Exception {
    document("# Hikari\nconnections saturated", "order-service", "dev", "SCOPE", true);
    when(embedding.embed(anyList()))
        .thenThrow(new VectorUnavailableException("CONTROLLED_UNAVAILABLE"));
    var result = search("HYBRID", true, "operator");
    assertThat(result.get("degraded").asBoolean()).isTrue();
    assertThat(result.get("strategy").asText()).isEqualTo("BM25_V1");
    assertThat(result.get("items")).hasSize(1);
    request(
        "/api/v1/knowledge/search",
        "POST",
        Map.of(
            "query",
            "connections",
            "service",
            "order-service",
            "environment",
            "dev",
            "strategy",
            "DENSE",
            "allowFallback",
            false),
        "operator",
        503);
  }

  @Test
  void missingIndexAndPartialIndexesHaveExplicitStatus() throws Exception {
    document("# A\nconnections saturated", "order-service", "dev", "SCOPE", false);
    var fallback = search("DENSE", true, "operator");
    assertThat(fallback.get("degraded").asBoolean()).isTrue();
    verify(store, never()).search(anyList(), anySet(), anyInt());
    document("# B\nconnections saturated other", "order-service", "dev", "SCOPE", true);
    var partial = search("HYBRID", true, "operator");
    assertThat(partial.get("degradedReason").asText()).isEqualTo("PARTIAL_VECTOR_INDEX");
  }

  @Test
  void staleExternalHitsAreFilteredAgainAfterNetworkReturns() throws Exception {
    String id = document("# A\nconnections saturated", "order-service", "dev", "SCOPE", true);
    when(store.search(anyList(), anySet(), anyInt()))
        .thenAnswer(
            call -> {
              Set<String> ids = call.getArgument(1);
              jdbc.update(
                  "UPDATE kb_document SET deleted_at=CURRENT_TIMESTAMP,active_version_id=NULL WHERE id=?",
                  id);
              return ids.stream().map(v -> new MilvusVectorStore.ScoredId(v, 0.9)).toList();
            });
    assertThat(search("DENSE", false, "operator").get("items")).isEmpty();
  }

  @Test
  void historicalSessionDoesNotBypassOwnerExpiryOrDeletion() throws Exception {
    String id = document("# A\nconnections saturated", "order-service", "dev", "SCOPE", true);
    var result = search("DENSE", false, "operator");
    String session = result.get("retrievalSessionId").asText();
    request("/api/v1/knowledge/retrieval-sessions/" + session, "GET", null, "admin", 404);
    jdbc.update("UPDATE kb_document SET visibility='OWNER' WHERE id=?", id);
    assertThat(
            request("/api/v1/knowledge/retrieval-sessions/" + session, "GET", null, "operator", 200)
                .get("items"))
        .isEmpty();
    jdbc.update(
        "UPDATE kb_document SET visibility='SCOPE',effective_to=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(60)),
        id);
    assertThat(
            request("/api/v1/knowledge/retrieval-sessions/" + session, "GET", null, "operator", 200)
                .get("items"))
        .isEmpty();
    jdbc.update(
        "UPDATE kb_retrieval_session SET expires_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(60)),
        session);
    request("/api/v1/knowledge/retrieval-sessions/" + session, "GET", null, "operator", 404);
  }

  @Test
  void scopeOverLimitDoesNotSendUnboundedFilters() throws Exception {
    String id = document("# A\nconnections saturated", "order-service", "dev", "SCOPE", true);
    String version =
        jdbc.queryForObject(
            "SELECT active_version_id FROM kb_document WHERE id=?", String.class, id);
    for (int i = 2; i <= 1001; i++)
      jdbc.update(
          "INSERT INTO kb_chunk_meta(id,document_version_id,chunk_no,section_title,start_line,end_line,text_content,text_sha256,created_at) VALUES(?,?,?,'extra',1,1,'extra','hash',CURRENT_TIMESTAMP)",
          UUID.randomUUID().toString(),
          version,
          i);
    clearInvocations(embedding, store);
    var result = search("DENSE", true, "operator");
    assertThat(result.get("degradedReason").asText()).isEqualTo("VECTOR_SCOPE_TOO_LARGE");
    verify(embedding, never()).embed(anyList());
  }

  @Test
  void rrfIsStableAndCombinesRanksRatherThanProbabilities() {
    var a = new KnowledgeSearch.Hit("d1", "v1", "c1", "a", "s", 1, 1, "a", 1, 20, null, null);
    var b = new KnowledgeSearch.Hit("d2", "v2", "c2", "b", "s", 1, 1, "b", 1, 30, null, null);
    var fused = KnowledgeSearch.fuse(List.of(a, b), List.of(b, a));
    assertThat(fused).hasSize(2);
    assertThat(fused.get(0).chunkId()).isEqualTo("c1");
    assertThat(fused.get(0).score()).isCloseTo(1.0 / 61 + 1.0 / 62, within(1e-9));
    assertThat(fused.get(0).keywordRank()).isEqualTo(1);
    assertThat(fused.get(0).denseRank()).isEqualTo(2);
  }

  @Autowired RetrievalSessionMaintenance maintenance;

  @Test
  void expiredSessionsAreDeletedInBoundedBatches() throws Exception {
    document("# A\nconnections saturated", "order-service", "dev", "SCOPE", true);
    var result = search("KEYWORD", true, "operator");
    String session = result.get("retrievalSessionId").asText();
    jdbc.update(
        "UPDATE kb_retrieval_session SET expires_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(60)),
        session);
    maintenance.cleanup();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_retrieval_session", Integer.class))
        .isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_retrieval_hit", Integer.class))
        .isZero();
  }
}
