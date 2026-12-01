package io.oncall.alert.ingest;

import io.oncall.alert.adapter.SkyWalkingProperties;
import io.oncall.alert.management.ManagedIdentity;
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
