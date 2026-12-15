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

import static io.oncall.alert.tools.ToolModels.*;
import static io.oncall.alert.tools.connectors.SafeToolHttp.failure;

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.platform.ApplicationNameProperties;
import io.oncall.alert.tools.MetricCatalog;
import io.oncall.alert.tools.ToolConnector;
import io.oncall.alert.tools.ToolsProperties;
import java.lang.management.ManagementFactory;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Component;

/** Explicit read-only connector. Registry and authorization checks are repeated by the caller. */
@Component
public class ReadOnlyToolConnector implements ToolConnector {
  private final ObjectMapper mapper;
  private final SafeToolHttp http;
  private final String applicationName;
  private final Supplier<BuildProperties> build;
  private final ZoneId skywalkingZone;
  private static final Set<String> HEALTH_PATHS = Set.of("/actuator/health", "/health", "/healthz");
  private static final DateTimeFormatter TRACE_TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HHmmss");

  @Autowired
  public ReadOnlyToolConnector(
      ObjectMapper mapper,
      ObjectProvider<BuildProperties> build,
      ApplicationNameProperties application,
      ToolsProperties properties) {
    this(
        mapper,
        application.name(),
        build::getIfAvailable,
        properties.skywalkingZone(),
        properties.timeoutMs());
  }

  ReadOnlyToolConnector(
      ObjectMapper mapper, String applicationName, Supplier<BuildProperties> build, String zone) {
    this(mapper, applicationName, build, zone, 5000);
  }

  private ReadOnlyToolConnector(
      ObjectMapper mapper,
      String applicationName,
      Supplier<BuildProperties> build,
      String zone,
      int timeoutMs) {
    this.mapper = mapper;
    this.http = new SafeToolHttp(mapper, timeoutMs);
    this.applicationName = applicationName;
    this.build = build;
    this.skywalkingZone = ZoneId.of(zone);
  }

  @Override
  public ToolOutcome execute(ServiceTarget target, ToolRequest request) {
    String type = sourceType(request == null ? null : request.tool()),
        origin = target != null && "SELF".equals(target.provider()) ? "REAL_LOCAL" : "REAL_REMOTE";
    try {
      if (target == null
          || request == null
          || !target.enabled()
          || !Objects.equals(target.service(), request.service())
          || !Objects.equals(target.environment(), request.environment()))
        return outcome("DENIED", "TOOL_DENIED", type, origin, "工具目标或范围未授权", List.of());
      if (request.from() == null
          || request.to() == null
          || !request.to().isAfter(request.from())
          || Duration.between(request.from(), request.to()).compareTo(Duration.ofMinutes(30)) > 0
          || request.limit() < 1
          || request.limit() > 100
          || request.sampleIntervalSeconds() < 5
          || request.sampleIntervalSeconds() > 1800)
        return outcome("DENIED", "TOOL_DENIED", type, origin, "查询窗口或数量不符合约束", List.of());
      if ("SELF".equals(target.provider())) {
        if (!applicationName.equals(target.service()) || !"dev".equals(target.environment()))
          return outcome("DENIED", "TOOL_DENIED", type, origin, "本机运行时不能代替其他服务", List.of());
        return switch (request.tool()) {
          case "query_metrics" -> selfMetrics(request);
          case "health_check" -> health(target, origin);
          case "get_deployment" -> selfDeployment();
          case "query_traces", "search_logs" -> notConfigured(type, origin);
          default -> outcome("DENIED", "TOOL_DENIED", type, origin, "工具不在只读白名单", List.of());
        };
      }
      if (!"HTTP".equals(target.provider()))
        return outcome("DENIED", "TOOL_DENIED", type, origin, "提供方未注册", List.of());
      return switch (request.tool()) {
        case "query_metrics" -> prometheus(target, request);
        case "search_logs" -> loki(target, request);
        case "query_traces" -> skywalking(target, request);
        case "health_check" -> health(target, origin);
        case "get_deployment" -> notConfigured(type, origin);
        default -> outcome("DENIED", "TOOL_DENIED", type, origin, "工具不在只读白名单", List.of());
      };
    } catch (SafeToolHttp.ToolFailure e) {
      String status =
          e.code().equals("TOOL_TIMEOUT")
              ? "TIMEOUT"
              : e.code().equals("TOOL_DENIED")
                      || e.code().equals("TOOL_SELECTOR_DENIED")
                      || e.code().equals("TOOL_CONFIG_INVALID")
                  ? "DENIED"
                  : "FAILED";
      return outcome(status, e.code(), type, origin, "只读数据源未返回可用的受控结果", List.of());
    } catch (Exception e) {
      return outcome("FAILED", "TOOL_INVALID_RESPONSE", type, origin, "数据源响应不符合只读协议", List.of());
    }
  }

