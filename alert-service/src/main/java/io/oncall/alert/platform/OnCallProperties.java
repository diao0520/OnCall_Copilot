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
package io.oncall.alert.platform;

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
