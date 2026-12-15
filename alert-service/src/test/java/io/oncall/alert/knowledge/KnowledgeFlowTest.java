/*
 * Copyright 2026 mumu
 *
 * Lice

nsed under the Apache License, Version 2.0 (the "License");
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
package io.oncall.alert.knowledge;

import io.oncall.alert.platform.Digests;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:knowledge;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.vector.enabled=false",
      "oncall.requests-per-minute=20000"
    })
@AutoConfigureMockMvc
class KnowledgeFlowTest {
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired KnowledgeWorker worker;

  @BeforeEach
  void clean() {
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
  }

  private Map<String, Object> upload(String content) {
    return new HashMap<>(
        Map.of(
            "title",
            "MySQL recovery",
            "docType",
            "RUNBOOK",
            "service",
            "order-service",
            "environment",
            "dev",
            "component",
            "mysql",
            "tags",
            List.of("pool", "mysql"),
            "visibility",
            "SCOPE",
            "filename",
            "recovery.md",
            "content",
            content));
  }

  private ResultActions request(MockHttpServletRequestBuilder b, Object body, String user)
      throws Exception {
    b.with(httpBasic(user, user.equals("admin") ? "test-admin-password" : "test-operator-password"))
        .header("X-OnCall-Client", "web");
    if (body != null) b.contentType("application/json").content(mapper.writeValueAsString(body));
    return mvc.perform(b);
  }

  private JsonNode data(MvcResult r) throws Exception {
    return mapper.readTree(r.getResponse().getContentAsString()).path("data");
  }

  private JsonNode create(Map<String, Object> body) throws Exception {
    var r = request(post("/api/v1/knowledge/documents"), body, "admin").andReturn();
    assertThat(r.getResponse().getStatus()).isEqualTo(202);
    return data(r);
  }

  private JsonNode detail(String doc) throws Exception {
    var r = request(get("/api/v1/knowledge/documents/" + doc), null, "admin").andReturn();
    assertThat(r.getResponse().getStatus()).isEqualTo(200);
    return data(r);
  }

  private JsonNode search(String query, String service, String env, String user) throws Exception {
    var r =
        request(
                post("/api/v1/knowledge/search"),
                Map.of("query", query, "service", service, "environment", env, "limit", 5),
                user)
            .andReturn();
    assertThat(r.getResponse().getStatus()).isEqualTo(200);
    return data(r);
  }

  private void publish(String doc, String version) throws Exception {
    long expected = detail(doc).path("version").asLong();
    assertThat(
            request(
                    post("/api/v1/knowledge/documents/" + doc + "/publish"),
                    Map.of("versionId", version, "expectedVersion", expected),
                    "admin")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(200);
  }

  @Test
  void uploadIsDurableBeforeAsyncChunkingAndNeverClaimsVectorReadiness() throws Exception {
    var accepted = create(upload("# Pool\nHikariPool exhausted\n\n## Verify\nCheck metrics"));
    String doc = accepted.path("docId").asText();
    assertThat(accepted.path("taskId").asText()).isNotBlank();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_chunk_meta", Integer.class)).isZero();
    assertThat(detail(doc).path("versions").get(0).path("status").asText()).isEqualTo("UPLOADED");
    worker.dispatch();
    var d = detail(doc);
    assertThat(d.path("indexKind").asText()).isEqualTo("KEYWORD_V1");
    assertThat(d.path("embeddingStatus").asText()).isEqualTo("NOT_CONFIGURED");
    assertThat(d.path("versions").get(0).path("status").asText()).isEqualTo("CHUNKED");
    assertThat(d.path("versions").get(0).path("reviewStatus").asText()).isEqualTo("DRAFT");
    var chunks =
        request(
                get(
                    "/api/v1/knowledge/documents/"
                        + doc
                        + "/versions/"
                        + accepted.path("versionId").asText()
                        + "/chunks"),
                null,
                "operator")
            .andReturn();
    assertThat(chunks.getResponse().getStatus()).isEqualTo(200);
    var first = data(chunks).get(0);
    assertThat(first.path("startLine").asInt()).isEqualTo(1);
    assertThat(first.path("textSha256").asText()).matches("[a-f0-9]{64}");
    assertThat(
            data(request(
                        get("/api/v1/knowledge/tasks/" + accepted.path("taskId").asText()),
                        null,
                        "operator")
                    .andReturn())
                .path("status")
                .asText())
        .isEqualTo("SUCCEEDED");
  }

  @Test
  void persistsMoreThanTwentyChunksWithSourceOrderAndHashes() throws Exception {
    StringBuilder markdown = new StringBuilder();
    for (int i = 1; i <= 25; i++) {
      markdown
          .append("# Section ")
          .append(i)
          .append("\nPool checks for section ")
          .append(i)
          .append('\n');
    }
    var accepted = create(upload(markdown.toString()));
    worker.dispatch();
    String version = accepted.path("versionId").asText();
    var chunks =
        jdbc.query(
            """
        SELECT chunk_no,start_line,end_line,text_content,text_sha256
        FROM kb_chunk_meta WHERE document_version_id=? ORDER BY chunk_no
        """,
            (row, index) -> {
              int expected = index + 1;
              String content =
                  "# Section " + expected + "\nPool checks for section " + expected + "\n";
              assertThat(row.getInt("chunk_no")).isEqualTo(expected);
              assertThat(row.getInt("start_line")).isEqualTo(index * 2 + 1);
              assertThat(row.getInt("end_line")).isEqualTo(expected * 2);
              assertThat(row.getString("text_content")).isEqualTo(content);
              assertThat(row.getString("text_sha256"))
                  .isEqualTo(io.oncall.alert.platform.Digests.sha256(content));
              return content;
            },
            version);
    assertThat(chunks).hasSize(25);
    assertThat(
            jdbc.queryForObject(
                "SELECT chunk_count FROM kb_document_version WHERE id=?", Integer.class, version))
        .isEqualTo(25);
  }

  @Test
  void draftsAreExcludedUntilExplicitPublicationAndReturnRealCitations() throws Exception {
    var a = create(upload("# HikariPool\nHikariPool exhaustion requires checking connections"));
    worker.dispatch();
    assertThat(search("HikariPool", "order-service", "dev", "operator").path("items")).isEmpty();
    publish(a.path("docId").asText(), a.path("versionId").asText());
    var result = search("HikariPool", "order-service", "dev", "operator");
    assertThat(result.path("strategy").asText()).isEqualTo("KEYWORD_V1");
    assertThat(result.path("embeddingStatus").asText()).isEqualTo("NOT_CONFIGURED");
    assertThat(result.path("items")).hasSize(1);
    var hit = result.path("items").get(0);
    assertThat(hit.path("docId").asText()).isEqualTo(a.path("docId").asText());
    assertThat(hit.path("versionId").asText()).isEqualTo(a.path("versionId").asText());
    assertThat(hit.path("chunkId").asText()).isNotBlank();
  }

  @Test
  void duplicateAndUnsafeUploadsDoNotCreatePartialMetadata() throws Exception {
    var body = upload("# Existing\nNo duplicates");
    create(body);
    assertThat(
            request(post("/api/v1/knowledge/documents"), body, "admin")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(409);
    for (String name : List.of("../leak.md", "nested/file.md", "script.exe")) {
      var bad = upload("unique " + name);
      bad.put("filename", name);
      assertThat(
              request(post("/api/v1/knowledge/documents"), bad, "admin")
                  .andReturn()
                  .getResponse()
                  .getStatus())
          .isEqualTo(415);
    }
    var blank = upload("  \n");
    assertThat(
            request(post("/api/v1/knowledge/documents"), blank, "admin")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(400);
    var invalid = upload("scope invalid");
    invalid.put("environment", "unknown");
    assertThat(
            request(post("/api/v1/knowledge/documents"), invalid, "admin")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(400);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_document", Integer.class)).isEqualTo(1);
  }

  @Test
  void authenticationWriteRolesAndObjectScopeCoverEveryRead() throws Exception {
    assertThat(
            mvc.perform(get("/api/v1/knowledge/documents")).andReturn().getResponse().getStatus())
        .isEqualTo(401);
    assertThat(
            request(
                    post("/api/v1/knowledge/documents"),
                    upload("operator cannot write"),
                    "operator")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    var body = upload("# Private service\nHikariPool payment");
    body.put("service", "payment-service");
    body.put("environment", "prod");
    var a = create(body);
    worker.dispatch();
    String doc = a.path("docId").asText(), version = a.path("versionId").asText();
    for (String suffix : List.of("", "/versions/" + version + "/chunks"))
      assertThat(
              request(get("/api/v1/knowledge/documents/" + doc + suffix), null, "operator")
                  .andReturn()
                  .getResponse()
                  .getStatus())
          .isEqualTo(403);
    assertThat(
            request(get("/api/v1/knowledge/tasks/" + a.path("taskId").asText()), null, "operator")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    var list = data(request(get("/api/v1/knowledge/documents"), null, "operator").andReturn());
    assertThat(list.path("total").asInt()).isZero();
  }

  @Test
  void ownerVisibilityHidesContentEvenInsideServiceScope() throws Exception {
    var body = upload("# Owner\nHikariPool private");
    body.put("visibility", "OWNER");
    var a = create(body);
    worker.dispatch();
    publish(a.path("docId").asText(), a.path("versionId").asText());
    assertThat(
            request(
                    get("/api/v1/knowledge/documents/" + a.path("docId").asText()),
                    null,
                    "operator")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    assertThat(search("HikariPool", "order-service", "dev", "operator").path("items")).isEmpty();
  }

  @Test
  void newVersionKeepsOldPublishedPointerUntilHumanSwitchesIt() throws Exception {
    var first = create(upload("# Old\nHikariPool old procedure"));
    worker.dispatch();
    String doc = first.path("docId").asText();
    publish(doc, first.path("versionId").asText());
    var update = upload("# New\nHikariPool improved procedure");
    update.put("expectedVersion", detail(doc).path("version").asLong());
    var r =
        request(post("/api/v1/knowledge/documents/" + doc + "/versions"), update, "admin")
            .andReturn();
    assertThat(r.getResponse().getStatus()).isEqualTo(202);
    var second = data(r);
    worker.dispatch();
    assertThat(detail(doc).path("activeVersionId").asText())
        .isEqualTo(first.path("versionId").asText());
    assertThat(
            search("HikariPool", "order-service", "dev", "operator")
                .path("items")
                .get(0)
                .path("versionId")
                .asText())
        .isEqualTo(first.path("versionId").asText());
    publish(doc, second.path("versionId").asText());
    assertThat(
            search("HikariPool", "order-service", "dev", "operator")
                .path("items")
                .get(0)
                .path("versionId")
                .asText())
        .isEqualTo(second.path("versionId").asText());
  }

  @Test
  void publicationAndNewVersionsRequireCurrentOptimisticVersion() throws Exception {
    var a = create(upload("# stale\nHikariPool"));
    String doc = a.path("docId").asText();
    assertThat(
            request(
                    post("/api/v1/knowledge/documents/" + doc + "/publish"),
                    Map.of("versionId", a.path("versionId").asText(), "expectedVersion", 0),
                    "admin")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(409);
    worker.dispatch();
    publish(doc, a.path("versionId").asText());
    var update = upload("# Next\nHikariPool updated");
    update.put("expectedVersion", 0);
    assertThat(
            request(post("/api/v1/knowledge/documents/" + doc + "/versions"), update, "admin")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(409);
  }

  @Test
  void deletionImmediatelyHidesSearchChunksAndTask() throws Exception {
    var a = create(upload("# Delete\nHikariPool"));
    worker.dispatch();
    String doc = a.path("docId").asText();
    publish(doc, a.path("versionId").asText());
    assertThat(
            request(
                    delete("/api/v1/knowledge/documents/" + doc)
                        .param("expectedVersion", detail(doc).path("version").asText()),
                    null,
                    "admin")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(202);
    assertThat(search("HikariPool", "order-service", "dev", "operator").path("items")).isEmpty();
    assertThat(
            request(
                    get(
                        "/api/v1/knowledge/documents/"
                            + doc
                            + "/versions/"
                            + a.path("versionId").asText()
                            + "/chunks"),
                    null,
                    "admin")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(404);
    assertThat(
            request(get("/api/v1/knowledge/tasks/" + a.path("taskId").asText()), null, "admin")
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(404);
  }

  @Test
  void failedTaskCanRetryWithoutProducingDuplicateChunks() throws Exception {
    var a = create(upload("# Retry\nHikariPool safe"));
    String doc = a.path("docId").asText(), version = a.path("versionId").asText();
    jdbc.update("UPDATE kb_document_version SET content_text='   ' WHERE id=?", version);
    worker.dispatch();
    assertThat(detail(doc).path("versions").get(0).path("status").asText()).isEqualTo("FAILED");
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_chunk_meta", Integer.class)).isZero();
    jdbc.update(
        "UPDATE kb_document_version SET content_text=? WHERE id=?",
        "# Retry\nHikariPool safe",
        version);
    var r =
        request(
                post("/api/v1/knowledge/documents/" + doc + "/reindex"),
                Map.of("expectedVersion", detail(doc).path("version").asLong()),
                "admin")
            .andReturn();
    assertThat(r.getResponse().getStatus()).isEqualTo(202);
    worker.dispatch();
    worker.dispatch();
    assertThat(detail(doc).path("versions").get(0).path("status").asText()).isEqualTo("CHUNKED");
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_chunk_meta", Integer.class))
        .isEqualTo(1);
  }

  @Test
  void expiredTaskLeaseCanResumeAndExhaustionIsExplicit() throws Exception {
    var a = create(upload("# lease\nHikariPool"));
    jdbc.update(
        "UPDATE kb_ingestion_task SET status='PROCESSING',attempts=1,lease_until=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(5)),
        a.path("taskId").asText());
    worker.dispatch();
    assertThat(detail(a.path("docId").asText()).path("versions").get(0).path("status").asText())
        .isEqualTo("CHUNKED");
    var b = create(upload("# another lease\nHikariPool"));
    jdbc.update(
        "UPDATE kb_ingestion_task SET status='PROCESSING',attempts=3,lease_until=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(5)),
        b.path("taskId").asText());
    worker.dispatch();
    assertThat(detail(b.path("docId").asText()).path("versions").get(0).path("status").asText())
        .isEqualTo("FAILED");
  }

  @Test
  void newVersionCannotSilentlyChangeVisibilityOrMetadata() throws Exception {
    var original = upload("# Original\nvisible scoped content");
    var a = create(original);
    worker.dispatch();
    String id = a.path("docId").asText();
    var body = new HashMap<String, Object>(original);
    body.put("content", "# Revised\nnew content");
    body.put("expectedVersion", detail(id).path("version").asLong());
    body.put("visibility", "OWNER");
    var r =
        request(post("/api/v1/knowledge/documents/" + id + "/versions"), body, "admin").andReturn();
    assertThat(r.getResponse().getStatus()).isEqualTo(409);
    assertThat(detail(id).path("visibility").asText()).isEqualTo("SCOPE");
    assertThat(detail(id).path("versions")).hasSize(1);
  }

  @Test
  void encodedTagLimitIsValidatedBeforeDatabaseWrite() throws Exception {
    var body = upload("# Tags\nvalid body");
    body.put("tags", Collections.nCopies(20, "\"".repeat(60)));
    var r = request(post("/api/v1/knowledge/documents"), body, "admin").andReturn();
    assertThat(r.getResponse().getStatus()).isEqualTo(400);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_document", Integer.class)).isZero();
  }
}
