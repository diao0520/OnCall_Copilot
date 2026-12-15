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

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.oncall.alert.knowledge.KnowledgeSearch;
import io.oncall.alert.tools.ToolModels.Evidence;
import io.oncall.common.BusinessException;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * Strict untrusted output validation; failures contain fixed codes and never parser diagnostics.
 */
@Component
public class DiagnosisReportParser {
  private static final String PREFIX = "DIAGNOSIS_REPORT_";
  private static final Set<String> VALIDATION_CODES =
      Set.of(
          "INVALID_DIAGNOSIS_REPORT",
          PREFIX + "EMPTY",
          PREFIX + "TOO_LARGE",
          PREFIX + "JSON_INVALID",
          PREFIX + "JSON_TRAILING",
          PREFIX + "FIELDS_INVALID",
          PREFIX + "ARRAY_INVALID",
          PREFIX + "TEXT_INVALID",
          PREFIX + "ENUM_INVALID",
          PREFIX + "STEP_ORDER_INVALID",
          PREFIX + "REFERENCE_UNKNOWN",
          PREFIX + "REFERENCE_DUPLICATE",
          PREFIX + "EVIDENCE_INVALID");
  private final ObjectMapper mapper;

  public DiagnosisReportParser(ObjectMapper mapper) {
    this.mapper = mapper;
  }

  public static boolean isValidationCode(String code) {
    return code != null && VALIDATION_CODES.contains(code);
  }

  public JsonNode parse(String text, List<KnowledgeSearch.Hit> evidence) {
    return parse(text, evidence, List.of());
  }

  private static final Set<String> METRIC_FIELDS =
      Set.of(
          "evidenceId", "origin", "service", "name", "value", "unit", "queryStartAt", "queryEndAt");

  public JsonNode incidentSchema(List<KnowledgeSearch.Hit> evidence, List<Evidence> live) {
    var knowledge = authorizedEvidence(evidence);
    var tools = authorizedTools(live, knowledge.keySet());
    var ids = new ArrayList<>(knowledge.keySet());
    ids.addAll(tools.keySet());
    var cause =
        object(
            Map.of(
                "title",
                string(200),
                "reason",
                string(350),
                "evidenceIds",
                list(enumeration(ids.toArray(String[]::new)), 0, 5)));
    var citation =
        object(
            Map.of(
                "chunkId",
                enumeration(knowledge.keySet().toArray(String[]::new)),
                "quote",
                string(260)));
    var step =
        object(
            Map.of(
                "action",
                string(350),
                "expectedObservation",
                string(350),
                "knowledgeCitations",
                list(citation, 0, 1)));
    var facts = metricFacts(live);
    Map<String, Object> metric = new TreeMap<>();
    METRIC_FIELDS.forEach(key -> metric.put(key, string(180)));
    if (!facts.isEmpty()) {
      var metricIds = new LinkedHashSet<String>();
      facts.forEach(fact -> metricIds.add(fact.path("evidenceId").asText()));
      metric.put("evidenceId", enumeration(metricIds.toArray(String[]::new)));
    }
    return mapper.valueToTree(
        object(
            Map.of(
                "possibleCauses", list(cause, 0, 1),
                "troubleshootingSteps", list(step, 1, 2),
                "metricClaims", list(object(metric), 0, facts.isEmpty() ? 0 : 1))));
  }

