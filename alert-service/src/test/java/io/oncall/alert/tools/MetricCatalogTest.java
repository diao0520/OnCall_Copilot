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

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;

class MetricCatalogTest {
  @Test
  void businessDiagnosisUsesFixedSelectorsAndSelfKeepsJvm() {
    assertThat(MetricCatalog.diagnosisSelector("订单错误率过高", true)).isEqualTo("HTTP_ERROR_RATIO");
    assertThat(MetricCatalog.diagnosisSelector("P99 latency", true))
        .isEqualTo("HTTP_P99_LATENCY_MS");
    assertThat(MetricCatalog.diagnosisSelector("订单QPS下降", true)).isEqualTo("HTTP_REQUEST_RATE");
    assertThat(MetricCatalog.diagnosisSelector("线程数量异常", true)).isEqualTo("THREAD_COUNT");
    assertThat(MetricCatalog.diagnosisSelector("memory", true)).isEqualTo("HEAP_USED_BYTES");
    assertThat(MetricCatalog.diagnosisSelector("cpu", true)).isEqualTo("PROCESS_CPU_LOAD");
    assertThat(MetricCatalog.diagnosisSelector("P99 latency", false)).isEqualTo("HEAP_USED_BYTES");
  }

  @Test
  void queriesRequireScopeAndNeverClampMissingTraffic() {
    String query = MetricCatalog.prometheus("HTTP_ERROR_RATIO", "orders", "prod");
    assertThat(query)
        .contains("environment=\"prod\"", "application=\"orders\"", " > 0)")
        .doesNotContain("clamp_min");
    assertThatThrownBy(() -> MetricCatalog.prometheus("HTTP_ERROR_RATIO", "orders", "x\"}"))
        .isInstanceOf(RuntimeException.class);
    assertThat(MetricCatalog.validValue("HTTP_ERROR_RATIO", 1.1)).isFalse();
    assertThat(MetricCatalog.validValue("HTTP_P99_LATENCY_MS", Double.NaN)).isFalse();
    assertThat(MetricCatalog.supported(null)).isFalse();
  }
}
