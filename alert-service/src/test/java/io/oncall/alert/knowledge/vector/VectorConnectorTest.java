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

import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;

class VectorConnectorTest {
  private final ObjectMapper mapper = new ObjectMapper();
  private HttpServer server;
  private URI base;
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private final BlockingQueue<Reply> replies = new LinkedBlockingQueue<>();

  private record Received(String path, String authorization, JsonNode body) {}

  private record Reply(int status, String body, long delay) {}

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          try {
            received.add(
                new Received(
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    mapper.readTree(exchange.getRequestBody().readAllBytes())));
            Reply reply = replies.poll();
            if (reply == null) reply = new Reply(500, "{}", 0);
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            if (reply.status() == 302)
              exchange.getResponseHeaders().add("Location", "http://127.0.0.1:1/never-follow");
            exchange.sendResponseHeaders(reply.status(), body.length);
            if (reply.delay() > 0)
              try {
                Thread.sleep(reply.delay());
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            exchange.getResponseBody().write(body);
          } finally {
            exchange.close();
          }
        });
    server.start();
    base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private VectorProperties properties() {
    return properties(2, false, 3);
  }

  private VectorProperties properties(int dimension, boolean dimensions, int timeout) {
    return new VectorProperties(
        true,
        base.resolve("/v1/embeddings"),
        "secret-embedding-key",
        "fixture-model",
        dimension,
        "revision-1",
        base,
        "secret-milvus-token",
        "oncall_knowledge_v1",
        timeout,
        16,
        dimensions);
  }

  private EmbeddingClient embedding() {
    return new EmbeddingClient(properties(), mapper);
  }

  private MilvusVectorStore store() {
    return new MilvusVectorStore(properties(), mapper);
  }

  private void respond(String text) {
    replies.add(new Reply(200, text, 0));
  }

  private void result(String json) {
    respond("{\"code\":0,\"data\":" + json + "}");
  }

  private String describe() {
    return "{\"collectionName\":\"oncall_knowledge_v1\",\"autoId\":false,\"enableDynamicField\":true,\"fields\":[{\"name\":\"id\",\"type\":\"VarChar\",\"primaryKey\":true,\"autoId\":false},{\"name\":\"vector\",\"type\":\"FloatVector\",\"params\":[{\"key\":\"dim\",\"value\":\"2\"}]}],\"indexes\":[{\"fieldName\":\"vector\",\"metricType\":\"COSINE\"}]}";
  }

  @Test
  void disabledConfigurationMakesNoNetworkRequests() {
    var p =
        new VectorProperties(
            false,
            null,
            "secret",
            null,
            2,
            "v1",
            null,
            "token",
            "oncall_knowledge_v1",
            3,
            16,
            false);
    assertThatThrownBy(() -> new EmbeddingClient(p, mapper).embed(List.of("text")))
        .isInstanceOf(VectorUnavailableException.class)
        .extracting(e -> ((VectorUnavailableException) e).code())
        .isEqualTo("VECTOR_NOT_CONFIGURED");
    assertThatThrownBy(() -> new MilvusVectorStore(p, mapper).ensureCollection())
        .isInstanceOf(VectorUnavailableException.class);
    assertThat(new MilvusVectorStore(p, mapper).search(List.of(1f, 0f), Set.of(), 5)).isEmpty();
    assertThat(received).isEmpty();
  }

  @Test
  void configuredSecretsAreRedacted() {
    assertThat(properties().toString())
        .doesNotContain("secret-embedding-key", "secret-milvus-token")
        .contains("[REDACTED]");
  }

  @Test
  void endpointsRejectRemotePlainHttpAndCredentialBearingUrls() {
    for (String endpoint :
        List.of(
            "http://example.com/v1/embeddings",
            "https://u:p@example.com/v1/embeddings",
            "https://example.com/v1/embeddings?key=secret",
            "https://example.com/v1/embeddings#fragment",
            "file:///tmp/embeddings"))
      assertThatThrownBy(
              () ->
                  new VectorProperties(
                      true,
                      URI.create(endpoint),
                      "",
                      "model",
                      2,
                      "v1",
                      base,
                      "",
                      "valid",
                      3,
                      16,
                      false))
          .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> properties(0, false, 3)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> properties(2, false, 20)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void embeddingUsesAuthenticatedPostAndRestoresProviderIndexOrder() {
    respond("{\"data\":[{\"index\":1,\"embedding\":[0,1]},{\"index\":0,\"embedding\":[1,0]}]}");
    var vectors = embedding().embed(List.of("first", "second"));
    assertThat(vectors).containsExactly(List.of(1f, 0f), List.of(0f, 1f));
    assertThat(received.getFirst().path()).isEqualTo("/v1/embeddings");
    assertThat(received.getFirst().authorization()).isEqualTo("Bearer secret-embedding-key");
    assertThat(received.getFirst().body().get("input").size()).isEqualTo(2);
    assertThat(received.getFirst().body().has("dimensions")).isFalse();
    assertThatThrownBy(() -> vectors.getFirst().add(4f))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void dimensionsAreOnlySentWhenExplicitlyConfigured() {
    respond("{\"data\":[{\"index\":0,\"embedding\":[1,0]}]}");
    new EmbeddingClient(properties(2, true, 3), mapper).embed(List.of("sample"));
    assertThat(received.getFirst().body().path("dimensions").asInt()).isEqualTo(2);
  }

  @Test
  void malformedEmbeddingVectorsAreRejected() {
    for (String response :
        List.of(
            "{\"data\":[]}",
            "{\"data\":[{\"index\":0,\"embedding\":[1]}]}",
            "{\"data\":[{\"index\":0,\"embedding\":[0,0]}]}",
            "{\"data\":[{\"index\":0,\"embedding\":[1e100,1]}]}",
            "{\"data\":[{\"index\":0,\"embedding\":[\"invalid\",1]}]}",
            "{\"data\":[{\"index\":9,\"embedding\":[1,0]}]}",
            "{\"data\":[{\"embedding\":[1,0]}]}")) {
      respond(response);
      assertThatThrownBy(() -> embedding().embed(List.of("sample")))
          .isInstanceOf(VectorUnavailableException.class);
    }
  }

  @Test
  void duplicateEmbeddingIndexesCannotSilentlyOverwriteVectors() {
    respond("{\"data\":[{\"index\":0,\"embedding\":[1,0]},{\"index\":0,\"embedding\":[0,1]}]}");
    assertThatThrownBy(() -> embedding().embed(List.of("a", "b")))
        .isInstanceOf(VectorUnavailableException.class);
  }

  @Test
  void embeddingInputIsBoundedBeforeSending() {
    for (List<String> inputs :
        List.of(
            List.<String>of(),
            List.of(" "),
            Collections.nCopies(17, "sample"),
            List.of("x".repeat(10001))))
      assertThatThrownBy(() -> embedding().embed(inputs))
          .isInstanceOf(IllegalArgumentException.class);
    assertThat(received).isEmpty();
  }

  @Test
  void httpErrorsNeverLeakProviderResponseOrCredentials() {
    replies.add(new Reply(401, "secret-embedding-key internal stack trace", 0));
    assertThatThrownBy(() -> embedding().embed(List.of("sample")))
        .isInstanceOf(VectorUnavailableException.class)
        .hasMessageNotContaining("secret-embedding-key")
        .hasMessageNotContaining("stack trace");
  }

  @Test
  void redirectsAreNotFollowed() {
    replies.add(new Reply(302, "{}", 0));
    assertThatThrownBy(() -> embedding().embed(List.of("sample")))
        .isInstanceOf(VectorUnavailableException.class);
    assertThat(received).hasSize(1);
  }

  @Test
  void oversizedAndTrailingResponsesAreRejected() {
    respond("x".repeat(1024 * 1024 + 1));
    assertThatThrownBy(() -> embedding().embed(List.of("sample")))
        .isInstanceOf(VectorUnavailableException.class);
    respond("{} {}");
    assertThatThrownBy(() -> embedding().embed(List.of("sample")))
        .isInstanceOf(VectorUnavailableException.class);
  }

  @Test
  void requestTimeoutIncludesResponseBodyCompletion() {
    replies.add(new Reply(200, "{\"data\":[{\"index\":0,\"embedding\":[1,0]}]}", 2500));
    long start = System.nanoTime();
    assertThatThrownBy(
            () -> new EmbeddingClient(properties(2, false, 1), mapper).embed(List.of("sample")))
        .isInstanceOf(VectorUnavailableException.class);
    assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(2200);
  }

  @Test
  void collectionCreationUsesStringIdsAndVerifiesActualSchema() {
    result("{\"has\":false}");
    result("{}");
    result(describe());
    store().ensureCollection();
    assertThat(received.stream().map(Received::path))
        .containsExactly(
            "/v2/vectordb/collections/has",
            "/v2/vectordb/collections/create",
            "/v2/vectordb/collections/describe");
    var body = received.get(1).body();
    assertThat(body.path("idType").asText()).isEqualTo("VarChar");
    assertThat(body.path("autoID").asBoolean(true)).isFalse();
    assertThat(body.path("params").path("max_length").asText()).isEqualTo("64");
  }

  @Test
  void existingCollectionWithWrongDimensionFailsClosed() {
    result("{\"has\":true}");
    result(describe().replace("\"value\":\"2\"", "\"value\":\"3\""));
    assertThatThrownBy(() -> store().ensureCollection())
        .isInstanceOf(VectorUnavailableException.class);
    assertThat(received).hasSize(2);
  }

  @Test
  void existingCompatibleCollectionIsNotRecreated() {
    result("{\"has\":true}");
    result(describe());
    store().ensureCollection();
    assertThat(received).hasSize(2);
  }

  @Test
  void upsertPreservesStableIdsAndVersionMetadata() {
    String id = UUID.randomUUID().toString(), version = UUID.randomUUID().toString();
    result("{\"upsertCount\":1}");
    store().upsert(List.of(new MilvusVectorStore.Entry(id, version, List.of(1f, 0f))));
    var data = received.getFirst().body().get("data").get(0);
    assertThat(data.path("id").asText()).isEqualTo(id);
    assertThat(data.path("version_id").asText()).isEqualTo(version);
  }

  @Test
  void invalidUpsertBatchAndVectorAreRejectedBeforeNetwork() {
    String id = UUID.randomUUID().toString(), version = UUID.randomUUID().toString();
    var entry = new MilvusVectorStore.Entry(id, version, List.of(1f, 0f));
    assertThatThrownBy(() -> store().upsert(List.of(entry, entry)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                store().upsert(List.of(new MilvusVectorStore.Entry(id, version, List.of(0f, 0f)))))
        .isInstanceOf(VectorUnavailableException.class);
    assertThat(received).isEmpty();
  }

  @Test
  void searchSendsOnlyAuthorizedIdsAndReturnsScores() {
    String id = UUID.randomUUID().toString();
    result("[{\"id\":\"" + id + "\",\"distance\":0.8}]");
    var hits = store().search(List.of(1f, 0f), Set.of(id), 5);
    assertThat(hits).containsExactly(new MilvusVectorStore.ScoredId(id, 0.8));
    assertThat(received.getFirst().body().path("filter").asText())
        .isEqualTo("id in [\"" + id + "\"]");
    assertThat(received.getFirst().authorization()).isEqualTo("Bearer secret-milvus-token");
  }

  @Test
  void searchRefusesOutOfScopeOrMalformedResults() {
    String id = UUID.randomUUID().toString(), other = UUID.randomUUID().toString();
    result("[{\"id\":\"" + other + "\",\"distance\":0.8}]");
    assertThatThrownBy(() -> store().search(List.of(1f, 0f), Set.of(id), 5))
        .isInstanceOf(VectorUnavailableException.class);
    result("[{\"id\":\"" + id + "\",\"distance\":\"bad\"}]");
    assertThatThrownBy(() -> store().search(List.of(1f, 0f), Set.of(id), 5))
        .isInstanceOf(VectorUnavailableException.class);
    assertThatThrownBy(() -> store().search(List.of(1f, 0f), Set.of("id\" OR true"), 5))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void deleteVersionUsesValidatedFilterAndNoRawUserExpression() {
    String id = UUID.randomUUID().toString();
    result("{\"deleteCount\":2}");
    store().deleteVersion(id);
    assertThat(received.getFirst().body().path("filter").asText())
        .isEqualTo("version_id == \"" + id + "\"");
    assertThatThrownBy(() -> store().deleteVersion("bad\" or true"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void milvusBusinessErrorsFailWithoutExposingResponse() {
    respond("{\"code\":1800,\"message\":\"secret-milvus-token private detail\"}");
    assertThatThrownBy(() -> store().ensureCollection())
        .isInstanceOf(VectorUnavailableException.class)
        .hasMessageNotContaining("secret-milvus-token")
        .hasMessageNotContaining("private detail");
  }
}