  public ObjectNode parseIncident(
      String text, List<KnowledgeSearch.Hit> evidence, List<Evidence> live) {
    if (text == null || text.isBlank()) throw invalid("EMPTY");
    if (text.length() > 32768) throw invalid("TOO_LARGE");
    var knowledge = authorizedEvidence(evidence);
    var tools = authorizedTools(live, knowledge.keySet());
    var node = singleJson(text);
    fields(node, Set.of("possibleCauses", "troubleshootingSteps", "metricClaims"));
    var report = mapper.createObjectNode().put("summary", "证据不足，当前无法确认根因。");
    var facts = metricFacts(live);
    report.set("confirmedFacts", facts);
    var missing = report.putArray("missingEvidence");
    var usedTools = new LinkedHashSet<String>();
    facts.forEach(fact -> usedTools.add(fact.path("evidenceId").asText()));
    boolean metricMismatch = false;
    for (var claim : array(node, "metricClaims", 0, 1)) {
      fields(claim, METRIC_FIELDS);
      METRIC_FIELDS.forEach(key -> text(claim, key, 180));
      String id = claim.path("evidenceId").asText();
      if (!tools.containsKey(id)) throw invalid("REFERENCE_UNKNOWN");
      if (facts
          .valueStream()
          .noneMatch(
              fact ->
                  METRIC_FIELDS.stream().allMatch(key -> fact.path(key).equals(claim.path(key))))) {
        metricMismatch = true;
      }
    }
    if (metricMismatch) missing.add("模型提出的指标与已读取证据不一致，请核对来源、指标、数值、单位和查询窗口。");
    var factIds = Set.copyOf(usedTools);
    var causes = report.putArray("possibleCauses");
    for (var cause : array(node, "possibleCauses", 0, 1)) {
      fields(cause, Set.of("title", "reason", "evidenceIds"));
      text(cause, "title", 200);
      text(cause, "reason", 350);
      var output =
          causes
              .addObject()
              .put("title", cause.path("title").asText())
              .put("reason", cause.path("reason").asText())
              .put("confidence", "LOW");
      var ids = output.putArray("evidenceIds");
      var seen = new HashSet<String>();
      for (var reference : array(cause, "evidenceIds", 0, 5)) {
        String id = scalar(reference, 100);
        if (!seen.add(id)) throw invalid("REFERENCE_DUPLICATE");
        if (knowledge.containsKey(id)) continue;
        var tool = tools.get(id);
        if (tool == null) throw invalid("REFERENCE_UNKNOWN");
        if (factIds.contains(id)
            || real(tool)
                && "SUCCESS".equals(tool.status())
                && Set.of("TRACE_OBSERVATION", "LOG_SAMPLE").contains(tool.sourceType())) {
          ids.add(id);
          usedTools.add(id);
        }
      }
      output.put(
          "evidenceSupport",
          ids.isEmpty() ? "当前没有可核验的本次事件观测可供复核该假设。" : "引用可回查到采集时的观测。请人工核对时间关联、反例及这些观测是否支持该假设。");
    }
    var steps = report.putArray("troubleshootingSteps");
    var usedKnowledge = new LinkedHashSet<String>();
    for (var step : array(node, "troubleshootingSteps", 1, 2)) {
      fields(step, Set.of("action", "expectedObservation", "knowledgeCitations"));
      text(step, "action", 350);
      text(step, "expectedObservation", 350);
      var output =
          steps
              .addObject()
              .put("order", steps.size())
              .put("riskLevel", "LOW")
              .put("action", step.path("action").asText())
              .put("expectedObservation", step.path("expectedObservation").asText());
      for (var citation : array(step, "knowledgeCitations", 0, 1)) {
        fields(citation, Set.of("chunkId", "quote"));
        String id = scalar(citation.path("chunkId"), 100);
        String quote = scalar(citation.path("quote"), 260);
        var hit = knowledge.get(id);
        if (hit == null) throw invalid("REFERENCE_UNKNOWN");
        if (quote.length() < 8 || !shownKnowledgeText(hit, !live.isEmpty()).contains(quote)) {
          missing.add("排查建议的摘录未在提供给模型的知识切片中核对成功。");
        } else {
          output.set("knowledgeCitation", citation);
          usedKnowledge.add(id);
        }
      }
    }
    if (facts.isEmpty()) missing.add("缺少可核对的本次事件监控指标和查询窗口。");
    missing.add("需核对事发窗口内独立的相关组件指标、日志或链路，以及能证实或反驳根因的关联。");
    report.putArray("limitations").add("根因假设与排查建议的语义相关性需人工复核。");
    var sources = report.putArray("knowledgeSources");
    for (String id : usedKnowledge) {
      var hit = knowledge.get(id);
      sources
          .addObject()
          .put("documentId", hit.docId())
          .put("versionId", hit.versionId())
          .put("chunkId", id)
          .put("title", hit.title())
          .put("startLine", hit.startLine())
          .put("endLine", hit.endLine());
    }
    report.set("toolSources", toolSources(usedTools.stream().map(tools::get).toList()));
    return report;
  }

  static String shownKnowledgeText(KnowledgeSearch.Hit hit, boolean withTools) {
    String content = hit.textContent();
    int end = Math.min(content.length(), withTools ? 700 : 1200);
    if (end > 0 && Character.isHighSurrogate(content.charAt(end - 1))) end--;
    return content.substring(0, end);
  }

