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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

public class MilvusVectorStore {
  private final VectorProperties properties;
  private final VectorHttp http;

  public MilvusVectorStore(VectorProperties properties, ObjectMapper mapper) {
    this.properties = properties;
    http = new VectorHttp(mapper, properties);
  }

  public record Entry(String chunkId, String versionId, List<Float> vector) {
    public Entry {
      vector = List.copyOf(vector);
    }
  }

  public record ScoredId(String chunkId, double score) {}

  public void ensureCollection() {
    var has = post("/collections/has", Map.of("collectionName", properties.collection()));
    if (!has.path("has").isBoolean()) throw invalid();
    if (!has.path("has").asBoolean()) {
      var parameters =
          Map.of("max_length", "64", "enableDynamicField", true, "consistencyLevel", "Strong");
      post(
          "/collections/create",
          Map.of(
              "collectionName",
              properties.collection(),
              "dimension",
              properties.dimension(),
              "idType",
              "VarChar",
              "autoID",
              false,
              "primaryFieldName",
              "id",
              "vectorFieldName",
              "vector",
              "metricType",
              "COSINE",
              "params",
              parameters));
    }
    validateCollection(
        post("/collections/describe", Map.of("collectionName", properties.collection())));
  }

  private void validateCollection(JsonNode data) {
    if (!data.path("collectionName").asText().equals(properties.collection())
        || data.path("autoId").asBoolean(true)
        || !data.path("enableDynamicField").asBoolean(false))
      throw new VectorUnavailableException("VECTOR_COLLECTION_MISMATCH");
    boolean primary = false, vector = false, cosine = false;
    for (var field : data.path("fields")) {
      if (field.path("name").asText().equals("id"))
        primary =
            field.path("primaryKey").asBoolean()
                && field.path("type").asText().equals("VarChar")
                && !field.path("autoId").asBoolean();
      if (field.path("name").asText().equals("vector")
          && field.path("type").asText().equals("FloatVector"))
        for (var param : field.path("params"))
          if (param.path("key").asText().equals("dim")
              && param.path("value").asText().equals(Integer.toString(properties.dimension())))
            vector = true;
    }
    for (var index : data.path("indexes"))
      if (index.path("fieldName").asText().equals("vector")
          && index.path("metricType").asText().equals("COSINE")) cosine = true;
    if (!primary || !vector || !cosine)
      throw new VectorUnavailableException("VECTOR_COLLECTION_MISMATCH");
  }

  public void upsert(List<Entry> entries) {
    if (entries == null || entries.isEmpty() || entries.size() > properties.batchSize())
      throw new IllegalArgumentException("向量写入批次不合法");
    List<Map<String, Object>> data = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for (var entry : entries) {
      uuid(entry.chunkId());
      uuid(entry.versionId());
      if (!ids.add(entry.chunkId())) throw new IllegalArgumentException("向量批次切片ID重复");
      EmbeddingClient.validateVector(entry.vector(), properties.dimension());
      data.add(
          Map.of("id", entry.chunkId(), "version_id", entry.versionId(), "vector", entry.vector()));
    }
    var result =
        post("/entities/upsert", Map.of("collectionName", properties.collection(), "data", data));
    if (!result.path("upsertCount").isIntegralNumber()
        || result.path("upsertCount").asInt() != entries.size()) throw invalid();
  }

  public List<ScoredId> search(List<Float> vector, Set<String> allowedChunkIds, int limit) {
    if (allowedChunkIds == null || allowedChunkIds.size() > 1000 || limit < 1 || limit > 100)
      throw new IllegalArgumentException("向量查询范围或数量不合法");
    if (allowedChunkIds.isEmpty()) return List.of();
    EmbeddingClient.validateVector(vector, properties.dimension());
    List<String> ids = allowedChunkIds.stream().sorted().toList();
    ids.forEach(MilvusVectorStore::uuid);
    String filter =
        "id in ["
            + ids.stream()
                .map(id -> "\"" + id + "\"")
                .collect(java.util.stream.Collectors.joining(","))
            + "]";
    var data =
        post(
            "/entities/search",
            Map.of(
                "collectionName",
                properties.collection(),
                "data",
                List.of(vector),
                "annsField",
                "vector",
                "filter",
                filter,
                "limit",
                limit,
                "outputFields",
                List.of("id"),
                "searchParams",
                Map.of("metricType", "COSINE"),
                "consistencyLevel",
                "Strong"));
    if (!data.isArray() || data.size() > limit) throw invalid();
    Set<String> seen = new HashSet<>();
    List<ScoredId> result = new ArrayList<>();
    for (var hit : data) {
      String id = hit.path("id").asText();
      var score = hit.get("distance");
      if (!allowedChunkIds.contains(id)
          || !seen.add(id)
          || score == null
          || !score.isNumber()
          || !Double.isFinite(score.doubleValue())) throw invalid();
      result.add(new ScoredId(id, score.doubleValue()));
    }
    return List.copyOf(result);
  }

  public void deleteVersion(String versionId) {
    uuid(versionId);
    post(
        "/entities/delete",
        Map.of(
            "collectionName",
            properties.collection(),
            "filter",
            "version_id == \"" + versionId + "\""));
  }

  private JsonNode post(String route, Object body) {
    if (!properties.enabled()) throw new VectorUnavailableException("VECTOR_NOT_CONFIGURED");
    var result =
        http.post(
            properties.milvusEndpoint().resolve("/v2/vectordb" + route),
            body,
            properties.milvusToken(),
            "MILVUS_UNAVAILABLE");
    if (result == null
        || !result.path("code").isIntegralNumber()
        || result.path("code").asInt() != 0
        || !result.has("data")
        || result.get("data").isNull()) throw invalid();
    return result.get("data");
  }

  private static void uuid(String id) {
    if (id == null || !id.matches("[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}"))
      throw new IllegalArgumentException("向量标识必须为合法UUID");
  }

  private VectorUnavailableException invalid() {
    return new VectorUnavailableException("INVALID_MILVUS_RESPONSE");
  }
}
