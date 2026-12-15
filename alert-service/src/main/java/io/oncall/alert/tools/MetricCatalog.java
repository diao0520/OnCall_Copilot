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
package io.oncall.alert.tools;

import java.util.Set;

/** Fixed selectors and units shared by diagnosis and recovery. */
public final class MetricCatalog {
  private static final Set<String> JVM =
      Set.of("HEAP_USED_BYTES", "THREAD_COUNT", "PROCESS_CPU_LOAD");
  private static final Set<String> BUSINESS =
      Set.of("HTTP_REQUEST_RATE", "HTTP_ERROR_RATIO", "HTTP_P99_LATENCY_MS");

  private MetricCatalog() {}

  public static boolean supported(String selector) {
    return selector != null && (JVM.contains(selector) || BUSINESS.contains(selector));
  }

  public static boolean business(String selector) {
    return selector != null && BUSINESS.contains(selector);
  }

  public static String unit(String selector) {
    return switch (selector == null ? "" : selector) {
      case "HEAP_USED_BYTES" -> "bytes";
      case "THREAD_COUNT" -> "threads";
      case "PROCESS_CPU_LOAD", "HTTP_ERROR_RATIO" -> "ratio";
      case "HTTP_REQUEST_RATE" -> "requests/s";
      case "HTTP_P99_LATENCY_MS" -> "ms";
      default -> "";
    };
  }

  public static boolean validValue(String selector, double value) {
    return supported(selector)
        && Double.isFinite(value)
        && value >= 0
        && (!("PROCESS_CPU_LOAD".equals(selector) || "HTTP_ERROR_RATIO".equals(selector))
            || value <= 1);
  }

  public static String diagnosisSelector(String title, boolean remote) {
    if (!remote) return "HEAP_USED_BYTES";
    String text = title == null ? "" : title.toLowerCase(java.util.Locale.ROOT);
    if (text.matches(".*(线程|thread).*")) return "THREAD_COUNT";
    if (text.matches(".*(内存|heap|memory).*")) return "HEAP_USED_BYTES";
    if (text.matches(".*(cpu).*")) return "PROCESS_CPU_LOAD";
    if (text.matches(".*(延迟|时延|耗时|latency|p99|timeout|超时).*")) return "HTTP_P99_LATENCY_MS";
    if (text.matches(".*(吞吐|流量|请求量|qps|throughput).*")) return "HTTP_REQUEST_RATE";
    return "HTTP_ERROR_RATIO";
  }

  public static String prometheus(String selector, String service, String environment) {
    if (!supported(selector)
        || service == null
        || !service.matches("[A-Za-z0-9._:-]{1,120}")
        || environment == null
        || !Set.of("dev", "test", "staging", "prod").contains(environment))
      throw ToolGuard.error(400, "TOOL_SELECTOR_DENIED");
    String labels = "application=\"" + service + "\",environment=\"" + environment + "\"";
    String businessLabels = labels + ",uri!~\"/actuator(/.*)?|/metrics|/health|/healthz\"";
    String count = "http_server_requests_seconds_count";
    String total = "sum(rate(" + count + "{" + businessLabels + "}[1m]))";
    return switch (selector) {
      case "HEAP_USED_BYTES" -> "sum(jvm_memory_used_bytes{" + labels + ",area=\"heap\"})";
      case "THREAD_COUNT" -> "sum(jvm_threads_live_threads{" + labels + "})";
      case "PROCESS_CPU_LOAD" -> "avg(process_cpu_usage{" + labels + "})";
      case "HTTP_REQUEST_RATE" -> total;
      case "HTTP_ERROR_RATIO" ->
          "((sum(rate("
              + count
              + "{"
              + businessLabels
              + ",status=~\"5..\"}[1m])) or (0 * "
              + total
              + ")) / "
              + total
              + ") and ("
              + total
              + " > 0)";
      case "HTTP_P99_LATENCY_MS" ->
          "1000 * histogram_quantile(0.99, sum by (le) (rate(http_server_requests_seconds_bucket{"
              + businessLabels
              + "}[1m])))";
      default -> throw ToolGuard.error(400, "TOOL_SELECTOR_DENIED");
    };
  }
}
