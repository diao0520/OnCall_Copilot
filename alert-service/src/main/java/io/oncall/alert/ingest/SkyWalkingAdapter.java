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
package io.oncall.alert.ingest;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.platform.Digests;
import io.oncall.common.BusinessException;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** Bounded, side-effect-free normalization of Apache SkyWalking AlarmMessage batches. */
@Component
public class SkyWalkingAdapter {
  public static final int MAX_BODY = 1024 * 1024;
  public static final int MAX_BATCH = 100;
  private final ObjectMapper mapper;

  public SkyWalkingAdapter(ObjectMapper objectMapper) {
    mapper =
        objectMapper
            .copy()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    mapper
        .getFactory()
        .setStreamReadConstraints(
            StreamReadConstraints.builder()
                .maxNestingDepth(8)
                .maxStringLength(4000)
                .maxNumberLength(20)
                .build());
  }

  public List<GenericAlert> normalize(byte[] body, SkyWalkingSourceSettings settings) {
    if (body == null || body.length == 0 || body.length > MAX_BODY)
      throw invalid("SkyWalking请求体为空或超过1 MB");
    if (settings == null) throw new IllegalArgumentException("SkyWalking来源配置不可为空");
    JsonNode root;
    try {
      root = mapper.readTree(body);
    } catch (IOException e) {
      throw invalid("SkyWalking JSON格式或结构限制校验失败");
    }
    if (root == null || !root.isArray() || root.isEmpty() || root.size() > MAX_BATCH)
      throw invalid("SkyWalking载荷须为1至100条告警数组");
    List<GenericAlert> result = new ArrayList<>(root.size());
    for (JsonNode entry : root) result.add(normalizeEntry(entry, settings));
    return List.copyOf(result);
  }

  public static String entityKey(String scope, String id0, String id1) {
    return Digests.key(scope, id0, id1 == null ? "" : id1);
  }

  private GenericAlert normalizeEntry(JsonNode entry, SkyWalkingSourceSettings settings) {
    if (!entry.isObject() || entry.size() > 20) throw invalid("SkyWalking告警对象格式或字段数不合法");
    String scope = text(entry, "scope", 40, true);
    JsonNode scopeId = entry.get("scopeId");
    if (scopeId == null
        || !scopeId.isInt()
        || !(scope.equals("SERVICE") && scopeId.intValue() == 1
            || scope.equals("SERVICE_INSTANCE") && scopeId.intValue() == 2))
      throw invalid("SkyWalking当前仅支持SERVICE及显式映射的SERVICE_INSTANCE");
    String name = text(entry, "name", 500, true),
        id0 = text(entry, "id0", 512, true),
        id1 = text(entry, "id1", 512, false);
    String rule = text(entry, "ruleName", 160, true),
        message = text(entry, "alarmMessage", 4000, false);
    JsonNode timestamp = entry.get("startTime");
    if (timestamp == null
        || !timestamp.isIntegralNumber()
        || !timestamp.canConvertToLong()
        || timestamp.longValue() <= 0
        || timestamp.longValue() > Instant.now().plusSeconds(300).toEpochMilli())
      throw invalid("SkyWalking startTime须为有效epoch毫秒时间");
    validateTags(entry.get("tags"));
    String service = resolveService(scope, id0, id1, name, settings);
    Instant occurred = Instant.ofEpochMilli(timestamp.longValue());
    String title = message.isBlank() ? rule + ": " + name : message;
    int end = Math.min(title.length(), 500);
    if (end > 0 && Character.isHighSurrogate(title.charAt(end - 1))) end--;
    title = title.substring(0, end);
    String sourceEventId =
        "sw-" + Digests.key(scope, id0, id1, rule, Long.toString(timestamp.longValue()));
    String instance =
        scope.equals("SERVICE_INSTANCE") ? "sw-instance-" + Digests.key(id0, id1) : null;
    return new GenericAlert(
        sourceEventId,
        "FIRING",
        settings.severityByRule().getOrDefault(rule, "UNKNOWN"),
        title,
        rule,
        service,
        settings.environment(),
        settings.cluster(),
        settings.namespace(),
        instance,
        occurred,
        occurred);
  }

  private String resolveService(
      String scope, String id0, String id1, String name, SkyWalkingSourceSettings settings) {
    String mapped = settings.entityServices().get(entityKey(scope, id0, id1));
    if (mapped != null) return mapped;
    if (scope.equals("SERVICE_INSTANCE")) throw invalid("SkyWalking实例缺少显式服务目录映射");
    String service =
        settings.serviceAliases().getOrDefault(name, name.trim().toLowerCase(Locale.ROOT));
    if (!SkyWalkingSourceSettings.validService(service)) throw invalid("SkyWalking服务名需要配置规范化别名");
    return service;
  }

  private void validateTags(JsonNode tags) {
    if (tags == null || tags.isNull()) return;
    if (!tags.isArray() || tags.size() > 100) throw invalid("SkyWalking tags须为最多100项的数组");
    for (JsonNode tag : tags) {
      if (!tag.isObject() || tag.size() > 2) throw invalid("SkyWalking tag格式不合法");
      text(tag, "key", 64, true);
      text(tag, "value", 512, false);
    }
  }

  private String text(JsonNode node, String field, int max, boolean required) {
    JsonNode value = node.get(field);
    if (value == null || value.isNull()) {
      if (required) throw invalid("SkyWalking缺少必填字段");
      return "";
    }
    if (!value.isTextual()
        || value.textValue().length() > max
        || required && value.textValue().isBlank()) throw invalid("SkyWalking字段类型或长度不合法");
    return value.textValue();
  }

  private BusinessException invalid(String message) {
    return new BusinessException(400, "INVALID_SKYWALKING_ALERT", message);
  }
}
