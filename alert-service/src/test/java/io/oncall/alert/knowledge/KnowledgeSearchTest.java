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
package io.oncall.alert.knowledge;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:knowledge-search;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false"
    })
@AutoConfigureMockMvc
class KnowledgeSearchTest {
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired KnowledgeWorker worker;
  @Autowired JdbcTemplate jdbc;

  @BeforeEach
  void clear() {
    for (String t :
        List.of(
            "kb_retrieval_hit",
            "kb_retrieval_session",
            "kb_vector_index",
            "kb_vector_profile",
            "kb_chunk_meta",
            "kb_ingestion_task",
            "kb_document_version",
            "kb_document")) jdbc.update("DELETE FROM " + t);
  }

  String upload(String service, String env, String content, String visibility) throws Exception {
    var body =
        Map.of(
            "title",
            "HikariPool Guide",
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
            content);
    var response =
        mvc.perform(
                post("/api/v1/knowledge/documents")
                    .with(httpBasic("admin", "test-admin-password"))
                    .header("X-OnCall-Client", "web")
                    .contentType("application/json")
                    .content(mapper.writeValueAsBytes(body)))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(202);
    var accepted = mapper.readTree(response.getContentAsString()).get("data");
    worker.dispatch();
    String id = accepted.get("docId").asText();
    var detail = detail(id);
    var published =
        mvc.perform(
                post("/api/v1/knowledge/documents/" + id + "/publish")
                    .with(httpBasic("admin", "test-admin-password"))
                    .header("X-OnCall-Client", "web")
                    .contentType("application/json")
                    .content(
                        mapper.writeValueAsBytes(
                            Map.of(
                                "versionId",
                                accepted.get("versionId").asText(),
                                "expectedVersion",
                                detail.get("version").asLong()))))
            .andReturn()
            .getResponse();
    assertThat(published.getStatus()).isEqualTo(200);
    return id;
  }

  com.fasterxml.jackson.databind.JsonNode detail(String id) throws Exception {
    return mapper
        .readTree(
            mvc.perform(
                    get("/api/v1/knowledge/documents/" + id)
                        .with(httpBasic("admin", "test-admin-password")))
                .andReturn()
                .getResponse()
                .getContentAsString())
        .get("data");
  }

  com.fasterxml.jackson.databind.JsonNode search(
      String query, String service, String env, String user) throws Exception {
    var response =
        mvc.perform(
                post("/api/v1/knowledge/search")
                    .with(httpBasic(user, "test-" + user + "-password"))
                    .header("X-OnCall-Client", "web")
                    .contentType("application/json")
                    .content(
                        mapper.writeValueAsBytes(
                            Map.of(
                                "query",
                                query,
                                "service",
                                service,
                                "environment",
                                env,
                                "limit",
                                5))))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(200);
    return mapper.readTree(response.getContentAsString()).get("data");
  }

  @Test
  void bm25AndSparseSearchChineseAndRetainAuthorizationAndSessionFilters() throws Exception {
    String allowed = upload("order-service", "dev", "# 连接池\n连接池耗尽检查长事务", "SCOPE");
    upload("order-service", "dev", "# 私有\n连接池密码", "OWNER");
    upload("payment-service", "prod", "# 生产\n连接池配置", "SCOPE");
    for (String strategy : List.of("BM25", "SPARSE")) {
      var response =
          mvc.perform(
                  post("/api/v1/knowledge/search")
                      .with(httpBasic("operator", "test-operator-password"))
                      .header("X-OnCall-Client", "web")
                      .contentType("application/json")
                      .content(
                          mapper.writeValueAsBytes(
                              Map.of(
                                  "query",
                                  "连接池",
                                  "service",
                                  "order-service",
                                  "environment",
                                  "dev",
                                  "strategy",
                                  strategy,
                                  "allowFallback",
                                  false))))
              .andReturn()
              .getResponse();
      assertThat(response.getStatus()).isEqualTo(200);
      var data = mapper.readTree(response.getContentAsString()).get("data");
      assertThat(data.get("strategy").asText()).isEqualTo("BM25_V1");
      assertThat(data.get("degraded").asBoolean()).isFalse();
      assertThat(data.get("items")).hasSize(1);
      assertThat(data.get("items").get(0).get("docId").asText()).isEqualTo(allowed);
      assertThat(data.get("items").get(0).get("score").asDouble()).isPositive();
      assertThat(data.get("retrievalSessionId").asText()).isNotBlank();
    }
    jdbc.update("UPDATE kb_document SET effective_to='2001-01-01 00:00:00' WHERE id=?", allowed);
    var response =
        mvc.perform(
                post("/api/v1/knowledge/search")
                    .with(httpBasic("operator", "test-operator-password"))
                    .header("X-OnCall-Client", "web")
                    .contentType("application/json")
                    .content(
                        mapper.writeValueAsBytes(
                            Map.of(
                                "query",
                                "连接池",
                                "service",
                                "order-service",
                                "environment",
                                "dev",
                                "strategy",
                                "BM25"))))
            .andReturn()
            .getResponse();
    assertThat(mapper.readTree(response.getContentAsString()).get("data").get("items")).isEmpty();
  }