  private ToolOutcome selfMetrics(ToolRequest request) {
    selector(request.selector());
    if (MetricCatalog.business(request.selector()))
      return notConfigured("METRIC_OBSERVATION", "REAL_LOCAL");
    Instant now = Instant.now();
    String value, unit;
    switch (request.selector()) {
      case "HEAP_USED_BYTES" -> {
        value = Long.toString(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
        unit = "bytes";
      }
      case "THREAD_COUNT" -> {
        value = Integer.toString(ManagementFactory.getThreadMXBean().getThreadCount());
        unit = "threads";
      }
      default -> {
        var bean = ManagementFactory.getOperatingSystemMXBean();
        double load =
            bean instanceof com.sun.management.OperatingSystemMXBean operating
                ? operating.getProcessCpuLoad()
                : -1;
        if (load < 0)
          return outcome(
              "PARTIAL",
              "CURRENT_SNAPSHOT_ONLY",
              "METRIC_OBSERVATION",
              "REAL_LOCAL",
              "当前平台未提供进程CPU采样；没有历史时间序列",
              List.of());
        value = Double.toString(load);
        unit = "ratio";
      }
    }
    return outcome(
        "PARTIAL",
        "CURRENT_SNAPSHOT_ONLY",
        "METRIC_OBSERVATION",
        "REAL_LOCAL",
        "仅为本应用当前JVM快照，不代表所请求时间窗口的历史指标",
        List.of(new Observation(request.selector(), value, unit, now, null)));
  }

  private ToolOutcome selfDeployment() {
    Instant now = Instant.now();
    var properties = build.get();
    String version = properties == null ? null : properties.getVersion();
    List<Observation> observations = new ArrayList<>();
    observations.add(
        new Observation(
            "process_started_at",
            Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime()).toString(),
            "UTC",
            now,
            null));
    if (version != null && !version.isBlank())
      observations.add(
          new Observation("application_version", ToolRedactor.text(version, 100), null, now, null));
    return outcome(
        version == null || version.isBlank() ? "PARTIAL" : "SUCCESS",
        version == null || version.isBlank() ? "BUILD_VERSION_UNKNOWN" : "OK",
        "DEPLOYMENT_INFO",
        "REAL_LOCAL",
        version == null || version.isBlank()
            ? "读取到实际进程启动时间，构建版本未知；不推断最近发布变化"
            : "本应用实际构建版本和进程启动信息，不包含发布者或变更历史",
        observations);
  }

  private ToolOutcome health(ServiceTarget target, String origin) {
    if (blank(target.healthUrl())) return notConfigured("HEALTH_RESULT", origin);
    URI uri = endpoint(target.healthUrl());
    if (!HEALTH_PATHS.contains(uri.getPath())) throw failure("TOOL_DENIED");
    JsonNode data = http.get(uri);
    String status = data == null ? "" : data.path("status").asText();
    if (!Set.of("UP", "DOWN", "OUT_OF_SERVICE", "UNKNOWN").contains(status))
      throw failure("TOOL_INVALID_RESPONSE");
    return outcome(
        "SUCCESS",
        "OK",
        "HEALTH_RESULT",
        origin,
        "注册目标当前健康状态（不是历史窗口验证）",
        List.of(new Observation("health_status", status, null, Instant.now(), null)));
  }

