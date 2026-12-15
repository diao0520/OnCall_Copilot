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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:rag-evaluation;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.vector.enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false"
    })
@AutoConfigureMockMvc
class RagEvaluationTest {
  @Autowired ObjectMapper mapper;
  @Autowired MockMvc mvc;
  @Autowired KnowledgeService service;
  @Autowired KnowledgeRepository repository;
  @Autowired KnowledgeWorker worker;

  @Test
  void benchmarkPublishedCorpusThroughActualSearchEndpoint() throws Exception {
    JsonNode dataset;
    try (var input = getClass().getResourceAsStream("/rag-eval.v1.json")) {
      assertThat(input).isNotNull();
      dataset = mapper.readTree(input);
    }
    assertThat(dataset.get("cases").size()).isGreaterThanOrEqualTo(50);
    var admin =
        new UsernamePasswordAuthenticationToken(
            "admin", "unused", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
    Map<String, String> actualIds = new HashMap<>();
    for (JsonNode doc : dataset.get("documents")) {
      var accepted =
          service.upload(
              new KnowledgeModels.Upload(
                  doc.get("title").asText(),
                  "RUNBOOK",
                  "order-service",
                  "dev",
                  "",
                  List.of(),
                  "",
                  null,
                  null,
                  "SCOPE",
                  doc.get("content").asText(),
                  doc.get("id").asText() + ".md",
                  null),
              admin);
      worker.dispatch();
      var detail = repository.detail(accepted.docId(), admin);
      service.publish(
          accepted.docId(),
          new KnowledgeModels.Publish(accepted.versionId(), detail.version()),
          admin);
      assertThat(actualIds.put(doc.get("id").asText(), accepted.docId())).isNull();
    }
    List<Map<String, Object>> rows = new ArrayList<>();
    Set<String> caseIds = new HashSet<>();
    for (JsonNode item : dataset.get("cases")) {
      String id = item.get("id").asText();
      assertThat(caseIds.add(id)).as("unique case %s", id).isTrue();
      assertThat(item.get("query").asText()).isNotBlank();
      assertThat(item.get("referenceAnswer").asText()).isNotBlank();
      Set<String> relevant = new HashSet<>();
      item.get("relevantDocIds")
          .forEach(
              value -> {
                assertThat(actualIds).containsKey(value.asText());
                relevant.add(actualIds.get(value.asText()));
              });
      boolean answerable =
          !item.path("answerable").isBoolean() || item.get("answerable").asBoolean();
      assertThat(relevant.isEmpty()).as("case %s relevance labels", id).isEqualTo(!answerable);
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
                                  item.get("query").asText(),
                                  "service",
                                  "order-service",
                                  "environment",
                                  "dev",
                                  "limit",
                                  5,
                                  "strategy",
                                  "BM25"))))
              .andReturn()
              .getResponse();
      assertThat(response.getStatus())
          .as("case %s: %s", id, response.getContentAsString())
          .isEqualTo(200);
      JsonNode result = mapper.readTree(response.getContentAsString()).get("data");
      assertThat(result.get("strategy").asText()).isEqualTo("BM25_V1");
      List<String> retrieved = new ArrayList<>();
      result.get("items").forEach(hit -> retrieved.add(hit.get("docId").asText()));
      Metrics metrics = score(retrieved, relevant, 5);
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("id", id);
      row.put("answerable", answerable);
      row.put("emptyRetrieval", retrieved.isEmpty());
      row.put("query", item.get("query").asText());
      row.put("strategy", result.get("strategy").asText());
      row.put("referenceAnswer", item.get("referenceAnswer").asText());
      row.put("relevantDocIds", mapper.convertValue(item.get("relevantDocIds"), List.class));
      row.put(
          "retrievedDocIds",
          retrieved.stream()
              .map(
                  actual ->
                      actualIds.entrySet().stream()
                          .filter(entry -> entry.getValue().equals(actual))
                          .findFirst()
                          .orElseThrow()
                          .getKey())
              .toList());
      row.put("metrics", metrics);
      rows.add(row);
    }
    double recall = average(rows, "recall"),
        mrr = average(rows, "mrr"),
        ndcg = average(rows, "ndcg");
    List<Map<String, Object>> negatives =
        rows.stream().filter(row -> Boolean.FALSE.equals(row.get("answerable"))).toList();
    double noEvidenceAccuracy =
        negatives.stream().filter(row -> Boolean.TRUE.equals(row.get("emptyRetrieval"))).count()
            / (double) negatives.size();
    Path report = Path.of(System.getProperty("rag.eval.report", "target/rag-eval-latest.json"));
    Files.createDirectories(report.toAbsolutePath().getParent());
    mapper
        .writerWithDefaultPrettyPrinter()
        .writeValue(
            report.toFile(),
            Map.of(
                "dataset",
                dataset.get("version").asText(),
                "caseCount",
                rows.size(),
                "k",
                5,
                "generationQuality",
                "NOT_EVALUATED",
                "metrics",
                Map.of(
                    "recallAt5",
                    recall,
                    "mrrAt5",
                    mrr,
                    "ndcgAt5",
                    ndcg,
                    "noEvidenceAccuracy",
                    noEvidenceAccuracy,
                    "answerableCases",
                    rows.size() - negatives.size(),
                    "unanswerableCases",
                    negatives.size()),
                "cases",
                rows));
    assertThat(recall).as("Recall@5").isGreaterThanOrEqualTo(0.90);
    assertThat(mrr).as("MRR@5").isGreaterThanOrEqualTo(0.80);
    assertThat(ndcg).as("nDCG@5").isGreaterThanOrEqualTo(0.85);
    assertThat(noEvidenceAccuracy).as("unanswerable empty retrieval").isEqualTo(1);
  }

  private double average(List<Map<String, Object>> rows, String metric) {
    return rows.stream()
        .filter(row -> Boolean.TRUE.equals(row.get("answerable")))
        .map(row -> (Metrics) row.get("metrics"))
        .mapToDouble(
            value ->
                switch (metric) {
                  case "recall" -> value.recall();
                  case "mrr" -> value.mrr();
                  default -> value.ndcg();
                })
        .average()
        .orElseThrow();
  }

  record Metrics(double recall, double mrr, double ndcg) {}

  static Metrics score(List<String> retrieved, Set<String> relevant, int k) {
    List<String> unique = retrieved.stream().distinct().limit(k).toList();
    int found = 0;
    double reciprocalRank = 0, dcg = 0, ideal = 0;
    for (int i = 0; i < unique.size(); i++) {
      if (relevant.contains(unique.get(i))) {
        found++;
        if (reciprocalRank == 0) reciprocalRank = 1.0 / (i + 1);
        dcg += 1.0 / (Math.log(i + 2) / Math.log(2));
      }
    }
    for (int i = 0; i < Math.min(k, relevant.size()); i++)
      ideal += 1.0 / (Math.log(i + 2) / Math.log(2));
    return new Metrics(
        relevant.isEmpty() ? 0 : (double) found / relevant.size(),
        reciprocalRank,
        ideal == 0 ? 0 : dcg / ideal);
  }

  @Test
  void metricsRespectRanksMissingEvidenceAndDuplicateChunks() {
    Metrics scored = score(List.of("noise", "a", "a", "b"), Set.of("a", "b"), 5);
    assertThat(scored.recall()).isEqualTo(1);
    assertThat(scored.mrr()).isEqualTo(0.5);
    assertThat(scored.ndcg()).isBetween(0.69, 0.70);
    assertThat(score(List.of("noise"), Set.of("a"), 5)).isEqualTo(new Metrics(0, 0, 0));
    assertThat(score(List.of(), Set.of(), 5)).isEqualTo(new Metrics(0, 0, 0));
    assertThat(score(List.of("a", "b"), Set.of("a", "b"), 1).recall()).isEqualTo(0.5);
  }
}
