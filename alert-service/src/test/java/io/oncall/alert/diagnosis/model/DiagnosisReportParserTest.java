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
import io.oncall.common.BusinessException;
import java.util.*;
import org.junit.jupiter.api.Test;

class DiagnosisReportParserTest {
  final ObjectMapper mapper = new ObjectMapper();
  final DiagnosisReportParser parser = new DiagnosisReportParser(mapper);
  final KnowledgeSearch.Hit hit =
      new KnowledgeSearch.Hit(
          "doc-id", "version-id", "chunk-id", "手册", "章节", 2, 4, "授权知识", 1, .9, 1, 1);

  String report() {
    return """
      {"summary":"连接池告警待排查","possibleCauses":[{"title":"连接等待","confidence":"MEDIUM","reason":"历史记录相似，尚未确认","evidenceIds":["chunk-id"]}],"troubleshootingSteps":[{"order":1,"action":"人工检查连接池指标","expectedObservation":"确认等待线程是否增加","riskLevel":"LOW"}],"limitations":["没有实时指标"]}
      """;
  }

  @Test
  void canonicalSourcesComeOnlyFromAuthorizedEvidence() {
    var result = parser.parse(report(), List.of(hit));
    assertThat(result.path("knowledgeSources").get(0).path("documentId").asText())
        .isEqualTo("doc-id");
    assertThat(result.path("knowledgeSources").get(0).path("versionId").asText())
        .isEqualTo("version-id");
    assertThat(result.path("limitations").toString()).contains("尚未通过实时指标验证");
  }

  @Test
  void unknownAndDuplicateReferencesHaveSeparateSafeCodes() {
    rejects(report().replace("chunk-id", "invented-secret"), "REFERENCE_UNKNOWN");
    rejects(
        report().replace("[\"chunk-id\"]", "[\"chunk-id\",\"chunk-id\"]"), "REFERENCE_DUPLICATE");
    rejects(report().replace("[\"chunk-id\"]", "[]"), "ARRAY_INVALID");
  }

  @Test
  void unexpectedMissingAndNullFieldsHaveFixedCode() {
    rejects(
        report().replace("\"summary\":", "\"execute\":\"secret-payload\",\"summary\":"),
        "FIELDS_INVALID");
    rejects(report().replace("\"summary\":\"连接池告警待排查\",", ""), "FIELDS_INVALID");
    rejects(report().replace("\"summary\":\"连接池告警待排查\"", "\"summary\":null"), "FIELDS_INVALID");
    rejects("null", "FIELDS_INVALID");
    rejects("[]", "FIELDS_INVALID");
  }

  @Test
  void invalidJsonMarkdownAndDuplicateKeysNeverExposeParserErrors() {
    rejects("```json\n" + report() + "\n```", "JSON_INVALID");
    rejects(
        report().replace("\"summary\":", "\"summary\":\"secret-payload\",\"summary\":"),
        "JSON_INVALID");
    rejects("{secret-payload", "JSON_INVALID");
  }

  @Test
  void trailingValuesAndMalformedTrailingTextAreRejected() {
    rejects(report() + "{}", "JSON_TRAILING");
    rejects(report() + "secret-payload", "JSON_TRAILING");
    assertThat(parser.parse(report() + " \n\t", List.of(hit))).isNotNull();
  }

  @Test
  void invalidEnumsAreNotGenericFailures() {
    rejects(report().replace("MEDIUM", "HIGH"), "ENUM_INVALID");
    rejects(report().replace("LOW", "CRITICAL"), "ENUM_INVALID");
  }

  @Test
  void invalidStepSequenceFractionalAndOverflowNumbersAreRejected() {
    for (String order : List.of("1.5", "2", "4294967297", "null", "\"1\""))
      rejects(
          report().replace("\"order\":1", "\"order\":" + order),
          order.equals("null") ? "FIELDS_INVALID" : "STEP_ORDER_INVALID");
  }

  @Test
  void arrayShapeAndEmptyLimitsAreRejected() {
    rejects(
        report().replace("\"limitations\":[\"没有实时指标\"]", "\"limitations\":[]"), "ARRAY_INVALID");
    rejects(
        report().replace("\"limitations\":[\"没有实时指标\"]", "\"limitations\":\"secret-payload\""),
        "ARRAY_INVALID");
    rejects(report().replace("[\"没有实时指标\"]", "[{}]"), "TEXT_INVALID");
  }

