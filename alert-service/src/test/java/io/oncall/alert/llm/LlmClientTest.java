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
package io.oncall.alert.llm;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import io.oncall.common.BusinessException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;

class LlmClientTest {
  private HttpServer server;
  private ExecutorService executor;
  private URI endpoint;
  private final ObjectMapper mapper = new ObjectMapper();
  private final List<JsonNode> bodies = new CopyOnWriteArrayList<>();
  private final List<String> auth = new CopyOnWriteArrayList<>();
  private final AtomicInteger requests = new AtomicInteger();
  private volatile int status = 200;
  private volatile String response =
      "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"仅给出核验建议\"}}],\"model\":\"local-fixture\",\"usage\":{\"prompt_tokens\":9,\"completion_tokens\":5}}";
  private volatile boolean delayedBody;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    executor = Executors.newCachedThreadPool();
    server.setExecutor(executor);
    server.createContext(
        "/v1/chat/completions",
        exchange -> {
          requests.incrementAndGet();
          auth.add(Objects.toString(exchange.getRequestHeaders().getFirst("Authorization"), ""));
          bodies.add(mapper.readTree(exchange.getRequestBody().readAllBytes()));
          byte[] data = response.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          if (status == 302)
            exchange
                .getResponseHeaders()
                .set("Location", "http://127.0.0.1:" + server.getAddress().getPort() + "/redirect");
          exchange.sendResponseHeaders(status, data.length);
          try {
            if (delayedBody) Thread.sleep(6500);
            exchange.getResponseBody().write(data);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          } finally {
            exchange.close();
          }
        });
    server.createContext(
        "/redirect",
        exchange -> {
          requests.incrementAndGet();
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.start();
    endpoint =
        URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");
  }

  @AfterEach
  void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  private LlmProperties config(boolean enabled, LlmProperties.Provider provider) {
    return new LlmProperties(
        enabled,
        provider,
        endpoint,
        "local-fixture",
        "local-test-key",
        URI.create("https://cloud.example.test/v1/chat/completions"),
        "cloud-fixture",
        "external-secret",
        5,
        128);
  }

  private ChatClient client() {
    return new ChatClient(config(true, LlmProperties.Provider.LOCAL), mapper);
  }

  private List<ChatClient.Message> input() {
    return List.of(
        new ChatClient.Message("system", "仅提供只读建议"), new ChatClient.Message("user", "检查连接池"));
  }

  @Test
  void structuredRequestUsesStrictSchemaAndRejectsTruncation() throws Exception {
    response = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"{}\"}}]}";
    var schema = mapper.readTree("{\"type\":\"object\",\"additionalProperties\":false}");
    assertThat(client().completeStructured(input(), schema).content()).isEqualTo("{}");
    var body = bodies.getFirst();
    assertThat(body.path("response_format").path("type").asText()).isEqualTo("json_schema");
    assertThat(body.path("response_format").path("json_schema").path("strict").asBoolean())
        .isTrue();
    assertThat(body.path("max_tokens").asInt()).isEqualTo(1536);
    assertThat(body.has("tools")).isFalse();
    response = response.replace("stop", "length");
    assertThatThrownBy(() -> client().completeStructured(input(), schema))
        .isInstanceOf(BusinessException.class)
        .extracting(e -> ((BusinessException) e).code())
        .isEqualTo("LLM_INCOMPLETE_OUTPUT");
  }

  @Test
  void structuredRequestRejectsMissingSchemaWithoutCallingModel() {
    assertThatThrownBy(() -> client().completeStructured(input(), null))
        .isInstanceOf(BusinessException.class);
    assertThat(requests).hasValue(0);
  }

  @Test
  void localRequestUsesSelectedModelAndNeverSendsTools() {
    var result = client().complete(input());
    assertThat(result.content()).isEqualTo("仅给出核验建议");
    assertThat(result.model()).isEqualTo("local-fixture");
    assertThat(result.provider()).isEqualTo("LOCAL");
    assertThat(result.usage().inputTokens()).isEqualTo(9);
    assertThat(result.usage().outputTokens()).isEqualTo(5);
    assertThat(auth).containsExactly("Bearer local-test-key");
    var body = bodies.getFirst();
    assertThat(body.path("model").asText()).isEqualTo("local-fixture");
    assertThat(body.path("stream").asBoolean()).isFalse();
    assertThat(body.path("temperature").asInt()).isZero();
    assertThat(body.path("max_tokens").asInt()).isEqualTo(128);
    assertThat(body.path("messages")).hasSize(2);
    assertThat(body.has("tools")).isFalse();
  }

  @Test
  void disabledClientNeverConnects() {
    assertThatThrownBy(
            () ->
                new ChatClient(config(false, LlmProperties.Provider.LOCAL), mapper)
                    .complete(input()))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> {
              assertThat(e.status()).isEqualTo(503);
              assertThat(e.code()).isEqualTo("LLM_NOT_CONFIGURED");
            });
    assertThat(requests).hasValue(0);
  }

