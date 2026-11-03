package io.oncall.alert.diagnosis.model;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.oncall.alert.knowledge.KnowledgeSearch;
import io.oncall.alert.tools.ToolModels.Evidence;
import io.oncall.common.BusinessException;
import java.io.IOException;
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
