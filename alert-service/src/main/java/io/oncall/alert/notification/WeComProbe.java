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

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Isolated one-shot probe. Does not start Spring, inspect the database, or drain notification
 * tasks.
 */
public final class WeComProbe {
  private WeComProbe() {}

  @FunctionalInterface
  interface SenderFactory {
    NotificationSender create(NotificationProperties properties);
  }

  public record ProbeResult(
      String testId,
      String checkedAt,
      String status,
      String code,
      boolean attempted,
      boolean delivered) {}

  public static void main(String[] args) {
    var mapper = new ObjectMapper();
    var result = execute(args, System.getenv(), properties -> new WeComSender(mapper, properties));
    try {
      System.out.println(mapper.writeValueAsString(result));
    } catch (Exception ignored) {
      System.out.println(
          "{\"testId\":\""
              + result.testId()
              + "\",\"checkedAt\":\""
              + result.checkedAt()
              + "\",\"status\":\"DELIVERY_UNCERTAIN\",\"code\":\"REPORT_ENCODING_FAILED\",\"attempted\":"
              + result.attempted()
              + ",\"delivered\":false}");
      System.exit(4);
      return;
    }
    System.exit(exitCode(result));
  }

  static ProbeResult execute(
      String[] args, Map<String, String> environment, SenderFactory factory) {
    String testId = UUID.randomUUID().toString(), checkedAt = Instant.now().toString();
    if (args == null
        || args.length > 1
        || (args.length == 1
            && (args[0] == null || !Set.of("--check", "--send").contains(args[0]))))
      return result(testId, checkedAt, "INVALID_ARGUMENTS", "INVALID_ARGUMENTS", false);
    String endpoint = environment == null ? null : environment.get("ONCALL_WECOM_WEBHOOK");
    if (endpoint == null || endpoint.isBlank())
      return result(testId, checkedAt, "CONFIGURATION_MISSING", "WECOM_WEBHOOK_REQUIRED", false);
    NotificationProperties properties;
    try {
      properties = new NotificationProperties(true, endpoint, 3, 30, 5, 3);
    } catch (RuntimeException ignored) {
      return result(testId, checkedAt, "CONFIGURATION_INVALID", "INVALID_WECOM_CONFIG", false);
    }
    if (args.length == 0 || args[0].equals("--check"))
      return result(testId, checkedAt, "READY", "PREFLIGHT_OK", false);
    NotificationSender sender;
    try {
      sender = factory.create(properties);
    } catch (RuntimeException ignored) {
      return result(testId, checkedAt, "RETRYABLE_FAILURE", "PROBE_INITIALIZATION_FAILED", false);
    }
    if (sender == null)
      return result(testId, checkedAt, "RETRYABLE_FAILURE", "PROBE_INITIALIZATION_FAILED", false);
    String message = "[OnCall Copilot测试] 企业微信机器人连通性测试\n测试编号：" + testId + "\n仅本次单条测试，不启用正式通知。";
    try {
      var delivery = sender.send(message);
      if (delivery == null || delivery.outcome() == null)
        return result(testId, checkedAt, "DELIVERY_UNCERTAIN", "DELIVERY_UNCERTAIN", true);
      if (delivery.outcome() == NotificationSender.Outcome.SENT) {
        if ("OK".equals(delivery.code())) return result(testId, checkedAt, "SENT", "OK", true);
        return result(testId, checkedAt, "DELIVERY_UNCERTAIN", "DELIVERY_UNCERTAIN", true);
      }
      if (delivery.outcome() == NotificationSender.Outcome.RETRYABLE_FAILURE) {
        if (isDefiniteFailure(delivery.code()))
          return result(testId, checkedAt, "RETRYABLE_FAILURE", delivery.code(), true);
        return result(testId, checkedAt, "DELIVERY_UNCERTAIN", "DELIVERY_UNCERTAIN", true);
      }
      String code =
          Set.of("INVALID_RESPONSE", "INTERRUPTED", "DELIVERY_UNCERTAIN")
                  .contains(delivery.code() == null ? "" : delivery.code())
              ? delivery.code()
              : "DELIVERY_UNCERTAIN";
      return result(testId, checkedAt, "DELIVERY_UNCERTAIN", code, true);
    } catch (RuntimeException ignored) {
      return result(testId, checkedAt, "DELIVERY_UNCERTAIN", "DELIVERY_UNCERTAIN", true);
    }
  }

  private static boolean isDefiniteFailure(String code) {
    return code != null
        && (Set.of("WECOM_REJECTED", "CONNECT_FAILED", "CHANNEL_DISABLED").contains(code)
            || code.matches("HTTP_[1-5][0-9]{2}"));
  }

  private static ProbeResult result(
      String id, String time, String status, String code, boolean attempted) {
    return new ProbeResult(id, time, status, code, attempted, status.equals("SENT"));
  }

  static int exitCode(ProbeResult result) {
    return switch (result.status()) {
      case "READY", "SENT" -> 0;
      case "CONFIGURATION_MISSING", "CONFIGURATION_INVALID", "INVALID_ARGUMENTS" -> 2;
      case "DELIVERY_UNCERTAIN" -> 4;
      default -> 3;
    };
  }
}
