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
package io.oncall.alert.tools.connectors;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import io.oncall.alert.tools.ToolModels.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.boot.info.BuildProperties;

class ReadOnlyToolConnectorTest {
  private final ObjectMapper mapper = new ObjectMapper();
  private HttpServer server;
  private ExecutorService executor;
  private String base;
  private final AtomicReference<String> response = new AtomicReference<>("{}");
  private final AtomicReference<String> path = new AtomicReference<>();
  private final AtomicReference<String> requestBody = new AtomicReference<>();
  private final AtomicInteger status = new AtomicInteger(200), redirected = new AtomicInteger();
  private volatile boolean slow;
  private final Instant from = Instant.parse("2026-10-31T00:00:00Z"), to = from.plusSeconds(600);

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    executor = Executors.newCachedThreadPool();
    server.setExecutor(executor);
    server.createContext(
        "/",
        exchange -> {
          try {
            path.set(exchange.getRequestURI().toString());
            requestBody.set(
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (exchange.getRequestURI().getPath().equals("/redirected")) {
              redirected.incrementAndGet();
              exchange.sendResponseHeaders(200, -1);
              return;
            }
            if (status.get() == 302)
              exchange.getResponseHeaders().set("Location", base + "/redirected");
            byte[] bytes = response.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), bytes.length);
            if (slow) Thread.sleep(6200);
            exchange.getResponseBody().write(bytes);
          } catch (Exception ignored) {
          } finally {
            exchange.close();
          }
        });
    server.start();
    base = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @AfterEach
  void stop() {
    server.stop(0);
    executor.shutdownNow();
  }

  private ReadOnlyToolConnector connector() {
    return new ReadOnlyToolConnector(mapper, "oncall-alert-service", () -> null, "UTC");
  }

  private ServiceTarget target(String provider) {
    return new ServiceTarget(
        "target",
        "order-service",
        "dev",
        "订单服务",
        true,
        provider,
        base,
        base,
        base,
        base + "/health",
        "orders.1",
        "service_name",
        1);
  }

  private ToolRequest query(String tool, String selector, String keyword) {
    return new ToolRequest("order-service", "dev", tool, from, to, 5, selector, keyword);
  }

  @Test
  void actualJvmSnapshotIsExplicitlyCurrentOnly() {
    var t =
        new ServiceTarget(
            "self",
            "oncall-alert-service",
            "dev",
            "本机",
            true,
            "SELF",
            null,
            null,
            null,
            null,
            null,
            null,
            1);
    var r =
        new ToolRequest(
            t.service(), t.environment(), "query_metrics", from, to, 5, "HEAP_USED_BYTES", null);
    var result = connector().execute(t, r);
    assertThat(result.status()).isEqualTo("PARTIAL");
    assertThat(result.origin()).isEqualTo("REAL_LOCAL");
    assertThat(result.code()).isEqualTo("CURRENT_SNAPSHOT_ONLY");
    assertThat(Double.parseDouble(result.observations().getFirst().value())).isGreaterThan(0);
    assertThat(result.observations().getFirst().unit()).isEqualTo("bytes");
  }

  @Test
  void selfCannotPretendToBeAnotherService() {
    assertThat(
            connector()
                .execute(target("SELF"), query("query_metrics", "HEAP_USED_BYTES", null))
                .status())
        .isEqualTo("DENIED");
  }

  @Test
  void unconfiguredSourcesAreNotSimulated() {
    var t =
        new ServiceTarget(
            "id",
            "order-service",
            "dev",
            "服务",
            true,
            "HTTP",
            null,
            null,
            null,
            null,
            "orders.1",
            "service_name",
            1);
    for (String tool :
        List.of("query_metrics", "query_traces", "search_logs", "health_check", "get_deployment")) {
      var result = connector().execute(t, query(tool, "HEAP_USED_BYTES", null));
      assertThat(result.status()).isEqualTo("NOT_CONFIGURED");
      assertThat(result.observations()).isEmpty();
    }
  }

  @Test
  void prometheusUsesFixedExpressionAndReportsOnlyRequestedWindow() {
    response.set(
        "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"metric\":{},\"values\":[[1793404800,\"512\"]]}]}}");
    var result =
        connector().execute(target("HTTP"), query("query_metrics", "HEAP_USED_BYTES", null));
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.observations().getFirst().value()).isEqualTo("512.0");
    assertThat(path.get()).startsWith("/api/v1/query_range?");
    assertThat(URLDecoder.decode(path.get(), StandardCharsets.UTF_8))
        .contains("jvm_memory_used_bytes", "application=\"orders.1\"");
  }

  @Test
  void metricsRejectArbitraryPromql() {
    var result = connector().execute(target("HTTP"), query("query_metrics", "up or secret", null));
    assertThat(result.status()).isEqualTo("DENIED");
    assertThat(path.get()).isNull();
  }

  @Test
  void lokiQueryIsLiteralAndSensitiveValuesAreRedacted() {
    response.set(
        "{\"status\":\"success\",\"data\":{\"resultType\":\"streams\",\"result\":[{\"stream\":{},\"values\":[[\"1793404800000000000\",\"password=private123 Authorization: Bearer private456 user=person@example.com\"]]}]}}");
    var result =
        connector().execute(target("HTTP"), query("search_logs", null, "error\" |= \"secret"));
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.observations().getFirst().value())
        .doesNotContain("private123", "private456", "person@example.com");
    assertThat(URLDecoder.decode(path.get(), StandardCharsets.UTF_8))
        .contains("{service_name=\"orders.1\"}", "\\\"");
  }

  @Test
  void skywalkingUsesTypedFixedReadOnlyQuery() {
    response.set(
        "{\"data\":{\"queryBasicTracesByName\":{\"traces\":[{\"duration\":123,\"start\":\"1793404800000\",\"isError\":true,\"traceIds\":[\"trace-1\"]}]}}}");
    var result = connector().execute(target("HTTP"), query("query_traces", null, null));
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.observations().getFirst().traceId()).isEqualTo("trace-1");
    assertThat(result.observations().getFirst().unit()).isEqualTo("ms");
    JsonNode body = assertDoesNotThrow(() -> mapper.readTree(requestBody.get()));
    assertThat(body.path("query").asText())
        .contains("queryBasicTracesByName")
        .doesNotContain("mutation");
    assertThat(body.at("/variables/condition/service/serviceName").asText()).isEqualTo("orders.1");
    assertThat(body.at("/variables/condition/queryDuration/start").asText())
        .isEqualTo("2026-10-31 000000");
  }

  @Test
  void healthKeepsOnlySafeStatus() {
    response.set("{\"status\":\"UP\",\"components\":{\"db\":{\"secret\":\"do-not-copy\"}}}");
    var result = connector().execute(target("HTTP"), query("health_check", null, null));
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.observations().getFirst().value()).isEqualTo("UP");
    assertThat(result.toString()).doesNotContain("do-not-copy", "components");
  }

  @Test
  void deploymentUsesActualBuildMetadataOrMarksUnknown() {
    Properties properties = new Properties();
    properties.setProperty("version", "1.2.3");
    var c =
        new ReadOnlyToolConnector(
            mapper, "order-service", () -> new BuildProperties(properties), "UTC");
    var result = c.execute(target("SELF"), query("get_deployment", null, null));
    assertThat(result.origin()).isEqualTo("REAL_LOCAL");
    assertThat(result.observations())
        .anyMatch(o -> o.name().equals("application_version") && o.value().equals("1.2.3"));
    assertThat(result.observations()).anyMatch(o -> o.name().equals("process_started_at"));
  }

  @Test
  void redirectsAreNeverFollowed() {
    status.set(302);
    var result = connector().execute(target("HTTP"), query("health_check", null, null));
    assertThat(result.status()).isEqualTo("FAILED");
    assertThat(result.code()).isEqualTo("TOOL_REDIRECT_REJECTED");
    assertThat(redirected).hasValue(0);
  }

  @Test
  void malformedOversizedAndOutOfWindowResponsesFailClosed() {
    for (String body :
        List.of(
            "not-json",
            "x".repeat(262145),
            "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"values\":[[1,\"5\"]]}]}}")) {
      response.set(body);
      var result =
          connector().execute(target("HTTP"), query("query_metrics", "HEAP_USED_BYTES", null));
      assertThat(result.status()).isEqualTo("FAILED");
      assertThat(result.observations()).isEmpty();
      assertThat(result.toString()).doesNotContain(base);
    }
  }

  @Test
  void fullResponseDeadlineIsBounded() {
    slow = true;
    response.set("{\"status\":\"UP\"}");
    long started = System.nanoTime();
    var result = connector().execute(target("HTTP"), query("health_check", null, null));
    assertThat(result.status()).isEqualTo("TIMEOUT");
    assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(6000);
  }

  @Test
  void healthEndpointAndServiceScopeAreRechecked() {
    var t =
        new ServiceTarget(
            "id",
            "order-service",
            "dev",
            "服务",
            true,
            "HTTP",
            base,
            base,
            base,
            "http://user:pass@127.0.0.1/admin",
            "orders.1",
            "service_name",
            1);
    assertThat(connector().execute(t, query("health_check", null, null)).status())
        .isEqualTo("DENIED");
    var wrong = new ToolRequest("payment-service", "dev", "health_check", from, to, 5, null, null);
    assertThat(connector().execute(target("HTTP"), wrong).status()).isEqualTo("DENIED");
  }

  @Test
  void emptyRemoteDataIsNotFakedAsHealthy() {
    response.set("{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[]}}");
    var result = connector().execute(target("HTTP"), query("query_metrics", "THREAD_COUNT", null));
    assertThat(result.status()).isEqualTo("PARTIAL");
    assertThat(result.code()).isEqualTo("TOOL_NO_DATA");
    assertThat(result.observations()).isEmpty();
  }

  @Test
  void localThreadsAndUnknownBuildRemainTruthful() {
    var t =
        new ServiceTarget(
            "self",
            "oncall-alert-service",
            "dev",
            "本机",
            true,
            "SELF",
            null,
            null,
            null,
            null,
            null,
            null,
            1);
    var q = new ToolRequest(t.service(), "dev", "query_metrics", from, to, 2, "THREAD_COUNT", null);
    assertThat(connector().execute(t, q).observations().getFirst().unit()).isEqualTo("threads");
    var result =
        connector()
            .execute(
                t, new ToolRequest(t.service(), "dev", "get_deployment", from, to, 2, null, null));
    assertThat(result.status()).isEqualTo("PARTIAL");
    assertThat(result.code()).isEqualTo("BUILD_VERSION_UNKNOWN");
    assertThat(result.observations()).noneMatch(o -> o.name().equals("application_version"));
  }

  @Test
  void remoteHttpFailureDoesNotExposeBody() {
    status.set(503);
    response.set("secret-provider-error");
    var result = connector().execute(target("HTTP"), query("health_check", null, null));
    assertThat(result.code()).isEqualTo("TOOL_HTTP_FAILED");
    assertThat(result.toString()).doesNotContain("secret-provider-error", base);
  }

  @Test
  void graphqlErrorsAndGlobalServiceIdAreRejected() {
    response.set("{\"errors\":[{\"message\":\"private-error\"}]}");
    assertThat(connector().execute(target("HTTP"), query("query_traces", null, null)).status())
        .isEqualTo("FAILED");
    var t =
        new ServiceTarget(
            "id",
            "order-service",
            "dev",
            "服务",
            true,
            "HTTP",
            base,
            base,
            base,
            null,
            "0",
            "service_name",
            1);
    path.set(null);
    assertThat(connector().execute(t, query("query_traces", null, null)).status())
        .isEqualTo("DENIED");
    assertThat(path.get()).isNull();
  }

  @Test
  void latestMetricPointsAreKeptWithinLimit() {
    response.set(
        "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"values\":[[1793404800,\"1\"],[1793404810,\"2\"],[1793404820,\"3\"]]}]}}");
    var q =
        new ToolRequest("order-service", "dev", "query_metrics", from, to, 2, "THREAD_COUNT", null);
    var result = connector().execute(target("HTTP"), q);
    assertThat(result.observations()).extracting(Observation::value).containsExactly("3.0", "2.0");
  }

  @Test
  void endpointQueryAndInvalidLokiLabelNeverReachNetwork() {
    var t =
        new ServiceTarget(
            "id",
            "order-service",
            "dev",
            "服务",
            true,
            "HTTP",
            base + "?token=private",
            base,
            base,
            null,
            "orders",
            "service_name",
            1);
    assertThat(connector().execute(t, query("query_metrics", "THREAD_COUNT", null)).status())
        .isEqualTo("DENIED");
    t =
        new ServiceTarget(
            "id",
            "order-service",
            "dev",
            "服务",
            true,
            "HTTP",
            base,
            base,
            base,
            null,
            "orders",
            "a} |= secret",
            1);
    assertThat(connector().execute(t, query("search_logs", null, "error")).status())
        .isEqualTo("DENIED");
    assertThat(path.get()).isNull();
  }

  @Test
  void invalidWindowAndLimitAreDeniedBeforeReading() {
    for (var q :
        List.of(
            new ToolRequest(
                "order-service", "dev", "query_metrics", from, from, 1, "THREAD_COUNT", null),
            new ToolRequest(
                "order-service", "dev", "query_metrics", from, to, 101, "THREAD_COUNT", null))) {
      assertThat(connector().execute(target("HTTP"), q).status()).isEqualTo("DENIED");
    }
    assertThat(path.get()).isNull();
  }

  private static <T> T assertDoesNotThrow(Callable<T> action) {
    try {
      return action.call();
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void prometheusKeepsExactMillisecondWindowAndTimestamp() {
    Instant start = from.plusMillis(123), end = start.plusSeconds(60);
    response.set(
        "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"values\":[[1793404800.123,\"42\"],[1793404860.123,\"43\"]]}]}}");
    var result =
        connector()
            .execute(
                target("HTTP"),
                new ToolRequest(
                    "order-service", "dev", "query_metrics", start, end, 5, "THREAD_COUNT", null));
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.observations())
        .extracting(Observation::observedAt)
        .containsExactlyInAnyOrder(start, end);
    assertThat(URLDecoder.decode(path.get(), StandardCharsets.UTF_8))
        .contains("start=1793404800.123", "end=1793404860.123");
  }

  @Test
  void prometheusRoundsQueryInsideSubMillisecondRequestedWindow() {
    Instant start = from.plusNanos(123_456_789), end = start.plusSeconds(60);
    response.set(
        "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"values\":[[1793404800.124,\"42\"],[1793404860.123,\"43\"]]}]}}");
    var result =
        connector()
            .execute(
                target("HTTP"),
                new ToolRequest(
                    "order-service", "dev", "query_metrics", start, end, 5, "THREAD_COUNT", null));
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(URLDecoder.decode(path.get(), StandardCharsets.UTF_8))
        .contains("start=1793404800.124", "end=1793404860.123");
  }

  @Test
  void prometheusParsesDecimalNanosecondsWithoutFloatingPointRounding() {
    Instant start = from.plusNanos(123_456_789);
    response.set(
        "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"values\":[[1793404800.123456789,\"42\"]]}]}}");
    var result =
        connector()
            .execute(
                target("HTTP"),
                new ToolRequest(
                    "order-service", "dev", "query_metrics", start, to, 5, "THREAD_COUNT", null));
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(result.observations().getFirst().observedAt()).isEqualTo(start);
  }

  @Test
  void prometheusStillRejectsPointBeforeExactRequestedStart() {
    Instant start = from.plusNanos(123_456_789);
    response.set(
        "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"values\":[[1793404800.123456788,\"42\"]]}]}}");
    var result =
        connector()
            .execute(
                target("HTTP"),
                new ToolRequest(
                    "order-service", "dev", "query_metrics", start, to, 5, "THREAD_COUNT", null));
    assertThat(result.status()).isEqualTo("FAILED");
    assertThat(result.code()).isEqualTo("TOOL_INVALID_RESPONSE");
  }

  @Test
  void businessSelectorsUseFixedPrometheusExpressionsAndUnits() {
    for (var entry :
        Map.of(
                "HTTP_REQUEST_RATE", "requests/s",
                "HTTP_ERROR_RATIO", "ratio",
                "HTTP_P99_LATENCY_MS", "ms")
            .entrySet()) {
      response.set(
          "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"values\":[[1793404800,\"0.25\"]]}]}}");
      var result =
          connector().execute(target("HTTP"), query("query_metrics", entry.getKey(), null));
      assertThat(result.status()).as(entry.getKey()).isEqualTo("SUCCESS");
      assertThat(result.observations().getFirst().name()).isEqualTo(entry.getKey());
      assertThat(result.observations().getFirst().unit()).isEqualTo(entry.getValue());
      String request = URLDecoder.decode(path.get(), StandardCharsets.UTF_8);
      assertThat(request)
          .contains(
              "application=\"orders.1\"",
              "environment=\"dev\"",
              "uri!~",
              "/actuator(/.*)?",
              "/metrics",
              "/health");
      if (entry.getKey().equals("HTTP_P99_LATENCY_MS"))
        assertThat(request)
            .contains("histogram_quantile(0.99", "http_server_requests_seconds_bucket", "1000");
      else assertThat(request).contains("http_server_requests_seconds_count", "rate(");
      if (entry.getKey().equals("HTTP_ERROR_RATIO"))
        assertThat(request).contains("5..", "/").doesNotContain("clamp_min");
    }
  }

  @Test
  void businessErrorRatioOutsideUnitRangeIsRejected() {
    response.set(
        "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"values\":[[1793404800,\"1.01\"]]}]}}");
    var result =
        connector().execute(target("HTTP"), query("query_metrics", "HTTP_ERROR_RATIO", null));
    assertThat(result.status()).isEqualTo("FAILED");
    assertThat(result.code()).isEqualTo("TOOL_INVALID_RESPONSE");
    assertThat(result.observations()).isEmpty();
  }

  @Test
  void selfCannotSubstituteCpuForBusinessMetrics() {
    var self =
        new ServiceTarget(
            "self",
            "oncall-alert-service",
            "dev",
            "本机",
            true,
            "SELF",
            null,
            null,
            null,
            null,
            null,
            null,
            1);
    for (String selector :
        List.of("HTTP_REQUEST_RATE", "HTTP_ERROR_RATIO", "HTTP_P99_LATENCY_MS")) {
      var request =
          new ToolRequest(self.service(), "dev", "query_metrics", from, to, 5, selector, null);
      var result = connector().execute(self, request);
      assertThat(result.status()).as(selector).isEqualTo("NOT_CONFIGURED");
      assertThat(result.observations()).isEmpty();
    }
    assertThat(path.get()).isNull();
  }

  @Test
  void emptyBusinessTrafficIsNotReportedAsRecovered() {
    response.set("{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[]}}");
    var result =
        connector().execute(target("HTTP"), query("query_metrics", "HTTP_ERROR_RATIO", null));
    assertThat(result.status()).isEqualTo("PARTIAL");
    assertThat(result.code()).isEqualTo("TOOL_NO_DATA");
    assertThat(result.observations()).isEmpty();
  }

  @Test
  void prometheusHonorsRequestedFiveSecondSampleInterval() {
    response.set(
        "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"values\":[[1793404800,\"2\"]]}]}}");
    var request =
        new ToolRequest(
            "order-service", "dev", "query_metrics", from, to, 100, "HTTP_REQUEST_RATE", null, 5);
    var result = connector().execute(target("HTTP"), request);
    assertThat(result.status()).isEqualTo("SUCCESS");
    assertThat(URLDecoder.decode(path.get(), StandardCharsets.UTF_8)).contains("step=5");
  }

  @Test
  void noTrafficNanRatioDoesNotBecomeZeroEvidence() {
    response.set(
        "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"values\":[[1793404800,\"NaN\"]]}]}}");
    var result =
        connector().execute(target("HTTP"), query("query_metrics", "HTTP_ERROR_RATIO", null));
    assertThat(result.status()).isEqualTo("PARTIAL");
    assertThat(result.code()).isEqualTo("TOOL_NO_DATA");
    assertThat(result.observations()).isEmpty();
  }
}