  @Test
  void sparseRankingIncludesChunksPastVectorCandidateLimit() throws Exception {
    String id = upload("order-service", "dev", "# Guide\nordinary text", "SCOPE");
    String version =
        jdbc.queryForObject(
            "SELECT active_version_id FROM kb_document WHERE id=?", String.class, id);
    for (int i = 2; i <= 1002; i++) {
      jdbc.update(
          "INSERT INTO kb_chunk_meta(id,document_version_id,chunk_no,section_title,start_line,end_line,text_content,text_sha256,created_at) VALUES(?,?,?,'extra',1,1,?,'hash',CURRENT_TIMESTAMP)",
          "sparse-extra-" + i,
          version,
          i,
          i == 1002 ? "needleunique" : "ordinary text");
    }
    var response =
        mvc.perform(
                post("/api/v1/knowledge/search")
                    .with(httpBasic("operator", "test-operator-password"))
                    .header("X-OnCall-Client", "web")
                    .contentType("application/json")
                    .content(
                        mapper.writeValueAsBytes(
                            Map.of(
                                "query",
                                "needleunique",
                                "service",
                                "order-service",
                                "environment",
                                "dev",
                                "strategy",
                                "SPARSE"))))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(200);
    var items = mapper.readTree(response.getContentAsString()).get("data").get("items");
    assertThat(items).hasSize(1);
    assertThat(items.get(0).get("chunkId").asText()).isEqualTo("sparse-extra-1002");
  }

  @Test
  void termsAreSplitAndSqlWildcardsAreLiteral() throws Exception {
    upload("order-service", "dev", "# Connection\nHikariPool connection exhausted", "SCOPE");
    assertThat(
            search("connection exhausted", "order-service", "dev", "operator").get("items").size())
        .isEqualTo(1);
    assertThat(search("%", "order-service", "dev", "operator").get("items").size()).isZero();
    assertThat(search("_", "order-service", "dev", "operator").get("items").size()).isZero();
    assertThat(search("absent\" OR 1=1", "order-service", "dev", "operator").get("items").size())
        .isZero();
  }

  @Test
  void scopeOwnerExpirationAndDeprecatedFilterBeforeResults() throws Exception {
    String id = upload("payment-service", "prod", "# Secret\nHikariPool secret", "SCOPE");
    assertThat(search("HikariPool", "payment-service", "prod", "operator").get("items").size())
        .isZero();
    String owner = upload("order-service", "dev", "# Owner\nHikariPool private", "OWNER");
    assertThat(search("private", "order-service", "dev", "operator").get("items").size()).isZero();
    assertThat(search("private", "order-service", "dev", "admin").get("items").size()).isEqualTo(1);
    jdbc.update("UPDATE kb_document SET effective_to='2001-01-01 00:00:00' WHERE id=?", owner);
    assertThat(search("private", "order-service", "dev", "admin").get("items").size()).isZero();
    jdbc.update("UPDATE kb_document SET deprecated=TRUE WHERE id=?", id);
    assertThat(search("secret", "payment-service", "prod", "admin").get("items").size()).isZero();
  }

  @Test
  void validationRejectsUnboundedLimitsAndMissingQuery() throws Exception {
    var response =
        mvc.perform(
                post("/api/v1/knowledge/search")
                    .with(httpBasic("admin", "test-admin-password"))
                    .header("X-OnCall-Client", "web")
                    .contentType("application/json")
                    .content(
                        mapper.writeValueAsBytes(
                            Map.of(
                                "query",
                                "term",
                                "service",
                                "order-service",
                                "environment",
                                "dev",
                                "limit",
                                21))))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(400);
  }
}
