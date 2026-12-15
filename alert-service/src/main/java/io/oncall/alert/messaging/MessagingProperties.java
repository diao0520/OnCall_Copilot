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
