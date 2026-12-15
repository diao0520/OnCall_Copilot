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