  public ArrayNode metricFacts(List<Evidence> evidence) {
    var facts = mapper.createArrayNode();
    for (var item : evidence) {
      if (!"METRIC_OBSERVATION".equals(item.sourceType()) || !real(item)) continue;
      for (var value : item.observations().stream().limit(3).toList()) {
        if (value.observedAt() == null
            || !validEvidenceText(value.name(), 60)
            || !validEvidenceText(value.unit(), 30)
            || !validEvidenceText(value.value(), 180)) continue;
        try {
          new BigDecimal(value.value());
        } catch (NumberFormatException invalidNumber) {
          continue;
        }
        facts
            .addObject()
            .put("evidenceId", item.evidenceId())
            .put("sourceType", item.sourceType())
            .put("origin", item.origin())
            .put("service", item.service())
            .put("name", value.name())
            .put("value", value.value())
            .put("unit", value.unit())
            .put("queryStartAt", item.queryStartAt().toString())
            .put("queryEndAt", item.queryEndAt().toString())
            .put("observedAt", value.observedAt().toString());
      }
    }
    return facts;
  }

  static boolean real(Evidence item) {
    return Set.of("REAL_REMOTE", "REAL_LOCAL").contains(item.origin());
  }

  public JsonNode parse(
      String text, List<KnowledgeSearch.Hit> evidence, List<Evidence> toolEvidence) {
    try {
      if (text == null || text.isBlank()) throw invalid("EMPTY");
      if (text.length() > 32768) throw invalid("TOO_LARGE");
      Map<String, KnowledgeSearch.Hit> authorized = authorizedEvidence(evidence);
      Map<String, Evidence> tools = authorizedTools(toolEvidence, authorized.keySet());
      JsonNode node = singleJson(text);
      fields(node, Set.of("summary", "possibleCauses", "troubleshootingSteps", "limitations"));
      text(node, "summary", 1000);
      var causes = array(node, "possibleCauses", 1, 3);
      var steps = array(node, "troubleshootingSteps", 1, 6);
      array(node, "limitations", 1, 6).forEach(value -> scalar(value, 600));
      Set<String> used = new LinkedHashSet<>();
      for (var cause : causes) {
        fields(cause, Set.of("title", "confidence", "reason", "evidenceIds"));
        text(cause, "title", 200);
        text(cause, "reason", 1000);
        enumValue(cause, "confidence", Set.of("LOW", "MEDIUM"));
        Set<String> seen = new HashSet<>();
        for (var id : array(cause, "evidenceIds", 1, 5)) {
          String value = scalar(id, 100);
          if (!authorized.containsKey(value) && !tools.containsKey(value))
            throw invalid("REFERENCE_UNKNOWN");
          if (!seen.add(value)) throw invalid("REFERENCE_DUPLICATE");
          used.add(value);
        }
      }
      int position = 1;
      for (var step : steps) {
        fields(step, Set.of("order", "action", "expectedObservation", "riskLevel"));
        var order = step.path("order");
        if (!order.isIntegralNumber() || !order.canConvertToInt() || order.intValue() != position++)
          throw invalid("STEP_ORDER_INVALID");
        text(step, "action", 700);
        text(step, "expectedObservation", 700);
        enumValue(step, "riskLevel", Set.of("LOW", "MEDIUM", "HIGH"));
      }
      ObjectNode report = node.deepCopy();
      ArrayNode sources = report.putArray("knowledgeSources");
      for (String id : used) {
        var hit = authorized.get(id);
        if (hit == null) continue;
        sources
            .addObject()
            .put("documentId", hit.docId())
            .put("versionId", hit.versionId())
            .put("chunkId", id)
            .put("title", hit.title())
            .put("startLine", hit.startLine())
            .put("endLine", hit.endLine());
      }
      if (!tools.isEmpty())
        report.set(
            "toolSources",
            toolSources(used.stream().filter(tools::containsKey).map(tools::get).toList()));
      ((ArrayNode) report.get("limitations"))
          .add(
              tools.isEmpty()
                  ? "尚未通过实时指标验证，所有可能原因均待人工确认；排查建议仅供人工参考。"
                  : "已采集部分只读观测，仍未完成独立因果及恢复验证；所有可能原因均待人工确认，排查建议仅供人工参考。");
      return report;
    } catch (BusinessException e) {
      throw e;
    } catch (RuntimeException e) {
      throw fallback();
    }
  }