  private ToolOutcome prometheus(ServiceTarget target, ToolRequest request) {
    if (blank(target.metricsUrl())) return notConfigured("METRIC_OBSERVATION", "REAL_REMOTE");
    selector(request.selector());
    String service = serviceLabel(target);
    String metric = MetricCatalog.prometheus(request.selector(), service, target.environment());
    JsonNode data =
        http.get(
            route(
                target.metricsUrl(),
                "/api/v1/query_range",
                Map.of(
                    "query",
                    metric,
                    "start",
                    decimalSeconds(ceilMillis(request.from())),
                    "end",
                    decimalSeconds(request.to().truncatedTo(java.time.temporal.ChronoUnit.MILLIS)),
                    "step",
                    Integer.toString(request.sampleIntervalSeconds()))));
    if (data == null
        || !"success".equals(data.path("status").asText())
        || !"matrix".equals(data.at("/data/resultType").asText())
        || !data.at("/data/result").isArray()) throw failure("TOOL_INVALID_RESPONSE");
    List<Observation> values = new ArrayList<>();
    for (var series : data.at("/data/result")) {
      if (!series.path("values").isArray()) throw failure("TOOL_INVALID_RESPONSE");
      for (var point : series.path("values")) {
        if (!point.isArray()
            || point.size() != 2
            || !point.get(0).isNumber()
            || !point.get(1).isTextual()) throw failure("TOOL_INVALID_RESPONSE");
        double number = Double.parseDouble(point.get(1).asText());
        if (MetricCatalog.business(request.selector()) && Double.isNaN(number)) continue;
        if (!MetricCatalog.validValue(request.selector(), number))
          throw failure("TOOL_INVALID_RESPONSE");
        Instant time = metricTimestamp(point.get(0));
        within(time, request);
        latest(
            values,
            new Observation(
                request.selector(), Double.toString(number), unit(request.selector()), time, null),
            request.limit());
      }
    }
    return remote("METRIC_OBSERVATION", values, "注册Prometheus目标返回的受限指标时间点；保留时间、单位与采样点");
  }

  private ToolOutcome loki(ServiceTarget target, ToolRequest request) {
    if (blank(target.logsUrl())) return notConfigured("LOG_SAMPLE", "REAL_REMOTE");
    String label = blank(target.logLabel()) ? "service_name" : target.logLabel();
    if (!label.matches("[A-Za-z_][A-Za-z0-9_]{0,63}")) throw failure("TOOL_CONFIG_INVALID");
    String query = "{" + label + "=" + json(serviceLabel(target)) + "}";
    if (!blank(request.keyword())) {
      if (request.keyword().length() > 100) throw failure("TOOL_DENIED");
      query += " |= " + json(request.keyword());
    }
    JsonNode data =
        http.get(
            route(
                target.logsUrl(),
                "/loki/api/v1/query_range",
                Map.of(
                    "query",
                    query,
                    "start",
                    nanos(request.from()),
                    "end",
                    nanos(request.to()),
                    "limit",
                    Integer.toString(request.limit()),
                    "direction",
                    "backward")));
    if (data == null
        || !"success".equals(data.path("status").asText())
        || !"streams".equals(data.at("/data/resultType").asText())
        || !data.at("/data/result").isArray()) throw failure("TOOL_INVALID_RESPONSE");
    List<Observation> values = new ArrayList<>();
    for (var stream : data.at("/data/result")) {
      if (!stream.path("values").isArray()) throw failure("TOOL_INVALID_RESPONSE");
      for (var point : stream.path("values")) {
        if (!point.isArray()
            || point.size() != 2
            || !point.get(0).isTextual()
            || !point.get(1).isTextual()) throw failure("TOOL_INVALID_RESPONSE");
        long timestamp = Long.parseLong(point.get(0).asText());
        Instant time =
            Instant.ofEpochSecond(
                Math.floorDiv(timestamp, 1_000_000_000L), Math.floorMod(timestamp, 1_000_000_000L));
        within(time, request);
        latest(
            values,
            new Observation(
                "log_sample", ToolRedactor.text(point.get(1).asText(), 500), null, time, null),
            request.limit());
      }
    }
    return remote("LOG_SAMPLE", values, "注册Loki目标的受限日志样本，已脱敏；未复制标签和原始响应");
  }