  @Test
  void providerSelectsOnlyItsOwnEndpointAndModel() {
    var p = config(true, LlmProperties.Provider.EXTERNAL);
    assertThat(p.endpoint()).isEqualTo(p.externalEndpoint());
    assertThat(p.model()).isEqualTo("cloud-fixture");
    assertThat(p.apiKey()).isEqualTo("external-secret");
    assertThat(config(true, LlmProperties.Provider.LOCAL).endpoint()).isEqualTo(endpoint);
  }

  @Test
  void localFailureDoesNotFallbackToCloud() {
    status = 503;
    assertThatThrownBy(() -> client().complete(input()))
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.code()).isEqualTo("LLM_UNAVAILABLE"));
    assertThat(requests).hasValue(1);
  }

  @Test
  void externalProviderRejectsHttpBeforeAnyCall() {
    assertThatThrownBy(
            () ->
                new LlmProperties(
                    true,
                    LlmProperties.Provider.EXTERNAL,
                    endpoint,
                    "local",
                    "",
                    endpoint,
                    "external",
                    "",
                    5,
                    128))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(requests).hasValue(0);
  }

  @Test
  void localProviderRejectsRemoteEvenOverHttps() {
    assertThatThrownBy(
            () ->
                new LlmProperties(
                    true,
                    LlmProperties.Provider.LOCAL,
                    URI.create("https://provider.example.test/v1/chat/completions"),
                    "local",
                    "",
                    null,
                    "",
                    "",
                    5,
                    128))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void endpointCredentialsFragmentsQueriesAndWrongPathAreRejected() {
    for (String value :
        List.of(
            "http://user:password@127.0.0.1/v1/chat/completions",
            "http://127.0.0.1/v1/chat/completions?key=secret",
            "http://127.0.0.1/v1/chat/completions#secret",
            "http://127.0.0.1/v1/other"))
      assertThatThrownBy(
              () ->
                  new LlmProperties(
                      true,
                      LlmProperties.Provider.LOCAL,
                      URI.create(value),
                      "local",
                      "",
                      null,
                      "",
                      "",
                      5,
                      128))
          .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void configurationNeverPrintsSecretsOrEndpoint() {
    var text = config(true, LlmProperties.Provider.LOCAL).toString();
    assertThat(text)
        .doesNotContain("local-test-key", "external-secret", "cloud.example.test", "127.0.0.1")
        .contains("[REDACTED]");
  }

  @Test
  void limitsAndHeaderInjectionAreRejected() {
    assertThatThrownBy(
            () ->
                new LlmProperties(
                    false,
                    LlmProperties.Provider.LOCAL,
                    null,
                    "",
                    "bad\nkey",
                    null,
                    "",
                    "",
                    5,
                    128))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new LlmProperties(
                    false, LlmProperties.Provider.LOCAL, null, "", "", null, "", "", 4, 128))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new LlmProperties(
                    false, LlmProperties.Provider.LOCAL, null, "", "", null, "", "", 5, 5000))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void inputRolesCountsAndTotalCharactersAreValidated() {
    for (var messages :
        List.of(
            List.of(new ChatClient.Message("tool", "do something")),
            List.of(new ChatClient.Message("user", " ")),
            List.of(new ChatClient.Message("user", "x".repeat(20001))),
            Collections.nCopies(21, new ChatClient.Message("user", "x"))))
      assertThatThrownBy(() -> client().complete(messages))
          .isInstanceOfSatisfying(
              BusinessException.class, e -> assertThat(e.status()).isEqualTo(400));
    assertThatThrownBy(() -> client().complete(List.of())).isInstanceOf(BusinessException.class);
    assertThat(requests).hasValue(0);
  }

  @Test
  void missingOrBlankContentIsNotAccepted() {
    for (String value :
        List.of(
            "{}",
            "{\"choices\":[]}",
            "{\"choices\":[{\"message\":{\"content\":\" \"}}]}",
            "{\"choices\":[{\"message\":{\"content\":null}}]}",
            "{\"choices\":[{\"message\":{\"content\":[{\"text\":\"unexpected\"}]}}]}")) {
      response = value;
      assertThatThrownBy(() -> client().complete(input()))
          .isInstanceOfSatisfying(
              BusinessException.class, e -> assertThat(e.code()).isEqualTo("INVALID_LLM_RESPONSE"));
    }
  }

  @Test
  void toolAndFunctionResponsesAreRejectedAndNeverExecuted() {
    for (String field :
        List.of(
            "\"tool_calls\":[{\"function\":{\"name\":\"shell\"}}]",
            "\"function_call\":{\"name\":\"shell\"}")) {
      response = "{\"choices\":[{\"message\":{\"content\":\"Execute this\"," + field + "}}]}";
      assertThatThrownBy(() -> client().complete(input())).isInstanceOf(BusinessException.class);
    }
    assertThat(requests).hasValue(2);
  }

  @Test
  void redirectsAreNotFollowed() {
    status = 302;
    assertThatThrownBy(() -> client().complete(input())).isInstanceOf(BusinessException.class);
    assertThat(requests).hasValue(1);
  }

  @Test
  void upstreamFailuresAreSanitized() {
    status = 401;
    response = "secret-provider-body external-secret";
    assertThatThrownBy(() -> client().complete(input()))
        .isInstanceOf(BusinessException.class)
        .hasMessageNotContaining("secret-provider-body")
        .hasMessageNotContaining("external-secret")
        .hasMessageNotContaining(endpoint.toString());
  }

  @Test
  void responseSizeIsBounded() {
    response = "x".repeat(1024 * 1024 + 1);
    assertThatThrownBy(() -> client().complete(input())).isInstanceOf(BusinessException.class);
  }

  @Test
  void totalTimeoutIncludesBodyRead() {
    delayedBody = true;
    long start = System.nanoTime();
    assertThatThrownBy(() -> client().complete(input())).isInstanceOf(BusinessException.class);
    assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(6200);
  }

  @Test
  void trailingJsonAndInvalidUsageAreRejected() {
    for (String value :
        List.of(
            response + " {}",
            "{\"choices\":[{\"message\":{\"content\":\"ok\"}}],\"usage\":{\"prompt_tokens\":-1,\"completion_tokens\":2}}")) {
      response = value;
      assertThatThrownBy(() -> client().complete(input())).isInstanceOf(BusinessException.class);
    }
  }

  @Test
  void recognizesOnlyExplicitUsableProviderCostReceipts() {
    String result = "{\"choices\":[{\"message\":{\"content\":\"ok\"}}],\"usage\":";
    response =
        result
            + "{\"prompt_tokens\":1,\"completion_tokens\":2,\"cost\":2.123456789123,\"currency\":\"EUR\"}}";
    var receipt = client().complete(input()).usage().costReceipt();
    assertThat(receipt.amount()).isEqualByComparingTo("2.123456789123");
    assertThat(receipt.currency()).isEqualTo("EUR");
    for (String usage :
        List.of(
            "{\"cost\":2.75}", "{\"cost\":2.75,\"currency\":\"ZZZ\"}",
            "{\"cost\":-2,\"currency\":\"USD\"}", "{\"cost\":2e100,\"currency\":\"USD\"}")) {
      response = result + usage + "}";
      assertThat(client().complete(input()).usage().costReceipt()).isNull();
    }
  }

  @Test
  void usageMayBeAbsent() {
    response = "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}";
    assertThat(client().complete(input()).usage()).isNull();
  }
}
