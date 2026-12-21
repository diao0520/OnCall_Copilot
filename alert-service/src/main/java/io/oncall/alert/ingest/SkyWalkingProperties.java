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
package io.oncall.alert.ingest;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("oncall.skywalking")
public record SkyWalkingProperties(
    @DefaultValue("dev") String environment,
    @DefaultValue("local") String cluster,
    @DefaultValue("skywalking") String namespace) {
  public SkyWalkingSourceSettings settings() {
    return new SkyWalkingSourceSettings(environment, cluster, namespace);
  }
}