  private JsonNode singleJson(String text) {
    try (JsonParser parser = mapper.getFactory().createParser(text)) {
      parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
      JsonNode node;
      try {
        node =
            mapper
                .reader()
                .without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(parser);
      } catch (JsonProcessingException e) {
        throw invalid("JSON_INVALID");
      }
      try {
        if (parser.nextToken() != null) throw invalid("JSON_TRAILING");
      } catch (JsonProcessingException e) {
        throw invalid("JSON_TRAILING");
      }
      return node;
    } catch (BusinessException e) {
      throw e;
    } catch (IOException e) {
      throw invalid("JSON_INVALID");
    }
  }

  private Map<String, KnowledgeSearch.Hit> authorizedEvidence(List<KnowledgeSearch.Hit> evidence) {
    if (evidence == null || evidence.isEmpty() || evidence.size() > 5)
      throw invalid("EVIDENCE_INVALID");
    Map<String, KnowledgeSearch.Hit> authorized = new LinkedHashMap<>();
    for (var hit : evidence) {
      if (hit == null
          || !validEvidenceText(hit.chunkId(), 100)
          || !validEvidenceText(hit.docId(), 100)
          || !validEvidenceText(hit.versionId(), 100)
          || !validEvidenceText(hit.title(), 300)
          || hit.textContent() == null
          || hit.startLine() < 1
          || hit.endLine() < hit.startLine()
          || authorized.putIfAbsent(hit.chunkId(), hit) != null) throw invalid("EVIDENCE_INVALID");
    }
    return authorized;
  }

  private boolean validEvidenceText(String value, int max) {
    return value != null
        && !value.isBlank()
        && value.length() <= max
        && !value.chars().anyMatch(Character::isISOControl);
  }

  /**
   * Restrict model generation to this request's actual reference IDs; server checks still apply.
   */
  public JsonNode schema(List<KnowledgeSearch.Hit> evidence) {
    var authorized = authorizedEvidence(evidence);
    ObjectNode root = (ObjectNode) schema();
    ObjectNode references =
        (ObjectNode)
            root.path("properties")
                .path("possibleCauses")
                .path("items")
                .path("properties")
                .path("evidenceIds");
    references.put("uniqueItems", true);
    ArrayNode ids = ((ObjectNode) references.path("items")).putArray("enum");
    authorized.keySet().stream().sorted().forEach(ids::add);
    return root;
  }

  public JsonNode schema(List<KnowledgeSearch.Hit> evidence, List<Evidence> toolEvidence) {
    var known = authorizedEvidence(evidence);
    var tools = authorizedTools(toolEvidence, known.keySet());
    ObjectNode schema = (ObjectNode) schema(evidence);
    ArrayNode values =
        ((ObjectNode) schema.at("/properties/possibleCauses/items/properties/evidenceIds/items"))
            .putArray("enum");
    java.util.stream.Stream.concat(known.keySet().stream(), tools.keySet().stream())
        .sorted()
        .forEach(values::add);
    return schema;
  }

  public ArrayNode toolSources(List<Evidence> evidence) {
    var tools = authorizedTools(evidence, Set.of());
    ArrayNode sources = mapper.createArrayNode();
    for (var item : tools.values()) {
      sources
          .addObject()
          .put("evidenceId", item.evidenceId())
          .put("toolCallId", item.toolCallId())
          .put("sourceType", item.sourceType())
          .put("origin", item.origin())
          .put("summary", item.summary())
          .put("queryStartAt", item.queryStartAt().toString())
          .put("queryEndAt", item.queryEndAt().toString())
          .put("observedAt", item.observedAt().toString());
    }
    return sources;
  }

