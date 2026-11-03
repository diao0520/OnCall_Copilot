package io.oncall.alert.messaging;

import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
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
    @DefaultValue("10") @Min(1) @Max(30) int consumeTimeoutSeconds) {}
