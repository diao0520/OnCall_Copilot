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

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.knowledge.KnowledgeSearch;
import io.oncall.alert.tools.ToolModels.*;
import io.oncall.common.BusinessException;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class DiagnosisToolGroundingTest {
  final ObjectMapper mapper = new ObjectMapper();
  final DiagnosisReportParser parser = new DiagnosisReportParser(mapper);
  final KnowledgeSearch.Hit kb =
      new KnowledgeSearch.Hit("doc", "version", "kb-chunk", "手册", "正文", 1, 2, "授权知识", 1, .9, 1, 1);

  Evidence tool(String id, boolean current, String status) {
    var now = Instant.now();
    return new Evidence(
        id,
        "call",
        "session",
        "incident",
        "target",
        1,
        "svc",
        "dev",
        "METRIC_OBSERVATION",
        "REAL_LOCAL",
        status,
        "仅当前堆内存快照",
        now,
        now.minusSeconds(60),
        now,
        "hash",
        List.of(new Observation("heap_used_bytes", "1234", "bytes", now, null)),
        current,
        "INTERNAL",
        now.plusSeconds(86400));
  }

  String report(String refs) {
    return "{\"summary\":\"连接池异常待核实\",\"possibleCauses\":[{\"title\":\"待验证假设\",\"confidence\":\"LOW\",\"reason\":\"已读取部分观测，仍需人工核查\",\"evidenceIds\":"
        + refs
        + "}],\"troubleshootingSteps\":[{\"order\":1,\"action\":\"人工核对指标\",\"expectedObservation\":\"核对来源与时间\",\"riskLevel\":\"LOW\"}],\"limitations\":[\"未确认根因\"]}";
  }

  @Test
  void mixedReferencesProduceOnlyServerOwnedMetadata() {
    var result =
        parser.parse(
            report("[\"kb-chunk\",\"live-1\"]"),
            List.of(kb),
            List.of(tool("live-1", true, "PARTIAL")));
    assertThat(result.path("knowledgeSources")).hasSize(1);
    assertThat(result.path("toolSources")).hasSize(1);
    assertThat(result.path("toolSources").get(0).path("evidenceId").asText()).isEqualTo("live-1");
    assertThat(result.path("toolSources").get(0).path("sourceType").asText())
        .isEqualTo("METRIC_OBSERVATION");
    assertThat(result.path("toolSources").toString()).doesNotContain("metricsUrl", "observations");
    assertThat(result.path("limitations").toString()).doesNotContain("尚未通过实时指标验证");
  }

  @Test
  void unknownOrRevokedToolReferenceNeverPasses() {
    assertThatThrownBy(
            () ->
                parser.parse(
                    report("[\"invented\"]"),
                    List.of(kb),
                    List.of(tool("live-1", true, "SUCCESS"))))
        .isInstanceOf(BusinessException.class)
        .extracting(e -> ((BusinessException) e).code())
        .isEqualTo("DIAGNOSIS_REPORT_REFERENCE_UNKNOWN");
    for (var evidence :
        List.of(
            tool("live-1", false, "SUCCESS"),
            tool("live-1", true, "FAILED"),
            tool("kb-chunk", true, "SUCCESS"))) {
      assertThatThrownBy(() -> parser.parse(report("[\"live-1\"]"), List.of(kb), List.of(evidence)))
          .isInstanceOf(BusinessException.class)
          .extracting(e -> ((BusinessException) e).code())
          .isEqualTo("DIAGNOSIS_REPORT_EVIDENCE_INVALID");
    }
  }

  @Test
  void runtimeSchemaContainsOnlyCurrentKnownReferences() {
    var schema = parser.schema(List.of(kb), List.of(tool("live-1", true, "SUCCESS")));
    assertThat(
            schema
                .at("/properties/possibleCauses/items/properties/evidenceIds/items/enum")
                .toString())
        .contains("kb-chunk", "live-1");
    assertThatThrownBy(() -> parser.schema(List.of(), List.of(tool("live-1", true, "SUCCESS"))))
        .isInstanceOf(BusinessException.class);
  }

  @Test
  void modelCannotSupplyItsOwnToolSourceMetadata() {
    assertThatThrownBy(
            () ->
                parser.parse(
                    report("[\"live-1\"]")
                        .replace("\"summary\":", "\"toolSources\":[],\"summary\":"),
                    List.of(kb),
                    List.of(tool("live-1", true, "SUCCESS"))))
        .isInstanceOf(BusinessException.class)
        .extracting(e -> ((BusinessException) e).code())
        .isEqualTo("DIAGNOSIS_REPORT_FIELDS_INVALID");
  }
}