  private Map<String, Evidence> authorizedTools(List<Evidence> evidence, Set<String> knowledgeIds) {
    if (evidence == null || evidence.size() > 5) throw invalid("EVIDENCE_INVALID");
    Map<String, Evidence> result = new LinkedHashMap<>();
    for (var item : evidence) {
      if (item == null
          || !item.current()
          || !Set.of("SUCCESS", "PARTIAL").contains(Objects.toString(item.status(), ""))
          || !Set.of(
                  "METRIC_OBSERVATION",
                  "TRACE_OBSERVATION",
                  "LOG_SAMPLE",
                  "HEALTH_RESULT",
                  "DEPLOYMENT_INFO")
              .contains(Objects.toString(item.sourceType(), ""))
          || !Set.of("REAL_LOCAL", "REAL_REMOTE", "CONFIGURATION", "MOCK")
              .contains(Objects.toString(item.origin(), ""))
          || !validEvidenceText(item.evidenceId(), 100)
          || !validEvidenceText(item.toolCallId(), 100)
          || item.observedAt() == null
          || item.queryStartAt() == null
          || item.queryEndAt() == null
          || item.queryStartAt().isAfter(item.queryEndAt())
          || item.summary() == null
          || item.summary().isBlank()
          || item.summary().length() > 2000
          || item.observations() == null
          || item.observations().isEmpty()
          || item.observations().size() > 100
          || knowledgeIds.contains(item.evidenceId())
          || result.putIfAbsent(item.evidenceId(), item) != null) throw invalid("EVIDENCE_INVALID");
    }
    return result;
  }

  public JsonNode schema() {
    var shortText = string(200);
    var evidenceIds = list(string(100), 1, 5);
    var cause =
        object(
            Map.of(
                "title",
                shortText,
                "confidence",
                enumeration("LOW", "MEDIUM"),
                "reason",
                string(1000),
                "evidenceIds",
                evidenceIds));
    var step =
        object(
            Map.of(
                "order",
                Map.of("type", "integer", "minimum", 1, "maximum", 6),
                "action",
                string(700),
                "expectedObservation",
                string(700),
                "riskLevel",
                enumeration("LOW", "MEDIUM", "HIGH")));
    return mapper.valueToTree(
        object(
            Map.of(
                "summary",
                string(1000),
                "possibleCauses",
                list(cause, 1, 3),
                "troubleshootingSteps",
                list(step, 1, 6),
                "limitations",
                list(string(600), 1, 6))));
  }

  private static Map<String, Object> object(Map<String, ?> properties) {
    return Map.of(
        "type",
        "object",
        "properties",
        new TreeMap<>(properties),
        "required",
        properties.keySet().stream().sorted().toList(),
        "additionalProperties",
        false);
  }

  private static Map<String, Object> string(int max) {
    return Map.of("type", "string", "minLength", 1, "maxLength", max);
  }

  private static Map<String, Object> enumeration(String... values) {
    return Map.of("type", "string", "enum", List.of(values));
  }

  private static Map<String, Object> list(Object items, int min, int max) {
    return Map.of("type", "array", "items", items, "minItems", min, "maxItems", max);
  }

  private void fields(JsonNode node, Set<String> expected) {
    if (node == null || !node.isObject() || node.size() != expected.size())
      throw invalid("FIELDS_INVALID");
    node.fieldNames()
        .forEachRemaining(
            key -> {
              if (!expected.contains(key)) throw invalid("FIELDS_INVALID");
            });
    for (String key : expected) if (!node.hasNonNull(key)) throw invalid("FIELDS_INVALID");
  }

  private JsonNode array(JsonNode node, String key, int min, int max) {
    var value = node.path(key);
    if (!value.isArray() || value.size() < min || value.size() > max)
      throw invalid("ARRAY_INVALID");
    return value;
  }

  private void text(JsonNode node, String key, int max) {
    scalar(node.path(key), max);
  }

  private String scalar(JsonNode value, int max) {
    if (!value.isTextual()
        || value.asText().isBlank()
        || value.asText().length() > max
        || value
            .asText()
            .chars()
            .anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t'))
      throw invalid("TEXT_INVALID");
    return value.asText();
  }

  private void enumValue(JsonNode node, String key, Set<String> allowed) {
    if (!allowed.contains(scalar(node.path(key), 50))) throw invalid("ENUM_INVALID");
  }

  private BusinessException invalid(String suffix) {
    return new BusinessException(503, PREFIX + suffix, "模型诊断报告未通过安全校验，请根据原因码人工核查后重试");
  }

  private BusinessException fallback() {
    return new BusinessException(503, "INVALID_DIAGNOSIS_REPORT", "模型诊断报告校验异常，请人工核查后重试");
  }
}
