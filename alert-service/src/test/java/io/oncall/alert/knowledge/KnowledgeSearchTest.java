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
