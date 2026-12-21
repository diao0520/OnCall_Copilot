/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
 */
package io.oncall.alert.messaging;

import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("oncall.messaging")
public record MessagingProperties(
    @DefaultValue("local") @Pattern(regexp = "local|rocketmq") String mode,
    @DefaultValue("127.0.0.1:19876") @NotBlank @Size(max = 300) String namesrv,
    @DefaultValue("oncall-alert-event") @Pattern(regexp = "[A-Za-z0-9_-]{1,100}") String topic,
    @DefaultValue("incident-alert-consumer") @Pattern(regexp = "[A-Za-z0-9_-]{1,80}")
        String consumerGroup,
    @DefaultValue("oncall-alert-producer") @Pattern(regexp = "[A-Za-z0-9_-]{1,80}")
        String producerGroup,
    @DefaultValue("true") boolean consumerEnabled,
    @DefaultValue("3000") @Min(100) @Max(10000) int sendTimeoutMs,
    @DefaultValue("30") @Min(15) @Max(300) int leaseSeconds,
    @DefaultValue("5") @Min(1) @Max(10) int maxAttempts,
    @DefaultValue("10") @Min(1) @Max(30) int consumeTimeoutSeconds,
    @DefaultValue("12") @Min(0) @Max(32) int publishSlots,
    @DefaultValue("1") @Min(1) @Max(32) int consumeThreadsMin,
    @DefaultValue("4") @Min(1) @Max(32) int consumeThreadsMax) {
  @ConstructorBinding
  public MessagingProperties {
    if (consumeThreadsMin < 1 || consumeThreadsMax < consumeThreadsMin || consumeThreadsMax > 32)
      throw new IllegalArgumentException("RocketMQ 消费线程配置无效");
  }

  public MessagingProperties(
      String mode,
      String namesrv,
      String topic,
      String consumerGroup,
      String producerGroup,
      boolean consumerEnabled,
      int sendTimeoutMs,
      int leaseSeconds,
      int maxAttempts,
      int consumeTimeoutSeconds) {
    this(
        mode,
        namesrv,
        topic,
        consumerGroup,
        producerGroup,
        consumerEnabled,
        sendTimeoutMs,
        leaseSeconds,
        maxAttempts,
        consumeTimeoutSeconds,
        12,
        1,
        4);
  }
}
