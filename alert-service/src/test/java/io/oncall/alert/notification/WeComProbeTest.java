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
package io.oncall.alert.notification;

import static org.assertj.core.api.Assertions.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WeComProbeTest {
  private static final String WEBHOOK =
      "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=test-probe-key-0123456789";
  private final AtomicInteger calls = new AtomicInteger();
  private final AtomicInteger factories = new AtomicInteger();

  private WeComProbe.ProbeResult run(
      String[] args, String webhook, NotificationSender.Result response) {
    Map<String, String> environment =
        webhook == null ? Map.of() : Map.of("ONCALL_WECOM_WEBHOOK", webhook);
    return WeComProbe.execute(
        args,
        environment,
        properties -> {
          factories.incrementAndGet();
          assertThat(properties.enabled()).isTrue();
          return message -> {
            calls.incrementAndGet();
            assertThat(message)
                .contains("OnCall Copilot", "测试")
                .doesNotContain("@all", "test-probe-key");
            return response;
          };
        });
  }

  @Test
  void missingConfigurationNeverConstructsTransport() {
    var result =
        run(
            new String[] {"--send"},
            null,
            new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK"));
    assertThat(result.code()).isEqualTo("WECOM_WEBHOOK_REQUIRED");
    assertThat(result.attempted()).isFalse();
    assertThat(calls.get()).isZero();
    assertThat(factories.get()).isZero();
  }

  @Test
  void defaultModeOnlyValidates() {
    var result =
        run(
            new String[] {},
            WEBHOOK,
            new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK"));
    assertThat(result.code()).isEqualTo("PREFLIGHT_OK");
    assertThat(result.attempted()).isFalse();
    assertThat(calls.get()).isZero();
    assertThat(factories.get()).isZero();
  }

  @Test
  void sendPerformsExactlyOneCallAndReportsReceipt() {
    var result =
        run(
            new String[] {"--send"},
            WEBHOOK,
            new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK"));
    assertThat(result.code()).isEqualTo("OK");
    assertThat(result.status()).isEqualTo("SENT");
    assertThat(result.attempted()).isTrue();
    assertThat(WeComProbe.exitCode(result)).isZero();
    assertThat(calls.get()).isEqualTo(1);
    assertThat(factories.get()).isEqualTo(1);
    assertThat(result.toString()).doesNotContain("test-probe-key", WEBHOOK);
  }

  @Test
  void uncertainOrRejectedNeverRetries() {
    var result =
        run(
            new String[] {"--send"},
            WEBHOOK,
            new NotificationSender.Result(
                NotificationSender.Outcome.DELIVERY_UNCERTAIN, "DELIVERY_UNCERTAIN"));
    assertThat(WeComProbe.exitCode(result)).isEqualTo(4);
    assertThat(calls.get()).isEqualTo(1);
    assertThat(result.status()).isEqualTo("DELIVERY_UNCERTAIN");
  }

  @Test
  void rejectionIsExplicitFailure() {
    var result =
        run(
            new String[] {"--send"},
            WEBHOOK,
            new NotificationSender.Result(
                NotificationSender.Outcome.RETRYABLE_FAILURE, "WECOM_REJECTED"));
    assertThat(WeComProbe.exitCode(result)).isEqualTo(3);
    assertThat(calls.get()).isEqualTo(1);
  }

  @Test
  void invalidArgumentsAndUntrustedEndpointNeverSend() {
    for (String[] args :
        List.of(
            new String[] {"--send", "--send"},
            new String[] {"--message", "anything"},
            new String[] {WEBHOOK})) {
      var result =
          run(args, WEBHOOK, new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK"));
      assertThat(result.code()).isEqualTo("INVALID_ARGUMENTS");
    }
    var result =
        run(
            new String[] {"--send"},
            "http://127.0.0.1?key=secret",
            new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK"));
    assertThat(result.code()).isEqualTo("INVALID_WECOM_CONFIG");
    assertThat(result.toString()).doesNotContain("secret", "127.0.0.1");
    assertThat(calls.get()).isZero();
  }

  @Test
  void exceptionalTransportCannotLeakOrTriggerRetry() {
    var result =
        WeComProbe.execute(
            new String[] {"--send"},
            Map.of("ONCALL_WECOM_WEBHOOK", WEBHOOK),
            p ->
                message -> {
                  calls.incrementAndGet();
                  throw new IllegalStateException(WEBHOOK);
                });
    assertThat(result.status()).isEqualTo("DELIVERY_UNCERTAIN");
    assertThat(result.code()).isEqualTo("DELIVERY_UNCERTAIN");
    assertThat(calls.get()).isEqualTo(1);
    assertThat(result.toString()).doesNotContain("test-probe-key");
  }

  @Test
  void checkFlagNeverInitializesSenderAndNotificationSettingIsIgnored() {
    var result =
        WeComProbe.execute(
            new String[] {"--check"},
            Map.of("ONCALL_WECOM_WEBHOOK", WEBHOOK, "ONCALL_NOTIFICATION_ENABLED", "true"),
            p -> {
              throw new AssertionError("check must not initialize transport");
            });
    assertThat(result.status()).isEqualTo("READY");
    assertThat(result.attempted()).isFalse();
  }

  @Test
  void unknownTransportCodeIsNeverReflected() throws Exception {
    var result =
        run(
            new String[] {"--send"},
            WEBHOOK,
            new NotificationSender.Result(
                NotificationSender.Outcome.RETRYABLE_FAILURE, "secret-raw-provider-value"));
    assertThat(result.status()).isEqualTo("DELIVERY_UNCERTAIN");
    assertThat(result.code()).isEqualTo("DELIVERY_UNCERTAIN");
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    var json = mapper.readTree(mapper.writeValueAsString(result));
    assertThat(json.size()).isEqualTo(6);
    assertThat(json.toString())
        .doesNotContain("test-probe-key", "secret-raw-provider-value", WEBHOOK);
    assertThat(calls.get()).isEqualTo(1);
  }

  @Test
  void missingAndMalformedConfigurationExitWithoutNetwork() {
    assertThat(run(new String[] {"--check"}, null, null).status())
        .isEqualTo("CONFIGURATION_MISSING");
    assertThat(run(new String[] {"--check"}, "not-a-webhook", null).status())
        .isEqualTo("CONFIGURATION_INVALID");
    var invalid = run(new String[] {null}, WEBHOOK, null);
    assertThat(invalid.status()).isEqualTo("INVALID_ARGUMENTS");
    assertThat(WeComProbe.exitCode(invalid)).isEqualTo(2);
    assertThat(calls.get()).isZero();
  }
}