  private ToolOutcome skywalking(ServiceTarget target, ToolRequest request) {
    if (blank(target.tracesUrl())) return notConfigured("TRACE_OBSERVATION", "REAL_REMOTE");
    String id = target.externalServiceName();
    if (blank(id) || id.equals("0") || !id.matches("[A-Za-z0-9._:-]{1,120}"))
      throw failure("TOOL_CONFIG_INVALID");
    String query =
        "query OnCallTraces($condition: TraceQueryConditionByName!) { queryBasicTracesByName(condition: $condition) { traces { duration start isError traceIds } } }";
    var condition =
        Map.of(
            "service",
            Map.of("serviceName", id),
            "queryDuration",
            Map.of(
                "start",
                TRACE_TIME.format(request.from().atZone(skywalkingZone)),
                "end",
                TRACE_TIME.format(request.to().atZone(skywalkingZone)),
                "step",
                "SECOND"),
            "traceState",
            "ERROR",
            "queryOrder",
            "BY_DURATION",
            "paging",
            Map.of("pageNum", 1, "pageSize", request.limit()));
    JsonNode data =
        http.post(
            route(target.tracesUrl(), "/graphql", Map.of()),
            Map.of("query", query, "variables", Map.of("condition", condition)));
    if (data == null
        || data.hasNonNull("errors")
        || !data.at("/data/queryBasicTracesByName/traces").isArray())
      throw failure("TOOL_INVALID_RESPONSE");
    List<Observation> values = new ArrayList<>();
    for (var trace : data.at("/data/queryBasicTracesByName/traces")) {
      if (!trace.path("duration").isIntegralNumber()
          || trace.path("duration").longValue() < 0
          || !trace.path("traceIds").isArray()
          || trace.path("traceIds").isEmpty()
          || !trace.path("isError").isBoolean()) throw failure("TOOL_INVALID_RESPONSE");
      String traceId = trace.path("traceIds").get(0).asText();
      if (!traceId.matches("[A-Za-z0-9._:-]{1,200}")) throw failure("TOOL_INVALID_RESPONSE");
      Instant time = Instant.ofEpochMilli(Long.parseLong(trace.path("start").asText()));
      within(time, request);
      if (values.size() < request.limit())
        values.add(
            new Observation(
                trace.path("isError").asBoolean() ? "error_trace_duration" : "trace_duration",
                trace.path("duration").asText(),
                "ms",
                time,
                traceId));
    }
    return remote("TRACE_OBSERVATION", values, "注册SkyWalking服务名的错误Trace摘要，按耗时排序；未读取Span正文与Tags");
  }

  private ToolOutcome remote(String type, List<Observation> values, String summary) {
    values.sort(Comparator.comparing(Observation::observedAt).reversed());
    return outcome(
        values.isEmpty() ? "PARTIAL" : "SUCCESS",
        values.isEmpty() ? "TOOL_NO_DATA" : "OK",
        type,
        "REAL_REMOTE",
        values.isEmpty() ? "数据源未返回该窗口内样本；不能据此认定服务正常" : summary,
        values);
  }

  private void latest(List<Observation> values, Observation item, int limit) {
    if (values.size() < limit) {
      values.add(item);
      return;
    }
    int oldest = 0;
    for (int index = 1; index < values.size(); index++)
      if (values.get(index).observedAt().isBefore(values.get(oldest).observedAt())) oldest = index;
    if (item.observedAt().isAfter(values.get(oldest).observedAt())) values.set(oldest, item);
  }