  @Test
  void textLengthBlankAndControlCharactersHaveFixedCode() {
    rejects(report().replace("连接池告警待排查", "x".repeat(1001)), "TEXT_INVALID");
    rejects(report().replace("连接池告警待排查", " "), "TEXT_INVALID");
    rejects(report().replace("连接池告警待排查", "secret-payload\\u0001"), "TEXT_INVALID");
    rejects(report().replace("\"summary\":\"连接池告警待排查\"", "\"summary\":1"), "TEXT_INVALID");
  }

  @Test
  void emptyAndOversizedResponseHaveSeparateCodes() {
    rejects(null, "EMPTY");
    rejects(" \n\t", "EMPTY");
    rejects("x".repeat(32769), "TOO_LARGE");
  }

  @Test
  void missingDuplicateAndNullEvidenceFailClosed() {
    for (var evidence :
        Arrays.asList(
            null, List.<KnowledgeSearch.Hit>of(), List.of(hit, hit), Arrays.asList(hit, null))) {
      assertThatThrownBy(() -> parser.parse(report(), evidence))
          .isInstanceOf(BusinessException.class)
          .extracting(e -> ((BusinessException) e).code())
          .isEqualTo("DIAGNOSIS_REPORT_EVIDENCE_INVALID");
    }
  }

  @Test
  void schemaIsStrictAndDynamicReferencesAreEnumerated() {
    var schema = parser.schema();
    assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
    assertThat(schema.path("required")).hasSize(4);
    assertThat(schema.toString()).doesNotContain("tool_calls", "command");
    var dynamic = parser.schema(List.of(hit));
    var references =
        dynamic
            .path("properties")
            .path("possibleCauses")
            .path("items")
            .path("properties")
            .path("evidenceIds");
    assertThat(references.path("uniqueItems").asBoolean()).isTrue();
    assertThat(references.path("items").path("enum")).hasSize(1);
    assertThat(references.path("items").path("enum").get(0).asText()).isEqualTo("chunk-id");
    assertThat(parser.schema().toString()).doesNotContain("chunk-id");
    assertThatThrownBy(() -> parser.schema(List.of())).isInstanceOf(BusinessException.class);
  }

  @Test
  void generationSchemaFieldAndReferenceOrderIsDeterministic() {
    var names = new ArrayList<String>();
    parser.schema().path("properties").fieldNames().forEachRemaining(names::add);
    assertThat(names)
        .containsExactly("limitations", "possibleCauses", "summary", "troubleshootingSteps");
    var earlier =
        new KnowledgeSearch.Hit(
            "doc-two", "version-two", "aaa-chunk", "另一手册", "章节", 1, 1, "证据", 1, .8, 2, 2);
    var first = parser.schema(List.of(hit, earlier));
    var second = parser.schema(List.of(earlier, hit));
    assertThat(first.toString()).isEqualTo(second.toString());
    var ids =
        first
            .path("properties")
            .path("possibleCauses")
            .path("items")
            .path("properties")
            .path("evidenceIds")
            .path("items")
            .path("enum");
    assertThat(ids.get(0).asText()).isEqualTo("aaa-chunk");
    assertThat(ids.get(1).asText()).isEqualTo("chunk-id");
  }

  @Test
  void validationAllowlistIsExactAndNullSafe() {
    assertThat(DiagnosisReportParser.isValidationCode("DIAGNOSIS_REPORT_REFERENCE_UNKNOWN"))
        .isTrue();
    assertThat(DiagnosisReportParser.isValidationCode("INVALID_DIAGNOSIS_REPORT")).isTrue();
    assertThat(DiagnosisReportParser.isValidationCode("DIAGNOSIS_REPORT_secret-payload")).isFalse();
    assertThat(DiagnosisReportParser.isValidationCode(null)).isFalse();
  }

  void rejects(String text, String suffix) {
    assertThatThrownBy(() -> parser.parse(text, List.of(hit)))
        .isInstanceOf(BusinessException.class)
        .satisfies(
            e -> {
              var failure = (BusinessException) e;
              assertThat(failure.code()).isEqualTo("DIAGNOSIS_REPORT_" + suffix);
              assertThat(failure.getMessage())
                  .doesNotContain("secret-payload", "invented-secret", "chunk-id");
              assertThat(failure.getCause()).isNull();
            });
  }
}
