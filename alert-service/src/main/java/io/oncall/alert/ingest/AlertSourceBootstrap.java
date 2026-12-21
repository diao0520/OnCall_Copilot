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

import io.oncall.alert.security.ManagedIdentity;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class AlertSourceBootstrap implements ApplicationRunner {
  private final ManagedIdentity identities;
  private final AlertSourceWrites sources;
  private final SkyWalkingProperties skywalking;

  public AlertSourceBootstrap(
      ManagedIdentity identities, AlertSourceWrites sources, SkyWalkingProperties skywalking) {
    this.identities = identities;
    this.sources = sources;
    this.skywalking = skywalking;
  }

  @Override
  @Transactional
  public void run(ApplicationArguments args) {
    sources.lockManagement();
    identities.initializeUsers();
    sources.initializeSkyWalking(
        skywalking.environment(), skywalking.cluster(), skywalking.namespace());
  }
}
