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
package io.oncall.alert;

import io.oncall.alert.ingest.SkyWalkingSourceSettings;
import io.oncall.alert.ingest.SkyWalkingAdapter;
import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.common.BusinessException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SkyWalkingAdapterTest {
  private final SkyWalkingAdapter adapter = new SkyWalkingAdapter(new ObjectMapper());
  private final SkyWalkingSourceSettings defaults =
      new SkyWalkingSourceSettings("dev", "sw-cluster", "sw-namespace");
  private static final String OFFICIAL =
      """
    [{"scopeId":1,"scope":"SERVICE","name":"serviceA","id0":"12","id1":"","ruleName":"service_resp_time_rule","alarmMessage":"alarmMessage xxxx","startTime":1560524171000,"tags":[{"key":"level","value":"WARNING"}]},
     {"scopeId":1,"scope":"SERVICE","name":"serviceB","id0":"23","id1":"","ruleName":"service_resp_time_rule","alarmMessage":"alarmMessage yyy","startTime":1560524171000,"tags":[{"key":"level","value":"CRITICAL"}]}]
    """;

  private byte[] bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }

  private String one() {
    return OFFICIAL.substring(0, OFFICIAL.indexOf("},\n") + 1) + "]";
  }

  private void invalid(String body) {
    assertThatThrownBy(() -> adapter.normalize(bytes(body), defaults))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> {
              assertThat(e.status()).isEqualTo(400);
              assertThat(e.code()).isEqualTo("INVALID_SKYWALKING_ALERT");
            });
  }

  @Test
  void officialWebhookExampleMapsWithoutInventingStatusOrSeverity() {
    var results = adapter.normalize(bytes(OFFICIAL), defaults);
    assertThat(results).hasSize(2);
    assertThat(results.getFirst().service()).isEqualTo("servicea");
    assertThat(results.getFirst().status()).isEqualTo("FIRING");
    assertThat(results.getFirst().severity()).isEqualTo("UNKNOWN");
    assertThat(results.getFirst().occurredAt()).isEqualTo(Instant.ofEpochMilli(1560524171000L));
    assertThat(results.getFirst().startsAt()).isEqualTo(results.getFirst().occurredAt());
    assertThat(results.getFirst().environment()).isEqualTo("dev");
    assertThat(results.getFirst().namespace()).isEqualTo("sw-namespace");
    assertThat(results.getFirst().instance()).isNull();
    assertThatThrownBy(() -> results.add(results.getFirst()))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void repeatDeliveryHasStableBusinessIdAndRuleAndCycleRemainDistinct() {
    var first = adapter.normalize(bytes(OFFICIAL), defaults);
    assertThat(adapter.normalize(bytes(OFFICIAL), defaults)).isEqualTo(first);
    assertThat(first.get(0).sourceEventId()).isNotEqualTo(first.get(1).sourceEventId());
    assertThat(
            adapter
                .normalize(bytes(OFFICIAL.replace("1560524171000", "1560524172000")), defaults)
                .getFirst()
                .sourceEventId())
        .isNotEqualTo(first.getFirst().sourceEventId());
    assertThat(
            adapter
                .normalize(
                    bytes(OFFICIAL.replace("service_resp_time_rule", "different_rule")), defaults)
                .getFirst()
                .sourceEventId())
        .isNotEqualTo(first.getFirst().sourceEventId());
  }

  @Test
  void serviceCatalogAliasesAndRuleSeverityAreSourceOwned() {
    var settings =
        new SkyWalkingSourceSettings(
            "prod",
            "production-cluster",
            "production",
            Map.of("serviceA", "order-service", "serviceB", "payment-service"),
            Map.of(),
            Map.of("service_resp_time_rule", "SEV2"));
    var first =
        adapter
            .normalize(
                bytes(
                    OFFICIAL.replace(
                        "\"scopeId\":1",
                        "\"environment\":\"dev\",\"severity\":\"P0\",\"scopeId\":1")),
                settings)
            .getFirst();
    assertThat(first.service()).isEqualTo("order-service");
    assertThat(first.environment()).isEqualTo("prod");
    assertThat(first.severity()).isEqualTo("SEV2");
  }

  @Test
  void instanceRequiresExplicitScopeEntityMapping() {
    String body =
        OFFICIAL
            .replace("\"scopeId\":1", "\"scopeId\":2")
            .replace("\"scope\":\"SERVICE\"", "\"scope\":\"SERVICE_INSTANCE\"");
    invalid(body);
    var settings =
        new SkyWalkingSourceSettings(
            "dev",
            "sw-cluster",
            "sw-namespace",
            Map.of(),
            Map.of(
                SkyWalkingAdapter.entityKey("SERVICE_INSTANCE", "12", ""),
                "order-service",
                SkyWalkingAdapter.entityKey("SERVICE_INSTANCE", "23", ""),
                "order-service"),
            Map.of());
    var result = adapter.normalize(bytes(body), settings);
    assertThat(result.getFirst().service()).isEqualTo("order-service");
    assertThat(result.getFirst().instance()).startsWith("sw-instance-");
    assertThat(result.getFirst().instance()).isNotEqualTo(result.get(1).instance());
    assertThat(result.getFirst().groupKey()).isEqualTo(result.get(1).groupKey());
  }

  @Test
  void unsupportedScopesAndMismatchedScopeIdsAreRejected() {
    invalid(OFFICIAL.replace("\"scopeId\":1", "\"scopeId\":3"));
    invalid(OFFICIAL.replace("\"SERVICE\"", "\"ENDPOINT\""));
    invalid(OFFICIAL.replace("\"scopeId\":1", "\"scopeId\":\"1\""));
  }

  @Test
  void batchMustBeNonemptyArrayAndAtMost100Entries() {
    invalid("[]");
    invalid("{}");
    invalid("null");
    invalid("[null]");
    String item = one().substring(1, one().length() - 1);
    String full = "[" + String.join(",", java.util.Collections.nCopies(100, item)) + "]";
    assertThat(adapter.normalize(bytes(full), defaults)).hasSize(100);
    invalid("[" + String.join(",", java.util.Collections.nCopies(101, item)) + "]");
  }

  @Test
  void anyInvalidEntryRejectsWholeBatchWithoutReturningPartialResults() {
    invalid(OFFICIAL.replace("\"id0\":\"23\"", "\"id0\":null"));
    invalid(OFFICIAL.replace("\"name\":\"serviceB\"", "\"name\":23"));
    invalid(OFFICIAL.replace("\"ruleName\":\"service_resp_time_rule\"", "\"ruleName\":\" \""));
  }

  @Test
  void timestampsMustBeIntegralPositiveEpochMilliseconds() {
    for (String value :
        new String[] {"null", "0", "-1", "1.5", "\"1560524171000\"", "9223372036854775808"})
      invalid(OFFICIAL.replace("1560524171000", value));
    invalid(
        OFFICIAL.replace(
            "1560524171000", Long.toString(Instant.now().plusSeconds(3600).toEpochMilli())));
  }

  @Test
  void tagLimitsAndTypesAreValidatedButDoNotControlAuthorization() {
    invalid(
        OFFICIAL.replace("\"tags\":[{\"key\":\"level\",\"value\":\"WARNING\"}]", "\"tags\":{}"));
    invalid(OFFICIAL.replace("\"value\":\"WARNING\"", "\"value\":{\"nested\":1}"));
    invalid(OFFICIAL.replace("WARNING", "x".repeat(513)));
    invalid(OFFICIAL.replace("\"key\":\"level\"", "\"key\":\"" + "x".repeat(65) + "\""));
    String tags =
        "["
            + String.join(
                ",", java.util.Collections.nCopies(101, "{\"key\":\"a\",\"value\":\"b\"}"))
            + "]";
    invalid(OFFICIAL.replace("[{\"key\":\"level\",\"value\":\"WARNING\"}]", tags));
    assertThat(
            adapter.normalize(
                bytes(
                    OFFICIAL.replace(
                        "\"tags\":[{\"key\":\"level\",\"value\":\"WARNING\"}]", "\"tags\":null")),
                defaults))
        .hasSize(2);
  }

  @Test
  void inputSizeNestingAndDuplicateFieldsAreRejected() {
    invalid("{");
    invalid(" ");
    invalid("[" + " ".repeat(1024 * 1024) + "]");
    invalid(OFFICIAL + "{}");
    invalid(OFFICIAL.replace("\"scopeId\":1", "\"scopeId\":1,\"scopeId\":2"));
    invalid(OFFICIAL.replace("\"id0\":\"12\"", "\"extra\":[[[[[[[[[[1]]]]]]]]]],\"id0\":\"12\""));
    assertThatThrownBy(() -> adapter.normalize(null, defaults))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> adapter.normalize(bytes(OFFICIAL), null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void longTitlesAreBoundedAndMissingMessagesHaveHonestFallback() {
    var longMessage =
        adapter
            .normalize(bytes(OFFICIAL.replace("alarmMessage xxxx", "x".repeat(800))), defaults)
            .getFirst();
    assertThat(longMessage.title()).hasSize(500);
    var emoji =
        adapter
            .normalize(
                bytes(OFFICIAL.replace("alarmMessage xxxx", "x".repeat(499) + "🚨")), defaults)
            .getFirst();
    assertThat(emoji.title()).hasSize(499);
    var fallback =
        adapter.normalize(bytes(OFFICIAL.replace("alarmMessage xxxx", "")), defaults).getFirst();
    assertThat(fallback.title()).isEqualTo("service_resp_time_rule: serviceA");
  }

  @Test
  void unsafeOrUnknownServiceNamesRequireExplicitCatalogAlias() {
    invalid(OFFICIAL.replace("serviceA", "legacy/service"));
    assertThat(
            adapter
                .normalize(bytes(OFFICIAL.replace("serviceA", "Order-Service")), defaults)
                .getFirst()
                .service())
        .isEqualTo("order-service");
  }

  @Test
  void sourceConfigurationIsValidatedAndDefensivelyCopied() {
    assertThatThrownBy(() -> new SkyWalkingSourceSettings("unknown", "c", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SkyWalkingSourceSettings("dev", " ", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SkyWalkingSourceSettings("dev", "c", "x".repeat(101)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new SkyWalkingSourceSettings(
                    "dev", "c", "", Map.of("name", "invalid service"), Map.of(), Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new SkyWalkingSourceSettings(
                    "dev", "c", "", Map.of(), Map.of("untrusted-key", "order-service"), Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new SkyWalkingSourceSettings(
                    "dev", "c", "", Map.of(), Map.of(), Map.of("rule", "CRITICAL")))
        .isInstanceOf(IllegalArgumentException.class);
    var aliases = new java.util.HashMap<String, String>();
    aliases.put("a", "order-service");
    var settings = new SkyWalkingSourceSettings("dev", "c", null, aliases, null, null);
    aliases.put("a", "other-service");
    assertThat(settings.serviceAliases().get("a")).isEqualTo("order-service");
    assertThat(settings.namespace()).isEmpty();
    var tooMany = new java.util.HashMap<String, String>();
    for (int i = 0; i < 101; i++) tooMany.put("n" + i, "order-service");
    assertThatThrownBy(
            () -> new SkyWalkingSourceSettings("dev", "c", "", tooMany, Map.of(), Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
