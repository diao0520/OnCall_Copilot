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
