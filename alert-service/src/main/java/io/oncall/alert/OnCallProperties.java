package io.oncall.alert;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@ConfigurationProperties("oncall")
@Validated
public record OnCallProperties(
    @NotBlank @Size(min = 32) String webhookSecret,
    @NotBlank @Size(min = 12) String adminPassword,
    @NotBlank @Size(min = 12) String operatorPassword,
    @NotBlank String scopeServices,
    @NotBlank String scopeEnvironments,
    @Min(1) int requestsPerMinute,
    boolean workerEnabled) {}
