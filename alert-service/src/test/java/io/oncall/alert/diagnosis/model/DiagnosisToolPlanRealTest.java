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
package io.oncall.alert.diagnosis.model;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.knowledge.KnowledgeSearch;
import io.oncall.alert.llm.*;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "ONCALL_REAL_MODEL_TEST", matches = "true")
class DiagnosisToolPlanRealTest {
  @Test
  void actualLocalPlannerProducesThreeValidatedBoundedSelections() {
    var mapper = new ObjectMapper();
    var properties =
        new LlmProperties(
            true,
            LlmProperties.Provider.LOCAL,
            URI.create("http://127.0.0.1:11434/v1/chat/completions"),
            "qwen3:1.7b",
            "",
            null,
            "",
            "",
            120,
            512);
    var gateway =
        new DiagnosisModelGateway(
            new ChatClient(properties, mapper),
            properties,
            new DiagnosisReportParser(mapper),
            mapper);
    var tools =
        List.of("query_metrics", "query_traces", "search_logs", "health_check", "get_deployment");
    var kb =
        List.of(
            new KnowledgeSearch.Hit(
                "planner-real-doc",
                "planner-real-version",
                "planner-real-chunk",
                "数据库连接池人工排查",
                "runbook",
                1,
                2,
                "连接池等待线程增长时人工检查指标、超时日志及相关调用链。",
                1,
                .9,
                1,
                1));
    for (int attempt = 0; attempt < 3; attempt++) {
      var plan =
          gateway.plan(
              mapper.createObjectNode().put("service", "order-service").put("title", "连接池等待与请求超时"),
              kb,
              tools);
      assertThat(plan).hasSizeLessThanOrEqualTo(5).doesNotHaveDuplicates();
      assertThat(tools).containsAll(plan);
      assertThat(gateway.health().availability()).isEqualTo("AVAILABLE");
      assertThat(gateway.health().provider()).isEqualTo("LOCAL");
    }
  }
}