  private ToolOutcome notConfigured(String type, String origin) {
    return outcome(
        "NOT_CONFIGURED", "NOT_CONFIGURED", type, origin, "该只读数据源尚未配置，没有模拟或补造数据", List.of());
  }

  private ToolOutcome outcome(
      String status,
      String code,
      String type,
      String origin,
      String summary,
      List<Observation> values) {
    return new ToolOutcome(status, code, type, origin, summary, List.copyOf(values));
  }

  private String sourceType(String tool) {
    if (tool == null) return "HEALTH_RESULT";
    return switch (tool) {
      case "query_metrics" -> "METRIC_OBSERVATION";
      case "query_traces" -> "TRACE_OBSERVATION";
      case "search_logs" -> "LOG_SAMPLE";
      case "get_deployment" -> "DEPLOYMENT_INFO";
      default -> "HEALTH_RESULT";
    };
  }

  private void selector(String selector) {
    if (!MetricCatalog.supported(selector)) throw failure("TOOL_SELECTOR_DENIED");
  }

  private String serviceLabel(ServiceTarget target) {
    String service =
        blank(target.externalServiceName()) ? target.service() : target.externalServiceName();
    if (!service.matches("[A-Za-z0-9._:-]{1,120}")) throw failure("TOOL_CONFIG_INVALID");
    return service;
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }

  private String unit(String selector) {
    return MetricCatalog.unit(selector);
  }

  private String json(String text) {
    try {
      return mapper.writeValueAsString(text);
    } catch (Exception e) {
      throw failure("TOOL_CONFIG_INVALID");
    }
  }

  private static Instant ceilMillis(Instant value) {
    Instant floor = value.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
    return floor.equals(value) ? value : floor.plusMillis(1);
  }

  private static String decimalSeconds(Instant value) {
    return java.math.BigDecimal.valueOf(value.getEpochSecond())
        .add(java.math.BigDecimal.valueOf(value.getNano(), 9))
        .stripTrailingZeros()
        .toPlainString();
  }

  private static Instant metricTimestamp(JsonNode value) {
    try {
      var seconds = value.decimalValue();
      long whole = seconds.setScale(0, java.math.RoundingMode.FLOOR).longValueExact();
      int nanos =
          seconds.subtract(java.math.BigDecimal.valueOf(whole)).movePointRight(9).intValueExact();
      return Instant.ofEpochSecond(whole, nanos);
    } catch (RuntimeException invalid) {
      throw failure("TOOL_INVALID_RESPONSE");
    }
  }

  private static String nanos(Instant time) {
    return Long.toString(
        Math.addExact(Math.multiplyExact(time.getEpochSecond(), 1_000_000_000L), time.getNano()));
  }

  private static void within(Instant instant, ToolRequest request) {
    if (instant.isBefore(request.from()) || instant.isAfter(request.to()))
      throw failure("TOOL_INVALID_RESPONSE");
  }

  private URI endpoint(String value) {
    try {
      URI uri = URI.create(value);
      if (uri.getHost() == null
          || uri.getUserInfo() != null
          || uri.getRawQuery() != null
          || uri.getFragment() != null
          || !Set.of("http", "https").contains(uri.getScheme())
          || uri.getPort() > 65535
          || uri.getPort() == 0) throw failure("TOOL_DENIED");
      return uri;
    } catch (IllegalArgumentException e) {
      throw failure("TOOL_DENIED");
    }
  }

  private URI route(String endpoint, String suffix, Map<String, String> parameters) {
    URI base = endpoint(endpoint);
    String path = base.getPath() == null ? "" : base.getPath();
    String raw = base.toString().replaceAll("/+$", "");
    if (!path.endsWith(suffix)) raw += suffix;
    if (!parameters.isEmpty())
      raw +=
          "?"
              + parameters.entrySet().stream()
                  .sorted(Map.Entry.comparingByKey())
                  .map(
                      entry ->
                          URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8)
                              + "="
                              + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
                  .collect(java.util.stream.Collectors.joining("&"));
    return URI.create(raw);
  }
}
